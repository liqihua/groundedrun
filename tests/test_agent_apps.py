"""V27 agent and prompt lifecycle. Run on a disposable multi-tenant API with the round-21 lab fixture."""
from concurrent.futures import ThreadPoolExecutor
from http.server import ThreadingHTTPServer
import os
import threading
import unittest

from check_rewrite_fallback import OllamaStub
from check_tenant_upgrade import login
from test_agent_stream import RUNS, TOOLS, stream
from test_document_locations import wait_version
from test_source_sync import BODY
from test_tenant_access import Company, account, request_status

ROOT = "/chat/agent/apps"
TASK = "列出当前的文档。"
FORM = dict(name="手册管理员", provider="lab", model="demo", tools=["listDocuments"],
            prompt="仅查询{{region}}手册，使用 listDocuments。", variables={"region": "华南"})
LIST = dict(role="assistant", content="",
            tool_calls=[dict(function=dict(name="listDocuments", arguments={"keyword": ""}))])


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_APPS") == "1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1",
                     "requires lab provider on port 18173 and isolated tenant data")
class AgentAppsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.name, cls.owner = account(cls.platform.base)
        cls.other, cls.reader = account(cls.platform.base)
        server = cls.server = ThreadingHTTPServer(("127.0.0.1", 18173), OllamaStub)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(server.shutdown)

    def setUp(self):
        self.server.requests, self.server.replies = [], []
        self.org = Company(self.platform, self.name, self.owner)
        self.lib = self.org.library
        self.org.invite(self.other)
        self.models = self.org.path + "/workspaces/" + self.org.workspace + "/models"
        self.policy(model="demo", provider="lab")
        self.app = self.owner.call(ROOT, library=self.lib, method="POST", data=FORM, status=201)
        self.path = ROOT + "/" + self.app["id"]

    def policy(self, **options):
        initial = self.owner.call(self.models)["policy"]
        self.owner.call(self.models, method="PUT", data=dict(initial, **options))

    def edit(self, **options):
        data = dict(revision=self.app["revision"], definition=dict(FORM, **options))
        self.app = self.owner.call(self.path, method="PUT", library=self.lib, data=data)

    def release(self, version, action="PUBLISH", status=200):
        result = self.owner.call(self.path + "/releases", method="POST", library=self.lib, status=status,
                                 data=dict(revision=self.app["revision"], action=action, version=version))
        if status == 200:
            self.app = result

    def published(self):
        return self.reader.call(ROOT, library=self.lib)

    def target(self):
        return {k: self.published()[0][k] for k in ("id", "publication")}

    def debug(self):
        return dict(id=self.app["id"], draftRevision=self.app["revision"])

    def upload(self):
        doc = self.owner.upload(self.lib, BODY, 201)
        wait_version(self.owner, self.lib, doc["documentId"], 1)

    def test_version_history_publish_rollback_offline_and_audit(self):
        self.assertEqual([], self.published())
        self.release(1.5,status=400)
        self.release("1",status=400)
        self.release(1)
        first = self.target()
        self.edit(name="不公开的草稿", variables=dict(region="华北"))
        self.assertEqual(first, self.target())
        self.assertNotIn("不公开", str(self.published()))
        self.assertNotIn("华南", str(self.published()))
        self.assertEqual(FORM, self.owner.call(self.path + "/versions/1", library=self.lib))
        self.edit(name="第三版")
        self.release(2, "ROLLBACK", 409)
        self.release(3)
        self.assertEqual("第三版", self.published()[0]["name"])
        self.release(1, "ROLLBACK")
        self.assertNotEqual(first, self.target())
        self.assertEqual((3, 1), (self.app["draft"], self.app["live"]))
        self.reader.call(RUNS, method="POST", library=self.lib, status=409, data=dict(task=TASK, app=first))
        latest = self.target()
        self.release(None, "OFFLINE")
        self.assertEqual([], self.published())
        self.reader.call(RUNS, method="POST", library=self.lib, status=404, data=dict(task=TASK, app=latest))
        self.assertEqual([3, 2, 1], [v["number"] for v in self.app["versions"]])
        self.assertEqual(["OFFLINE", "ROLLBACK", "PUBLISH", "PUBLISH"], [r["action"] for r in self.app["releases"]])
        records = self.owner.call(self.org.path + "/audit?action=AGENT_RELEASE&result=SUCCESS")["items"]
        self.assertEqual(4, len(records))
        self.assertNotIn("华南", str(records))
        self.assertEqual([], self.server.requests)

    def test_authorization_and_library_boundary(self):
        # WorkAccess masks missing ownership as an unavailable resource.
        for path in (self.path, self.path + "/versions/1", ROOT + "/manage"):
            self.reader.call(path, library=self.lib, status=404)
        self.reader.call(ROOT, library=self.lib, method="POST", data=FORM, status=404)
        self.reader.call(self.path, library=self.lib, method="PUT", status=404,
                         data=dict(revision=self.app["revision"], definition=FORM))
        release = dict(revision=self.app["revision"], action="PUBLISH", version=1)
        self.reader.call(self.path + "/releases", library=self.lib, method="POST", status=404, data=release)
        self.reader.call(RUNS, library=self.lib, method="POST", status=404, data=dict(task=TASK, app=self.debug()))
        self.assertEqual(403, request_status(self.owner, ROOT + "?libraryId=" + self.lib, "POST", FORM))
        self.release(1)
        other = Company(self.platform, self.name, self.owner)
        sibling = self.owner.call("/libraries" + self.org.query, method="POST", data={"name":"手册"}, status=201)["id"]
        for lib in (other.library, sibling):
            self.owner.call(self.path, library=lib, status=404)
            self.owner.call(RUNS, method="POST", library=lib, status=404, data=dict(task=TASK, app=self.target()))
        self.assertEqual([], self.server.requests)

    def test_invalid_templates_and_no_runtime_overrides(self):
        for override in (dict(name=" "), dict(tools=[]), dict(tools=["delete"]), dict(tools=[*FORM["tools"]]*2),
                         dict(prompt="{{region", variables={}), dict(prompt="{{x.y}}", variables={}),
                         dict(variables={}), dict(variables={"region":"x","other":"y"}), dict(variables={"region":"x"*257})):
            self.owner.call(ROOT, library=self.lib, method="POST", status=400, data=dict(FORM, **override))
        self.owner.call(ROOT, library=self.lib, method="POST", status=409, data=dict(FORM, model="second"))
        self.release(1)
        for data in [dict(self.target(), prompt="override"), dict(self.target(), tools=["getSourceSyncStatus"]),
                     dict(self.target(), draftRevision=self.app["revision"]), dict(id=self.app["id"])]:
            self.reader.call(RUNS, library=self.lib, method="POST", data=dict(task=TASK, app=data), status=400)
        self.assertEqual([], self.server.requests)

    def test_concurrent_edit_and_stale_publication(self):
        old = self.app["revision"]
        def save(label):
            return request_status(self.owner, self.path + "?libraryId=" + self.lib, "PUT",
                                  dict(revision=old, definition=dict(FORM, name=label)), **{"X-GroundedRun": "1"})
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertEqual([200,409], sorted(pool.map(save, ["a","b"])))
        self.release(1,status=409)
        self.owner.call(RUNS, method="POST", library=self.lib, data=dict(task=TASK, app=self.debug()), status=409)
        saved = self.owner.call(self.path,library=self.lib)
        self.assertEqual((2, None), (saved["draft"],saved["live"]))

    def test_real_graph_uses_exact_prompt_tools_and_model(self):
        self.upload()
        self.release(1)
        live = self.target()
        self.edit(variables={"region":"华北"})
        for client,target,word,number,debug in [(self.owner,self.debug(),"华北",2,True),
                                                (self.reader,live,"华南",1,False)]:
            self.server.replies = [(True, LIST, (30,8)), (True, "完成", (56,2))]
            events = list(stream(client,self.lib,TASK,app=target))
            self.assertEqual("done", events[-1][0], events)
            result = events[-1][1]
            self.assertEqual("completed", result["status"], result)
            self.assertIn("policy.md", result["answer"])
            first = self.server.requests[-2]
            self.assertEqual("demo", first["model"])
            self.assertEqual(["listDocuments"], [t["function"]["name"] for t in first["tools"]])
            self.assertIn("仅查询"+word+"手册", first["messages"][0]["content"])
            self.assertNotIn("{{region}}", str(first))
            path = RUNS + "/" + result["runId"]
            run = client.call(path, library=self.lib)["run"]
            self.assertEqual((self.app["id"],number,debug,"CUSTOM_AGENT",2,86,10),
                             tuple(run[k] for k in ("appId","appVersion","appDebug","routeReason",
                                                    "modelCalls","inputTokens","outputTokens")))
            self.assertNotIn(word, str(run))
            self.assertEqual(number,client.call(RUNS,library=self.lib)[0]["appVersion"])
            if debug:
                self.reader.call(path, library=self.lib, status=404)
        self.assertEqual(4,self.owner.call(self.models+"/usage")["totals"]["calls"])

    def test_privileged_tool_and_disabled_or_changed_bindings(self):
        self.edit(tools=["getSourceSyncStatus"])
        self.release(2)
        self.assertEqual([], self.published())
        app = self.owner.call(ROOT,library=self.lib)[0]
        self.reader.call(RUNS,library=self.lib,method="POST",status=403,
                         data=dict(task=TASK,app=dict(id=app["id"],publication=app["publication"])))
        self.edit()
        self.release(3)
        data = dict(task=TASK,app=self.target())
        for enabled in [False, True]:
            self.owner.call(TOOLS+"/listDocuments",library=self.lib,method="PUT",status=204,data=dict(enabled=enabled))
            if not enabled:
                self.reader.call(RUNS,library=self.lib,method="POST",status=409,data=data)
        self.policy(model="second")
        self.reader.call(RUNS,library=self.lib,method="POST",status=409,data=data)
        self.policy(model="demo",callLimit=0)
        events=list(stream(self.reader,self.lib,TASK,app=data["app"]))
        self.assertIn("上限", events[-1][1]["message"])
        self.assertEqual([], self.server.requests)

    def test_unbound_tool_from_model_is_not_dispatched(self):
        self.upload()
        self.release(1)
        unexpected = dict(role="assistant", content="", tool_calls=[
            dict(function=dict(name="searchKnowledge",arguments={"query":"杭州住宿费"}))])
        self.server.replies = [(True,unexpected,(30,9)), (True,"完成",(30,8))]
        events = list(stream(self.reader,self.lib,TASK,app=self.target()))
        row = self.reader.call(RUNS+"/"+events[0][1]["runId"],library=self.lib)
        self.assertFalse(any(s["status"] == "ok" for s in row["steps"]))
        self.assertNotEqual("completed",row["run"]["status"])
        self.assertNotIn("450",str(events[-1][1].get("answer","")))
        self.assertFalse(any(g["purpose"] == "EMBEDDING.search" for g in
                             self.owner.call(self.models+"/usage")["groups"]))

    def test_offline_during_inference(self):
        self.upload()
        self.release(1)
        entered, resume = threading.Event(),threading.Event()
        def delay():
            entered.set()
            resume.wait(10)
            return LIST
        self.server.replies = [(True,delay,(30,8))]
        target = self.target()
        with ThreadPoolExecutor(max_workers=1) as pool:
            result = pool.submit(lambda: list(stream(self.reader,self.lib,TASK,app=target)))
            try:
                self.assertTrue(entered.wait(5))
                self.release(None,"OFFLINE")
            finally:
                resume.set()
            events = result.result()
        self.assertEqual("failed",events[-1][0])
        self.assertNotIn("policy.md",str(events))
        self.assertEqual(1,len(self.server.requests))
        run = self.reader.call(RUNS+"/"+events[0][1]["runId"], library=self.lib)
        self.assertEqual([],run["steps"])
        self.assertEqual("blocked",run["run"]["status"])
