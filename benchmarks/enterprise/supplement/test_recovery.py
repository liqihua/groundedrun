import csv
import json
import unittest

import audit_pairs as audit


class RecoveryTest(unittest.TestCase):
    def test_every_group_is_required_even_with_multiple_alternatives(self):
        groups = [["a", "b"], ["c", "d"]]
        self.assertEqual(0, audit.covered(groups, ["a", "b", "a"]))
        self.assertEqual(1, audit.covered(groups, ["b", "d"]))
        self.assertEqual(1, audit.covered([["a", "b"], ["b", "c"]], ["b"]))

    def test_reject_cross_source_and_invalid_anchors(self):
        origin = dict(route="primary", anchorId="a", distance=7)
        item = dict(chunkId="b", rank=1, origins=[origin], decision="review_rejected")
        first = dict(backend="pgvector", mode="hybrid", recall=dict(candidates=[dict(chunkId="a")]))
        extra = dict(first, vectorCount=0, recall=dict(strategy="recovery", routes=[],
                                                     uniqueCount=2, candidates=[item]))
        self.assertEqual([item], audit.recovery(extra, first, {"a": "f:1", "b": "f:8"}))
        for loc in ("g:8", "f:7", "f:9"):
            with self.assertRaises(ValueError):
                audit.recovery(extra, first, {"a": "f:1", "b": loc})
        origin["route"] = "probe"
        with self.assertRaises(ValueError):
            audit.recovery(extra, first, {"a": "f:1", "b": "f:8"})

    def test_full_published_pairs(self):
        reviews = json.loads((audit.RESULTS / "reviews.json").read_text())
        used = set()
        for backend in audit.material.BACKENDS.values():
            with (audit.RESULTS / (backend + ".csv")).open() as f:
                rows = list(csv.DictReader(f))
            audit.validate(rows, reviews)
            with self.assertRaises(ValueError):
                audit.validate(rows[1:] + rows[-1:], reviews)
            used.update(r["review"] for r in rows if r["review"])
            self.assertEqual(324, len(rows))
            for r in rows:
                if not int(r["groups"]):
                    self.assertEqual("insufficient", r["status"])
            multi = [r for r in rows if r["dataset"] == "regression" and r["version"] == "19.5"
                     and int(r["groups"]) > 1]
            self.assertEqual(6, len(multi))
            self.assertTrue(all(int(r["complete_cited"]) and int(r["completed"]) for r in multi))
        self.assertEqual(set(reviews), used)
