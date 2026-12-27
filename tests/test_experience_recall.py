"""Experience recall against the configured local embedding model and disposable vector store."""

from datetime import datetime, timedelta, timezone
import json
import os
import secrets
import time
import unittest
import uuid

from test_document_locations import wait_version
from test_experience import CONTENT, ROOT
from test_library_access import Client

QUESTION = "杭州出差住酒店能报销多少钱？"
HOTEL = {
    **CONTENT,
    "name": "差旅住宿标准查询",
    "scenario": "员工询问出差住酒店一晚能报销多少钱或住宿费上限",
}


def wait_index(api, library, path):
    for _ in range(90):
        item = api.call(path, library=library)
        if item["indexState"] == "ready":
            return item
        if item["indexState"] != "pending":
            raise AssertionError(item["indexState"])
        time.sleep(0.5)
    raise AssertionError("Experience index did not become ready")


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class ExperienceRecallTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.new_library()

    def new_library(self):
        return self.api.call(
            "/libraries",
            method="POST",
            status=201,
            data={"name": "经验召回-" + uuid.uuid4().hex[:12]},
        )["id"]

    def call(self, path, **options):
        return self.api.call(path, library=self.lib, **options)

    def create(self, content=HOTEL):
        return (
            ROOT + "/" + self.call(ROOT, method="POST", data={"content": content}, status=201)["id"]
        )

    def approve(self, path, version=1):
        self.call(path + "/review", method="POST", data={"version": version, "action": "approve"})
        return wait_index(self.api, self.lib, path)

    def preview(self, q=QUESTION, status=200):
        return self.call(ROOT + "/recall", method="POST", data={"question": q}, status=status)

    def test_current_revision_and_scoping(self):
        path = self.create()
        self.assertEqual("inactive", self.call(path)["indexState"])
        self.preview(" ", 400)
        self.assertEqual([], self.preview()["hits"])
        item = self.approve(path)
        self.call(path + "/retry?version=2", method="POST", status=409)
        self.assertEqual("empty", self.preview("合同 GR-2026-053 到期日？")["status"])
        (hit,) = self.preview()["hits"]
        self.assertEqual(
            (item["id"], 2, item["backend"]), (hit["id"], hit["version"], hit["backend"])
        )
        self.assertGreater(hit["score"], 0)
        self.assertEqual(0, self.call(path)["useCount"])
        self.assertEqual(
            [],
            self.api.call(
                ROOT + "/recall",
                method="POST",
                library=self.new_library(),
                data={"question": QUESTION},
            )["hits"],
        )
        other = Client(self.api.base)
        user = "reader" + uuid.uuid4().hex[:12]
        other.sign_in(user, secrets.token_urlsafe(24), register=True)
        members = f"/libraries/{self.lib}/members"
        self.api.call(members, method="PUT", data={"username": user, "role": "READER"}, status=204)
        self.assertEqual(
            [],
            other.call(
                ROOT + "/recall", method="POST", library=self.lib, data={"question": QUESTION}
            )["hits"],
        )
        self.api.call(members + "/" + user, method="DELETE", status=204)
        other.call(
            ROOT + "/recall",
            method="POST",
            library=self.lib,
            data={"question": QUESTION},
            status=403,
        )
        self.call(
            path,
            method="PUT",
            data={"content": {**HOTEL, "guidance": "检索住宿费限额。"}, "version": 2},
        )
        self.assertEqual([], self.preview()["hits"])
        self.approve(path, 3)
        self.assertEqual([4], [h["version"] for h in self.preview()["hits"]])
        self.call(path + "/review", method="POST", data={"action": "disable", "version": 4})
        self.assertEqual([], self.preview()["hits"])

    def test_guidance_is_not_evidence_and_repeated_hints_are_deduplicated(self):
        excerpt = HOTEL["guidance"].ljust(399, "。") + "🔍"
        self.approve(self.create({**HOTEL, "guidance": excerpt + "第一条的备注"}))
        self.approve(self.create({**HOTEL, "guidance": excerpt + "第二条的备注"}))
        self.assertEqual([excerpt], [h["guidance"] for h in self.preview()["hits"]])
        answer = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION, experience=True)
        self.assertEqual("insufficient", answer["status"])
        self.assertFalse(answer["citations"])
        detail = self.call("/chat/runs/" + answer["runId"])
        self.assertEqual(1, len(detail["experiences"]))
        self.assertFalse(any(s["hits"] for s in detail["searches"]))

    def test_assisted_stream_and_revision_history(self):
        doc = self.api.upload(
            self.lib, "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。", 201
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        path = self.create()
        item = self.approve(path)
        basic = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION)
        baseline = self.call("/chat/runs/" + basic["runId"])
        self.assertFalse(baseline["experiences"])
        self.assertNotIn("experience", [s["stage"] for s in baseline["spans"]])
        self.assertIsNone(baseline.get("rewrite"))
        events = (
            self.call(
                "/chat/threads/" + str(uuid.uuid4()) + "/runs",
                method="POST",
                data={"question": QUESTION, "experience": True},
            )
            .decode()
            .strip()
            .split("\n\n")
        )

        def data(event):
            return json.loads(
                next(e for e in events if e.startswith("event:" + event + "\n")).split("data:", 1)[
                    1
                ]
            )

        self.assertEqual({"count": 1, "status": "hit"}, data("experience"))
        answer = data("done")
        self.assertEqual(
            {doc["versionId"]}, {c["source"]["versionId"] for c in answer["citations"]}
        )
        run = "/chat/runs/" + answer["runId"]
        detail = self.call(run)
        self.assertEqual(QUESTION, detail["rewrite"]["queries"][-1])
        self.assertEqual("qa-10.4-experience-v1", detail["metrics"]["promptVersion"])
        self.assertEqual(
            ["context", "experience", "rewrite"], [s["stage"] for s in detail["spans"][:3]]
        )
        self.assertEqual([item["id"]], [h["id"] for h in detail["experiences"]])
        self.assertEqual(1, self.call(path)["useCount"])
        self.assertIsNotNone(self.call(path)["lastUsedAt"])
        self.call(
            path, method="PUT", data={"content": {**HOTEL, "guidance": "新做法"}, "version": 2}
        )
        self.assertEqual(detail["experiences"], self.call(run)["experiences"])
        self.call(path + "?version=3", method="DELETE", status=204)
        self.assertFalse(self.call(run)["experiences"])

    def test_withdrawing_origin_blocks_recall_but_preserves_review_history(self):
        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        answer = self.api.ask(self.lib, str(uuid.uuid4()))
        run = "/chat/runs/" + answer["runId"]
        self.call(run + "/feedback", method="PUT", data={"rating": "helpful"})
        source = self.call(ROOT + "/sources?kind=helpful")["items"][0]
        item = self.call(
            ROOT, method="POST", data={"source": source["ref"], "content": HOTEL}, status=201
        )
        path = ROOT + "/" + item["id"]
        self.approve(path)
        self.assertEqual("hit", self.preview()["status"])
        self.call(
            "/knowledge/documents/" + doc["documentId"] + "/withdraw", method="POST", status=204
        )
        self.assertEqual("blocked", self.call(path)["indexState"])
        self.assertFalse(self.preview()["hits"])
        self.assertEqual(2, len(self.call(path + "/history")))
        empty = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION, experience=True)
        self.assertEqual("insufficient", empty["status"])
        trace = self.call("/chat/runs/" + empty["runId"])
        self.assertFalse(trace["experiences"])
        self.assertIsNone(trace.get("rewrite"))
        self.assertEqual(
            "skipped", next(s["status"] for s in trace["spans"] if s["stage"] == "experience")
        )

    def test_expiry(self):
        path = self.create()
        decision = {"action": "approve", "version": 1}
        now = datetime.now(timezone.utc)
        self.call(
            path + "/review",
            method="POST",
            data={**decision, "expiresAt": (now - timedelta(minutes=1)).isoformat()},
            status=400,
        )
        deadline = now + timedelta(seconds=4)
        self.call(
            path + "/review", method="POST", data={**decision, "expiresAt": deadline.isoformat()}
        )
        time.sleep(max(0, deadline.timestamp() - time.time()) + 0.1)
        self.assertEqual("expired", self.call(path)["indexState"])
        self.assertFalse(self.preview()["hits"])


if __name__ == "__main__":
    unittest.main()
