"""Offline checks on pinned inputs, scoring boundaries and public paired results."""
import csv
import json
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch

from dataset import HERE, MANIFEST, cases, fingerprint, question
from score import BACKENDS, PIN, TREES, qa_scores, signature, summarize


class CrossProductTest(unittest.TestCase):
    def test_pinned_and_disjoint(self):
        self.assertEqual(PIN, fingerprint())
        rows = cases()
        self.assertEqual(80, len(rows))
        self.assertEqual(20, sum("line" in r for r in rows))
        for p, count, supported in (("r", 116, 4), ("m", 89, 10)):
            self.assertEqual(count, sum(k.startswith(p) for k in MANIFEST["pages"]))
            issues = [r for r in rows if "line" not in r and r["id"].startswith(p)]
            self.assertEqual(30, len(issues))
            self.assertEqual(supported, len([r for r in issues if r["facts"]]))
        for row in rows:
            self.assertTrue(row["pages"])
            for page in row["pages"]:
                self.assertIn(page, MANIFEST["pages"])
                self.assertTrue(page.startswith(row["id"][0]))
            for pattern in row["facts"]:
                re.compile(pattern)
        with tempfile.TemporaryDirectory() as work:
            (Path(work) / "r937.txt").write_text("changed")
            with self.assertRaises(ValueError):
                question(Path(work), next(r for r in rows if r["id"] == "r937"))

    @patch("score.document", return_value=("p.md", "先输入密码，再确认提交。".encode()))
    def test_exact_link_is_not_sufficient_and_wrong_page_cannot_pass(self, _):
        case = dict(id="x1", pages=["x001"], facts=["输入密码", "确认提交"])
        cite = dict(number=1, source=dict(ordinal=3), excerpt="先输入密码", text="先输入密码")
        data = dict(cited=["x001"], run=dict(answer="先输入密码，再确认提交。[1]",
                                            status="completed", citations=[cite]))

        def score(full=True):
            grades = {signature("x1", data): dict(id="x1", full=full, supports=[1], note="checked")}
            return qa_scores(None, case, data, grades)

        self.assertEqual(1, score()["linked"])
        self.assertEqual(0, score()["correct"])
        cite["text"] = cite["excerpt"] = "先输入密码，再确认提交。"
        self.assertEqual(1, score()["correct"])
        self.assertEqual(0, score(False)["correct"])
        data["cited"] = ["x002"]
        self.assertEqual(0, score()["anchors"])
        data["run"]["answer"] = "错引 [2]"
        with self.assertRaises(ValueError):
            score()

    def test_paired_results(self):
        reviews = json.loads((HERE / "reviews.json").read_text())
        signatures = set()
        for backend in BACKENDS.values():
            with (HERE.parent / "results" / "17.5" / (backend + ".csv")).open() as f:
                rows = list(csv.DictReader(f))
            expected = {(v, r["id"], mode) for v in TREES for r in cases() for mode in ("auto", "low", "qa")}
            self.assertEqual(len(expected), len(rows))
            self.assertEqual(expected, {(r["version"], r["id"], r["mode"]) for r in rows})
            for row in rows:
                self.assertEqual(int(row["input"]) + int(row["output"]), int(row["tokens"]))
                self.assertEqual(int(row["status"] == "completed"), int(row["completed"]))
                self.assertEqual(int(row["hit"]) * int(row["completed"]), int(row["grounded"]))
                if row["mode"] == "low":
                    self.assertEqual(("0", "0"), (row["calls"], row["tokens"]))
                if row["mode"] == "qa" and int(row["completed"]):
                    grade = reviews[row["review"]]
                    signatures.add(row["review"])
                    self.assertEqual(row["id"], grade["id"])
                    self.assertEqual(int(row["reviewed_full"]), grade["full"])
                    self.assertEqual(int(row["correct"]), int(row["anchors"]) * grade["full"])
                    self.assertEqual(int(row["relevant"]), len(grade["supports"]))
                    self.assertEqual(row["linked"], row["citations"])
            totals = summarize(rows)
            for version in TREES:
                self.assertEqual(60, totals[f"issues/qa/{version}"]["n"])
                self.assertEqual(14, totals[f"supported/qa/{version}"]["n"])
                self.assertEqual(20, totals[f"faq/qa/{version}"]["n"])
        self.assertEqual(signatures, set(reviews))


if __name__ == "__main__":
    unittest.main()
