"""Check the live SSE path with a real model, a reviewed hint and independent source chunks."""

import os
import unittest
import uuid

from evaluate_reliability import (
    CASES,
    DOCUMENT,
    EXTRA_CASES,
    EXTRA_DOCUMENT,
    HINTS,
    POWER,
    summarize,
    validate,
)
from evaluate_retrieval import corpus
from test_experience_recall import HOTEL, QUESTION, ROOT, wait_index, wait_version
from test_library_access import Client


class ReliabilityCasesTest(unittest.TestCase):
    def test_distinct_questions_and_valid_labels(self):
        self.assertEqual(60, len(CASES))
        self.assertEqual(60, len({(tuple(h), q) for group, h, q, *_ in CASES}))
        self.assertEqual(8, len({group for group, *_ in CASES}))
        self.assertEqual(10, sum(not targets for *_, targets in CASES))
        for group, history, question, expected, targets in CASES:
            self.assertLessEqual(len(history), 4)
            self.assertTrue(question)
            self.assertTrue(all(label in DOCUMENT for label in targets))
            self.assertTrue(not expected or any(expected in DOCUMENT[t] for t in targets), question)
        for hint in HINTS:
            self.assertNotRegex(hint["guidance"], r"\d")

    def test_extra_suite_and_cli_rejects_incomplete_or_failed_checks(self):
        count = len(EXTRA_CASES)
        self.assertEqual(14, count)
        self.assertEqual(count, len({q for _, _, q, *_ in EXTRA_CASES}))
        self.assertEqual(6, sum(not labels for *_, labels in EXTRA_CASES))
        for _, _, question, expected, labels in EXTRA_CASES:
            self.assertTrue(
                not expected or any(expected in EXTRA_DOCUMENT[t] for t in labels), question
            )

        stats = {"strategy": "hybrid", "measured": count, "failed": 0}
        report = {
            "job": {"status": "completed", "total": count * 2},
            "results": [{"score": {"passed": True, "fallback": False}} for _ in range(count * 2)],
            "comparisons": [stats],
        }
        validate(report, "extra", "hybrid", False)
        for decision in [
            None,
            {"status": "pending"},
            {"status": "inconclusive"},
            {"status": "failed", "checks": [{"code": "cost", "met": False}]},
            {"status": "passed", "checks": []},
        ]:
            stats["acceptance"] = decision
            with self.assertRaises(SystemExit):
                validate(report, "extra", "hybrid", True)
        stats["acceptance"] = {
            "status": "passed",
            "version": "test",
            "checks": [{"code": "cost", "met": True}],
        }
        validate(report, "extra", "hybrid", strict=True)
        report["results"][-1] = {
            "runId": "sample-run",
            "score": {"passed": False, "fallback": False},
        }
        validate(report, "extra", "hybrid", True)
        with self.assertRaisesRegex(SystemExit, "sample-run"):
            validate(report, "extra", "hybrid", strict=True)
        report["results"].pop()
        with self.assertRaises(SystemExit):
            validate(report, "extra", "hybrid", True)

    def test_summary_requires_comparable_pairs_and_actual_hint_hits(self):
        def row(key, assisted, passed, stage=None, hits=0):
            return {
                "caseId": key,
                "runId": key + str(assisted),
                "assisted": assisted,
                "experienceHits": hits,
                "group": "换城市",
                "score": {
                    "status": "failed" if stage == "execution" else "completed",
                    "fallback": stage == "rewrite",
                    "passed": passed,
                    "diagnosis": {"stage": stage} if stage else None,
                },
            }

        rows = [row(key, False, True) for key in ["risk", "miss", "fallback", "error", "pending"]]
        rows += [
            row("risk", True, False, "review", 1),
            row("miss", True, False),
            row("fallback", True, True, "rewrite", 1),
            row("error", True, False, "execution", 1),
        ]
        for r in rows:
            r["trace"] = {"modelSteps": [{"stage": "rewrite"}] if r["experienceHits"] else []}
            r["inputTokens"] = 50
            r["outputTokens"] = None if r["assisted"] and r["caseId"] == "miss" else 20
        result = summarize(rows)
        self.assertEqual(
            {"measured": 2, "withHints": 1, "rewrites": 1, "withTokens": 1, "totalTokens": 70},
            result["usage"]["assisted"],
        )
        self.assertEqual(
            {"measured": 2, "excluded": 2, "offPassed": 2, "onPassed": 0, "risks": ["riskTrue"]},
            result["groups"]["换城市"],
        )
        self.assertEqual({"review": 1, "manual": 1, "rewrite": 1, "execution": 1}, result["issues"])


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
        self.assertEqual([], detail["experiences"])
        self.assertIsNone(detail["rewrite"])
        spans = detail["spans"]
        self.assertFalse(any(s["stage"] == "rewrite" for s in spans))
        self.assertIn(("experience", "skipped"), [(s["stage"], s["status"]) for s in spans])
        self.assertEqual("qa-11.4-context-v1", detail["metrics"]["promptVersion"])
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

    def test_change_city_then_item_and_return_two_citations(self):
        self.lib, chunks = corpus(self.api, None, DOCUMENT)
        self.approve_hint()
        thread = str(uuid.uuid4())
        turns = [
            ("杭州出差住宿费是多少？", "杭州", ["住宿费"], {"杭州住宿": "450"}),
            ("那广州呢？", "广州", ["住宿费"], {"广州住宿": "500"}),
            ("交通费呢？", "广州", ["市内交通费"], {"广州交通": "95"}),
            ("换成上海呢？", "上海", ["市内交通费"], {"上海交通": "100"}),
            (
                "住宿和交通分别是多少？",
                "上海",
                ["住宿费", "市内交通费"],
                {"上海住宿": "600", "上海交通": "100"},
            ),
        ]
        for i, (question, place, items, expected) in enumerate(turns):
            with self.subTest(question=question):
                answer = self.api.ask(self.lib, thread, question=question, experience=True)
                trace = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
                intent = trace["intent"]
                self.assertEqual(
                    (place, items, i > 0), (intent["subject"], intent["items"], intent["inherited"])
                )
                self.assertEqual("completed", answer["status"], answer)
                self.assertEqual(
                    {chunks[k] for k in expected},
                    {c["source"]["chunkId"] for c in answer["citations"]},
                )
                for citation in answer["citations"]:
                    amount = expected[citation["source"]["heading"]]
                    self.assertIn(amount, citation["excerpt"])
                    self.assertIn(amount, answer["answer"])
                if i:
                    queries = [s["query"] for s in trace["searches"]]
                    self.assertTrue(set(intent["queries"]).issubset(queries))
                    self.assertIn(question, queries)
        # A new topic must replace the travel frame even when rewriting is off.
        for i, question in enumerate([POWER, "那 AX-410D 呢？", "它的电源要多少瓦？"]):
            answer = self.api.ask(self.lib, thread, question=question)
            run = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
            self.assertEqual("AX-410D" if i else "AX-410B", run["intent"]["subject"])
            self.assertEqual(i > 0, run["intent"]["inherited"])
            self.assertEqual([], run["intent"]["items"])
            self.assertNotIn("上海", run["searches"][0]["query"])
            if i:
                self.assertIn("90", answer["answer"])
                self.assertEqual(chunks["产品青峰"], answer["citations"][0]["source"]["chunkId"])

    def test_quote_verification_and_similar_but_unanswerable_questions(self):
        self.lib, chunks = corpus(self.api, None, DOCUMENT)
        self.approve_hint()
        thread = str(uuid.uuid4())
        for question, source, phrase in [
            ("合同 GR-2026-001 的付款条件是什么？", "合同甲", "30 天"),
            ("GR-2025-001 呢？", "合同丁", "七天"),
            ("增值税发票的抬头怎么填？", "发票抬头", "公司全称"),
            ("恢复数据库前应先确认什么？", "数据恢复", "备份日期"),
            ("杭州出差每天发多少伙食补助？", "杭州餐补", "120"),
        ]:
            with self.subTest(question=question):
                run = self.api.ask(self.lib, thread, question=question, experience=True)
                self.assertEqual("completed", run["status"], run)
                (citation,) = run["citations"]
                self.assertEqual(chunks[source], citation["source"]["chunkId"])
                self.assertIn(phrase, citation["excerpt"])
                self.assertIn(phrase.replace(" ", ""), run["answer"].replace(" ", ""))
                self.assertFalse(citation["excerpt"].startswith("#"))
                trace = self.api.call("/chat/runs/" + run["runId"], library=self.lib)
                self.assertFalse(trace["experiences"])
                self.assertIsNone(trace["rewrite"])

        for question in [
            "合同 GR-2026-001 的违约金是多少？",
            "型号 AX-410B 的电池容量是多少？",
            "恢复数据库前谁负责审批？",
            "发票抬头的税号是多少？",
        ]:
            with self.subTest(question=question):
                result = self.api.ask(
                    self.lib, str(uuid.uuid4()), question=question, experience=True
                )
                self.assertEqual("insufficient", result["status"], result)
                self.assertFalse(result["citations"])

    def test_named_channel_without_experience_or_rewrite(self):
        self.lib, chunks = corpus(self.api, None, DOCUMENT)
        for question, source, channel in [
            ("出差时应通过什么平台预订酒店？", "酒店预订", "商旅平台"),
            ("在哪个系统申请临时工位？", "工位预约", "行政系统"),
        ]:
            with self.subTest(question=question):
                run = self.api.ask(self.lib, str(uuid.uuid4()), question=question)
                self.assertEqual("completed", run["status"], run)
                self.assertIn(channel, run["answer"])
                (citation,) = run["citations"]
                self.assertEqual(chunks[source], citation["source"]["chunkId"])
                self.assertEqual(DOCUMENT[source], citation["excerpt"])
                detail = self.api.call("/chat/runs/" + run["runId"], library=self.lib)
                self.assertIsNone(detail["rewrite"])
                self.assertFalse(detail["experiences"])
                self.assertTrue(any("原文摘录核验" in step["summary"] for step in detail["spans"]))

        for question in ["出差时应通过什么平台预订机票？", "出差时应通过什么平台登记酒店？"]:
            with self.subTest(question=question):
                run = self.api.ask(self.lib, str(uuid.uuid4()), question=question)
                self.assertEqual("insufficient", run["status"])
                self.assertFalse(run["citations"])

    def test_product_name_without_suffix_and_unspecified_channel(self):
        documents = {
            "工位": "临时工位请在 OA 申请。",
            "采购": "采购清单通过指定系统提交。",
            "出行": "机票预订请使用差旅平台。",
        }
        self.lib, chunks = corpus(self.api, None, documents)
        for question, source, name in [
            ("在哪个系统申请临时工位？", "工位", "OA"),
            ("通过哪个平台预订机票？", "出行", "差旅平台"),
        ]:
            with self.subTest(question=question):
                run = self.api.ask(self.lib, str(uuid.uuid4()), question=question)
                self.assertEqual("completed", run["status"], run)
                self.assertIn(name, run["answer"])
                (citation,) = run["citations"]
                self.assertEqual(chunks[source], citation["source"]["chunkId"])
                self.assertEqual(documents[source], citation["excerpt"])

        run = self.api.ask(self.lib, str(uuid.uuid4()), question="通过哪个系统提交采购清单？")
        self.assertEqual("insufficient", run["status"])
        self.assertFalse(run["citations"])

    def test_duration_and_conditions_in_the_cited_sentence(self):
        self.lib, chunks = corpus(self.api, None, DOCUMENT)
        for question, source, condition, period in [
            ("生产环境的快照保留多久？", "云端备份", "生产环境", "十四天"),
            ("没拆封的商品几天内能退货？", "退换货", "未开封", "七天"),
        ]:
            with self.subTest(question=question):
                run = self.api.ask(self.lib, str(uuid.uuid4()), question=question)
                self.assertEqual("completed", run["status"], run)
                (citation,) = run["citations"]
                self.assertEqual(chunks[source], citation["source"]["chunkId"])
                self.assertIn(period, run["answer"])
                self.assertIn(period, citation["excerpt"])
                self.assertIn(condition, citation["excerpt"])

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
