"""Audit acceptance. Only on a disposable multi-tenant instance with isolated accounts."""
from concurrent.futures import ThreadPoolExecutor
import json
import os
import unittest
import uuid
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request

from check_tenant_upgrade import login
from test_library_access import Client
from test_tenant_access import Company, account


def change(api, path, method, status, data=None, marker=True):
    spoof = str(uuid.uuid4())
    headers = {"X-Request-Id": spoof, "Content-Type": "application/json"}
    if marker:
        headers["X-GroundedRun"] = "1"
    req = Request(api.base + path, method=method, headers=headers,
                  data=json.dumps(data).encode() if data is not None else None)
    try:
        response = api.http.open(req, timeout=15)
    except HTTPError as exc:
        response = exc
    with response:
        response.read()
        rid = response.headers.get("X-Request-Id")
        if response.status != status or not rid or str(uuid.UUID(rid)) != rid or rid == spoof:
            raise AssertionError((path, response.status, status, rid))
        return rid


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1", "requires disposable instance")
class AuditTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.actor, cls.admin = account(cls.platform.base)
        cls.name, cls.member = account(cls.platform.base)

    def setUp(self):
        self.a = Company(self.platform, self.actor, self.admin)
        self.a.invite(self.name)
        self.path = self.a.path + "/audit"

    def page(self, **filters):
        return self.admin.call(self.path + "?" + urlencode(filters))

    def test_boundaries_and_revocation(self):
        a = self.a
        b = Company(self.platform, self.name, self.member)
        b.join(self.actor)
        self.admin.call("/platform/audit", status=403)
        self.platform.call(self.path, status=404)
        self.admin.call(b.path + "/audit", status=403)
        self.member.call(self.path, status=403)
        Client(self.admin.base).call(self.path, status=401)
        a.enroll(self.name, "WORKSPACE_ADMIN")
        self.member.call(self.path, status=403)
        foreign = self.member.call(b.path + "/audit")["items"][0]
        for key, value in [("filterTenant", b.id), ("filterWorkspace", b.workspace),
                           ("filterLibrary", b.library), ("before", foreign["id"]),
                           ("requestId", foreign["requestId"])]:
            self.assertEqual({"items": [], "next": None}, self.page(**{key: value}))
        self.assertEqual({a.id}, {row["tenantId"] for row in self.page()["items"]})
        creation = self.platform.call("/platform/audit?filterTenant=" + a.id)
        self.assertEqual({"TENANT_CREATE"}, {r["action"] for r in creation["items"]})
        self.assertEqual(4, len(creation["items"]))
        self.assertNotIn(self.name, json.dumps(creation))
        self.admin.call(a.members + "/" + self.name, method="PUT", status=204, data={"role": "TENANT_ADMIN"})
        self.assertTrue(self.member.call(self.path)["items"])
        a.enable(self.platform, False)
        self.member.call(self.path, status=404)
        a.enable(self.platform, True)
        self.admin.call(a.members + "/" + self.name, method="PUT", status=204, data={"role": "TENANT_MEMBER"})
        self.member.call(self.path, status=403)
        self.admin.call(a.members + "/" + self.name, method="DELETE", status=204)
        self.member.call(self.path, status=404)

    def test_transfer_and_cascade(self):
        a = self.a
        path = "/libraries/" + a.library + "/owner"
        rid = change(self.admin, path, "PUT", 204, {"username": self.name})
        rows = self.page(requestId=rid)["items"]
        self.assertEqual({(self.name, "READER", "OWNER"), (self.actor, "OWNER", "EDITOR")},
                         {(r["targetId"], r["previousValue"], r["nextValue"]) for r in rows})
        self.assertTrue(all(r["action"] == "LIBRARY_TRANSFER" and r["actor"] == self.actor for r in rows))
        self.member.call(self.path, status=403)
        change(self.member, path, "PUT", 204, {"username": self.actor})
        rid = change(self.admin, a.members + "/" + self.name, "DELETE", 204)
        rows = self.page(requestId=rid)["items"]
        self.assertEqual({"tenant_member", "workspace_member", "library_member"}, {r["targetType"] for r in rows})
        self.assertTrue(all(r["nextValue"] is None and r["targetId"] == self.name and r["previousValue"]
                            and r["action"] == "TENANT_REMOVE" and r["result"] == "SUCCESS" for r in rows))

    def test_failures_and_redaction(self):
        marker = "sentinel" + uuid.uuid4().hex
        payload = {"username": marker, "role": "EDITOR"}
        for client, status, data, expected in [
            (self.member, 403, payload, "DENIED"),
            (self.admin, 409, payload, "FAILED"),
            (self.admin, 400, dict(payload, token=marker, prompt=marker), "FAILED"),
        ]:
            rid = change(client, self.a.grants, "PUT", status, data)
            row, = self.page(requestId=rid)["items"]
            self.assertEqual((expected, status, self.a.library), (row["result"], row["errorStatus"], row["targetId"]))
            self.assertNotIn(marker, json.dumps(row))
        rid = change(self.admin, self.a.grants, "PUT", 403, payload, marker=False)
        self.assertEqual("DENIED", self.page(requestId=rid)["items"][0]["result"])
        rid = change(Client(self.admin.base), self.a.grants, "PUT", 401, payload)
        row, = self.platform.call("/platform/audit?requestId=" + rid)["items"]
        self.assertIsNone(row["actor"])
        self.assertIsNone(row["tenantId"])
        self.assertNotIn(marker, json.dumps(row))
        rid = change(self.platform, "/platform/tenants", "POST", 409,
                     {"name": marker, "administrator": marker})
        row, = self.platform.call("/platform/audit?requestId=" + rid)["items"]
        self.assertEqual("FAILED", row["result"])
        self.assertNotIn(marker, json.dumps(row))
        self.assertNotIn(marker, json.dumps(self.platform.call("/platform/tenants")))

    def test_filters_and_cursor(self):
        a = self.a
        a.grant(self.name, "EDITOR")
        filters = dict(actor=self.actor.upper(), action="LIBRARY_GRANT", result="SUCCESS",
                       filterTenant=a.id, filterWorkspace=a.workspace, filterLibrary=a.library)
        rows = self.page(**filters)["items"]
        self.assertEqual(["EDITOR", "READER"], [r["nextValue"] for r in rows])
        self.assertEqual(rows[1:], self.page(**filters, **{"from": rows[1]["occurredAt"],
                                                         "until": rows[0]["occurredAt"]})["items"])
        first = self.page(limit=1)
        self.assertEqual(first["items"][0]["id"], first["next"])
        uuid.UUID(first["next"])
        a.grant(self.name)
        self.assertEqual(rows[1:], self.page(before=first["next"], limit=1)["items"])
        for invalid in ["limit=0", "limit=101", "result=OTHER", "before=9", "filterLibrary=bad",
                        "from=2026-02-02T00:00:00Z&until=2026-02-01T00:00:00Z"]:
            self.admin.call(self.path + "?" + invalid, status=400)

    def test_tool_change(self):
        a = self.a
        tool = "/chat/agent/tools/listDocuments?libraryId=" + a.library
        change(self.member, tool, "PUT", 403, {"enabled": False})
        for enabled in [False, True]:
            change(self.admin, tool, "PUT", 204, {"enabled": enabled})
        rows = self.page(action="AGENT_CONFIGURE", filterLibrary=a.library)["items"]
        self.assertEqual(["SUCCESS", "SUCCESS", "DENIED"], [r["result"] for r in rows])
        self.assertEqual(("listDocuments", "DISABLED", "ENABLED"),
                         tuple(rows[0][k] for k in ("targetId", "previousValue", "nextValue")))

    def test_concurrent_tool_history(self):
        tool = "/chat/agent/tools/listDocuments?libraryId=" + self.a.library
        with ThreadPoolExecutor(max_workers=4) as pool:
            changes = [pool.submit(change, self.admin, tool, "PUT", 204, {"enabled": value})
                       for value in [False, True, False, False, True, True, False, True]]
            requests = {task.result() for task in changes}
        history = self.page(action="AGENT_CONFIGURE")["items"][::-1]
        self.assertEqual(requests, {r["requestId"] for r in history})
        previous = "ENABLED"
        for row in history:
            self.assertEqual(previous, row["previousValue"])
            previous = row["nextValue"]
        state = next(r["enabled"] for r in self.admin.call("/chat/agent/tools", library=self.a.library)
                     if r["name"] == "listDocuments")
        self.assertEqual(state, previous == "ENABLED")
