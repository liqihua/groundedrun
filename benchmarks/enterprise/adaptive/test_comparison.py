"""Offline assertions for labelled evidence, adaptive traces, cost and complete paired trials."""
import csv
import json
import unittest

from compare import BACKENDS, HERE, TREES, cases, summaries, validate_window


class ComparisonTest(unittest.TestCase):
    def test_window_validation(self):
        detail = dict(perChannel=50, terms=3, covered=2, window=8, reviewRanks=[1, 2, 3, 4])
        recall = dict(selection=detail, routes=[dict(keywords=46, vectors=50)], uniqueCount=10,
                      candidates=[dict(decision="review_rejected")] * 4 + [dict(decision="section_cut")] * 4
                      + [dict(decision="selection_cut")] * 2)
        qa = dict(traces=[dict(recall=recall, mode="hybrid")])
        self.assertEqual(8, validate_window(qa, "19.2"))
        with self.assertRaises(ValueError):
            validate_window(qa, "19.1")
        for change in (dict(covered=5), dict(window=9), dict(perChannel=30), dict(window=4), dict(reviewRanks=[4, 7])):
            recall["selection"] = dict(detail, **change)
            with self.assertRaises(ValueError):
                validate_window(qa, "19.2")
        recall["selection"] = detail
        recall["candidates"][-1] = dict(decision="accepted")
        with self.assertRaises(ValueError):
            validate_window(qa, "19.2")

    def test_independent_prompt_check_counts(self):
        with (HERE / "probe.csv").open() as f:
            rows = list(csv.DictReader(f))
        self.assertEqual(24, len({row["question"] for row in rows}))
        self.assertEqual(8, len({row["expected"] for row in rows}))
        self.assertEqual([15, 19], [sum(row[release] == row["expected"] for row in rows)
                                   for release in ("19.1", "19.2")])

    def test_public_results(self):
        labels = {c["id"]: bool(c["facts"]) for c in cases()}
        reviews = json.loads((HERE / "reviews.json").read_text())
        seen = set()
        for backend in BACKENDS.values():
            path = HERE.parent / "results/19.2" / (backend + ".csv")
            with path.open() as f:
                rows = list(csv.DictReader(f))
            with self.assertRaises(ValueError):
                list(summaries(rows[:-1] + [rows[0]]))
            totals = list(summaries(rows))
            self.assertEqual(list(TREES), [t["version"] for t in totals])
            for r in rows:
                self.assertEqual(labels[r["id"]], r["group"] == "supported")
                self.assertGreaterEqual(int(r["calls"]), int(r["planner_calls"]))
                self.assertLessEqual(int(r["planner_tokens"]), int(r["tokens"]))
                self.assertEqual(int(r["tokens"]), int(r["input"]) + int(r["output"]))
                self.assertEqual(int(r["completed"]), int(r["status"] == "completed"))
                self.assertEqual(int(r["correct"]), int(r["anchors"]) * int(r["reviewed_full"]))
                self.assertLessEqual(int(r["relevant"]), int(r["linked"]))
                self.assertLessEqual(int(r["linked"]), int(r["citations"]))
                if r["review"]:
                    self.assertEqual(reviews[r["review"]]["id"], r["id"])
                    seen.add(r["review"])
                self.assertEqual(bool(r["review"]), bool(int(r["completed"])))
                if labels[r["id"]]:
                    for k in ("5", "10", "20"):
                        self.assertEqual(int(r["complete" + k]), int(float(r["recall" + k]) == 1))
                    self.assertLessEqual(int(r["complete5"]), int(r["complete_window"]))
                    self.assertLessEqual(int(r["complete_accepted"]), int(r["complete_reviewed"]))
                    self.assertLessEqual(int(r["complete_reviewed"]), int(r["complete_window"]))
            for t in totals:
                self.assertEqual(27, t["false_refusal"] + t["completed"])
                self.assertLessEqual(t["correct"], t["completed"])
                self.assertLessEqual(t["recall5"], t["recall20"])
            self.assertEqual(0, totals[0]["planner_calls"])
            self.assertGreater(totals[1]["planner_calls"], 0)
            self.assertEqual([0, 0], [t["adaptive"] for t in totals[:2]])
            for row in totals[2:]:
                self.assertGreater(row["adaptive"], 0)
        self.assertEqual(set(reviews), seen)
