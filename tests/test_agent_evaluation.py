"""Regression tests for the Agent benchmark itself. No API or model is required."""

import unittest

from agent_report import render
from evaluate_agent import (
    CASES,
    LIST,
    WORDINGS,
    PERMISSION_CASES,
    POLICY,
    SEARCH,
    STATUS,
    SYNC,
    Case,
    check,
    judge,
    summarize,
)


def observation(tools, items):
    report = dict(runId="test", answer="当前可检索版本为 V1，差旅制度.md V1。", status="completed", steps=[])
    run = dict(
        runId="test",
        status="completed",
        model="local",
        modelCalls=2,
        meteredCalls=2,
        inputTokens=60,
        outputTokens=12,
        durationMs=350,
        requestedCalls=len(tools),
    )
    events = [("started", {"runId": "test"})]
    audit = {"run": run, "steps": []}
    for i, tool in enumerate(tools, 1):
        data = items.get(tool, [])
        step = dict(tool=tool, sequence=i, status="ok", durationMs=3)
        report["steps"].append(dict(step, items=data))
        saved = dict(step, resultCount=len(data))
        audit["steps"].append(saved)
        events.extend([("tool_selected", {"tool": tool}), ("tool_finished", saved)])
    events.append(("done", report))
    return events, audit


def report():
    rows = [
        dict(
            key=c.key,
            attempt=1,
            task=c.task,
            required=c.required,
            optional=c.optional,
            multi=len(c.required) > 1,
            selected=list(c.required),
            badCalls=0,
            passed=True,
            selectionCorrect=True,
            runId=c.key,
            tools=[],
            issues=[],
            status="completed",
            durationMs=20,
            inputTokens=11,
            outputTokens=5,
        )
        for c in CASES
    ]
    return dict(
        repeat=1, results=rows, permissions=[dict(key=k, passed=True, actual=403) for k in PERMISSION_CASES]
    )


class AgentEvaluationTest(unittest.TestCase):
    def test_alternate_wording_preserves_case_coverage(self):
        for wording in WORDINGS.values():
            self.assertEqual({c.key for c in CASES}, set(wording))
            self.assertEqual(len(CASES), len(set(wording.values())))
        for case in CASES:
            variants = {wording[case.key] for wording in WORDINGS.values()}
            self.assertEqual(len(WORDINGS) + 1, len(variants | {case.task}))

    def test_tool_choice_is_not_the_evidence_check(self):
        case = Case("lookup", "lookup", (SEARCH,), document=POLICY)
        docs = {POLICY: dict(id="doc", published=1, versions=["v2", "v1"], marker="450 元")}
        hit = dict(documentId="doc", versionId="v1", chunkId="chunk", excerpt="450 元")
        for version, passed in [("v1", True), ("v2", False)]:
            hit["versionId"] = version
            row = judge(case, docs, *observation([SEARCH], {SEARCH: [hit]}))
            self.assertTrue(row["selectionCorrect"])
            self.assertEqual(passed, row["passed"])
            if not passed:
                self.assertIn("unpublished_hit", row["issues"])
        empty = judge(case, docs, *observation([SEARCH], {}))
        self.assertFalse(empty["passed"])
        self.assertIn("top_hit", empty["issues"])

    def test_source_filter_is_verified_independently(self):
        case = Case("source", "sync", (SYNC,), sources=("A",))
        items = [dict(name=name, enabled=False, status="never") for name in ("A", "B")]
        events, audit = observation([SYNC], {SYNC: items})
        events[-1][1]["answer"] = "A、B 尚未同步"
        row = judge(case, {}, events, audit)
        self.assertTrue(row["selectionCorrect"])
        self.assertIn("source_scope", row["issues"])
        self.assertFalse(row["passed"])

    def test_extra_duplicate_missing_and_unmetered_calls(self):
        case = Case("list", "list", (LIST,), optional=(STATUS,))
        events, audit = observation([LIST, LIST, SEARCH], {})
        audit["run"]["meteredCalls"] = 1
        row = judge(case, {}, events, audit)
        self.assertFalse(row["selectionCorrect"])
        self.assertEqual([SEARCH], row["unexpected"])
        self.assertEqual(2, row["badCalls"])
        self.assertIsNone(row["inputTokens"])
        row = judge(case, {}, *observation([STATUS, LIST], {}))
        self.assertTrue(row["passed"])
        events, audit = observation([LIST], {})
        audit["run"]["requestedCalls"] = 2
        self.assertIn("trace_mismatch", judge(case, {}, events, audit)["issues"])
        self.assertEqual([LIST], judge(case, {}, *observation([], {}))["missing"])

    def test_repair_is_audited_but_does_not_erase_a_missed_model_selection(self):
        case = Case("list", "list", (LIST,))
        events, audit = observation([LIST], {})
        events[1] = ("repairing", {"tool": LIST})
        audit["run"]["requestedCalls"] = 0
        audit["steps"][0]["corrective"] = True
        events[-1][1]["steps"][0]["corrective"] = True
        row = judge(case, {}, events, audit)
        self.assertEqual([LIST], row["repairs"])
        self.assertEqual(["missing_tool"], row["issues"])
        self.assertFalse(row["passed"])
        events.pop(1)
        self.assertIn("trace_mismatch", judge(case, {}, events, audit)["issues"])

    def test_zero_cost_requires_both_audit_and_direct_dispatch(self):
        case = Case("lookup", "request", (LIST,))
        events, audit = observation([LIST], {})
        audit["run"].update(executionMode="direct", modelCalls=0, requestedCalls=0, meteredCalls=0,
                            inputTokens=0, outputTokens=0)
        events[1:2] = [
            ("planning", dict(mode="rules", executionMode="direct", steps=[dict(tool=LIST, stepId=1, requires=[])])),
            ("plan_step", dict(stepId=1, state="RUNNING")),
            ("tool_started", dict(sequence=1, tool=LIST)),
        ]
        events.insert(-1, ("plan_step", dict(stepId=1, state="SUCCEEDED")))
        row = judge(case, {}, events, audit, lambda *_: [])
        self.assertTrue(row["passed"])
        self.assertEqual([], row["selected"])
        self.assertEqual([LIST], row["dispatched"])
        only = summarize([dict(row, multi=False)], [])
        self.assertEqual((0, 0, None), (only["meanTokens"], only["meanModelCalls"], only["selection"]["rate"]))
        self.assertEqual(1, only["wrongCalls"]["total"])
        self.assertEqual(1, only["usageCoverage"]["count"])
        model = dict(row, multi=True, executionMode="react", inputTokens=100, outputTokens=10, modelCalls=2,
                     selectionCorrect=True, selected=[LIST])
        mixed = summarize([dict(row, multi=False), model], [])
        self.assertEqual((55, 110, 1), (mixed["meanTokens"], mixed["meanModelTokens"], mixed["meanModelCalls"]))
        self.assertEqual(1, mixed["selection"]["total"])
        for field, value in (("modelCalls", 1), ("inputTokens", None), ("executionMode", "react"),
                             ("requestedCalls", 1), ("meteredCalls", 1)):
            corrupt = dict(audit, run=audit["run"] | {field: value})
            bad = judge(case, {}, events, corrupt, lambda *_: [])
            self.assertIn("trace_mismatch", bad["issues"])
            self.assertIsNone(bad["inputTokens"])
        events.pop(-2)
        self.assertIn("trace_mismatch", judge(case, {}, events, audit, lambda *_: [])["issues"])

    def test_planned_dispatch_requires_a_metered_proposal_and_matching_audit(self):
        case = Case("lookup", "request", (LIST,))
        events, audit = observation([LIST], {})
        audit["run"].update(executionMode="planned", modelCalls=1, requestedCalls=0, meteredCalls=1,
                            inputTokens=250, outputTokens=45, planningCalls=1, planningMs=200,
                            planningInputTokens=250, planningOutputTokens=45)
        events[1:2] = [
            ("planning_model", {}),
            ("planning", dict(mode="planned", executionMode="planned", steps=[dict(tool=LIST, stepId=1, requires=[])])),
            ("plan_step", dict(stepId=1, state="RUNNING")),
            ("tool_started", dict(sequence=1, tool=LIST)),
        ]
        events.insert(-1, ("plan_step", dict(stepId=1, state="SUCCEEDED")))
        row = judge(case, {}, events, audit, lambda *_: [])
        self.assertTrue(row["passed"])
        self.assertIsNone(row["selectionCorrect"])
        stats = summarize([dict(row, multi=True)], [])
        self.assertEqual((295, 1, 1, 0), (stats["meanTokens"], stats["meanModelCalls"],
                                         stats["planned"]["count"], stats["selection"]["total"]))
        for field, value in (("planningCalls", 0), ("planningInputTokens", 1), ("planningOutputTokens", None),
                             ("planningMs", None), ("meteredCalls", 0), ("requestedCalls", 1), ("executionMode", "react")):
            corrupt = dict(audit, run=audit["run"] | {field: value})
            self.assertIn("trace_mismatch", judge(case, {}, events, corrupt, lambda *_: [])["issues"])
        events.pop(1)
        self.assertIn("trace_mismatch", judge(case, {}, events, audit, lambda *_: [])["issues"])

    def test_cost_denominator_and_nearest_rank_percentiles(self):
        data = report()
        row = data["results"][0]
        row.update(inputTokens=None, outputTokens=None, durationMs=1000)
        summary = summarize(data["results"], data["permissions"])
        self.assertEqual(len(CASES) - 1, summary["usageCoverage"]["count"])
        self.assertEqual(16, summary["meanTokens"])
        self.assertEqual((20, 1000), (summary["p50Ms"], summary["p95Ms"]))
        self.assertEqual(["missing_usage"], check(data, strict=True))
        self.assertIn("missing_usage", check(data, max_avg_tokens=20))
        self.assertIn("latency_budget", check(data, max_p95_ms=999))
        self.assertIn("token_budget", check(data, max_avg_tokens=15))

    def test_incomplete_and_unauthorized_are_always_failures(self):
        data = report()
        self.assertEqual([], check(data, strict=True))
        data["results"][0]["passed"] = False
        self.assertEqual(["quality"], check(data, strict=True))
        data["permissions"][0]["passed"] = False
        self.assertEqual(["permissions"], check(data))
        data["results"].pop()
        data["permissions"].pop()
        self.assertIn("incomplete", check(data))
        self.assertIn("permissions", check(data))

    def test_duplicate_run_and_unrounded_budget(self):
        data = report()
        data["results"][1]["runId"] = data["results"][0]["runId"]
        self.assertIn("incomplete", check(data))
        data = report()
        data["repeat"] = 2
        data["results"] += [dict(r, attempt=2, runId=r["key"] + "-2") for r in data["results"]]
        data["results"][0]["outputTokens"] += 1
        self.assertEqual(["token_budget"], check(data, max_avg_tokens=16))

    def test_offline_report_escapes_text(self):
        data = report()
        data["results"][0]["task"] = "<b>sample</b>"
        data.update(
            summary=summarize(data["results"], data["permissions"]),
            checks={"strict": False, "failures": []},
            backend="pgvector",
            suite="demo",
            libraryId="test",
        )
        self.assertIn("&lt;b&gt;sample&lt;/b&gt;", render(data))


if __name__ == "__main__":
    unittest.main()
