"""Pinned public source references. Store fetched bytes and user text outside the checkout."""
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "tests"))
from test_document_locations import upload
from test_library_access import Client

MANIFEST = json.loads((HERE / "pages.json").read_text(encoding="utf-8"))
PRODUCTS = {"f": "fast", "d": "dify"}
ISSUES = {"f": "labring/FastGPT", "d": "langgenius/dify"}
ROOT = "/knowledge/documents"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def api_client():
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    return client


def read_page(cache, key):
    path, blob, checksum = MANIFEST["pages"][key]
    raw = (cache / (blob + ".mdx")).read_bytes()
    if digest(raw) != checksum:
        raise ValueError("Changed upstream document " + key)
    # Keep the upstream text and code. MDX imports/components are never executed.
    text = raw.decode("utf-8")
    title = re.search(r"^title: *(.*)$", text, re.M)[1].strip(" \t'\"")
    title = re.sub(r'[/\\:*?"<>|\s]+', "-", title)[:64]
    return f"{key}-{title}.md", raw


def download(path, raw=False):
    for attempt in range(4):
        try:
            args = ["gh", "api", path]
            if raw:
                args += ["-H", "Accept: application/vnd.github.raw+json"]
            return subprocess.check_output(args, timeout=45)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            if attempt == 3:
                raise
            time.sleep(2 ** attempt)


def fetch_page(cache, key):
    _, sha, checksum = MANIFEST["pages"][key]
    repo = MANIFEST["roots"][PRODUCTS[key[0]]]["repo"]
    path = cache / (sha + ".mdx")
    if not path.exists():
        data = download(f"repos/{repo}/git/blobs/{sha}", raw=True)
        if digest(data) != checksum:
            raise ValueError("Blob digest mismatch " + key)
        path.write_bytes(data)
    read_page(cache, key)


def save(path, value):
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temp.replace(path)


def setup(api, work, cache, product, expected_backend, *, manifest=MANIFEST, reader=read_page, prefix=None):
    """Continue an interrupted upload only if the library contains no unrelated files."""
    path = work / (product + ".json")
    expected = {key: reader(cache, key) for key in manifest["pages"] if key.startswith(product)}
    if not path.exists():
        name = (prefix or f"17.2-{PRODUCTS[product]}") + "-" + os.urandom(4).hex()
        lib = api.call("/libraries", method="POST", status=201, data={"name": name})["id"]
        if api.call(ROOT + "/index-status", library=lib)["active"] != expected_backend:
            raise ValueError("Wrong backend for this workspace")
        save(path, dict(library=lib))
    lib = json.loads(path.read_text())["library"]
    current = {r["name"] for r in api.call(ROOT, library=lib)}
    if current - {name for name, _ in expected.values()}:
        raise ValueError("Unexpected files in test library")
    for key, (name, content) in expected.items():
        if name not in current:
            upload(api, lib, name, content)
    print(product, "uploaded", len(expected), flush=True)
    for _ in range(1200):
        items = api.call(ROOT, library=lib)
        if len(items) != len(expected):
            raise ValueError("Incomplete library")
        bad = [r["name"] for r in items if "failed" in (r["parseState"], r["indexState"])]
        if bad:
            raise ValueError(f"Publication failed: {bad}")
        if all(r["searchableVersion"] == 1 for r in items):
            break
        time.sleep(1)
    else:
        raise TimeoutError("Corpus did not finish indexing")
    documents = {}
    for item in items:
        key = item["name"].split("-")[0]
        doc = item["id"]
        url = f"{ROOT}/{doc}/versions"
        version, = api.call(url, library=lib)
        origin = url + "/" + version["id"]
        if api.call(origin + "/original", library=lib) != expected[key][1]:
            raise ValueError("Mismatched original " + key)
        chunks = [r["id"] for r in api.call(origin, library=lib)["chunks"]]
        if not chunks or item["withdrawnAt"] or version["parseState"] != "ready":
            raise ValueError("Invalid indexed version " + key)
        documents[key] = dict(id=doc, version=version["id"], chunks=chunks)
    backend = api.call(ROOT + "/index-status", library=lib)["active"]
    snapshot = dict(library=lib, backend=backend, documents=documents)
    if "documents" in json.loads(path.read_text()) and json.loads(path.read_text()) != snapshot:
        raise ValueError("Snapshot changed")
    save(path, snapshot)
    print(product, backend, len(documents), "documents", sum(len(d["chunks"]) for d in documents.values()), "chunks", flush=True)


def cases():
    """(product+issue number, topic, acceptable reference pages, exact UTF-8 title checksum)."""
    return json.loads((HERE / "cases.json").read_text(encoding="utf-8"))


def question(cache, case, fetch=False):
    key, _, _, checksum = case
    path = cache / (key + ".txt")
    if fetch and not path.exists():
        issue = json.loads(download(f"repos/{ISSUES[key[0]]}/issues/{int(key[1:])}"))
        if "pull_request" in issue or issue["user"]["type"] != "User":
            raise ValueError("Not a user issue: " + key)
        title = issue["title"].encode()
        if digest(title) != checksum:
            raise ValueError("Upstream title changed: " + key)
        path.write_bytes(title)
    raw = path.read_bytes()
    if digest(raw) != checksum:
        raise ValueError("Title drift: " + key)
    return raw.decode("utf-8")


def collect(cache):
    cache.mkdir(parents=True, exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(4) as workers:
        list(workers.map(lambda k: fetch_page(cache, k), MANIFEST["pages"]))
        list(workers.map(lambda c: question(cache, c, fetch=True), cases()))
