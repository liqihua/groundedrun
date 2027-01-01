"""Run separately with default agent settings and the Ollama URL set to http://127.0.0.1:18174."""
import json
import os
import secrets
import threading
import unittest
import uuid
from http.server import ThreadingHTTPServer

from check_rewrite_fallback import OllamaStub
from test_agent_stream import RUNS, TOOLS, stream
from test_document_locations import upload, wait_version
from test_library_access import Client

TASK = "先翻出《值班手册》，分别核对索引、历史版本，用“巡检间隔”试搜，再查《公告栏》的同步情况。"
PROPOSAL = dict(document="值班手册", status=True, history=True, query="巡检间隔", source="公告栏")


class PlannerChecks(unittest.TestCase):
    def setUp(self):
        self.server = ThreadingHTTPServer(("127.0.0.1", 18174), OllamaStub)
        self.server.requests = []
        self.server.replies = []
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call("/libraries", method="POST", status=201,
                                 data={"name": "规划-" + uuid.uuid4().hex[:12]})["id"]

    def diagnose(self, *replies, task=TASK, client=None):
        self.server.replies = list(replies)
        client = client or self.api
        events = list(stream(client, self.lib, task))
        self.assertEqual([], self.server.replies)
        audit = client.call(RUNS + "/" + events[0][1]["runId"], library=self.lib)
        self.assertEqual(audit["run"]["status"], events[-1][1]["status"])
        for word in ("值班手册", "巡检间隔", "公告栏", "模型私密串"):
            self.assertNotIn(word, json.dumps([audit, events[:-1]], ensure_ascii=False))
        return events, audit["run"], audit["steps"]

    def test_one_proposal_five_real_tools(self):
        doc = upload(self.api, self.lib, "值班手册.md", "巡检间隔为一小时。".encode())
        wait_version(self.api, self.lib, doc["documentId"], 1)
        self.api.call("/knowledge/sources", library=self.lib, method="POST", status=201, data={
            "name": "公告栏", "kind": "github", "repository": "example/shift",
            "path": "docs", "enabled": False, "intervalMinutes": 0,
        })
        events, run, steps = self.diagnose((False, json.dumps(PROPOSAL), (240, 45)))
        self.assertEqual(("completed", "planned", 1, 1, 0, 1),
                         (run["status"], run["executionMode"], run["modelCalls"], run["planningCalls"],
                          run["requestedCalls"], run["meteredCalls"]))
        self.assertEqual((240, 45, 240, 45), (run["inputTokens"], run["outputTokens"],
                                               run["planningInputTokens"], run["planningOutputTokens"]))
        self.assertGreaterEqual(run["planningMs"], 0)
        self.assertEqual(["listDocuments", "getDocumentStatus", "getDocumentVersions",
                          "searchKnowledge", "getSourceSyncStatus"], [s["tool"] for s in steps])
        self.assertEqual(["started", "planning_model", "planning"], [k for k, _ in events[:3]])
        self.assertEqual(5, sum(k == "plan_step" and v["state"] == "SUCCEEDED" for k, v in events))
        (request,) = self.server.requests
        self.assertFalse(request.get("tools"))
        self.assertFalse(request["format"]["additionalProperties"])

    def test_guard_scope_cannot_expand_targets_or_override_conditions(self):
        task = "逐一核对《值班手册.md》和《备用值班手册.md》的解析状态，如发现解析失败，查其修订记录。"
        response = {"范围": "逐份", "条件": "解析失败"}
        for reply in (response | {"范围": "整组"}, response | {"条件": "解析成功"},
                      response | {"范围": "不确定"}, response | {"tool": "getDocumentVersions"}):
            events, run, steps = self.diagnose((False, json.dumps(reply), (100, 12)), task=task)
            self.assertEqual(("clarification", 1, []), (run["status"], run["planningCalls"], steps))
            self.assertFalse(any(k in ("tool_started", "repairing", "tool_selected") for k, _ in events))
            request = self.server.requests[-1]
            self.assertNotIn("值班手册", json.dumps(request, ensure_ascii=False))
            self.assertFalse(request.get("tools"))
        self.api.call(TOOLS + "/getDocumentVersions", library=self.lib, method="PUT",
                      data={"enabled": False}, status=204)
        self.assertEqual("no_tools", self.diagnose(task=task)[1]["status"])
        self.assertEqual(4, len(self.server.requests))

    def test_guard_scope_requires_two_real_statuses_before_filtered_version(self):
        from evaluate_agent import scheduled_trace

        for name in ("值班手册.md", "夜班细则.md"):
            doc = upload(self.api, self.lib, name, b"first")
            wait_version(self.api, self.lib, doc["documentId"], 1)
        second = doc["documentId"]
        upload(self.api, self.lib, "failed.pdf", b"%PDF-invalid", f"/knowledge/documents/{second}/versions")
        wait_version(self.api, self.lib, second, 2, failed=True)
        reply = json.dumps({"范围": "逐份", "条件": "解析失败"})
        events, run, steps = self.diagnose((False, reply, (100, 12)),
                                           task="逐一核对《值班手册.md》和《夜班细则.md》，若解析失败，列出其历史版本。")
        self.assertEqual(("completed", "planned", 1), (run["status"], run["executionMode"], run["modelCalls"]))
        self.assertTrue(scheduled_trace(events, run, steps))
        self.assertEqual([3], [v["stepId"] for k, v in events if k == "plan_step" and v["state"] == "SKIPPED"])
        history = self.api.call(f"/knowledge/documents/{second}/versions", library=self.lib)
        self.assertEqual([v["id"] for v in history], [v["versionId"] for v in events[-1][1]["steps"][-1]["items"]])

    def test_invalid_proposals_never_dispatch_or_fall_back(self):
        for text in ("{", json.dumps(PROPOSAL | dict(document="模型私密串")),
                     json.dumps(PROPOSAL | dict(source="")), json.dumps(PROPOSAL | dict(tool="searchKnowledge")),
                     json.dumps(PROPOSAL | dict(document="公告栏", source="值班手册"))):
            events, run, steps = self.diagnose((False, text, (50, 8)))
            self.assertEqual(("clarification", 1, []), (run["status"], run["modelCalls"], steps))
            self.assertNotIn("模型私密串", str(events))
        self.assertEqual(5, len(self.server.requests))

    def test_permission_and_switch_checked_before_model(self):
        reader = Client(self.api.base)
        name = "agent" + uuid.uuid4().hex[:12]
        reader.sign_in(name, secrets.token_urlsafe(24), register=True)
        self.api.call(f"/libraries/{self.lib}/members", method="PUT", status=204,
                      data={"username": name, "role": "READER"})
        self.assertEqual("no_tools", self.diagnose(client=reader)[1]["status"])
        self.api.call(TOOLS + "/getSourceSyncStatus", method="PUT", status=204,
                      library=self.lib, data={"enabled": False})
        self.assertEqual("no_tools", self.diagnose()[1]["status"])
        self.assertFalse(self.server.requests)

    def test_late_disable_rejects_whole_proposal(self):
        def change_catalog():
            self.api.call(TOOLS + "/getSourceSyncStatus", method="PUT", status=204,
                          library=self.lib, data={"enabled": False})
            return json.dumps(PROPOSAL)

        events, run, steps = self.diagnose((False, change_catalog, (240, 45)))
        self.assertEqual(("no_tools", 1, []), (run["status"], run["planningCalls"], steps))
        self.assertFalse(any(name == "tool_started" for name, _ in events))

    def test_cancellation_while_waiting_for_proposal(self):
        entered, release = threading.Event(), threading.Event()

        def delayed():
            entered.set()
            release.wait(10)
            return json.dumps(PROPOSAL)

        self.server.replies = [(False, delayed, (240, 45))]
        events = stream(self.api, self.lib, TASK)
        try:
            path = RUNS + "/" + next(events)[1]["runId"]
            self.assertTrue(entered.wait(5))
            self.api.call(path + "/cancel", library=self.lib, method="POST")
            rest = list(events)
            self.assertEqual(("done", "cancelled", []), (rest[-1][0], rest[-1][1]["status"], rest[-1][1]["steps"]))
            self.assertNotIn("tool_started", [k for k, _ in rest])
        finally:
            release.set()
            events.close()
        audit = self.api.call(path, library=self.lib)
        self.assertEqual(("cancelled", 0, []), (audit["run"]["status"], audit["run"]["planningCalls"], audit["steps"]))

    def test_unknown_and_excess_usage_prevent_dispatch(self):
        for usage, reason in [([], "missing_usage"), ([(16001, 1)], "input_tokens"), ([(15000, 5001)], "total_tokens")]:
            events, run, steps = self.diagnose((False, json.dumps(PROPOSAL), *usage))
            self.assertEqual(("partial", reason, []), (run["status"], run["budgetReason"], steps))
            self.assertEqual([reason], [v["reason"] for k, v in events if k == "budget_exhausted"])
            self.assertEqual(usage[0] if usage else (None, None), (run["inputTokens"], run["outputTokens"]))

    def test_request_limit_stops_before_second_model_request(self):
        doc = self.api.upload(self.lib, "值班手册正文", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        task = "请查找 policy.md，检查文档解析和索引状态，分析原因。"
        self.server.replies = [(True, {"role": "assistant", "content": "", "tool_calls": [
            {"function": {"name": "listDocuments", "arguments": {"keyword": "policy.md"}}}]}, (210, 12))]
        events = list(stream(self.api, self.lib, task, maxModelCalls=1))
        run = self.api.call(RUNS + "/" + events[0][1]["runId"], library=self.lib)["run"]
        self.assertEqual(("react", "DYNAMIC_TASK", "partial", "model_calls"),
                         (run["executionMode"], run["routeReason"], run["status"], run["budgetReason"]))
        self.assertEqual((1, 1, 1, 1), (run["maxModelCalls"], run["startedCalls"], run["modelCalls"],
                                       len(self.server.requests)))
        self.assertEqual(["listDocuments"], [s["tool"] for s in events[-1][1]["steps"]])
        self.assertEqual(210, run["inputTokens"])

    def test_missing_scope_goes_to_user_and_resume_never_reprompts(self):
        task = "逐一核对《值班手册.md》和《夜班细则.md》，若解析失败，列出其历史版本。"
        for name in ("值班手册.md", "夜班细则.md"):
            doc = upload(self.api, self.lib, name, b"sample")
            wait_version(self.api, self.lib, doc["documentId"], 1)
        for limit in (0, 7):
            if limit:
                self.server.replies = [(False, json.dumps({"范围": "不确定", "条件": "解析失败"}), (140, 11))]
            data = list(stream(self.api, self.lib, task, maxModelCalls=limit))[-1][1]
            path = RUNS + "/" + data["runId"]
            run = self.api.call(path, library=self.lib)["run"]
            self.assertEqual("clarification", data["status"])
            self.assertEqual("UNCONFIRMED_SCOPE" if limit else "HISTORY_SCOPE", run["clarificationReason"])
            self.assertEqual("CONFIRM_SCOPE" if limit else "NO_MODEL_BUDGET", run["routeReason"])
            self.assertEqual(int(bool(limit)), run["maxModelCalls"])
            self.assertEqual(run["startedCalls"], run["modelCalls"])
            resumed = self.api.call(path + "/resume", method="POST", data={"choice": "EACH"}, library=self.lib)
            self.assertEqual("completed", resumed["status"])
            self.assertEqual(["getDocumentStatus"] * 2, [step["tool"] for step in resumed["steps"]])
            self.assertEqual(int(bool(limit)), len(self.server.requests))
        self.assertFalse(self.server.replies)

    def test_react_cumulative_budget_keeps_only_completed_steps(self):
        def pick(name, args):
            return (True, {"role": "assistant", "content": "", "tool_calls": [
                {"function": {"name": name, "arguments": args}}]}, (8100, 50))

        doc = self.api.upload(self.lib, "值班手册正文", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        events, run, steps = self.diagnose(pick("listDocuments", {"keyword": "policy.md"}),
                                           pick("getDocumentStatus", {"document": "policy.md"}),
                                           task="请查找 policy.md，检查文档解析和索引状态，分析原因。")
        self.assertEqual(("react", "partial", "input_tokens", 2, 16200),
                         (run["executionMode"], run["status"], run["budgetReason"], run["modelCalls"], run["inputTokens"]))
        self.assertEqual(["listDocuments"], [s["tool"] for s in steps])
        self.assertEqual(2, len(self.server.requests))
        self.assertNotIn(doc["documentId"], str(self.server.requests[1]))
        self.assertIn("输入 Token", events[-1][1]["answer"])


if __name__ == "__main__":
    unittest.main()
