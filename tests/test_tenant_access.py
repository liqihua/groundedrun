"""Multi-tenant API acceptance. Only run with GROUNDEDRUN_TEST_MULTI_TENANT=1 on a disposable instance."""
import json
import os
import secrets
import threading
import unittest
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.error import HTTPError
from urllib.request import Request

from test_agent_resume import PAIR
from test_agent_stream import RUNS, stream
from test_document_locations import wait_version
from test_library_access import Client


def request_status(client, path, method="GET", data=None, **headers):
    req = Request(client.base + path, method=method, headers={"Content-Type": "application/json", **headers},
                  data=json.dumps(data).encode() if data is not None else None)
    try:
        response = client.http.open(req, timeout=15)
    except HTTPError as error:
        response = error
    with response:
        return response.status


def account(base):
    user = "u" + uuid.uuid4().hex[:12]
    client = Client(base)
    client.sign_in(user, secrets.token_urlsafe(24), register=True)
    return user, client


class Company:
    def __init__(self, platform, user, owner):
        self.owner = owner
        self.id = platform.call("/platform/tenants", method="POST",
                                data={"name": "同名公司", "administrator": user}, status=201)["id"]
        self.path = "/tenants/" + self.id
        self.members = self.path + "/members"
        self.workspace = owner.call(self.path + "/workspaces")[0]["id"]
        self.spaces = self.path + "/workspaces/" + self.workspace + "/members/"
        self.query = "?tenantId=" + self.id + "&workspaceId=" + self.workspace
        self.library = owner.call("/libraries" + self.query, method="POST",
                                  data={"name": "同名手册"}, status=201)["id"]
        self.grants = f"/libraries/{self.library}/members"

    def join(self, name, role="TENANT_MEMBER", status=201):
        self.owner.call(self.members, method="POST", data={"username": name, "role": role}, status=status)

    def enroll(self, name, role="WORKSPACE_MEMBER"):
        self.owner.call(self.spaces + name, method="PUT", data={"role": role}, status=204)

    def grant(self, name, role="READER", status=204):
        self.owner.call(self.grants, method="PUT", data={"username": name, "role": role}, status=status)

    def invite(self, name, role="READER"):
        self.join(name)
        self.enroll(name)
        self.grant(name, role)

    def enable(self, platform, active):
        platform.call("/platform" + self.path + "/state", method="PUT", data={"active": active}, status=204)


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1", "requires isolated multi-tenant API")
class TenantAccessTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = Client(os.environ["GROUNDEDRUN_TEST_API"])
        cls.platform.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        cls.owner_name, cls.owner = account(cls.platform.base)
        cls.other_name, cls.other = account(cls.platform.base)

    def setUp(self):
        self.a = Company(self.platform, self.owner_name, self.owner)
        self.name, self.reader = account(self.platform.base)

    def test_login_marker_platform_delegation_and_atomic_creation(self):
        a = self.a
        self.assertIn("PLATFORM_ADMIN", self.platform.call("/auth/getUserInfo")["data"]["roles"])
        self.assertNotIn("PLATFORM_ADMIN", self.owner.call("/auth/getUserInfo")["data"]["roles"])
        for path in ["/platform/tenants", "/tenants", a.members, a.grants]:
            Client(self.platform.base).call(path, status=401)
        self.assertEqual(403, request_status(self.platform, "/platform" + a.path + "/state",
                                             "PUT", {"active": False}))
        self.assertEqual(403, request_status(self.owner, a.members, "POST",
                                             {"username": self.name, "role": "TENANT_MEMBER"}))
        self.owner.call("/platform/tenants", status=403)
        self.owner.call("/platform/tenants", method="POST", data={"administrator": self.name, "name": "x"}, status=403)
        self.owner.call("/platform" + a.path + "/state", method="PUT", data={"active": False}, status=403)
        self.platform.call(a.members, status=404)
        self.platform.call(a.grants, status=404)
        self.platform.call("/knowledge/documents", library=a.library, status=404)
        self.assertNotIn(a.id, [m["id"] for m in self.platform.call("/tenants")])
        before = self.platform.call("/platform/tenants")
        self.platform.call("/platform/tenants", method="POST", status=409,
                           data={"name": "无效", "administrator": "missing" + uuid.uuid4().hex})
        self.assertEqual(before, self.platform.call("/platform/tenants"))
        self.platform.call("/platform" + a.path + "/administrators/" + self.name, method="PUT", status=204)
        self.assertEqual(2, len(self.reader.call(a.members)))
        self.assertEqual([], self.reader.call(a.path + "/workspaces"))
        self.reader.call("/libraries" + a.query, status=404)
        self.reader.call("/knowledge/documents", library=a.library, status=404)
        self.owner.call(a.members + "/" + self.name, method="PUT", data={"role": "TENANT_MEMBER"}, status=204)
        self.reader.call(a.members, status=403)
        self.reader.call(a.members + "/" + self.owner_name, method="DELETE", status=403)
        self.reader.call(a.members, method="POST", data={"username": self.other_name, "role": "TENANT_ADMIN"}, status=403)

    def test_scope_conflicts_no_default_or_implicit_grant(self):
        a = self.a
        b = Company(self.platform, self.other_name, self.other)
        self.assertEqual([], self.reader.call("/tenants"))
        self.owner.call(b.members, status=404)
        self.owner.call(b.grants, status=404)
        self.owner.call("/libraries" + b.query, status=404)
        self.owner.call("/knowledge/documents", library=b.library, status=404)
        a.grant(self.name, status=409)
        a.join(self.name)
        a.join(self.name, "TENANT_ADMIN", status=409)
        a.grant(self.name, status=409)
        self.reader.call(a.members, status=403)
        self.reader.call(a.spaces + self.name, method="PUT", data={"role": "WORKSPACE_ADMIN"}, status=403)
        a.enroll(self.name)
        self.assertEqual([], self.reader.call("/libraries" + a.query))
        self.reader.call("/libraries" + a.query, method="POST", data={"name": "x"}, status=403)
        self.reader.call("/knowledge/documents", library=a.library, status=404)
        a.grant(self.name)
        b.invite(self.name)
        self.assertEqual({a.id, b.id}, {m["id"] for m in self.reader.call("/tenants")})
        for company in [a, b]:
            self.assertEqual([company.library], [m["id"] for m in self.reader.call("/libraries" + company.query)])
        for path in ["/libraries", "/libraries?tenantId=" + a.id, "/knowledge/documents", "/chat/threads",
                     "/knowledge/documents?libraryId=1-1-1-1-1", "/tenants/" + a.id + "/members?tenantId=" + b.id]:
            self.owner.call(path, status=400)
        self.reader.call("/libraries?tenantId=" + a.id + "&workspaceId=" + b.workspace, status=404)
        self.owner.call(a.grants, library=b.library, status=400)
        self.owner.call(a.grants + b.query, status=404)
        self.owner.call(a.spaces.replace(a.workspace, b.workspace) + self.name, method="PUT",
                        data={"role": "WORKSPACE_ADMIN"}, status=404)
        self.reader.call("/knowledge/documents?tenantId=" + b.id, library=a.library, status=404)
        self.reader.call("/knowledge/documents?workspaceId=" + b.workspace, library=a.library, status=404)
        self.reader.call("/knowledge/documents?libraryId=" + a.library, library=b.library, status=400)
        self.reader.call("/knowledge/search", method="POST", data={"question": "x", "tenantId": b.id},
                         library=a.library, status=400)
        self.owner.call(a.members, method="POST", status=400,
                        data={"username": self.other_name, "tenantId": b.id, "role": "TENANT_ADMIN"})
        for invalid in ["PLATFORM_ADMIN", 0, "0"]:
            self.owner.call(a.members, method="POST", status=400,
                            data={"username": self.other_name, "role": invalid})
        self.owner.call(a.members, method="POST", status=400, content_type="application/json",
                        data=b'{"username":"invalid","role":"TENANT_MEMBER","role":"TENANT_ADMIN"}')
        headers = {"X-Tenant-Id": a.id, "X-Workspace-Id": a.workspace, "X-Library-Id": a.library}
        self.assertEqual(200, request_status(self.reader, "/knowledge/documents", **headers))
        self.assertEqual(400, request_status(self.reader, "/knowledge/documents" + b.query, **headers))
        self.assertEqual(404, request_status(self.reader, "/chat/threads?libraryId=" + b.library,
                                             **{"X-Tenant-Id": a.id}))

    def test_data_roles_revocation_and_regrant_with_same_session(self):
        a = self.a
        b = Company(self.platform, self.other_name, self.other)
        a.invite(self.name, "EDITOR")
        b.invite(self.name)
        doc_a = self.reader.upload(a.library, "# 手册\n唯一标志 GR-A-713。", 201)
        self.reader.upload(b.library, "blocked", 403)
        doc_b = self.other.upload(b.library, "# 手册\n唯一标志 GR-B-931。", 201)
        for company, doc in [(a, doc_a), (b, doc_b)]:
            wait_version(self.reader, company.library, doc["documentId"], 1)
            hits = self.reader.call("/knowledge/search" + company.query, method="POST",
                                    data={"question": "唯一标志", "mode": "hybrid"}, library=company.library)
            self.assertEqual({doc["versionId"]}, {hit["source"]["versionId"] for hit in hits})
        original = "/knowledge/documents/{documentId}/versions/{versionId}/original".format(**doc_a)
        self.assertIn(b"GR-A-713", self.reader.call(original, library=a.library))
        self.reader.call(original, library=b.library, status=404)
        self.reader.call(a.grants, status=403)
        pending = list(stream(self.reader, a.library, PAIR))[-1][1]
        self.assertEqual("clarification", pending["status"])
        run = RUNS + "/" + pending["runId"]
        self.owner.call(run, library=a.library, status=404)
        self.reader.call(run, library=b.library, status=404)
        self.owner.call(a.members + "/" + self.name, method="DELETE", status=204)
        self.assertEqual([b.id], [t["id"] for t in self.reader.call("/tenants")])
        for path in [original, run, RUNS, "/knowledge/documents", "/chat/threads", "/chat/quality/dashboard"]:
            self.reader.call(path, library=a.library, status=404)
        self.reader.upload(a.library, "blocked", 404)
        self.assertEqual(doc_b["documentId"], self.reader.call("/knowledge/documents", library=b.library)[0]["id"])
        a.join(self.name)
        self.assertEqual([], self.reader.call(a.path + "/workspaces"))
        a.enroll(self.name)
        self.assertEqual([], self.reader.call("/libraries" + a.query))
        self.reader.call(original, library=a.library, status=404)
        a.grant(self.name)
        self.reader.upload(a.library, "blocked", 403)
        self.assertIn(b"GR-A-713", self.reader.call(original, library=a.library))
        self.reader.call(run + "/resume", method="POST", data={"choice": "EACH"}, library=a.library, status=404)

    def test_questions_citations_and_counts_belong_to_the_user_and_library(self):
        a = self.a
        b = Company(self.platform, self.other_name, self.other)
        a.invite(self.name)
        b.invite(self.name)
        for company, amount in [(a, 450), (b, 760)]:
            doc = company.owner.upload(company.library, f"# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 {amount} 元。", 201)
            wait_version(company.owner, company.library, doc["documentId"], 1)
        thread = str(uuid.uuid4())
        answer = self.reader.ask(a.library, thread)
        source = answer["citations"][0]["source"]
        self.assertIn("450", answer["answer"])
        run = "/chat/runs/" + answer["runId"]
        original = "/knowledge/documents/{documentId}/versions/{versionId}/original".format(**source)
        self.assertIn(b"450", self.reader.call(original, library=a.library))
        self.reader.call(original, library=b.library, status=404)
        for caller, library, total in [(self.reader, a.library, 1), (self.reader, b.library, 0), (self.owner, a.library, 0)]:
            self.assertEqual(total, caller.call("/chat/runs", library=library)["total"])
            self.assertEqual(total, caller.call("/chat/quality/dashboard", library=library)["totals"]["total"])
            caller.call(run, library=library, status=200 if total else 404)
            caller.call("/chat/threads/" + thread, library=library, status=200 if total else 404)
        self.owner.call(a.members + "/" + self.name, method="DELETE", status=204)
        for path in [run, original, "/chat/threads/" + thread]:
            self.reader.call(path, library=a.library, status=404)

    def test_disable_and_reenable_does_not_revive_pending_choices(self):
        a = self.a
        a.invite(self.name)
        pending = list(stream(self.reader, a.library, PAIR))[-1][1]
        run = RUNS + "/" + pending["runId"]
        a.enable(self.platform, False)
        self.assertFalse(next(t["active"] for t in self.platform.call("/platform/tenants") if t["id"] == a.id))
        self.assertEqual([], self.reader.call("/tenants"))
        self.owner.call(a.members, status=404)
        self.owner.call(a.grants, status=404)
        self.owner.call("/libraries" + a.query, method="POST", data={"name": "x"}, status=404)
        self.reader.call("/libraries" + a.query, status=404)
        self.reader.call(run, library=a.library, status=404)
        self.reader.call("/knowledge/search", method="POST", library=a.library, data={"question": "x"}, status=404)
        a.enable(self.platform, True)
        self.reader.call(run, library=a.library)
        self.reader.call(run + "/resume", method="POST", library=a.library, data={"choice": "EACH"}, status=404)
        self.assertEqual("READER", self.reader.call("/libraries" + a.query)[0]["role"])

    def test_last_administrator_owner_and_handoff(self):
        a = self.a
        path = a.members + "/" + self.owner_name
        self.owner.call(path, method="PUT", data={"role": "TENANT_MEMBER"}, status=409)
        self.owner.call(path, method="DELETE", status=409)
        a.join(self.name, "TENANT_ADMIN")
        a.enroll(self.name)
        self.reader.call(path, method="DELETE", status=409)
        transfer = "/libraries/" + a.library + "/owner"
        self.owner.call(transfer, method="PUT", data={"username": self.name}, status=404)
        a.grant(self.name)
        self.owner.call(transfer, method="PUT", data={"username": self.name}, status=204)
        self.reader.call(path, method="DELETE", status=409)
        a.enroll(self.name, "WORKSPACE_ADMIN")
        self.reader.call(path, method="DELETE", status=204)
        self.owner.call(a.grants, status=404)
        self.assertEqual([{"username": self.name, "role": "OWNER"}], self.reader.call(a.grants))

    def test_simultaneous_self_demotions_leave_one_admin(self):
        a = self.a
        a.join(self.name, "TENANT_ADMIN")
        barrier = threading.Barrier(2)

        def demote(pair):
            name, client = pair
            barrier.wait(timeout=5)
            return request_status(client, a.members + "/" + name, "PUT",
                                  {"role": "TENANT_MEMBER"}, **{"X-GroundedRun": "1"})

        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(demote, [(self.owner_name, self.owner), (self.name, self.reader)]))
        self.assertEqual([204, 409], sorted(results))
        roles = [next(t["role"] for t in api.call("/tenants") if t["id"] == a.id)
                 for api in [self.owner, self.reader]]
        self.assertEqual(["TENANT_ADMIN", "TENANT_MEMBER"], sorted(roles))
