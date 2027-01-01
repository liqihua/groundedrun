"""Multi-query ranking, glossary permissions and candidate traces on a disposable server."""
import json
import os
import secrets
import unittest
import uuid

from test_document_locations import wait_version
from test_library_access import Client

TERMS = "/knowledge/retrieval-terms"


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class MultiRecallTest(unittest.TestCase):
    def setUp(self):
        base = os.environ["GROUNDEDRUN_TEST_API"]
        self.owner, self.reader, self.editor = (Client(base) for _ in range(3))
        self.owner.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        suffix = uuid.uuid4().hex[:12]

        def library(name):
            return self.owner.call("/libraries", method="POST", data={"name": name + suffix}, status=201)["id"]

        self.lib, self.other = library("术语"), library("隔离")
        for user, role in [(self.editor, "EDITOR"), (self.reader, "READER")]:
            name = role.lower() + suffix
            user.sign_in(name, secrets.token_urlsafe(24), register=True)
            self.owner.call(f"/libraries/{self.lib}/members", method="PUT",
                            data={"username": name, "role": role}, status=204)

    def search(self, question, mode="hybrid"):
        return self.reader.call("/knowledge/search?explain=true", library=self.lib, method="POST",
                                data={"question": question, "mode": mode})

    def test_glossary_and_trace(self):
        entry = dict(phrase="派驻", target="异地工作", relation="synonym")
        self.reader.call(TERMS, library=self.lib, data=entry, method="POST", status=403)
        self.editor.call(TERMS, library=self.lib, data=dict(entry, target="GR-2026"), method="POST", status=400)
        term = self.editor.call(TERMS, library=self.lib, data=entry, method="POST", status=201)
        self.editor.call(TERMS, library=self.lib, data=entry, method="POST", status=409)
        self.assertEqual([term], self.reader.call(TERMS, library=self.lib))
        self.assertEqual([], self.owner.call(TERMS, library=self.other))
        path = TERMS + "/" + term["termId"]
        self.owner.call(path, library=self.other, method="DELETE", status=404)
        self.reader.call(path, library=self.lib, method="DELETE", status=403)
        text = "\n\n".join(f"# 例子 {i}\n异地工作期间可以申请第 {i} 类临时补贴。" for i in range(25))
        doc = self.editor.upload(self.lib, text, 201)
        wait_version(self.editor, self.lib, doc["documentId"], 1)
        for mode in ["hybrid", "rerank"]:
            result = self.search("派驻补贴", mode)
            trace = result["trace"]["recall"]
            self.assertEqual("multi", trace["strategy"])
            self.assertEqual(["primary", "synonym"], [r["kind"] for r in trace["routes"]])
            self.assertEqual("异地工作", trace["routes"][1]["query"])
            self.assertGreaterEqual(trace["uniqueCount"], 20)
            rows = trace["candidates"]
            self.assertEqual(list(range(1, 21)), [r["rank"] for r in rows])
            self.assertEqual(20, len({r["chunkId"] for r in rows}))
            self.assertEqual([h["chunkId"] for h in result["hits"]], [r["chunkId"] for r in rows[:5]])
            self.assertTrue(all(r["decision"] == "returned" for r in rows[:5]))
            self.assertTrue(all(r["decision"] in ("rank_cut", "rerank_cut") for r in rows[5:]))
            self.assertTrue(any(len(r["origins"]) == 2 for r in rows))
            self.assertNotIn("临时补贴", json.dumps(trace, ensure_ascii=False))
        for q, mode in [("派驻补贴", "bm25"), ("派驻补贴", "vector"), ("派驻 GR-103", "hybrid")]:
            self.assertEqual("single", self.search(q, mode)["trace"]["recall"]["strategy"])
        self.editor.call(path, library=self.lib, method="DELETE", status=204)
        self.assertEqual("single", self.search("派驻补贴")["trace"]["recall"]["strategy"])


if __name__ == "__main__":
    unittest.main()
