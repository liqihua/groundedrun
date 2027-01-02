"""Prepare a private review sheet, then score both backends offline and export aggregate-safe fields."""
import argparse
import csv
import json
import os
import sys
from pathlib import Path

from material import BACKENDS, HERE, ROOTS, cases, digest, document, question
from trial import COVERAGE, frozen, identity, snapshots, usage
from evaluate import diagnostics, inventory
from metrics import rank
from probes import anchored
from review import sheet
from score import qa_scores

LABELS = "424404c7581e9ec60ea89f32f67f393c2689050781788e2276441cf8de4ebd45"
OFFSETS = "3ccd3e4d40914e3d7f208732a82148153cd0a7fbe7d4c3deb3746c4a9dd8d1bc"
GUIDES = {"18.2": "qa-17.5-guide-v4", "18.4": "qa-18.4-guide-v5",
          "19.3": "qa-19.3-guide-v6", "19.4a": "qa-19.4-guide-v7", "19.4b": "qa-19.4-guide-v7",
          "19.4": "qa-19.4-guide-v7"}
REQUIREMENTS = ("产品与模型供应商", "上传步骤与文件格式", "配置入口与选择项",
                "同一对象的导入与导出", "部署方式与配置项")


def evidence():
    frozen()
    raw = (HERE / "evidence.json").read_bytes()
    labels = json.loads(raw)
    expected = {c["id"]: c["pages"] for c in cases() if c["facts"]}
    if digest(raw) != LABELS or labels.keys() != expected.keys():
        raise ValueError("Missing or changed evidence")
    for key, groups in labels.items():
        if any(loc.split(":")[0] not in expected[key] for group in groups for loc in group):
            raise ValueError("Wrong reference page " + key)
    return labels


def passage(raw, start, end):
    """Offsets use Java UTF-16 code units, including CR and astral characters."""
    return raw.decode().encode("utf-16-le")[2 * start:2 * end].decode("utf-16-le")


def verify_citations(cache, suite, qa, ranges, *, reader=None):
    for page, cite in zip(qa["cited"], qa["run"]["citations"], strict=True):
        doc = suite["documents"][page]
        src = cite["source"]
        n = src["ordinal"]
        if (src["versionNumber"] != 1 or src["versionId"] != doc["version"]
                or src["documentId"] != doc["id"] or not 1 <= n <= len(doc["chunks"])
                or src["chunkId"] != doc["chunks"][n - 1]):
            raise ValueError("Stale citation")
        original = passage((reader or document)(cache, page)[1], *ranges[page][n - 1])
        if not cite["excerpt"].strip() or any(line not in original for line in cite["excerpt"].splitlines()):
            raise ValueError("Excerpt outside cited chunk")


def review_coverage(row, qa, lookup, groups):
    # Top-five hits can still be filtered before review (depth, weak signal, etc.).
    # Count the evidence that crossed each boundary, without treating it as an answer.
    considered, accepted = set(), set()
    for trace in qa["traces"]:
        for item in trace["recall"]["candidates"]:
            loc = lookup[item["chunkId"]]
            if item["decision"] in ("accepted", "review_rejected"):
                considered.add(loc)
            if item["decision"] == "accepted":
                accepted.add(loc)
    row["review_count"] = len(considered)
    if groups:
        for name, sources in (("reviewed", considered), ("accepted", accepted)):
            row["complete_" + name] = int(all(sources.intersection(g) for g in groups))
        if not row["completed"]:
            row["stage"] = (
                "after_accept" if row["complete_accepted"] else
                "review" if row["complete_reviewed"] else
                "before_review" if row["complete_with_section"] else row["stage"]
            )


def score_trial(case, qa, version, cache, suite, lookup, labels, ranges, reviews, *, window=5):
    key = case["id"]
    run = qa["run"]
    if run["question"] != question(cache, case).strip() or run["model"] != "qwen3:1.7b":
        raise ValueError("Mismatched input or chat model " + key)
    prompt = qa["metrics"]["promptVersion"]
    guide_version = GUIDES.get(version, GUIDES["18.4"])
    if prompt not in ("qa-11.5-evidence-v1", guide_version):
        raise ValueError("Unexpected prompt version " + key)
    matched = any(s and s.startswith(REQUIREMENTS) for s in qa["reviews"])
    if version == "18.2" and matched:
        raise ValueError("Unexpected guide plan in baseline")
    support = bool(case["facts"])
    position = rank(qa["pages"], case["pages"]) if support else None
    verify_citations(cache, suite, qa, ranges)
    detail = qa_scores(cache, case, qa, reviews, reader=document)
    if not support and detail["reviewed_full"]:
        raise ValueError("Unexpected full answer on an open issue, audit label " + key)
    row = dict(version=version, id=key, group="supported" if support else "open",
               status=run["status"], completed=int(run["status"] == "completed"),
               false_refusal=int(support and run["status"] == "insufficient"),
               rank=position or "", hit=int(bool(position)), guide=int(prompt == guide_version),
               joint_review=int(matched), **usage(qa["calls"], qa["metrics"]), **detail)
    diagnostics(row, qa, lookup, labels.get(key), coverage=True, window=window)
    review_coverage(row, qa, lookup, labels.get(key))
    return row


def read(work, db, reviews, *, trees=COVERAGE, scorer=score_trial):
    labels = evidence()
    suites = snapshots(work, db)
    lookup = inventory(work, db, ROOTS)
    raw = (work / db / "ranges.json").read_bytes()
    if digest(raw) != OFFSETS:
        raise ValueError("Unexpected chunk offsets")
    ranges = json.loads(raw)
    if set(lookup.values()) != {f"{p}:{n}" for p, arr in ranges.items() for n in range(1, len(arr) + 1)}:
        raise ValueError("Incomplete chunk mapping")
    if not {v for groups in labels.values() for group in groups for v in group} <= set(lookup.values()):
        raise ValueError("Missing reference chunk")
    cache = work / "data"
    seen = set()
    for case in cases():
        key = case["id"]
        suite = suites[key[0]]
        text = "\n".join(document(cache, p)[1].decode() for p in case["pages"])
        if not anchored(text, case["facts"]):
            raise ValueError("Reference does not contain expected facts " + key)
        for version, tree in trees.items():
            raw = json.loads((work / db / tree / (key + ".json")).read_text())
            qa = raw.pop("qa")
            if raw != identity(key, suite, version, trees):
                raise ValueError("Unmatched pair " + key)
            for kind in ("threadId", "runId"):
                value = qa["run"][kind]
                if value in seen:
                    raise ValueError("Reused run or session")
                seen.add(value)
            yield scorer(case, qa, version, cache, suite, lookup, labels, ranges, reviews)


def summarize(rows):
    for version in COVERAGE:
        for prefix in ("", *ROOTS):
            selected = [r for r in rows if r["version"] == version and r["id"].startswith(prefix)]
            supported = [r for r in selected if r["group"] == "supported"]
            counts = {k: sum(int(r[k]) for r in supported) for k in
                      ("hit", "complete5", "complete20", "complete_with_section", "complete_reviewed",
                       "complete_accepted", "completed", "false_refusal", "correct")}
            counts["answered_open"] = sum(int(r["completed"]) for r in selected if r["group"] == "open")
            counts.update({k: sum(int(r[k]) for r in selected) for k in
                           ("citations", "linked", "relevant", "guide", "joint_review", "section_lookups",
                            "reviewed_full", "calls", "input", "output", "tokens")})
            yield dict(version=version, product=prefix or "all", n=len(selected), supported=len(supported), **counts)


def paired(rows):
    expected = {c["id"]: "supported" if c["facts"] else "open" for c in cases()}
    keys = {(v, k) for v in COVERAGE for k in expected}
    if (len(rows) != len(keys) or {(r["version"], r["id"]) for r in rows} != keys
            or any(r["group"] != expected[r["id"]] for r in rows)):
        raise ValueError("Missing or mislabelled pair")
    by_key = {(r["version"], r["id"]): r for r in rows}
    for field in ("completed", "correct"):
        def change(key):
            a, b = (int(by_key[v, key][field]) for v in COVERAGE)
            return b - a
        yield {"metric": field, **{name: sorted(k for k, group in expected.items()
                                                 if group == "supported" and change(k) == delta)
                                   for name, delta in (("gained", 1), ("lost", -1))}}


def report(name, rows):
    for item in (*paired(rows), *summarize(rows)):
        print(name, json.dumps(item))


def export(work, reviews):
    seen = set()
    for db, name in BACKENDS.items():
        rows = list(read(work, db, reviews))
        seen.update(r["review"] for r in rows if r["review"])
        columns = list(dict.fromkeys(k for r in rows for k in r))
        with (work / (name + ".csv")).open("w", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=columns, lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        report(name, rows)
    if seen != set(reviews):
        raise ValueError("Unmatched reviews")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("review", "score", "public"))
    p.add_argument("workspace", type=Path, nargs="?")
    p.add_argument("--reviews", type=Path, default=HERE / "reviews.json")
    args = p.parse_args()
    os.umask(0o077)
    if args.action == "public":
        frozen()
        for backend in BACKENDS.values():
            with (HERE.parent / "results" / "18.5" / (backend + ".csv")).open() as file:
                report(backend, list(csv.DictReader(file)))
        sys.exit(0)
    if not args.workspace or args.workspace.resolve().is_relative_to(HERE.parents[2]):
        p.error("Use a private directory outside the checkout")
    if args.action == "review":
        frozen()
        with (args.workspace / "review-sheet.json").open("x") as f:
            json.dump(dict(sheet(args.workspace, COVERAGE, samples=cases, title=question)),
                      f, ensure_ascii=False, indent=2)
    else:
        export(args.workspace, json.loads(args.reviews.read_text()))
