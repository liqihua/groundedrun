"""Run only against a disposable instance configured with both API roots on 127.0.0.1:18172."""

import hashlib
import json
import os
import secrets
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

from test_library_access import Client
from test_evaluation import JOBS, SETS, wait_job
from test_experience import CONTENT, ROOT as EXPERIENCES
from test_experience_recall import HOTEL, QUESTION, wait_index

ROOT = "/knowledge/sources"
DOCS = "/knowledge/documents"
BODY = "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。"


def blob(content):
    data = content.encode()
    return hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()


class Upstream(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, payload, status=200):
        data = payload if isinstance(payload, bytes) else json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        source = self.server
        url = urlsplit(self.path)
        if source.pause:
            source.gate.wait(timeout=8)
        if source.status != 200:
            return self.reply({"message": source.secret}, source.status)
        if url.path == "/repos/test/book/git/trees/HEAD":
            files = [
                {"path": name, "type": "blob", "mode": "100644", "sha": blob(text)}
                for name, text in source.files.items()
            ]
            return self.reply({"tree": files, "truncated": source.truncated})
        if url.path.startswith("/repos/test/book/git/blobs/"):
            source.reads += 1
            for text in source.files.values():
                if url.path.endswith(blob(text)):
                    return self.reply(text.encode())
        if self.headers.get("X-Auth-Token") != source.secret:
            return self.reply({}, 401)
        if url.path == "/api/v2/repos/test/book/docs":
            offset = int(parse_qs(url.query)["offset"][0])
            if offset and source.partial:
                return self.reply({}, 503)
            return self.reply(
                {"data": source.rows[offset : offset + 1], "meta": {"total": len(source.rows)}}
            )
        for item in source.rows:
            if url.path == "/api/v2/repos/test/book/docs/" + item["slug"]:
                source.reads += 1
                return self.reply({"data": dict(item, body=source.body)})
        return self.reply({}, 404)


@unittest.skipUnless(
    os.getenv("GROUNDEDRUN_TEST_SOURCES") == "1" and os.getenv("GROUNDEDRUN_TEST_API"),
    "requires isolated API with loopback GitHub and Yuque fixtures",
)
class SourceSyncTest(unittest.TestCase):
    def setUp(self):
        stub = self.stub = ThreadingHTTPServer(("127.0.0.1", 18172), Upstream)
        stub.status, stub.reads = 200, 0
        stub.truncated = stub.partial = stub.pause = False
        stub.gate = threading.Event()
        stub.secret = secrets.token_urlsafe(32)
        stub.files = {"docs/first.md": BODY, "unrelated.md": "outside scope"}
        stub.body = BODY
        stub.rows = [
            dict(id=11, slug="expense", title="出差", status=1, updated_at="v1", type="Doc"),
            dict(id=12, slug="draft", title="草稿", status=0, updated_at="v1", type="Doc"),
        ]
        threading.Thread(target=stub.serve_forever, daemon=True).start()
        self.addCleanup(stub.server_close)
        self.addCleanup(stub.shutdown)
        self.addCleanup(stub.gate.set)
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.library()

    def library(self):
        return self.api.call(
            "/libraries",
            method="POST",
            data={"name": "在线同步-" + uuid.uuid4().hex[:8]},
            status=201,
        )["id"]

    def call(self, path, **options):
        return self.api.call(path, library=self.lib, **options)

    def create(self, kind):
        self.form = {
            "name": "企业文档",
            "kind": kind,
            "repository": "test/book",
            "enabled": True,
            "path": "docs" if kind == "github" else "",
            "intervalMinutes": 0,
            "token": self.stub.secret if kind == "yuque" else "",
        }
        self.assertEqual(self.call(ROOT + "/test", method="POST", data=self.form)["documents"], 1)
        self.assertEqual(self.call(DOCS), [])
        source = self.call(ROOT, method="POST", data=self.form, status=201)["id"]
        self.path = ROOT + "/" + source
        self.assertNotIn(self.stub.secret, json.dumps(self.call(ROOT)))

    def sync(self, status="success", retry=None):
        path = self.path + ("/runs/" + retry + "/retry" if retry else "/sync")
        rid = self.call(path, method="POST", status=202)["runId"]
        for _ in range(120):
            runs = self.call(self.path + "/runs")
            run = next(r for r in runs if r["id"] == rid)
            if run["status"] in ("success", "failed"):
                self.assertEqual(run["status"], status, run)
                self.assertNotIn(self.stub.secret, json.dumps(run))
                return run
            time.sleep(0.2)
        self.fail("sync timed out")

    def document(self, version=1):
        for _ in range(100):
            docs = self.call(DOCS)
            if len(docs) == 1 and docs[0]["searchableVersion"] == version:
                return docs[0]
            time.sleep(0.4)
        self.fail(str(docs))

    def test_github_identity_history_and_revocation(self):
        self.create("github")
        empty = self.api.ask(self.lib, str(uuid.uuid4()))
        empty_path = "/chat/runs/" + empty["runId"]
        self.assertEqual(self.sync()["added"], 1)
        doc = self.document()
        self.assertEqual(self.sync()["skipped"], 1)
        self.assertEqual(self.stub.reads, 1)
        thread = str(uuid.uuid4())
        answer = self.api.ask(self.lib, thread)
        ref = answer["citations"][0]["source"]
        feedback = "/chat/runs/" + answer["runId"] + "/feedback"
        self.call(feedback, method="PUT", data={"rating": "helpful"})
        self.assertEqual(self.call("/chat/runs?feedback=helpful")["total"], 1)
        # Only the correction uses the upstream source. Losing access must hide that feedback,
        # even though this earlier answer itself is still readable.
        edit = {"rating": "unhelpful", "reason": "missed", "chunkId": ref["chunkId"]}
        self.call(empty_path + "/feedback", method="PUT", data=edit)
        # This early run used no documents. Only the saved correction relates it to GitHub.
        source = self.call(EXPERIENCES + "/sources?kind=correction")["items"][0]
        self.assertEqual(source["chunkId"], ref["chunkId"])
        saved = self.call(EXPERIENCES, method="POST", status=201,
                          data={"source": source["ref"], "content": CONTENT})
        experience = EXPERIENCES + "/" + saved["id"]
        sets = "/chat/evaluation/datasets"
        dataset = self.call(sets, method="POST", data={"name": "来源校验"}, status=201)
        cases = sets + "/" + dataset["id"] + "/cases"
        self.call(cases + "?originRunId=" + empty["runId"], method="POST", status=204,
                  data={"question": "住宿费？", "expectedAnswer": "450 元"})
        self.assertEqual(len(self.call(cases)), 1)
        job = self.call(JOBS, method="POST", status=202,
                        data={"datasetId": dataset["id"], "strategies": ["hybrid"]})
        report = JOBS + "/" + job["id"]
        result = wait_job(self.api, self.lib, report)["results"][0]
        trace = "/chat/runs/" + result["runId"]
        self.assertTrue(self.call(trace)["evaluation"])
        snapshot = DOCS + "/" + doc["id"] + "/versions/" + ref["versionId"]
        self.stub.files = {"docs/moved.md": BODY}
        self.assertEqual(self.sync()["updated"], 1)
        moved = self.document()
        self.assertEqual((moved["name"], moved["id"]), ("docs/moved.md", doc["id"]))
        self.stub.files["docs/moved.md"] = BODY.replace("450", "500")
        self.assertEqual(self.sync()["updated"], 1)
        self.assertEqual(self.document(2)["id"], doc["id"])
        self.assertEqual(self.call(snapshot + "/original"), BODY.encode())
        self.assertEqual(self.call(experience), saved)
        self.stub.truncated = True
        self.sync("failed")
        self.stub.truncated = False
        self.stub.status = 429
        self.sync("failed")
        self.assertEqual(self.document(2)["id"], doc["id"])
        self.stub.status = 403
        denied = self.sync("failed")
        self.assertEqual(denied["hidden"], 1)
        self.assertEqual(self.call(DOCS), [])
        for mode in ("vector", "bm25", "hybrid", "rerank"):
            self.assertEqual(
                self.call("/knowledge/search", method="POST", data={"question": "杭州住宿", "mode": mode}),
                [],
            )
        self.call(snapshot + "/original", status=404)
        self.call("/chat/runs/" + answer["runId"], status=404)
        self.call(feedback, method="DELETE", status=404)
        self.assertEqual(self.call("/chat/runs")["total"], 1)
        self.assertEqual(self.call("/chat/runs?feedback=any")["total"], 0)
        self.assertIsNone(self.call(empty_path)["run"]["feedback"])
        self.assertEqual(self.call(EXPERIENCES)["total"], 0)
        self.assertEqual(self.call(EXPERIENCES + "/sources")["total"], 0)
        self.call(experience, status=404)
        self.call(experience + "/history", status=404)
        self.call(experience + "/review", method="POST", status=404,
                  data={"action": "approve", "version": 1})
        self.assertEqual(self.call(cases), [])
        self.assertEqual(self.call(report)["results"], [])
        self.assertIsNone(self.call(report)["summaries"][0]["passRate"])
        self.call(trace, status=404)
        self.assertEqual(self.call(sets)[0]["count"], 0)
        self.call(empty_path + "/feedback", method="PUT", data=edit, status=404)
        self.assertEqual(self.call("/chat/threads/" + thread), [])
        self.stub.status = 200
        self.sync(retry=denied["id"])
        self.assertEqual(self.call("/chat/runs?feedback=any")["total"], 2)
        self.assertEqual(len(self.call(cases)), 1)
        self.assertEqual(self.call(report)["results"], [result])
        self.assertEqual(self.call(experience), saved)
        # Withdrawing the feedback must not remove the snapshot's dependency on that chunk.
        self.call(empty_path + "/feedback", method="DELETE", status=204)
        self.assertEqual(self.call(experience), saved)
        self.assertEqual(self.document(2)["latestVersion"], 2)
        self.stub.files = {}
        self.assertEqual(self.sync()["hidden"], 1)
        self.call(snapshot, status=404)
        self.call(experience, status=404)

    def test_recalled_experience_tracks_its_source_after_deletion(self):
        self.create("github")
        self.sync()
        self.document()
        answer = self.api.ask(self.lib, str(uuid.uuid4()))
        self.call("/chat/runs/" + answer["runId"] + "/feedback",
                  method="PUT", data={"rating": "helpful"})
        source = self.call(EXPERIENCES + "/sources?kind=helpful")["items"][0]
        item = self.call(EXPERIENCES, method="POST", status=201,
                         data={"source": source["ref"], "content": HOTEL})
        path = EXPERIENCES + "/" + item["id"]
        self.call(path + "/review", method="POST", data={"action": "approve", "version": 1})
        wait_index(self.api, self.lib, path)

        def preview():
            return self.call(EXPERIENCES + "/recall", method="POST", data={"question": QUESTION})

        self.assertEqual("hit", preview()["status"])
        guided = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION, experience=True)
        run = "/chat/runs/" + guided["runId"]
        self.assertEqual(item["id"], self.call(run)["experiences"][0]["id"])
        dataset = self.call(SETS, method="POST", status=201, data={"name": "经验来源权限"})
        self.call(SETS + "/" + dataset["id"] + "/cases", method="POST", status=204,
                  data={"question": QUESTION, "expectedAnswer": "450 元"})
        job = self.call(JOBS, method="POST", status=202, data={
            "datasetId": dataset["id"], "strategies": ["hybrid"], "compareExperience": True,
        })
        report = JOBS + "/" + job["id"]
        initial = wait_job(self.api, self.lib, report)
        self.assertEqual(1, initial["comparisons"][0]["hits"])
        self.stub.status = 403
        denied = self.sync("failed")
        self.assertEqual([], preview()["hits"])
        self.call(run, status=404)
        hidden = self.call(report)
        self.assertEqual([], hidden["results"])
        self.assertEqual(0, hidden["comparisons"][0]["measured"])
        self.assertIsNone(hidden["comparisons"][0]["assisted"]["metrics"]["passRate"])
        self.stub.status = 200
        self.sync(retry=denied["id"])
        wait_index(self.api, self.lib, path)
        self.assertEqual("hit", preview()["status"])
        self.assertEqual(initial, self.call(report))
        self.call(path + "?version=2", method="DELETE", status=204)
        self.assertEqual([], preview()["hits"])
        self.assertEqual([], self.call(run)["experiences"])
        self.stub.status = 403
        self.sync("failed")
        self.call(run, status=404)

    def test_partial_sync_and_manual_withdrawal(self):
        self.create("github")
        self.stub.files["docs/invalid.md"] = ""
        result = self.sync("failed")
        self.assertEqual((result["added"], result["failures"]), (1, 1))
        first = self.document()
        self.stub.files["docs/invalid.md"] = "有效的附件"
        retry = self.sync(retry=result["id"])
        self.assertEqual((retry["added"], retry["skipped"]), (1, 1))
        self.call(DOCS + "/" + first["id"] + "/withdraw", method="POST", status=204)
        self.stub.files["docs/first.md"] = BODY.replace("450", "560")
        self.sync()
        original = next(row for row in self.call(DOCS) if row["id"] == first["id"])
        self.assertIsNotNone(original["withdrawnAt"])
        self.assertIsNone(original["searchableVersion"])

    def test_read_only_sync_diagnostics_and_blocked_document(self):
        self.create("yuque")
        self.assertEqual(self.sync()["added"], 1)
        doc = self.document()
        sync = "/chat/agent/tools/getSourceSyncStatus/invoke"
        status = "/chat/agent/tools/getDocumentStatus/invoke"
        before = self.call(self.path + "/runs")
        report = self.call(sync, method="POST", data={"source": "企业"})
        row, = report["steps"][0]["items"]
        self.assertEqual(("success", 1, 1), (row["status"], row["documents"], row["added"]))
        for sensitive in [self.stub.secret, "repository", "requestedBy", "token", "test/book"]:
            self.assertNotIn(sensitive, json.dumps(report))
        # A single source could mask a model that always requests every source.
        self.call(ROOT, method="POST", status=201, data={
            "name": "部门周报", "kind": "github", "repository": "test/book",
            "path": "docs", "intervalMinutes": 0, "enabled": False,
        })
        literal = self.call(sync, method="POST", data={"source": "企业文档知识源"})
        self.assertEqual([], literal["steps"][0]["items"])
        for task, expected in [
            ("请帮忙查看企业文档知识源的最近同步状态，有失败的吗？", {"企业文档"}),
            ("在线知识源最近同步得怎么样，有失败的吗？", {"企业文档", "部门周报"}),
            ("请帮忙查看白兔手册知识源的最近同步状态，有失败的吗？", set()),
        ]:
            result = self.call("/chat/agent/runs", method="POST", data={"task": task})
            self.assertEqual("completed", result["status"], result)
            self.assertEqual({"getSourceSyncStatus"}, {s["tool"] for s in result["steps"]})
            self.assertEqual(expected, {r["name"] for s in result["steps"] for r in s["items"]})
            self.assertNotIn(self.stub.secret, json.dumps(result))
        self.assertEqual(before, self.call(self.path + "/runs"))
        other = self.api.call(sync, library=self.library(), method="POST", data={"source": ""})
        self.assertEqual([], other["steps"][0]["items"])
        args = {"document": doc["id"]}
        self.call(status, method="POST", data=args)
        self.form.update(enabled=False, token="")
        self.call(self.path, method="PUT", data=self.form)
        self.call(status, method="POST", data=args, status=404)

    def test_yuque_pagination_permissions_and_retry(self):
        self.create("yuque")
        self.assertEqual(self.sync()["added"], 1)
        doc = self.document()
        self.assertEqual(self.sync()["skipped"], 1)
        self.assertEqual(self.stub.reads, 1)
        self.stub.rows[0].update(title="员工差旅", slug="newname", updated_at="v2")
        self.stub.body = BODY.replace("450", "500")
        self.stub.rows.reverse()
        self.stub.partial = True
        failure = self.sync("failed")
        self.assertEqual(self.document()["id"], doc["id"])
        self.stub.partial = False
        self.sync(retry=failure["id"])
        latest = self.document(2)
        self.assertEqual((latest["name"], latest["id"]), ("员工差旅", doc["id"]))
        self.api.call(self.path + "/runs", library=self.library(), status=404)
        user = "sync" + uuid.uuid4().hex[:8]
        editor = Client(self.api.base)
        editor.sign_in(user, secrets.token_urlsafe(18), register=True)
        self.api.call(
            f"/libraries/{self.lib}/members",
            method="PUT",
            data={"username": user, "role": "EDITOR"},
            status=204,
        )
        editor.call(ROOT, library=self.lib, status=403)
        editor.call(self.path + "/sync", method="POST", library=self.lib, status=403)
        self.stub.pause = True
        self.call(self.path + "/sync", method="POST", status=202)
        self.call(self.path + "/sync", method="POST", status=409)
        self.stub.gate.set()
        for _ in range(100):
            if self.call(self.path + "/runs")[0]["status"] == "success":
                break
            time.sleep(0.1)
        self.form.update(enabled=False, token="")
        self.call(self.path, method="PUT", data=self.form)
        self.assertEqual(self.call(DOCS), [])
        self.call(self.path + "/sync", method="POST", status=409)
        self.form.update(enabled=True)
        self.call(self.path, method="PUT", data=self.form)
        self.sync()
        self.assertEqual(self.document(2)["latestVersion"], 2)
        self.stub.rows[1].update(status=0)
        self.assertEqual(self.sync()["hidden"], 1)
        self.assertEqual(self.call(DOCS), [])


if __name__ == "__main__":
    unittest.main()
