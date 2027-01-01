"""Disposable-service checks for section provenance, incomplete evidence and withdrawal."""
import os
import unittest
import uuid

from test_document_locations import upload, wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class SectionEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.library()

    def library(self):
        return self.api.call("/libraries", method="POST", status=201,
                             data={"name": "章节核验-" + uuid.uuid4().hex[:10]})["id"]

    def ask(self, question):
        data = self.api.ask(self.lib, str(uuid.uuid4()), question=question, experience=False, rerank=False)
        detail = self.api.call("/chat/runs/" + data["runId"], library=self.lib)
        self.assertEqual(data["answer"], detail["run"]["answer"])
        self.assertEqual(data["citations"], detail["run"]["citations"])
        self.assertLessEqual(len(detail["searches"]), 2)
        return detail

    def test_same_version_or_refuse(self):
        heading = "# 项目管理\n\n## 项目导出\n\n"
        save = "项目支持导出为 .pkg 文件。"
        load = "点击【导入项目】并选择 .pkg 文件。"
        other = self.library()
        copy = self.api.upload(other, heading + save + "\n\n## 项目导入\n\n" + load, 201)
        wait_version(self.api, other, copy["documentId"], 1)
        doc = self.api.upload(self.lib, heading + save + "\n\n## 项目导入\n\n" + load, 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        question = "项目支持导出和导入吗？"
        first = self.ask(question)
        self.assertEqual("completed", first["run"]["status"])
        self.assertEqual([save, load], [c["excerpt"] for c in first["run"]["citations"]])
        for citation in first["run"]["citations"]:
            self.assertEqual(doc["versionId"], citation["source"]["versionId"])
            self.assertIn(citation["excerpt"], citation["text"])
        path = "/knowledge/documents/" + doc["documentId"]
        upload(self.api, self.lib, "policy.md", (heading + save).encode(), path=path + "/versions")
        wait_version(self.api, self.lib, doc["documentId"], 2)
        incomplete = self.ask(question)
        self.assertEqual("insufficient", incomplete["run"]["status"])
        self.assertFalse(incomplete["run"]["citations"])
        self.assertEqual(2, len(incomplete["searches"]))
        self.assertEqual("section", incomplete["searches"][-1]["trace"]["recall"]["strategy"])
        for search in incomplete["searches"]:
            for hit in search["hits"]:
                self.assertEqual(doc["documentId"], hit["source"]["documentId"])
                self.assertEqual(2, hit["source"]["versionNumber"])
        self.api.call(path + "/withdraw", method="POST", library=self.lib, status=204)
        withdrawn = self.ask(question)
        self.assertEqual("insufficient", withdrawn["run"]["status"])
        self.assertEqual(1, len(withdrawn["searches"]))
        original = self.api.call("/chat/runs/" + first["run"]["runId"], library=self.lib)
        self.assertEqual(first["run"]["citations"], original["run"]["citations"])

    def test_readable_fields_from_a_new_product_manual(self):
        raw = ("# 云雀手册\n\n## 接入\n\n选择模型提供商为 Lyra，在表单中填写参数。\n\n"
               "显示名称：Orion 平台中展示的名称。\n\n## 资料上传\n\n点击选择文件后即可上传。\n\n"
               "文件格式：CSV、TSV。\n\n## 通知\n\n进入应用设置页面选择通知方式，点击保存。")
        doc = self.api.upload(self.lib, raw, 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for text, required in [
            ("Orion 能否支持 Lyra 模型？", ("Lyra", "Orion")),
            ("如何上传 CSV 文件？", ("选择文件", "CSV")),
            ("在哪里配置通知方式？", ("应用设置页面", "通知方式")),
            ("在哪里配置短信网关？", ()),
            ("如何上传 PDF 文件？", ()),
            ("Orion 是否支持 LyraPlus 模型？", ()),
        ]:
            with self.subTest(text=text):
                result = self.ask(text)["run"]
                self.assertEqual("completed" if required else "insufficient", result["status"])
                for word in required:
                    self.assertIn(word, result["answer"])
                if not required:
                    self.assertFalse(result["citations"])

    def test_refuses_wrong_provider_and_unrelated_form(self):
        raw = ("# 添加模型\n\n选择模型提供商为 Vega，并填写以下信息。\n\n"
               "## 其他产品\n\n显示名称：Orion 平台中展示的名称。")
        doc = self.api.upload(self.lib, raw, 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for q in ("Orion 是否支持 Vega 模型？", "Orion 是否支持 VegaPro 模型？"):
            response = self.ask(q)
            self.assertEqual("insufficient", response["run"]["status"])
            self.assertFalse(response["run"]["citations"])


if __name__ == "__main__":
    unittest.main()
