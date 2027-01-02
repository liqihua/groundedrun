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


class Corpus:
    def __init__(self, folder):
        self.folder = folder
        self.manifest = json.loads((folder / "sources.json").read_text())
        self.cases = json.loads((folder / "questions.json").read_text())
        self.document = partial(material.document, manifest=self.manifest)
        self.question = partial(material.question, manifest=self.manifest)


independent = Corpus(HERE)
confirmation = Corpus(HERE / "confirmation")


def collect(work, corpus):
    material.verify_sources(corpus.manifest)
    cache = work / "data"
    cache.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(5) as pool:
        list(pool.map(lambda k: corpus.document(cache, k, True)[0], corpus.manifest["pages"]))
        list(pool.map(lambda q: corpus.question(cache, q, True), corpus.cases))
    print(len(corpus.manifest["pages"]), "pages", len(corpus.cases), "titles")


def index(work, backend, corpus):
    api = material.api_client()
    folder = work / backend
    folder.mkdir(exist_ok=True)
    for p in corpus.manifest["roots"]:
        material.setup(api, folder, work / "data", p, material.BACKENDS[backend],
                       manifest=corpus.manifest, reader=corpus.document, prefix="19.5-" + p)
    material.ranges(work, backend, manifest=corpus.manifest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("collect", "index"))
    parser.add_argument("workspace", type=Path)
    parser.add_argument("--backend", choices=material.BACKENDS)
    parser.add_argument("--confirmation", action="store_true")
    args = parser.parse_args()
    corpus = confirmation if args.confirmation else independent
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        parser.error("Use an external private workspace")
    if args.action == "collect":
        collect(args.workspace, corpus)
    elif args.backend:
        index(args.workspace, args.backend, corpus)
    else:
        parser.error("Missing --backend")
