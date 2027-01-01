"""17.1–17.4. Run outside production. The benchmark never supplies the reference labels to the API."""
import argparse
import json
import os
from pathlib import Path
import subprocess

from corpus import HERE, MANIFEST, PRODUCTS, ROOT, api_client, cases, collect, digest, question, save, setup
from test_agent_stream import RUNS, stream

BASELINE = "f6a73af6e4a33aab0ef15c057bb362948a90456b"
API_TREE = "d77d68c85ec553cd6d4023fee8d4c98a0394f6d4"
SEARCH = "searchKnowledge"
MODES = {"auto": {}, "low": {"maxModelCalls": 0}}


def fingerprint():
    return digest(b"\n".join((HERE / name).read_bytes() for name in ("cases.json", "pages.json")))


def pinned(candidate=None):
    # A commit for the benchmark code itself should not invalidate the product baseline.
    git = ["git", "-C", str(HERE.parents[1])]
    if candidate is None:
        if subprocess.check_output(git + ["rev-parse", "HEAD:apps/groundedrun-api"]).decode().strip() != API_TREE:
            raise ValueError(f"17.2 requires the API tree at {BASELINE}")
        subprocess.run(git + ["diff", "--quiet", "HEAD", "--", "apps/groundedrun-api"], check=True)
    else:
        tree = subprocess.check_output(git + ["write-tree", "--prefix=apps/groundedrun-api/"]).decode().strip()
        if tree != candidate:
            raise ValueError("Candidate API tree mismatch")
        subprocess.run(git + ["diff", "--quiet", "--", "apps/groundedrun-api"], check=True)
    if subprocess.check_output(git + ["ls-files", "--others", "--exclude-standard", "--", "apps/groundedrun-api"]):
        raise ValueError("Untracked API changes")
    return fingerprint()


def check_snapshot(api, snapshot):
    lib = snapshot["library"]
    docs = snapshot["documents"]
    rows = api.call(ROOT, library=lib)
    if (api.call(ROOT + "/index-status", library=lib)["active"] != snapshot["backend"]
            or {r["id"] for r in rows} != {d["id"] for d in docs.values()}
            or any(r["latestVersion"] != 1 or r["searchableVersion"] != 1
                   or r["indexState"] != "ready" or r["withdrawnAt"] for r in rows)):
        raise ValueError("Corpus changed during measurement")


def ranked(hits, by_id):
    pages = []
    for hit in hits:
        key, doc = by_id[hit["documentId"]]
        if (hit["version"] != 1 or hit["versionId"] != doc["version"]
                or hit["chunkId"] not in doc["chunks"]):
            raise ValueError("Hit does not match the frozen snapshot")
        pages.append(key)
    return pages


def usage(run, events, steps):
    if not run["startedCalls"] == run["modelCalls"] == run["meteredCalls"]:
        return None
    if run["modelCalls"]:
        if not run["inputTokens"] or not run["outputTokens"]:
            return None
        return run["inputTokens"] + run["outputTokens"]
    if (any(k in ("planning_model", "tool_selected") for k, _ in events)
            or run["inputTokens"] or run["outputTokens"]):
        return None
    if run["executionMode"] == "direct" and run["inputTokens"] == run["outputTokens"] == 0:
        return 0
    if not steps and (run["executionMode"] == "clarify" or
                      (run["maxModelCalls"] == 0 and run["budgetReason"] == "model_calls")):
        return 0
    return None


def diagnose(api, lib, title, mode, lookup):
    events = list(stream(api, lib, title, **MODES[mode]))
    run_id = events[0][1]["runId"]
    audit = api.call(f"{RUNS}/{run_id}", library=lib)
    run, calls = audit["run"], audit["steps"]
    event, report = events[-1]
    if (event not in ("done", "failed") or run_id != run["runId"] or
            (event == "done" and (run_id != report["runId"] or run["status"] != report["status"]))):
        raise ValueError("Unmatched stream and audit")
    if mode == "low" and (run["startedCalls"] or run["maxModelCalls"] != 0):
        raise ValueError("Budget violation")
    trace = [(s["sequence"], s["tool"], s["status"], s["resultCount"]) for s in calls]
    streamed = [(d["sequence"], d["tool"], d["status"], d["resultCount"]) for k, d in events if k == "tool_finished"]
    steps = report.get("steps", [])
    if trace != streamed or (event == "done" and trace != [
            (s["sequence"], s["tool"], s["status"], len(s["items"])) for s in steps]):
        raise ValueError("Missing tool evidence")
    hits = [h for s in steps if s["tool"] == SEARCH and s["status"] == "ok" for h in s["items"]]
    return dict(run=run, tools=calls, tokens=usage(run, events, calls),
                pages=ranked(hits, lookup), hits=hits, answer=report.get("answer", ""))


def measure(api, work, cache, candidate=None):
    fingerprint = pinned(candidate)
    suites = {p: json.loads((work / (p + ".json")).read_text()) for p in PRODUCTS}
    lookups = {}
    for p, suite in suites.items():
        check_snapshot(api, suite)
        if set(suite["documents"]) != {k for k in MANIFEST["pages"] if k.startswith(p)}:
            raise ValueError("Incomplete corpus")
        lookups[p] = {d["id"]: (key, d) for key, d in suite["documents"].items()}
    folder = work / "trials"
    folder.mkdir(exist_ok=True)
    for i, case in enumerate(cases()):
        key = case[0]
        title = question(cache, case)
        suite = suites[key[0]]
        lookup, lib = lookups[key[0]], suite["library"]
        path = folder / (key + ".json")
        identity = dict(key=key, sha=candidate or BASELINE, corpus=fingerprint, backend=suite["backend"], library=lib)
        row = json.loads(path.read_text()) if path.exists() else dict(identity)
        if any(row[k] != v for k, v in identity.items()):
            raise ValueError("Cannot resume a different benchmark")
        if row.get("started"):
            raise ValueError("Interrupted request, reconcile it before resuming " + key)
        if "raw" not in row:
            hits = api.call("/knowledge/search?explain=true", method="POST", library=lib,
                            data={"question": title, "mode": "hybrid"})["hits"]
            row["raw"] = ranked([dict(h["source"], version=h["source"]["versionNumber"], chunkId=h["chunkId"])
                                 for h in hits], lookup)
            save(path, row)
        for mode in (MODES if i % 2 == 0 else reversed(MODES)):
            if mode not in row:
                row["started"] = mode
                save(path, row)
                row[mode] = diagnose(api, lib, title, mode, lookup)
                del row["started"]
                save(path, row)
        print(i + 1, key, row["auto"]["run"]["executionMode"], row["auto"]["run"]["status"], flush=True)
    for suite in suites.values():
        check_snapshot(api, suite)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", choices=["collect", "index", "measure", "report", "qa", "trace", "replay", "retrieval"])
    parser.add_argument("--workspace", required=True, type=Path)
    parser.add_argument("--backend", choices=["pg", "mv"], default="pg")
    parser.add_argument("--candidate", help="Pinned candidate API Git tree. Default: original 17.2 baseline")
    args = parser.parse_args()
    os.umask(0o077)
    root = args.workspace.resolve()
    if root.is_relative_to(HERE.parents[1]):
        parser.error("Keep fetched content and private run records outside the repository")
    work, cache = root / args.backend, root / "data"
    work.mkdir(parents=True, exist_ok=True)
    if args.stage == "collect":
        collect(cache)
    elif args.stage == "report":
        from metrics import report
        report(work, args.candidate or BASELINE)
    else:
        pinned(args.candidate)
        api = api_client()
        expected = "pgvector" if args.backend == "pg" else "milvus"
        if (work / "f.json").exists():
            lib = json.loads((work / "f.json").read_text())["library"]
            if api.call(ROOT + "/index-status", library=lib)["active"] != expected:
                raise ValueError("Select the matching backend and API")
        if args.stage == "index":
            for p in PRODUCTS:
                setup(api, work, cache, p, expected)
        elif args.stage == "measure":
            measure(api, work, cache, args.candidate)
        elif args.stage == "retrieval":
            from probes import retrieval
            retrieval(api, work, cache)
        elif args.stage == "trace":
            from probes import trace_qa
            trace_qa(api, work, cache)
        elif args.stage == "qa":
            from probes import qa
            qa(api, work, cache)
        else:
            from probes import replay
            replay(api, work, cache)


if __name__ == "__main__":
    main()
