"""Regression tests against a running API. Use an isolated database and storage."""

import json
import math
import os
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor

from test_document_locations import upload, wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class HybridSearchTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call(
            "/libraries",
            method="POST",
            data={"name": "混合检索-" + uuid.uuid4().hex[:10]},
            status=201,
        )["id"]

    def search(self, question, mode):
        return self.api.call(
            "/knowledge/search?explain=true",
            method="POST",
            library=self.lib,
            data={"question": question, "mode": mode},
        )

    def test_fusion_and_exact_identifiers(self):
        self.api.call(
            "/knowledge/search",
            method="POST",
            library=self.lib,
            data={"question": "合同", "mode": "other"},
            status=400,
        )
        self.assertEqual([], self.search("杭州", "hybrid")["hits"])
        doc = self.api.upload(
            self.lib,
            "\n\n".join(
                f"# 结款条款 {i}\n编号GR-2026-{i:03d}合同适用结算规则 {i}，标识 ERR_{1000+i}。"
                for i in range(1, 26)
            ),
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        # The first concurrent readers share a library, including its initial index build.
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(
                pool.map(
                    lambda i: self.search(f"gr-2026-{i:03d} 怎么结算？", "hybrid"), range(1, 5)
                )
            )
        for i, obj in enumerate(results, 1):
            self.assertEqual(1, len(obj["hits"]))
            self.assertIn(f"GR-2026-{i:03d}", obj["hits"][0]["text"])
        for mode in ("bm25", "hybrid", "rerank"):
            self.assertEqual([], self.search("ERR_100 如何处理", mode)["hits"])
            self.assertEqual(1, len(self.search("err_1003", mode)["hits"]))
        for mode in ("vector", "bm25", "hybrid"):
            result = self.search("合同结算", mode)
            hits = result["hits"]
            self.assertEqual(len({hit["chunkId"] for hit in hits}), 5)
            trace = result["trace"]
            self.assertEqual(mode, trace["mode"])
            self.assertGreaterEqual(trace["totalMs"], 0)
            self.assertEqual(mode == "hybrid", trace["fusionMs"] is not None)
            for lane in ("vector", "bm25"):
                enabled = mode in ("hybrid", lane)
                self.assertEqual(20 if enabled else 0, trace[lane + "Count"])
                self.assertEqual(enabled, trace[lane + "Ms"] is not None)
            for i, hit in enumerate(hits, 1):
                r = hit["ranking"]
                self.assertEqual(r["rank"], i)
                self.assertEqual(r["mode"], mode)
                if mode == "hybrid":
                    expected = sum(
                        1 / (60 + rank) for rank in (r["vectorRank"], r["bm25Rank"]) if rank
                    )
                    self.assertAlmostEqual(expected, r["rrfScore"])
                    self.assertAlmostEqual(expected, hit["score"])
                else:
                    self.assertIsNone(r["rrfScore"])
                    self.assertEqual(i, r[mode + "Rank"])
                    self.assertEqual(hit["score"], r[mode + "Score"])

    def test_rerank_order_and_fallback(self):
        empty = self.search("差旅报销", "rerank")
        self.assertEqual(empty["hits"], [])
        self.assertEqual(empty["trace"]["rerank"]["status"], "empty")
        body = "\n\n".join(
            f"# 项目{i}报销\n差旅补贴标准为每天 {i+50} 元。"
            + ("补充说明。" * 180 if i == 4 else "")
            for i in range(15)
        )
        doc = self.api.upload(self.lib, body, 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        plain = self.search("项目4差旅补贴", "hybrid")
        result = self.search("项目4差旅补贴", "rerank")
        trace = result["trace"]["rerank"]
        self.assertIsNone(plain["trace"]["rerank"])
        self.assertEqual(trace["candidates"], 12)
        self.assertGreaterEqual(trace["ms"], 0)
        self.assertIn("MiniLM", trace["model"])
        expected = os.getenv("GROUNDEDRUN_EXPECT_RERANK")
        if expected:
            self.assertEqual(trace["status"], expected)
        else:
            self.assertIn(trace["status"], ("applied", "missing"))
        hits = result["hits"]
        self.assertEqual(len({h["chunkId"] for h in hits}), 5)
        if trace["status"] == "applied":
            scores = [h["score"] for h in hits]
            self.assertEqual(scores, sorted(scores, reverse=True))
        else:
            self.assertEqual(
                [(h["chunkId"], h["score"]) for h in hits],
                [(h["chunkId"], h["score"]) for h in plain["hits"]],
            )
        for i, hit in enumerate(hits, 1):
            ranking = hit["ranking"]
            self.assertEqual(ranking["rank"], i)
            self.assertEqual(ranking["mode"], "rerank")
            self.assertTrue(1 <= ranking["rrfRank"] <= 12)
            if ranking["rrfRank"] <= 5:
                prior = plain["hits"][ranking["rrfRank"] - 1]
                self.assertEqual(hit["chunkId"], prior["chunkId"])
                self.assertEqual(ranking["rrfScore"], prior["score"])
            if trace["status"] == "applied":
                self.assertTrue(math.isfinite(ranking["rerankScore"]))
                self.assertEqual(hit["score"], ranking["rerankScore"])
            else:
                self.assertIsNone(ranking["rerankScore"])
                self.assertEqual(hit["score"], ranking["rrfScore"])

    def test_rerank_chat_trace(self):
        doc = self.api.upload(
            self.lib, "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。", 201
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        thread = str(uuid.uuid4())
        stream = self.api.call(
            f"/chat/threads/{thread}/runs",
            library=self.lib,
            method="POST",
            data={"question": "杭州出差住宿费上限是多少？", "rerank": True},
        ).decode()
        final = stream.strip().split("\n\n")[-1]
        self.assertTrue(final.startswith("event:done\n"))
        answer = json.loads(final.split("data:", 1)[1])
        self.assertEqual(answer["status"], "completed")
        detail = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
        self.assertEqual(answer["citations"], detail["run"]["citations"])
        self.assertEqual(answer["citations"][0]["source"]["versionId"], doc["versionId"])
        for step in detail["searches"]:
            self.assertEqual(step["trace"]["mode"], "rerank")
            self.assertIsNotNone(step["trace"]["rerank"])
            self.assertEqual(step["hits"][0]["ranking"]["rrfRank"], 1)
        self.assertEqual(
            answer["citations"][0]["ranking"], detail["searches"][0]["hits"][0]["ranking"]
        )

    def test_replace_and_withdraw_in_nonempty_library(self):
        doc = self.api.upload(self.lib, "原版本的设备型号是 AX-410D。", 201)
        other = upload(self.api, self.lib, "other.txt", "第二份设备手册 AX-411D。".encode())
        wait_version(self.api, self.lib, doc["documentId"], 1)
        wait_version(self.api, self.lib, other["documentId"], 1)
        path = "/knowledge/documents/" + doc["documentId"]
        for mode in ("bm25", "hybrid", "rerank"):
            hits = self.search("AX-410D", mode)["hits"]
            self.assertEqual([doc["versionId"]], [hit["source"]["versionId"] for hit in hits])
        upload(
            self.api, self.lib, "policy.md", "当前设备型号是 AX-410B。".encode(), path + "/versions"
        )
        wait_version(self.api, self.lib, doc["documentId"], 2)
        for mode in ("bm25", "hybrid", "rerank"):
            self.assertFalse(self.search("AX-410D", mode)["hits"])
            self.assertEqual(2, self.search("AX-410B", mode)["hits"][0]["source"]["versionNumber"])
        self.api.call(path + "/withdraw", method="POST", library=self.lib, status=204)
        for mode in ("vector", "bm25", "hybrid", "rerank"):
            hits = self.search("设备型号", mode)["hits"]
            self.assertEqual([other["versionId"]], [hit["source"]["versionId"] for hit in hits])
        self.assertFalse(self.search("AX-410B", "hybrid")["hits"])
