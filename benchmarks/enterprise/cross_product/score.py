"""Paired scoring. Machine checks link identity and anchors. A reviewer grades each distinct answer separately."""
import argparse
import csv
import json
from pathlib import Path
import re

from dataset import HERE, cases, digest, document, fingerprint
from metrics import rank
from probes import anchored

TREES = {"17.4": "e3fbef29c81fecb0d8c9b055840f17370262d881",
         "17.5a": "d674c383aff2b3c44a49413a6a9e87a4c1c1a62c",
         "17.5b": "48ca257662877c0e49fe69cb663829ccdcb96581",
         "17.5": "fc8dd8f27d09b426b3a942dfbdc42de4ec7b02f2"}
BACKENDS = {"pg": "pgvector", "mv": "milvus"}
PIN = "ddb58689254d004ee3ad1695745fb5cbe2b691d4f3ac255b7104eb431d4a8a98"


def signature(key, data):
    # No ephemeral database IDs, model-generated text or downloaded documents in the public table.
    pairs = [(p, c["number"], c["source"]["ordinal"], c["excerpt"])
             for p, c in zip(data["cited"], data["run"]["citations"], strict=True)]
    return digest(json.dumps([key, data["run"]["answer"], pairs], ensure_ascii=False).encode())[:20]


def qa_scores(cache, case, data, reviews, *, reader=None):
    run = data["run"]
    citations = run["citations"]
    if run["status"] == "insufficient" and not citations:
        return dict(anchors=0, correct=0, reviewed_full=0, citations=0, linked=0, relevant=0, review="")
    if run["status"] != "completed" or not citations:
        raise ValueError("Unexpected chat state " + case["id"])
    review = signature(case["id"], data)
    grade = reviews.get(review)
    if not grade or grade["id"] != case["id"] or type(grade.get("full")) is not bool or not grade.get("note"):
        raise ValueError("Review required for " + case["id"] + " " + review)
    marks = set(map(int, re.findall(r"\[(\d+)]", run["answer"])))
    if marks != {c["number"] for c in citations} or len(marks) != len(citations):
        raise ValueError("Citation number mismatch")
    linked = set()
    evidence = []
    for page, cite in zip(data["cited"], citations, strict=True):
        lines = cite["excerpt"].splitlines()
        source = (reader or document)(cache, page)[1].decode().replace("\r\n", "\n")
        if lines and all(line in cite["text"] and line in source for line in lines):
            linked.add(cite["number"])
            if page in case["pages"]:
                evidence.extend(lines)
    relevant = set(grade["supports"])
    if not relevant <= marks:
        raise ValueError("Reviewer referenced a missing citation")
    passed = bool(case["facts"] and anchored("\n".join(evidence), case["facts"])
                  and anchored(re.sub(r"\[\d+]", "", run["answer"]), case["facts"]))
    full = grade["full"] and bool(linked & relevant)
    return dict(anchors=int(passed), correct=int(passed and full), reviewed_full=int(full),
                citations=len(citations), linked=len(linked), relevant=len(linked & relevant), review=review)


def read(work, db, reviews, trees=TREES):
    if fingerprint() != PIN:
        raise ValueError("Questions or source manifest changed")
    suites = {p: json.loads((work / db / (p + ".json")).read_text()) for p in "rm"}
    for version, tree in trees.items():
        folder = work / db / tree
        for case in cases():
            key = case["id"]
            suite = suites[key[0]]
            row = json.loads((folder / (key + ".json")).read_text())
            if (row.get("started") or row["tree"] != tree or row["corpus"] != PIN or row["key"] != key
                    or row["backend"] != BACKENDS[db] or row["library"] != suite["library"]):
                raise ValueError("Unmatched trial " + key)
            group = "faq" if "line" in case else "supported" if case["facts"] else "open"
            for mode in ("auto", "low", "qa"):
                data = row[mode]
                run, calls = data["run"], data["calls"]
                position = rank(data["pages"], case["pages"])
                inp, out = (sum(c[f] for c in calls) for f in ("input", "output"))
                if any(c["model"] != "qwen3:1.7b" or min(c["input"], c["output"]) <= 0 for c in calls):
                    raise ValueError("Missing model usage")
                detail = {}
                if mode == "qa":
                    for p, cite in zip(data["cited"], run["citations"], strict=True):
                        doc = suite["documents"][p]
                        src = cite["source"]
                        if (src["versionNumber"] != 1 or src["versionId"] != doc["version"]
                                or src["documentId"] != doc["id"] or not 1 <= src["ordinal"] <= len(doc["chunks"])
                                or src["chunkId"] != doc["chunks"][src["ordinal"] - 1]):
                            raise ValueError("Stale citation")
                    detail = qa_scores(work / "data", case, data, reviews)
                elif (data["tokens"] != inp + out or run["startedCalls"] != len(calls)
                      or (mode == "low" and calls)):
                    raise ValueError("Agent meter mismatch " + key)
                yield dict(version=version, id=key, group=group, mode=mode, status=run["status"],
                           rank=position or "", hit=int(bool(position)), completed=int(run["status"] == "completed"),
                           grounded=int(bool(position) and run["status"] == "completed"),
                           calls=len(calls), input=inp, output=out, tokens=inp + out, **detail)


def summarize(rows, trees=TREES):
    totals = {}
    for signal in ("issues", "ragflow", "maxkb", "supported", "open", "faq"):
        for mode in ("auto", "low", "qa"):
            for release in trees:
                selected = [r for r in rows if r["version"] == release and r["mode"] == mode and
                            (r["group"] == signal or r["group"] != "faq" and
                             signal in ("issues", "ragflow" if r["id"][0] == "r" else "maxkb"))]
                fields = ["completed", "hit", "grounded", "calls", "input", "output", "tokens"]
                if mode == "qa":
                    fields.extend(["correct", "reviewed_full", "anchors", "citations", "linked", "relevant"])
                stats = {k: sum(int(r[k]) for r in selected) for k in fields}
                totals[f"{signal}/{mode}/{release}"] = dict(n=len(selected), **stats)
    return totals


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path)
    parser.add_argument("target", type=Path)
    parser.add_argument("--reviews", type=Path, default=HERE / "reviews.json")
    args = parser.parse_args()
    args.target.mkdir(parents=True, exist_ok=True)
    reviews = json.loads(args.reviews.read_text())
    for db, backend in BACKENDS.items():
        rows = list(read(args.workspace, db, reviews))
        with (args.target / (backend + ".csv")).open("w", newline="") as f:
            fields = list(dict.fromkeys(k for r in rows for k in r))
            writer = csv.DictWriter(f, fields, lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        print(backend, json.dumps(summarize(rows), indent=2))
