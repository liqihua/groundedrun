"""Run only on a disposable multi-tenant deployment with the round-21 lab provider."""
import os
import threading
import unittest
from decimal import Decimal
from http.server import ThreadingHTTPServer

from check_tenant_upgrade import login
from test_document_locations import wait_version
from test_evaluation import JOBS, SETS, wait_job
from test_source_sync import BODY
from test_tenant_access import Company, account
from test_workspace_models import Provider

QUESTION = "杭州出差住宿费上限是多少？"
TASK = dict(task="请查找 policy.md，检查文档解析和索引状态。",
            steps=[dict(tool="listDocuments", contains="policy.md"), dict(tool="getDocumentStatus")])
REVIEW = dict(correct=True, supported=[True], note="450 元与原文一致。", revision=0)


def check(base, left="hybrid", right="hybrid", **limits):
    return dict(dict(baselineJob=base.split("/")[-1], baseline=left, candidate=right,
                     qualityDrop=0, costGrowth=0, tokenGrowth=0, callGrowth=0), **limits)


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_CENTER") == "1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1",
                     "requires disposable evaluation lab")
class CenterTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.name, cls.owner = account(cls.platform.base)
        cls.peer, cls.member = account(cls.platform.base)
        cls.provider = ThreadingHTTPServer(("127.0.0.1", 18173), Provider)
        threading.Thread(target=cls.provider.serve_forever, daemon=True).start()
        cls.addClassCleanup(cls.provider.server_close)
        cls.addClassCleanup(cls.provider.shutdown)

    def setUp(self):
        self.provider.calls = []
        self.provider.entered, self.provider.release = threading.Event(), threading.Event()
        self.addCleanup(self.provider.release.set)
        self.org = Company(self.platform, self.name, self.owner)
        self.org.invite(self.peer, "EDITOR")
        self.lib = self.org.library
        self.ws = self.org.path + "/workspaces/" + self.org.workspace
        self.policy(provider="lab", model="demo", inputPrice=2.5, outputPrice=5)
        self.dataset = self.call(SETS, method="POST", data={"name": "验收"}, status=201)["id"]
        self.cases = SETS + "/" + self.dataset + "/cases"
        doc = self.owner.upload(self.lib, BODY, 201)
        wait_version(self.owner, self.lib, doc["documentId"], 1)
        chunk = self.call("/knowledge/search", method="POST", data={"question": QUESTION})[0]["chunkId"]
        self.example = dict(question=QUESTION, expectedAnswer="450", expectedChunkIds=[chunk])

    def policy(self, **changes):
        path = self.ws + "/models"
        policy = self.owner.call(path)["policy"]
        self.owner.call(path, method="PUT", data=dict(policy, **changes))

    def call(self, path, **options):
        return self.owner.call(path, library=self.lib, **options)

    def start(self, status=202, **options):
        response = self.call(JOBS, method="POST", status=status, data=dict(datasetId=self.dataset, **options))
        if status == 202:
            return JOBS + "/" + response["id"]

    def finish(self, **options):
        path = self.start(**options)
        job = wait_job(self.owner, self.lib, path)["job"]
        self.assertEqual("completed", job["status"], job)
        self.assertEqual(job["total"], job["done"])
        return path, self.call(path + "/center")

    def rag(self):
        self.call(self.cases, method="POST", status=204, data=self.example)
        return self.finish(strategies=["hybrid"])

    def test_evidence_review_and_history(self):
        path, center = self.rag()
        self.assertTrue(center["complete"])
        row, side = center["rows"][0], center["sides"][0]
        self.assertEqual("completed", row["status"])
        self.assertEqual(1, side["pending"])
        self.assertIsNone(side["accuracy"])
        self.assertIsNone(side["citationAccuracy"])
        for field in ("recall5", "recall10", "recall20", "ndcg10", "reviewed", "accepted", "cited"):
            self.assertEqual(1, side[field], field)
        self.assertEqual(1, row["proof"]["targets"][0]["rank"])
        self.assertGreaterEqual(side["totals"]["calls"], 2)
        self.assertEqual(Decimal(side["totals"]["cost"]), Decimal("0.000045")*len(self.provider.calls))
        review = path + "/reviews/1"
        for bad in (dict(supported=[]), dict(supported=[None]), dict(note=" "), dict(correct=None)):
            self.call(review, method="PUT", data=dict(REVIEW, **bad), status=400)
        self.assertEqual(1, self.call(review, method="PUT", data=REVIEW)["revision"])
        self.call(review, method="PUT", data=REVIEW, status=409)
        self.call(review, method="PUT", data=dict(REVIEW, revision=1, supported=[False], correct=False))
        history = self.call(review)
        self.assertEqual([2,1],[item["revision"] for item in history])
        self.assertEqual(REVIEW["note"],history[1]["note"])
        self.member.call(review,library=self.lib,status=404)
        revised = self.call(path + "/center")
        self.assertEqual(2, revised["rows"][0]["review"]["revision"])
        self.assertEqual(0, revised["sides"][0]["accuracy"])
        self.assertEqual(0, revised["sides"][0]["citationAccuracy"])
        self.assertEqual([], self.call("/chat/traces")["items"])

    def test_reprice_and_unpaired_revisions(self):
        base, _ = self.rag()
        self.policy(inputPrice=10, outputPrice=20)
        job, _ = self.finish(strategies=["hybrid"])
        compare = lambda **kw: self.call(job + "/compare", method="POST", data=check(base, **kw))
        self.assertEqual("inconclusive", compare()["status"])
        for path in (job, base):
            self.call(path + "/reviews/1", method="PUT", data=REVIEW)
        result = compare()
        self.assertEqual("failed", result["status"])
        self.assertEqual(["模型费用增长超限"], result["reasons"])
        self.assertGreater(Decimal(result["changes"][0]["cost"]), 0)
        self.assertEqual("passed", compare(costGrowth=300)["status"])
        self.call(job + "/reviews/1", method="PUT", data=dict(REVIEW, revision=1, correct=False))
        change = compare(costGrowth=300)["changes"][0]
        self.assertTrue(change["regressed"])
        self.assertEqual((1,2),(change["baselineRevision"],change["revision"]))
        self.call(job + "/compare", method="POST", data=check(base, qualityDrop=-1), status=400)
        self.call(self.cases + "/" + self.call(self.cases)[0]["id"], method="PUT", data=self.example, status=204)
        changed, _ = self.finish(strategies=["hybrid"])
        self.call(changed + "/compare", method="POST", data=check(base), status=409)

    def test_multistep_exact_order_wrong_target_and_isolation(self):
        other = dict(task="查找 policy.md，再检查它的解析和索引状态。", steps=list(reversed(TASK["steps"])))
        wrong = dict(task="请查找 policy.md，查看解析和索引状态。",
                     steps=[dict(tool="listDocuments", contains="other.md"), dict(tool="getDocumentStatus")])
        path, report = self.finish(agentTasks=[TASK, other, wrong])
        self.assertEqual(3, len(report["tasks"]))
        self.assertEqual(6, len(report["rows"]))
        for side in report["sides"]:
            self.assertAlmostEqual(1/3, side["completion"])
            self.assertIsNone(side["accuracy"])
        self.assertTrue(report["rows"][0]["grade"]["passed"])
        self.assertFalse(report["rows"][-1]["grade"]["passed"])
        self.assertNotIn("住宿费报销", str(report))
        self.assertEqual([], self.call("/chat/agent/runs"))
        self.assertEqual([], self.call("/chat/traces")["items"])
        result = self.call(path + "/compare",method="POST",data=check(path,"auto","economy"))
        self.assertEqual("passed",result["status"])
        self.assertEqual(3, len(result["changes"]))
        self.call(path + "/reviews/1", method="PUT", data=REVIEW, status=404)
        self.member.call(path + "/center", library=self.lib, status=404)

    def test_agent_model_spend_is_private_and_separate_from_daily_activity(self):
        task = dict(TASK, task="为什么《policy.md》搜不到？请检查索引状态。")
        path, center = self.finish(agentTasks=[task])
        auto, economy = center["sides"]
        self.assertGreater(auto["totals"]["calls"], 0)
        self.assertEqual(len(self.provider.calls), auto["totals"]["calls"])
        self.assertEqual(Decimal("0.000045")*len(self.provider.calls), Decimal(auto["totals"]["cost"]))
        self.assertEqual(0, economy["totals"]["calls"])
        self.assertEqual(0, Decimal(economy["totals"]["cost"]))
        report = self.owner.call(self.org.path+"/traces")
        self.assertEqual(0, report["totals"]["runs"])
        billed = next(row["usage"] for row in report["workloads"] if row["purpose"] == "EVALUATION")
        self.assertEqual(auto["totals"]["calls"], billed["calls"])
        self.assertEqual(Decimal(auto["totals"]["cost"]), Decimal(billed["knownCost"]))
        self.assertEqual([], self.call("/chat/agent/runs"))
        self.assertEqual([], self.call("/chat/traces")["items"])
        self.member.call(path+"/center", library=self.lib, status=404)

    def test_corpus_change_blocks_even_the_same_task(self):
        path, _ = self.finish(agentTasks=[TASK])
        doc = self.call("/knowledge/documents")[0]
        self.call("/knowledge/documents/"+doc["id"]+"/withdraw", method="POST", status=204)
        changed, _ = self.finish(agentTasks=[TASK])
        self.call(changed+"/compare",method="POST",data=check(path,"auto","auto"),status=409)

    def test_invalid_agent_tasks(self):
        for tasks in ([], [None], [TASK,TASK], [dict(TASK,steps=TASK["steps"][:1])],
                      [dict(TASK,steps=[dict(tool="mcp_forged"),dict(tool="listDocuments")])]):
            self.start(400,agentTasks=tasks)
        self.start(400,agentTasks=[TASK],strategies=["hybrid"])
        self.assertEqual([],self.call(JOBS))

    def test_revocation_and_unreadable_reviews(self):
        path, _ = self.rag()
        self.member.call(path + "/center",library=self.lib,status=404)
        self.member.call(path + "/reviews/1",method="PUT",library=self.lib,data=REVIEW,status=404)
        self.member.call(path + "/compare",method="POST",library=self.lib,data=check(path),status=404)
        other = Company(self.platform,self.name,self.owner)
        self.owner.call(path + "/center",library=other.library,status=404)
        self.owner.call(self.ws+"/state",method="PUT",data={"archived":True},status=204)
        self.call(path + "/center",status=404)
        self.call(path + "/reviews/1",method="PUT",data=REVIEW,status=404)

    def test_incomplete_billing_and_cancel(self):
        self.policy(model="missing")
        path, center = self.rag()
        self.assertEqual(1,center["sides"][0]["totals"]["unknown"])
        self.policy(model="delay")
        other = self.start(strategies=["hybrid"])
        self.assertTrue(self.provider.entered.wait(10))
        self.call(other + "/cancel", method="POST", status=204)
        self.provider.release.set()
        self.call(other + "/compare",method="POST",data=check(path),status=409)
        self.assertFalse(self.call(other + "/center")["complete"])
