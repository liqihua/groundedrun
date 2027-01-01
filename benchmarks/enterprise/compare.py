"""Offline paired comparison of two public exports. No user text or model access required."""
import argparse
import csv
import json
from pathlib import Path

from corpus import HERE, cases
from probes import ANCHORS, FAULT_PAGES


def load(path):
    with path.open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream))
    expected = {key: topic for key, topic, _, _ in cases()}
    if len(rows) != len(expected) or {r["key"]: r["topic"] for r in rows} != expected:
        raise ValueError(f"Missing, duplicated or changed cases in {path}")
    if {r["key"] for r in rows if r["qa_status"]} != set(ANCHORS):
        raise ValueError("Incomplete QA cohort")
    for r in rows:
        for mode in ("auto", "low"):
            row = by_mode(r, mode)
            if row["rank"] not in ("", "1", "2", "3", "4", "5"):
                raise ValueError("Invalid reference rank")
            if (row["outcome"] == "completed_with_reference") != (row["status"] == "completed" and bool(row["rank"])):
                raise ValueError("Inconsistent completion")
            if row["rank"] and "searchKnowledge:ok:" not in row["tools"]:
                raise ValueError("Missing tool evidence")
            for field in ("input", "output", "calls"):
                if not row[field].isdigit() or mode == "low" and int(row[field]) != 0:
                    raise ValueError("Unaccounted usage or zero-budget overrun")
            for state in ("v2", "v3"):
                if row[state] not in (("0", "1") if r["key"] in FAULT_PAGES else ("",)):
                    raise ValueError("Missing or unexpected version control")
    return {r["key"]: r for r in rows}


def by_mode(row, mode):
    return {k[len(mode) + 1:]: v for k, v in row.items() if k.startswith(mode + "_")}


def totals(rows, mode):
    sample = [by_mode(r, mode) for r in rows]
    return dict(
        count=len(rows),
        completed=sum(r["status"] == "completed" for r in sample),
        clarifications=sum(r["status"] == "clarification" for r in sample),
        top5=sum(bool(r["rank"]) for r in sample),
        completedWithReference=sum(r["outcome"] == "completed_with_reference" for r in sample),
        completedWithoutSearch=sum(r["outcome"] == "completed_without_search" for r in sample),
        tools=sum(len(r["tools"].split("|")) for r in sample if r["tools"]),
        calls=sum(int(r["calls"]) for r in sample),
        tokens=sum(int(r["input"]) + int(r["output"]) for r in sample),
    )


def paired(before, after, mode):
    a, b = totals(before.values(), mode), totals(after.values(), mode)
    def passed(rows):
        return {k for k, r in rows.items() if r[mode + "_outcome"] == "completed_with_reference"}
    old, new = passed(before), passed(after)
    return dict(before=a, after=b, retained=len(old & new), gained=len(new - old), lost=len(old - new),
                lostKeys=sorted(old - new))


def probes(rows):
    return dict(
        qaCompleted=sum(r["qa_status"] == "completed" for r in rows),
        qaInsufficient=sum(r["qa_status"] == "insufficient" for r in rows),
        qaReference=sum(r["qa_reference"] == "True" for r in rows),
        qaAnchors=(sum(r.get("qa_anchors") == "True" for r in rows)
                   if all("qa_anchors" in r for r in rows) else None),
        controls={mode: sum(r[mode + state] == "1" for state in ("_v2", "_v3") for r in rows)
                  for mode in ("auto", "low")},
    )


def compare(before, after):
    groups = {}
    for name, condition in (("overall", lambda r: True), ("usage", lambda r: r["topic"] != "incident"),
                            ("incident", lambda r: r["topic"] == "incident")):
        keys = [k for k, r in before.items() if condition(r)]
        groups[name] = {mode: paired({k: before[k] for k in keys}, {k: after[k] for k in keys}, mode)
                        for mode in ("auto", "low")}
    groups["probes"] = dict(before=probes(before.values()), after=probes(after.values()))
    return groups


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--results", type=Path, default=HERE / "results" / "17.4")
    args = p.parse_args()
    output = {}
    for backend in ("pgvector", "milvus"):
        filename = backend + ".csv"
        output[backend] = compare(load(HERE / "results" / filename), load(args.results / filename))
    print(json.dumps(output, ensure_ascii=False, indent=2))
