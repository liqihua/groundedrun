"""Offline scoring for first-window, reviewed, accepted and cited evidence. No generated text in Git."""
import argparse
import csv
import json
import os
from pathlib import Path
import sys

import paired
import sources
import trial
import assess
import material
from evaluate import inventory, check_section
from probes import anchored
from review import sheet
from score import qa_scores

sys.path.insert(0, str(paired.HERE.parent / "adaptive"))
from compare import validate_window

RESULTS = paired.HERE.parent / "results" / "19.5"
SETS = ("regression", "independent", "confirmation")
PROMPTS = {"19.4": "qa-19.4-guide-v7", "19.5-blind": "qa-19.5-guide-v8", "19.5": "qa-19.5-guide-v9"}


def versions(name):
    return {k: v for k, v in paired.TREES.items() if name != "confirmation" or k != "19.5-blind"}


def inputs(work, name):
    if name != "regression":
        corpus, snap, _, pin, offsets = paired.bundle(name)
        labels = json.loads((corpus.folder / "evidence.json").read_text())
        folder = work / ("new" if name == "independent" else "confirmation")
        return folder, corpus.cases, corpus.manifest, labels, corpus.document, corpus.question, snap, pin, offsets
    return (work, material.cases(), material.MANIFEST, assess.evidence(), material.document,
            material.question, trial.snapshots, trial.PIN, assess.OFFSETS)


def reviews_for(work):
    for name in SETS:
        folder, cases, _, _, _, title, *_ = inputs(work, name)
        yield from sheet(folder, trees=versions(name), samples=lambda: cases, title=title)


def recovery(extra, first, lookup):
    recall = extra["recall"]
    rows, routes = recall["candidates"], recall["routes"]
    if (extra["backend"] != first["backend"] or extra["mode"] != first["mode"]
            or recall["strategy"] != "recovery" or extra["vectorCount"] or len(routes) > 1
            or not len(rows) <= recall["uniqueCount"] <= 600 or len(rows) > 8
            or len({c["chunkId"] for c in rows}) != len(rows)
            or any(r["kind"] != "probe" or r["vectors"] or r["keywords"] > 20 for r in routes)):
        raise ValueError("Invalid supplementary retrieval budget")
    initial = {r["chunkId"] for r in first["recall"]["candidates"]}
    for i, row in enumerate(rows, 1):
        origin, = row["origins"]
        anchor = origin["anchorId"]
        page, ordinal = lookup[row["chunkId"]].split(":")
        parent, pos = lookup[anchor].split(":")
        primary = origin["route"] == "primary" and anchor in initial
        probed = (origin["route"] == "probe" and routes
                  and 1 <= origin["bm25Rank"] <= routes[0]["keywords"])
        if (row["rank"] != i or page != parent or not (primary or probed)
                or int(ordinal) - int(pos) != origin["distance"] or abs(origin["distance"]) > 7
                or row["decision"] not in {"accepted", "review_rejected"}):
            raise ValueError("Invalid anchor, distance or review trace")
    return rows


def covered(groups, locations):
    # A single chunk can state two facts. Completion is checked independently against the answer.
    return int(all(set(g).intersection(locations) for g in groups)) if groups else ""


def inspect(qa, labels, lookup, release):
    first, *extra = qa["traces"]
    recall = first["recall"]
    selection = recall.get("selection")
    n = selection["window"] if selection else min(len(recall["candidates"]), 5)
    validate_window(dict(qa, traces=[first], pages=qa["pages"][:n]), "19.4")
    if (len(extra) > 1 or qa["metrics"]["rewriteEnabled"] or first["mode"] != "hybrid"
            or first["rerank"] or len(qa["citation"]) != 1 or len(qa["understanding"]) > 1
            or len(recall["candidates"]) != min(20, recall["uniqueCount"])):
        raise ValueError("Unexpected paired search")
    initial = recall["candidates"][:n]
    supplement = []
    active = bool(extra and extra[0]["recall"]["strategy"] == "recovery")
    if active:
        if release == "19.4" or any(c["decision"] == "accepted" for c in initial):
            raise ValueError("Recovery outside its allowed path")
        supplement = recovery(extra[0], first, lookup)
    elif extra:
        supplement = check_section(extra[0], [c["chunkId"] for c in initial[:5]], lookup, "section")
    all_hits = initial + supplement
    locations = [lookup[c["chunkId"]] for c in all_hits]
    if [loc.split(":")[0] for loc in locations] != qa["pages"]:
        raise ValueError("Unexpected library or hit order")
    reviewed = {lookup[c["chunkId"]] for c in all_hits if c["decision"] in ("accepted", "review_rejected")}
    accepted = {lookup[c["chunkId"]] for c in all_hits if c["decision"] == "accepted"}
    cited = [lookup[c["source"]["chunkId"]] for c in qa["run"]["citations"]]
    if not set(cited) <= accepted or active and len({x.split(":")[0] for x in accepted}) > 1:
        raise ValueError("Citation outside accepted proof")
    return dict(complete_initial=covered(labels, locations[:n]), complete_window=covered(labels, locations),
                complete_reviewed=covered(labels, reviewed), complete_accepted=covered(labels, accepted),
                complete_cited=covered(labels, cited), cited_chunks="|".join(cited),
                recovery=int(active), recovery_hits=len(supplement) if active else 0,
                recovery_scanned=extra[0]["recall"]["uniqueCount"] if active else 0)


def read(work, db, reviews):
    seen = set()
    for name in SETS:
        folder, cases, manifest, groups, reader, title, snapshot, pin, offsets = inputs(work, name)
        suites = snapshot(folder, db)
        lookup = inventory(folder, db, manifest["roots"])
        raw = (folder / db / "ranges.json").read_bytes()
        ranges = json.loads(raw)
        if (material.digest(raw) != offsets or set(groups) != {q["id"] for q in cases if q["facts"]}
                or set(lookup.values()) != {f"{p}:{n}" for p, arr in ranges.items() for n in range(1, len(arr) + 1)}):
            raise ValueError("Changed reference coverage")
        cache = folder / "data"
        for case in cases:
            key = case["id"]
            labels = groups.get(key, [])
            suite = suites[key[0]]
            refs = {loc for group in labels for loc in group}
            if any(loc not in lookup.values() or loc.split(":")[0] not in case["pages"] for loc in refs):
                raise ValueError("Unknown reference " + key)
            texts = "\n".join(reader(cache, p)[1].decode() for p in case["pages"])
            if not anchored(texts, case["facts"]):
                raise ValueError("Missing fact anchor " + key)
            for release, tree in versions(name).items():
                data = json.loads((folder / db / tree / (key + ".json")).read_text())
                qa = data.pop("qa")
                run = qa["run"]
                if (data != trial.identity(key, suite, release, paired.TREES, corpus=pin)
                        or run["model"] != "qwen3:1.7b" or run["question"] != title(cache, case).strip()
                        or qa["metrics"]["promptVersion"] not in ("qa-11.5-evidence-v1",
                            PROMPTS[release])):
                    raise ValueError("Unpaired input or implementation " + key)
                for field in ("threadId", "runId"):
                    if run[field] in seen:
                        raise ValueError("Reused thread or run")
                    seen.add(run[field])
                assess.verify_citations(cache, suite, qa, ranges, reader=reader)
                detail = qa_scores(cache, case, qa, reviews, reader=reader)
                yield dict(dataset=name, version=release, id=key, groups=len(labels), status=run["status"],
                           completed=int(run["status"] == "completed"), **inspect(qa, labels, lookup, release),
                           **trial.usage(qa["calls"], qa["metrics"]), **detail)


def validate(rows, reviews):
    expected = {}
    for name in SETS:
        _, cases, _, groups, *_ = inputs(Path("."), name)
        for q in cases:
            for version in versions(name):
                expected[name, q["id"], version] = len(groups.get(q["id"], []))
    if len(rows) != len(expected):
        raise ValueError("Incomplete measurement")
    for r in rows:
        if expected.pop((r["dataset"], r["id"], r["version"]), None) != int(r["groups"]):
            raise ValueError("Mislabeled or duplicate measurement")
        if int(r["groups"]):
            counts = [int(r["complete_" + k]) for k in ("cited", "accepted", "reviewed", "window")]
            if sorted(counts) != counts or int(r["complete_initial"]) > counts[-1]:
                raise ValueError("Inconsistent evidence stages")
        if (int(r["calls"]) < 0 or int(r["input"]) + int(r["output"]) != int(r["tokens"])
                or int(r["recovery_hits"]) > 8 or int(r["recovery_scanned"]) > 600):
            raise ValueError("Invalid cost or budget")
        if int(r["completed"]):
            review = reviews[r["review"]]
            if (review["id"] != r["id"] or int(r["linked"]) != int(r["citations"])
                    or int(r["correct"]) != int(bool(int(r["anchors"]) and review["full"] and review["supports"]))):
                raise ValueError("Invalid citation or grade")
        elif r["status"] != "insufficient" or r["review"] or int(r["citations"]) or int(r["correct"]):
            raise ValueError("Unexpected refusal")


def summarize(rows):
    for name in SETS:
        for release in versions(name):
            subset = [r for r in rows if r["dataset"] == name and r["version"] == release]
            for multi in (False, True):
                part = [r for r in subset if not multi or int(r["groups"]) > 1]
                if not part:
                    continue
                good = [r for r in part if int(r["groups"])]
                counts = {k: sum(int(r[k]) for r in good) for k in
                          ("complete_initial", "complete_window", "complete_reviewed", "complete_accepted",
                           "complete_cited", "completed", "correct")}
                counts.update({k: sum(int(r[k]) for r in part) for k in
                               ("calls", "input", "output", "tokens", "recovery", "citations", "linked", "relevant")})
                yield dict(dataset=name, version=release, subset="multi" if multi else "all",
                           n=len(part), supported=len(good), open_answers=sum(int(r["completed"]) for r in part
                           if not int(r["groups"])), **counts)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("sheet", "score", "summary"))
    p.add_argument("work", nargs="?", type=Path)
    p.add_argument("--reviews", type=Path, default=RESULTS / "reviews.json")
    p.add_argument("--results", type=Path, default=RESULTS)
    args = p.parse_args()
    if args.action != "summary" and (not args.work or args.work.resolve().is_relative_to(paired.HERE.parents[2])):
        p.error("Use the external private workspace")
    if args.action == "sheet":
        os.umask(0o077)
        with (args.work / "review-sheet.json").open("x") as f:
            json.dump(dict(reviews_for(args.work)), f, ensure_ascii=False, indent=2)
    else:
        reviews = json.loads(args.reviews.read_text())
        for db, backend in material.BACKENDS.items():
            target = args.results / (backend + ".csv")
            if args.action == "score":
                args.results.mkdir(parents=True, exist_ok=True)
                rows = list(read(args.work, db, reviews))
                validate(rows, reviews)
                with target.open("w", newline="") as f:
                    writer = csv.DictWriter(f, fieldnames=list(rows[0]), lineterminator="\n")
                    writer.writeheader()
                    writer.writerows(rows)
            else:
                with target.open() as f:
                    rows = list(csv.DictReader(f))
                validate(rows, reviews)
            for summary in summarize(rows):
                print(backend, json.dumps(summary))
