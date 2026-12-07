"""Copy legacy original files using the API's verified, per-version migration."""
import argparse
import getpass
import json
from http.cookiejar import CookieJar
from urllib.parse import urlencode
import sys
import urllib.error
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api", default="http://127.0.0.1:8080")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--library-id", default="00000000-0000-0000-0000-000000000001")
    args = parser.parse_args()
    client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(CookieJar()))
    client.addheaders = [("X-GroundedRun", "1")]
    login = urllib.request.Request(args.api.rstrip("/") + "/auth/login",
        data=json.dumps({"userName": args.username, "password": getpass.getpass("Password: ")}).encode(),
        headers={"Content-Type": "application/json"})
    with client.open(login, timeout=30):
        pass
    scope = "?" + urlencode({"libraryId": args.library_id})
    base = args.api.rstrip("/") + "/knowledge/documents"
    failures = 0
    with client.open(base + scope, timeout=30) as response:
        docs = json.load(response)
    for doc in docs:
        versions_url = f"{base}/{doc['id']}/versions"
        with client.open(versions_url + scope, timeout=30) as response:
            versions = json.load(response)
        for version in versions:
            if version["storageBackend"] != "local":
                continue
            url = f"{versions_url}/{version['id']}/migrate-original"
            try:
                with client.open(urllib.request.Request(url + scope, method="POST"), timeout=120):
                    print(f"{doc['name']} v{version['number']} → MinIO")
            except (urllib.error.URLError, TimeoutError) as error:
                print(f"{doc['name']} v{version['number']}: {error}", file=sys.stderr)
                failures += 1
    return int(failures > 0)


if __name__ == "__main__":
    sys.exit(main())
