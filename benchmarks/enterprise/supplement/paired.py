"""Compare immutable API trees, using the same published versions within each backend."""
import argparse
from functools import partial
import os
from pathlib import Path

import sources
import trial
from material import BACKENDS, digest

HERE = sources.HERE
TREES = {
    "19.4": "ad922b5c9432e39062d166513e90b2c68fc30bac",
    "19.5-blind": "b9acb87c29b76863a2026b2a16f557347f91c0cb",
    "19.5": "8a6532756ac8a048abdaf39f8e0eaaafd3acb3d8",
}
PIN = "8510aa8275a27624545a923c55a04ef212349965de2ef7fa93ca0a5f501d703a"
OFFSETS = "cf6693bdecd8c2fef225ee86220300afbd5331942a4d9d9bada67474a4116072"


CONFIRM_PIN = "3931c80f1eab4dfb1615a5798355f8b36d2851f2c4e058aa8b54c90d0c3b674f"
CONFIRM_OFFSETS = "2c8cb8478a8ed6971f3d1d53fb326e48dcf920d44c3e9fe70e068a1a8b14968c"


def frozen(corpus, pin):
    if digest(b"\n".join((corpus.folder / (p + ".json")).read_bytes()
                        for p in ("sources", "questions", "evidence"))) != pin:
        raise ValueError("Changed independent sample or labels")


def bundle(name):
    if name == "confirmation":
        corpus, pin, offsets = sources.confirmation, CONFIRM_PIN, CONFIRM_OFFSETS
    else:
        corpus, pin, offsets = sources.independent, PIN, OFFSETS
    check = partial(frozen, corpus, pin)
    check()
    snap = partial(trial.snapshots, manifest=corpus.manifest, reader=corpus.document, check=check)
    return corpus, snap, check, pin, offsets


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path)
    parser.add_argument("--backend", choices=BACKENDS, required=True)
    parser.add_argument("--release", choices=TREES, required=True)
    parser.add_argument("--checkout", type=Path, required=True)
    parser.add_argument("--meter", type=int, required=True)
    parser.add_argument("--dataset", choices=["regression", "independent", "confirmation"], default="regression")
    args = parser.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        parser.error("Use an external private workspace")
    options = {}
    if args.dataset != "regression":
        corpus, snap, check, pin, offsets = bundle(args.dataset)
        if digest((args.workspace / args.backend / "ranges.json").read_bytes()) != offsets:
            raise ValueError("Unexpected chunk boundaries")
        options.update(snapshot=snap, samples=lambda: corpus.cases, title_reader=corpus.question,
                       corpus=pin, check=check)
    trial.measure(args.workspace, args.backend, args.release, args.meter, args.checkout, trees=TREES,
                  runner=partial(trial.chat, capture=True), **options)
