"""Standalone instructions in a disposable library, independent of public issue labels."""
import os
import unittest
import uuid

from test_document_locations import upload, wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class SemanticEvidenceTest(unittest.TestCase):
    book = "# 货运指南\n\n## 预约\n\n打开排期页面，点击预约货位。"
    second = "## 签收\n\n在交接页选择签收货单。"
    question = "如何预约货位和签收货单？"

    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call("/libraries", method="POST", status=201,
                                 data={"name": "语义核验-" + uuid.uuid4().hex[:12]})["id"]

    def publish(self, raw):
        doc = upload(self.api, self.lib, uuid.uuid4().hex + ".md", raw.encode())
        wait_version(self.api, self.lib, doc["documentId"], 1)
        return doc

    def ask(self, question):
        answer = self.api.ask(self.lib, str(uuid.uuid4()), question=question,
                              experience=False, rewrite=False, rerank=False)
        audit = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
        self.assertEqual("qa-19.5-guide-v8", audit["metrics"]["promptVersion"])
        self.assertEqual(audit["run"]["status"], answer["status"])
        self.assertEqual(audit["run"]["citations"], answer["citations"])
        return audit

    def refuse(self, question):
        audit = self.ask(question)
        self.assertEqual("insufficient", audit["run"]["status"])
        self.assertEqual([], audit["run"]["citations"])
        review, = [s for s in audit["spans"] if s["stage"] == "review"]
        self.assertFalse(review["inputTokens"], "ineligible combinations should not invoke the model")

    def test_two_chapters_in_source_order(self):
        doc = self.publish(self.book + "\n\n" + self.second)
        audit = self.ask(self.question)
        run = audit["run"]
        self.assertEqual("completed", run["status"])
        first, last = run["citations"]
        self.assertEqual([1, 2], [first["number"], last["number"]])
        self.assertLess(first["source"]["ordinal"], last["source"]["ordinal"])
        self.assertNotEqual(first["source"]["heading"], last["source"]["heading"])
        for c, raw in [(first, self.book), (last, self.second)]:
            self.assertEqual(doc["versionId"], c["source"]["versionId"])
            self.assertIn(c["excerpt"], raw)
            self.assertIn(f'{c["excerpt"]} [{c["number"]}]', run["answer"])

    def test_missing_step_cannot_be_borrowed_from_another_document(self):
        self.publish(self.book)
        self.refuse(self.question)
        self.publish(self.second)
        self.refuse(self.question)

    def test_separate_paragraphs_and_parameter(self):
        self.publish("# 轮班通知\n\n点击通知菜单，选择轮班通知。\n\n将提醒周期设置为每天并保存。")
        run = self.ask("如何配置轮班通知的提醒周期？")["run"]
        self.assertEqual("completed", run["status"])
        self.assertEqual(2, len(run["citations"]))
        self.assertIn("点击通知菜单", run["answer"])
        self.assertIn("设置为每天", run["answer"])

    def test_effect_is_not_an_instruction(self):
        self.publish("# 预约提醒\n\n货位开启预约提醒后，所有审计数据将持续保留。")
        self.refuse("如何给货位开启预约提醒？")

    def test_contradictory_scope(self):
        self.publish("# 仓库\n\n选择自动分拣按钮可以开启仓库自动分拣。\n\n此版本已不支持仓库自动分拣。")
        self.refuse("能否支持仓库自动分拣？")
