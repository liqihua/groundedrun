"""Collect pinned public inputs outside Git. Only Markdown is uploaded to isolated libraries."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from functools import partial
import json
import os
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "holdout"))
import material

MANIFEST = json.loads((HERE / "sources.json").read_text())
CASES = json.loads((HERE / "questions.json").read_text())
document = partial(material.document, manifest=MANIFEST)
question = partial(material.question, manifest=MANIFEST)


def collect(work):
    material.verify_sources(MANIFEST)
    cache = work / "data"
    cache.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(5) as pool:
        list(pool.map(lambda k: document(cache, k, True)[0], MANIFEST["pages"]))
        list(pool.map(lambda q: question(cache, q, True), CASES))
    print(len(MANIFEST["pages"]), "pages", len(CASES), "titles")


def index(work, backend):
    api = material.api_client()
    folder = work / backend
    folder.mkdir(exist_ok=True)
    for p in MANIFEST["roots"]:
        material.setup(api, folder, work / "data", p, material.BACKENDS[backend],
                       manifest=MANIFEST, reader=document, prefix="19.5-" + p)
    material.ranges(work, backend, manifest=MANIFEST)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("collect", "index"))
    parser.add_argument("workspace", type=Path)
    parser.add_argument("--backend", choices=material.BACKENDS)
    args = parser.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        parser.error("Use an external private workspace")
    if args.action == "collect":
        collect(args.workspace)
    elif args.backend:
        index(args.workspace, args.backend)
    else:
        parser.error("Missing --backend")
