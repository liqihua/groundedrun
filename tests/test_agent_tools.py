"""Read-only diagnostics against an isolated API, its vector store and the configured local model."""

import json
import os
import secrets
import unittest
import uuid

from test_document_locations import upload, wait_version
from test_library_access import Client

TOOLS = "/chat/agent/tools"
RUNS = "/chat/agent/runs"
SYNC = "getSourceSyncStatus"
DOC = "差旅制度.md"


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class AgentToolsTest(unittest.TestCase):
    def setUp(self):
        self.owner = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.owner.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.library()

    def library(self):
        return self.owner.call(
            "/libraries",
            method="POST",
            status=201,
            data={"name": "工具验证-" + uuid.uuid4().hex[:10]},
        )["id"]

    def invoke(self, name, args, status=200, client=None, library=None):
        report = (client or self.owner).call(
            f"{TOOLS}/{name}/invoke",
            method="POST",
            data=args,
            library=library or self.lib,
            status=status,
        )
        (step,) = report["steps"]
        self.assertEqual(1, step["sequence"])
        self.assertGreaterEqual(step["durationMs"], 0)
        return report["runId"], step

    def toggle(self, name, enabled, client=None, status=204):
        (client or self.owner).call(
            TOOLS + "/" + name,
            method="PUT",
            data={"enabled": enabled},
            library=self.lib,
            status=status,
        )

    def broken_revision(self):
        content = "# 杭州差旅\n杭州住宿费上限每晚 450 元。".encode()
        first = upload(self.owner, self.lib, DOC, content)
        doc_id = first["documentId"]
        wait_version(self.owner, self.lib, doc_id, 1)
        upload(
            self.owner,
            self.lib,
            "差旅制度.pdf",
            b"%PDF-invalid",
            f"/knowledge/documents/{doc_id}/versions",
        )
        wait_version(self.owner, self.lib, doc_id, 2, failed=True)
        return first

    def test_catalog_permissions_switches_and_private_audits(self):
        catalog = {t["name"]: t for t in self.owner.call(TOOLS, library=self.lib)}
        self.assertEqual(
            set(catalog),
            {"listDocuments", "getDocumentVersions", "getDocumentStatus", "searchKnowledge", SYNC},
        )
        for item in catalog.values():
            self.assertTrue(item["enabled"])
            self.assertFalse(item["inputSchema"]["additionalProperties"])
            self.assertEqual(2, item["maxCallsPerRun"])
            self.assertGreater(item["timeoutMs"], 0)
        self.assertEqual("OWNER", catalog[SYNC]["minimumRole"])
        Client(self.owner.base).call(TOOLS, library=self.lib, status=401)
        other = self.library()
        for role in ["READER", "EDITOR"]:
            name = "agent" + uuid.uuid4().hex[:10]
            member = Client(self.owner.base)
            member.sign_in(name, secrets.token_urlsafe(24), register=True)
            path = f"/libraries/{self.lib}/members"
            self.owner.call(path, method="PUT", data={"username": name, "role": role}, status=204)
            visible = {t["name"] for t in member.call(TOOLS, library=self.lib)}
            self.assertEqual(set(catalog) - {SYNC}, visible)
            self.toggle("listDocuments", False, member, 403)
            _, denied = self.invoke(SYNC, {"source": ""}, 403, member)
            self.assertEqual("denied", denied["status"])
            rid, _ = self.invoke("listDocuments", {"keyword": "private-needle"}, client=member)
            audit = RUNS + "/" + rid
            history = member.call(audit, library=self.lib)
            self.assertEqual("completed", history["run"]["status"])
            for field in ("model", "modelCalls", "requestedCalls", "meteredCalls", "inputTokens", "outputTokens"):
                self.assertIsNone(history["run"][field])
            self.assertGreaterEqual(history["run"]["durationMs"], 0)
            self.assertNotIn("private-needle", json.dumps(history))
            self.assertNotIn("items", history["steps"][0])
            self.owner.call(audit, library=self.lib, status=404)
            self.owner.call(path + "/" + name, method="DELETE", status=204)
            member.call(audit, library=self.lib, status=403)
        self.toggle("listDocuments", False)
        rid, step = self.invoke("listDocuments", {"keyword": ""}, 409)
        self.assertEqual("disabled", step["status"])
        self.owner.call(RUNS + "/" + rid, library=other, status=404)
        self.invoke("listDocuments", {"keyword": ""}, library=other)
        self.toggle("listDocuments", True)
        self.invoke("listDocuments", {"keyword": ""})

    def test_strict_arguments_and_no_mutating_tools(self):
        for args in [
            {},
            {"query": 1},
            {"query": " "},
            {"query": "x" * 513},
            {"query": "x", "libraryId": self.lib},
            {"query": "x", "username": "admin"},
        ]:
            _, step = self.invoke("searchKnowledge", args, 400)
            self.assertEqual("invalid", step["status"])
        for payload in [b'{"query":"x","query":"y"}', b'{"query":"x"} {}', b"{"]:
            self.owner.call(
                TOOLS + "/searchKnowledge/invoke",
                method="POST",
                library=self.lib,
                data=payload,
                content_type="application/json",
                status=400,
            )
        _, unknown = self.invoke("withdrawDocument", {}, 404)
        self.assertEqual("unknown", unknown["tool"])
        self.toggle("withdrawDocument", True, status=404)
        self.owner.call(RUNS, library=self.lib, method="POST", data={"task": "  "}, status=400)

    def test_version_isolation_ambiguity_and_withdrawal(self):
        first = self.broken_revision()
        doc_id = first["documentId"]
        args = {"document": doc_id}
        _, versions = self.invoke("getDocumentVersions", args)
        self.assertEqual([2, 1], [r["number"] for r in versions["items"]])
        _, status = self.invoke("getDocumentStatus", {"document": "差旅制度"})
        info = status["items"][0]
        self.assertEqual(
            ("failed", 2, 1), (info["parseState"], info["latestVersion"], info["searchableVersion"])
        )
        self.assertNotIn("parseError", info)
        other = self.library()
        for tool in ("getDocumentVersions", "getDocumentStatus"):
            self.invoke(tool, args, 404, library=other)
        search = {"query": "杭州住宿费"}
        _, result = self.invoke("searchKnowledge", search)
        self.assertEqual(first["versionId"], result["items"][0]["versionId"])
        self.assertIn("450 元", result["items"][0]["excerpt"])
        self.assertFalse(self.invoke("searchKnowledge", search, library=other)[1]["items"])
        corrected = upload(
            self.owner,
            self.lib,
            DOC,
            "# 杭州差旅\n杭州住宿费上限每晚 530 元。".encode(),
            f"/knowledge/documents/{doc_id}/versions",
        )
        wait_version(self.owner, self.lib, doc_id, 3)
        _, ready = self.invoke("getDocumentStatus", args)
        self.assertEqual(3, ready["items"][0]["searchableVersion"])
        self.assertIn("索引已就绪", ready["summary"])
        _, latest = self.invoke("searchKnowledge", search)
        self.assertEqual({corrected["versionId"]}, {hit["versionId"] for hit in latest["items"]})
        self.assertIn("530 元", latest["items"][0]["excerpt"])
        self.owner.call(
            f"/knowledge/documents/{doc_id}/withdraw", library=self.lib, method="POST", status=204
        )
        self.assertFalse(self.invoke("searchKnowledge", search)[1]["items"])
        self.assertIn("已下架", self.invoke("getDocumentStatus", args)[1]["summary"])
        upload(self.owner, self.lib, "差旅制度补充.md", "第二份文档".encode())
        _, ambiguous = self.invoke("getDocumentStatus", {"document": "差旅制度"}, 409)
        self.assertEqual("ambiguous", ambiguous["status"])
        self.invoke("getDocumentStatus", {"document": DOC})

    def test_real_agent_diagnoses_an_unpublished_revision(self):
        first = self.broken_revision()
        task = "请查找差旅制度文档，检查版本历史、解析和索引状态，再检索杭州住宿费验证命中版本。"
        run = self.owner.call(RUNS, library=self.lib, method="POST", data={"task": task})
        self.assertEqual("completed", run["status"], run)
        steps = {s["tool"]: s for s in run["steps"]}
        self.assertLessEqual(len(run["steps"]), 6)
        self.assertIn("getDocumentStatus", steps)
        self.assertIn("searchKnowledge", steps)
        self.assertIn("解析失败", run["answer"])
        self.assertIn("当前可检索版本为 V1", run["answer"])
        self.assertEqual(first["versionId"], steps["searchKnowledge"]["items"][0]["versionId"])
        history = self.owner.call(RUNS + "/" + run["runId"], library=self.lib)
        self.assertEqual([s["tool"] for s in run["steps"]], [s["tool"] for s in history["steps"]])
        self.assertTrue(all("items" not in s for s in history["steps"]))
        for name in {t["name"] for t in self.owner.call(TOOLS, library=self.lib)}:
            self.toggle(name, False)
        empty = self.owner.call(RUNS, library=self.lib, method="POST", data={"task": task})
        self.assertEqual(("no_tools", []), (empty["status"], empty["steps"]))


if __name__ == "__main__":
    unittest.main()
