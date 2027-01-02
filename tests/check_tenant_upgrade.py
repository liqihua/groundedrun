"""Seed V21, then replay saved links after V22. Use a disposable instance and a private manifest."""
import argparse
import hashlib
import json
import os
import uuid

from test_document_locations import upload, wait_version
from test_evaluation import JOBS, SETS, wait_job
from test_library_access import Client


def login(name, register=False):
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in(name, os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"], register)
    return client


def seed(admin):
    prefix = "legacy" + uuid.uuid4().hex[:8]
    members = [prefix + role for role in ("reader", "editor", "outside")]
    reader, _, _ = [login(name, True) for name in members]
    first, other = [admin.call("/libraries", method="POST", data={"name": prefix}, status=201)["id"]
                    for _ in range(2)]
    for library, name, role in [(first, members[0], "READER"), (other, members[0], "EDITOR"),
                                (first, members[1], "EDITOR")]:
        admin.call(f"/libraries/{library}/members", method="PUT",
                   data={"username": name, "role": role}, status=204)
    admin.call("/knowledge/sources", library=first, method="POST", status=201,
               data={"kind": "github", "name": "旧来源", "repository": "example/manuals",
                     "enabled": False, "intervalMinutes": 0})
    text = "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。"
    doc = admin.upload(first, text, 201)
    path = "/knowledge/documents/" + doc["documentId"]
    wait_version(admin, first, doc["documentId"], 1)
    thread = str(uuid.uuid4())
    answer = reader.ask(first, thread)
    if answer["citations"][0]["source"]["versionId"] != doc["versionId"]:
        raise AssertionError("Seed requires a cited answer on version 1")
    upload(admin, first, "policy.md", text.replace("450", "760").encode(), path + "/versions")
    wait_version(admin, first, doc["documentId"], 2)
    dataset = admin.call(SETS, library=first, method="POST", data={"name": prefix}, status=201)["id"]
    admin.call(f"{SETS}/{dataset}/cases", library=first, method="POST", status=204,
               data={"question": "杭州出差住宿费上限是多少？", "expectedAnswer": "760 元"})
    job = admin.call(JOBS, library=first, method="POST", status=202,
                     data={"datasetId": dataset, "strategies": ["hybrid"]})["id"]
    if wait_job(admin, first, JOBS + "/" + job)["job"]["status"] != "completed":
        raise AssertionError("Evaluation fixture did not finish")
    return dict(library=first, members=members, thread=thread, run=answer["runId"],
                version=path + "/versions/" + doc["versionId"], job=job)


def libraries(api, scoped):
    if not scoped:
        return api.call("/libraries")
    return [library for tenant in api.call("/tenants")
            for workspace in api.call("/tenants/" + tenant["id"] + "/workspaces")
            for library in api.call("/libraries?tenantId=" + tenant["id"] + "&workspaceId=" + workspace["id"])]


def snapshot(admin, fixture, scoped=False):
    library = fixture["library"]
    people = {"admin": admin, **{name: login(name) for name in fixture["members"]}}
    reader = people[fixture["members"][0]]
    version = fixture["version"]
    # Only persist fingerprints. Do not write session cookies, answers or originals to the manifest.
    resources = {
        "grants": {user: sorted((row["id"], row["name"], row["role"]) for row in libraries(api, scoped))
                   for user, api in people.items()},
        "sources": admin.call("/knowledge/sources", library=library),
        "job": admin.call(JOBS + "/" + fixture["job"], library=library),
        "thread": reader.call("/chat/threads/" + fixture["thread"], library=library),
        "citations": reader.call("/chat/runs/" + fixture["run"], library=library)["run"]["citations"],
        "version": reader.call(version, library=library),
        "original": reader.call(version + "/original", library=library).hex(),
    }
    return {key: hashlib.sha256(json.dumps(value, sort_keys=True).encode()).hexdigest()
            for key, value in resources.items()}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=["seed", "verify"])
    parser.add_argument("manifest")
    parser.add_argument("--scoped", action="store_true", help="Verify via the V22 multi-tenant directory")
    args = parser.parse_args()
    admin = login("admin")
    if args.phase == "seed":
        with open(args.manifest, "x") as out:
            fixture = seed(admin)
            json.dump([fixture, snapshot(admin, fixture)], out)
    else:
        with open(args.manifest) as source:
            fixture, expected = json.load(source)
        actual = snapshot(admin, fixture, args.scoped)
        if actual != expected:
            raise AssertionError([k for k in expected if actual.get(k) != expected[k]])
        print("Unchanged:", ", ".join(actual))
