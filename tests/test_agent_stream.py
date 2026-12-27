"""End-to-end checks for the diagnostic event stream on an isolated GroundedRun instance."""

import json
import os
import secrets
import unittest
import uuid
from urllib.request import Request

from test_document_locations import wait_version
from test_library_access import Client

RUNS = "/chat/agent/runs"
TOOLS = "/chat/agent/tools"


def stream(client, library, task):
    request = Request(
        client.base + RUNS + "/stream?libraryId=" + library,
        headers={
            "Content-Type": "application/json",
            "Accept": "text/event-stream, application/problem+json",
            "X-GroundedRun": "1",
        },
        data=json.dumps({"task": task}).encode(),
    )
    with client.http.open(request, timeout=120) as response:
        assert response.headers.get_content_type() == "text/event-stream"
        assert response.headers.get("Cache-Control") == "no-store"
        name, data = "", []
        for raw in response:
            line = raw.decode().rstrip("\r\n")
            if not line and name:
                yield name, json.loads("\n".join(data))
                name, data = "", []
            elif line.startswith("event:"):
                name = line[6:].strip()
            elif line.startswith("data:"):
                data.append(line[5:])


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class AgentStreamTest(unittest.TestCase):
    def setUp(self):
        self.client = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.library()

    def library(self):
        return self.client.call(
            "/libraries", method="POST", status=201, data={"name": "诊断流-" + uuid.uuid4().hex[:10]}
        )["id"]

    def test_live_tool_progress_and_private_history(self):
        doc = self.client.upload(self.lib, "# 杭州差旅\n杭州住宿费上限为 450 元。", 201)
        wait_version(self.client, self.lib, doc["documentId"], 1)
        task = "请查找 policy.md，检查文档解析和索引状态。"
        events = list(stream(self.client, self.lib, task))
        names = [name for name, _ in events]
        self.assertEqual(["started", "planning"], names[:2])
        plan = events[1][1]
        self.assertEqual("rules", plan["mode"])
        self.assertEqual(2, plan["toolCount"])
        self.assertEqual(
            [{"tool": "listDocuments", "dependsOn": []},
             {"tool": "getDocumentStatus", "dependsOn": ["listDocuments"]}],
            plan["steps"],
        )
        self.assertEqual(["summarizing", "done"], names[-2:])
        report = events[-1][1]
        self.assertEqual("completed", report["status"], report)
        self.assertEqual(events[0][1]["runId"], report["runId"])
        self.assertNotIn("policy.md", json.dumps(events[:-1]))
        self.assertIn("getDocumentStatus", [s["tool"] for s in report["steps"]])
        for kind in ["tool_selected", "tool_started", "tool_finished"]:
            steps = [data for name, data in events if name == kind]
            self.assertEqual([s["tool"] for s in report["steps"]], [s["tool"] for s in steps])
        self.assertLess(names.index("tool_started"), names.index("tool_finished"))
        rid = report["runId"]
        recent = self.client.call(RUNS, library=self.lib)
        self.assertEqual([rid], [r["runId"] for r in recent])
        self.assertEqual(len(steps), recent[0]["stepCount"])
        detail = RUNS + "/" + rid
        audit = self.client.call(detail, library=self.lib)
        self.assertEqual(steps, [{k: s[k] for k in steps[0]} for s in audit["steps"]])
        run = audit["run"]
        self.assertTrue(run["model"])
        self.assertEqual(len(steps), run["requestedCalls"])
        self.assertGreaterEqual(run["modelCalls"], 1)
        self.assertLessEqual(run["meteredCalls"], run["modelCalls"])
        self.assertGreaterEqual(run["durationMs"], max(step["durationMs"] for step in steps))
        self.assertNotIn("policy.md", json.dumps([audit, recent]))
        cancel = detail + "/cancel"
        result = self.client.call(cancel, library=self.lib, method="POST")
        self.assertEqual("completed", result["status"])
        other = self.library()
        self.assertEqual([], self.client.call(RUNS, library=other))
        self.client.call(cancel, library=other, method="POST", status=404)
        name = "stream" + uuid.uuid4().hex[:10]
        reader = Client(self.client.base)
        reader.sign_in(name, secrets.token_urlsafe(24), register=True)
        self.client.call(
            f"/libraries/{self.lib}/members",
            method="PUT",
            status=204,
            data={"username": name, "role": "READER"},
        )
        self.assertEqual([], reader.call(RUNS, library=self.lib))
        for prompt in ("检查全部知识源同步情况", "列出全部文档，并查看所有知识源的同步情况"):
            denied = list(stream(reader, self.lib, prompt))
            self.assertEqual(["started", "summarizing", "done"], [kind for kind, _ in denied])
            self.assertEqual("no_tools", denied[-1][1]["status"])
            self.assertEqual([], denied[-1][1]["steps"])
            self.assertNotIn("getSourceSyncStatus", json.dumps(denied))
            audit = reader.call(RUNS + "/" + denied[0][1]["runId"], library=self.lib)
            self.assertEqual(0, audit["run"]["modelCalls"])
        reader.call(detail, library=self.lib, status=404)
        reader.call(cancel, library=self.lib, method="POST", status=404)

    def test_source_ambiguity_and_exact_scope(self):
        for index, name in enumerate(("售后周报", "售后周报备份")):
            self.client.call(
                "/knowledge/sources", library=self.lib, method="POST", status=201,
                data={"name": name, "kind": "github", "repository": f"example/notes-{index}",
                      "path": "docs", "enabled": False, "intervalMinutes": 0},
            )

        events = list(stream(self.client, self.lib, "帮我确认《售后》知识源最近同步了吗？"))
        row = events[-1][1]
        self.assertEqual("clarification", row["status"])
        self.assertFalse(any(s["items"] for s in row["steps"]))
        self.assertNotIn("售后周报", json.dumps(events, ensure_ascii=False))

        events = list(stream(self.client, self.lib, "帮我确认《售后周报》知识源最近同步了吗？"))
        row = events[-1][1]
        self.assertEqual("completed", row["status"])
        self.assertEqual(["售后周报"], [s["name"] for s in row["steps"][0]["items"]])
        self.assertNotIn("售后周报备份", json.dumps(events, ensure_ascii=False))
        self.assertNotIn("售后周报", json.dumps(events[:-1], ensure_ascii=False))

    def test_validation_and_empty_catalog(self):
        for invalid in [" ", "x" * 1025]:
            self.client.call(
                RUNS + "/stream", library=self.lib, method="POST", data={"task": invalid}, status=400
            )
        self.assertFalse(self.client.call(RUNS, library=self.lib))
        for tool in self.client.call(TOOLS, library=self.lib):
            self.client.call(
                TOOLS + "/" + tool["name"],
                library=self.lib,
                method="PUT",
                data={"enabled": False},
                status=204,
            )
        events = list(stream(self.client, self.lib, "查询文档"))
        self.assertEqual("started", events[0][0])
        self.assertEqual("done", events[-1][0])
        self.assertEqual("no_tools", events[-1][1]["status"])
        self.assertEqual([], events[-1][1]["steps"])
        run = self.client.call(RUNS + "/" + events[0][1]["runId"], library=self.lib)["run"]
        self.assertEqual((0, 0, 0), (run["modelCalls"], run["requestedCalls"], run["meteredCalls"]))
        self.assertIsNone(run["inputTokens"])
        self.assertIsNone(run["outputTokens"])


if __name__ == "__main__":
    unittest.main()
