"""Round 27 acceptance. Disposable tenant API, local BGE and the round 21 lab provider."""
import json
import os
import threading
import time
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from http.server import ThreadingHTTPServer
from urllib.parse import urlencode

from check_rewrite_fallback import OllamaStub
from check_tenant_upgrade import login
from test_agent_apps import FORM, LIST, ROOT
from test_agent_stream import RUNS, post_stream, stream
from test_document_locations import wait_version
from test_evaluation import SETS, JOBS, wait_job
from test_tenant_access import Company, account
from test_runtime_access import sql, until
from test_workspace_models import Provider

MEM = "/chat/memories"
QUESTION = "杭州出差住宿费上限是多少？"
SECRET = "PRIVATE-FACT-27"


class Recorder(Provider):
    def read_request(self):
        data = super().read_request()
        if not self.server.agent:
            request = json.loads(data)
            self.server.requests.append(request)
            if self.server.pause and request.get("stream"):
                self.server.entered.set()
                self.server.release.wait(10)
        return data

    def do_POST(self):
        if self.server.agent:
            return OllamaStub.do_POST(self)
        return super().do_POST()


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MEMORY") == "1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1",
                     "requires isolated multi-tenant API and lab provider")
class MemoryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.name, cls.owner = account(cls.platform.base)
        cls.peer, cls.reader = account(cls.platform.base)
        cls.model = ThreadingHTTPServer(("127.0.0.1", 18173), Recorder)
        threading.Thread(target=cls.model.serve_forever, daemon=True).start()
        cls.addClassCleanup(cls.model.server_close)
        cls.addClassCleanup(cls.model.shutdown)

    def setUp(self):
        self.model.requests, self.model.calls = [], []
        self.model.agent = self.model.pause = False
        self.model.entered, self.model.release = threading.Event(), threading.Event()
        self.addCleanup(self.model.release.set)
        self.org = Company(self.platform, self.name, self.owner)
        self.lib = self.org.library
        self.org.invite(self.peer)
        self.ws = self.org.path + "/workspaces/" + self.org.workspace
        policy = self.owner.call(self.ws + "/models")["policy"]
        self.owner.call(self.ws + "/models", method="PUT", data=dict(policy, provider="lab", model="demo"))
        self.thread = str(uuid.uuid4())

    def seed(self):
        doc = self.owner.upload(self.lib, "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。", 201)
        wait_version(self.owner, self.lib, doc["documentId"], 1)
        return doc["documentId"]

    def call(self, path="", *, user=None, library=None, target=None, thread=None, **kwargs):
        params = {}
        if target:
            params.update(appId=target["id"], publication=target["publication"])
        if thread:
            params.update(threadId=thread)
        if params:
            path += ("&" if "?" in path else "?") + urlencode(params)
        return (user or self.owner).call(MEM + path, library=library or self.lib, **kwargs)

    def create(self, title="杭州", body=SECRET, expires=None, **kwargs):
        self.call(method="POST", data=dict(title=title, body=body, expiresAt=expires), status=204, **kwargs)
        return self.call(**kwargs)[0]

    def preview(self, query=QUESTION, **kwargs):
        return self.call("/preview", method="POST", data=dict(query=query), **kwargs)

    def ask(self, **kwargs):
        return list(post_stream(self.owner, self.lib, "/chat/threads/" + self.thread + "/runs",
                                {"question": QUESTION, **kwargs}))

    def publish(self, name):
        app = self.owner.call(ROOT, library=self.lib, method="POST", data=dict(FORM, name=name), status=201)
        current = self.owner.call(ROOT + "/" + app["id"] + "/releases", library=self.lib, method="POST",
                                  data=dict(action="PUBLISH", version=1, revision=app["revision"]))
        live = next(a for a in self.owner.call(ROOT, library=self.lib) if a["id"] == app["id"])
        return dict(id=live["id"], publication=live["publication"]), current

    def test_fact_semantic_preview_optimistic_writes_and_retention(self):
        row = self.create(title="差旅报销", body="杭州出差住宿费上限为每晚 450 元")
        hit = self.preview()[0]
        self.assertEqual("语义相似", hit["reason"])
        self.assertGreaterEqual(hit["score"], 0.7)
        path = "/" + row["id"]
        self.call(path, method="PUT", data=dict(title="杭州", body=SECRET, revision=row["revision"]), status=204)
        self.call(path + "/state", method="PUT", data=dict(enabled=False, revision=row["revision"]), status=409)
        for enabled in [False, True]:
            self.call(path + "/state", method="PUT", data=dict(enabled=enabled, revision=self.call()[0]["revision"]),
                      status=204)
            self.assertEqual(int(enabled), len(self.preview()))
        self.call(path + "?revision=" + self.call()[0]["revision"], method="DELETE", status=204)
        self.assertEqual([], self.preview())
        for fact in [dict(title=" ", body="x"), dict(title="x", body="a"*401),
                     dict(title="x", body="x", expiresAt="2020-01-01T00:00:00Z")]:
            self.call(method="POST", data=fact, status=400)
        timed = self.create(expires=(datetime.now(timezone.utc)+timedelta(seconds=1)).isoformat())
        self.assertEqual(timed["id"], self.preview()[0]["entry"]["id"])
        time.sleep(1.1)
        self.assertEqual([], self.preview())
        self.assertEqual([], self.call())

        if os.getenv("GROUNDEDRUN_TEST_MEMORY_CLEANUP") == "1":
            key = uuid.UUID(timed["id"])
            until(lambda: sql(f"SELECT count(*) FROM groundedrun.personal_memory WHERE id='{key}';") == "0")

    def test_context_window_limit_and_foreign_writes(self):
        rows = [self.create(body=f"标记 {i}") for i in range(5)]
        self.assertEqual([r["id"] for r in rows[::-1][:3]], [h["entry"]["id"] for h in self.preview()])
        app, _ = self.publish("巡检")
        row = rows[-1]
        self.call("/" + row["id"] + "/state", method="PUT", target=app, status=409,
                  data=dict(revision=row["revision"], enabled=False))
        self.call(method="POST", data=dict(title="越权", body="x", username=self.peer), status=400)
        self.assertEqual([], self.call(user=self.reader))

    def test_user_workspace_library_tenant_and_revocation(self):
        row = self.create()
        peer_org = Company(self.platform, self.name, self.owner)
        space = self.owner.call(self.org.path + "/workspaces", method="POST", status=201,
                                data={"name":"另一个空间","administrator":self.name})["id"]
        for query in [self.org.query, "?tenantId=" + self.org.id + "&workspaceId=" + space]:
            library = self.owner.call("/libraries" + query, method="POST", data={"name":"资料库"}, status=201)["id"]
            self.assertEqual([], self.call(library=library))
            self.assertEqual([], self.preview(library=library))
        self.assertEqual([], self.preview(library=peer_org.library))
        self.call(peer_org.query, status=404)
        self.assertEqual([], self.call(user=self.reader))
        self.call("/" + row["id"], user=self.reader, method="PUT", data=dict(title="x",body="x",revision=row["revision"]), status=404)
        self.call("/" + row["id"] + "?revision=" + row["revision"], user=self.reader, method="DELETE", status=409)
        self.create(body="USER", user=self.reader)
        self.org.enable(self.platform, False)
        self.call(status=404)
        self.org.enable(self.platform, True)
        self.owner.call(self.org.grants + "/" + self.peer, method="DELETE", status=204)
        self.org.grant(self.peer)
        self.assertEqual([], self.call(user=self.reader))
        self.assertEqual(SECRET, self.call()[0]["body"])

    def test_thread_snapshot_redaction_after_withdrawal(self):
        doc = self.seed()
        self.ask()
        self.call("/summary", method="POST", thread=self.thread, data={}, status=204)
        summary = self.call(thread=self.thread)[0]
        self.assertEqual(QUESTION, summary["body"])
        self.assertEqual(1, summary["turns"])
        self.assertEqual([], self.preview())
        self.assertEqual("当前会话", self.preview(thread=self.thread)[0]["reason"])
        self.call(thread=self.thread, user=self.reader, status=404)
        self.call("/summary", method="POST", thread=self.thread, data={}, status=409)
        other = str(uuid.uuid4())
        self.owner.ask(self.lib, other)
        self.assertEqual([], self.preview(thread=other))
        self.ask(question="杭州出差住宿费能报多少？", memory=True)
        self.assertIn("会话摘要", str(self.model.requests))
        self.call("/summary", method="POST", thread=self.thread, data=dict(revision=summary["revision"]), status=204)
        self.assertEqual(2, self.call(thread=self.thread)[0]["turns"])
        self.owner.call(f"/knowledge/documents/{doc}/withdraw", library=self.lib, method="POST", status=204)
        self.assertEqual([], self.preview(thread=self.thread))
        masked = self.call(thread=self.thread)[0]
        self.assertFalse(masked["available"])
        self.assertEqual("", masked["body"])

    def test_prompt_opt_in_trace_and_no_evidence(self):
        self.create()
        self.assertEqual("insufficient", self.ask(memory=True)[-1][1]["status"])
        self.seed()
        self.ask()
        self.assertNotIn(SECRET, str(self.model.requests))
        self.model.requests = []
        events = self.ask(memory=True)
        self.assertIn(("memory", {"count":1}), events)
        self.assertEqual("completed", events[-1][1]["status"])
        self.assertIn(SECRET, str(self.model.requests))
        self.assertNotIn(SECRET, str([r for r in self.model.requests if not r.get("stream")]))
        self.assertNotIn(SECRET, str(events))
        rid = events[-1][1]["runId"]
        detail = self.owner.call("/chat/runs/"+rid, library=self.lib)
        self.assertNotIn(SECRET, str(detail))
        self.assertIn("memory", [span["stage"] for span in detail["spans"]])
        trace = self.owner.call("/chat/traces/"+rid, library=self.lib)
        self.assertNotIn(SECRET, str(trace))
        self.assertIn("EMBEDDING.memory", [c["purpose"] for c in trace["calls"]])

    def test_eval_never_reads_personal_memory(self):
        self.seed()
        self.create()
        dataset = self.owner.call(SETS, library=self.lib, method="POST", data={"name":"隔离"}, status=201)["id"]
        self.owner.call(f"{SETS}/{dataset}/cases", library=self.lib, method="POST", status=204,
                        data=dict(question=QUESTION, expectedAnswer="450 元"))
        job = self.owner.call(JOBS, library=self.lib, method="POST", status=202,
                              data=dict(datasetId=dataset, strategies=["hybrid"]))["id"]
        report = wait_job(self.owner, self.lib, JOBS + "/" + job)
        self.assertTrue(self.model.requests)
        self.assertNotIn(SECRET, str(self.model.requests))
        self.assertNotIn(SECRET, str(report))

    def test_published_agent_release_boundary_and_draft_denial(self):
        target, app = self.publish("巡检一")
        other, _ = self.publish("巡检二")
        self.create(title="文档", target=target)
        self.create(title="文档", body="CHAT-ONLY")
        self.assertEqual([], self.call(target=other))
        self.assertEqual([], self.call(target=target, user=self.reader))
        self.call("?appId=" + target["id"], status=400)
        self.call(target=dict(other, publication=target["publication"]), status=409)
        task = "列出所有文档。"
        for forbidden in [None, dict(id=target["id"],draftRevision=app["revision"])]:
            self.owner.call(RUNS, library=self.lib, method="POST", data=dict(task=task, memory=True, app=forbidden), status=400)
        self.model.agent = True
        for selected, use, expected in [(target,False,False),(other,True,False),(target,True,True)]:
            self.model.requests = []
            self.model.replies = [(True, LIST, (30,8)), (True,"完成",(55,3))]
            events = list(stream(self.owner, self.lib, task, app=selected, memory=use))
            self.assertEqual("done", events[-1][0], events)
            self.assertNotIn("CHAT-ONLY", str(self.model.requests))
            self.assertEqual(expected, SECRET in str(self.model.requests))
            self.assertNotIn(SECRET, str(events))
            if expected:
                trace = self.owner.call("/chat/traces/"+events[-1][1]["runId"], library=self.lib)
                self.assertIn("EMBEDDING.memory", [c["purpose"] for c in trace["calls"]])
        path = ROOT + "/" + target["id"] + "/releases"
        offline = self.owner.call(path, library=self.lib, method="POST", data=dict(action="OFFLINE",revision=app["revision"]))
        self.call(target=target, status=404)
        self.owner.call(path, library=self.lib, method="POST", data=dict(action="ROLLBACK",version=1,revision=offline["revision"]))
        self.call(target=target, status=409)
        new = next(a for a in self.owner.call(ROOT,library=self.lib) if a["id"]==target["id"])
        self.assertEqual([], self.call(target=new))

    def test_deletion_between_agent_model_and_tool(self):
        target, _ = self.publish("巡检")
        row = self.create(title="文档", target=target)
        self.model.agent = True

        def wait_for_delete():
            self.model.entered.set()
            self.model.release.wait(10)
            return LIST

        self.model.replies = [(True, wait_for_delete, (20,5)), (True,"完成",(30,2))]
        with ThreadPoolExecutor(1) as pool:
            future = pool.submit(lambda: list(stream(self.owner, self.lib, "列出所有文档。", app=target, memory=True)))
            try:
                self.assertTrue(self.model.entered.wait(12))
                self.call("/"+row["id"]+"?revision="+row["revision"], method="DELETE", target=target, status=204)
            finally:
                self.model.release.set()
            events = future.result(15)
        self.assertEqual("failed", events[-1][0], events)
        self.assertNotIn("tool_started", [event for event, _ in events])
        self.assertEqual(1, len(self.model.requests))

    def test_disabling_during_generation_stops_delivery(self):
        self.seed()
        row = self.create()
        self.model.pause = True
        with ThreadPoolExecutor(1) as pool:
            future = pool.submit(self.ask, memory=True)
            try:
                self.assertTrue(self.model.entered.wait(12))
                self.call("/"+row["id"]+"/state", method="PUT", data=dict(enabled=False,revision=row["revision"]), status=204)
            finally:
                self.model.release.set()
            events = future.result(15)
        self.assertNotIn("delta", [e for e,_ in events])
        self.assertEqual("failed", events[-1][0])
