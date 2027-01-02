"""Integration regression for an isolated GroundedRun API with a local chat model."""
import json
import os
import secrets
import time
import unittest
import uuid
from http.cookiejar import CookieJar
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPCookieProcessor, Request, build_opener


class Client:
    def __init__(self, base):
        self.base = base.rstrip("/")
        self.http = build_opener(HTTPCookieProcessor(CookieJar()))

    def call(self, path, *, library=None, method="GET", data=None, content_type=None, status=200):
        if library:
            path += ("&" if "?" in path else "?") + urlencode({"libraryId": library})
        headers = {"X-GroundedRun": "1"}
        if isinstance(data, dict):
            data = json.dumps(data).encode()
            content_type = "application/json"
        if content_type:
            headers["Content-Type"] = content_type
        request = Request(self.base + path, data=data, headers=headers, method=method)
        try:
            response = self.http.open(request, timeout=240)
        except HTTPError as error:
            response = error
        with response:
            payload = response.read()
            if response.status != status:
                raise AssertionError(f"{method} {path}: expected {status}, received {response.status}")
            if payload and "json" in response.headers.get("Content-Type", ""):
                return json.loads(payload)
            return payload

    def sign_in(self, user, password, register=False):
        credentials = {"userName": user, "password": password}
        if register:
            self.call("/auth/register", method="POST", data=credentials, status=201)
        self.call("/auth/login", method="POST", data=credentials)

    def upload(self, library, text, status):
        boundary = uuid.uuid4().hex
        data = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="policy.md"'
                f'\r\nContent-Type: text/markdown\r\n\r\n{text}\r\n--{boundary}--\r\n').encode()
        return self.call("/knowledge/documents?createOnly=true", method="POST", library=library,
                         data=data, content_type=f"multipart/form-data; boundary={boundary}", status=status)

    def ask(self, library, thread, **options):
        payload = self.call(f"/chat/threads/{thread}/runs", method="POST", library=library,
                            data={"question": "杭州出差住宿费上限是多少？", **options}).decode()
        event = payload.strip().split("\n\n")[-1]
        if not event.startswith("event:done\n"):
            raise AssertionError(f"Unexpected final SSE event: {event.splitlines()[0]}")
        return json.loads(event.split("data:", 1)[1])


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_API"), "requires an isolated API and database")
class LibraryAccessTest(unittest.TestCase):
    def test_withdrawal_and_revocation(self):
        base = os.environ["GROUNDEDRUN_TEST_API"]
        owner, reader, editor = (Client(base) for _ in range(3))
        owner.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        suffix = uuid.uuid4().hex[:12]
        library = owner.call("/libraries", method="POST", data={"name": "访问验证-" + suffix}, status=201)["id"]
        other = owner.call("/libraries", method="POST", data={"name": "隔离验证-" + suffix}, status=201)["id"]
        # A missing selection must not read the default library, even for its administrator.
        for endpoint in ("/knowledge/documents", "/chat/threads"):
            owner.call(endpoint, status=400)
            self.assertEqual([], owner.call(endpoint, library=library))
        for client, role in [(reader, "READER"), (editor, "EDITOR")]:
            name = role.lower() + suffix
            client.sign_in(name, secrets.token_urlsafe(24), register=True)
            client.call("/knowledge/documents", library=library, status=403)
            owner.call(f"/libraries/{library}/members", method="PUT", data={"username": name, "role": role}, status=204)

        original = "# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 450 元。"
        reader.upload(library, original, 403)
        doc = editor.upload(library, original, 201)
        owner.upload(other, original.replace("450", "760"), 201)
        path = f"/knowledge/documents/{doc['documentId']}"
        version = f"{path}/versions/{doc['versionId']}"
        query = {"question": "杭州出差住宿费上限"}
        for _ in range(90):
            hits = reader.call("/knowledge/search", method="POST", library=library, data=query)
            if hits:
                break
            time.sleep(1)
        self.assertEqual({doc["versionId"]}, {hit["source"]["versionId"] for hit in hits})
        owner.call(version + "/original", library=other, status=404)
        thread = str(uuid.uuid4())
        answer = reader.ask(library, thread)
        self.assertEqual(answer["citations"][0]["source"]["versionId"], doc["versionId"])
        run = "/chat/runs/" + answer["runId"]
        initial = reader.call(run, library=library)
        self.assertIsNone(initial.get("rewrite"))
        step = initial["searches"][0]
        self.assertEqual(step["trace"]["mode"], "hybrid")
        ranking = step["hits"][0]["ranking"]
        self.assertAlmostEqual(ranking["rrfScore"], 2 / 61)
        self.assertEqual(answer["citations"][0]["ranking"], ranking)
        followup = reader.ask(library, thread, question="那住宿费呢？", rewrite=True, rerank=True)
        rewritten = "/chat/runs/" + followup["runId"]
        detail = reader.call(rewritten, library=library)
        plan = detail["rewrite"]
        self.assertEqual(1, plan["contextTurns"])
        self.assertEqual("那住宿费呢？", plan["queries"][-1])
        self.assertIn(plan["status"], ("applied", "unchanged", "invalid", "unavailable"))
        self.assertGreaterEqual(plan["ms"], 0)
        steps = detail["searches"]
        self.assertEqual(plan["queries"], [s["query"] for s in steps][:len(plan["queries"])])
        self.assertLessEqual(len(steps), len(plan["queries"]) + 1)
        self.assertEqual({doc["versionId"]}, {hit["source"]["versionId"] for s in steps for hit in s["hits"]})
        self.assertEqual({"rerank"}, {s["trace"]["mode"] for s in steps})
        self.assertLessEqual(len({h["number"] for s in steps for h in s["hits"] if h["number"]}), 1)
        editor.call(rewritten, library=library, status=404)
        owner.call(rewritten, library=other, status=404)
        editor.call(run, library=library, status=404)
        editor.call(path + "/withdraw", library=library, method="POST", status=403)
        owner.call(path + "/withdraw", library=library, method="POST", status=204)
        for mode in ("vector", "bm25", "hybrid", "rerank"):
            self.assertEqual([], reader.call("/knowledge/search", library=library, method="POST",
                                              data={**query, "mode": mode}))
        after = reader.ask(library, thread, question="还能报多少？", rewrite=True)
        self.assertEqual("insufficient", after["status"])
        hidden = reader.call("/chat/runs/" + after["runId"], library=library)
        self.assertEqual(0, hidden["rewrite"]["contextTurns"])
        self.assertFalse(any(step["hits"] for step in hidden["searches"]))
        self.assertEqual(original.encode(), reader.call(version + "/original", library=library))
        self.assertEqual(answer["citations"], reader.call(run, library=library)["run"]["citations"])
        owner.call(f"/libraries/{library}/members/reader{suffix}", method="DELETE", status=204)
        for link in (version, version + "/original", run, rewritten, "/chat/threads/" + thread):
            reader.call(link, library=library, status=403)
        for mode in ("vector", "bm25", "hybrid", "rerank"):
            reader.call("/knowledge/search", library=library, method="POST",
                        data={**query, "mode": mode}, status=403)
        reader.call(f"/chat/threads/{thread}/runs", library=library, method="POST", data=query, status=403)


if __name__ == "__main__":
    unittest.main()
