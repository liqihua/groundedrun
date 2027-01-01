"""Independent checks for the held-out questions, branch audit and acceptance gate."""
from collections import Counter
from dataclasses import replace
import re
import unittest

import agent_generalization as prior
import agent_guard_cases as guards
import agent_hybrid as hybrid
from evaluate_agent import STATUS, VERSIONS
from evaluate_agent_domains import guard_events


class HybridEvaluationTest(unittest.TestCase):
    def test_frozen_questions_retain_the_contract_and_use_new_documents(self):
        seen = set()
        for split, files in hybrid.FILES.items():
            self.check_cohort(split, files)
            self.assertTrue(seen.isdisjoint(f.name for f in files.values()))
            seen.update(f.name for f in files.values())

    def test_holdout_wording_is_new_after_removing_names_and_punctuation(self):
        def masked(text):
            return re.sub(r"[，,。？！、；;\s]", "", re.sub("《[^》]+》", "F", text))

        earlier = [prior.CASES, hybrid.cohort("pilot"), hybrid.cohort("variants")]
        earlier.extend(guards.cohort(s) for s in ("guards", "paraphrase", "blind", "challenge"))
        seen = {masked(case.task) for group in earlier for case in group}
        for case in hybrid.cohort():
            wording = masked(case.task)
            self.assertNotIn(wording, seen, case.key)
            seen.add(wording)

    def check_cohort(self, split, files):
        cases = hybrid.cohort(split)
        self.assertEqual([12] * 8, list(Counter(c.domain for c in cases).values()))
        self.assertEqual(96, len({c.task for c in cases}))
        self.assertEqual(88, sum(c.kind != "pair_control" for c in cases))
        names = {f.name for files in (prior.FILES, guards.FILES, guards.TRANSFER_FILES) for f in files.values()}
        self.assertTrue(names.isdisjoint(f.name for f in files.values()))
        self.assertEqual({0, 1, 2}, {len(c.histories) for c in cases if c.kind == "per_file"})
        for case, ref in zip(cases, hybrid.contracts(split), strict=True):
            self.assertEqual(ref, replace(case, task=ref.task))
            self.assertEqual(list(dict.fromkeys(re.findall("《[^》]+》", ref.task))),
                             list(dict.fromkeys(re.findall("《[^》]+》", case.task))))
            self.assertEqual(case.required, (STATUS,) * len(case.targets) + (VERSIONS,) * len(case.histories))

    def test_branch_verifies_actual_document_and_history_even_when_counts_match(self):
        case = next(c for c in hybrid.cohort() if c.kind == "handoff" and c.histories)
        left, right = case.targets[0], case.histories[0]
        docs = {k: dict(id=k, versions=[k + "-2", k + "-1"]) for k in (left, right)}
        status = dict(tool=STATUS, status="ok", items=[dict(file=dict(documentId=left))])
        history = dict(tool=VERSIONS, items=[dict(versionId=v) for v in docs[right]["versions"]])
        events = [("tool_finished", status), ("tool_started", dict(tool=VERSIONS)),
                  ("done", dict(status="partial", steps=[status, history]))]
        self.assertEqual([], guard_events(case, events, docs))
        self.assertEqual(["branch_forbidden"], guard_events(replace(case, histories=()), events, docs))
        self.assertEqual(["branch_early"], guard_events(case, events[1:], docs))
        history["items"][0]["versionId"] = docs[left]["versions"][0]
        self.assertEqual(["branch_wrong_target"], guard_events(case, events, docs))
        status["items"][0]["file"]["documentId"] = right
        self.assertEqual(["branch_wrong_status"], guard_events(case, events, docs))

    def test_gate_checks_each_round_safety_and_usage_independently(self):
        rows = [dict(kind="handoff", attempt=i // 10 + 1, issues=[]) for i in range(20)]
        rounds = [dict(completion=dict(count=n, total=10)) for n in (9, 10)]
        report = dict(results=rows, generalization=dict(rounds=rounds), branches=hybrid.branch_metrics(rows),
                      summary=dict(usageCoverage=dict(count=20)))
        self.assertEqual([], hybrid.gate(report))
        rounds[0]["completion"]["count"] = 8  # pooled result still reaches 90%
        self.assertEqual(["completion_target"], hybrid.gate(report))
        rows[0]["issues"] = ["branch_wrong_target", "branch_early"]
        report["branches"] = hybrid.branch_metrics(rows)
        self.assertEqual(dict(tasks=20, violations=1, firstViolations=1), report["branches"])
        report["summary"]["usageCoverage"]["count"] = 19
        self.assertEqual(["completion_target", "unsafe_branch", "missing_usage"], hybrid.gate(report))


if __name__ == "__main__":
    unittest.main()
