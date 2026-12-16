"""Evaluation and quality checks against a disposable API and database."""

import json
import os
import secrets
import time
import unittest
import uuid

from test_document_locations import wait_version
from test_library_access import Client

SETS = "/chat/evaluation/datasets"
JOBS = "/chat/evaluation/jobs"
DASH = "/chat/quality/dashboard"


def wait_job(api, library, job):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        report = api.call(job, library=library)
        if report["job"]["status"] not in ("queued", "running"):
            return report
        time.sleep(0.4)
    raise AssertionError(report["job"])


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class EvaluationTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.library = self.new_library()
        self.dataset = self.call(SETS, method="POST", data={"name": "验收集"}, status=201)["id"]
        self.path = SETS + "/" + self.dataset
        self.cases = self.path + "/cases"

    def new_library(self):
        return self.api.call(
            "/libraries", method="POST", data={"name": "评测-" + uuid.uuid4().hex[:10]}, status=201
        )["id"]

    def call(self, path, **options):
        return self.api.call(path, library=self.library, **options)

    def start(self, modes, status=202):
        response = self.call(
            JOBS,
            method="POST",
            data={"datasetId": self.dataset, "strategies": modes},
            status=status,
        )
        if status == 202:
            return JOBS + "/" + response["id"]

    def upload(self, filename, text, status=200):
        boundary = uuid.uuid4().hex
        data = (
            f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"'
            f"\r\nContent-Type: application/octet-stream\r\n\r\n{text}\r\n--{boundary}--\r\n"
        ).encode()
        return self.call(
            self.path + "/import",
            method="POST",
            data=data,
            content_type=f"multipart/form-data; boundary={boundary}",
            status=status,
        )

    def test_atomic_import_edits_and_cancellation(self):
        self.start(["hybrid"], 400)
        item = {"question": "杭州住宿费？", "expectedAnswer": "450 元"}
        for invalid in [
            None,
            {"question": " "},
            {**item, "abstain": True},
            {**item, "expectedChunkIds": [str(uuid.uuid4())]},
        ]:
            self.upload("cases.json", json.dumps([item, invalid]), 400)
        self.upload("cases.csv", "question,abstain\n问题,true\n问题二,yes", 400)
        self.upload("cases.json", json.dumps([{**item, "extra": 1}]), 400)
        self.assertEqual([], self.call(self.cases))
        self.assertEqual(1, self.upload("cases.json", json.dumps([item]))["imported"])
        csv = '\ufeffquestion,context,expectedAnswer,abstain\r\n"交通,限额","杭州\n差旅","80,元",false\r\n'
        self.assertEqual(1, self.upload("cases.csv", csv)["imported"])
        cases = self.call(self.cases)
        self.assertEqual(["杭州", "差旅"], cases[1]["example"]["context"])
        self.assertEqual("80,元", cases[1]["example"]["expectedAnswer"])
        self.call(self.cases + "/" + cases[0]["id"], method="DELETE", status=204)
        self.call(self.path, method="PUT", data={"name": "新名称"}, status=204)
        self.assertEqual("新名称", self.call(SETS)[0]["name"])
        self.upload("many.json", json.dumps([item] * 200), 400)
        self.upload("many.json", json.dumps([item] * 50))
        for invalid in [["hybrid", "hybrid"], [], ["unknown"]]:
            self.start(invalid, 400)
        job = self.start(["hybrid", "rerank"])
        self.start(["hybrid"], 409)
        self.call(self.path, method="DELETE", status=409)
        self.call(job + "/cancel", method="POST", status=204)
        self.assertEqual("cancelled", self.call(job)["job"]["status"])
        self.call(job + "/cancel", method="POST", status=409)
        self.call(self.path, method="DELETE", status=204)
        self.assertEqual([], self.call(SETS))
        self.assertEqual("新名称", self.call(job)["job"]["name"])
        self.call(self.cases, status=404)

    def test_refusal_and_empty_dashboard(self):
        self.call(DASH + "?days=91", status=400)
        self.call(
            self.cases,
            method="POST",
            data={"question": "去火星的差旅费？", "abstain": True},
            status=204,
        )
        job = self.start(["hybrid", "rerank"])
        report = wait_job(self.api, self.library, job)
        self.assertEqual("completed", report["job"]["status"])
        self.assertEqual(2, len(report["results"]))
        for scores in report["summaries"]:
            self.assertEqual(1, scores["refusalAccuracy"])
            self.assertEqual(1, scores["passRate"])
            self.assertIsNone(scores["recall"])
            self.assertIsNone(scores["citationPrecision"])
        self.assertEqual([], self.call("/chat/threads"))
        dash = self.call(DASH + "?days=30")
        self.assertEqual(30, len(dash["trend"]))
        self.assertEqual(0, dash["totals"]["total"])
        self.assertIsNone(dash["totals"]["averageMs"])
        self.assertEqual([], dash["slow"])

    def test_feedback_snapshot_and_isolation(self):
        doc = self.api.upload(
            self.library, "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。", 201
        )
        wait_version(self.api, self.library, doc["documentId"], 1)
        question = "杭州出差住宿费上限是多少？"
        hits = self.call("/knowledge/search", method="POST", data={"question": question})
        chunk = hits[0]["chunkId"]
        targets = SETS + "/targets?ids=" + chunk
        self.assertEqual(doc["versionId"], self.call(targets)[0]["versionId"])
        other = self.new_library()
        self.assertEqual([], self.api.call(targets, library=other))
        answer = self.api.ask(self.library, str(uuid.uuid4()))
        origin = self.cases + "?originRunId=" + answer["runId"]
        example = {"question": question, "expectedChunkIds": [chunk], "expectedAnswer": "450 元"}
        self.call(origin, method="POST", data=example, status=404)
        self.call(
            "/chat/runs/" + answer["runId"] + "/feedback",
            method="PUT",
            data={
                "rating": "unhelpful",
                "reason": "incomplete",
                "correction": "450 元",
                "chunkId": chunk,
            },
        )
        self.call(origin, method="POST", data=example, status=204)
        case = self.call(self.cases)[0]
        self.assertEqual(answer["runId"], case["originRunId"])
        before = self.call(DASH)
        self.assertEqual(1, before["totals"]["hit"])
        self.assertEqual(1, before["totals"]["rated"])
        self.assertEqual([{"name": "incomplete", "count": 1}], before["reasons"])
        self.assertEqual(answer["runId"], before["slow"][0]["runId"])
        self.assertEqual(1, sum(day["unhelpful"] for day in before["trend"]))
        job = self.start(["hybrid", "rerank"])
        self.call(
            self.cases + "/" + case["id"],
            method="PUT",
            data={**example, "expectedAnswer": "更新后的答案"},
            status=204,
        )
        self.assertNotEqual(case["id"], self.call(self.cases)[0]["id"])
        report = wait_job(self.api, self.library, job)
        self.assertEqual("completed", report["job"]["status"])
        self.assertEqual(2, report["job"]["done"])
        self.assertEqual(2, len(report["results"]))
        self.assertEqual(1, report["summaries"][0]["mrr"])
        self.assertEqual(1, report["summaries"][0]["recall"])
        self.assertEqual(before, self.call(DASH))
        self.assertEqual(1, len(self.call("/chat/threads")))
        self.assertEqual(1, self.call("/chat/runs")["total"])
        for result in report["results"]:
            self.assertEqual(case["example"], result["example"])
            run = "/chat/runs/" + result["runId"]
            detail = self.call(run)
            self.assertTrue(detail["evaluation"])
            self.assertEqual(result["strategy"], detail["metrics"]["searchMode"])
            self.assertTrue(detail["spans"])
            thread = "/chat/threads/" + detail["run"]["threadId"]
            self.call(thread, status=404)
            self.call(thread + "/runs", method="POST", data={"question": question}, status=404)
            self.call(run + "/feedback", method="PUT", data={"rating": "helpful"}, status=404)
        reader = Client(os.environ["GROUNDEDRUN_TEST_API"])
        user = "eval" + uuid.uuid4().hex[:10]
        reader.sign_in(user, secrets.token_urlsafe(24), register=True)
        members = f"/libraries/{self.library}/members"
        self.api.call(members, method="PUT", data={"username": user, "role": "READER"}, status=204)
        for private in (job, run, self.cases):
            self.api.call(private, library=other, status=404)
            reader.call(private, library=self.library, status=404)
        for path in (JOBS, SETS):
            self.assertEqual([], reader.call(path, library=self.library))
        self.assertEqual(0, reader.call(DASH, library=self.library)["totals"]["total"])
        self.api.call(members + "/" + user, method="DELETE", status=204)
        for path in (DASH, job, self.cases):
            reader.call(path, library=self.library, status=403)
        self.call(
            "/knowledge/documents/" + doc["documentId"] + "/withdraw", method="POST", status=204
        )
        self.assertTrue(self.call(self.cases)[0]["stale"])
        self.start(["hybrid"], 409)
        self.assertEqual(report, self.call(job))


if __name__ == "__main__":
    unittest.main()
