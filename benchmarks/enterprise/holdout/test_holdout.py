"""Run without a server, model or GitHub connection."""
import csv
import json
import re
import tempfile
import unittest
from pathlib import Path

from assess import evidence, paired, passage, review_coverage, summarize, verify_citations
from material import BACKENDS, HERE, MANIFEST, cases, question
from trial import COVERAGE, usage


class HoldoutTest(unittest.TestCase):
    def test_frozen_disjoint_titles(self):
        previous = {r[3] for r in json.loads((HERE.parent / "cases.json").read_text())}
        previous.update(r["sha"] for r in json.loads(
            (HERE.parent / "cross_product/questions.json").read_text()) if "sha" in r)
        rows = cases()
        self.assertEqual(72, len(rows))
        self.assertEqual(72, len({r["id"] for r in rows}))
        self.assertEqual(72, len({r["sha"] for r in rows} - previous))
        labels = evidence()
        for p, docs, supported in (("p", 108, 10), ("e", 121, 8), ("h", 35, 9)):
            self.assertEqual(docs, sum(k[0] == p for k in MANIFEST["pages"]))
            self.assertEqual(24, sum(r["id"][0] == p for r in rows))
            self.assertEqual(supported, sum(k[0] == p for k in labels))
        for row in rows:
            self.assertRegex(row["id"], r"^[peh][1-9]\d*$")
            self.assertLess(row["date"], "2026-01-01")
            for page in row["pages"]:
                self.assertEqual(row["id"][0], page[0])
                self.assertIn(page, MANIFEST["pages"])
            for fact in row["facts"]:
                re.compile(fact)
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / (rows[0]["id"] + ".txt")).write_text("edited")
            with self.assertRaises(ValueError):
                question(Path(tmp), rows[0])

    def test_token_meter(self):
        calls = [dict(model="qwen3:1.7b", input=19, output=2)]
        metrics = dict(inputTokens=19, outputTokens=2)
        self.assertEqual(21, usage(calls, metrics)["tokens"])
        self.assertEqual(0, usage([], dict(inputTokens=None, outputTokens=None))["calls"])
        for invalid in ([], calls * 2, [dict(calls[0], model="other")]):
            with self.assertRaises(ValueError):
                usage(invalid, metrics)

    def test_version_and_utf16_boundaries(self):
        from unittest.mock import patch
        raw = "🗂\r\n原文一\n原文二".encode()
        self.assertEqual("原文一", passage(raw, 4, 7))
        suite = {"documents": {"p001": dict(id="doc", version="v1", chunks=["a", "b"])}}
        src = dict(versionNumber=1, versionId="v1", documentId="doc", ordinal=1, chunkId="a")
        citation = dict(source=src, excerpt="原文一")
        qa = dict(cited=["p001"], run=dict(citations=[citation]))
        ranges = {"p001": [(4, 7), (8, 11)]}
        with patch("assess.document", return_value=("p.md", raw)):
            verify_citations(None, suite, qa, ranges)
            for change in (dict(versionId="v2"), dict(ordinal=0), dict(chunkId="b", ordinal=2)):
                citation["source"] = dict(src, **change)
                with self.assertRaises(ValueError):
                    verify_citations(None, suite, qa, ranges)

    def test_rank_is_distinct_from_review(self):
        row = dict(completed=0, complete_with_section=1)
        items = [dict(chunkId="a", decision="accepted"), dict(chunkId="b", decision="review_limit")]
        qa = dict(traces=[dict(recall=dict(candidates=items))])
        for decision, stage in (("review_limit", "before_review"), ("review_rejected", "review"),
                                ("accepted", "after_accept")):
            items[1]["decision"] = decision
            review_coverage(row, qa, {"a": "p001:1", "b": "p001:2"}, [["p001:1"], ["p001:2"]])
            self.assertEqual(stage, row["stage"])

    def test_public_pairs(self):
        keys = {c["id"]: "supported" if c["facts"] else "open" for c in cases()}
        reviews = json.loads((HERE / "reviews.json").read_text())
        seen = set()
        for backend in BACKENDS.values():
            with (HERE.parent / "results/18.5" / (backend + ".csv")).open() as f:
                rows = list(csv.DictReader(f))
            self.assertEqual(144, len(rows))
            self.assertEqual({(v, k) for v in COVERAGE for k in keys},
                             {(r["version"], r["id"]) for r in rows})
            with self.assertRaises(ValueError):
                list(paired(rows[:-1] + [rows[0]]))
            self.assertEqual(2, len(list(paired(rows))))
            for row in rows:
                self.assertEqual(keys[row["id"]], row["group"])
                self.assertEqual(int(row["tokens"]), int(row["input"]) + int(row["output"]))
                self.assertEqual(int(row["false_refusal"]),
                                 int(row["group"] == "supported" and row["status"] == "insufficient"))
                self.assertEqual(int(row["completed"]), int(row["status"] == "completed"))
                self.assertLessEqual(int(row["relevant"]), int(row["linked"]))
                self.assertLessEqual(int(row["linked"]), int(row["citations"]))
                self.assertEqual(int(row["correct"]), int(row["anchors"]) * int(row["reviewed_full"]))
                if row["review"]:
                    review = reviews[row["review"]]
                    self.assertEqual(review["id"], row["id"])
                    self.assertEqual(len(review["supports"]), int(row["relevant"]))
                    seen.add(row["review"])
                self.assertEqual(bool(row["review"]), bool(int(row["completed"])))
            for totals in summarize(rows):
                self.assertEqual(totals["supported"], totals["completed"] + totals["false_refusal"])
                self.assertLessEqual(totals["correct"], totals["completed"])
        self.assertEqual(set(reviews), seen)
