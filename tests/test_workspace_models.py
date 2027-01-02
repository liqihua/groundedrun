"""Model management acceptance on a private API. See docs/roadmap/round-21.md for fixture configuration."""
from concurrent.futures import ThreadPoolExecutor
from http.server import ThreadingHTTPServer
import json
import os
import threading
import unittest
import uuid

from check_rewrite_fallback import OllamaStub
from check_tenant_upgrade import login
from test_agent_stream import stream
from test_document_locations import wait_version
from test_source_sync import BODY
from test_tenant_access import Company, account, request_status


class Provider(OllamaStub):
    def do_POST(self):
        request = json.loads(self.read_request())
        model = request["model"]
        streaming = request.get("stream", False)
        if self.path == "/v1/chat/completions":
            if self.headers.get("Authorization") != "Bearer " + os.environ["GROUNDEDRUN_MODEL_KEY_TEST"]:
                return self.send_error(401)
            if model != "demo-gpt":
                return self.send_error(400)
        elif self.path != "/api/chat" or self.headers.get("Authorization"):
            return self.send_error(404)
        self.server.calls.append((self.path, model, streaming))
        if model == "fail":
            return self.send_error(400, "private-provider-detail")
        if model == "delay":
            self.server.entered.set()
            self.server.release.wait(10)
        content = "住宿费上限为 450 元 [1]。" if streaming else "OK"
        schema = str(request.get("format") or request.get("response_format"))
        if "ids" in schema:
            content = '{"answer":"450","verdict":"原文直接支持","ids":[1]}'
        if "intent" in schema:
            content = '{"intent":"FACT","objects":["住宿费"],"actions":[],"constraints":[],"needs":["住宿费"]}'
        if "queries" in schema:
            content = '{"queries":["杭州住宿费"]}'
        if model == "demo-gpt":
            self.openai(model, content, streaming)
            return
        data = dict(model=model, created_at="2026-01-01T00:00:00Z", done=True, done_reason="stop",
                    message=dict(role="assistant", content=content))
        if model != "missing":
            data.update(prompt_eval_count=10, eval_count=4)
        if streaming:
            # Repeated cumulative metadata must not be added twice.
            first = dict(data, done=False)
            data["message"] = dict(role="assistant", content="")
            self.respond("application/x-ndjson", json.dumps(first) + "\n" + json.dumps(data) + "\n")
        else:
            self.respond("application/json", json.dumps(data))

    def openai(self, model, content, streaming):
        base = dict(id="chatcmpl-test", created=1700000000, model=model)
        usage = dict(prompt_tokens=10, completion_tokens=4, total_tokens=14)
        message = dict(role="assistant", content=content)
        if not streaming:
            answer = dict(base, object="chat.completion", usage=usage,
                          choices=[dict(message=message, index=0, finish_reason="stop")])
            self.respond("application/json", json.dumps(answer))
            return
        base["object"] = "chat.completion.chunk"
        data = [dict(base, choices=[dict(delta=message, index=0, finish_reason=None)]),
                dict(base, choices=[dict(delta={}, index=0, finish_reason="stop")]),
                dict(base, choices=[], usage=usage)]
        self.respond("text/event-stream", "".join("data: " + json.dumps(row) + "\n\n" for row in data) + "data: [DONE]\n\n")

    def respond(self, mime, body):
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body.encode())))
        self.end_headers()
        self.wfile.write(body.encode())


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MODELS") == "1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1",
                     "requires the disposable provider fixture")
class ModelsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.actor, cls.admin = account(cls.platform.base)
        cls.name, cls.peer = account(cls.platform.base)
        server = cls.server = ThreadingHTTPServer(("127.0.0.1", 18173), Provider)
        server.entered = threading.Event()
        server.release = threading.Event()
        server.calls = []
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(server.shutdown)

    def setUp(self):
        self.server.calls.clear()
        self.server.entered.clear()
        self.server.release.clear()
        self.addCleanup(self.server.release.set)
        self.org = Company(self.platform, self.actor, self.admin)
        self.path = self.org.path + "/workspaces/" + self.org.workspace + "/models"
        self.config = self.admin.call(self.path)
        self.policy = dict(self.config["policy"], provider="lab", model="demo", inputPrice=2.5, outputPrice=5)

    def save(self, **changes):
        self.policy = self.admin.call(self.path, method="PUT", data=dict(self.policy, **changes))["policy"]
        return self.policy

    def probe(self, status=204):
        return self.admin.call(self.path + "/test", method="POST", status=status, data={"revision": self.policy["revision"]})

    def report(self):
        return self.admin.call(self.path + "/usage")

    def test_admin_boundary_and_revision(self):
        self.assertEqual("local", self.config["policy"]["provider"])
        self.assertEqual({"lab", "cloud", "local"}, {d["id"] for d in self.config["providers"]})
        self.org.invite(self.name, "EDITOR")
        other = Company(self.platform, self.name, self.peer)
        for path in [self.path, self.path + "/usage"]:
            self.platform.call(path, status=404)
            self.peer.call(path, status=403)
            self.peer.call(path.replace(self.org.id, other.id), status=404)
        self.peer.call(self.path, method="PUT", status=403, data=self.policy)
        self.peer.call(self.path + "/test", method="POST", status=403, data={"revision": self.policy["revision"]})
        self.assertEqual(403, request_status(self.admin, self.path, "PUT", self.policy))
        for invalid in [dict(provider="private", model="secret-model"), dict(model="unknown"), dict(url="http://localhost"),
                        dict(keyRef="forbidden"), dict(inputPrice=-1), dict(callLimit=-1), dict(tokenLimit=1.5),
                        dict(callLimit=0.5), dict(costLimit=0.0000001)]:
            self.admin.call(self.path, method="PUT", status=400, data=dict(self.policy, **invalid))
        old = self.policy
        self.save()
        self.admin.call(self.path, method="PUT", status=409, data=old)
        self.admin.call(self.path + "/test", method="POST", status=409, data={"revision": old["revision"]})
        self.assertEqual([], self.server.calls)
        audit = self.admin.call(self.org.path + "/audit?action=MODEL_CONFIGURE&result=SUCCESS")
        self.assertEqual(1, len(audit["items"]))
        for secret in ("GROUNDEDRUN_MODEL_KEY_", "127.0.0.1", os.environ["GROUNDEDRUN_MODEL_KEY_TEST"]):
            self.assertNotIn(secret, str((audit, self.config, self.report())))
        self.org.enable(self.platform, False)
        self.admin.call(self.path, status=404)
        self.probe(404)

    def test_sibling_budgets_are_independent(self):
        self.save(callLimit=0)
        self.probe(429)
        spaces = self.org.path + "/workspaces"
        sibling = self.admin.call(spaces, method="POST", status=201,
                                  data={"name": "第二空间", "administrator": self.actor})["id"]
        path = spaces + "/" + sibling + "/models"
        settings = self.admin.call(path)["policy"]
        self.assertIsNone(settings["callLimit"])
        self.assertEqual("local", settings["provider"])
        current = self.admin.call(path, method="PUT", data=dict(settings, provider="lab", model="second"))
        self.admin.call(path + "/test", method="POST", status=204, data={"revision": current["policy"]["revision"]})
        self.assertEqual(1, self.admin.call(path + "/usage")["totals"]["calls"])
        self.assertEqual(0, self.report()["totals"]["calls"])
        self.assertEqual(1, self.report()["totals"]["blocked"])
        self.assertEqual([("/api/chat", "second", False)], self.server.calls)

    def test_revision_change_during_qa(self):
        self.save(model="delay", tokenLimit=100)
        doc = self.admin.upload(self.org.library, BODY, 201)
        wait_version(self.admin, self.org.library, doc["documentId"], 1)
        path = "/chat/threads/" + str(uuid.uuid4()) + "/runs"
        with ThreadPoolExecutor(max_workers=1) as pool:
            answer = pool.submit(self.admin.call, path, method="POST", library=self.org.library,
                                 data={"question": "杭州出差住宿费上限是多少？"})
            try:
                self.assertTrue(self.server.entered.wait(5))
                self.probe(429)
                self.save(model="second")
            finally:
                self.server.release.set()
            body = answer.result().decode()
        self.assertIn("event:failed", body)
        self.assertIn("模型配置已变更", body)
        self.assertEqual(["delay"], [m for _, m, _ in self.server.calls])
        self.assertEqual(2, self.report()["totals"]["blocked"])

    def test_cost_snapshots_and_caps(self):
        self.save(costLimit=0.000045)
        self.probe()
        self.probe(429)
        self.save(inputPrice=1, outputPrice=3, costLimit=None, tokenLimit=28)
        self.probe()
        self.probe(429)
        self.save(tokenLimit=None, callLimit=2)
        self.probe(429)
        report = self.report()
        self.assertEqual((2, 3, 20, 8), tuple(report["totals"][k] for k in
                                             ["calls", "blocked", "inputTokens", "outputTokens"]))
        self.assertAlmostEqual(0.000067, report["totals"]["cost"], places=12)
        self.assertEqual(2.5, report["recent"][-1]["inputPrice"])
        self.assertEqual(2, len(self.server.calls))
        self.assertEqual([], self.admin.call(self.path + "/usage?month=2000-01")["recent"])
        self.save(enabled=False, callLimit=None)
        self.probe(429)

    def test_concurrent_admission(self):
        self.save(model="delay", callLimit=1)
        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(self.probe)
            try:
                self.assertTrue(self.server.entered.wait(5))
                self.probe(429)
                self.assertEqual(1, self.report()["totals"]["running"])
            finally:
                self.server.release.set()
            first.result()
        self.assertEqual(1, len(self.server.calls))
        self.assertEqual(0, self.report()["totals"]["running"])

    def test_missing_usage_and_failure(self):
        self.save(model="missing", tokenLimit=1000)
        self.probe()
        self.assertIsNone(self.report()["recent"][0]["cost"])
        self.probe(429)
        self.save(model="fail", tokenLimit=None)
        error = self.probe(502)
        report = self.report()
        self.assertEqual(2, report["totals"]["missing"])
        self.assertEqual(1, report["totals"]["failed"])
        self.assertNotIn("private-provider-detail", str((report, error)))

    def test_openai_probe(self):
        self.save(provider="cloud", model="demo-gpt")
        self.probe()
        self.assertEqual([("/v1/chat/completions", "demo-gpt", False)], self.server.calls)
        self.assertEqual(10, self.report()["totals"]["inputTokens"])

    def chat(self, provider, model):
        self.save(provider=provider, model=model)
        doc = self.admin.upload(self.org.library, BODY, 201)
        wait_version(self.admin, self.org.library, doc["documentId"], 1)
        answer = self.admin.ask(self.org.library, str(uuid.uuid4()))
        self.assertEqual(doc["versionId"], answer["citations"][0]["source"]["versionId"])
        run = self.admin.call("/chat/runs/" + answer["runId"], library=self.org.library)
        self.assertEqual(model, run["run"]["model"])
        report = self.report()
        calls = len(self.server.calls)
        self.assertGreaterEqual(calls, 2)
        self.assertTrue(any(s for _, _, s in self.server.calls))
        self.assertEqual({model}, {m for _, m, _ in self.server.calls})
        self.assertEqual((calls, 10*calls, 4*calls, 0), tuple(report["totals"][k] for k in
                                                        ["calls", "inputTokens", "outputTokens", "missing"]))
        self.assertIn("EMBEDDING.search", {r["purpose"] for r in report["groups"]})
        self.assertNotIn("住宿费", str(report))
        self.save(callLimit=calls)
        path = "/chat/threads/" + str(uuid.uuid4()) + "/runs"
        body = self.admin.call(path, method="POST", library=self.org.library,
                               data={"question": "杭州出差住宿费上限是多少？"}).decode()
        self.assertIn("event:failed", body)
        self.assertIn("上限", body)
        self.assertEqual(calls, len(self.server.calls))

    def test_ollama_chat(self):
        self.chat("lab", "second")

    def test_openai_chat(self):
        self.chat("cloud", "demo-gpt")

    def test_agent_and_direct_tool_budget(self):
        self.save(callLimit=0)
        list(stream(self.admin, self.org.library, "列出知识库中最近上传的文档。"))
        self.assertEqual([], self.report()["recent"])
        doc = self.admin.upload(self.org.library, BODY, 201)
        wait_version(self.admin, self.org.library, doc["documentId"], 1)
        events = list(stream(self.admin, self.org.library, "为什么《policy.md》搜不到？请检查索引状态。"))
        self.assertEqual("failed", events[-1][0])
        self.assertIn("上限", events[-1][1]["message"])
        self.assertEqual(1, self.report()["totals"]["blocked"])
        self.assertEqual([], self.server.calls)
