"""Disposable multi-tenant instance with the round-21 lab and round-23 MCP providers."""
import os
import threading
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
from http.server import ThreadingHTTPServer

from check_rewrite_fallback import OllamaStub
from check_tenant_upgrade import login
from mcp_fixture import McpServer
from test_agent_apps import FORM, ROOT
from test_agent_stream import stream, TOOLS
from test_document_locations import wait_version
from test_skills import SKILLS, manifest, upload
from test_source_sync import BODY
from test_tenant_access import Company, account
from test_workspace_models import Provider

TRACES = "/chat/traces"


class Models(Provider):
    def do_POST(self):
        if self.server.scripted:
            return OllamaStub.do_POST(self)
        return super().do_POST()


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_TRACES") == "1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1",
                     "requires disposable trace fixtures")
class TraceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.name, cls.owner = account(cls.platform.base)
        cls.peer, cls.member = account(cls.platform.base)
        cls.models = ThreadingHTTPServer(("127.0.0.1",18173), Models)
        cls.mcp = McpServer()
        for server in (cls.models, cls.mcp):
            threading.Thread(target=server.serve_forever, daemon=True).start()
            cls.addClassCleanup(server.server_close)
            cls.addClassCleanup(server.shutdown)

    def setUp(self):
        self.models.calls, self.models.requests, self.models.replies = [], [], []
        self.models.entered, self.models.release = threading.Event(), threading.Event()
        self.addCleanup(self.models.release.set)
        self.models.scripted = False
        self.mcp.reset()
        self.org = Company(self.platform,self.name,self.owner)
        self.org.invite(self.peer,"EDITOR")
        self.lib = self.org.library
        self.ws = self.org.path + "/workspaces/" + self.org.workspace
        self.report = self.org.path + "/traces"
        self.save(provider="lab", model="demo", inputPrice=2.5, outputPrice=5)

    def save(self, **values):
        path = self.ws+"/models"
        old = self.owner.call(path)["policy"]
        return self.owner.call(path, method="PUT", data=dict(old, **values))["policy"]

    def detail(self, rid, client=None):
        return (client or self.owner).call(TRACES+"/"+rid, library=self.lib)

    def seed(self):
        doc = self.owner.upload(self.lib,BODY,201)
        wait_version(self.owner,self.lib,doc["documentId"],1)

    def direct(self):
        return list(stream(self.owner,self.lib,"列出知识库中最近上传的文档。"))[0][1]["runId"]

    def test_rag_per_stage_charges_and_prices(self):
        self.seed()
        rid = self.owner.ask(self.lib,str(uuid.uuid4()))["runId"]
        detail = self.detail(rid)
        run = detail["run"]
        self.assertEqual("RAG",run["kind"])
        stages = {s["key"]:s for s in detail["stages"]}
        self.assertIn("retrieval", [s["name"] for s in stages.values()])
        chat = [c for c in detail["calls"] if c["kind"]=="CHAT"]
        self.assertGreaterEqual(len(chat),2)
        self.assertEqual(len(chat),len(self.models.calls))
        for c in chat:
            self.assertEqual(c["purpose"],"QA."+stages[c["parentKey"]]["name"])
            self.assertGreaterEqual(c["durationMs"],0)
            self.assertEqual((10,4,Decimal("0.000045")),(c["inputTokens"],c["outputTokens"],Decimal(c["cost"])))
        embeddings = [c for c in detail["calls"] if c["kind"]=="EMBEDDING"]
        self.assertTrue(embeddings)
        for e in embeddings:
            self.assertEqual("EMBEDDING.search",e["purpose"])
            self.assertEqual(0, Decimal(e["cost"]))
            self.assertGreater(e["durationMs"],0)
            self.assertIsNotNone(stages[e["parentKey"]]["retrieval"]["vectorMs"])
        u = run["usage"]
        self.assertEqual((len(chat),10*len(chat),4*len(chat)),(u["calls"],u["inputTokens"],u["outputTokens"]))
        self.assertEqual(len(chat)*Decimal("0.000045"), Decimal(u["knownCost"]))
        page = self.owner.call(TRACES+"?runId="+rid,library=self.lib)
        limits = page["thresholds"]
        self.assertEqual(run["durationMs"]>=limits["slowMs"], "SLOW" in run["alerts"])
        self.assertEqual(Decimal(u["knownCost"])>=Decimal(str(limits["highCost"])), "HIGH_COST" in run["alerts"])
        if os.getenv("GROUNDEDRUN_TEST_TRACE_LIMITS") == "1":
            self.assertTrue({"SLOW","HIGH_COST"}.issubset(run["alerts"]))
            self.assertEqual([run],self.owner.call(TRACES+"?alertsOnly=true",library=self.lib)["items"])
        self.save(inputPrice=99)
        self.assertEqual(detail,self.detail(rid))
        self.assertNotIn("住宿费",str(detail))
        self.assertNotIn("policy.md",str(detail))
        self.assertEqual([run],self.owner.call(TRACES+"?runId="+rid,library=self.lib)["items"])
        self.assertEqual([],self.owner.call(TRACES+"?kind=AGENT",library=self.lib)["items"])

    def configure_app(self):
        root = self.ws + "/mcp"
        server = self.owner.call(root,method="POST",data={"provider":"handbook"})["servers"][0]
        tool = next(t for t in server["tools"] if t["name"]=="lookup")
        self.owner.call(root+"/"+server["id"]+"/tools/"+tool["id"]+"/grant",method="PUT",
                        data=dict(revision=server["revision"],libraryId=self.lib,role="READER"))
        vid = upload(self.member,self.lib,manifest())["id"]
        self.owner.call(SKILLS+"/"+vid+"/review",method="POST",library=self.lib,
                        data=dict(approved=True,note="private-note"),status=204)
        skill = self.owner.call(SKILLS,library=self.lib)[0]
        self.owner.call(SKILLS+"/"+skill["skillId"]+"/activation",method="PUT",library=self.lib,
                        data=dict(revision=skill["revision"],versionId=vid,role="READER"),status=204)
        app = self.owner.call(ROOT,library=self.lib,method="POST",status=201,
                              data=dict(FORM,tools=[tool["alias"]],skills=[vid]))
        self.models.scripted = True
        call = dict(role="assistant",content="",tool_calls=[dict(function=dict(name=tool["alias"],arguments={"city":"杭州"}))])
        self.models.replies = [(True,call,(50,10)),(True,"完成",(60,4))]
        return dict(id=app["id"],draftRevision=app["revision"])

    def test_agent_model_mcp_skills_one_trace(self):
        app = self.configure_app()
        events = list(stream(self.owner,self.lib,"杭州的差旅额度？",app=app))
        trace = self.detail(events[0][1]["runId"])
        self.assertEqual(app["id"],trace["run"]["appId"])
        self.assertEqual("completed",trace["run"]["status"])
        stages = {s["category"]:s for s in trace["stages"]}
        self.assertIn("policy-check v1", stages["SKILL"]["name"])
        self.assertGreater(stages["SKILL"]["durationMs"],0)
        self.assertEqual("handbook / lookup",stages["MCP"]["name"])
        self.assertEqual("ok",stages["MCP"]["status"])
        self.assertEqual(2,len(trace["calls"]))
        self.assertEqual(Decimal("0.000345"),Decimal(trace["run"]["usage"]["knownCost"]))
        for private in ("杭州","华南","private-note","PRIVATE-SKILL","485 元",os.environ["GROUNDEDRUN_MCP_KEY_TEST"]):
            self.assertNotIn(private,str(trace))

    def test_mcp_failure_and_alert_filter(self):
        self.mcp.mode = "error"
        events = list(stream(self.owner,self.lib,"差旅",app=self.configure_app()))
        trace = self.detail(events[0][1]["runId"])
        self.assertIn("STAGE_ISSUE",trace["run"]["alerts"])
        self.assertIn("remote_error",[s["status"] for s in trace["stages"]])
        self.assertNotIn("private-remote-diagnostic",str(trace))
        self.assertEqual([trace["run"]],self.owner.call(TRACES+"?alertsOnly=true",library=self.lib)["items"])
        totals = self.owner.call(self.report)["totals"]
        self.assertIn("FAILURE_RATE",totals["alerts"])

    def test_direct_and_manual_tool(self):
        direct = self.detail(self.direct())
        self.assertEqual(0,direct["run"]["usage"]["calls"])
        self.assertEqual(0,Decimal(direct["run"]["usage"]["knownCost"]))
        self.seed()
        data = self.owner.call(TOOLS+"/searchKnowledge/invoke",library=self.lib,method="POST",data={"query":"住宿费"})
        trace = self.detail(data["runId"])
        self.assertEqual("manual",trace["run"]["mode"])
        self.assertGreater(trace["run"]["usage"]["embeddings"],0)
        self.assertEqual({"tool:1"},{c["parentKey"] for c in trace["calls"]})
        self.assertEqual("TOOL",trace["stages"][0]["category"])
        first = self.owner.call(TRACES+"?kind=AGENT&size=1",library=self.lib)
        self.assertTrue(first["more"])
        self.assertEqual([direct["run"]],self.owner.call(TRACES+"?page=2&size=1",library=self.lib)["items"])

    def test_insufficient_with_no_model_is_zero_cost(self):
        self.owner.call("/chat/threads/"+str(uuid.uuid4())+"/runs",library=self.lib,method="POST",
                        data={"question":"哪份文件规定了差旅额度？"})
        latest = self.owner.call(TRACES,library=self.lib)["items"][0]
        self.assertEqual("insufficient",latest["status"])
        self.assertEqual(0,latest["usage"]["calls"])
        self.assertNotIn("MISSING_USAGE",latest["alerts"])

    def test_missing_blocked_failure_and_privacy(self):
        self.seed()
        for config,flag in [(dict(model="missing"),"MISSING_USAGE"),(dict(model="fail"),"MODEL_ERROR"),
                            (dict(model="demo",callLimit=0),"BLOCKED")]:
            self.save(**config)
            path = "/chat/threads/"+str(uuid.uuid4())+"/runs"
            self.owner.call(path,library=self.lib,method="POST",data={"question":"杭州出差住宿费上限是多少？"})
            latest = self.owner.call(TRACES+"?kind=RAG",library=self.lib)["items"][0]
            detail = self.detail(latest["runId"])
            self.assertIn(flag,latest["alerts"])
            self.assertTrue(any(c["cost"] is None for c in detail["calls"]))
            self.assertNotIn("private-provider-detail",str(detail))
        self.assertEqual(0,latest["usage"]["calls"])
        self.assertGreater(latest["usage"]["blocked"],0)

    def test_admin_rollup_reconciles_unlinked_calls_and_budget(self):
        policy = self.save(costLimit=0.00005)
        self.owner.call(self.ws+"/models/test",method="POST",status=204,data={"revision":policy["revision"]})
        rid = self.direct()
        self.owner.call(self.org.path+"/workspaces",method="POST",status=201,
                        data=dict(name="empty",administrator=self.name))
        stats = self.owner.call(self.report)
        self.assertEqual(2,len(stats["workspaces"]))
        self.assertEqual("TEST",stats["workloads"][0]["purpose"])
        self.assertEqual(1,stats["totals"]["runs"])
        self.assertEqual(Decimal("0.000045"),Decimal(stats["totals"]["usage"]["knownCost"]))
        self.assertIn("BUDGET_80",stats["workspaces"][0]["alerts"])
        for private in (self.name,self.lib,rid,"username","runId","prompt"):
            self.assertNotIn(private,str(stats))
        past = self.owner.call(self.report+"?month=2000-01")
        self.assertEqual(0,past["totals"]["usage"]["calls"])
        self.assertEqual(0,past["totals"]["runs"])

    def test_aggregate_includes_archived_workspace_at_original_price(self):
        alias = self.owner.call(self.org.path+"/workspaces",method="POST",status=201,
                                data=dict(name="archive",administrator=self.name))["id"]
        path = self.org.path+"/workspaces/"+alias
        for ws,price in ((self.ws,2.5),(path,5)):
            policy = self.owner.call(ws+"/models")["policy"]
            updated = self.owner.call(ws+"/models",method="PUT",
                                      data=dict(policy,provider="lab",model="demo",inputPrice=price,outputPrice=5))
            self.owner.call(ws+"/models/test",method="POST",status=204,
                            data={"revision":updated["policy"]["revision"]})
        self.owner.call(path+"/state",method="PUT",data={"archived":True},status=204)
        report = self.owner.call(self.report)
        totals = report["totals"]["usage"]
        self.assertEqual(2,totals["calls"])
        self.assertEqual(Decimal("0.000115"),Decimal(totals["knownCost"]))
        self.assertEqual(totals,report["workloads"][0]["usage"])
        rows = {s["workspaceId"]:s for s in report["workspaces"]}
        self.assertTrue(rows[alias]["archived"])
        self.assertEqual(Decimal("0.000070"),Decimal(rows[alias]["usage"]["knownCost"]))
        self.assertFalse(rows[self.org.workspace]["archived"])

    def test_inflight_agent_duration_and_pending_call(self):
        self.save(model="delay")
        draft = self.owner.call(ROOT,library=self.lib,method="POST",status=201,data=dict(FORM,model="delay"))
        app = dict(id=draft["id"],draftRevision=draft["revision"])
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(list,stream(self.owner,self.lib,"列出所有文档。",app=app))
            try:
                self.assertTrue(self.models.entered.wait(8))
                running = self.owner.call(TRACES+"?kind=AGENT",library=self.lib)["items"][0]
                self.assertEqual("running",running["status"])
                self.assertEqual(1,running["usage"]["pending"])
                self.assertGreater(running["durationMs"],0)
                self.assertNotIn("MISSING_USAGE",running["alerts"])
            finally:
                self.models.release.set()
            future.result()
        run = self.detail(running["runId"])["run"]
        self.assertEqual(0,run["usage"]["pending"])
        self.assertGreaterEqual(run["durationMs"],running["durationMs"])

    def test_current_and_revoked_scopes(self):
        rid = self.direct()
        self.member.call(TRACES+"/"+rid,library=self.lib,status=404)
        self.member.call(self.report,status=403)
        self.platform.call(self.report,status=404)
        other = Company(self.platform,self.name,self.owner)
        self.owner.call(TRACES+"/"+rid,library=other.library,status=404)
        self.assertEqual(0,self.owner.call(other.path+"/traces")["totals"]["runs"])
        self.owner.call(self.ws+"/state",method="PUT",data={"archived":True},status=204)
        self.owner.call(TRACES+"/"+rid,library=self.lib,status=404)
        self.org.enable(self.platform,False)
        self.owner.call(self.report,status=404)

    def test_filters_and_empty_scope(self):
        for query in ("?kind=other","?page=-1","?size=51","?runId=invalid","?status=a%27"):
            self.owner.call(TRACES+query,library=self.lib,status=400)
        self.owner.call(self.report+"?month=2000-99",status=400)
        self.assertEqual([],self.owner.call(TRACES,library=self.lib)["items"])

    def test_running_then_settled(self):
        self.seed()
        self.save(model="delay")
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(self.owner.ask,self.lib,str(uuid.uuid4()))
            try:
                self.assertTrue(self.models.entered.wait(6))
                run = self.owner.call(TRACES,library=self.lib)["items"][0]
                self.assertEqual("running", run["status"])
                self.assertGreater(run["usage"]["pending"],0)
            finally:
                self.models.release.set()
            future.result()
        final = self.detail(run["runId"])["run"]
        self.assertEqual(0,final["usage"]["pending"])
        self.assertGreater(Decimal(final["usage"]["knownCost"]),0)
