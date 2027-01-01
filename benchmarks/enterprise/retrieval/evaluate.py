"""Re-score paired snapshots without embedding, generation or network access."""
import argparse
import csv
import json
import math
import os
from pathlib import Path
import statistics
import sys

HERE = Path(__file__).resolve().parent
CROSS = HERE.parent / "cross_product"
sys.path.insert(0, str(CROSS))
from dataset import cases, digest
from review import sheet
from score import BACKENDS, read, summarize

TREES = {"18.1": "a59d6cb0efe349eb19c60cf7b15807a1498e4fca",
         "18.2": "f99695897356364b7a41b1c872f97909ae50b63a"}
COVERAGE = {"18.2": TREES["18.2"], "18.4": "8ce254e472f2c78fb97427c000dd017f13e24636"}
LABELS = "a37fe7bb02135b0c3e9549b9a934a40ecdf6b910952d62ae7ed41d813180e940"


def evidence():
    raw = (HERE / "evidence.json").read_bytes()
    labels = json.loads(raw)
    expected = {c["id"] for c in cases() if c["facts"] and "line" not in c}
    if digest(raw) != LABELS or set(labels) != expected:
        raise ValueError("Unpaired evidence labels")
    return labels


def quality(groups, ordered):
    # AND across facts, OR within a fact. A duplicate source cannot earn extra gain.
    if not groups or any(not g for g in groups) or len(set(ordered)) != len(ordered):
        raise ValueError("Invalid groups or duplicate candidate")
    if len(set().union(*groups)) != sum(map(len, groups)):
        raise ValueError("Overlapping evidence groups")
    positions = {item: i for i, item in enumerate(ordered, 1)}
    ranks = [min((positions[v] for v in group if v in positions), default=None) for group in groups]
    found = [pos for pos in ranks if pos]
    result = dict(evidence_ranks="|".join(str(r or "-") for r in ranks),
                  mrr20=1 / min(found) if found else 0)
    for k in (5, 10, 20):
        count = sum(pos <= k for pos in found)
        result[f"recall{k}"] = count / len(groups)
        result[f"complete{k}"] = int(count == len(groups))
    ideal = sum(1 / math.log2(i + 2) for i in range(min(len(groups), 10)))
    result["ndcg10"] = sum(1 / math.log2(pos + 1) for pos in found if pos <= 10) / ideal
    return result


def inventory(work, db, products="rm"):
    result = {}
    for prefix in products:
        suite = json.loads((work / db / (prefix + ".json")).read_text())
        for page, doc in suite["documents"].items():
            for n, chunk in enumerate(doc["chunks"], 1):
                if chunk in result or not page.startswith(prefix):
                    raise ValueError("Ambiguous snapshot")
                result[chunk] = f"{page}:{n}"
    return result


def check_section(trace, first, lookup, key):
    """Check anchor provenance independently of ranking, including the signed ordinal gap."""
    recall = trace["recall"]
    items = recall["candidates"]
    if (recall["strategy"] != "section" or len(items) != recall["uniqueCount"] or len(items) > 5
            or trace["embeddingMs"] is not None or trace["rerank"] is not None
            or trace["vectorCount"] or trace["bm25Count"]):
        raise ValueError("Invalid section lookup " + key)
    seen = set(first)
    anchors = set()
    for i, item in enumerate(items, 1):
        origin, = item["origins"]
        anchor = origin["anchorId"]
        cid = item["chunkId"]
        anchors.add(anchor)
        if (cid in seen or anchor not in first or len(anchors) > 2 or origin["route"] != "section"
                or item["rank"] != i or item["decision"] not in ("accepted", "review_rejected")):
            raise ValueError("Invalid section anchor " + key)
        page, ordinal = lookup[cid].split(":")
        parent, n = lookup[anchor].split(":")
        delta = int(ordinal) - int(n)
        if page != parent or not 1 <= abs(delta) <= 3 or delta != origin["distance"]:
            raise ValueError("Mismatched section document or distance " + key)
        seen.add(cid)
    return items


def diagnostics(row, qa, lookup, groups, coverage=False, *, window=5):
    key = row["id"]
    trace, *more = qa["traces"]
    if more and (not coverage or row["version"] in ("18.1", "18.2") or len(more) > 1 or window != 5):
        raise ValueError("Unexpected extra retrieval " + key)
    recall = trace["recall"]
    candidates = recall["candidates"]
    routes = [q["kind"] for q in recall["routes"]]
    if (not routes or routes[0] != "primary" or len(routes) != len(set(routes)) or len(routes) > 3
            or trace["mode"] != "hybrid" or trace["rerank"] is not None or qa["metrics"]["rewriteEnabled"]
            or len(candidates) != min(20, recall["uniqueCount"])
            or (len(routes) > 1 and row["version"] == "18.1")):
        raise ValueError("Unexpected search configuration " + key)
    for f in ("input", "output"):
        if (qa["metrics"][f + "Tokens"] or 0) != row[f]:
            raise ValueError("Chat usage mismatch " + key)
    ordered = [lookup[c["chunkId"]] for c in candidates]
    first = [c["chunkId"] for c in candidates[:window]]
    extra = check_section(more[0], first, lookup, key) if more else []
    nearby = [c["chunkId"] for c in extra]
    if coverage:
        cited = {c["source"]["chunkId"] for c in qa["run"]["citations"]}
        accepted = {c["chunkId"] for c in candidates[:window] + extra if c["decision"] == "accepted"}
        if not cited <= accepted:
            raise ValueError("Citation not present in reviewed sources " + key)
        row.update(section_lookups=len(more), section_hits=len(nearby),
                   section_cited=len(cited.intersection(nearby)),
                   section_ms=more[0]["totalMs"] if more else 0,
                   cited_chunks="|".join(lookup[c["source"]["chunkId"]] for c in qa["run"]["citations"]))
    if (len(set(ordered)) != len(ordered) or any(item[0] != key[0] for item in ordered)
            or [lookup[c].split(":")[0] for c in first + nearby] != qa["pages"]):
        raise ValueError("Inconsistent candidate identity " + key)
    for pos, candidate in enumerate(candidates, 1):
        origins = [p["route"] for p in candidate["origins"]]
        if (candidate["rank"] != pos or not origins or not set(origins) <= set(routes)
                or len(origins) != len(set(origins))):
            raise ValueError("Incomplete ranking " + key)
    row.update(routes="|".join(routes), lanes=len(routes), unique=recall["uniqueCount"],
               retrieval_ms=trace["totalMs"], accepted=sum(c["decision"] == "accepted" for c in candidates + extra))
    if groups is None:
        return
    row.update(quality(groups, ordered))
    if coverage:
        available = {lookup[c] for c in first + nearby}
        row["complete_with_section"] = int(all(available.intersection(g) for g in groups))
    row["false_refusal"] = int(row["status"] == "insufficient")
    row["stage"] = ("answered" if row["completed"] else "after_return" if row.get("complete_with_section", row["complete5"]) else
                    "outside_top5" if row["complete20"] else "outside_top20")
    # Only expose stable page:ordinal IDs for the pre-labelled facts, never prompts or database IDs.
    details = []
    for group in groups:
        first = next(((ident, item) for ident, item in zip(ordered, candidates) if ident in group), None)
        if first is None:
            details.append("-")
            continue
        ident, item = first
        origins = "+".join(o["route"] for o in item["origins"])
        details.append(f"{ident}/{origins}/{item['decision']}")
    row["evidence_sources"] = "|".join(details)


def evaluate(work, db, extra=None, trees=TREES):
    labels = evidence()
    lookup = inventory(work, db)
    if not {s for groups in labels.values() for g in groups for s in g} <= set(lookup.values()):
        raise ValueError("Evidence chunk is absent from the snapshot")
    reviews = json.loads((CROSS / "reviews.json").read_text()) | json.loads((HERE / "reviews.json").read_text())
    coverage = "18.4" in trees
    if coverage:
        reviews.update(json.loads((HERE / "reviews-18.4.json").read_text()))
    if extra:
        reviews.update({k: v for k, v in extra.items() if k not in reviews})
    for row in read(work, db, reviews, trees):
        if row["mode"] == "qa":
            trial = work / db / trees[row["version"]] / (row["id"] + ".json")
            diagnostics(row, json.loads(trial.read_text())["qa"], lookup, labels.get(row["id"]), coverage)
        yield row


def report(rows, trees=TREES):
    totals = summarize(rows, trees)
    for release in trees:
        issues = [r for r in rows if r["version"] == release and r["mode"] == "qa" and r["group"] != "faq"]
        supported = [r for r in issues if r["group"] == "supported"]
        def total(field):
            return sum(r[field] for r in supported)
        metrics = {f: total(f) for f in ("false_refusal", "complete5", "complete10", "complete20")}
        metrics.update({f: round(total(f) / len(supported), 6) for f in
                        ("recall5", "recall10", "recall20", "mrr20", "ndcg10")})
        if "18.4" in trees:
            metrics["complete_with_section"] = total("complete_with_section")
            for field in ("section_lookups", "section_hits", "section_cited"):
                totals[f"issues/qa/{release}"][field] = sum(r[field] for r in issues)
        totals[f"supported/qa/{release}"].update(metrics)
        latency = sorted(float(r["retrieval_ms"]) + float(r.get("section_ms", 0)) for r in issues)
        totals[f"issues/qa/{release}"].update(lanes=sum(r["lanes"] for r in issues),
            expanded=sum(r["lanes"] > 1 for r in issues), median_ms=round(statistics.median(latency), 2),
            p95_ms=latency[math.ceil(len(latency) * 0.95) - 1])
    return totals


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path)
    parser.add_argument("target", type=Path, nargs="?")
    parser.add_argument("--sheet", action="store_true", help="Write private answers to a new review file and exit")
    parser.add_argument("--reviews", type=Path, help="Additional grades for previously unseen answer signatures")
    parser.add_argument("--round", choices=("18.2", "18.4"), default="18.2")
    args = parser.parse_args()
    trees = COVERAGE if args.round == "18.4" else TREES
    if args.sheet:
        if args.workspace.resolve().is_relative_to(HERE.parents[2]):
            parser.error("Review outside the source checkout")
        os.umask(0o077)
        with (args.workspace / "reviews-18.json").open("x") as file:
            json.dump(dict(sheet(args.workspace, trees)), file, ensure_ascii=False, indent=2)
        sys.exit()
    if args.target is None:
        parser.error("Specify an output directory")
    extra = json.loads(args.reviews.read_text()) if args.reviews else None
    args.target.mkdir(parents=True, exist_ok=True)
    for db, backend in BACKENDS.items():
        rows = list(evaluate(args.workspace, db, extra, trees))
        with (args.target / (backend + ".csv")).open("w", newline="") as f:
            fields = list(dict.fromkeys(k for r in rows for k in r))
            writer = csv.DictWriter(f, fields, lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        print(backend, json.dumps(report(rows, trees), indent=2))
