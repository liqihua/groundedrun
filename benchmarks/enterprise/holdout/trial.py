"""Paired holdout, one writer per isolated API and Ollama meter. Never replay an interrupted title."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
from urllib.request import urlopen

from material import BACKENDS, HERE, MANIFEST, ROOTS, api_client, cases, document, fingerprint, question

sys.path.insert(0, str(HERE.parent / "retrieval"))
from evaluate import COVERAGE
from benchmark import check_snapshot
from corpus import save
from run import chat

PIN = "c027b832947d9f91bf7bc60cbebc6b5a6e6ac9276c37abc1c8c00641ecf55634"


def frozen():
    if fingerprint() != PIN:
        raise ValueError("The holdout or its labels changed")


def verify_checkout(path, release, trees=COVERAGE):
    git = ["git", "-C", str(path)]
    api = "apps/groundedrun-api"
    actual = subprocess.check_output(git + ["rev-parse", "HEAD:" + api]).decode().strip()
    if actual != trees[release] or subprocess.check_output(git + ["status", "--porcelain", "--", api]):
        raise ValueError("Use a clean checkout of the measured API")


def snapshots(work, backend, *, manifest=MANIFEST, check=frozen, reader=document):
    check()
    suites = {}
    for p in manifest["roots"]:
        suite = json.loads((work / backend / (p + ".json")).read_text())
        if (suite["backend"] != BACKENDS[backend]
                or set(suite["documents"]) != {k for k in manifest["pages"] if k[0] == p}):
            raise ValueError("Backend or document set mismatch")
        for key in suite["documents"]:
            reader(work / "data", key)
        suites[p] = suite
    return suites


def usage(calls, metrics):
    if any(c["model"] != "qwen3:1.7b" or min(c["input"], c["output"]) <= 0 for c in calls):
        raise ValueError("Unexpected model or missing token counts")
    totals = {k: sum(c[k] for c in calls) for k in ("input", "output")}
    if any((metrics[k + "Tokens"] or 0) != v for k, v in totals.items()):
        raise ValueError("Meter and run disagree")
    return dict(calls=len(calls), tokens=sum(totals.values()), **totals)


def identity(key, suite, release, trees=COVERAGE, *, corpus=PIN):
    return dict(key=key, corpus=corpus, tree=trees[release], library=suite["library"], backend=suite["backend"])


def measure(work, backend, release, meter, checkout, *, trees=COVERAGE, runner=chat,
            snapshot=snapshots, samples=cases, title_reader=question, corpus=PIN, check=frozen):
    def counts():
        with urlopen(f"http://127.0.0.1:{meter}/counts", timeout=10) as r:
            return json.load(r)

    verify_checkout(checkout, release, trees)
    api = api_client()
    suites = snapshot(work, backend)
    for suite in suites.values():
        check_snapshot(api, suite)
    folder = work / backend / trees[release]
    folder.mkdir(exist_ok=True)
    before = counts()
    for i, case in enumerate(samples(), 1):
        key = case["id"]
        title = title_reader(work / "data", case)
        suite = suites[key[0]]
        path = folder / (key + ".json")
        row = identity(key, suite, release, trees, corpus=corpus)
        if path.exists():
            prior = json.loads(path.read_text())
            if prior.get("started") or "qa" not in prior or any(prior[k] != v for k, v in row.items()):
                raise ValueError("Changed or interrupted measurement " + key)
            continue
        lookup = {d["id"]: (k, d) for k, d in suite["documents"].items()}
        with path.open("x") as f:
            json.dump(dict(row, started=True), f)
        qa = runner(api, suite["library"], title, lookup)
        after = counts()
        if after[:len(before)] != before:
            raise ValueError("Meter was reset")
        calls = after[len(before):]
        usage(calls, qa["metrics"])
        save(path, dict(row, qa=dict(qa, calls=calls)))
        before = after
        print(i, key, "recorded", flush=True)
    for suite in suites.values():
        check_snapshot(api, suite)
    verify_checkout(checkout, release, trees)
    check()


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("workspace", type=Path)
    p.add_argument("--backend", choices=BACKENDS, required=True)
    p.add_argument("--release", choices=COVERAGE, required=True)
    p.add_argument("--checkout", type=Path, required=True)
    p.add_argument("--meter", type=int, required=True)
    args = p.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        p.error("Use a private workspace outside the repository")
    measure(args.workspace, args.backend, args.release, args.meter, args.checkout)
