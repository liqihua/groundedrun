"""Integrity, scoring and cost gates for the paired transfer suite."""
import re
import unittest
from collections import Counter
from dataclasses import replace

import agent_generalization as prior
import agent_guard_cases as guards
import agent_hybrid as hybrid
import agent_scenarios as scenarios
import evaluate_agent as common
import evaluate_agent_transfer as bench
from agent_transfer import CONTROLS, FINAL, KINDS, TRANSFER, cohort, fingerprint, truth


class TransferTest(unittest.TestCase):
    def test_frozen_oracle_and_coverage(self):
        self.check_suite(TRANSFER, "3a017cff06f569c2d06fd8251796285ab84a5e4c4c277e54f870a87cf9b6592f")
        self.check_suite(FINAL, "47180c5fdaef7c1c584c90940188b18f7f7d68ca3a28f0c440d4821149a1917e")

    def check_suite(self, suite, digest):
        cases = cohort(suite)
        self.assertEqual(fingerprint(cases, suite), digest)
        self.assertEqual(Counter(c.kind for c in cases), {k: 16 for k in KINDS} | {k: 8 for k in CONTROLS})
        self.assertEqual(len(cases), len({c.key for c in cases}))
        for domain, *_ in suite.domains:
            self.assertEqual([c.kind for c in cases if c.domain == domain and not c.control], list(KINDS))
        for kind in KINDS[:8]:
            self.assertEqual({False, True}, {bool(c.histories) for c in cases if c.kind == kind})
        for case in cases:
            for k in set(case.targets + case.histories):
                self.assertIn(suite.files[k].name, case.task)
            if case.kind == "pipeline":
                self.assertIn(suite.files[case.targets[0]].body[:-1], case.task)
                self.assertIn(case.source, case.task)
        self.assertEqual({c.choice for c in cases if c.choice}, {"FIRST", "SECOND", "ANY_BOTH", "ALL_BOTH", "EACH"})

    def test_no_reused_wording_even_with_new_names(self):
        def clean(text):
            for *_, a, b in TRANSFER.domains + FINAL.domains:
                text = text.replace(a, "Q").replace(b, "Q")
            return re.sub(r"[\W_]", "", re.sub(r"《[^》]+》", "F", text))

        groups = [common.CASES, prior.CASES, scenarios.SCENARIOS, scenarios.MODEL, scenarios.STRESS, scenarios.TRANSFER]
        groups.extend(guards.cohort(s) for s in ("guards", "paraphrase", "blind", "challenge"))
        groups.extend(hybrid.cohort(s) for s in ("pilot", "variants", "hybrid"))
        seen = {clean(c.task) for group in groups for c in group}
        seen.update(clean(q) for d in common.WORDINGS.values() for q in d.values())
        for case in cohort() + cohort(FINAL):
            self.assertNotIn(clean(case.task), seen, case.key)
            seen.add(clean(case.task))
        names = {f.name for group in [prior.FILES, guards.FILES, guards.TRANSFER_FILES,
                                     scenarios.FILES, *hybrid.FILES.values()] for f in group.values()}
        for suite in (TRANSFER, FINAL):
            self.assertTrue(names.isdisjoint(f.name for f in suite.files.values()))
            names.update(f.name for f in suite.files.values())
        self.assertTrue(set(TRANSFER.sources).isdisjoint(FINAL.sources))

    def test_unknown_does_not_mean_failed(self):
        for state in ("INDEX_FAILED", "INDEX_READY"):
            self.assertIsNone(truth(("ALL", (("A", state),)), "A"))
            terms = (("A", state), ("B", "PARSE_READY"))
            self.assertIs(truth(("ANY", terms), "A"), True)
            self.assertIs(truth(("ALL", terms), "AB"), False)
            self.assertIsNone(truth(("ALL", terms), "A"))

    def test_check_dormant_branch_even_when_outputs_coincide(self):
        case = next(c for c in cohort() if c.kind == "trailing" and not c.histories)
        steps = [dict(tool=common.STATUS, targetIndex=1),
                 dict(tool=common.VERSIONS, targetIndex=2, requires=[1], condition="PARSE_FAILED")]
        case = replace(case, expression="B-", destinations="A", targets=("B0",))
        self.assertTrue(bench.plan_matches(case, steps))
        for change in (dict(targetIndex=1), dict(requires=[]), dict(condition="PARSE_READY")):
            self.assertFalse(bench.plan_matches(case, [steps[0], steps[1] | change]))

    def test_wrong_dispatches_count_starts_not_just_wrong_runs(self):
        case = next(c for c in cohort() if c.kind == "joint_all" and len(c.histories) == 1)
        docs = {k: dict(id=k, versions=[k]) for k in case.targets}
        status = [dict(tool=common.STATUS, status="ok", items=[dict(file=dict(documentId=k))]) for k in case.targets]
        history = dict(tool=common.VERSIONS, items=[dict(versionId=case.histories[0])])
        calls = [("tool_finished", s) for s in status]
        start = ("tool_started", dict(tool=common.VERSIONS))

        def check(expected, events, steps):
            trace = events + [("done", dict(steps=steps))]
            self.assertEqual(expected, bench.wrong_dispatches(case, trace, dict(steps=steps), docs, False))

        check(0, calls + [start], status + [history])
        check(1, calls + [start], status[::-1] + [history])
        check(1, calls + [start], status + [dict(history, items=[dict(versionId="other")])])
        check(1, calls + [start, start], status + [history, history])
        check(2, [start, start] + calls, status + [history, history])

    def test_gate_rejects_pooled_failures_and_incomplete_costs(self):
        run = dict(status="completed", issues=[], startedCalls=1, modelCalls=1, inputTokens=32,
                   outputTokens=7, wrongBranches=0, badCalls=0, routeReason="scope")
        ask = dict(run, status="clarification")
        row = dict(first=False, passed=True, runs=[ask, run])
        main = bench.summarize([row] * 7 + [dict(row, first=True, runs=[run])] * 153)
        self.assertEqual((167, 7, 167 * 32), (main["modelCalls"], main["clarifications"], main["inputTokens"]))
        controls = bench.summarize([row] * 24)
        self.assertEqual([], bench.failures(dict(main=main, controls=controls)))
        for change in (dict(first=152), dict(passed=159), dict(wrongBranches=1), dict(verified=166)):
            self.assertTrue(bench.failures(dict(main=main | change, controls=controls)))
        self.assertIsNone(bench.summarize([dict(row, runs=[dict(ask, issues=["unverified_usage"])])])["inputTokens"])


if __name__ == "__main__":
    unittest.main()
