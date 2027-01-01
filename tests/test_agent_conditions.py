"""Guarded history queries, request-local document choices and source scope."""
import os
import unittest
import uuid

from evaluate_agent import LIST, STATUS, VERSIONS, scheduled_trace
from test_agent_stream import RUNS, TOOLS, stream
from test_document_locations import upload, wait_version
from test_library_access import Client


class BranchAuditTest(unittest.TestCase):
    def test_skip_must_agree_with_status_observation_and_dependency(self):
        run = dict(executionMode="direct", modelCalls=0, meteredCalls=0, requestedCalls=0,
                   inputTokens=0, outputTokens=0, status="completed")
        saved = dict(sequence=1, tool=STATUS, status="ok", resultCount=1)
        history = dict(stepId=2, tool=VERSIONS, requires=[1], dependsOn=[STATUS], condition="PARSE_FAILED")
        plan = dict(mode="rules", executionMode="direct", steps=[dict(stepId=1, tool=STATUS, requires=[]), history])
        state = dict(parseState="ready", indexState="failed")
        events = [("planning", plan), ("plan_step", dict(stepId=1, state="RUNNING")),
                  ("tool_started", saved), ("tool_finished", saved), ("plan_step", dict(stepId=1, state="SUCCEEDED")),
                  ("plan_step", dict(stepId=2, state="SKIPPED")), ("done", dict(steps=[saved | dict(items=[state])]))]
        self.assertTrue(scheduled_trace(events, run, [saved]))
        for value in ("failed", "pending", None):
            state["parseState"] = value
            self.assertFalse(scheduled_trace(events, run, [saved]))
        history["condition"] = "INDEX_READY"
        self.assertTrue(scheduled_trace(events, run, [saved]))
        history["requires"] = []
        self.assertFalse(scheduled_trace(events, run, [saved]))
        history.pop("condition")
        self.assertFalse(scheduled_trace(events, run, [saved]))


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class ConditionalHistoryTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.document_ids = []
        self.lib = self.api.call("/libraries", method="POST", status=201,
                                 data={"name": "分支-" + uuid.uuid4().hex[:12]})["id"]

    def add(self, name):
        doc = upload(self.api, self.lib, name, b"sample")
        wait_version(self.api, self.lib, doc["documentId"], 1)
        self.document_ids.append(doc["documentId"])
        return doc["documentId"]

    def assert_history(self, doc, step):
        expected = self.api.call(f"/knowledge/documents/{doc}/versions", library=self.lib)
        self.assertEqual(VERSIONS, step["tool"])
        self.assertEqual([v["id"] for v in expected], [v["versionId"] for v in step["items"]])

    def test_status_changes_between_runs_and_skip_is_auditable(self):
        name = "计量手册.md"
        doc = self.add(name)
        task = "先看《计量手册.md》的解析状态，只有失败才查看历史版本。"
        for failed in (False, True):
            if failed:
                upload(self.api, self.lib, "计量手册.pdf", b"%PDF-invalid", f"/knowledge/documents/{doc}/versions")
                wait_version(self.api, self.lib, doc, 2, failed=True)
            events = list(stream(self.api, self.lib, task))
            report = events[-1][1]
            self.assertEqual("completed", report["status"])
            audit = self.api.call(RUNS + "/" + report["runId"], library=self.lib)
            self.assertTrue(scheduled_trace(events, audit["run"], audit["steps"]))
            self.assertEqual([STATUS, VERSIONS] if failed else [STATUS], [s["tool"] for s in report["steps"]])
            self.assertFalse(any(k in ("repairing", "tool_selected") for k, _ in events))
            self.assertNotIn(name, str(events[:-1]))
            self.assertNotIn(doc, str(events[:-1]))
            if failed:
                self.assert_history(doc, report["steps"][1])
                self.assertEqual(2, report["steps"][1]["items"][0]["number"])
            else:
                self.assertIn("跳过", report["answer"])
        self.api.call(TOOLS + "/" + VERSIONS, library=self.lib, method="PUT", data={"enabled": False}, status=204)
        events = list(stream(self.api, self.lib, task))
        self.assertEqual("no_tools", events[-1][1]["status"])
        self.assertNotIn("tool_started", [k for k, _ in events])

    def test_ambiguous_title_stops_before_guard_and_rechecks_candidate(self):
        chosen = self.add("线路东段.md")
        self.add("线路西段.md")
        unrelated = self.add("其他.txt")
        task = "请把线路那份找出来，核对索引，若索引就绪再列历史版本。"
        events = list(stream(self.api, self.lib, task))
        self.assertEqual("clarification", events[-1][1]["status"])
        self.assertEqual([LIST], [s["tool"] for s in events[-1][1]["steps"]])
        self.assertEqual(["RUNNING", "WAITING_USER", "SKIPPED", "SKIPPED"],
                         [s["state"] for k, s in events if k == "plan_step"])
        for candidate in (unrelated, chosen):
            report = self.api.call(RUNS, library=self.lib, method="POST", data={"task": task, "documentId": candidate})
            if candidate == chosen:
                self.assertEqual("completed", report["status"])
                self.assertEqual(chosen, report["steps"][1]["items"][0]["file"]["documentId"])
                self.assert_history(chosen, report["steps"][2])
            else:
                self.assertEqual("clarification", report["status"])
                self.assertEqual(1, len(report["steps"]))

    def assert_direct_history(self, task, targets, histories, slots):
        events = list(stream(self.api, self.lib, task))
        report = events[-1][1]
        self.assertEqual("completed", report["status"])
        audit = self.api.call(RUNS + "/" + report["runId"], library=self.lib)
        self.assertEqual("direct", audit["run"]["executionMode"])
        self.assertTrue(scheduled_trace(events, audit["run"], audit["steps"]))
        self.assertNotIn("测量", str(events[:-1]))
        for doc in self.document_ids:
            self.assertNotIn(doc, str(events[:-1]))
        self.assertEqual(slots, [v["stepId"] for k, v in events if k == "plan_step" and v["state"] == "SKIPPED"])
        steps = report["steps"]
        self.assertEqual([STATUS] * len(targets) + [VERSIONS] * len(histories), [s["tool"] for s in steps])
        self.assertEqual(targets, [s["items"][0]["file"]["documentId"] for s in steps[:len(targets)]])
        for doc, step in zip(histories, steps[len(targets):]):
            self.assert_history(doc, step)
        if slots:
            self.assertIn("跳过", report["answer"])

    def test_subset_and_joint_conditions_track_each_new_version(self):
        first, second = self.add("测量甲.md"), self.add("测量乙.md")
        pair = [first, second]
        subset = "逐个核对《测量甲.md》与《测量乙.md》，解析失败的再查看其修订记录。"
        joint = "请列出《测量甲.md》与《测量乙.md》的历史版本，若两者均解析失败。"
        for changed, version, failed_docs, skipped in (
            (None, 1, [], [3, 4]),
            (first, 2, [first], [4]),
            (second, 2, pair, []),
            (first, 3, [second], [3]),
        ):
            if changed:
                broken = changed in failed_docs
                upload(self.api, self.lib, "附件.pdf" if broken else "测量甲.md",
                       b"%PDF-invalid" if broken else b"restored", f"/knowledge/documents/{changed}/versions")
                wait_version(self.api, self.lib, changed, version, failed=broken)
            with self.subTest(changed=changed, version=version):
                self.assert_direct_history(subset, pair, failed_docs, skipped)
                both = failed_docs == pair
                self.assert_direct_history(joint, pair, pair if both else [], [] if both else [3, 4])

    def test_cross_target_checks_actual_ids_and_skips_are_not_dispatches(self):
        first, second = self.add("测量甲.md"), self.add("测量乙.md")
        upload(self.api, self.lib, "附件.pdf", b"%PDF-invalid", f"/knowledge/documents/{second}/versions")
        wait_version(self.api, self.lib, second, 2, failed=True)
        for task, targets, histories, slots in [
            ("《测量甲.md》解析和索引成功后，方可查历史版本。", [first], [first], []),
            ("《测量乙.md》解析和索引成功后，才能查看修订历史。", [second], [], [2]),
            ("请列出《测量甲.md》通过解析后的《测量乙.md》的修订记录。", [first], [second], []),
            ("请检查《测量乙.md》是否通过解析，若通过，则查《测量甲.md》的版本历史。", [second], [], [2]),
            ("请查《测量乙.md》的版本记录，前提是《测量甲.md》解析成功。", [first], [second], []),
            ("逐份检查《测量甲.md》和《测量乙.md》，仅调出解析失败文件的版本记录。", [first, second], [second], [3]),
            ("逐个核对《测量甲.md》和《测量乙.md》，解析成功的才查其历史版本。", [first, second], [first], [4]),
            ("请将《测量甲.md》与《测量乙.md》的修订历史列出，若两者解析失败。", [first, second], [], [3, 4]),
            ("请查《测量甲.md》和《测量乙.md》的版本记录，若任一份解析失败。",
             [first, second], [first, second], []),
            ("若《测量乙.md》解析失败或索引失败，再列版本记录。", [second], [second], []),
            ("若《测量乙.md》解析成功且索引就绪，查看版本历史。", [second], [], [2]),
            ("若《测量乙.md》解析失败，查《测量甲.md》的修订记录。", [second], [first], []),
            ("若《测量甲.md》解析失败，查《测量乙.md》的修订记录。", [first], [], [2]),
            ("核实《测量甲.md》和《测量乙.md》，只对解析失败的文档查历史版本。", [first, second], [second], [3]),
            ("若《测量甲.md》索引正常且《测量乙.md》解析失败，查两份的历史版本。",
             [first, second], [first, second], []),
            ("《测量甲.md》和《测量乙.md》都解析成功才查两份的历史版本。", [first, second], [], [3, 4]),
        ]:
            with self.subTest(task=task):
                self.assert_direct_history(task, targets, histories, slots)
        # An unknown destination must never be probed on the false branch.
        for source, expected in [("甲", "completed"), ("乙", "clarification")]:
            task = f"若《测量{source}.md》解析失败，查看《不在本库.md》的历史版本。"
            report = list(stream(self.api, self.lib, task))[-1][1]
            self.assertEqual(expected, report["status"])
            self.assertEqual(1 if source == "甲" else 2, len(report["steps"]))
        for task in ("查《测量甲.md》和《测量乙.md》的历史版本，若解析失败。",
                     "逐个检查《测量甲.md》和《测量乙.md》，解析失败的才查两份的版本记录。"):
            events = list(stream(self.api, self.lib, task))
            self.assertEqual("clarification", events[-1][1]["status"])
            self.assertFalse(any(k in ("tool_started", "planning_model", "repairing") for k, _ in events))
        self.api.call(TOOLS + "/" + VERSIONS, library=self.lib, method="PUT", data={"enabled": False}, status=204)
        events = list(stream(self.api, self.lib, "若《测量乙.md》解析失败，列《测量甲.md》的历史版本。"))
        self.assertEqual("no_tools", events[-1][1]["status"])
        self.assertFalse(any(k == "tool_started" for k, _ in events))

    def test_filename_is_not_a_substring_and_source_must_stay_scoped(self):
        self.add("备用测量说明.md")
        for task in ("检查《测量说明.md》解析状态。", "先找到《测量说明.md》再查版本历史。"):
            report = list(stream(self.api, self.lib, task))[-1][1]
            self.assertEqual("clarification", report["status"])
            self.assertNotIn(VERSIONS, [s["tool"] for s in report["steps"]])
        for i, name in enumerate(("计量日报", "计量日报备份")):
            self.api.call("/knowledge/sources", library=self.lib, method="POST", status=201, data={
                "name": name, "kind": "github", "repository": f"example/metrology-{i}",
                "path": "docs", "enabled": False, "intervalMinutes": 0})
        for task, names in [("想看的是计量日报的同步结果。", ["计量日报"]),
                            ("计量月报那边的资料上次同步如何？", []),
                            ("查看所有知识源同步状态。", ["计量日报", "计量日报备份"])]:
            report = list(stream(self.api, self.lib, task))[-1][1]
            self.assertEqual("completed", report["status"])
            self.assertEqual(names, sorted(item["name"] for item in report["steps"][0]["items"]))


if __name__ == "__main__":
    unittest.main()
