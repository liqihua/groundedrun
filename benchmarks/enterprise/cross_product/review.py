"""Prepare a private, deduplicated review sheet. Include the question, answer, and numbered, linked excerpts."""
import argparse
import json
import os
from pathlib import Path

from dataset import HERE, cases, question
from score import BACKENDS, TREES, signature


def sheet(work, trees=TREES, *, samples=cases, title=question):
    seen = set()
    for case in samples():
        key = case["id"]
        for backend in BACKENDS:
            for tree in trees.values():
                path = work / backend / tree / (key + ".json")
                data = json.loads(path.read_text())["qa"]
                run = data["run"]
                if run["status"] != "completed":
                    continue
                code = signature(key, data)
                if code in seen:
                    continue
                seen.add(code)
                yield code, dict(id=key, question=title(work / "data", case), answer=run["answer"],
                                 facts=case["facts"], references=case["pages"],
                                 citations=[dict(number=c["number"], page=p, ordinal=c["source"]["ordinal"],
                                                 excerpt=c["excerpt"], heading=c["source"]["heading"])
                                            for p, c in zip(data["cited"], run["citations"], strict=True)],
                                 full=None, supports=[], note="")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path)
    args = parser.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        parser.error("Use a private directory outside the checkout")
    with (args.workspace / "review-sheet.json").open("x") as f:
        json.dump(dict(sheet(args.workspace)), f, ensure_ascii=False, indent=2)
