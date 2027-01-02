"""Seed and replay queued work across a real restart. See docs/roadmap/round-20.4.md."""
import argparse
import json
import os
from pathlib import Path

from test_document_locations import wait_version
from test_library_access import Client
from test_runtime_access import until
from test_source_sync import BODY, DOCS, ROOT
from test_tenant_access import Company, account


def seed(admin):
    org = Company(admin, "admin", admin)
    other = Company(admin, "admin", admin)
    name, writer = account(admin.base)
    org.invite(name, "EDITOR")
    other.invite(name, "EDITOR")
    a = writer.upload(org.library, BODY, 201)
    b = writer.upload(other.library, BODY.replace("450", "880"), 201)
    admin.call(org.grants + "/" + name, method="DELETE", status=204)
    org.grant(name, "EDITOR")
    source = admin.call(ROOT, method="POST", library=org.library, status=201, data={
        "name": "手册", "repository": "test/book", "enabled": True, "path": "docs",
        "kind": "github", "intervalMinutes": 0, "token": ""})["id"]
    path = ROOT + "/" + source
    run = admin.call(path + "/sync", library=org.library, method="POST", status=202)["runId"]
    org.enable(admin, False)
    org.enable(admin, True)
    assert admin.call(path + "/runs", library=org.library)[0]["status"] == "queued"
    assert admin.call(DOCS, library=org.library)[0]["parseState"] == "pending"
    assert admin.call(DOCS, library=other.library)[0]["parseState"] == "pending"
    return dict(a=a, b=b, library=org.library, other=other.library, path=path, run=run)


def verify(admin, a, b, library, other, path, run):
    stale = wait_version(admin, library, a["documentId"], 1, failed=True)
    assert "权限" in stale["parseError"] and stale["searchableVersion"] is None
    sync = until(lambda: next((r for r in admin.call(path + "/runs", library=library)
                              if r["id"] == run and r["status"] == "failed"), None))
    assert "权限" in sync["error"] and sync["added"] == 0 and sync["failures"] == 1
    wait_version(admin, other, b["documentId"], 1)
    assert len(admin.call(DOCS, library=library)) == 1
    admin.call(f"{DOCS}/{a['documentId']}/versions/{a['versionId']}/retry-parse",
               method="POST", library=library, status=204)
    wait_version(admin, library, a["documentId"], 1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["seed", "verify"])
    parser.add_argument("manifest", type=Path)
    args = parser.parse_args()
    if os.environ.get("GROUNDEDRUN_TEST_MULTI_TENANT") != "1":
        parser.error("requires a disposable multi-tenant API")
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    if args.action == "seed":
        args.manifest.write_text(json.dumps(seed(client)), encoding="utf-8")
    else:
        verify(client, **json.loads(args.manifest.read_text(encoding="utf-8")))
    print(args.action + " passed")
