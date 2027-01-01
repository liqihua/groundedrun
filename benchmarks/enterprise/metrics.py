"""Separate evidence acquisition, API status, costs, and controlled diagnostics."""
from collections import Counter
import csv
import json
import math
import re

from benchmark import BASELINE, MODES, SEARCH, fingerprint
from corpus import PRODUCTS, cases, save
from probes import ANCHORS, FAULT_PAGES


def rank(pages, gold):
    """Rank chunks as returned. Two chunks of one article consume two result slots."""
    return next((i for i, p in enumerate(pages[:5], 1) if p in gold), None)


def outcome(item, gold, raw_hit):
    run, calls = item["run"], item["tools"]
    status = run["status"]
    if status == "clarification":
        return "clarification"
    if status == "no_tool":
        return "no_tool"
    if status != "completed":
        if run.get("budgetReason") == "model_calls" and run["maxModelCalls"] == 0:
            return "zero_budget"
        if run.get("budgetReason") or any(c["status"] == "limit" for c in calls):
            return "limit"
        if status == "partial" and run.get("routeReason") in ("DOCUMENT_GUIDANCE", "SYMPTOM_LOOKUP"):
            return "needs_context" if run["routeReason"] == "SYMPTOM_LOOKUP" else "weak_evidence"
        return "other_incomplete"
    if not any(c["tool"] == SEARCH and c["status"] == "ok" for c in calls):
        return "completed_without_search"
    if rank(item["pages"], gold) is not None:
        return "completed_with_reference"
    return "lost_reference" if raw_hit else "both_miss"


def summarize(rows, mode):
    samples = [r[mode] for r in rows]
    runs = [s["run"] for s in samples]
    latency = sorted(r["durationMs"] for r in runs)
    valid = all(s["tokens"] is not None for s in samples)
    counts = Counter(s["outcome"] for s in samples)
    paired = Counter(("raw_hit" if r["rank"] else "raw_miss") + ("_hit" if r[mode]["rank"] else "_miss")
                     for r in rows)
    return {
        "count": len(rows),
        "completed": sum(r["status"] == "completed" for r in runs),
        "withReference": counts["completed_with_reference"],
        "top1": sum(s["rank"] == 1 for s in samples),
        "top5": sum(s["rank"] is not None for s in samples),
        "status": dict(Counter(r["status"] for r in runs)),
        "outcomes": dict(counts),
        "paired": dict(paired),
        "paths": dict(Counter(r["executionMode"] for r in runs)),
        "routeReasons": dict(Counter(r["routeReason"] for r in runs)),
        "calls": sum(r["startedCalls"] for r in runs),
        "tools": sum(len(s["tools"]) for s in samples),
        "verifiedUsage": sum(s["tokens"] is not None for s in samples),
        "input": sum(r["inputTokens"] or 0 for r in runs) if valid else None,
        "output": sum(r["outputTokens"] or 0 for r in runs) if valid else None,
        "p50ms": latency[math.ceil(len(latency) * .50) - 1],
        "p95ms": latency[math.ceil(len(latency) * .95) - 1],
        "pathsBreakdown": {path: dict(Counter(s["outcome"] for s in samples if s["run"]["executionMode"] == path))
                           for path in sorted({r["executionMode"] for r in runs})},
    }


def group(rows):
    return dict(n=len(rows), raw1=sum(r["rank"] == 1 for r in rows), raw5=sum(bool(r["rank"]) for r in rows),
                **{mode: summarize(rows, mode) for mode in MODES})


def load_trials(work, expected, revision=BASELINE):
    stamp = fingerprint()
    seen = set()
    data = []
    for key, kind, gold, _ in cases():
        row = json.loads((work / "trials" / (key + ".json")).read_text())
        suite = expected[key[0]]
        if (key != row["key"] or row.get("started") or row["sha"] != revision or row["corpus"] != stamp
                or row["library"] != suite["library"] or row["backend"] != suite["backend"]):
            raise ValueError("Incomplete or mismatched trial: " + key)
        row.update(topic=kind, rank=rank(row["raw"], gold))
        for mode in MODES:
            s = row[mode]
            run = s["run"]
            if run["runId"] in seen or (mode == "low" and (run["maxModelCalls"] or run["startedCalls"])):
                raise ValueError("Invalid paired trial: " + key)
            seen.add(run["runId"])
            s.update(rank=rank(s["pages"], gold), outcome=outcome(s, gold, row["rank"]))
        data.append(row)
    return data


def export_scores(work, rows, result, traces, controls, answers):
    """Publish only identifiers, enums and counts. Never serialize the audit record."""
    qa = {t["key"]: t.copy() for t in traces}
    for answer in answers:
        if answer["key"] in qa:
            qa[answer["key"]].update(anchors=answer["anchors"], input=answer["metrics"]["inputTokens"],
                                     output=answer["metrics"]["outputTokens"])
    replay = {(r["key"], r["mode"], r["version"]): int(r["passed"]) for r in controls}
    fields = ["key", "topic", "hybrid", "vector", "bm25", "rerank"]
    per_mode = ["path", "reason", "status", "rank", "outcome", "calls", "input", "output", "ms", "tools"]
    fields.extend(m + "_" + s for m in MODES for s in per_mode)
    checks = ["status", "top5", "reviewed", "clues", "accepted", "reference"]
    if result["base"] != BASELINE:
        checks.extend(["anchors", "input", "output"])
    fields.extend("qa_" + s for s in checks)
    states = [(m, v) for m in MODES for v in (2, 3)]
    fields.extend(f"{m}_v{v}" for m, v in states)
    with (work / "scores.csv").open("w", encoding="utf-8", newline="") as output:
        writer = csv.writer(output, lineterminator="\n")
        writer.writerow(fields)
        for row in rows:
            key = row["key"]
            scores = result["keys"][key]
            values = [key, row["topic"], row["rank"], *(scores.get(s) for s in ("vector", "bm25", "rerank"))]
            for mode in MODES:
                item = row[mode]
                run = item["run"]
                tools = "|".join(f"{s['tool']}:{s['status']}:{s['resultCount']}" for s in item["tools"])
                tokens = [(run[k] or 0) if item["tokens"] is not None else None for k in ("inputTokens", "outputTokens")]
                values.extend([run["executionMode"], run["routeReason"], run["status"], item["rank"],
                               item["outcome"], run["startedCalls"], *tokens, run["durationMs"], tools])
            values.extend(qa.get(key, {}).get(s) for s in checks)
            values.extend(replay.get((key, m, v)) for m, v in states)
            if any(isinstance(v, str) and v and not re.fullmatch(r"[A-Za-z][A-Za-z0-9_:|]*", v) for v in values):
                raise ValueError("Unexpected free text in public scores " + key)
            writer.writerow(values)


def report(work, revision=BASELINE):
    suites = {k: json.loads((work / (k + ".json")).read_text()) for k in PRODUCTS}
    backends = {s["backend"] for s in suites.values()}
    if len(backends) != 1:
        raise ValueError("Mixed backends")
    rows = load_trials(work, suites, revision)
    result = dict(base=revision, fingerprint=fingerprint(), backend=backends.pop(), overall=group(rows))
    result["topic"] = {kind: group([r for r in rows if r["topic"] == kind]) for kind in sorted({r["topic"] for r in rows})}
    result["product"] = {p: group([r for r in rows if r["key"].startswith(p)]) for p in PRODUCTS}
    result["keys"] = {r["key"]: dict(raw=r["rank"], **{mode: r[mode]["outcome"] for mode in MODES}) for r in rows}
    if (work / "retrieval").exists():
        comparisons = {mode: [] for mode in ("vector", "bm25", "rerank")}
        for row, (key, _, gold, _) in zip(rows, cases(), strict=True):
            measured = json.loads((work / "retrieval" / (key + ".json")).read_text())
            if measured["key"] != key or measured["library"] != row["library"]:
                raise ValueError("Unpaired retrieval " + key)
            for mode, ranks in comparisons.items():
                r = rank(measured[mode], gold)
                result["keys"][key][mode] = r
                ranks.append(r)
        result["retrieval"] = {mode: dict(
            top1=ranks.count(1), top5=sum(bool(r) for r in ranks),
            gained=sum(bool(r) and not row["rank"] for r, row in zip(ranks, rows)),
            lost=sum(bool(row["rank"]) and not r for r, row in zip(ranks, rows)))
            for mode, ranks in comparisons.items()}
    answers = []
    if (work / "qa").exists():
        answers = [json.loads((work / "qa" / (k + ".json")).read_text()) for k in ANCHORS]
        if any(a["key"] != k or a["library"] != suites[k[0]]["library"] for k, a in zip(ANCHORS, answers)):
            raise ValueError("Mismatched QA")
        result["qa"] = dict(count=len(answers), status=dict(Counter(a["status"] for a in answers)),
                            reference=sum(a["reference"] for a in answers), anchors=sum(a["anchors"] for a in answers))
    traces, controls = [], []
    if (work / "qa-trace.json").exists():
        traces = json.loads((work / "qa-trace.json").read_text())
        if [t["key"] for t in traces] != list(ANCHORS):
            raise ValueError("Incomplete answer trace")
        result["trace"] = {k: sum(r[k] for r in traces)
                           for k in ("top5", "reviewed", "clues", "accepted", "reference")}
    if (work / "replay.json").exists():
        controls = json.loads((work / "replay.json").read_text())
        if Counter((r["key"], r["version"], r["mode"]) for r in controls) != Counter(
                (k, v, m) for k in FAULT_PAGES for v in (2, 3) for m in MODES):
            raise ValueError("Incomplete replay")
        result["replay"] = {m: dict(passed=sum(r["passed"] for r in controls if r["mode"] == m),
                                    count=sum(r["mode"] == m for r in controls)) for m in MODES}
    from viewer import render
    save(work / "report.json", result)
    export_scores(work, rows, result, traces, controls, answers)
    render(work, result)
    print(json.dumps(result["overall"], ensure_ascii=False, indent=2))
