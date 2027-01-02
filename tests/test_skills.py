"""Round 24. Disposable multi-tenant database, real Agent and loopback Ollama stub."""
from concurrent.futures import ThreadPoolExecutor
from http.server import ThreadingHTTPServer
from io import BytesIO
from urllib.error import HTTPError
from urllib.request import Request
import hashlib
import os
import threading
import unittest
import uuid
import zipfile

from check_rewrite_fallback import OllamaStub
from check_tenant_upgrade import login
from test_agent_apps import ROOT, FORM, LIST
from test_agent_stream import RUNS, stream
from test_tenant_access import Company, account, request_status

SKILLS = "/chat/agent/skills"


def manifest(name="policy-check", body="PRIVATE-SKILL-001", term="差旅"):
    return f"""---
name: {name}
description: 查询手册
metadata:
  keywords: "{term},手册检查"
  tags: "运营,手册"
---
{body}
""".encode()


def bundle(entries):
    data = BytesIO()
    with zipfile.ZipFile(data, "w", zipfile.ZIP_DEFLATED) as archive:
        for key, value in entries.items():
            archive.writestr(key, value)
    return data.getvalue()


def upload(client, library, data, status=201, filename="SKILL.md"):
    boundary = uuid.uuid4().hex
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"'
            '\r\nContent-Type: application/octet-stream\r\n\r\n').encode() + data + f"\r\n--{boundary}--\r\n".encode()
    return client.call(SKILLS, library=library, method="POST", data=body,
                       content_type=f"multipart/form-data; boundary={boundary}", status=status)


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_SKILLS") == "1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT") == "1",
                     "requires lab provider on port 18173 and isolated tenant data")
class SkillsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform = login("admin")
        cls.name, cls.owner = account(cls.platform.base)
        cls.writer, cls.editor = account(cls.platform.base)
        cls.user, cls.reader = account(cls.platform.base)
        cls.server = ThreadingHTTPServer(("127.0.0.1", 18173), OllamaStub)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.addClassCleanup(cls.server.server_close)
        cls.addClassCleanup(cls.server.shutdown)

    def setUp(self):
        self.server.requests, self.server.replies = [], []
        self.org = Company(self.platform, self.name, self.owner)
        self.lib = self.org.library
        self.org.invite(self.writer, "EDITOR")
        self.org.invite(self.user)
        models = self.org.path + "/workspaces/" + self.org.workspace + "/models"
        initial = self.owner.call(models)["policy"]
        self.owner.call(models, method="PUT", data=dict(initial, provider="lab", model="demo"))

    def version(self, vid):
        return next(v for v in self.owner.call(SKILLS, library=self.lib) if v["id"] == vid)

    def review(self, vid, approved=True, client=None, status=204, note="checked-private-comment"):
        (client or self.owner).call(f"{SKILLS}/{vid}/review", library=self.lib, method="POST", status=status,
                                    data=dict(approved=approved, note=note))

    def activate(self, version, role="READER", status=204, client=None):
        (client or self.owner).call(f"{SKILLS}/{version['skillId']}/activation", method="PUT", library=self.lib,
                                    status=status, data=dict(revision=version["revision"], role=role,
                                                             versionId=version["id"] if role else None))

    def approved(self, data=None, role="READER"):
        vid = upload(self.editor, self.lib, data or manifest())["id"]
        self.review(vid)
        self.activate(self.version(vid), role)
        return vid

    def publish(self, *ids):
        app = self.owner.call(ROOT, method="POST", data=dict(FORM, skills=list(ids)), library=self.lib, status=201)
        self.owner.call(f"{ROOT}/{app['id']}/releases", library=self.lib, method="POST",
                        data=dict(revision=app["revision"], version=1, action="PUBLISH"))
        public = self.owner.call(ROOT, library=self.lib)[0]
        self.target = {k: public[k] for k in ("id", "publication")}

    def run_task(self, task):
        self.server.requests = []
        self.server.replies = [(True, LIST, (30,8)), (True, "完成", (56,2))]
        events = list(stream(self.reader, self.lib, task, app=self.target))
        self.assertEqual("done", events[-1][0], events)
        return events[-1][1]

    def test_zip_download_integrity_preview_and_audit(self):
        raw = bundle({"policy-check/SKILL.md": manifest(), "policy-check/references/limits.md": "PRIVATE-REF"})
        vid = upload(self.editor, self.lib, raw, filename="demo.zip")["id"]
        upload(self.editor, self.lib, raw, 409, "same.zip")
        path = SKILLS + "/" + vid
        first = self.version(vid)
        self.assertEqual("PENDING", first["status"])
        self.assertEqual(["运营","手册"], first["tags"])
        self.assertEqual(hashlib.sha256(raw).hexdigest(), first["digest"])
        self.assertEqual(raw, self.editor.call(path + "/download", library=self.lib))
        self.assertIn("PRIVATE-REF", self.owner.call(path, library=self.lib)["instructions"])
        self.review(vid)
        self.activate(first)
        for action in ("SKILL_UPLOAD", "SKILL_REVIEW", "SKILL_ACTIVATE"):
            items = self.owner.call(self.org.path + "/audit?action=" + action + "&result=SUCCESS")["items"]
            self.assertEqual(1, len(items))
            self.assertEqual(self.lib, items[0]["libraryId"])
            self.assertNotIn("checked-private-comment", str(items))
            self.assertNotIn("PRIVATE", str(items))

    def test_package_validation_and_no_partial_rows(self):
        for data in (b"", b"\xff", b"x"*65537, manifest("../escape"), manifest(body=" "),
                     manifest().replace(b"name:", b"name: one\nname:"), manifest().replace(b"name:", b"allowed-tools: shell\nname:")):
            upload(self.editor, self.lib, data, 400)
        for path in ("../outside.md","/x","references/a.py","references/x.zip","scripts/run.sh","other/SKILL.md"):
            upload(self.editor, self.lib, bundle({"SKILL.md":manifest(), path:"text"}), 400, "demo.zip")
        self.assertEqual([], self.owner.call(SKILLS, library=self.lib))

    def test_separate_review_and_permission_matrix(self):
        upload(self.reader, self.lib, manifest(), 403)
        vid = upload(self.owner, self.lib, manifest())["id"]
        for suffix in ("", "/" + vid, "/" + vid + "/download"):
            self.reader.call(SKILLS + suffix, library=self.lib, status=403)
        self.review(vid, status=403)
        self.review(vid, client=self.editor, status=403)
        self.org.enroll(self.writer, "WORKSPACE_ADMIN")
        self.review(vid, client=self.editor, note=" ", status=400)
        self.review(vid, client=self.editor)
        self.review(vid, client=self.editor, status=409)
        self.activate(self.version(vid), client=self.editor, status=403)
        self.activate(self.version(vid), "EDITOR")
        self.publish(vid)
        self.assertEqual([], self.reader.call(ROOT, library=self.lib))
        self.reader.call(RUNS, method="POST", library=self.lib, data=dict(task="差旅",app=self.target), status=403)
        self.assertEqual([], self.server.requests)
        self.assertEqual(1, len(self.editor.call(ROOT, library=self.lib)))
        self.org.grant(self.writer, "READER")
        self.editor.call(SKILLS + "/" + vid + "/download", library=self.lib, status=403)

    def test_rejection_and_pending_are_inert(self):
        vid = upload(self.editor, self.lib, manifest())["id"]
        for expected in ("PENDING","REJECTED"):
            self.assertEqual(expected, self.version(vid)["status"])
            self.activate(self.version(vid), status=409)
            self.owner.call(ROOT, method="POST", data=dict(FORM, skills=[vid]), library=self.lib, status=403)
            if expected == "PENDING":
                self.review(vid, False)
        self.review(vid, status=409)
        self.assertEqual([], self.owner.call(ROOT + "/manage", library=self.lib)["skills"])

    def test_no_cross_library_workspace_or_tenant(self):
        vid = self.approved()
        peer = Company(self.platform, self.name, self.owner)
        other = self.owner.call(self.org.path + "/workspaces", method="POST", status=201,
                                data=dict(name="乙空间",administrator=self.name))["id"]
        for space in [self.org.workspace, other, peer.workspace]:
            tenant = peer.id if space == peer.workspace else self.org.id
            lib = self.owner.call(f"/libraries?tenantId={tenant}&workspaceId={space}", method="POST",
                                  data={"name":"另一个库"}, status=201)["id"]
            models = f"/tenants/{tenant}/workspaces/{space}/models"
            initial = self.owner.call(models)["policy"]
            self.owner.call(models, method="PUT", data=dict(initial, provider="lab", model="demo"))
            self.assertEqual([], self.owner.call(SKILLS, library=lib))
            for suffix in ("", "/download"):
                self.owner.call(SKILLS + "/" + vid + suffix, library=lib, status=404)
            self.owner.call(ROOT, method="POST", data=dict(FORM, skills=[vid]), library=lib, status=403)
        payload = b'--demo\r\nContent-Disposition: form-data; name="file"; filename="SKILL.md"\r\n\r\n'
        req = Request(self.owner.base + SKILLS + "?libraryId=" + self.lib,
                      headers={"Content-Type":"multipart/form-data; boundary=demo"},
                      data=payload + manifest() + b"\r\n--demo--\r\n")
        with self.assertRaises(HTTPError) as denied:
            self.owner.http.open(req, timeout=10)
        self.assertEqual(403, denied.exception.code)
        denied.exception.close()

    def test_concurrent_decisions_are_final_and_revision_checked(self):
        vid = upload(self.editor, self.lib, manifest())["id"]
        version = self.version(vid)
        self.review(vid, approved="true", status=400)
        def post(decision):
            return request_status(self.owner, f"{SKILLS}/{vid}/review?libraryId={self.lib}", "POST",
                                  dict(approved=decision,note="independent"), **{"X-GroundedRun":"1"})
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertEqual([204,409], sorted(pool.map(post, [True,False])))
        result = self.version(vid)["status"]
        self.assertIn(result, ["APPROVED","REJECTED"])
        self.review(vid, approved=result=="REJECTED", status=409)
        self.assertEqual(result, self.version(vid)["status"])
        self.activate(version, status=204 if result=="APPROVED" else 409)

    def test_package_reference_loading_and_zero_model_budget(self):
        data = bundle({"SKILL.md":manifest(),"references/process.md":"PRIVATE-PROCESS"})
        vid = upload(self.editor, self.lib, data, filename="check.zip")["id"]
        self.review(vid)
        self.activate(self.version(vid))
        self.publish(vid)
        events = list(stream(self.reader, self.lib, "差旅", app=self.target, maxModelCalls=0))
        record = self.reader.call(RUNS+"/"+events[0][1]["runId"], library=self.lib)
        self.assertEqual([], record["skills"])
        self.assertEqual([], self.server.requests)
        report = self.run_task("检查差旅政策")
        self.assertIn("PRIVATE-PROCESS", str(self.server.requests[0]))
        self.assertNotIn("PRIVATE-PROCESS", str(report))
        self.assertEqual(1,len(report["skills"]))

    def test_activation_version_pin_and_rollback(self):
        first = self.approved()
        self.publish(first)
        second = upload(self.editor, self.lib, manifest(body="SECOND"))["id"]
        self.assertTrue(self.version(first)["active"])
        self.review(second)
        self.assertEqual(2, self.version(second)["version"])
        stale = self.version(first)
        self.activate(self.version(second))
        self.activate(stale, status=409)
        self.assertEqual([], self.reader.call(ROOT, library=self.lib))
        self.reader.call(RUNS,method="POST",library=self.lib,data=dict(task="差旅",app=self.target),status=403)
        self.activate(self.version(first))
        self.assertEqual("NAME", self.run_task("使用 policy-check 查询")["skills"][0]["reason"])
        self.assertNotIn("SECOND", str(self.server.requests))
        self.assertEqual(manifest(), self.owner.call(SKILLS + "/" + first + "/download", library=self.lib))

    def test_only_matched_and_pinned_text_reaches_the_model(self):
        one = self.approved()
        two = self.approved(manifest("billing", "PRIVATE-BILL", "开票"))
        self.approved(manifest("unbound", "PRIVATE-UNBOUND", "差旅"))
        self.publish(one, two)
        for task, expected in [("检查差旅制度", one), ("请检查开票",two), ("列出最近文档",None)]:
            report = self.run_task(task)
            self.assertEqual([expected] if expected else [], [e["id"] for e in report["skills"]])
            messages = str(self.server.requests[0])
            self.assertEqual(expected == one, "PRIVATE-SKILL-001" in messages)
            self.assertEqual(expected == two, "PRIVATE-BILL" in messages)
            self.assertNotIn("PRIVATE-UNBOUND", messages)
            run = self.reader.call(RUNS + "/" + report["runId"], library=self.lib)
            self.assertEqual(report["skills"], run["skills"])
            self.assertNotIn("PRIVATE", str((report,run)))
            self.assertEqual(2, len(self.server.requests))

    def test_revocation_during_inference_cannot_be_undone(self):
        vid = self.approved()
        self.publish(vid)
        entered, resume = threading.Event(), threading.Event()
        def delay():
            entered.set()
            resume.wait(10)
            return LIST
        self.server.replies = [(True,delay,(30,8))]
        with ThreadPoolExecutor(max_workers=1) as pool:
            future = pool.submit(lambda: list(stream(self.reader,self.lib,"差旅",app=self.target)))
            try:
                self.assertTrue(entered.wait(5))
                self.activate(self.version(vid), None)
                self.activate(self.version(vid))
            finally:
                resume.set()
            events = future.result()
        self.assertEqual("failed", events[-1][0])
        self.assertEqual(1,len(self.server.requests))
        run = self.reader.call(RUNS+"/"+events[0][1]["runId"], library=self.lib)
        self.assertEqual("blocked",run["run"]["status"])
        self.assertFalse(any(s["status"] == "ok" for s in run["steps"]))
