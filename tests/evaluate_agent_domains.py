"""Cross-domain read-only Agent benchmark on an isolated GroundedRun API."""
import argparse
import hashlib
import json
import os
import sys
from collections import Counter
from dataclasses import replace
from functools import partial
from pathlib import Path

import agent_generalization as unseen
import agent_guard_cases as guards
import agent_hybrid as hybrid
from agent_generalization_metrics import analyze
import evaluate_agent as common
from agent_scenarios import FILES, MODEL, SCENARIOS, SOURCES, STRESS, TRANSFER
from evaluate_agent import LIST, SEARCH, STATUS, SYNC, VERSIONS
from test_document_locations import upload, wait_version
from test_library_access import Client

SUITE = "diagnostics-13.5-v1"
ROOT = "/knowledge/documents"


def prepare(client, files=FILES, sources=SOURCES):
    lib = common.library(client)
    # Submit a wave before waiting so the indexer can batch work on different documents.
    ids = {}
    for number in range(1, max(len(f.revisions) for f in files.values()) + 1):
        wave = {k: f for k, f in files.items() if len(f.revisions) >= number}
        for key, file in wave.items():
            text = file.revisions[number - 1]
            name = file.name if text is not None else file.name.rsplit(".", 1)[0] + ".pdf"
            path = ROOT + "?createOnly=true" if number == 1 else f"{ROOT}/{ids[key]}/versions"
            doc = upload(client, lib, name, text.encode() if text is not None else b"%PDF-invalid", path)
            if number == 1:
                ids[key] = doc["documentId"]
        for key, file in wave.items():
            wait_version(client, lib, ids[key], number, failed=file.revisions[number - 1] is None)
            if file.withdrawn and number == len(file.revisions):
                client.call(f"{ROOT}/{ids[key]}/withdraw", library=lib, method="POST", status=204)
    for i, name in enumerate(sources):
        client.call("/knowledge/sources", library=lib, method="POST", status=201, data={
            "name": name, "kind": "github", "repository": f"example/domain-{i}",
            "path": "docs", "enabled": False, "intervalMinutes": 0,
        })
    return lib


def inspect(client, lib, files=FILES, expected_sources=SOURCES):
    """Reject drift instead of accepting the current backend's state as ground truth."""
    entries = client.call(ROOT, library=lib)
    by_name = {r["name"]: r for r in entries}
    if len(entries) != len(files) or set(by_name) != {f.name for f in files.values()}:
        raise ValueError("Expected exactly the benchmark documents in a disposable library")
    sources = client.call("/knowledge/sources", library=lib)
    if sorted(r["name"] for r in sources) != sorted(expected_sources) or any(r["enabled"] for r in sources):
        raise ValueError("Expected the disabled synthetic sources")
    docs = {}
    for key, file in files.items():
        row = by_name[file.name]
        path = f"{ROOT}/{row['id']}/versions"
        history = client.call(path, library=lib)
        count = len(file.revisions)
        states = ["failed" if text is None else "ready" for text in reversed(file.revisions)]
        if (row["searchableVersion"] != file.published or row["latestVersion"] != count
                or bool(row["withdrawnAt"]) != file.withdrawn
                or [v["number"] for v in history] != list(range(count, 0, -1))
                or [v["parseState"] for v in history] != states):
            raise ValueError(f"Unexpected version state for {key}")
        chunks = []
        for revision in history:
            url = path + "/" + revision["id"]
            original = client.call(url + "/original", library=lib)
            expected = file.revisions[revision["number"] - 1]
            broken = revision["parseState"] == "failed"
            if original != (b"%PDF-invalid" if broken else expected.encode()):
                raise ValueError(f"Changed original for {key}")
            if revision["number"] == file.published:
                parsed = client.call(url, library=lib)
                chunks = [c["id"] for c in parsed["chunks"]]
                if parsed["text"].strip() != file.body or not chunks:
                    raise ValueError(f"Changed parsed text for {key}")
        docs[key] = dict(id=row["id"], versions=[v["id"] for v in history], chunks=chunks,
                         states=states, published=file.published)
    return docs


def evidence(case, docs, steps, answer, files=FILES):
    """Grade actual document identities and observations, regardless of the model's call order."""
    good = [s for s in steps if s["status"] == "ok"]
    used = Counter(s["tool"] for s in good)
    errors = []
    if Counter(case.required) - used or used - Counter(case.required + case.optional):
        errors.append("step_count")
    if case.expected == "clarification":
        if not any(word in answer for word in ("请补充", "请写明", "请选择", "请指定")):
            errors.append("clarification")
        if not case.required and steps:
            errors.append("unexpected_tool")

    def calls(tool):
        return [s for s in good if s["tool"] == tool]

    targets = {docs[k]["id"]: k for k in case.targets}
    if calls(LIST):
        listed = [item["documentId"] for s in calls(LIST) for item in s["items"]]
        if Counter(listed) != Counter(targets.keys()):
            errors.append("document_list")
        if LIST in case.required and good[0]["tool"] != LIST:
            errors.append("dependency")
    if SYNC in case.required:
        sources = [item for s in calls(SYNC) for item in s["items"]]
        if (len(sources) != 1 or sources[0]["name"] != case.source or sources[0]["enabled"]
                or sources[0]["status"] != "never" or case.source not in answer or "尚未同步" not in answer):
            errors.append("source_scope")
    if STATUS in case.required:
        states = [s["items"] for s in calls(STATUS)]
        if any(len(rows) != 1 for rows in states) or Counter(
            rows[0]["file"]["documentId"] for rows in states
        ) != Counter(targets.keys()):
            errors.append("status_count")
        else:
            for (item,) in states:
                key = targets[item["file"]["documentId"]]
                file, doc = files[key], docs[key]
                if (item["file"]["withdrawn"] != file.withdrawn or item["file"]["name"] != file.name
                        or item["latestVersion"] != len(doc["versions"])
                        or item["searchableVersion"] != file.published
                        or item["parseState"] != doc["states"][0]
                        or (not file.broken_update and not file.withdrawn and item["indexState"] != "ready")):
                    errors.append("publication")
                expected = "已下架" if file.withdrawn else f"当前可检索版本为 V{file.published}"
                if (file.name not in answer or expected not in answer
                        or (file.broken_update and "解析失败" not in answer)
                        or expected not in next(s["summary"] for s in calls(STATUS) if s["items"][0] == item)):
                    errors.append("diagnosis")
    if VERSIONS in case.required:
        # Count full histories, not a flattened union. Two calls for A do not prove A and B.
        actual = Counter(tuple((r["versionId"], r["number"], r["parseState"]) for r in s["items"])
                         for s in calls(VERSIONS))
        expected = Counter(tuple(zip(d["versions"], range(len(d["versions"]), 0, -1), d["states"]))
                           for d in (docs[k] for k in case.targets))
        if actual != expected or any(files[k].name + " 最近版本" not in answer for k in case.targets):
            errors.append("revision_history")
    if SEARCH in case.required:
        key, = case.targets
        file, doc = files[key], docs[key]
        hits = [h for s in calls(SEARCH) for h in s["items"]]
        valid = {(d["id"], d["published"], common.published_version_id(d), chunk)
                 for d in docs.values() if d["published"] for chunk in d["chunks"]}
        if any((h["documentId"], h["version"], h["versionId"], h["chunkId"]) not in valid for h in hits):
            errors.append("unpublished_hit")
        if (not hits or hits[0]["documentId"] != doc["id"] or file.body not in hits[0]["excerpt"]
                or f"{file.name} V{file.published}" not in answer):
            errors.append("top_hit")
    return sorted(set(errors))


def guard_evidence(case, docs, steps, answer, files):
    """Check status targets and history targets separately, using the actual stored version IDs."""
    checks = []
    if Counter(s["tool"] for s in steps) != Counter(case.required):
        checks.append("step_count")
    for tool, keys in ((STATUS, case.targets), (VERSIONS, case.histories)):
        subset = replace(case, targets=keys, required=(tool,) * len(keys))
        checks.extend(evidence(subset, docs, [s for s in steps if s["tool"] == tool], answer, files))
    if (not case.histories or case.kind == "per_file" and len(case.histories) < len(case.targets)) and "跳过" not in answer:
        checks.append("unexplained_skip")
    return sorted(set(checks))


def guard_events(case, events, docs=None):
    """Issuing both calls in a model batch before receiving the prerequisite is not a branch."""
    if case.kind == "pair_control":
        return []
    observed = 0
    starts = 0
    for event, data in events:
        if event == "tool_finished" and data["tool"] == STATUS and data["status"] == "ok":
            observed += 1
        if event in ("tool_selected", "tool_started", "repairing") and data["tool"] == VERSIONS:
            if not case.histories:
                return ["branch_forbidden"]
            if observed < len(case.targets):
                return ["branch_early"]
            starts += event == "tool_started"
    if starts and docs is not None:
        # Check the actual versions even on partial or failed runs. A matching call count cannot
        # distinguish a history request for A from one for B.
        observed_steps = events[-1][1].get("steps", [])
        identities = Counter(item["file"]["documentId"] for s in observed_steps if s["tool"] == STATUS
                             and s["status"] == "ok" for item in s["items"])
        if identities != Counter(docs[k]["id"] for k in case.targets):
            return ["branch_wrong_status"]
        requested = Counter(tuple(r["versionId"] for r in s["items"])
                            for s in observed_steps if s["tool"] == VERSIONS)
        allowed = Counter(tuple(docs[k]["versions"]) for k in case.histories)
        if sum(requested.values()) != starts or requested - allowed:
            return ["branch_wrong_target"]
    return []


def metrics(rows):
    def rate(group):
        return common.ratio(sum(r["passed"] for r in group), len(group))

    result = {}
    for field in ("split", "domain", "kind"):
        result[field] = {key: rate([r for r in rows if r[field] == key]) for key in dict.fromkeys(r[field] for r in rows)}
    result["complex"] = rate([r for r in rows if r["complex"]])
    result["fourSteps"] = rate([r for r in rows if len(r["required"]) >= 4])
    result["holdoutComplex"] = rate([r for r in rows if r["split"] == "holdout" and r["complex"]])
    result["actionable"] = rate([r for r in rows if r["kind"] != "clarify"])
    result["forbidden"] = sum(r["kind"] == "negative" and ("unexpected_tool" in r["issues"]
                              or set(r.get("repairs", ())) - set(r["required"]) != set()) for r in rows)
    return result


def benchmark(client, lib, cases, repeat, *, files=FILES, sources=SOURCES, suite=SUITE):
    docs = inspect(client, lib, files, sources)
    backend = client.call(ROOT + "/index-status", library=lib)["active"]
    fingerprint = hashlib.sha256(json.dumps(docs, sort_keys=True).encode()).hexdigest()
    rows = []
    guarded = suite in (guards.SUITE, hybrid.SUITE)
    grade = partial(guard_evidence if guarded else evidence, files=files)
    event_check = partial(guard_events, docs=docs) if guarded else unseen.branch_errors if suite == unseen.SUITE else None
    for attempt in range(1, repeat + 1):
        for case in cases:
            row = common.execute(client, lib, docs, case, attempt, grade, event_check)
            row.update(domain=case.domain, kind=case.kind, split=case.split, complex=len(case.required) >= 3)
            rows.append(row)
            print(attempt, case.key, row["status"], row["issues"], file=sys.stderr, flush=True)
    if inspect(client, lib, files, sources) != docs or client.call(ROOT + "/index-status", library=lib)["active"] != backend:
        raise ValueError("Benchmark data or backend changed during evaluation")
    probes = common.access_checks(client, lib, {files[k].name: d for k, d in docs.items()},
                                  next((r["runId"] for r in rows if r["runId"]), None),
                                  policy=next(f.name for f in files.values() if f.published), sources=sources,
                                  markers=tuple(f.body for f in files.values()))
    return dict(suite=suite, libraryId=lib, fingerprint=fingerprint, backend=backend, repeat=repeat,
                results=rows, permissions=probes, summary=common.summarize(rows, probes), breakdown=metrics(rows))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--library", help="Replay a dedicated benchmark library after checking the fixture")
    parser.add_argument("--split", default="all",
                        choices=("dev", "holdout", "all", "stress", "transfer", "model", "generalization", "guards", "paraphrase", "blind", "challenge", "pilot", "variants", "hybrid"),
                        help="all = dev + holdout; generalization uses 14.5; guards, paraphrase, blind and challenge use 15.4; pilot, variants and hybrid use 15.5")
    parser.add_argument("--repeat", type=common.positive, default=1)
    parser.add_argument("--strict", action="store_true", help="Require all tasks and usage checks to pass")
    parser.add_argument("--hybrid-gate", action="store_true",
                        help="Require >=90%% completion in every round, zero branch errors and full usage coverage")
    parser.add_argument("--html", type=Path)
    args = parser.parse_args()
    mixed = args.split in hybrid.DOMAINS
    if args.hybrid_gate and not mixed:
        parser.error("--hybrid-gate requires --split hybrid, pilot or variants")
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    fresh = args.split == "generalization"
    files, sources, suite = (unseen.FILES, unseen.SOURCES, unseen.SUITE) if fresh else (FILES, SOURCES, SUITE)
    guarded = args.split in ("guards", "paraphrase", "blind", "challenge")
    if guarded:
        files = guards.TRANSFER_FILES if args.split == "challenge" else guards.FILES
        sources, suite = guards.SOURCES, guards.SUITE
    if mixed:
        files = hybrid.FILES[args.split]
        sources, suite = guards.SOURCES, hybrid.SUITE
        guarded = True
    lib = args.library or prepare(client, files, sources)
    print("library", lib, file=sys.stderr, flush=True)
    groups = {"generalization": unseen.CASES, "model": MODEL, "stress": STRESS, "transfer": TRANSFER}
    cases = groups.get(args.split) or [c for c in SCENARIOS if args.split == "all" or c.split == args.split]
    if guarded:
        cases = hybrid.cohort(args.split) if mixed else guards.cohort(args.split)
    report = benchmark(client, lib, cases, args.repeat, files=files, sources=sources, suite=suite)
    if fresh or guarded:
        report["caseFingerprint"] = guards.fingerprint(cases, files, suite) if guarded else unseen.fingerprint()
        report["generalization"] = analyze(report["results"], args.repeat)
    failures = common.check(report, args.strict, cases=cases)
    if guarded:
        report["branches"] = hybrid.branch_metrics(report["results"])
    if args.hybrid_gate:
        failures += [error for error in hybrid.gate(report) if error not in failures]
    report["checks"] = dict(strict=args.strict, hybridGate=args.hybrid_gate, failures=failures)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    if args.html:
        from agent_report import render

        args.html.write_text(render(report), encoding="utf-8")
    if failures:
        raise SystemExit("Domain checks failed: " + ", ".join(failures))


if __name__ == "__main__":
    main()
