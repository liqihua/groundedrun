"""Run the frozen API trees against the same 18.5 library per backend."""
import argparse
from functools import partial
import os
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
HOLDOUT = HERE.parent / "holdout"
sys.path.insert(0, str(HOLDOUT))
from trial import BACKENDS, COVERAGE, chat, measure

TREES = {
    "18.4": COVERAGE["18.4"],
    "19.1": "70e391641aa4ff62059d6ded142df1781c3a4a21",
    "19.2a": "970564e3ba3ff4a72f90e7841c6253cbfe998ec5",
    "19.2b": "e6e0885c817d8f9e99cc89a709505e50fe9d93ec",
    "19.2": "40cbbceda31f7cd23fbefad51e2808816e5cac1c",
}
COMBINATION = {
    "19.2": TREES["19.2"],
    "19.3": "b511d2c8d7cc663c51805ea0e34cf99bc3ac49cb",
    "19.4a": "de8306b7d7af059be75a8f8787d7e4da7575903e",
    "19.4b": "9e600ffe6e18c3a759b8543919f73b39128ca0fa",
    "19.4": "ad922b5c9432e39062d166513e90b2c68fc30bac",
}

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("workspace", type=Path)
    p.add_argument("--backend", choices=BACKENDS, required=True)
    p.add_argument("--release", choices=TREES | COMBINATION, required=True)
    p.add_argument("--checkout", type=Path, required=True)
    p.add_argument("--meter", type=int, required=True)
    args = p.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        p.error("Use a private workspace outside this checkout")
    measure(args.workspace, args.backend, args.release, args.meter, args.checkout,
            trees=TREES | COMBINATION, runner=partial(chat, capture=True))
