"""End-to-end check for the second search, including the version and library boundary."""
import os
import unittest
import uuid

from test_document_locations import upload, wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class ActiveRecoveryTest(unittest.TestCase):
    intro = "# 队列管理\n\n## 运行要求\n\n| 默认值 | 参数 | 说明 |\n|---|---|---|\n| 100 | Worker 队列长度 | 默认长度，可以更改 |"
    config = "\n\n## 运行环境\n\n启动前请检查磁盘空间。\n\n日志默认保留最近一周的记录。\n\n## 初始化\n\n队列长度等初始化参数统一保存在配置文件 settings.ini 中。\n\n# 队列长度\nQUEUE_LIMIT=100"

    def library(self):
        return self.api.call("/libraries", method="POST", status=201,
                             data={"name": "主动补查-" + uuid.uuid4().hex[:10]})["id"]

    def ask(self):
        answer = self.api.ask(self.lib, str(uuid.uuid4()), question="如何修改 Worker 队列长度？",
                              experience=False, rewrite=False, rerank=False)
        audit = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
        self.assertEqual(audit["run"]["answer"], answer["answer"])
        self.assertEqual(audit["run"]["citations"], answer["citations"])
        self.assertLessEqual(len(audit["searches"]), 2)
        return audit

    def test_refresh_publication_on_second_search(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib, other = self.library(), self.library()
        for library in (other, self.lib):
            doc = self.api.upload(library, self.intro + self.config, 201)
            wait_version(self.api, library, doc["documentId"], 1)
        audit = self.ask()
        first, extra = audit["searches"]
        self.assertFalse(any(h["number"] for h in first["hits"]))
        recall = extra["trace"]["recall"]
        self.assertEqual("recovery", recall["strategy"])
        self.assertLessEqual(len(recall["candidates"]), 8)
        self.assertEqual(audit["run"]["status"], "completed")
        self.assertIn("settings.ini", audit["run"]["answer"])
        for citation in audit["run"]["citations"]:
            self.assertEqual(doc["versionId"], citation["source"]["versionId"])
            self.assertIn(citation["excerpt"], citation["text"])
        path = "/knowledge/documents/" + doc["documentId"]
        upload(self.api, self.lib, "policy.md", self.intro.encode(), path=path + "/versions")
        wait_version(self.api, self.lib, doc["documentId"], 2)
        incomplete = self.ask()
        self.assertEqual(incomplete["run"]["status"], "insufficient")
        self.assertEqual([], incomplete["run"]["citations"])
        for step in incomplete["searches"]:
            for hit in step["hits"]:
                self.assertEqual(doc["documentId"], hit["source"]["documentId"])
                self.assertEqual(2, hit["source"]["versionNumber"])
        self.api.call(path + "/withdraw", method="POST", library=self.lib, status=204)
        withdrawn = self.ask()
        self.assertEqual("insufficient", withdrawn["run"]["status"])
        self.assertEqual(1, len(withdrawn["searches"]))
