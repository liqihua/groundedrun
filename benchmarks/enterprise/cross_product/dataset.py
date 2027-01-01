"""Immutable public corpus for round 17.5. Fetched material stays outside the repository."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import re
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from corpus import api_client, digest, download, setup

MANIFEST = json.loads((HERE / "sources.json").read_text())
PRODUCTS = {"m": "1Panel-dev/MaxKB", "r": "infiniflow/ragflow"}


def document(cache, key):
    path, blob, sha = MANIFEST["pages"][key]
    file = cache / (blob + ".md")
    raw = file.read_bytes()
    if digest(raw) != sha:
        raise ValueError("Changed source " + key)
    return f"{key}-{Path(path).stem[:64]}.md", raw


def index(work, db):
    api = api_client()
    for product in PRODUCTS:
        setup(api, work / db, work / "data", product, {"pg": "pgvector", "mv": "milvus"}[db],
              manifest=MANIFEST, reader=document, prefix=f"17.5-{product}")


def cases():
    rows = json.loads((HERE / "questions.json").read_text())
    reserved = json.loads((HERE.parent / "reserved.json").read_text())["candidates"]
    if [[int(r["id"][1:]), r["sha"]] for r in rows if r["id"].startswith("r")] != reserved:
        raise ValueError("RAGFlow holdout changed")
    if len({r["id"] for r in rows}) != 80:
        raise ValueError("Missing or duplicate cases")
    return rows


def fingerprint():
    return digest(b"\n".join((HERE / n).read_bytes() for n in ["questions.json", "sources.json"]))


def question(cache, case, fetch=False):
    key = case["id"]
    if "line" in case:
        lines = document(cache, case["pages"][0])[1].decode().splitlines()
        title = re.sub(r"^#+\s+[\d.]+\s+", "", lines[case["line"] - 1]).strip()
        raw = title.encode()
    else:
        file = cache / (key + ".txt")
        if fetch and not file.exists():
            text = json.loads(download(f"repos/{PRODUCTS[key[0]]}/issues/{key[1:]}"))["title"]
            if digest(text.encode()) != case["sha"]:
                raise ValueError("Edited issue title " + key)
            file.write_bytes(text.encode())
        raw = file.read_bytes()
    if digest(raw) != case["sha"]:
        raise ValueError("Changed input " + key)
    return raw.decode()


def collect(cache):
    cache.mkdir(parents=True, exist_ok=True)

    def fetch(key):
        _, blob, sha = MANIFEST["pages"][key]
        file = cache / (blob + ".md")
        if not file.exists():
            repo = MANIFEST["roots"][key[0]]["repo"]
            raw = download(f"repos/{repo}/git/blobs/{blob}", raw=True)
            if digest(raw) != sha:
                raise ValueError("Wrong document " + key)
            file.write_bytes(raw)
        document(cache, key)

    with ThreadPoolExecutor(max_workers=4) as pool:
        list(pool.map(fetch, MANIFEST["pages"]))
        list(pool.map(lambda row: question(cache, row, True), cases()))
