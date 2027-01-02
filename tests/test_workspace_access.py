"""Run together with test_tenant_access against an isolated multi-tenant API."""
import os
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor

from test_agent_resume import PAIR
from test_agent_stream import RUNS, stream
from test_document_locations import wait_version
from test_library_access import Client
from test_tenant_access import Company, account, request_status


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1", "requires isolated multi-tenant API")
class WorkspaceAccessTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = Client(os.environ["GROUNDEDRUN_TEST_API"])
        cls.platform.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        cls.name, cls.owner = account(cls.platform.base)
        cls.peer, cls.colleague = account(cls.platform.base)

    def setUp(self):
        self.org = Company(self.platform, self.name, self.owner)
        self.root = self.org.path + "/workspaces"
        self.org.join(self.peer)

    def space(self, admin=None):
        data = {"name": "默认工作空间", "administrator": admin or self.name}
        return self.owner.call(self.root, method="POST", data=data, status=201)["id"]

    def directory(self, space):
        return f"/libraries?tenantId={self.org.id}&workspaceId={space}"

    def library(self, space, owner):
        return owner.call(self.directory(space), method="POST", data={"name": "同名手册"}, status=201)["id"]

    def test_admin_catalog_never_grants_content_or_membership(self):
        org = self.org
        space = self.space(self.peer)
        path = self.root + "/" + space
        catalog = self.root + "/manage"
        self.assertEqual({space, org.workspace}, {row["id"] for row in self.owner.call(catalog)})
        self.assertEqual([org.workspace], [row["id"] for row in self.owner.call(self.root)])
        self.assertEqual([space], [row["id"] for row in self.colleague.call(self.root)])
        self.colleague.call(catalog, status=403)
        self.colleague.call(self.root, method="POST", data={"name": "x", "administrator": self.peer}, status=403)
        self.owner.call(self.root, method="POST", data={"name": "x", "administrator": "admin"}, status=404)
        self.owner.call(path, method="PUT", data={"name": "x"}, status=404)
        self.owner.call(path + "/members", status=404)
        self.colleague.call(path, method="PUT", data={"name": " "}, status=400)
        self.colleague.call(path, method="PUT", data={"name": "销售部"}, status=204)
        self.assertEqual("销售部", self.colleague.call(self.root)[0]["name"])
        self.colleague.call(path + "/state", method="PUT", data={"archived": True}, status=403)
        library = self.library(space, self.colleague)
        self.owner.call(self.directory(space), status=404)
        self.owner.call(f"/libraries/{library}/scope", status=404)
        self.owner.call(path + "/members/" + self.name, method="PUT", data={"role": "WORKSPACE_ADMIN"}, status=204)
        self.assertEqual([], self.owner.call(self.directory(space)))
        self.owner.call("/knowledge/documents", library=library, status=404)
        self.assertEqual(2, len(self.owner.call(path + "/members")))
        self.assertEqual(401, request_status(self.owner, "/tenants", **{"X-GroundedRun-User": self.peer}))

    def test_two_spaces_same_filename_distinct_roles_versions_and_search(self):
        org = self.org
        space = self.space()
        other = self.library(space, self.owner)
        org.enroll(self.peer)
        org.grant(self.peer, "EDITOR")
        path = f"{self.root}/{space}/members/{self.peer}"
        self.owner.call(path, method="PUT", data={"role": "WORKSPACE_MEMBER"}, status=204)
        self.owner.call(f"/libraries/{other}/members", method="PUT",
                        data={"username": self.peer, "role": "READER"}, status=204)
        self.colleague.upload(other, "blocked", 403)
        doc1 = self.colleague.upload(org.library, "# 指南\n空间编号 A-10001。", 201)
        doc2 = self.owner.upload(other, "# 指南\n空间编号 B-20002。", 201)
        for parent, library, doc, marker in [(space, other, doc2, b"B-20002"),
                                              (org.workspace, org.library, doc1, b"A-10001")]:
            wait_version(self.owner, library, doc["documentId"], 1)
            expected = {"tenantId": org.id, "workspaceId": parent, "libraryId": library}
            self.assertEqual(expected, self.colleague.call(f"/libraries/{library}/scope"))
            self.assertEqual([library], [r["id"] for r in self.colleague.call(self.directory(parent))])
            hits = self.colleague.call("/knowledge/search", method="POST", library=library,
                                       data={"question": "空间编号", "mode": "hybrid"})
            self.assertEqual({doc["versionId"]}, {hit["source"]["versionId"] for hit in hits})
            original = "/knowledge/documents/{documentId}/versions/{versionId}/original".format(**doc)
            self.assertIn(marker, self.colleague.call(original, library=library))
            self.colleague.call(original, library=other if library == org.library else org.library, status=404)
        self.colleague.call(f"/libraries/{other}/scope?workspaceId={org.workspace}", status=404)
        self.colleague.call(f"/chat/agent/tools?workspaceId={org.workspace}", library=other, status=404)
        self.colleague.call(path, method="DELETE", status=403)
        self.owner.call(path, method="DELETE", status=204)
        self.colleague.call(f"/libraries/{other}/scope", status=404)
        self.colleague.call("/knowledge/documents", library=other, status=404)
        self.assertEqual(doc1["documentId"], self.colleague.call("/knowledge/documents", library=org.library)[0]["id"])
        self.owner.call(path, method="PUT", data={"role": "WORKSPACE_MEMBER"}, status=204)
        self.assertEqual([], self.colleague.call(self.directory(space)))

    def test_archive_restore_keeps_owners_and_invalidates_only_local_choices(self):
        org = self.org
        space = self.space(self.peer)
        path = f"{self.root}/{space}"
        library = self.library(space, self.colleague)
        self.owner.call(path + "/members/" + self.name, method="PUT", data={"role": "WORKSPACE_ADMIN"}, status=204)
        self.owner.call(path + "/members/" + self.peer, method="DELETE", status=409)
        doc = self.colleague.upload(library, "归档前的文档", 201)
        wait_version(self.colleague, library, doc["documentId"], 1)
        run = list(stream(self.colleague, library, PAIR))[-1][1]
        sibling = list(stream(self.owner, org.library, PAIR))[-1][1]
        for _ in range(2):
            self.owner.call(path + "/state", method="PUT", data={"archived": True}, status=204)
        self.assertTrue(next(r for r in self.owner.call(self.root + "/manage") if r["id"] == space)["archived"])
        self.assertEqual([], self.colleague.call(self.root))
        self.owner.call(org.members + "/" + self.peer, method="DELETE", status=409)
        self.colleague.call(self.directory(space), status=404)
        self.colleague.call(path + "/members", status=404)
        self.colleague.call(path, method="PUT", data={"name": "x"}, status=404)
        self.owner.call(path + "/members/" + self.peer, method="PUT", data={"role": "WORKSPACE_ADMIN"}, status=404)
        for url in ["/knowledge/documents", "/chat/threads", "/chat/runs", "/chat/evaluation/datasets",
                    "/chat/experiences", "/knowledge/sources", RUNS, f"/libraries/{library}/members",
                    f"/libraries/{library}/scope"]:
            self.colleague.call(url, library=library, status=404)
        self.owner.call(f"{RUNS}/{sibling['runId']}/resume", method="POST",
                        library=org.library, data={"choice": "EACH"})
        self.owner.call(path + "/state", method="PUT", data={"archived": False}, status=204)
        self.assertEqual(doc["documentId"], self.colleague.call("/knowledge/documents", library=library)[0]["id"])
        self.colleague.call(f"{RUNS}/{run['runId']}/resume", method="POST", library=library,
                            data={"choice": "EACH"}, status=404)

    def test_cross_tenant_workspace_mutations_and_concurrent_removals(self):
        org = self.org
        foreign = Company(self.platform, self.name, self.owner)
        wrong = self.root + "/" + foreign.workspace
        self.owner.call(wrong + "/state", method="PUT", data={"archived": True}, status=404)
        self.owner.call(wrong, method="PUT", data={"name": "x"}, status=404)
        self.owner.call(wrong + "/members/" + self.name, method="DELETE", status=404)
        self.owner.call(foreign.grants)
        self.owner.call(org.spaces + self.name, method="PUT", data={"role": "WORKSPACE_MEMBER"}, status=409)
        self.owner.call(org.members + "/" + self.peer, method="PUT", data={"role": "TENANT_ADMIN"}, status=204)
        org.enroll(self.peer, "WORKSPACE_ADMIN")
        barrier = threading.Barrier(2)

        def demote(pair):
            name, client = pair
            barrier.wait(timeout=5)
            return request_status(client, org.spaces + name, "PUT", {"role": "WORKSPACE_MEMBER"},
                                  **{"X-GroundedRun": "1"})

        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(demote, [(self.name, self.owner), (self.peer, self.colleague)]))
        self.assertEqual([204, 409], sorted(results))
        roles = [api.call(self.root)[0]["role"] for api in [self.owner, self.colleague]]
        self.assertEqual(["WORKSPACE_ADMIN", "WORKSPACE_MEMBER"], sorted(roles))
