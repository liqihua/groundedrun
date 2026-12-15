"""Regression tests for personal run history, corrections and stage telemetry."""

import os
import secrets
import unittest
import uuid
from urllib.parse import urlencode

from test_document_locations import wait_version
from test_library_access import Client


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class RunQualityTest(unittest.TestCase):
    def setUp(self):
        self.base = os.environ["GROUNDEDRUN_TEST_API"]
        self.api = Client(self.base)
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.library()

    def library(self):
        return self.api.call(
            "/libraries",
            method="POST",
            data={"name": "质量验证-" + uuid.uuid4().hex[:10]},
            status=201,
        )["id"]

    def page(self, **params):
        return self.api.call("/chat/runs?" + urlencode(params), library=self.lib)

    def upload(self, library):
        doc = self.api.upload(
            library, "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。", 201
        )
        wait_version(self.api, library, doc["documentId"], 1)
        path = f"/knowledge/documents/{doc['documentId']}/versions/{doc['versionId']}"
        return self.api.call(path, library=library)["chunks"][0]["id"]

    def test_trace_and_pagination(self):
        first = self.api.ask(self.lib, str(uuid.uuid4()), question="空库")
        detail = self.api.call("/chat/runs/" + first["runId"], library=self.lib)
        self.assertEqual(first["status"], "insufficient")
        self.assertIsNone(detail["metrics"]["firstTokenMs"])
        self.assertIsNone(detail["metrics"]["inputTokens"])
        self.assertIn(("agent", "skipped"), [(s["stage"], s["status"]) for s in detail["spans"]])
        self.upload(self.lib)
        answer = self.api.ask(self.lib, str(uuid.uuid4()), rewrite=True, rerank=True)
        self.assertEqual("completed", answer["status"])
        detail = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
        metrics = detail["metrics"]
        self.assertTrue(metrics["promptVersion"])
        self.assertEqual(metrics["searchMode"], "rerank")
        self.assertTrue(metrics["rewriteEnabled"])
        self.assertGreaterEqual(metrics["durationMs"], metrics["firstTokenMs"])
        self.assertGreater(metrics["firstTokenMs"], 0)
        spans = detail["spans"]
        self.assertEqual([s["sequence"] for s in spans], list(range(1, len(spans) + 1)))
        self.assertTrue(
            {"context", "rewrite", "retrieval", "review", "agent", "citation"}
            <= {s["stage"] for s in spans}
        )
        for field in ("inputTokens", "outputTokens"):
            self.assertEqual(metrics[field], sum(s[field] or 0 for s in spans) or None)
        for step in detail["searches"]:
            self.assertGreaterEqual(step["trace"]["embeddingMs"], 0)
            self.assertIn(step["step"], [s["step"] for s in spans if s["stage"] == "retrieval"])
        self.assertEqual(self.page(size=1)["total"], 2)
        self.assertEqual(self.page(size=1, page=2)["items"][0]["runId"], first["runId"])
        self.assertEqual(self.page(q="空库", status="insufficient")["total"], 1)
        self.assertEqual(self.page(q=answer["runId"][:8], model=detail["run"]["model"])["total"], 1)
        self.assertEqual(self.page(model="missing")["total"], 0)
        self.assertEqual(self.page(**{"from": detail["run"]["createdAt"]})["total"], 1)
        self.assertEqual(self.page(to=detail["run"]["createdAt"])["total"], 1)
        for bad in ("size=101", "page=0", "feedback=bad", "status=deleted", "from=wrong"):
            self.api.call("/chat/runs?" + bad, library=self.lib, status=400)

    def test_correction_scope_edit_and_withdrawal(self):
        other = self.library()
        reader = Client(self.base)
        name = "reader" + uuid.uuid4().hex[:12]
        reader.sign_in(name, secrets.token_urlsafe(24), register=True)
        self.api.call(
            f"/libraries/{self.lib}/members",
            method="PUT",
            data={"username": name, "role": "READER"},
            status=204,
        )
        thread = str(uuid.uuid4())
        result = reader.ask(self.lib, thread)
        run = "/chat/runs/" + result["runId"]
        link = run + "/feedback"
        # A missing passage may not have been retrieved at all.
        chunk = self.upload(self.lib)
        foreign_chunk = self.upload(other)
        edit = {
            "rating": "unhelpful",
            "reason": "missed",
            "correction": "450 元",
            "note": "请核对",
            "chunkId": chunk,
        }
        for bad in (
            {"rating": "bad"},
            {"rating": "unhelpful"},
            {**edit, "reason": "unknown"},
            {**edit, "rating": "helpful"},
            {**edit, "correction": "x" * 4001},
            {**edit, "note": "x" * 2001},
        ):
            reader.call(link, library=self.lib, method="PUT", data=bad, status=400)
        reader.call(
            link,
            library=self.lib,
            method="PUT",
            data={**edit, "chunkId": foreign_chunk},
            status=404,
        )
        saved = reader.call(link, library=self.lib, method="PUT", data=edit)
        self.assertEqual(saved["source"]["chunkId"], chunk)
        self.assertEqual(saved["source"]["versionNumber"], 1)
        detail = reader.call(run, library=self.lib)
        self.assertEqual(detail["run"]["feedback"], saved)
        self.assertEqual(detail["run"]["answer"], result["answer"])
        self.assertEqual(detail["run"]["citations"], result["citations"])
        self.assertEqual(
            reader.call("/chat/threads/" + thread, library=self.lib)[0]["feedback"], saved
        )
        self.assertEqual(self.page()["total"], 0)
        self.api.call(run, library=self.lib, status=404)
        self.api.call(link, library=self.lib, method="DELETE", status=404)
        self.api.call(link, library=other, method="PUT", data=edit, status=404)
        self.api.call(link, library=self.lib, method="PUT", data=edit, status=404)

        def count(mode):
            return reader.call("/chat/runs?feedback=" + mode, library=self.lib)["total"]

        self.assertEqual(count("unhelpful"), 1)
        for _ in range(2):
            updated = reader.call(link, library=self.lib, method="PUT", data={"rating": "helpful"})
            self.assertIsNone(updated["source"])
            self.assertEqual(updated["correction"], "")
        self.assertEqual(count("helpful"), 1)
        self.assertEqual(count("unhelpful"), 0)
        for _ in range(2):
            reader.call(link, library=self.lib, method="DELETE", status=204)
        self.assertEqual(count("any"), 0)
        self.assertEqual(count("none"), 1)
        self.api.call(f"/libraries/{self.lib}/members/{name}", method="DELETE", status=204)
        reader.call("/chat/runs", library=self.lib, status=403)
        reader.call(link, library=self.lib, method="PUT", data=edit, status=403)
        reader.call(link, library=self.lib, method="DELETE", status=403)
        Client(self.base).call("/chat/runs", library=self.lib, status=401)


if __name__ == "__main__":
    unittest.main()
