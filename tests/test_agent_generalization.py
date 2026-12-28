"""Offline regression tests for the 14.5 corpus, decision checks and cost accounting."""
import unittest
from collections import Counter
from dataclasses import replace

import agent_generalization as fresh
import agent_scenarios as old
import evaluate_agent as common
from agent_generalization_metrics import analyze, measure
from agent_report import align, generalization_table
from evaluate_agent import SEARCH, STATUS, VERSIONS
from evaluate_agent_domains import evidence
from test_agent_evaluation import observation


class GeneralizationTest(unittest.TestCase):
    def test_contract_is_fixed_and_disjoint(self):
        self.assertEqual("3e4ff97418f9ba67319eff32aa58a1f61088b3e1944ebfe9e6ec0c0b7c1156a2", fresh.fingerprint())
        original = (*old.SCENARIOS, *old.MODEL, *old.STRESS, *old.TRANSFER, *common.CASES)
        wording = {text for group in common.WORDINGS.values() for text in group.values()}
        self.assertFalse({c.task for c in fresh.CASES} & (wording | {c.task for c in original}))
        self.assertFalse(set(fresh.SOURCES) & set(old.SOURCES))
        self.assertFalse({f.name for f in fresh.FILES.values()} & {f.name for f in old.FILES.values()})
        self.assertEqual(72, len({c.task for c in fresh.CASES}))
        self.assertEqual(72, len({c.key for c in fresh.CASES}))
        self.assertEqual([12] * 6, list(Counter(c.domain for c in fresh.CASES).values()))
        self.assertEqual([6] * 12, list(Counter(c.kind for c in fresh.CASES).values()))
        self.assertEqual(12, sum(len(c.required) == 5 for c in fresh.CASES))
        for c in fresh.CASES:
            self.assertTrue(set(c.targets) <= fresh.FILES.keys())
            self.assertEqual(c.source in fresh.SOURCES, common.SYNC in c.required)
            if SEARCH in c.required:
                self.assertTrue(fresh.FILES[c.targets[0]].published)
        for domain in {c.domain for c in fresh.CASES}:
            yes, no = sorted((c for c in fresh.CASES if c.kind.startswith("branch_") and c.domain == domain),
                             key=lambda c: c.kind, reverse=True)
            a, b = (fresh.FILES[c.targets[0]] for c in (yes, no))
            self.assertEqual(yes.task.replace(a.name, b.name), no.task)
            self.assertNotEqual(a.broken_update, b.broken_update)
            self.assertIn(VERSIONS, yes.required)
            self.assertNotIn(VERSIONS, no.required + no.optional)

    def test_corrected_revision_does_not_publish_the_failed_or_superseded_file(self):
        fixed = fresh.FILES["port_new"]
        self.assertEqual((fixed.previous, None, fixed.body), fixed.revisions)
        self.assertEqual(3, fixed.published)
        self.assertEqual(1, fresh.FILES["port"].published)
        self.assertIsNone(fresh.FILES["port_old"].published)
        self.assertEqual(2, old.FILES["leave"].published)
        self.assertEqual(1, old.FILES["invoice"].published)
        case = next(c for c in fresh.CASES if c.key == "port-search")
        docs = {"port_new": dict(id="doc", versions=["v3", "v2", "v1"], published=3, chunks=["chunk"])}
        hit = dict(documentId="doc", version=3, versionId="v3", chunkId="chunk", excerpt=fixed.body)
        for override, issue in (({}, None), (dict(version=1, versionId="v1"), "unpublished_hit"),
                                (dict(version=2, versionId="v2"), "unpublished_hit"),
                                (dict(excerpt=fixed.previous), "top_hit")):
            steps = [dict(tool=SEARCH, status="ok", items=[hit | override])]
            errors = evidence(case, docs, steps, fixed.name + " V3", fresh.FILES)
            self.assertEqual([issue] if issue else [], errors)

    def test_batching_a_conditional_request_is_not_a_decision(self):
        case = next(c for c in fresh.CASES if c.kind == "branch_yes")
        events, audit = observation([STATUS, VERSIONS], {})
        self.assertEqual([], fresh.branch_errors(case, events))
        # Execution order still looks correct, but both tools were selected in advance.
        events[2], events[3] = events[3], events[2]
        result = common.judge(case, {}, events, audit, lambda *_: [], fresh.branch_errors)
        self.assertFalse(result["passed"])
        self.assertEqual(["branch_early"], result["issues"])
        self.assertFalse(result["evidenceComplete"])
        self.assertEqual(["branch_forbidden"], fresh.branch_errors(replace(case, kind="branch_no"), events))
        self.assertEqual([], fresh.branch_errors(replace(case, kind="compare"), events))
        self.assertEqual(["branch_early"], fresh.branch_errors(case, [
            ("tool_finished", dict(tool=STATUS, status="failed")), ("tool_started", dict(tool=VERSIONS))]))

    def test_first_attempt_and_failed_usage_survive_a_successful_repeat(self):
        direct = dict(key="a", domain="D", kind="branch_no", required=(STATUS,), executionMode="direct",
                      passed=True, issues=[], modelCalls=0, inputTokens=0, outputTokens=0, status="completed")
        model = direct | dict(key="b", kind="branch_yes", required=(STATUS, VERSIONS), executionMode="react",
                              modelCalls=2, inputTokens=60, outputTokens=10)
        rows = [model | dict(attempt=2), direct | dict(attempt=1), direct | dict(attempt=2),
                model | dict(attempt=1, passed=False, issues=["branch_early"], inputTokens=100)]
        data = analyze(rows, 2)
        first, overall = data["first"], data["overall"]
        self.assertEqual(0.5, first["total"]["completion"]["rate"])
        self.assertEqual(0.75, overall["total"]["completion"]["rate"])
        self.assertEqual(1, data["alwaysPassed"]["count"])
        self.assertEqual(["b"], data["changed"])
        self.assertEqual(55, first["total"]["meanTokens"])
        self.assertEqual(45, overall["total"]["meanTokens"])
        self.assertEqual(1, overall["total"]["meanCalls"])
        self.assertEqual(90, overall["withModel"]["meanTokens"])
        self.assertEqual(1, overall["completedButFailed"])
        self.assertEqual(0.6111, overall["failedTokenShare"])
        self.assertEqual(0.5, overall["branches"]["rate"])
        self.assertEqual(0, first["branches"]["count"])
        html = generalization_table(dict(generalization=data, caseFingerprint="test"))
        self.assertIn("61.1%", html)
        self.assertIn("首次完成", html)
        missing = measure([direct, model | dict(inputTokens=None, modelCalls=None)])
        self.assertIsNone(missing["meanTokens"])
        self.assertIsNone(missing["meanCalls"])
        self.assertEqual(1, missing["tokenCoverage"])

    def test_alignment_checks_the_contract_even_with_the_same_library(self):
        data = dict(libraryId="lib", fingerprint="docs", backend="pgvector", suite=fresh.SUITE,
                    caseFingerprint=fresh.fingerprint(), repeat=1, results=[dict(attempt=1, key="a")])
        with self.assertRaisesRegex(ValueError, "contract"):
            align(data, data | dict(caseFingerprint="other"))


if __name__ == "__main__":
    unittest.main()
