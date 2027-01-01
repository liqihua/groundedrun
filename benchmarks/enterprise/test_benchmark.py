"""Offline checks. These tests need neither model credentials nor a database."""
import csv
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from benchmark import fingerprint, ranked, usage
from compare import compare, load
from corpus import HERE, MANIFEST, cases, digest, question, read_page
from metrics import group, load_trials, outcome, rank
from probes import ANCHORS, FAULT_PAGES, anchored, assess_state, review_window


class BaselineTests(unittest.TestCase):
    def test_published_results_reconcile_with_the_frozen_sample(self):
        expected = {"pgvector": (82, 91, 23, 313, 427953, 7), "milvus": (86, 95, 27, 297, 400011, 8)}
        for backend, totals in expected.items():
            with self.subTest(backend=backend), (HERE / "results" / (backend + ".csv")).open() as stream:
                rows = list(csv.DictReader(stream))
                self.assertEqual([(r["key"], r["topic"]) for r in rows], [(c[0], c[1]) for c in cases()])
                self.assertEqual({r["key"] for r in rows if r["qa_status"]}, set(ANCHORS))
                self.assertEqual({r["key"] for r in rows if r["auto_v2"]}, set(FAULT_PAGES))
                for row in rows:
                    for m in ("auto", "low"):
                        hit = row[m + "_status"] == "completed" and bool(row[m + "_rank"])
                        self.assertEqual(hit, row[m + "_outcome"] == "completed_with_reference")
                        if hit:
                            self.assertIn("searchKnowledge:ok:", row[m + "_tools"])
                    self.assertEqual(["0"] * 3, [row["low_" + f] for f in ("calls", "input", "output")])
                self.assertEqual(totals, (
                    sum(bool(r["hybrid"]) for r in rows),
                    sum(r["auto_status"] == "completed" for r in rows),
                    sum(r["auto_outcome"] == "completed_with_reference" for r in rows),
                    sum(int(r["auto_calls"]) for r in rows),
                    sum(int(r["auto_input"]) + int(r["auto_output"]) for r in rows),
                    sum(r["low_outcome"] == "completed_with_reference" for r in rows),
                ))

    def test_comparison_rejects_missing_cases_and_unknown_usage(self):
        path = HERE / "results" / "pgvector.csv"
        full = path.read_text().splitlines()
        with tempfile.TemporaryDirectory() as temp:
            damaged = Path(temp) / "test.csv"
            damaged.write_text("\n".join(full[:-1]))
            with self.assertRaises(ValueError):
                load(damaged)
            cells = full[1].split(",")
            cells[full[0].split(",").index("auto_input")] = ""
            damaged.write_text("\n".join([full[0], ",".join(cells), *full[2:]]))
            with self.assertRaisesRegex(ValueError, "Unaccounted usage"):
                load(damaged)

    def test_comparison_reconciles_retained_and_lost_references(self):
        for filename in ("pgvector.csv", "milvus.csv"):
            before = load(HERE / "results" / filename)
            after = load(HERE / "results" / "17.4" / filename)
            summary = compare(before, after)
            for mode in ("auto", "low"):
                m = summary["overall"][mode]
                self.assertEqual(m["retained"] + m["lost"], m["before"]["completedWithReference"])
                self.assertEqual(m["retained"] + m["gained"], m["after"]["completedWithReference"])
                self.assertEqual(0, m["after"]["completedWithoutSearch"])
                self.assertEqual(12, summary["probes"]["after"]["controls"][mode])
            self.assertGreater(summary["probes"]["after"]["qaReference"], summary["probes"]["before"]["qaReference"])

    def test_inputs_are_locked_and_separated(self):
        self.assertEqual(fingerprint(), "756cb3a1ef9df15dd2a9078de8d4fb76039669fd013b5359e8329331b2d7189a")
        docs, labels = MANIFEST["pages"], cases()
        self.assertEqual(273, len(docs))
        self.assertEqual(273, len({v[2] for v in docs.values()}))
        self.assertEqual(150, len(labels))
        self.assertEqual(150, len({c[0] for c in labels}))
        self.assertEqual(150, len({c[3] for c in labels}))
        self.assertEqual(50, sum(c[1] == "incident" for c in labels))
        for key, _, gold, _ in labels:
            self.assertTrue(gold and all(g.startswith(key[0]) and g in docs for g in gold))
        for prefix in ("d", "f"):
            self.assertEqual(75, sum(c[0].startswith(prefix) for c in labels))
        self.assertLessEqual(ANCHORS.keys() | FAULT_PAGES.keys(), {c[0] for c in labels})
        self.assertTrue(all(page in docs for page in FAULT_PAGES.values()))
        reserved = json.loads((HERE / "reserved.json").read_text())
        checksums = {h for _, h in reserved["candidates"]}
        self.assertEqual(len(checksums), 30)
        self.assertTrue(checksums.isdisjoint(c[3] for c in labels))

    def test_never_silently_refresh_a_changed_title_or_page(self):
        with tempfile.TemporaryDirectory() as temp:
            cache = Path(temp)
            case = ("d123", "test", ["d187"], digest("提问".encode()))
            path = cache / "d123.txt"
            path.write_text("提问", encoding="utf-8")
            self.assertEqual("提问", question(cache, case))
            path.write_text("改写", encoding="utf-8")
            with self.assertRaises(ValueError):
                question(cache, case)
            (cache / (MANIFEST["pages"]["d187"][1] + ".mdx")).write_text("x")
            with self.assertRaises(ValueError):
                read_page(cache, "d187")

    def test_chunk_rank_keeps_repeats_and_checks_identity(self):
        lookup = {"id": ("d187", dict(version="uuid", chunks=["chunk"]))}
        hit = dict(documentId="id", version=1, versionId="uuid", chunkId="chunk")
        self.assertEqual(["d187"], ranked([hit], lookup))
        for change in [dict(versionId="other"), dict(chunkId="x"), dict(version=2)]:
            with self.assertRaises(ValueError):
                ranked([hit | change], lookup)
        self.assertEqual(3, rank(["a", "a", "b"], ["b"]))
        self.assertIsNone(rank(["a"] * 5 + ["b"], ["b"]))

    def test_api_completion_alone_cannot_pass(self):
        row = dict(run=dict(status="completed"), tools=[dict(tool="listDocuments", status="ok")], pages=[])
        self.assertEqual("completed_without_search", outcome(row, ["a"], True))
        row["tools"] = [dict(tool="searchKnowledge", status="ok")]
        self.assertEqual("both_miss", outcome(row, ["a"], None))
        self.assertEqual("lost_reference", outcome(row, ["a"], 3))
        row["pages"] = ["a"]
        self.assertEqual("completed_with_reference", outcome(row, ["a"], True))
        row["run"] = dict(status="partial", budgetReason="model_calls", maxModelCalls=0)
        self.assertEqual("zero_budget", outcome(row, ["a"], False))

    def test_incomplete_metering_never_becomes_free(self):
        run = dict(startedCalls=1, modelCalls=1, meteredCalls=0, inputTokens=None,
                   outputTokens=None, executionMode="react", durationMs=1, status="partial", routeReason="DYNAMIC_TASK")
        self.assertIsNone(usage(run, [], []))
        item = dict(run=run, tools=[], tokens=None, outcome="other_incomplete", rank=None)
        stats = group([dict(rank=None, auto=item, low=item)])["auto"]
        self.assertIsNone(stats["input"])
        self.assertEqual(0, stats["verifiedUsage"])
        stopped = dict(run, startedCalls=0, modelCalls=0, maxModelCalls=0, budgetReason="model_calls")
        self.assertEqual(0, usage(stopped, [], []))
        self.assertIsNone(usage(stopped, [("planning_model", {})], []))

    def test_missing_and_interrupted_trials_stop_reporting(self):
        with tempfile.TemporaryDirectory() as temp, patch("metrics.fingerprint", return_value="stamp"):
            root = Path(temp)
            with self.assertRaises(FileNotFoundError):
                load_trials(root, {})
            (root / "trials").mkdir()
            key = cases()[0][0]
            (root / "trials" / (key + ".json")).write_text(json.dumps(dict(key=key, started="auto")))
            with self.assertRaises(ValueError):
                load_trials(root, {key[0]: {}})

    def test_review_window_and_anchors(self):
        hits = [dict(ranking=dict(bm25Rank=None, vectorScore=s)) for s in (.39, .40, .90, .99)]
        self.assertEqual(hits[1:3], review_window(hits))
        self.assertEqual(hits[1:], review_window(hits, guide=True))
        hits[0]["ranking"]["bm25Rank"] = 2
        self.assertEqual(hits[:3], review_window(hits))
        self.assertTrue(anchored("a b", ["a", "b|c"]))
        self.assertFalse(anchored("a", ["a", "b|c"]))

    def test_fault_requires_correct_version_evidence(self):
        run = dict(status="completed", runId="r", startedCalls=0, modelCalls=0, meteredCalls=0,
                   executionMode="direct", inputTokens=0, outputTokens=0)
        doc = dict(file=dict(documentId="a"), latestVersion=2, searchableVersion=1, parseState="failed")
        step = dict(tool="getDocumentStatus", status="ok", items=[doc])
        report = dict(runId="r", status="completed", answer="当前可检索版本为 V1。最新版本解析失败。", steps=[step])
        detail = dict(run=run, steps=[step])
        events = [("done", report)]
        self.assertTrue(assess_state(events, detail, "a", 2, 1, "failed")["passed"])
        self.assertFalse(assess_state(events, detail, "a", 3, 3, "ready")["passed"])
        self.assertFalse(assess_state(events, detail, "b", 2, 1, "failed")["passed"])


if __name__ == "__main__":
    unittest.main()
