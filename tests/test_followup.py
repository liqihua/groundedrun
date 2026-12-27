"""Check the live SSE path with a real model, a reviewed hint and independent source chunks."""

import os
import unittest
import uuid

from evaluate_retrieval import corpus
from test_experience_recall import HOTEL, QUESTION, ROOT, wait_index, wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class FollowUpTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])

    def approve_hint(self):
        item = self.api.call(
            ROOT, library=self.lib, method="POST", data={"content": HOTEL}, status=201
        )
        path = ROOT + "/" + item["id"]
        self.api.call(
            path + "/review",
            library=self.lib,
            method="POST",
            data={"action": "approve", "version": 1},
        )
        wait_index(self.api, self.lib, path)

    def follow_up(self, thread, question):
        result = self.api.ask(self.lib, thread, question=question, experience=True)
        detail = self.api.call("/chat/runs/" + result["runId"], library=self.lib)
        self.assertEqual(1, len(detail["experiences"]))
        self.assertEqual("qa-11-followup-v1", detail["metrics"]["promptVersion"])
        self.assertEqual(result["citations"], detail["run"]["citations"])
        self.assertTrue(
            any("追问核验" in s["summary"] for s in detail["spans"] if s["stage"] == "review")
        )
        return result

    def test_switch_cities_with_experience(self):
        self.lib, chunks = corpus(self.api, None)
        self.approve_hint()
        thread = str(uuid.uuid4())
        self.api.ask(self.lib, thread, question=QUESTION, experience=True)
        for question, heading, amount in [
            ("那广州呢？", "广州住宿", "500"),
            ("那上海呢？", "上海住宿", "600"),
            ("广州呢？", "广州住宿", "500"),
        ]:
            with self.subTest(question=question):
                result = self.follow_up(thread, question)
                self.assertEqual("completed", result["status"], result["answer"])
                self.assertIn(amount, result["answer"])
                self.assertNotIn("450", result["answer"])
                (citation,) = result["citations"]
                self.assertEqual(chunks[heading], citation["source"]["chunkId"])
                self.assertEqual(1, citation["source"]["versionNumber"])
                self.assertIn(amount, citation["excerpt"])

    def test_missing_city_wrong_expense_and_missing_amount(self):
        self.lib = self.api.call(
            "/libraries", method="POST", status=201, data={"name": "追问-" + uuid.uuid4().hex[:10]}
        )["id"]
        doc = self.api.upload(
            self.lib,
            "# 杭州住宿\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。\n\n"
            "# 广州交通\n广州出差市内交通费上限为每人每天 80 元。\n\n"
            "# 上海住宿\n上海差旅住宿须通过指定渠道预订。",
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        self.approve_hint()
        thread = str(uuid.uuid4())
        self.api.ask(self.lib, thread, question=QUESTION)
        for question in ["那广州呢？", "那上海呢？", "那北京呢？"]:
            with self.subTest(question=question):
                result = self.follow_up(thread, question)
                self.assertEqual("insufficient", result["status"], result["answer"])
                self.assertFalse(result["citations"])


if __name__ == "__main__":
    unittest.main()
