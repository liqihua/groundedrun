"""Exercise the 19.2 chat path with a disposable API, independent of the 18.5 issue corpus."""
import json
import os
import unittest
import uuid

from test_document_locations import wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class AdaptiveRetrievalTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.library = self.create()

    def create(self):
        return self.api.call("/libraries", method="POST", status=201,
                             data={"name": "预约登记-" + uuid.uuid4().hex[:12]})["id"]

    def upload(self, library, raw):
        key = self.api.upload(library, raw, 201)["documentId"]
        wait_version(self.api, library, key, 1)
        return key

    def ask(self, title, rerank=False):
        answer = self.api.ask(self.library, str(uuid.uuid4()), question=title, experience=False,
                              rerank=rerank, rewrite=False)
        audit = self.api.call("/chat/runs/" + answer["runId"], library=self.library)
        self.assertEqual(answer["status"], audit["run"]["status"])
        self.assertEqual(title, audit["run"]["question"])
        for key in ("inputTokens", "outputTokens"):
            self.assertEqual(audit["metrics"][key] or 0, sum(s[key] or 0 for s in audit["spans"]))
        return audit

    def test_bounded_candidate_review_with_and_without_reranker(self):
        raw = "# 货场指南\n\n" + "\n\n".join(f"货位预约的第 {i} 个示例。" for i in range(18))
        raw += "\n\n货位预约需要配置签收提醒，进入发运设置，启用签收提醒并保存。"
        mine = self.upload(self.library, raw)
        other = self.upload(self.create(), "# 货位预约\n配置签收提醒须先打开私有货场。")
        for rerank in (False, True):
            audit = self.ask("货位预约如何配置签收提醒？", rerank)
            step, = audit["searches"]
            trace = step["trace"]
            recall = trace["recall"]
            budget = recall["selection"]
            self.assertEqual("rerank" if rerank else "hybrid", trace["mode"])
            self.assertEqual(rerank, trace["rerank"] is not None)
            self.assertEqual(len(step["hits"]), budget["window"])
            self.assertTrue(5 <= budget["window"] <= 8)
            self.assertTrue(0 < budget["covered"] <= budget["terms"])
            self.assertTrue(1 < len(recall["routes"]) <= 3)
            self.assertEqual(["primary", "focus"], [route["kind"] for route in recall["routes"]])
            self.assertEqual({mine}, {h["source"]["documentId"] for h in step["hits"]})
            self.assertNotIn(other, json.dumps(audit))
            self.assertNotIn("私有货场", json.dumps(audit, ensure_ascii=False))
            selected = recall["candidates"][:budget["window"]]
            self.assertEqual([h["source"]["chunkId"] for h in step["hits"]], [c["chunkId"] for c in selected])
            self.assertTrue(all(c["decision"] in ("accepted", "weak_signal", "review_rejected", "section_cut") for c in selected))
            self.assertTrue(all(c["decision"] == "selection_cut" for c in recall["candidates"][budget["window"]:]))

    def test_no_planning_call_for_empty_library(self):
        detail = self.ask("怎么签收白班放行单？")
        self.assertEqual("insufficient", detail["run"]["status"])
        self.assertNotIn("understanding", [s["stage"] for s in detail["spans"]])
        self.assertIsNone(detail["metrics"]["inputTokens"])

    def test_standalone_planner_and_code_guard(self):
        self.upload(self.library, "# 场地\n\n白班放行单由领班签收。\n\nYX-782 的收货人是仓管员。")
        detail = self.ask("怎么签收白班放行单？")
        stage, = [s for s in detail["spans"] if s["stage"] == "understanding"]
        self.assertEqual("ok", stage["status"])
        self.assertGreater(stage["inputTokens"], 0)
        plan = json.loads(stage["argument"])
        for word in plan["objects"] + plan["actions"] + plan["constraints"]:
            self.assertIn(word, detail["run"]["question"])
        coded = self.ask("YX-782 的收货人是谁？")
        self.assertNotIn("understanding", [s["stage"] for s in coded["spans"]])
        self.assertIsNone(coded["searches"][0]["trace"]["recall"].get("selection"))
