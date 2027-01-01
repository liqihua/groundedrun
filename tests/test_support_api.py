"""End-to-end support routing checks on a disposable API. These prompts are not scored as public issues."""
import os
import unittest
import uuid

from test_agent_stream import RUNS, TOOLS, stream
from test_document_locations import upload, wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class SupportApiTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call("/libraries", method="POST", status=201,
                                 data={"name": "操作指引-" + uuid.uuid4().hex[:10]})["id"]
        self.body = "在应用的通知设置中点击开启消息推送。"
        self.question = "如何在应用中开启消息推送？"
        self.doc = self.api.upload(self.lib, "# 通知设置\n" + self.body, 201)["documentId"]
        wait_version(self.api, self.lib, self.doc, 1)

    def run_task(self, text):
        events = list(stream(self.api, self.lib, text, maxModelCalls=0))
        self.assertEqual("done", events[-1][0])
        answer = events[-1][1]
        run = self.api.call(RUNS + "/" + answer["runId"], library=self.lib)["run"]
        self.assertEqual(run["status"], answer["status"])
        self.assertEqual(0, run["startedCalls"])
        return run, answer

    def test_same_title_only_quotes_published_answer_body(self):
        title = "启用应用通知后无法收到提醒"
        versions = f"/knowledge/documents/{self.doc}/versions"
        instruction = "请检查手机系统的通知权限。"
        raw = f"# 排查\n\n## 2.1 {title}\n\n{instruction}\n\n## 其他问题\n\n请重新创建会话。"
        updated = upload(self.api, self.lib, "policy.md", raw.encode(), path=versions)
        wait_version(self.api, self.lib, self.doc, 2)
        question = "[Bug]: " + title

        def ask(text):
            return self.api.ask(self.lib, str(uuid.uuid4()), question=text, experience=False, rerank=False)

        answer = ask(question)
        self.assertEqual("completed", answer["status"])
        self.assertIn("仍需核实", answer["answer"])
        self.assertNotIn("创建会话", answer["answer"])
        citation, = answer["citations"]
        self.assertEqual(instruction, citation["excerpt"])
        self.assertEqual(updated["versionId"], citation["source"]["versionId"])
        audit = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
        self.assertEqual(question, audit["run"]["question"])
        self.assertEqual(title, audit["searches"][0]["query"])
        self.assertEqual("insufficient", ask(question + "且应用崩溃")["status"])
        upload(self.api, self.lib, "policy.md", ("# " + title).encode(), path=versions)
        wait_version(self.api, self.lib, self.doc, 3)
        other = ask(question)
        self.assertEqual("insufficient", other["status"])
        self.assertFalse(other["citations"])

    def test_route_and_disabled_search(self):
        run, result = self.run_task(self.question)
        self.assertEqual(("DOCUMENT_GUIDANCE", "completed"), (run["routeReason"], run["status"]))
        self.assertIn(self.body, result["answer"])
        self.assertEqual(["searchKnowledge"], [step["tool"] for step in result["steps"]])
        hit = result["steps"][0]["items"][0]
        self.assertEqual((self.doc, 1), (hit["documentId"], hit["version"]))
        run, result = self.run_task("应用消息推送报错")
        self.assertEqual(("SYMPTOM_LOOKUP", "partial"), (run["routeReason"], run["status"]))
        self.assertIn("脱敏", result["answer"])
        self.api.call(TOOLS + "/searchKnowledge", method="PUT", library=self.lib, status=204, data={"enabled": False})
        run, result = self.run_task(self.question)
        self.assertEqual("no_tools", run["status"])
        self.assertEqual([], result["steps"])

    def test_guide_quotes_only_verified_text_and_rejects_unknown_option(self):
        answer = self.api.ask(self.lib, str(uuid.uuid4()), question=self.question, experience=False, rerank=False)
        self.assertEqual("completed", answer["status"])
        self.assertIn(self.body, answer["answer"])
        self.assertIn("[1]", answer["answer"])
        citation, = answer["citations"]
        self.assertEqual(self.doc, citation["source"]["documentId"])
        self.assertEqual(self.body, citation["excerpt"])
        other = self.api.ask(self.lib, str(uuid.uuid4()), question="应用如何开启“定时重发”消息推送？",
                             experience=False, rerank=False)
        self.assertEqual("insufficient", other["status"])
        self.assertFalse(other["citations"])


if __name__ == "__main__":
    unittest.main()
