"""Seed or replay the same four libraries after restoring DB, MinIO, Lucene and vector storage."""
import argparse
import hashlib
import json
import os
from pathlib import Path

from check_tenant_upgrade import login
from test_document_locations import wait_version
from test_tenant_access import Company, account


def require(condition, description):
    if not condition:
        raise AssertionError(description)


def seed(admin):
    name, member = account(admin.base)
    rows = []
    for i in range(2):
        org = Company(admin, "admin", admin)
        org.invite(name, "EDITOR" if i == 0 else "READER")
        workspace = admin.call(org.path + "/workspaces", method="POST", status=201,
                               data={"administrator": "admin", "name": "默认工作空间"})["id"]
        extra = admin.call(f"/libraries?tenantId={org.id}&workspaceId={workspace}", method="POST", status=201,
                           data={"name": "同名手册"})["id"]
        for space, library in [(org.workspace, org.library), (workspace, extra)]:
            marker = f"GR-{len(rows)}-验收"
            doc = admin.upload(library, f"# 内部手册\n本部门出差报销流程的唯一标志为 {marker}。", 201)
            wait_version(admin, library, doc["documentId"], 1)
            path = "/knowledge/documents/{documentId}/versions/{versionId}/original".format(**doc)
            body = admin.call(path, library=library)
            require(marker.encode() in body, "Unexpected original")
            audit = admin.call(org.path + "/audit?filterLibrary=" + library)["items"]
            require(bool(audit), "Missing grants")
            rows.append(dict(org=org.id, space=space, library=library, path=path, version=doc["versionId"],
                             digest=hashlib.sha256(body).hexdigest(), audit=[row["id"] for row in audit]))
            if library == extra:
                member.call(path, library=extra, status=404)
                member.call("/chat/agent/tools/listDocuments/invoke", method="POST", library=extra,
                            status=404, data={"keyword": ""})
            else:
                member.call(path, library=library)
                member.call("/chat/agent/tools/listDocuments/invoke", method="POST", library=library,
                            data={"keyword": ""})
                require(member.call("/libraries" + org.query)[0]["role"] == ("EDITOR" if i == 0 else "READER"),
                        "Role leaked between tenants")
    return rows


def verify(admin, rows):
    require(len(rows) == 4 and len({row["org"] for row in rows}) == 2, "Invalid manifest")
    for i, row in enumerate(rows):
        library = row["library"]
        other = rows[(i + 1) % len(rows)]
        org = "/tenants/" + row["org"]
        scope = f'?tenantId={row["org"]}&workspaceId={row["space"]}'
        audit = admin.call(org + "/audit?filterLibrary=" + library)["items"]
        require([r["id"] for r in audit] == row["audit"], "Audit mismatch")
        original = admin.call(row["path"] + scope, library=library)
        require(hashlib.sha256(original).hexdigest() == row["digest"], "Original mismatch")
        admin.call(other["path"], library=library, status=404)
        admin.call("/knowledge/documents" + scope, library=other["library"], status=404)
        admin.call("/chat/quality/dashboard" + scope, library=other["library"], status=404)
        require(admin.call("/chat/quality/dashboard" + scope, library=library)["totals"]["total"] == 0,
                "Foreign run counted")
        for mode in ["vector", "hybrid"]:
            hits = admin.call("/knowledge/search" + scope, library=library, method="POST",
                              data={"question": "出差报销流程的唯一标志", "mode": mode})
            require({hit["source"]["versionId"] for hit in hits} == {row["version"]}, "Index mismatch")
        admin.call("/chat/agent/tools/listDocuments/invoke" + scope, library=other["library"], method="POST",
                   data={"keyword": ""}, status=404)
    print("Verified four libraries, audit IDs, original hashes, vector/hybrid hits and scope boundaries")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["seed", "verify"])
    parser.add_argument("manifest", type=Path)
    args = parser.parse_args()
    if os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") != "1":
        parser.error("requires disposable multi-tenant instance")
    client = login("admin")
    if args.action == "seed":
        with args.manifest.open("x") as output:
            json.dump(seed(client), output)
    verify(client, json.loads(args.manifest.read_text()))
