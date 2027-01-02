"""Race checks for a disposable multi-tenant API, local Ollama fixture and isolated Postgres.
See docs/roadmap/round-20.4.md. Tests acquire table locks and install a temporary test trigger.
"""
import json
import os
import subprocess
import threading
import time
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from http.server import ThreadingHTTPServer

from check_rewrite_fallback import OllamaStub
from test_agent_stream import RUNS, post_stream, stream
from test_document_locations import wait_version
from test_evaluation import JOBS, SETS, wait_job
from test_library_access import Client
from test_source_sync import BODY, DOCS, ROOT, Upstream
from test_tenant_access import Company, account


def psql():
    return ["docker", "exec", "-i", os.environ["GROUNDEDRUN_TEST_PG_CONTAINER"],
            "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "groundedrun", "-d", os.environ["GROUNDEDRUN_TEST_DB"]]


def sql(statement):
    return subprocess.run(psql(), input=statement, text=True, stdout=subprocess.PIPE, check=True, timeout=15).stdout.strip()


@contextmanager
def hold(statement):
    with subprocess.Popen(psql(), stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as p:
        p.stdin.write("BEGIN; SET LOCAL statement_timeout='10s'; SET LOCAL idle_in_transaction_session_timeout='30s'; "
                      + statement + "; SELECT 'acquired';\n")
        p.stdin.flush()
        assert p.stdout.readline().strip() == 'acquired'
        try:
            yield
        finally:
            p.stdin.write("ROLLBACK;\n")
            p.stdin.flush()


def until(test, timeout=18):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = test()
        if value:
            return value
        time.sleep(.12)
    raise AssertionError("Timed out waiting for test checkpoint")


def waiting(table):
    until(lambda: sql(f"""SELECT 1 FROM pg_locks WHERE NOT granted
        AND relation='groundedrun.{table}'::regclass AND database=(SELECT oid FROM pg_database
        WHERE datname=current_database()) LIMIT 1""") == '1')


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_RUNTIME") == "1" and
                     os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1", "requires isolated race fixtures")
class RuntimeAccessTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = Client(os.environ["GROUNDEDRUN_TEST_API"])
        cls.platform.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        cls.name, cls.owner = account(cls.platform.base)
        cls.user, cls.reader = account(cls.platform.base)
        cls.other = Company(cls.platform, cls.name, cls.owner)
        cls.other.invite(cls.user)
        doc = cls.owner.upload(cls.other.library, BODY.replace("450", "880"), 201)
        wait_version(cls.owner, cls.other.library, doc["documentId"], 1)
        assert sql(f"SELECT count(*) FROM groundedrun.library WHERE id='{cls.other.library}'") == '1'

    def setUp(self):
        self.a = Company(self.platform, self.name, self.owner)
        self.lib = self.a.library
        self.a.invite(self.user, "EDITOR")
        self.space = self.a.path + "/workspaces/" + self.a.workspace
        self.pool = ThreadPoolExecutor(max_workers=3)
        self.addCleanup(self.pool.shutdown)

    def server(self, port, handler):
        service = ThreadingHTTPServer(("127.0.0.1", port), handler)
        threading.Thread(target=service.serve_forever, daemon=True).start()
        self.addCleanup(service.server_close)
        self.addCleanup(service.shutdown)
        return service

    def archive(self, archived):
        self.owner.call(self.space + "/state", method="PUT", data={"archived": archived}, status=204)

    def revoke(self):
        self.owner.call(self.a.grants + "/" + self.user, method="DELETE", status=204)

    def unaffected(self):
        hits = self.reader.call("/knowledge/search", method="POST", library=self.other.library,
                                data={"question": "杭州住宿费", "mode": "hybrid"})
        self.assertIn("880", hits[0]["text"])
        self.assertNotIn("450", hits[0]["text"])

    def document(self):
        doc = self.reader.upload(self.lib, BODY, 201)
        wait_version(self.reader, self.lib, doc["documentId"], 1)
        return doc

    def gated_model(self):
        stub = self.server(18174, OllamaStub)
        stub.requests = []
        started, release = threading.Event(), threading.Event()
        self.addCleanup(release.set)

        def pause():
            started.set()
            release.wait(timeout=18)
            return "禁止返回的回答 450 元 [1]。"

        stub.replies = [(False, '{"answer":"450","ids":[1],"verdict":"原文直接支持"}'),
                        (True, pause)]
        return stub, started, release

    def test_chat_grant_removed_then_reissued_during_generation(self):
        self.document()
        stub, started, release = self.gated_model()
        path = "/chat/threads/" + str(uuid.uuid4()) + "/runs"
        response = self.pool.submit(lambda: list(post_stream(self.reader, self.lib, path,
                                                             {"question": "杭州出差住宿费上限是多少？"})))
        self.assertTrue(started.wait(15), len(stub.requests))
        self.revoke()
        self.a.grant(self.user, "EDITOR")
        # No more provider events. A separate check must terminate the quiet stream.
        events = response.result(timeout=6)
        release.set()
        self.assertEqual("failed", events[-1][0])
        self.assertFalse({"done", "delta"}.intersection(n for n, _ in events))
        self.assertNotIn("禁止返回", json.dumps(events, ensure_ascii=False))
        rid = events[0][1]["runId"]
        self.assertEqual("failed|[]", sql(f"SELECT status,citations FROM groundedrun.chat_run WHERE id='{rid}'"))
        self.unaffected()

    def test_agent_archive_inside_tool_before_next_step(self):
        self.document()
        with hold("LOCK TABLE groundedrun.chunk IN ACCESS EXCLUSIVE MODE"):
            events = self.pool.submit(lambda: list(stream(self.reader, self.lib, "请查找 policy.md，检查文档解析和索引状态。")))
            waiting("chunk")
            self.archive(True)
            self.archive(False)
        result = events.result(timeout=10)
        self.assertEqual("blocked", result[-1][1]["status"], result)
        self.assertEqual(1, sum(n == "tool_started" for n, _ in result))
        self.assertFalse({"done", "tool_finished"}.intersection(n for n, _ in result))
        self.assertNotIn("policy.md", json.dumps(result, ensure_ascii=False))
        rid = result[0][1]["runId"]
        self.assertEqual("blocked", sql(f"SELECT status FROM groundedrun.agent_run WHERE id='{rid}'"))
        self.assertEqual("0", sql(f"SELECT count(*) FROM groundedrun.agent_tool_call WHERE run_id='{rid}'"))
        self.unaffected()

    def test_parser_revoked_after_read_and_explicit_retry(self):
        with hold("LOCK TABLE groundedrun.parsed_document IN SHARE MODE"):
            doc = self.reader.upload(self.lib, BODY, 201)
            waiting("parsed_document")
            self.a.grant(self.user, "READER")
            self.a.grant(self.user, "EDITOR")
        wait_version(self.owner, self.lib, doc["documentId"], 1, failed=True)
        vid = doc["versionId"]
        self.assertEqual("0", sql(f"SELECT count(*) FROM groundedrun.chunk WHERE version_id='{vid}'"))
        self.assertEqual("0", sql(f"SELECT count(*) FROM groundedrun.parsed_document WHERE version_id='{vid}'"))
        self.reader.call(f"{DOCS}/{doc['documentId']}/versions/{vid}/retry-parse",
                         method="POST", library=self.lib, status=204)
        wait_version(self.reader, self.lib, doc["documentId"], 1)
        self.unaffected()

    def test_sync_archive_during_remote_fetch(self):
        started, release = threading.Event(), threading.Event()

        class Delayed(Upstream):
            def do_GET(self):
                if "/blobs/" in self.path:
                    started.set()
                    release.wait(timeout=15)
                super().do_GET()

        stub = self.server(18172, Delayed)
        self.addCleanup(release.set)
        stub.status, stub.reads, stub.pause, stub.truncated = 200, 0, False, False
        stub.files = {"docs/policy.md": BODY}
        source = self.owner.call(ROOT, method="POST", library=self.lib, status=201, data={
            "name": "手册", "repository": "test/book", "enabled": True,
            "path": "docs", "kind": "github", "intervalMinutes": 0, "token": ""})["id"]
        path = ROOT + "/" + source
        rid = self.owner.call(path + "/sync", method="POST", library=self.lib, status=202)["runId"]
        self.assertTrue(started.wait(10))
        self.archive(True)
        self.archive(False)
        release.set()
        until(lambda: sql(f"SELECT status FROM groundedrun.source_run WHERE id='{rid}'") == "failed")
        self.assertEqual([], self.owner.call(DOCS, library=self.lib))
        self.owner.call(path + "/runs/" + rid + "/retry", method="POST", library=self.lib, status=202)
        until(lambda: self.owner.call(DOCS, library=self.lib))
        self.unaffected()

    def test_evaluation_tenant_disabled_during_inference(self):
        self.document()
        stub, started, release = self.gated_model()
        dataset = self.reader.call(SETS, library=self.lib, method="POST", data={"name": "隔离评测"}, status=201)["id"]
        for question in ["杭州出差住宿费上限是多少？", "杭州住宿标准？"]:
            self.reader.call(f"{SETS}/{dataset}/cases", method="POST", library=self.lib, status=204,
                             data={"question": question, "expectedAnswer": "450 元"})
        def enqueue(dataset):
            return self.reader.call(JOBS, library=self.lib, method="POST", status=202,
                                    data={"datasetId": dataset, "strategies": ["hybrid"]})["id"]
        rid = enqueue(dataset)
        self.assertTrue(started.wait(15), len(stub.requests))
        queued_set = self.reader.call(SETS, library=self.lib, method="POST", data={"name": "排队评测"}, status=201)["id"]
        self.reader.call(f"{SETS}/{queued_set}/cases", method="POST", library=self.lib, status=204,
                         data={"question": "杭州住宿费？", "expectedAnswer": "450 元"})
        queued = enqueue(queued_set)
        self.assertEqual("queued", sql(f"SELECT status FROM groundedrun.evaluation_job WHERE id='{queued}'"))
        self.a.enable(self.platform, False)
        self.reader.call(JOBS + "/" + rid, library=self.lib, status=404)
        self.a.enable(self.platform, True)
        release.set()
        report = wait_job(self.reader, self.lib, JOBS + "/" + rid)
        self.assertEqual("failed", report["job"]["status"])
        self.assertEqual("0", sql(f"SELECT count(*) FROM groundedrun.evaluation_result WHERE job_id='{rid}' AND score IS NOT NULL"))
        queued_report = wait_job(self.reader, self.lib, JOBS + "/" + queued)
        self.assertEqual("failed", queued_report["job"]["status"])
        self.assertEqual(2, len(stub.requests))
        self.unaffected()

    def test_cancelled_original_write_retains_shared_object(self):
        prior = self.document()
        # INSERT of a version waits after the MinIO put. Another library references this exact key.
        target = self.owner.call("/libraries" + self.a.query, method="POST", data={"name": "第二库"}, status=201)["id"]
        self.owner.call(f"/libraries/{target}/members", method="PUT", status=204,
                        data={"username": self.user, "role": "EDITOR"})
        with hold("LOCK TABLE groundedrun.document_version IN SHARE MODE"):
            upload = self.pool.submit(self.reader.upload, target, BODY, 404)
            waiting("document_version")
            self.owner.call(f"/libraries/{target}/members/{self.user}", method="DELETE", status=204)
        upload.result(timeout=10)
        self.assertEqual([], self.owner.call(DOCS, library=target))
        until(lambda: sql("SELECT count(*) FROM groundedrun.original_cleanup") == "0")
        link = DOCS + "/{documentId}/versions/{versionId}/original".format(**prior)
        self.assertEqual(BODY.encode(), self.reader.call(link, library=self.lib))

    def test_index_revoked_between_vector_write_and_commit(self):
        # Only this library's pending -> ready transition pauses. No production test hook.
        name = "pause_" + uuid.uuid4().hex
        key = uuid.uuid4().int % 2000000000
        sql(f"""
            CREATE FUNCTION groundedrun.{name}() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                IF EXISTS (SELECT FROM groundedrun.document_version v JOIN groundedrun.document d
                           ON d.id=v.document_id WHERE v.id=NEW.version_id AND d.library_id='{self.lib}') THEN
                    PERFORM pg_advisory_xact_lock(204,{key});
                END IF;
                RETURN NEW;
            END $$;
            CREATE TRIGGER {name} BEFORE UPDATE OF state ON groundedrun.version_index
                FOR EACH ROW WHEN (NEW.state='ready') EXECUTE FUNCTION groundedrun.{name}();
        """)
        try:
            with hold(f"DO $$ BEGIN PERFORM pg_advisory_xact_lock(204,{key}); END $$"):
                doc = self.reader.upload(self.lib, BODY, 201)
                vid = doc["versionId"]
                until(lambda: sql(f"SELECT 1 FROM pg_locks WHERE NOT granted AND locktype='advisory' "
                                  f"AND classid=204 AND objid={key}") == "1")
                self.a.enable(self.platform, False)
                self.a.enable(self.platform, True)
        finally:
            sql(f"DROP TRIGGER {name} ON groundedrun.version_index; DROP FUNCTION groundedrun.{name}()")
        until(lambda: sql(f"SELECT state,cleanup_pending,indexed_count FROM groundedrun.version_index "
                          f"WHERE version_id='{vid}'") == "failed|f|0")
        self.assertEqual([], self.owner.call("/knowledge/search", method="POST", library=self.lib,
                                             data={"question": "杭州住宿费", "mode": "hybrid"}))
        if sql("SELECT active_backend FROM groundedrun.vector_settings") == "pgvector":
            self.assertEqual("0", sql(f"""SELECT count(*) FROM groundedrun.indexed_chunk i JOIN groundedrun.chunk c
                                           ON i.chunk_id=c.id WHERE c.version_id='{vid}'"""))
        else:
            from urllib.request import Request, urlopen
            url = "http://127.0.0.1:" + os.environ["GROUNDEDRUN_MILVUS_PORT"] + "/v2/vectordb/entities/query"
            payload = dict(collectionName=os.environ["GROUNDEDRUN_MILVUS_COLLECTION"],
                           filter=f'version_id == "{vid}"', outputFields=["id"], consistencyLevel="Strong")
            req = Request(url, data=json.dumps(payload).encode(), headers={"Content-Type": "application/json"})
            with urlopen(req, timeout=10) as response:
                self.assertEqual([], json.load(response)["data"])
        self.reader.call(f"{DOCS}/{doc['documentId']}/versions/{vid}/retry-index",
                         method="POST", library=self.lib, status=202)
        wait_version(self.reader, self.lib, doc["documentId"], 1)
        self.unaffected()

    def test_recovery_keeps_original_owner_and_scheduled_sync_uses_service(self):
        stub = self.server(18172, Upstream)
        stub.status, stub.reads, stub.pause, stub.truncated = 200, 0, False, False
        stub.files = {"docs/policy.md": BODY}
        source = self.owner.call(ROOT, method="POST", library=self.lib, status=201, data={
            "name": "手册", "repository": "test/book", "enabled": True,
            "path": "docs", "kind": "github", "intervalMinutes": 0, "token": ""})["id"]
        rid = self.owner.call(ROOT + "/" + source + "/sync", method="POST", library=self.lib, status=202)["runId"]
        until(lambda: sql(f"SELECT status FROM groundedrun.source_run WHERE id='{rid}'") == "success")
        self.owner.call(f"/libraries/{self.lib}/owner", method="PUT", data={"username": self.user}, status=204)
        # Reproduce a stale heartbeat from a stopped worker. Recovery must not become a service task.
        sql(f"UPDATE groundedrun.source_run SET status='running',heartbeat=now()-interval '4 minutes' WHERE id='{rid}'")
        until(lambda: sql(f"SELECT status FROM groundedrun.source_run WHERE trigger_type='recovery' "
                          f"AND source_ref='{source}' AND requested_by='{self.name}'") == "failed")
        self.assertEqual(1, stub.reads)
        self.archive(True)
        sql(f"UPDATE groundedrun.knowledge_source SET next_run_at=now() WHERE id='{source}'")
        stub.files["docs/policy.md"] = BODY.replace("450", "740")
        scheduled = f"SELECT status FROM groundedrun.source_run WHERE source_ref='{source}' AND trigger_type='scheduled'"
        time.sleep(2.5)
        self.assertEqual("", sql(scheduled))
        self.archive(False)
        until(lambda: sql(scheduled + " AND requested_by IS NULL") == "success")
        doc = self.reader.call(DOCS, library=self.lib)[0]
        wait_version(self.reader, self.lib, doc["id"], 2)
        self.assertEqual(2, stub.reads)
        self.unaffected()

    def test_late_read_and_dataset_write_are_denied(self):
        self.document()
        with hold("LOCK TABLE groundedrun.chunk IN ACCESS EXCLUSIVE MODE"):
            response = self.pool.submit(self.reader.call, DOCS, library=self.lib, status=404)
            waiting("chunk")
            self.revoke()
            self.a.grant(self.user)
        self.assertNotIn("policy.md", str(response.result(timeout=8)))
        with hold("LOCK TABLE groundedrun.evaluation_dataset IN SHARE MODE"):
            write = self.pool.submit(self.reader.call, SETS, method="POST", library=self.lib,
                                     data={"name": "未提交样本"}, status=404)
            waiting("evaluation_dataset")
            self.archive(True)
            self.archive(False)
        write.result(timeout=8)
        self.assertEqual([], self.reader.call(SETS, library=self.lib))
        self.unaffected()

    def test_chat_stops_after_first_delta(self):
        self.document()
        release = threading.Event()

        class SplitOutput(OllamaStub):
            def do_POST(self):
                if self.server.replies:
                    return super().do_POST()
                self.read_request()
                def part(content, done):
                    return (json.dumps(dict(created_at="2026-01-01T00:00:00Z", model="qwen3:1.7b",
                                            message=dict(role="assistant", content=content), done=done)) + "\n").encode()
                first = part("可见前缀", False)
                last = part("禁止继续 450 元 [1]", False) + part("", True)
                self.send_response(200)
                self.send_header("Content-Type", "application/x-ndjson")
                self.send_header("Content-Length", str(len(first + last)))
                self.end_headers()
                self.wfile.write(first)
                self.wfile.flush()
                release.wait(15)
                try:
                    self.wfile.write(last)
                except OSError:
                    pass

        stub = self.server(18174, SplitOutput)
        self.addCleanup(release.set)
        stub.requests = []
        stub.replies = [(False, '{"answer":"450","ids":[1],"verdict":"原文直接支持"}')]
        path = "/chat/threads/" + str(uuid.uuid4()) + "/runs"
        events = post_stream(self.reader, self.lib, path, {"question": "杭州出差住宿费上限是多少？"})
        head = []
        for name, data in events:
            head.append((name, data))
            if name == "delta":
                break
        self.assertEqual("可见前缀", head[-1][1].get("text"))
        self.archive(True)
        release.set()
        tail = list(events)
        self.assertEqual(["failed"], [name for name, _ in tail])
        self.assertNotIn("禁止继续", str(tail))
        self.archive(False)
        rid = head[0][1]["runId"]
        self.assertEqual("failed|[]", sql(f"SELECT status,citations FROM groundedrun.chat_run WHERE id='{rid}'"))
        self.unaffected()
