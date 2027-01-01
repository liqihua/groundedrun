"""Check decisions and single-use continuation against a disposable GroundedRun API."""
import json
import os
import secrets
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.error import HTTPError
from urllib.request import Request

from test_agent_stream import RUNS, TOOLS, post_stream, stream
from test_document_locations import upload, wait_version
from test_library_access import Client

PAIR = "检查《培训甲.md》和《培训乙.md》，如果解析失败就查它的历史版本。"
LOOKUP = "先找到《培训》，检查解析状态和历史版本。"
STATUS = "getDocumentStatus"
HISTORY = "getDocumentVersions"


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class ContinuationTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.library()

    def library(self):
        return self.api.call("/libraries", method="POST", status=201,
                             data={"name": "确认-" + uuid.uuid4().hex[:10]})["id"]

    def pair(self):
        docs = [upload(self.api, self.lib, name, b"sample")["documentId"] for name in ("培训甲.md", "培训乙.md")]
        for doc in docs:
            wait_version(self.api, self.lib, doc, 1)
        return docs

    def detail(self, report):
        return self.api.call(RUNS + "/" + report["runId"], library=self.lib)

    def pending(self, task=PAIR, client=None):
        events = list(stream(client or self.api, self.lib, task))
        self.assertEqual("done", events[-1][0])
        result = events[-1][1]
        self.assertEqual("clarification", result["status"])
        self.assertNotIn("培训", str(events[:-1]))
        self.assertNotIn("planning_model", [k for k, _ in events])
        if task == PAIR:
            self.assertEqual([], result["steps"])
            self.assertEqual(["EACH", "ANY_BOTH", "ALL_BOTH", "FIRST", "SECOND"],
                             [option["key"] for option in result["clarification"]["options"]])
        return result

    def resume(self, parent, key):
        path = RUNS + "/" + parent["runId"] + "/resume/stream"
        events = list(post_stream(self.api, self.lib, path, dict(choice=key)))
        self.assertEqual(["started", "planning"], [k for k, _ in events[:2]])
        self.assertEqual(("USER_CHOICE", 0), (events[1][1]["routeReason"], events[1][1]["maxModelCalls"]))
        self.assertFalse(any(k in ("planning_model", "tool_selected", "repairing") for k, _ in events))
        self.assertEqual("done", events[-1][0])
        report = events[-1][1]
        audit = self.detail(report)
        run = audit["run"]
        self.assertEqual(parent["runId"], run["parentRunId"])
        self.assertEqual(report["runId"], self.detail(parent)["run"]["resumedBy"])
        self.assertEqual(("direct", "USER_CHOICE", 0, 0, 0, 0),
                         (run["executionMode"], run["routeReason"], run["maxModelCalls"],
                          run["startedCalls"], run["modelCalls"], run["inputTokens"]))
        self.assertEqual([(s["stepId"], s["reason"]) for s in audit["skipped"]],
                         [(s["stepId"], s["reason"]) for k, s in events if k == "plan_step" and s["state"] == "SKIPPED"])
        for item in ["培训"] + [s["items"][0]["file"]["documentId"] for s in report["steps"]
                           if s["tool"] == STATUS and s["items"]]:
            self.assertNotIn(item, str([events[:-1], audit, self.detail(parent)]))
        return report

    def test_all_scopes_recheck_new_versions_and_read_only_the_selected_history(self):
        a, b = self.pair()
        first = self.pending()
        self.assertEqual("HISTORY_SCOPE", self.detail(first)["run"]["clarificationReason"])
        # Change state while the user is deciding. The original version must never be reused.
        upload(self.api, self.lib, "broken.pdf", b"%PDF-invalid", f"/knowledge/documents/{b}/versions")
        wait_version(self.api, self.lib, b, 2, failed=True)
        expected = {"EACH": [b], "ANY_BOTH": [a, b], "ALL_BOTH": [], "FIRST": [], "SECOND": [b]}
        for key, documents in expected.items():
            with self.subTest(choice=key):
                child = self.resume(first if key == "EACH" else self.pending(), key)
                self.assertEqual("completed", child["status"])
                steps = child["steps"]
                self.assertEqual([STATUS, STATUS] + [HISTORY] * len(documents), [s["tool"] for s in steps])
                self.assertEqual([a, b], [s["items"][0]["file"]["documentId"] for s in steps[:2]])
                self.assertEqual(2, steps[1]["items"][0]["latestVersion"])
                for doc, history in zip(documents, steps[2:]):
                    versions = self.api.call(f"/knowledge/documents/{doc}/versions", library=self.lib)
                    self.assertEqual([v["id"] for v in versions], [v["versionId"] for v in history["items"]])
                self.assertTrue(all(s["reason"] == "CONDITION_FALSE" for s in self.detail(child)["skipped"]))

    def test_unknown_index_is_neither_failure_nor_success(self):
        a, b = self.pair()
        upload(self.api, self.lib, "broken.pdf", b"%PDF-invalid", f"/knowledge/documents/{a}/versions")
        wait_version(self.api, self.lib, a, 2, failed=True)
        for condition in ("索引失败", "索引就绪"):
            parent = self.pending(PAIR.replace("解析失败", condition))
            child = self.resume(parent, "FIRST")
            self.assertEqual("partial", child["status"])
            self.assertEqual([STATUS, STATUS], [s["tool"] for s in child["steps"]])
            self.assertEqual(["UNKNOWN_STATE"], [s["reason"] for s in self.detail(child)["skipped"]])

    def test_lookup_choice_rechecked_after_switch_and_candidate_changes(self):
        a, b = self.pair()
        parent = self.pending(LOOKUP)
        audit = self.detail(parent)
        self.assertEqual("DOCUMENT_CHOICE", audit["run"]["clarificationReason"])
        self.assertEqual(["WAITING_USER"] * 2, [s["reason"] for s in audit["skipped"]])
        path = RUNS + "/" + parent["runId"] + "/resume"
        key = next(o["key"] for o in parent["clarification"]["options"] if o["documentId"] == a)
        self.api.call(TOOLS + "/" + HISTORY, library=self.lib, method="PUT", data={"enabled": False}, status=204)
        self.api.call(path, library=self.lib, method="POST", data={"choice": key}, status=409)
        self.assertIsNone(self.detail(parent)["run"]["resumedBy"])
        self.api.call(TOOLS + "/" + HISTORY, library=self.lib, method="PUT", data={"enabled": True}, status=204)
        upload(self.api, self.lib, "培训丙.md", b"new candidate")
        child = self.resume(parent, key)
        self.assertEqual("completed", child["status"])
        self.assertEqual(a, child["steps"][1]["items"][0]["file"]["documentId"])
        self.assertEqual("DOCUMENT", self.detail(child)["run"]["resumeChoice"])

    def test_candidate_dropped_from_top_ten_requires_another_confirmation(self):
        original, _ = self.pair()
        parent = self.pending(LOOKUP)
        key = next(o["key"] for o in parent["clarification"]["options"] if o["documentId"] == original)
        for number in range(10):
            upload(self.api, self.lib, f"培训新增{number}.md", b"new candidate")
        changed = self.resume(parent, key)
        self.assertEqual("clarification", changed["status"])
        self.assertEqual("CANDIDATE_CHANGED", self.detail(changed)["run"]["clarificationReason"])
        self.assertEqual(["listDocuments"], [s["tool"] for s in changed["steps"]])
        options = changed["clarification"]["options"]
        self.assertEqual(10, len(options))
        self.assertNotIn(original, [o["documentId"] for o in options])
        choice = options[-1]
        final = self.resume(changed, choice["key"])
        self.assertEqual("completed", final["status"])
        self.assertEqual(choice["documentId"], final["steps"][1]["items"][0]["file"]["documentId"])

    def test_user_library_membership_and_payload_are_bound_before_claim(self):
        user = "check" + uuid.uuid4().hex[:8]
        reader = Client(self.api.base)
        reader.sign_in(user, secrets.token_urlsafe(20), register=True)
        members = "/libraries/" + self.lib + "/members"
        self.api.call(members, method="PUT", data={"username": user, "role": "READER"}, status=204)
        reader_task = self.pending(client=reader)
        self.api.call(members + "/" + user, method="DELETE", status=204)
        path = RUNS + "/" + reader_task["runId"] + "/resume"
        reader.call(path, library=self.lib, method="POST", data={"choice": "EACH"}, status=403)
        self.api.call(path, library=self.lib, method="POST", data={"choice": "EACH"}, status=404)
        parent = self.pending()
        path = RUNS + "/" + parent["runId"] + "/resume"
        self.api.call(path, library=self.library(), method="POST", data={"choice": "EACH"}, status=404)
        for invalid in [{}, {"choice": "DOCUMENT_0"}, {"choice": "EACH", "task": LOOKUP},
                        {"choice": "FIRST", "documentId": str(uuid.uuid4())}, {"choice": "EACH", "maxModelCalls": 7}]:
            self.api.call(path, library=self.lib, method="POST", data=invalid, status=400)
        self.assertIsNone(self.detail(parent)["run"]["resumedBy"])
        child = self.resume(parent, "EACH")
        self.assertEqual("clarification", child["status"])  # both files missing
        self.assertEqual([(STATUS, "missing")], [(s["tool"], s["status"]) for s in child["steps"]])
        self.assertEqual("DOCUMENT_MISSING", self.detail(child)["run"]["clarificationReason"])

    def test_concurrent_confirmation_creates_exactly_one_child(self):
        parent = self.pending()
        url = self.api.base + RUNS + "/" + parent["runId"] + "/resume?libraryId=" + self.lib

        def submit(key):
            req = Request(url, data=json.dumps({"choice": key}).encode(),
                          headers={"X-GroundedRun": "1", "Content-Type": "application/json"})
            try:
                with self.api.http.open(req, timeout=10) as response:
                    return response.status
            except HTTPError as error:
                error.close()
                return error.code

        with ThreadPoolExecutor(max_workers=2) as executor:
            self.assertEqual([200, 404], sorted(executor.map(submit, ("FIRST", "SECOND"))))
        self.assertEqual(404, submit("EACH"))
        self.assertEqual(2, len(self.api.call(RUNS, library=self.lib)))

    def test_budget_is_checked_before_any_model_or_tool(self):
        for bad in [-1, 8]:
            self.api.call(RUNS, method="POST", library=self.lib,
                          data={"task": PAIR, "maxModelCalls": bad}, status=400)
        for task in ("为什么《培训甲.md》搜不到？请检查索引状态。",
                     "先翻出《值班手册》，分别核对索引、历史版本，用“巡检间隔”试搜，再查《公告栏》的同步情况。"):
            events = list(stream(self.api, self.lib, task, maxModelCalls=0))
            report = events[-1][1]
            self.assertEqual(("partial", []), (report["status"], report["steps"]))
            self.assertFalse(any(k in ("planning_model", "tool_started", "tool_selected") for k, _ in events))
            run = self.detail(report)["run"]
            self.assertEqual((0, 0, 0, "model_calls"),
                             (run["maxModelCalls"], run["modelCalls"], run["startedCalls"], run["budgetReason"]))
        report = list(stream(self.api, self.lib, "列出所有文档", maxModelCalls=0))[-1][1]
        self.assertEqual("completed", report["status"])
        self.assertEqual("BOUND_STEPS", self.detail(report)["run"]["routeReason"])
