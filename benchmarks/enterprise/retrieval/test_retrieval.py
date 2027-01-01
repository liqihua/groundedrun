import csv
import unittest

from evaluate import BACKENDS, COVERAGE, HERE, TREES, cases, check_section, evidence, quality, report


class RetrievalEvaluationTest(unittest.TestCase):
    def test_or_within_facts_and_and_across_them(self):
        groups = [["a", "b"], ["c"]]
        partial = quality(groups, ["b", "a", "d", "e", "f", "c"])
        self.assertEqual("1|6", partial["evidence_ranks"])
        self.assertEqual(0.5, partial["recall5"])
        self.assertEqual(0, partial["complete5"])
        self.assertEqual(1, partial["complete10"])
        self.assertEqual(1, partial["mrr20"])
        self.assertLess(partial["ndcg10"], 1)
        self.assertEqual(1, quality(groups, ["a", "c"])["ndcg10"])
        self.assertEqual(0, quality(groups, [])["recall20"])
        for labels, ordered in [([["a"], ["a"]], []), (groups, ["b", "b"]), ([[]], [])]:
            with self.assertRaises(ValueError):
                quality(labels, ordered)

    def test_checks_real_distance_and_document_identity(self):
        item = dict(chunkId="child", rank=1, decision="accepted",
                    origins=[dict(route="section", anchorId="first", distance=-1)])
        trace = dict(embeddingMs=None, rerank=None, vectorCount=0, bm25Count=0,
                     recall=dict(strategy="section", candidates=[item], uniqueCount=1))
        lookup = dict(first="a:2", child="a:1")
        self.assertEqual([item], check_section(trace, ["first"], lookup, "test"))
        for wrong in ["a:2", "a:3", "b:1"]:
            with self.assertRaises(ValueError):
                check_section(trace, ["first"], dict(lookup, child=wrong), "test")
        with self.assertRaises(ValueError):
            check_section(trace, ["child"], lookup, "test")

    def test_coverage_trials(self):
        expected = {(version, mode, c["id"]) for version in COVERAGE
                    for mode in ("qa", "auto", "low") for c in cases()}
        for db, backend in BACKENDS.items():
            with (HERE.parent / "results/18.4" / (backend + ".csv")).open() as file:
                rows = list(csv.DictReader(file))
            self.assertEqual(len(expected), len(rows))
            self.assertEqual(expected, {(r["version"], r["mode"], r["id"]) for r in rows})
            numbers = ("lanes", "false_refusal", "complete5", "complete10", "complete20",
                       "complete_with_section", "section_lookups", "section_hits", "section_cited")
            for row in rows:
                self.assertEqual(int(row["tokens"]), int(row["input"]) + int(row["output"]))
                for field in numbers:
                    if row[field]:
                        row[field] = int(row[field])
                for field in ("recall5", "recall10", "recall20", "mrr20", "ndcg10"):
                    if row[field]:
                        row[field] = float(row[field])
            totals = report(rows, COVERAGE)
            for release, completed, calls, correct in [("18.2", 7, 38, 6), ("18.4", 11, 33, 9)]:
                real = totals["issues/qa/" + release]
                supported = totals["supported/qa/" + release]
                self.assertEqual((completed, 14 - completed), (supported["completed"], supported["false_refusal"]))
                self.assertEqual(correct, supported["correct"])
                self.assertEqual(13, supported["complete5"])
                self.assertEqual(0, totals["open/qa/" + release]["completed"])
                self.assertEqual(16, totals["faq/qa/" + release]["correct"])
                self.assertEqual(calls, real["calls"])
                self.assertEqual(real["citations"], real["relevant"])
            self.assertEqual(14, totals["supported/qa/18.4"]["complete_with_section"])
            latest = totals["issues/qa/18.4"]
            self.assertEqual((4, 16, 3), tuple(latest[f] for f in ("section_lookups", "section_hits", "section_cited")))
            self.assertEqual(16124 if db == "pg" else 15402, latest["tokens"])
            self.assertEqual(18829 if db == "pg" else 18080, totals["issues/qa/18.2"]["tokens"])

    def test_committed_trials(self):
        self.assertEqual(14, len(evidence()))
        expected = {(version, mode, c["id"]) for version in TREES
                    for mode in ("qa", "auto", "low") for c in cases()}
        for db, backend in BACKENDS.items():
            with (HERE.parent / "results/18.2" / (backend + ".csv")).open() as file:
                rows = list(csv.DictReader(file))
            self.assertEqual(480, len(rows))
            self.assertEqual(expected, {(r["version"], r["mode"], r["id"]) for r in rows})
            for row in rows:
                self.assertEqual(int(row["tokens"]), int(row["input"]) + int(row["output"]))
                self.assertEqual(bool(row["recall5"]), row["mode"] == "qa" and row["group"] == "supported")
                for key in ("lanes", "false_refusal", "complete5", "complete10", "complete20"):
                    if row[key]:
                        row[key] = int(row[key])
                for key in ("recall5", "recall10", "recall20", "mrr20", "ndcg10"):
                    if row[key]:
                        row[key] = float(row[key])
            totals = report(rows)
            expected_values = ([(35, 6, 8, 38, 17747), (40, 7, 13, 38, 18820)] if db == "pg" else
                               [(35, 5, 7, 39, 17428), (38, 7, 13, 38, 17887)])
            for release, values in zip(TREES, expected_values, strict=True):
                issues = totals["issues/qa/" + release]
                supported = totals["supported/qa/" + release]
                self.assertEqual(values, (issues["hit"], supported["completed"], supported["complete5"],
                                          issues["calls"], issues["tokens"]))
                self.assertEqual(14, supported["false_refusal"] + supported["completed"])
                self.assertEqual(0, totals["open/qa/" + release]["completed"])
                self.assertEqual(16, totals["faq/qa/" + release]["correct"])
                self.assertEqual(issues["citations"], issues["relevant"])


if __name__ == "__main__":
    unittest.main()
