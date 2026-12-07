"""Copy legacy original files using the API's verified, per-version migration."""
import argparse
import json
import sys
import urllib.error
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api", default="http://127.0.0.1:8080")
    args = parser.parse_args()
    base = args.api.rstrip("/") + "/knowledge/documents"
    failures = 0
    with urllib.request.urlopen(base, timeout=30) as response:
        docs = json.load(response)
    for doc in docs:
        versions_url = f"{base}/{doc['id']}/versions"
        with urllib.request.urlopen(versions_url, timeout=30) as response:
            versions = json.load(response)
        for version in versions:
            if version["storageBackend"] != "local":
                continue
            url = f"{versions_url}/{version['id']}/migrate-original"
            try:
                with urllib.request.urlopen(urllib.request.Request(url, method="POST"), timeout=120):
                    print(f"{doc['name']} v{version['number']} → MinIO")
            except (urllib.error.URLError, TimeoutError) as error:
                print(f"{doc['name']} v{version['number']}: {error}", file=sys.stderr)
                failures += 1
    return int(failures > 0)


if __name__ == "__main__":
    sys.exit(main())
