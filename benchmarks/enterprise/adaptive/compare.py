"""Offline scoring. Use the fixed 18.5 labels and reference offsets for all releases."""
import argparse
import csv
import json
import os
from pathlib import Path

from measure import BACKENDS, HERE, HOLDOUT, TREES
from assess import cases, frozen, question, read, score_trial, sheet


def validate_window(qa, version):
    trace = qa["traces"][0]
    recall = trace["recall"]
    detail = recall.get("selection")
    if detail is None:
        return 5
    window = detail["window"]
    if (version not in ("19.2a", "19.2b", "19.2") or len(qa["traces"]) != 1 or trace["mode"] != "hybrid"
            or not 0 < detail["terms"] <= 24 or not 0 <= detail["covered"] <= detail["terms"]
            or detail["perChannel"] not in (30, 50)
            or not min(recall["uniqueCount"], 5) <= window <= min(recall["uniqueCount"], 8)
            or (detail["perChannel"] == 30 and window > 6)
            or any(max(r["vectors"], r["keywords"]) > detail["perChannel"] for r in recall["routes"])
            or any(c["decision"] != "selection_cut" for c in recall["candidates"][window:])):
        raise ValueError("Invalid adaptive budget")
    if version in ("19.2b", "19.2"):
        ranks = detail["reviewRanks"]
        if (sorted(set(ranks)) != ranks or len(ranks) > 4 or any(i < 1 or i > window for i in ranks)
                or any((i not in ranks) != (c["decision"] == "section_cut")
                       for i, c in enumerate(recall["candidates"][:window], 1))):
            raise ValueError("Inconsistent section selection")
    return window


def score(case, qa, version, cache, suite, lookup, labels, ranges, reviews):
    window = validate_window(qa, version)
    row = score_trial(case, qa, version, cache, suite, lookup, labels, ranges, reviews, window=window)
    steps = qa.get("understanding", [])
    if len(steps) > 1 or (steps and version == "18.4"):
        raise ValueError("Unexpected planner invocation")
    cost = sum((s["inputTokens"] or 0) + (s["outputTokens"] or 0) for s in steps)
    if cost > row["tokens"] or (steps and not any(c["input"] + c["output"] == cost for c in qa["calls"])):
        raise ValueError("Unmatched planner usage")
    if version != "18.4" and len(qa["citation"]) != 1:
        raise ValueError("Missing final verification")
    detail = qa["traces"][0]["recall"].get("selection")
    row.update(planner_calls=len(steps), planner_tokens=cost,
               planner_fallback=int(bool(steps and steps[0]["status"] == "fallback")),
               adaptive=int(detail is not None), returned=len(qa["pages"]),
               per_channel=detail["perChannel"] if detail else 20)
    if detail and not row["guide"]:
        raise ValueError("Adaptive window outside documentation route")
    if row["group"] == "supported":
        row["complete_window"] = row.pop("complete_with_section")
        if not row["complete_reviewed"] <= row["complete_window"] or row["complete5"] > row["complete_window"]:
            raise ValueError("Inconsistent coverage")
    return row


def summaries(rows):
    keys = {(c["id"], v) for c in cases() for v in TREES}
    if len(rows) != len(keys) or {(r["id"], r["version"]) for r in rows} != keys:
        raise ValueError("Missing trial or duplicate")
    for release in TREES:
        group = [r for r in rows if r["version"] == release]
        supported = [r for r in group if r["group"] == "supported"]
        counts = {k: sum(int(r[k]) for r in supported) for k in
                  ("hit", "complete5", "complete10", "complete20", "complete_window", "complete_reviewed",
                   "complete_accepted", "completed", "correct", "false_refusal")}
        counts["open_answer"] = sum(int(r["completed"]) for r in group if r["group"] == "open")
        for k in (5, 10, 20):
            counts[f"recall{k}"] = round(sum(float(r[f"recall{k}"]) for r in supported) / len(supported), 6)
        counts["expanded"] = sum(int(r["lanes"]) > 1 for r in group)
        counts["supported_guide"] = sum(int(r["guide"]) for r in supported)
        counts.update({k: sum(int(r[k]) for r in group) for k in
                       ("guide", "adaptive", "lanes", "review_count", "planner_calls", "planner_tokens", "planner_fallback",
                        "calls", "input", "output", "tokens", "relevant", "citations", "linked")})
        yield dict(version=release, **counts)


def export(work, reviews):
    pending = {}
    for db, name in BACKENDS.items():
        pending[name] = list(read(work, db, reviews, trees=TREES, scorer=score))
    if {r["review"] for rows in pending.values() for r in rows if r["review"]} != set(reviews):
        raise ValueError("Unmatched review")
    for name, rows in pending.items():
        with (work / (name + ".csv")).open("w", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=list(dict.fromkeys(k for row in rows for k in row)), lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("review", "score", "public"))
    p.add_argument("workspace", nargs="?", type=Path)
    p.add_argument("--reviews", type=Path, default=HERE / "reviews.json")
    args = p.parse_args()
    os.umask(0o077)
    frozen()
    folder = HERE.parent / "results/19.2"
    if args.action != "public":
        folder = args.workspace
        if not folder or folder.resolve().is_relative_to(HERE.parents[2]):
            p.error("Use a private workspace")
        if args.action == "review":
            with (folder / "review-sheet.json").open("x") as f:
                json.dump(dict(sheet(folder, TREES, samples=cases, title=question)), f, ensure_ascii=False, indent=2)
            raise SystemExit
        export(folder, json.loads(args.reviews.read_text()))
    for name in BACKENDS.values():
        with (folder / (name + ".csv")).open() as f:
            for summary in summaries(list(csv.DictReader(f))):
                print(name, json.dumps(summary))
