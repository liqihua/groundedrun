"""Paired, private evaluation against the configured vector backend and local chat model."""

import os
import unittest
import uuid

from test_document_locations import wait_version
from test_evaluation import DASH, JOBS, SETS, wait_job
from test_experience_recall import HOTEL, QUESTION, ROOT, wait_index
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class ExperienceComparisonTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call(
            "/libraries",
            method="POST",
            status=201,
            data={"name": "经验评测-" + uuid.uuid4().hex[:8]},
        )["id"]
        self.dataset = self.post(SETS, {"name": "独立验证集"})["id"]
        self.cases = SETS + "/" + self.dataset + "/cases"

    def call(self, path, **options):
        return self.api.call(path, library=self.lib, **options)

    def post(self, path, data, status=201):
        return self.call(path, method="POST", data=data, status=status)

    def approve(self, source=None):
        item = self.post(ROOT, {"content": HOTEL, "source": source})
        path = ROOT + "/" + item["id"]
        self.post(path + "/review", {"action": "approve", "version": 1}, 200)
        wait_index(self.api, self.lib, path)
        return path

    def start(self, modes=("hybrid",), status=202):
        job = self.post(
            JOBS,
            {"datasetId": self.dataset, "strategies": list(modes), "compareExperience": True},
            status,
        )
        if status == 202:
            return JOBS + "/" + job["id"]

    def test_same_case_experience_cannot_be_used_as_validation(self):
        answer = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION)
        rid = answer["runId"]
        self.call("/chat/runs/" + rid + "/feedback", method="PUT", data={"rating": "helpful"})
        source = self.call(ROOT + "/sources")["items"][0]["ref"]
        self.post(self.cases, {"question": QUESTION.rstrip("？") + " ?", "abstain": True}, 204)
        self.start(status=409)
        self.approve(source)
        self.start(status=409)
        self.assertEqual([], self.call(JOBS))
        self.approve()
        job = self.start()
        result = wait_job(self.api, self.lib, job)
        self.assertEqual(1, result["job"]["experienceCount"])
        self.assertEqual(1, result["comparisons"][0]["hits"])

    def test_compare_with_real_evidence_no_hit_and_legacy_job(self):
        doc = self.api.upload(
            self.lib, "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。", 201
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        chunk = self.post("/knowledge/search", {"question": QUESTION}, 200)[0]["chunkId"]
        path = self.approve()
        self.post(
            self.cases,
            {"question": QUESTION, "expectedAnswer": "450 元", "expectedChunkIds": [chunk]},
            204,
        )
        self.post(self.cases, {"question": "火星上有水吗？", "abstain": True}, 204)
        url = self.start()
        report = wait_job(self.api, self.lib, url)
        self.assertEqual("completed", report["job"]["status"])
        self.assertEqual(4, report["job"]["total"])
        rows = report["results"]
        self.assertEqual([False, True, True, False], [r["assisted"] for r in rows])
        self.assertEqual([0, 1, 0, 0], [r["experienceHits"] for r in rows])
        self.assertEqual(4, len({r["runId"] for r in rows}))
        self.assertFalse(report["summaries"])
        (stats,) = report["comparisons"]
        decision = stats["acceptance"]
        self.assertEqual("inconclusive", decision["status"])
        self.assertEqual(
            ["sample"],
            [
                r["code"]
                for r in decision["checks"]
                if not r["met"] and r["code"] in ("complete", "sample", "hits")
            ],
        )
        self.assertEqual(2, stats["measured"])
        self.assertEqual(1, stats["hits"])
        self.assertEqual(2, stats["tokenPairs"])
        for key, assisted in [("baseline", False), ("assisted", True)]:
            arm = [r for r in rows if r["assisted"] == assisted]
            self.assertEqual(
                sum(r["score"]["passed"] for r in arm) / 2, stats[key]["metrics"]["passRate"]
            )
            self.assertEqual(1, stats[key]["hitRate"])
            self.assertEqual(
                sum(r["inputTokens"] + r["outputTokens"] for r in arm) / 2,
                stats[key]["averageTokens"],
            )
            for r in arm:
                trace = self.call("/chat/runs/" + r["runId"])
                self.assertTrue(trace["evaluation"])
                self.assertEqual(assisted, "experience" in [s["stage"] for s in trace["spans"]])
                self.assertEqual(r["experienceHits"], len(trace["experiences"]))
        self.assertEqual(0, self.call(path)["useCount"])
        self.assertIsNone(self.call(path)["lastUsedAt"])
        self.assertEqual(0, self.call(DASH)["totals"]["total"])
        self.assertEqual(0, self.call(ROOT + "/sources")["total"])
        other = self.api.call(
            "/libraries", method="POST", status=201, data={"name": "隔离-" + uuid.uuid4().hex[:8]}
        )["id"]
        self.api.call(url, library=other, status=404)
        self.post(path + "/review", {"version": 2, "action": "disable"}, 200)
        self.assertEqual(report, self.call(url))
        old = self.post(JOBS, {"datasetId": self.dataset, "strategies": ["hybrid"]}, 202)
        legacy = wait_job(self.api, self.lib, JOBS + "/" + old["id"])
        self.assertEqual([], legacy["comparisons"])
        self.assertEqual(2, legacy["job"]["total"])
        self.assertIsNone(legacy["job"]["experienceThreshold"])
        self.assertEqual(1, len(legacy["summaries"]))

    def test_frozen_pool_change_stops_work_and_ignores_incomplete_pairs(self):
        path = self.approve()
        for _ in range(5):
            self.post(self.cases, {"question": QUESTION, "abstain": True}, 204)
        job = self.start()
        self.post(path + "/review", {"action": "disable", "version": 2}, 200)
        report = wait_job(self.api, self.lib, job)
        self.assertEqual("failed", report["job"]["status"])
        self.assertIn("经验", report["job"]["message"])
        self.assertEqual("inconclusive", report["comparisons"][0]["acceptance"]["status"])
        self.assertEqual(0, report["comparisons"][0]["measured"])
        self.assertIsNone(report["comparisons"][0]["baseline"]["metrics"]["passRate"])

    def test_multiple_strategies_and_no_match(self):
        self.approve()
        self.post(self.cases, {"question": "火星上有水吗？", "abstain": True}, 204)
        modes = ["hybrid", "rerank", "rewrite", "rewrite_rerank"]
        job = self.start(modes)
        report = wait_job(self.api, self.lib, job)
        self.assertEqual(8, report["job"]["done"])
        self.assertEqual(modes, [c["strategy"] for c in report["comparisons"]])
        for c in report["comparisons"]:
            self.assertEqual("inconclusive", c["acceptance"]["status"])
            self.assertEqual(0, c["hits"])
            self.assertEqual(1, c["measured"] + c["failed"] + c["fallback"])
            # Even without documents, an explicit rewrite still calls the model.
            if "rewrite" in c["strategy"] and c["measured"]:
                self.assertEqual(1, c["tokenPairs"])
                self.assertGreater(c["assisted"]["averageTokens"], 0)
            else:
                self.assertEqual(0, c["tokenPairs"])
                self.assertIsNone(c["assisted"]["averageTokens"])
            self.assertIsNone(c["assisted"]["hitRate"])
            self.assertIsNone(c["assisted"]["citationMatchRate"])


if __name__ == "__main__":
    unittest.main()
