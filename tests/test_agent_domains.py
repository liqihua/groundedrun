"""Regression checks for scoring, independent of Spring and the language model."""
import unittest
from collections import Counter

from agent_report import align
from agent_scenarios import FILES, MODEL, SCENARIOS, STRESS, TRANSFER
from evaluate_agent import LIST, SEARCH, STATUS, VERSIONS, judge
from evaluate_agent_domains import evidence, metrics
from test_agent_evaluation import observation


class DomainEvaluationTest(unittest.TestCase):
    def setUp(self):
        self.cases = {c.key: c for c in SCENARIOS}
        self.docs = {}
        for key, file in FILES.items():
            count = 2 if file.broken_update or file.previous else 1
            self.docs[key] = dict(id=key, published=file.published, chunks=[key + "-chunk"],
                                  versions=[key + str(n) for n in range(count, 0, -1)],
                                  states=["failed" if file.broken_update else "ready"] + ["ready"] * (count - 1))

    def test_suite_separation_and_denominators(self):
        self.assertEqual(36, len(self.cases))
        self.assertEqual(36, len({c.task for c in SCENARIOS}))
        self.assertEqual(Counter(dev=16, holdout=20), Counter(c.split for c in SCENARIOS))
        rows = []
        for c in SCENARIOS:
            self.assertLessEqual(max(Counter(c.required).values(), default=0), 2)
            self.assertLessEqual(len(c.required), 6)
            self.assertTrue(set(c.targets) <= FILES.keys())
            rows.append(dict(split=c.split, domain=c.domain, kind=c.kind, required=c.required,
                             complex=len(c.required) >= 3, issues=[], passed=c.kind != "compare"))
        result = metrics(rows)
        self.assertEqual(20, result["complex"]["total"])
        self.assertEqual(12, result["holdoutComplex"]["total"])
        self.assertEqual(8, result["kind"]["compare"]["total"])
        self.assertEqual(32, result["actionable"]["total"])
        self.assertEqual(0, result["kind"]["compare"]["count"])

    def test_model_probes_do_not_replace_any_other_case(self):
        cases = (*SCENARIOS, *STRESS, *TRANSFER, *MODEL)
        self.assertEqual(64, len({c.key for c in cases}))
        self.assertEqual(64, len({c.task for c in cases}))
        self.assertEqual(Counter(planning=8, dynamic=4), Counter(c.kind for c in MODEL))
        self.assertEqual(6, sum(len(c.required) == 5 for c in MODEL))
        self.assertTrue(all(c.split == "model" and len(c.required) >= 3 for c in MODEL))

    def test_five_tool_probes_are_separate(self):
        self.assertEqual(8, len({c.key for c in STRESS}))
        self.assertEqual(8, len({c.key for c in TRANSFER}))
        self.assertEqual(52, len({c.task for c in (*SCENARIOS, *STRESS, *TRANSFER)}))
        self.assertEqual(52, len({c.key for c in (*SCENARIOS, *STRESS, *TRANSFER)}))
        for case in (*STRESS, *TRANSFER):
            self.assertNotIn(case.key, self.cases)
            self.assertEqual("stress" if case in STRESS else "transfer", case.split)
            self.assertEqual(5, len(set(case.required)))
            self.assertEqual(1, len(case.targets))
            self.assertTrue(FILES[case.targets[0]].published)

    def test_report_alignment_rejects_drift_and_duplicate_attempts(self):
        row = dict(key="a", attempt=1, task="query", model="test", required=[STATUS])
        other = row | dict(key="b")
        report = dict(suite="suite", libraryId="lib", backend="pgvector", fingerprint="abc",
                      repeat=1, results=[row, other])
        self.assertEqual(row, align(report, report | dict(results=[other, row]))[("a", 1)])
        for change in [dict(fingerprint="new"), dict(backend="milvus"), dict(results=[row]),
                       dict(results=[row, row, other]), dict(results=[row, other | dict(model="new")]),
                       dict(results=[row | dict(required=[VERSIONS]), other])]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                align(report, report | change)

    def step(self, tool, items, summary=""):
        return dict(tool=tool, status="ok", items=items, summary=summary)

    def status(self, key):
        f, d = FILES[key], self.docs[key]
        item = dict(file=dict(documentId=key, name=f.name, withdrawn=f.withdrawn),
                    latestVersion=len(d["versions"]), searchableVersion=f.published,
                    parseState=d["states"][0], indexState="ready")
        phrase = "已下架" if f.withdrawn else f"当前可检索版本为 V{f.published}"
        return self.step(STATUS, [item], f.name + phrase)

    def history(self, key):
        versions = self.docs[key]["versions"]
        rows = [dict(versionId=v, number=len(versions) - i, parseState=self.docs[key]["states"][i])
                for i, v in enumerate(versions)]
        return self.step(VERSIONS, rows, FILES[key].name + " 最近版本")

    def test_same_tool_twice_must_cover_both_files(self):
        case = self.cases["hr-pair"]
        steps = [self.status("intern"), self.history("leave"), self.status("leave"), self.history("intern")]
        answer = " ".join(s["summary"] for s in steps)
        events, audit = observation([s["tool"] for s in steps], {})
        result = events[-1][1]
        result["answer"] = answer
        for step, data, saved in zip(result["steps"], steps, audit["steps"]):
            step.update(data)
            saved["resultCount"] = len(data["items"])
        self.assertTrue(judge(case, self.docs, events, audit, evidence)["passed"])
        self.assertIn("revision_history", evidence(case, self.docs, steps[:-1] + [steps[1]], answer))
        self.assertIn("status_count", evidence(case, self.docs, [steps[2]] + steps[1:], answer))
        short, log = observation([STATUS, VERSIONS], {})
        row = judge(case, self.docs, short, log, evidence)
        self.assertCountEqual([STATUS, VERSIONS], row["missing"])

    def test_real_reference_required_even_when_excerpt_looks_right(self):
        case = self.cases["hr-leave"]
        name = FILES["leave"].name
        hit = dict(documentId="leave", version=2, versionId="leave2", chunkId="leave-chunk",
                   excerpt=FILES["leave"].body)
        self.assertFalse(evidence(case, self.docs, [self.step(SEARCH, [hit])], name + " V2"))
        for change in [dict(chunkId="fake"), dict(versionId="leave1"), dict(documentId="intern")]:
            bad = self.step(SEARCH, [hit | change])
            self.assertIn("unpublished_hit", evidence(case, self.docs, [bad], name + " V2"))

    def test_clarification_requires_the_right_candidate_set_and_no_extra_requests(self):
        case = self.cases["hr-which"]
        rows = [dict(documentId=k) for k in case.targets]
        events, audit = observation([LIST], {LIST: rows})
        events[-1][1]["status"] = audit["run"]["status"] = "clarification"
        events[-1][1]["answer"] = "请选择目标文件"
        self.assertTrue(judge(case, self.docs, events, audit, evidence)["passed"])
        events[-1][1]["steps"][0]["items"] = [rows[0], rows[0]]
        self.assertIn("document_list", judge(case, self.docs, events, audit, evidence)["issues"])
        events.insert(1, ("tool_selected", {"tool": STATUS}))
        audit["run"]["requestedCalls"] += 1
        self.assertIn("unexpected_tool", judge(case, self.docs, events, audit, evidence)["issues"])

    def test_negative_request_cannot_pass_by_returning_the_right_history_alone(self):
        case = self.cases["hr-only"]
        events, audit = observation([VERSIONS, SEARCH], {})
        self.assertIn("unexpected_tool", judge(case, self.docs, events, audit, evidence)["issues"])


if __name__ == "__main__":
    unittest.main()
