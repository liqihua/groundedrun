"""Paired allowed/denied flows on an isolated release candidate. Requires a local upstream on 18172."""
from http.server import ThreadingHTTPServer
import os
import secrets
import threading
import unittest

from check_tenant_upgrade import login
from test_agent_tools import TOOLS
from test_document_locations import wait_version
from test_evaluation import JOBS, SETS, wait_job
from test_experience import CONTENT, ROOT as EXPERIENCES
from test_runtime_access import until
from test_source_sync import BODY, ROOT, Upstream
from test_tenant_access import Company, account


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1" and
                     os.getenv("GROUNDEDRUN_TEST_SOURCES") == "1", "requires isolated loopback sources")
class ReleaseAccessTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.name, cls.admin = account(cls.platform.base)
        cls.user, cls.reader = account(cls.platform.base)
        cls.a = Company(cls.platform, cls.name, cls.admin)
        cls.b = Company(cls.platform, cls.name, cls.admin)
        cls.a.invite(cls.user)
        cls.b.invite(cls.user, "EDITOR")

    def test_sync_and_owner_tools(self):
        stub = ThreadingHTTPServer(("127.0.0.1", 18172), Upstream)
        stub.status, stub.reads, stub.truncated, stub.pause = 200, 0, False, False
        stub.files = {"docs/rules.md": BODY}
        threading.Thread(target=stub.serve_forever, daemon=True).start()
        self.addCleanup(stub.server_close)
        self.addCleanup(stub.shutdown)
        form = dict(kind="github", repository="test/book", name="手册", enabled=True,
                    path="docs", intervalMinutes=0, token=secrets.token_urlsafe(20))
        lib = self.b.library
        source = self.admin.call(ROOT, library=lib, method="POST", data=form, status=201)["id"]
        path = ROOT + "/" + source
        self.reader.call(ROOT, library=lib, method="POST", data=form, status=403)
        self.reader.call(path + "/sync", library=lib, method="POST", status=403)
        self.admin.call(path + "/sync", library=self.a.library, method="POST", status=404)
        rid = self.admin.call(path + "/sync", library=lib, method="POST", status=202)["runId"]
        run = until(lambda: next((r for r in self.admin.call(path + "/runs", library=lib)
                                  if r["id"] == rid and r["status"] == "success"), None))
        self.assertEqual(1, run["added"])
        self.assertNotIn(form["token"], str(self.admin.call(self.b.path + "/audit")))
        tool = TOOLS + "/getSourceSyncStatus/invoke"
        for api, status in [(self.admin, 200), (self.reader, 403)]:
            report = api.call(tool, library=lib, method="POST", data={"source": ""}, status=status)
            self.assertEqual("ok" if status == 200 else "denied", report["steps"][0]["status"])

    def test_private_learning_and_evaluation(self):
        lib = self.a.library
        doc = self.admin.upload(lib, BODY, 201)
        wait_version(self.admin, lib, doc["documentId"], 1)
        dataset = self.reader.call(SETS, library=lib, method="POST", data={"name": "验证"}, status=201)["id"]
        cases = SETS + "/" + dataset + "/cases"
        self.reader.call(cases, library=lib, method="POST", status=204,
                         data={"question": "杭州住宿费上限是多少？", "expectedAnswer": "450 元"})
        job = self.reader.call(JOBS, library=lib, method="POST", status=202,
                               data={"datasetId": dataset, "strategies": ["hybrid"]})["id"]
        path = JOBS + "/" + job
        self.assertEqual("completed", wait_job(self.reader, lib, path)["job"]["status"])
        exp = self.reader.call(EXPERIENCES, library=lib, method="POST", data={"content": CONTENT}, status=201)
        entry = EXPERIENCES + "/" + exp["id"]
        self.reader.call(entry + "/review", method="POST", library=lib, data={"action": "approve", "version": 1})
        self.assertEqual("enabled", self.reader.call(entry, library=lib)["current"]["state"])
        for api, other in [(self.admin, lib), (self.reader, self.b.library)]:
            for private in [path, cases, entry, entry + "/history"]:
                api.call(private, library=other, status=404)
            self.assertEqual([], api.call(JOBS, library=other))
            self.assertEqual([], api.call(SETS, library=other))
            self.assertEqual(0, api.call(EXPERIENCES, library=other)["total"])

    def test_tool_switch_scoped_to_one_library(self):
        path = TOOLS + "/listDocuments"
        for enabled in [False, True]:
            self.reader.call(path, library=self.a.library, method="PUT", data={"enabled": enabled}, status=403)
            self.admin.call(path, library=self.a.library, method="PUT", data={"enabled": enabled}, status=204)
            for org, status in [(self.a, 200 if enabled else 409), (self.b, 200)]:
                step = self.reader.call(path + "/invoke", library=org.library, method="POST",
                                        data={"keyword": ""}, status=status)["steps"][0]
                self.assertEqual("ok" if status == 200 else "disabled", step["status"])

    def test_editing_terms_and_owner_operations(self):
        terms = "/knowledge/retrieval-terms"
        form = {"phrase": "酒店", "target": "住宿", "relation": "synonym"}
        self.reader.call(terms, library=self.a.library, method="POST", data=form, status=403)
        lib = self.b.library
        entry = self.reader.call(terms, library=lib, method="POST", data=form, status=201)
        self.assertEqual([entry], self.admin.call(terms, library=lib))
        self.assertEqual([], self.reader.call(terms, library=self.a.library))
        path = terms + "/" + entry["termId"]
        self.admin.call(path, method="DELETE", library=self.a.library, status=404)
        self.reader.call(path, method="DELETE", library=lib, status=204)
        doc = self.reader.upload(lib, BODY, 201)
        wait_version(self.reader, lib, doc["documentId"], 1)
        root = "/knowledge/documents/" + doc["documentId"]
        version = root + "/versions/" + doc["versionId"]
        for action, status in [(version + "/migrate-original", 204),
                               ("/knowledge/documents/index-status/retry", 200), (root + "/withdraw", 204)]:
            self.reader.call(action, method="POST", library=lib, status=403)
            self.admin.call(action, method="POST", library=lib, status=status)
        self.assertIn(b"450", self.reader.call(version + "/original", library=lib))
        self.reader.call(version + "/original", library=self.a.library, status=404)
