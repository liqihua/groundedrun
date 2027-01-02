"""Frozen public sources. Keep original Markdown, question titles and runtime data outside Git."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import re
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from corpus import ROOT, api_client, digest, download, setup

MANIFEST = json.loads((HERE / "sources.json").read_text())
ROOTS = MANIFEST["roots"]
BACKENDS = {"pg": "pgvector", "mv": "milvus"}


def document(cache, key, fetch=False, *, manifest=MANIFEST):
    path, blob, sha = manifest["pages"][key]
    file = cache / (blob + ".md")
    if fetch and not file.exists():
        repo = manifest["roots"][key[0]]["repo"]
        data = download(f"repos/{repo}/git/blobs/{blob}", raw=True)
    else:
        data = file.read_bytes()
    git_blob = b"blob " + str(len(data)).encode() + b"\0" + data
    if digest(data) != sha or hashlib.sha1(git_blob).hexdigest() != blob or not data.decode().strip():
        raise ValueError("Changed upstream document " + key)
    if fetch and not file.exists():
        file.write_bytes(data)
    name = re.sub(r'[/\\:*?"<>|\s]+', "-", Path(path).stem)[:64]
    return f"{key}-{name}.md", data


def cases():
    return json.loads((HERE / "questions.json").read_text())


def question(cache, case, fetch=False, *, manifest=MANIFEST):
    key = case["id"]
    file = cache / (key + ".txt")
    if fetch and not file.exists():
        repo = manifest["roots"][key[0]]["issues"]
        issue = json.loads(download(f"repos/{repo}/issues/{int(key[1:])}"))
        if ("pull_request" in issue or issue["user"]["type"] != "User"
                or issue["created_at"][:10] != case["date"] or issue["number"] != int(key[1:])):
            raise ValueError("Unexpected issue " + key)
        raw = issue["title"].encode()
    else:
        raw = file.read_bytes()
    if digest(raw) != case["sha"]:
        raise ValueError("Edited question " + key)
    if fetch and not file.exists():
        file.write_bytes(raw)
    return raw.decode()


def fingerprint():
    return digest(b"\n".join((HERE / p).read_bytes() for p in ("sources.json", "questions.json")))


def ranges(work, backend, *, manifest=MANIFEST):
    """Keep UTF-16 offsets, not a second copy of the text. Needed for offline evidence checks."""
    api = api_client()
    pages = {}
    for p in manifest["roots"]:
        suite = json.loads((work / backend / (p + ".json")).read_text())
        if suite["backend"] != BACKENDS[backend]:
            raise ValueError("Wrong backend")
        for key, doc in suite["documents"].items():
            url = f"{ROOT}/{doc['id']}/versions/{doc['version']}"
            detail = api.call(url, library=suite["library"])
            chunks = detail["chunks"]
            if (doc["chunks"] != [c["id"] for c in chunks]
                    or document(work / "data", key, manifest=manifest)[1].decode() != detail["text"]):
                raise ValueError("Mismatched snapshot " + key)
            pages[key] = [(c["startOffset"], c["endOffset"]) for c in chunks]
    payload = json.dumps(pages, sort_keys=True).encode()
    path = work / backend / "ranges.json"
    if path.exists() and path.read_bytes() != payload:
        raise ValueError("Changed chunk boundaries")
    path.write_bytes(payload)
    print(len(pages), "pages", digest(payload))


def index(work, backend):
    api = api_client()
    folder = work / backend
    folder.mkdir(exist_ok=True)
    for prefix in ROOTS:
        setup(api, folder, work / "data", prefix, BACKENDS[backend], manifest=MANIFEST,
              reader=document, prefix="18.5-" + prefix)


def verify_sources(manifest=MANIFEST):
    for prefix, repo in manifest["roots"].items():
        url = f"repos/{repo['repo']}/git/trees/{repo['commit']}?recursive=1"
        tree = json.loads(download(url))
        blobs = {e["path"]: e["sha"] for e in tree["tree"] if e["type"] == "blob"}
        if tree["truncated"] or any(blobs.get(path) != blob
                                    for k, (path, blob, _) in manifest["pages"].items() if k[0] == prefix):
            raise ValueError("Path or Git blob mismatch " + prefix)


def collect(cache):
    verify_sources()
    cache.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(5) as pool:
        list(pool.map(lambda k: document(cache, k, True)[0], MANIFEST["pages"]))
        list(pool.map(lambda row: question(cache, row, True), cases()))
    print(len(MANIFEST["pages"]), "documents", len(cases()), "titles", fingerprint())


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("index", "collect", "ranges"))
    p.add_argument("workspace", type=Path)
    p.add_argument("--backend", choices=BACKENDS)
    args = p.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        p.error("Use an external private directory")
    if args.action == "collect":
        collect(args.workspace / "data")
    elif args.backend:
        if args.action == "index":
            index(args.workspace, args.backend)
        ranges(args.workspace, args.backend)
    else:
        p.error("Missing --backend")
