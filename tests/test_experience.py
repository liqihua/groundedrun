"""Private experience lifecycles and feedback extraction on an isolated GroundedRun API."""

import os
import secrets
import unittest
import uuid
from urllib.parse import urlencode

from test_library_access import Client

ROOT = "/chat/experiences"
CONTENT = {
    "name": "差旅费提问",
    "category": "rewrite",
    "scenario": "口语化提问酒店费用",
    "guidance": "保留目的地，将酒店价格改写为住宿费标准后检索。",
}


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires a disposable API")
class ExperienceTest(unittest.TestCase):
    def setUp(self):
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.library = self.new_library()

    def new_library(self):
        return self.api.call(
            "/libraries", method="POST", status=201, data={"name": "经验-" + uuid.uuid4().hex[:12]}
        )["id"]

    def call(self, path="", **options):
        return self.api.call(ROOT + path, library=self.library, **options)

    def add(self, content=CONTENT, ref=None, status=201):
        return self.call(method="POST", status=status, data={"content": content, "source": ref})

    def feedback(self, rid, data):
        self.api.call(
            "/chat/runs/" + rid + "/feedback", library=self.library, method="PUT", data=data
        )

    def test_review_lifecycle_stale_writes_and_restore(self):
        self.add({**CONTENT, "name": " "}, status=400)
        self.add({**CONTENT, "category": "invalid"}, status=400)
        self.call("?page=0", status=400)
        item = self.add()
        path = "/" + item["id"]
        self.assertIsNone(item["source"])
        self.assertEqual(("pending", 1), (item["current"]["state"], item["current"]["version"]))
        self.assertEqual(
            1,
            self.call("?" + urlencode({"q": "酒店", "category": "rewrite", "state": "pending"}))[
                "total"
            ],
        )
        self.assertEqual(0, self.call("?category=retrieval")["total"])

        def review(action, v, status=200, **options):
            return self.call(
                path + "/review",
                method="POST",
                data={"action": action, "version": v, **options},
                status=status,
            )

        review("submit", 1, 409)
        review("approve", 1, note="已核对")
        review("approve", 2, 409)
        edit = {"content": {**CONTENT, "name": "新版"}, "version": 2}
        self.assertEqual("pending", self.call(path, method="PUT", data=edit)["current"]["state"])
        self.call(path, method="PUT", data=edit, status=409)
        review("approve", 2, 409)
        review("restore", 3, 400, restoreVersion=99)
        restored = review("restore", 3, restoreVersion=2)
        self.assertEqual(CONTENT, restored["current"]["content"])
        self.assertEqual("pending", restored["current"]["state"])
        review("approve", 4)
        review("disable", 5)
        review("approve", 6, 409)
        self.assertEqual("pending", review("submit", 6)["current"]["state"])
        history = self.call(path + "/history")
        self.assertEqual(list(range(7, 0, -1)), [h["version"] for h in history])
        self.assertEqual("新版", history[4]["content"]["name"])
        self.assertEqual("已核对", history[5]["note"])
        self.assertTrue(all(h["actor"] == "admin" for h in history))
        self.call(path + "?version=1", method="DELETE", status=409)
        self.call(path + "?version=7", method="DELETE", status=204)
        self.call(path, status=404)
        self.call(path + "/history", status=404)
        self.assertEqual(0, self.call()["total"])

    def test_feedback_extraction_and_membership(self):
        answer = self.api.ask(self.library, str(uuid.uuid4()))
        rid = answer["runId"]
        path = "/sources?runId=" + rid
        self.assertEqual(0, self.call(path)["total"])
        self.feedback(rid, {"rating": "unhelpful", "reason": "incorrect"})
        self.assertEqual(0, self.call(path)["total"])
        self.feedback(rid, {"rating": "unhelpful", "reason": "missed", "correction": "核对目的地"})
        old = self.call(path)["items"][0]["ref"]
        self.assertEqual("correction", old["kind"])
        self.feedback(
            rid, {"rating": "unhelpful", "reason": "missed", "correction": "使用住宿费标准"}
        )
        self.add(ref=old, status=409)
        ref = self.call(path)["items"][0]["ref"]
        self.add(ref={**ref, "kind": "evaluation"}, status=404)
        self.add(ref={**ref, "runId": str(uuid.uuid4())}, status=404)
        entry = self.add(ref=ref)
        self.assertEqual("使用住宿费标准", entry["source"]["correction"])
        self.assertEqual(0, self.call(path)["total"])
        self.add(ref=ref, status=409)
        self.call("/extract", method="POST", data=ref, status=409)
        self.feedback(rid, {"rating": "helpful"})
        self.assertEqual(1, self.call("/sources?kind=helpful")["total"])
        key = "/" + entry["id"]
        self.assertEqual(entry, self.call(key))
        other = self.new_library()
        reader = Client(os.environ["GROUNDEDRUN_TEST_API"])
        name = "exp" + uuid.uuid4().hex[:10]
        reader.sign_in(name, secrets.token_urlsafe(24), register=True)
        members = f"/libraries/{self.library}/members"
        self.api.call(members, method="PUT", data={"username": name, "role": "READER"}, status=204)
        positive = self.call(path)["items"][0]["ref"]
        for client, library in [(self.api, other), (reader, self.library)]:
            for suffix in ("", "/sources"):
                self.assertEqual(0, client.call(ROOT + suffix, library=library)["total"])
            for suffix in (key, key + "/history"):
                client.call(ROOT + suffix, library=library, status=404)
            client.call(
                ROOT + "/extract", library=library, method="POST", data=positive, status=404
            )
            client.call(
                ROOT + key + "/review",
                library=library,
                method="POST",
                data={"version": 1, "action": "approve"},
                status=404,
            )
            client.call(ROOT + key + "?version=1", library=library, method="DELETE", status=404)
        private = reader.call(
            ROOT, library=self.library, method="POST", data={"content": CONTENT}, status=201
        )
        self.call("/" + private["id"], status=404)
        self.api.call(members + "/" + name, method="DELETE", status=204)
        for suffix in ("", "/sources", "/" + private["id"] + "/history"):
            reader.call(ROOT + suffix, library=self.library, status=403)

    def test_model_draft_is_isolated_from_chat(self):
        answer = self.api.ask(self.library, str(uuid.uuid4()))
        self.feedback(answer["runId"], {"rating": "helpful"})
        ref = self.call("/sources")["items"][0]["ref"]
        self.assertEqual("helpful", ref["kind"])
        before = self.api.call("/chat/quality/dashboard", library=self.library)
        draft = self.call("/extract", method="POST", data=ref, status=201)
        self.assertEqual("pending", draft["current"]["state"])
        self.assertTrue(draft["model"])
        self.assertTrue(draft["current"]["content"]["guidance"])
        self.assertEqual(answer["runId"], draft["source"]["ref"]["runId"])
        self.assertEqual(before, self.api.call("/chat/quality/dashboard", library=self.library))
        self.assertEqual(1, self.api.call("/chat/runs", library=self.library)["total"])
        self.assertEqual([], self.call("/sources")["items"])
        self.call("/" + draft["id"] + "?version=1", method="DELETE", status=204)
        self.assertEqual(1, self.call("/sources")["total"])


if __name__ == "__main__":
    unittest.main()
