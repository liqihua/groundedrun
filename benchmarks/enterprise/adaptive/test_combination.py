"""Run without servers against published measurements and source isolation invariants."""
import csv
import json
import unittest

from compare import BACKENDS, COMBINATION, HERE, cases, summaries, validate_window
from sections import TASKS, LAYOUTS


class CombinationTest(unittest.TestCase):
    folder = HERE.parent / "results/19.4"

    def test_window_checks_scope_before_scoring(self):
        detail = dict(perChannel=30, terms=4, covered=2, window=3, reviewRanks=[1, 2, 3])
        candidates = [dict(decision="review_rejected") for _ in range(3)]
        recall = dict(selection=detail, routes=[dict(vectors=3, keywords=3)], uniqueCount=3, candidates=candidates)
        qa = dict(traces=[dict(recall=recall, mode="hybrid")], pages=["a", "a", "b"], run=dict(citations=[]))
        self.assertEqual(3, validate_window(qa, "19.4"))
        qa["pages"][1] = "c"
        with self.assertRaisesRegex(ValueError, "independent sources"):
            validate_window(qa, "19.4")
        qa["pages"][1] = "a"
        for identities in [[("a", "v1"), ("a", "v2")], [("a", "v1"), ("b", "v1")]]:
            qa["run"]["citations"] = [dict(source=dict(documentId=d, versionId=v)) for d, v in identities]
            with self.assertRaisesRegex(ValueError, "Mixed sources"):
                validate_window(qa, "19.3")

    def test_complete_pairs_and_reviews(self):
        expected = {c["id"]: "supported" if c["facts"] else "open" for c in cases()}
        reviews = json.loads((self.folder / "reviews.json").read_text())
        seen = set()
        for name in BACKENDS.values():
            with (self.folder / (name + ".csv")).open() as f:
                rows = list(csv.DictReader(f))
            with self.assertRaises(ValueError):
                list(summaries(rows[:-1], COMBINATION))
            totals = list(summaries(rows, COMBINATION))
            self.assertEqual(list(COMBINATION), [t["version"] for t in totals])
            for r in rows:
                self.assertEqual(expected[r["id"]], r["group"])
                self.assertEqual(int(r["tokens"]), int(r["input"]) + int(r["output"]))
                self.assertLessEqual(int(r["planner_tokens"]), int(r["tokens"]))
                self.assertLessEqual(int(r["planner_calls"]), int(r["calls"]))
                self.assertLessEqual(int(r["multiple_sections"]), int(r["multiple_chunks"]))
                self.assertEqual(int(r["multiple_chunks"]), int(int(r["citations"]) > 1))
                self.assertEqual(int(r["completed"]), int(bool(r["review"])))
                self.assertEqual(int(r["correct"]), int(r["anchors"]) * int(r["reviewed_full"]))
                self.assertEqual(r["linked"], r["citations"])
                if r["review"]:
                    grade = reviews[r["review"]]
                    seen.add(r["review"])
                    self.assertEqual(grade["id"], r["id"])
                    self.assertEqual(len(set(grade["supports"])), int(r["relevant"]))
                    self.assertEqual(bool(grade["full"] and grade["supports"]), bool(int(r["reviewed_full"])))
                if r["group"] == "supported":
                    counts = [int(r["complete_" + k]) for k in ("accepted", "reviewed", "window")]
                    self.assertEqual(sorted(counts), counts)
                    self.assertEqual(1, int(r["completed"]) + int(r["false_refusal"]))
            for t in totals:
                self.assertLessEqual(t["correct"], t["completed"])
                self.assertEqual(27, t["completed"] + t["false_refusal"])
        self.assertEqual(set(reviews), seen)

    def test_control_layouts_are_separate_from_issue_counts(self):
        with (self.folder / "layouts.csv").open() as f:
            rows = list(csv.DictReader(f))
        expected = {(v, t, layout) for v in COMBINATION for t in TASKS for layout in LAYOUTS}
        self.assertEqual(expected, {(r["version"], r["task"], r["layout"]) for r in rows})
        self.assertEqual(len(expected), len(rows))
        for r in rows:
            if int(r["exact_pair"]):
                self.assertEqual("completed", r["status"])
                self.assertEqual("2", r["citations"])
                self.assertEqual(r["layout"] == "chapters", bool(int(r["cross_section"])))
