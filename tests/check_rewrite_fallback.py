"""Run against an isolated API started with GROUNDEDRUN_OLLAMA_URL=http://127.0.0.1:18174."""

import json
import os
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from test_document_locations import wait_version
from test_library_access import Client


class OllamaStub(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        if self.path != "/api/chat":
            self.send_error(404)
            return
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        if not self.server.replies:
            self.send_error(400, "unexpected model call")
            return
        stream, content = self.server.replies.pop(0)
        if isinstance(content, int):
            self.send_error(content, "private-model-diagnostic")
            return
        if content is None:
            time.sleep(14)
            return
        response = {
            "created_at": "2026-01-01T00:00:00Z",
            "model": "qwen3:1.7b",
            "message": {"role": "assistant", "content": content},
            "done": not stream,
        }
        if isinstance(content, dict):
            response["message"] = content
        data = json.dumps(response) + "\n"
        if stream:
            response.update(
                message={"role": "assistant", "content": ""}, done=True, done_reason="stop"
            )
            data += json.dumps(response) + "\n"
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson" if stream else "application/json")
        self.send_header("Content-Length", str(len(data.encode())))
        self.end_headers()
        self.wfile.write(data.encode())


class RewriteChecks(unittest.TestCase):
    def setUp(self):
        self.server = ThreadingHTTPServer(("127.0.0.1", 18174), OllamaStub)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call(
            "/libraries",
            method="POST",
            data={"name": "改写回退-" + uuid.uuid4().hex[:12]},
            status=201,
        )["id"]

    def ask(self, question, proposal, answer=None):
        if isinstance(proposal, list):
            proposal = json.dumps({"queries": proposal})
        self.server.replies = [(True, proposal)]
        if answer:
            self.server.replies.extend([(False, '{"ids":[1],"supported":true}'), (True, answer)])
        result = self.api.ask(self.lib, str(uuid.uuid4()), question=question, rewrite=True)
        self.assertEqual([], self.server.replies, "Check the API's GROUNDEDRUN_OLLAMA_URL")
        detail = self.api.call("/chat/runs/" + result["runId"], library=self.lib)
        self.assertEqual(detail["rewrite"]["queries"], [s["query"] for s in detail["searches"]])
        rewrite = next(s for s in detail["spans"] if s["stage"] == "rewrite")
        expected = "fallback" if detail["rewrite"]["status"] in ("invalid", "unavailable") else "ok"
        self.assertEqual(expected, rewrite["status"])
        return result, detail["rewrite"]

    def test_validation_and_timeout(self):
        question = "AX-410B 在 2026 年如何报修？"
        good = "2026 年 AX-410B 保修流程"
        for proposal in (
            "not JSON",
            [],
            ["  "],
            [good] * 4,
            [good.replace("410B", "410D")],
            [good.replace("2026", "2025")],
            ["AX-410B 保修流程"],
            [good + "额外补贴410元"],
        ):
            with self.subTest(proposal=proposal):
                result, plan = self.ask(question, proposal)
                self.assertEqual("invalid", plan["status"])
                self.assertEqual([question], plan["queries"])
                self.assertEqual("insufficient", result["status"])
        _, plan = self.ask(question, [good, good + "？", question])
        self.assertEqual("applied", plan["status"])
        self.assertEqual([good, question], plan["queries"])
        _, plan = self.ask(question, [question])
        self.assertEqual("unchanged", plan["status"])
        _, plan = self.ask(question, None)
        self.assertEqual("unavailable", plan["status"])
        self.assertEqual([question], plan["queries"])
        self.assertGreaterEqual(plan["ms"], 11500)

    def test_failed_stage_does_not_leak_provider_error(self):
        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        self.server.replies = [(False, 400)]
        response = self.api.call(
            "/chat/threads/" + str(uuid.uuid4()) + "/runs",
            library=self.lib,
            method="POST",
            data={"question": "杭州出差住宿费上限是多少？"},
        ).decode()
        event = response.strip().split("\n\n")[-1]
        self.assertTrue(event.startswith("event:failed"))
        rid = json.loads(event.split("data:", 1)[1])["runId"]
        path = "/chat/runs/" + rid
        detail = self.api.call(path, library=self.lib)
        self.assertEqual("failed", detail["run"]["status"])
        self.assertNotIn("private-model-diagnostic", json.dumps(detail))
        self.assertIn(("review", "failed"), [(s["stage"], s["status"]) for s in detail["spans"]])
        self.api.call(
            path + "/feedback",
            library=self.lib,
            method="PUT",
            data={"rating": "helpful"},
            status=409,
        )

    def test_agent_tool_trace(self):
        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        term = "杭州差旅住宿标准"
        tool = {
            "role": "assistant",
            "content": "",
            "tool_calls": [{"function": {"name": "searchKnowledge", "arguments": {"query": term}}}],
        }
        self.server.replies = [
            (False, '{"verdict":"资料不足","ids":[]}'),
            (True, tool),
            (False, '{"verdict":"原文直接支持","ids":[2]}'),
            (True, "住宿费上限为 450 元 [1]。"),
        ]
        result = self.api.ask(self.lib, str(uuid.uuid4()), rerank=True)
        detail = self.api.call("/chat/runs/" + result["runId"], library=self.lib)
        self.assertEqual("completed", result["status"], detail["spans"])
        self.assertEqual([], self.server.replies)
        call = next(s for s in detail["spans"] if s["stage"] == "searchKnowledge")
        self.assertEqual((term, 2, "ok"), (call["argument"], call["step"], call["status"]))
        step = detail["searches"][call["step"] - 1]
        self.assertEqual(term, step["query"])
        self.assertEqual(1, step["hits"][0]["number"])
        if step["trace"]["rerank"]["status"] == "missing":
            self.assertTrue(
                all(s["status"] == "fallback" for s in detail["spans"] if s["stage"] == "retrieval")
            )

    def test_claims_are_checked_even_after_fallback(self):
        doc = self.api.upload(self.lib, "# 参数\n型号 AX-410B 使用 65W 电源。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for claim, status in [
            ("AX-410B 使用 65W 电源 [1]。", "completed"),
            ("AX-410B 使用 410W 电源 [1]。", "insufficient"),
            ("AX-410D 使用 65W 电源 [1]。", "insufficient"),
        ]:
            with self.subTest(claim=claim):
                result, plan = self.ask("AX-410B 电源功率是多少？", ["AX-410D 电源功率"], claim)
                self.assertEqual("invalid", plan["status"])
                self.assertEqual(status, result["status"])
                self.assertEqual(status == "completed", bool(result["citations"]))


if __name__ == "__main__":
    unittest.main()
