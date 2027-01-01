"""Single-writer runner. Use a dedicated loopback meter and an isolated API for each backend."""
import argparse
import json
import os
from pathlib import Path
from urllib.request import urlopen
import uuid

from dataset import HERE, MANIFEST, PRODUCTS, api_client, cases, collect, document, fingerprint, index, question
from benchmark import check_snapshot, diagnose, pinned, ranked
from corpus import save


def chat(api, library, title, lookup, *, capture=False):
    thread = str(uuid.uuid4())
    response = api.ask(library, thread, question=title, experience=False, rerank=False)
    audit = api.call("/chat/runs/" + response["runId"], library=library)
    run = audit["run"]
    if (run["threadId"] != thread or run["question"] != title.strip() or
            any(run[f] != response[f] for f in ("status", "runId", "answer"))):
        raise ValueError("Stream and run disagree")

    def pages(hits):
        return ranked([dict(h["source"], version=h["source"]["versionNumber"]) for h in hits], lookup)

    detail = {}
    if capture:
        if audit["experiences"] or audit.get("rewrite"):
            raise ValueError("Unexpected assistance")
        detail["understanding"] = [s for s in audit["spans"] if s["stage"] == "understanding"]
        detail["citation"] = [s["status"] for s in audit["spans"] if s["stage"] == "citation"]
    return dict(**detail, run=run, metrics=audit["metrics"], cited=pages(run["citations"]),
                traces=[search["trace"] for search in audit["searches"]],
                reviews=[s["summary"] for s in audit["spans"] if s["stage"] == "review"],
                pages=[p for search in audit["searches"] for p in pages(search["hits"])])


def measure(work, cache, tree, port):
    def counts():
        with urlopen(f"http://127.0.0.1:{port}/counts", timeout=10) as r:
            return json.load(r)

    pinned(tree)
    stamp = fingerprint()
    api = api_client()
    suites = {p: json.loads((work / (p + ".json")).read_text()) for p in PRODUCTS}
    for p, suite in suites.items():
        check_snapshot(api, suite)
        if set(suite["documents"]) != {k for k in MANIFEST["pages"] if k.startswith(p)}:
            raise ValueError("Incomplete collection")
        for key in suite["documents"]:
            document(cache, key)
    folder = work / tree
    folder.mkdir(exist_ok=True)
    before = counts()
    for i, case in enumerate(cases(), 1):
        key = case["id"]
        suite = suites[key[0]]
        lookup = {d["id"]: (k, d) for k, d in suite["documents"].items()}
        lib = suite["library"]
        title = question(cache, case)
        path = folder / (key + ".json")
        identity = dict(key=key, tree=tree, corpus=stamp, library=lib, backend=suite["backend"])
        row = json.loads(path.read_text()) if path.exists() else dict(identity)
        if row.get("started") or any(row[k] != v for k, v in identity.items()):
            raise ValueError("Interrupted or changed measurement " + key)
        for mode in ("auto", "low", "qa"):
            if mode in row:
                continue
            row["started"] = mode
            save(path, row)
            data = (chat(api, lib, title, lookup) if mode == "qa"
                    else diagnose(api, lib, title, mode, lookup))
            after = counts()
            calls = after[len(before):]
            if (after[:len(before)] != before or any(c.get("model") != "qwen3:1.7b" or
                    not c["input"] or not c["output"] for c in calls)):
                raise ValueError("Invalid model meter " + key)
            if mode != "qa" and data["run"]["startedCalls"] != len(calls):
                raise ValueError("Agent call count mismatch " + key)
            row[mode] = dict(data, calls=calls)
            del row["started"]
            save(path, row)
            before = after
        print(i, key, "recorded", flush=True)
    for suite in suites.values():
        check_snapshot(api, suite)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", choices=["collect", "index", "measure"])
    parser.add_argument("workspace", type=Path)
    parser.add_argument("--backend", choices=["pg", "mv"], default="pg")
    parser.add_argument("--tree")
    parser.add_argument("--meter", type=int)
    args = parser.parse_args()
    os.umask(0o077)
    work = args.workspace.resolve()
    if work.is_relative_to(HERE.parents[2]):
        parser.error("Use a private directory outside the checkout")
    (work / args.backend).mkdir(parents=True, exist_ok=True)
    if args.stage == "collect":
        collect(work / "data")
    elif args.stage == "index":
        index(work, args.backend)
    elif not args.tree or not args.meter:
        parser.error("Specify --tree and --meter")
    else:
        measure(work / args.backend, work / "data", args.tree, args.meter)
