"""Offline regression for the two-document oracle and the 15.4 evaluation cohorts."""
import re
import unittest
from collections import Counter
from dataclasses import replace

import agent_generalization as previous
from agent_guard_cases import FILES, TRANSFER_FILES, cohort, fingerprint
from evaluate_agent import STATUS, VERSIONS, history_decision, judge, scheduled_trace
from evaluate_agent_domains import guard_evidence, guard_events


class GuardEvaluationTest(unittest.TestCase):
    def test_new_material_is_disjoint_and_each_rewording_has_a_fixed_contract(self):
        original = {c.key: c for c in cohort("guards")}
        self.assertEqual(72, len(original))
        self.assertEqual([12] * 6, list(Counter(c.domain for c in original.values()).values()))
        self.assertTrue({f.name for f in previous.FILES.values()}.isdisjoint(f.name for f in FILES.values()))
        tasks = {c.task for c in previous.CASES}
        for split in ("guards", "paraphrase", "blind"):
            cases = cohort(split)
            self.assertTrue(cases)
            self.assertEqual(fingerprint(cases), fingerprint(cohort(split)))
            self.assertNotEqual(fingerprint(cases), fingerprint([replace(cases[0], histories=("other",)), *cases[1:]]))
            for case in cases:
                self.assertNotIn(case.task, tasks)
                tasks.add(case.task)
                self.assertEqual(case.required, (STATUS,) * len(case.targets) + (VERSIONS,) * len(case.histories))
                if split != "guards":
                    source = original[case.key[1:]]
                    self.assertEqual(source, replace(case, task=source.task, key=source.key))
                    for key in set(case.targets + case.histories):
                        self.assertIn(FILES[key].name, case.task)

    def test_final_transfer_uses_new_material_and_phrasings(self):
        def wording(task):
            return re.sub("《[^》]+》", "《文件》", task)

        seen = {wording(c.task) for split in ("guards", "paraphrase", "blind") for c in cohort(split)}
        old_names = {f.name for f in (*FILES.values(), *previous.FILES.values())}
        self.assertTrue(old_names.isdisjoint(f.name for f in TRANSFER_FILES.values()))
        final = cohort("challenge")
        self.assertEqual(36, len(final))
        self.assertEqual(6, len({c.domain for c in final}))
        self.assertEqual(6, sum(c.kind == "pair_control" for c in final))
        self.assertNotEqual(fingerprint(final), fingerprint(final, TRANSFER_FILES))
        origins = {c.key: c for c in cohort("guards")}
        for case in final:
            self.assertNotIn(wording(case.task), seen)
            seen.add(wording(case.task))
            # A skipped handoff names a second file even though it must never be read.
            original = origins[case.key[1:]]
            expected = {TRANSFER_FILES[k].name for k in FILES if FILES[k].name in original.task}
            self.assertEqual(expected, set(re.findall("《([^》]+)》", case.task)))
            for key in case.targets:
                self.assertEqual(FILES[key].broken_update, TRANSFER_FILES[key].broken_update)

    def test_guard_checks_both_status_slots_and_unknown_states(self):
        prior = [dict(tool=STATUS, targetIndex=i) for i in (1, 2)]
        data = {i: dict(status="ok", items=[dict(parseState=p, indexState="pending")])
                for i, p in enumerate(("ready", "failed"), 1)}
        step = dict(tool=VERSIONS, requires=[1, 2], dependsOn=[STATUS], condition="ALL",
                    criteria=[dict(target=1, condition="PARSE_READY"), dict(target=2, condition="INDEX_READY")])
        self.assertEqual("unknown", history_decision(step, prior, data))
        self.assertEqual("run", history_decision(step | dict(condition="ANY"), prior, data))
        self.assertEqual("invalid", history_decision(step | dict(requires=[1]), prior, data))
        step["criteria"][0]["condition"] = "PARSE_FAILED"
        self.assertEqual("skip", history_decision(step, prior, data))
        self.assertEqual("unknown", history_decision(step, prior, {1: data[1]}))

    def test_skipped_slot_is_not_a_tool_call(self):
        plan = [dict(stepId=i, tool=STATUS, targetIndex=i, requires=[]) for i in (1, 2)]
        plan += [dict(stepId=i + 2, tool=VERSIONS, targetIndex=i, requires=[i], dependsOn=[STATUS],
                      condition="PARSE_FAILED") for i in (1, 2)]
        run = dict(status="completed", executionMode="direct", modelCalls=0, requestedCalls=0,
                   inputTokens=0, outputTokens=0, meteredCalls=0)
        events = [("planning", dict(steps=plan, executionMode="direct", mode="rules"))]
        saved, result = [], []
        for i, state in enumerate(("ready", "failed", None), 1):
            if i == 3:
                events.append(("plan_step", dict(stepId=3, state="SKIPPED")))
            slot = 4 if i == 3 else i
            item = dict(sequence=i, tool=plan[slot - 1]["tool"], status="ok")
            saved.append(item)
            result.append(item | dict(items=[dict(parseState=state)]))
            events.extend([("plan_step", dict(stepId=slot, state="RUNNING")), ("tool_started", item),
                           ("tool_finished", item), ("plan_step", dict(stepId=slot, state="SUCCEEDED"))])
        events.append(("done", dict(steps=result)))
        self.assertTrue(scheduled_trace(events, run, saved))
        model_run = run | dict(executionMode="planned", planningMs=10, modelCalls=1, meteredCalls=1,
                               planningCalls=1, inputTokens=100, planningInputTokens=100,
                               outputTokens=10, planningOutputTokens=10)
        planned = [("planning_model", {}), ("planning", dict(steps=plan, executionMode="planned", mode="planned")),
                   *events[1:]]
        self.assertTrue(scheduled_trace(planned, model_run, saved))
        self.assertFalse(scheduled_trace(planned[1:], model_run, saved))
        plan[2]["condition"] = "INDEX_FAILED"
        self.assertFalse(scheduled_trace(planned, model_run, saved))
        plan[2]["condition"] = "PARSE_FAILED"
        plan[2]["requires"] = [2]
        self.assertFalse(scheduled_trace(events, run, saved))
        plan[2]["requires"] = [1]
        result[1]["items"][0]["parseState"] = "pending"
        self.assertFalse(scheduled_trace(events, run, saved))

    def test_wrong_history_or_premature_selection_cannot_earn_credit(self):
        case = next(c for c in cohort("guards") if c.kind == "handoff" and c.histories)
        before, after = case.targets[0], case.histories[0]
        self.assertNotEqual(before, after)
        self.assertEqual(["branch_early"], guard_events(case, [("tool_selected", {"tool": VERSIONS})]))
        docs = {k: dict(id=k, states=["failed", "ready"] if k == before else ["ready", "failed", "ready"],
                        versions=[f"{k}-{n}" for n in range(len(FILES[k].revisions), 0, -1)]) for k in (before, after)}
        publication = "当前可检索版本为 V1"
        answer = FILES[before].name + "解析失败，" + publication + "。" + FILES[after].name + " 最近版本"
        state = dict(file=dict(documentId=before, name=FILES[before].name, withdrawn=False), latestVersion=2,
                     searchableVersion=1, parseState="failed", indexState="pending")
        history = [dict(versionId=v, number=3 - i, parseState=docs[after]["states"][i])
                   for i, v in enumerate(docs[after]["versions"])]
        steps = [dict(tool=STATUS, items=[state], summary=publication, status="ok"),
                 dict(tool=VERSIONS, items=history, status="ok")]
        self.assertEqual([], guard_evidence(case, docs, steps, answer, FILES))
        history[0]["versionId"] = docs[before]["versions"][0]
        self.assertIn("revision_history", guard_evidence(case, docs, steps, answer, FILES))

    def test_only_audited_pre_dispatch_clarifications_count_as_zero(self):
        case = cohort("guards")[0]
        run = dict(runId="id", status="clarification", executionMode="clarify", model="local", durationMs=0,
                   requestedCalls=0, modelCalls=0, meteredCalls=0, planningCalls=0, inputTokens=None, outputTokens=None)
        events = [("started", dict(runId="id")), ("summarizing", {}),
                  ("done", dict(runId="id", status="clarification", steps=[]))]
        row = judge(case, {}, events, dict(run=run, steps=[]))
        self.assertFalse(row["passed"])
        self.assertEqual((0, 0), (row["inputTokens"], row["outputTokens"]))
        run["planningCalls"] = 1
        self.assertIsNone(judge(case, {}, events, dict(run=run, steps=[]))["inputTokens"])


if __name__ == "__main__":
    unittest.main()
