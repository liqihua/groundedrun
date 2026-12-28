"""Run against an isolated API with GROUNDEDRUN_OLLAMA_URL=http://127.0.0.1:18174
and the legacy ReactAgent settings from README 14.4 (executor and compaction disabled,
both token limits zero). Some replies intentionally have no provider usage.
"""

import json
import os
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from test_agent_stream import stream
from test_document_locations import upload, wait_version
from test_library_access import Client
from test_evaluation import DASH, JOBS, SETS, wait_job
from test_experience import CONTENT, ROOT as EXPERIENCES
from test_experience_recall import HOTEL, QUESTION, wait_index


class OllamaStub(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def read_request(self):
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            return self.rfile.read(int(self.headers["Content-Length"]))
        # Spring's streaming HTTP client may omit Content-Length.
        body = bytearray()
        while True:
            size = int(self.rfile.readline().split(b";", 1)[0], 16)
            if size == 0:
                self.rfile.readline()
                return body
            body.extend(self.rfile.read(size))
            self.rfile.read(2)

    def do_POST(self):
        if self.path != "/api/chat":
            self.send_error(404)
            return
        self.server.requests.append(json.loads(self.read_request()))
        if not self.server.replies:
            self.send_error(400, "unexpected model call")
            return
        stream, content, *usage = self.server.replies.pop(0)
        if callable(content):
            content = content()
        if isinstance(content, int):
            self.send_error(content, "private-model-diagnostic")
            return
        if content is None:
            time.sleep(14)
            return
        response = {
            "created_at": "2026-01-01T00:00:00Z",
            "model": "qwen3:1.7b",
            "message": {"role": "assistant", "content": content},
            "done": not stream,
        }
        if isinstance(content, dict):
            response["message"] = content
        if not stream and usage:
            response.update(prompt_eval_count=usage[0][0], eval_count=usage[0][1])
        data = json.dumps(response) + "\n"
        if stream:
            response.update(
                message={"role": "assistant", "content": ""}, done=True, done_reason="stop"
            )
            if usage:
                prompt, completion = usage[0]
                response.update(prompt_eval_count=prompt, eval_count=completion)
            data += json.dumps(response) + "\n"
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson" if stream else "application/json")
        self.send_header("Content-Length", str(len(data.encode())))
        try:
            self.end_headers()
            self.wfile.write(data.encode())
        except (BrokenPipeError, ConnectionResetError):
            # Cancellation closes the client connection before a delayed model reply.
            self.close_connection = True


class RewriteChecks(unittest.TestCase):
    def setUp(self):
        self.server = ThreadingHTTPServer(("127.0.0.1", 18174), OllamaStub)
        self.server.requests = []
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.api = Client(os.environ["GROUNDEDRUN_TEST_API"])
        self.api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
        self.lib = self.api.call(
            "/libraries",
            method="POST",
            data={"name": "改写回退-" + uuid.uuid4().hex[:12]},
            status=201,
        )["id"]

    def ask(self, question, proposal, answer=None):
        if isinstance(proposal, list):
            proposal = json.dumps({"queries": proposal})
        self.server.replies = [(True, proposal)]
        if answer:
            self.server.replies.extend([(False, '{"ids":[1],"supported":true}'), (True, answer)])
        result = self.api.ask(self.lib, str(uuid.uuid4()), question=question, rewrite=True)
        self.assertEqual([], self.server.replies, "Check the API's GROUNDEDRUN_OLLAMA_URL")
        detail = self.api.call("/chat/runs/" + result["runId"], library=self.lib)
        self.assertEqual(detail["rewrite"]["queries"], [s["query"] for s in detail["searches"]])
        rewrite = next(s for s in detail["spans"] if s["stage"] == "rewrite")
        expected = "fallback" if detail["rewrite"]["status"] in ("invalid", "unavailable") else "ok"
        self.assertEqual(expected, rewrite["status"])
        return result, detail["rewrite"]

    def test_validation_and_timeout(self):
        question = "AX-410B 在 2026 年如何报修？"
        good = "2026 年 AX-410B 保修流程"
        for proposal in (
            "not JSON",
            [],
            ["  "],
            [good] * 4,
            [good.replace("410B", "410D")],
            [good.replace("2026", "2025")],
            ["AX-410B 保修流程"],
            [good + "额外补贴410元"],
        ):
            with self.subTest(proposal=proposal):
                result, plan = self.ask(question, proposal)
                self.assertEqual("invalid", plan["status"])
                self.assertEqual([question], plan["queries"])
                self.assertEqual("insufficient", result["status"])
        _, plan = self.ask(question, [good, good + "？", question])
        self.assertEqual("applied", plan["status"])
        self.assertEqual([good, question], plan["queries"])
        _, plan = self.ask(question, [question])
        self.assertEqual("unchanged", plan["status"])
        _, plan = self.ask(question, None)
        self.assertEqual("unavailable", plan["status"])
        self.assertEqual([question], plan["queries"])
        self.assertGreaterEqual(plan["ms"], 11500)

    def test_experience_only_reaches_rewriter(self):
        def post(path, data, status):
            return self.api.call(path, library=self.lib, method="POST", data=data, status=status)

        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        marker = "EXPERIENCE_PRIVATE_MARKER"
        content = {**HOTEL, "guidance": HOTEL["guidance"] + marker}
        item = post(EXPERIENCES, {"content": content}, 201)
        path = EXPERIENCES + "/" + item["id"]
        post(path + "/review", {"action": "approve", "version": 1}, 200)
        wait_index(self.api, self.lib, path)
        term = "杭州出差住宿费上限"
        for query, status, review in [
            (term, "applied", '{"ids":[1],"supported":true}'),
            (term + " 999 元", "invalid", '{"answer":"450","ids":[1],"verdict":"原文直接支持"}'),
        ]:
            self.server.requests.clear()
            self.server.replies = [
                (True, json.dumps({"queries": [query]})),
                (False, review),
                (True, "住宿费上限为 450 元 [1]。"),
            ]
            run = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION, experience=True)
            trace = self.api.call("/chat/runs/" + run["runId"], library=self.lib)
            self.assertEqual(status, trace["rewrite"]["status"])
            self.assertEqual(
                [term, QUESTION] if status == "applied" else [QUESTION],
                [s["query"] for s in trace["searches"]],
            )
            self.assertEqual("completed", run["status"])
            self.assertEqual(doc["versionId"], run["citations"][0]["source"]["versionId"])
            self.assertEqual(3, len(self.server.requests))
            self.assertIn(marker, json.dumps(self.server.requests[0]))
            self.assertNotIn(marker, json.dumps(self.server.requests[1:]))
            self.assertNotIn(marker, json.dumps(run))

    def test_follow_up_rejects_drift_and_conflicting_evidence(self):
        doc = self.api.upload(
            self.lib,
            "# 出差报销\n成都住宿费为 320 元。\n重庆住宿费为 390 元。\n杭州住宿费为 450 元。",
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        item = self.api.call(
            EXPERIENCES, method="POST", library=self.lib, data={"content": HOTEL}, status=201
        )
        path = EXPERIENCES + "/" + item["id"]
        self.api.call(
            path + "/review", library=self.lib, method="POST", data={"action": "approve", "version": 1}
        )
        wait_index(self.api, self.lib, path)
        good = '{"verdict":"原文直接支持","ids":[1]}'
        term = "成都出差住宿费标准"
        for proposal, review, claim, expected in [
            (term, good, "320", "completed"),
            (term, '{"verdict":"资料不足","ids":[1]}', "320", "insufficient"),
            (term, '{"verdict":"原文直接支持","supported":false,"ids":[1]}', "320", "insufficient"),
            (term, '{"verdict":"原文直接支持","ids":[1,2]}', "390", "insufficient"),
            (term, '{"verdict":"原文直接支持","ids":[9]}', "320", "insufficient"),
            ("重庆住宿费标准", good, "390", "insufficient"),
            ("重庆住宿费标准", good, "320", "completed"),
        ]:
            with self.subTest(proposal=proposal, review=review, claim=claim):
                thread = str(uuid.uuid4())
                self.server.requests.clear()
                self.server.replies = [
                    (False, '{"answer":"450","verdict":"原文直接支持","ids":[3]}'),
                    (True, "PREVIOUS_ANSWER 450 元 [1]。"),
                    (True, json.dumps({"queries": [proposal]})),
                    (False, review),
                    (True, f"住宿费为 {claim} 元 [1]。"),
                ]
                previous = self.api.ask(self.lib, thread, question=QUESTION)
                self.assertEqual("completed", previous["status"])
                # Explicit rewrite still exercises the model path on a resolved follow-up.
                answer = self.api.ask(self.lib, thread, question="那成都呢？", experience=True, rewrite=True)
                detail = self.api.call("/chat/runs/" + answer["runId"], library=self.lib)
                self.assertEqual([], self.server.replies)
                self.assertEqual(expected, answer["status"])
                self.assertEqual(expected == "completed", bool(answer["citations"]))
                self.assertNotIn("PREVIOUS_ANSWER", json.dumps(self.server.requests[2:]))
                reviewer = self.server.requests[3]["messages"][-1]["content"]
                self.assertIn("成都出差住宿费能报销多少钱？", reviewer)
                self.assertNotIn(QUESTION, reviewer)
                self.assertNotIn(proposal, reviewer)
                self.assertNotIn("1. #", reviewer)
                if proposal != term:
                    self.assertEqual("invalid", detail["rewrite"]["status"])
                    self.assertNotIn(proposal, [s["query"] for s in detail["searches"]])

    def test_follow_up_heading_gives_context_but_cannot_override_the_sentence(self):
        doc = self.api.upload(
            self.lib,
            "# 成都住宿\n每人每晚上限为 320 元。\n成都市内交通费为每天 80 元。",
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for selected, claim, expected in [(1, "320", "completed"), (2, "80", "insufficient")]:
            with self.subTest(selected=selected):
                thread = str(uuid.uuid4())
                self.server.replies = [
                    (False, '{"verdict":"资料不足","ids":[]}'),
                    (True, "资料不足"),
                    (True, json.dumps({"queries": ["成都住宿费报销上限"]})),
                    (False, json.dumps({"verdict": "原文直接支持", "ids": [selected]})),
                    (True, f"每晚可报销 {claim} 元 [1]。"),
                ]
                self.api.ask(self.lib, thread, question=QUESTION)
                result = self.api.ask(self.lib, thread, question="那成都呢？", rewrite=True)
                self.assertEqual([], self.server.replies)
                self.assertEqual(expected, result["status"])
                if selected == 1:
                    (ref,) = result["citations"]
                    self.assertEqual("成都住宿", ref["source"]["heading"])
                    self.assertEqual("每人每晚上限为 320 元。", ref["excerpt"])
                else:
                    self.assertFalse(result["citations"])

    def test_multi_subject_claims_require_their_own_citations(self):
        doc = self.api.upload(
            self.lib,
            "# 青岚\n型号 AX-410B 采用 65W 电源。\n\n# 青峰\n型号 AX-410D 采用 90W 电源。",
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for claim, status in [
            ("AX-410B 为 65W [1]。AX-410D 为 90W [2]。", "completed"),
            ("AX-410B 为 90W [2]。AX-410D 为 65W [1]。", "insufficient"),
            ("AX-410B 为 90W，AX-410D 为 65W [1][2]。", "insufficient"),
            ("AX-410D 为 90W [2]。", "insufficient"),
        ]:
            with self.subTest(claim=claim):
                self.server.replies = [
                    (False, '{"verdict":"原文直接支持","ids":[1,2]}'),
                    (True, claim),
                ]
                result = self.api.ask(
                    self.lib, str(uuid.uuid4()), question="AX-410B 和 AX-410D 的电源分别多少瓦？"
                )
                self.assertEqual([], self.server.replies)
                self.assertEqual(status, result["status"])
                self.assertEqual(2 if status == "completed" else 0, len(result["citations"]))

    def test_failed_stage_does_not_leak_provider_error(self):
        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        self.server.replies = [(False, 400)]
        response = self.api.call(
            "/chat/threads/" + str(uuid.uuid4()) + "/runs",
            library=self.lib,
            method="POST",
            data={"question": "杭州出差住宿费上限是多少？"},
        ).decode()
        event = response.strip().split("\n\n")[-1]
        self.assertTrue(event.startswith("event:failed"))
        rid = json.loads(event.split("data:", 1)[1])["runId"]
        path = "/chat/runs/" + rid
        detail = self.api.call(path, library=self.lib)
        self.assertEqual("failed", detail["run"]["status"])
        self.assertNotIn("private-model-diagnostic", json.dumps(detail))
        dash = self.api.call(DASH, library=self.lib)
        self.assertEqual([{"name": "review", "count": 1}], dash["failures"])
        self.assertIn(("review", "failed"), [(s["stage"], s["status"]) for s in detail["spans"]])
        self.api.call(
            path + "/feedback",
            library=self.lib,
            method="PUT",
            data={"rating": "helpful"},
            status=409,
        )

    def test_evaluation_scoring_excludes_errors_and_fallback(self):
        def post(path, data, status):
            return self.api.call(path, library=self.lib, method="POST", data=data, status=status)

        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        question = "杭州出差住宿费上限是多少？"
        chunk = post("/knowledge/search", {"question": question}, 200)[0]["chunkId"]
        dataset = post(SETS, {"name": "分数校验"}, 201)["id"]
        for expected in ["450元", "50 元", "PRIVATE_ANSWER"]:
            post(
                f"{SETS}/{dataset}/cases",
                {"question": question, "expectedAnswer": expected, "expectedChunkIds": [chunk]},
                204,
            )
        answer = (True, "住宿费上限为 450 元 [1]。")
        good = [(False, '{"answer":"450","ids":[1],"verdict":"原文直接支持"}'), answer]
        fallback = [(True, "invalid JSON"), (False, '{"ids":[1],"supported":true}'), answer]
        self.server.replies = [*good, *fallback, *good, *fallback, (False, 400), *fallback]
        job = post(JOBS, {"datasetId": dataset, "strategies": ["hybrid", "rewrite"]}, 202)
        report = wait_job(self.api, self.lib, JOBS + "/" + job["id"])
        self.assertEqual([], self.server.replies)
        self.assertGreater(len(self.server.requests), 6)
        self.assertNotIn("PRIVATE_ANSWER", json.dumps(self.server.requests))
        self.assertNotIn("private-model-diagnostic", json.dumps(report))
        self.assertEqual(
            [None, "rewrite", "generation", "rewrite", "execution", "rewrite"],
            [(r["score"]["diagnosis"] or {}).get("stage") for r in report["results"]],
        )
        standard, rewritten = report["summaries"]
        self.assertEqual(2, standard["measured"])
        self.assertEqual(1, standard["failed"])
        self.assertEqual(0.5, standard["passRate"])
        self.assertEqual(1, standard["citationPrecision"])
        self.assertEqual(1, standard["recall"])
        self.assertEqual(0, rewritten["measured"])
        self.assertEqual(3, rewritten["fallback"])
        self.assertIsNone(rewritten["passRate"])
        # An apparently better score against a failed/fallback run cannot justify an experience.
        self.assertEqual(0, self.api.call(EXPERIENCES + "/sources", library=self.lib)["total"])
        self.assertEqual(0, self.api.call(DASH, library=self.lib)["totals"]["total"])

    def test_diagnosis_separates_retrieval_review_citation_and_unknown(self):
        def post(path, data, status):
            return self.api.call(path, library=self.lib, method="POST", data=data, status=status)

        doc = self.api.upload(self.lib, "# 住宿\n杭州出差住宿上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        question = "杭州出差住宿上限是多少？"
        chunk = post("/knowledge/search", {"question": question}, 200)[0]["chunkId"]
        dataset = post(SETS, {"name": "分阶段核验"}, 201)["id"]
        sample = {"question": question, "expectedChunkIds": [chunk]}
        for case in [
            {**sample, "question": "ZZ-999 如何维护？"},
            sample,
            sample,
            {"question": question, "expectedAnswer": "不发给模型的参考答案"},
        ]:
            post(f"{SETS}/{dataset}/cases", case, 204)
        rejected = [(False, '{"verdict":"资料不足","ids":[]}'), (True, "资料不足")]
        self.server.replies = [
            *rejected,
            (False, '{"answer":"450","verdict":"原文直接支持","ids":[1]}'),
            (True, "每晚 450 元 [9]"),
            *rejected,
        ]
        job = post(JOBS, {"datasetId": dataset, "strategies": ["hybrid"]}, 202)
        report = wait_job(self.api, self.lib, JOBS + "/" + job["id"])
        self.assertEqual([], self.server.replies)
        self.assertEqual(
            ["retrieval", "review", "citation", "manual"],
            [r["score"]["diagnosis"]["stage"] for r in report["results"]],
        )
        self.assertNotIn(
            "不发给模型的参考答案", json.dumps(self.server.requests, ensure_ascii=False)
        )

    def test_experience_pairs_exclude_failures_and_fallback_together(self):
        def post(path, data, status):
            return self.api.call(path, library=self.lib, method="POST", data=data, status=status)

        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        item = post(EXPERIENCES, {"content": HOTEL}, 201)
        path = EXPERIENCES + "/" + item["id"]
        post(path + "/review", {"action": "approve", "version": 1}, 200)
        wait_index(self.api, self.lib, path)
        dataset = post(SETS, {"name": "同题多版独立计分"}, 201)["id"]
        chunk = post("/knowledge/search", {"question": QUESTION}, 200)[0]["chunkId"]
        for expected in ["450 元", "450 元", "HIDDEN_LABEL", "450 元"]:
            post(
                f"{SETS}/{dataset}/cases",
                {"question": QUESTION, "expectedAnswer": expected, "expectedChunkIds": [chunk]},
                204,
            )
        answer = (True, "住宿费上限为 450 元 [1]。")
        miss = (True, "资料不足")
        off = (False, '{"answer":"450","ids":[1],"verdict":"原文直接支持"}')
        on = [(True, '{"queries":["杭州出差住宿费上限"]}'), (False, '{"ids":[1],"supported":true}')]
        # One improvement, one regression, one assisted fallback and one baseline error.
        # Adjacent cases deliberately reverse which arm goes first.
        self.server.replies = [
            off, miss, *on, answer,
            *on, miss, off, answer,
            off, answer, (True, "invalid"), off, answer,
            *on, answer, (False, 400),
        ]
        job = post(
            JOBS, {"datasetId": dataset, "strategies": ["hybrid"], "compareExperience": True}, 202
        )
        report = wait_job(self.api, self.lib, JOBS + "/" + job["id"])
        self.assertEqual([], self.server.replies)
        self.assertNotIn("HIDDEN_LABEL", json.dumps(self.server.requests))
        self.assertEqual(8, len(report["results"]))
        stats, = report["comparisons"]
        self.assertEqual(2, stats["measured"])
        self.assertEqual(1, stats["improved"])
        self.assertEqual(1, stats["regressed"])
        self.assertEqual(1, stats["failed"])
        self.assertEqual(1, stats["fallback"])
        self.assertEqual(2, stats["hits"])
        self.assertEqual(0, stats["tokenPairs"])
        for key in ("baseline", "assisted"):
            self.assertIsNone(stats[key]["averageTokens"])
            self.assertEqual(0.5, stats[key]["metrics"]["passRate"])
            self.assertEqual(0.5, stats[key]["answerMatchRate"])
            self.assertEqual(1, stats[key]["hitRate"])
            self.assertEqual(1, stats[key]["metrics"]["citationPrecision"])
            self.assertEqual(0.5, stats[key]["citationMatchRate"])
        self.assertEqual(0, self.api.call(path, library=self.lib)["useCount"])

    def test_strategy_experience_and_invalid_model_output(self):
        def post(path, data, status):
            return self.api.call(path, library=self.lib, method="POST", data=data, status=status)

        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        question = "杭州出差住宿费上限是多少？"
        dataset = post(SETS, {"name": "对照样例"}, 201)["id"]
        post(f"{SETS}/{dataset}/cases",
             {"question": question, "expectedAnswer": "450 元"}, 204)
        self.server.replies = [
            (False, '{"answer":"450","ids":[1],"verdict":"原文直接支持"}'),
            (True, "住宿费上限为 450 元 [1]。"),
            (True, json.dumps({"queries": [question]})),
            (False, '{"ids":[],"supported":false}'),
            (True, "资料不足"),
        ]
        job = post(JOBS, {"datasetId": dataset, "strategies": ["hybrid", "rewrite"]}, 202)
        results = wait_job(self.api, self.lib, JOBS + "/" + job["id"])["results"]
        self.assertEqual([True, False], [r["score"]["passed"] for r in results])
        sources = self.api.call(EXPERIENCES + "/sources?kind=evaluation", library=self.lib)
        self.assertEqual(1, sources["total"])
        pair = sources["items"][0]
        ref = pair["ref"]
        self.assertEqual(results[0]["runId"], ref["runId"])
        self.assertEqual(results[1]["runId"], ref["comparedId"])
        self.assertEqual(("hybrid", "rewrite"), (pair["strategy"], pair["comparedStrategy"]))
        extract = EXPERIENCES + "/extract"
        post(extract, {**ref, "comparedId": str(uuid.uuid4())}, 409)
        for reply, status in [
            ("invalid JSON", 422),
            (json.dumps({**CONTENT, "state": "enabled"}), 422),
            (json.dumps({**CONTENT, "guidance": "住宿费固定为 450 元"}), 422),
            (400, 503),
        ]:
            self.server.replies = [(True, reply)]
            error = post(extract, ref, status)
            self.assertNotIn("private-model-diagnostic", str(error))
            self.assertEqual(0, self.api.call(EXPERIENCES, library=self.lib)["total"])
        self.server.replies = [(True, json.dumps(CONTENT))]
        saved = post(extract, ref, 201)
        self.assertEqual("pending", saved["current"]["state"])
        self.assertEqual(CONTENT, saved["current"]["content"])
        self.assertEqual(ref, saved["source"]["ref"])
        self.assertNotIn("450", self.server.requests[-1]["messages"][-1]["content"])
        self.assertEqual(0, self.api.call(EXPERIENCES + "/sources", library=self.lib)["total"])

    def test_quote_must_be_in_the_right_sentence_and_not_just_a_heading(self):
        sentence = "杭州出差住宿费上限为每人每晚 450 元。"
        doc = self.api.upload(self.lib, "# 差旅政策\n" + sentence + "\n北京住宿费为 600 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        accepted = {"answer": "450元", "verdict": "原文直接支持", "ids": [1]}
        for change in [
            {},
            {"answer": "【差旅政策】" + sentence},
            {"answer": "1. 【差旅政策】" + sentence},
            {"answer": "【其他政策】" + sentence},
            {"answer": "2. 【差旅政策】" + sentence},
            {"answer": "【差旅政策】"},
            {"answer": "50元"},  # substring of 450
            {"answer": "4500元"},
            {"answer": "差旅政策"},  # heading
            {"answer": "600 元", "ids": [2]},  # wrong city
            {"answer": "600 元"},  # correct city but taken from a different sentence
            {"answer": ""},
            {"ids": [1, 2]},
            {"ids": [42]},
            {"supported": False},
            {"verdict": "资料不足"},
        ]:
            with self.subTest(change=change):
                self.server.requests.clear()
                self.server.replies = [
                    (False, json.dumps({**accepted, **change})),
                    (True, "杭州住宿费上限为 450 元 [1]。"),
                ]
                result = self.api.ask(self.lib, str(uuid.uuid4()))
                self.assertEqual([], self.server.replies)
                review, generation = self.server.requests
                self.assertNotIn("# 差旅政策", review["messages"][-1]["content"])
                self.assertIn("answer", review["format"]["required"])
                self.assertFalse(review.get("think"))
                self.assertEqual(192, review["options"]["num_predict"])
                if not change or change.get("answer") in (
                    "【差旅政策】" + sentence,
                    "1. 【差旅政策】" + sentence,
                ):
                    self.assertEqual("completed", result["status"])
                    self.assertEqual(sentence, result["citations"][0]["excerpt"])
                    self.assertIn(sentence, generation["messages"][-1]["content"])
                else:
                    self.assertEqual("insufficient", result["status"])
                    self.assertFalse(result["citations"])
                    self.assertNotIn(sentence, generation["messages"][-1]["content"])

    def test_only_applicable_hints_count_as_usage(self):
        def request(path, **options):
            return self.api.call(path, library=self.lib, **options)

        def approve(content):
            item = request(EXPERIENCES, method="POST", data={"content": content}, status=201)
            path = EXPERIENCES + "/" + item["id"]
            request(path + "/review", method="POST", data={"action": "approve", "version": 1})
            wait_index(self.api, self.lib, path)
            return path

        def preview():
            return request(EXPERIENCES + "/recall", method="POST", data={"question": QUESTION})

        # Keep the same scenario as a relevant hint so the vector search still returns it.
        ignored = approve({**HOTEL, "category": "verification"})
        self.assertEqual("hit", preview()["status"])
        self.server.replies = []
        result = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION, experience=True)
        detail = request("/chat/runs/" + result["runId"])
        self.assertEqual([], self.server.requests)
        self.assertEqual([], detail["experiences"])
        self.assertIsNone(detail["rewrite"])
        step = next(s for s in detail["spans"] if s["stage"] == "experience")
        self.assertEqual("skipped", step["status"])
        self.assertIn("不适用", step["summary"])
        self.assertEqual(0, request(ignored)["useCount"])

        # Two eligible candidates may be previewed. At most one can reach the rewrite model.
        request(ignored + "?version=2", method="DELETE", status=204)
        paths = [
            approve({**HOTEL, "guidance": HOTEL["guidance"] + label})
            for label in ("建议甲", "建议乙")
        ]
        pool = preview()["hits"]
        self.assertEqual(2, len(pool))
        self.server.replies = [(True, json.dumps({"queries": [QUESTION]}))]
        answer = self.api.ask(self.lib, str(uuid.uuid4()), question=QUESTION, experience=True)
        trace = request("/chat/runs/" + answer["runId"])
        self.assertEqual(1, len(self.server.requests))
        (selected,) = trace["experiences"]
        payload = json.loads(self.server.requests[0]["messages"][-1]["content"])
        self.assertEqual([selected["guidance"]], payload["hints"])
        self.assertEqual(1, sum(request(path)["useCount"] for path in paths))

    def test_retention_requires_duration_not_backup_time(self):
        doc = self.api.upload(
            self.lib,
            "# 备份配置\n测试环境每天凌晨四点保存日志快照。",
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        self.server.replies = [
            (False, '{"verdict":"原文直接支持","ids":[1]}'),
            (True, "日志快照保留到凌晨四点 [1]。"),
        ]
        result = self.api.ask(self.lib, str(uuid.uuid4()), question="测试环境的日志快照保留多久？")
        self.assertEqual([], self.server.replies)
        self.assertEqual("insufficient", result["status"])
        self.assertFalse(result["citations"])
        self.assertNotIn("凌晨四点", self.server.requests[-1]["messages"][-1]["content"])

    def test_duration_must_come_from_same_clause_and_preserve_negation(self):
        doc = self.api.upload(
            self.lib,
            "# 服务政策\n未启用的账户可在创建后三十天内注销。\n已启用的账户可在创建后七天内注销。",
            201,
        )
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for answer, index, expected in [
            ("三十天", 1, "completed"),
            ("七天", 2, "insufficient"),
            ("七天", 1, "insufficient"),
            ("创建后", 1, "insufficient"),
        ]:
            with self.subTest(answer=answer, index=index):
                self.server.replies = [
                    (
                        False,
                        json.dumps({"verdict": "原文直接支持", "ids": [index], "answer": answer}),
                    ),
                    (True, f"未启用的账户可在{answer}内注销 [1]。"),
                ]
                result = self.api.ask(
                    self.lib, str(uuid.uuid4()), question="未启用的账户几天内能注销？"
                )
                self.assertEqual([], self.server.replies)
                self.assertEqual(expected, result["status"])

    def test_diagnostic_agent_audits_framework_denials_and_ignores_model_claims(self):
        def call(name, arguments):
            return {
                "role": "assistant",
                "content": "",
                "tool_calls": [{"function": {"name": name, "arguments": arguments}}],
            }

        def diagnose(*messages):
            self.server.replies = [(True, item) for item in messages] + [(True, "臆造的诊断结果")]
            run = self.api.call(
                "/chat/agent/runs", library=self.lib, method="POST", data={"task": "查询文档状态"}
            )
            self.assertNotIn("臆造", run["answer"])
            self.assertFalse(self.server.replies)
            return run

        repeated = call("listDocuments", {"keyword": ""})
        run = diagnose(repeated, repeated, repeated)
        self.assertEqual("partial", run["status"])
        self.assertEqual(["ok", "ok", "limit"], [s["status"] for s in run["steps"]])
        self.assertEqual("no_tool", diagnose()["status"])
        unknown = diagnose(call("withdrawDocument", {"document": "private"}))
        self.assertEqual("failed", unknown["status"])
        self.assertEqual("unavailable", unknown["steps"][0]["status"])
        self.assertNotIn("private", json.dumps(unknown))
        invalid = diagnose(call("listDocuments", {"keyword": "", "username": "other"}))
        self.assertEqual("invalid", invalid["steps"][0]["status"])

        missing = call("getDocumentStatus", {"document": "x"})
        sync = call("getSourceSyncStatus", {"source": ""})
        search = call("searchKnowledge", {"query": "x"})
        self.server.replies = [(True, t) for t in [repeated, repeated, missing, missing, sync, sync, search]]
        limited = self.api.call(
            "/chat/agent/runs", library=self.lib, method="POST", data={"task": "排查文档"}
        )
        self.assertEqual(7, len(limited["steps"]))
        self.assertEqual("limit", limited["steps"][-1]["status"])
        self.assertEqual([], limited["steps"][-1]["items"])

    def test_diagnostic_agent_does_not_return_a_hit_withdrawn_during_generation(self):
        doc = self.api.upload(self.lib, "# 费用标准\n去杭州住宿每晚 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)

        def withdraw():
            self.api.call(
                "/knowledge/documents/" + doc["documentId"] + "/withdraw",
                method="POST", library=self.lib, status=204,
            )
            return "完成"

        search = {
            "role": "assistant",
            "content": "",
            "tool_calls": [{"function": {"name": "searchKnowledge", "arguments": {"query": "杭州住宿"}}}],
        }
        self.server.replies = [(True, search), (True, withdraw)]
        response = self.api.call(
            "/chat/agent/runs", library=self.lib, method="POST", data={"task": "检索住宿费"}, status=404
        )
        self.assertFalse(self.server.replies)
        self.assertIn("450 元", self.server.requests[-1]["messages"][-1]["content"])
        self.assertNotIn("450 元", str(response))

    def test_agent_usage_includes_tool_selection_and_requires_complete_metering(self):
        doc = self.api.upload(self.lib, "差旅规定", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        request = {
            "role": "assistant", "content": "",
            "tool_calls": [{"function": {"name": "listDocuments", "arguments": {"keyword": ""}}}],
        }
        for final, expected in [
            ((True, "完成", (112, 6)), (2, 195, 26)),
            ((True, "完成"), (1, None, None)),
        ]:
            self.server.replies = [(True, request, (83, 20)), final]
            events = list(stream(self.api, self.lib, "查看最近文档"))
            candidates = json.loads(self.server.requests[-1]["messages"][-1]["content"])
            self.assertEqual([{"name": "policy.md", "documentId": doc["documentId"]}], candidates["documents"])
            self.assertFalse(events[-1][1]["steps"][0]["items"][0]["withdrawn"])
            rid = events[0][1]["runId"]
            row = self.api.call("/chat/agent/runs/" + rid, library=self.lib)["run"]
            self.assertEqual(("completed", 2, 1), (row["status"], row["modelCalls"], row["requestedCalls"]))
            self.assertEqual(expected, (row["meteredCalls"], row["inputTokens"], row["outputTokens"]))
            self.assertGreaterEqual(row["durationMs"], 0)

    def test_agent_stream_reports_partial_and_masks_unrecognized_tools(self):
        def pick(name, args):
            return True, {
                "role": "assistant",
                "content": "",
                "tool_calls": [{"function": {"name": name, "arguments": args}}],
            }

        self.server.replies = [
            pick("listDocuments", {"keyword": ""}),
            pick("private_tool_name", {"private_param": "secret-value"}),
            (True, "unused-model-output"),
        ]
        events = list(stream(self.api, self.lib, "查看文档"))
        self.assertEqual("done", events[-1][0])
        report = events[-1][1]
        self.assertEqual("partial", report["status"])
        self.assertEqual(["ok", "unavailable"], [step["status"] for step in report["steps"]])
        self.assertEqual(["listDocuments", "unknown"], [d["tool"] for name, d in events if name == "tool_selected"])
        self.assertEqual(2, sum(name == "tool_finished" for name, _ in events))
        for word in ["private_tool_name", "private_param", "secret-value", "unused-model-output"]:
            self.assertNotIn(word, json.dumps(events))

    def test_agent_stream_sanitizes_provider_failure(self):
        self.server.replies = [(True, 400)]
        events = list(stream(self.api, self.lib, "查询文档列表"))
        self.assertEqual("failed", events[-1][0])
        self.assertNotIn("private-model-diagnostic", json.dumps(events))
        rid = events[0][1]["runId"]
        self.assertEqual("failed", self.api.call("/chat/agent/runs/" + rid, library=self.lib)["run"]["status"])

    def test_stream_stop_is_authorized_and_drops_late_completions(self):
        gate = threading.Event()
        entered = threading.Event()

        def delayed_model():
            entered.set()
            gate.wait(10)
            return "不得返回的内容"

        self.server.replies = [(True, delayed_model)]
        events = stream(self.api, self.lib, "查看文档状态")
        try:
            name, started = next(events)
            self.assertEqual("started", name)
            self.assertTrue(entered.wait(5))
            detail = "/chat/agent/runs/" + started["runId"]
            cancel = detail + "/cancel"
            other = self.api.call("/libraries", method="POST", status=201,
                                  data={"name": "取消-" + uuid.uuid4().hex[:8]})["id"]
            self.api.call(cancel, library=other, method="POST", status=404)
            self.assertEqual("running", self.api.call(detail, library=self.lib)["run"]["status"])
            for _ in range(2):
                stopped = self.api.call(cancel, library=self.lib, method="POST")
                self.assertEqual("cancelled", stopped["status"])
            rest = list(events)
            self.assertEqual("done", rest[-1][0])
            self.assertEqual("cancelled", rest[-1][1]["status"])
            self.assertEqual([], rest[-1][1]["steps"])
            self.assertNotIn("不得返回", json.dumps(rest, ensure_ascii=False))
            self.assertFalse(gate.is_set())
        finally:
            gate.set()
            events.close()
        self.assertEqual("cancelled", self.api.call(detail, library=self.lib)["run"]["status"])

    def test_stream_rechecks_visibility_before_sending_content(self):
        doc = self.api.upload(self.lib, "# 费用标准\n去杭州住宿每晚 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)

        def withdraw():
            self.api.call("/knowledge/documents/" + doc["documentId"] + "/withdraw",
                          method="POST", library=self.lib, status=204)
            return "伪造结果"

        search = {
            "role": "assistant", "content": "",
            "tool_calls": [{"function": {"name": "searchKnowledge", "arguments": {"query": "杭州住宿"}}}],
        }
        self.server.replies = [(True, search), (True, withdraw)]
        events = list(stream(self.api, self.lib, "检索住宿费"))
        self.assertIn("tool_finished", [event for event, _ in events])
        self.assertEqual("failed", events[-1][0])
        self.assertEqual("blocked", events[-1][1]["status"])
        self.assertNotIn("done", [event for event, _ in events])
        for private in ["450 元", "杭州住宿", "伪造结果", "policy.md"]:
            self.assertNotIn(private, json.dumps(events, ensure_ascii=False))
        rid = events[0][1]["runId"]
        detail = self.api.call("/chat/agent/runs/" + rid, library=self.lib)
        self.assertEqual("blocked", detail["run"]["status"])

    def test_diagnostic_agent_rechecks_settings_on_dispatch(self):
        path = "/chat/agent/tools/listDocuments"

        def disable_before_callback():
            # The model has already received its tool schema. Disable it during the model request.
            self.api.call(path, library=self.lib, method="PUT", data={"enabled": False}, status=204)
            return {
                "role": "assistant",
                "content": "",
                "tool_calls": [{"function": {"name": "listDocuments", "arguments": {"keyword": ""}}}],
            }

        self.server.replies = [(True, disable_before_callback), (True, "完成")]
        run = self.api.call(
            "/chat/agent/runs", library=self.lib, method="POST", data={"task": "查询文档列表"}
        )
        self.assertEqual("disabled", run["steps"][0]["status"])
        self.assertEqual([], run["steps"][0]["items"])
        self.assertEqual("failed", run["status"])
        # A disabled mandatory tool must stop the whole plan before any model call.
        before = len(self.server.requests)
        for task in ("列出文档", "请先查找 policy.md，再检查索引状态。"):
            row = self.api.call("/chat/agent/runs", library=self.lib, method="POST", data={"task": task})
            self.assertEqual(("no_tools", []), (row["status"], row["steps"]))
        self.assertEqual(before, len(self.server.requests))
        self.server.replies = [(True, "没有可用工具")]
        self.api.call("/chat/agent/runs", library=self.lib, method="POST", data={"task": "排查文档状态"})
        self.assertEqual(before + 1, len(self.server.requests))
        advertised = [item["function"]["name"] for item in self.server.requests[-1]["tools"]]
        self.assertNotIn("listDocuments", advertised)

    def test_agent_plan_limits_tools_and_binds_only_a_resolved_document(self):
        def pick(tool, **kwargs):
            return True, {
                "role": "assistant",
                "content": "",
                "tool_calls": [{"function": {"name": tool, "arguments": kwargs}}],
            }

        doc = self.api.upload(self.lib, "服务规范", 201)
        other = upload(self.api, self.lib, "policy-backup.md", "存档".encode())
        for entry in (doc, other):
            wait_version(self.api, self.lib, entry["documentId"], 1)
        locate = pick("listDocuments", keyword="")
        wrong = pick("getDocumentStatus", document=other["documentId"])
        self.server.replies = [locate, wrong, (True, "完成")]
        task = "请先查找 policy.md，再检查这份文件的索引状态。"
        events = list(stream(self.api, self.lib, task))
        plan = events[1][1]
        self.assertEqual("rules", plan["mode"])
        self.assertEqual(["listDocuments"], plan["steps"][1]["dependsOn"])
        self.assertNotIn("policy.md", json.dumps(events[:-1]))
        self.assertNotIn("documentId", json.dumps(events[:-1]))
        tools = {tool["function"]["name"] for tool in self.server.requests[0]["tools"]}
        self.assertEqual({"listDocuments"}, tools)
        after_lookup = {tool["function"]["name"] for tool in self.server.requests[1]["tools"]}
        self.assertEqual({"getDocumentStatus"}, after_lookup)
        first, second = events[-1][1]["steps"]
        self.assertEqual([doc["documentId"]], [i["documentId"] for i in first["items"]])
        self.assertEqual(doc["documentId"], second["items"][0]["file"]["documentId"])

        for task, count in [("先找到《policy》，再看索引状态", 2), ("先找到《不存在的文件》，再看索引状态", 0)]:
            self.server.replies = [locate, wrong, (True, "完成")]
            row = self.api.call("/chat/agent/runs", library=self.lib, method="POST", data={"task": task})
            self.assertEqual("clarification", row["status"])
            self.assertEqual(["listDocuments"], [s["tool"] for s in row["steps"]])
            self.assertEqual(count, len(row["steps"][0]["items"]))
        self.server.replies = [wrong, (True, "完成")]
        row = self.api.call("/chat/agent/runs", library=self.lib, method="POST",
                            data={"task": "先找到《policy.md》，再看索引状态"})
        # The framework blocks an unadvertised status request before dispatch.
        self.assertEqual(["unavailable"], [step["status"] for step in row["steps"]])
        self.assertFalse(row["steps"][0]["items"])

    def test_agent_repairs_only_missing_steps_and_audits_their_origin(self):
        doc = self.api.upload(self.lib, "值班制度", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        locate = (True, {"role": "assistant", "content": "", "tool_calls": [
            {"function": {"name": "listDocuments", "arguments": {"keyword": ""}}}
        ]})
        task = "找到《policy》，检查索引和版本历史。"
        self.server.replies = [locate, (True, "完成")]
        events = list(stream(self.api, self.lib, task))
        row = events[-1][1]
        self.assertEqual("completed", row["status"], row)
        self.assertEqual(["getDocumentStatus", "getDocumentVersions"],
                         [d["tool"] for n, d in events if n == "repairing"])
        self.assertEqual([False, True, True], [s["corrective"] for s in row["steps"]])
        self.assertNotIn("policy", json.dumps(events[:-1]))
        detail = self.api.call("/chat/agent/runs/" + row["runId"], library=self.lib)
        self.assertEqual([False, True, True], [s["corrective"] for s in detail["steps"]])
        self.assertEqual((2, 1), (detail["run"]["modelCalls"], detail["run"]["requestedCalls"]))
        self.assertNotIn(doc["documentId"], json.dumps(detail))

        # The model omitted three operations. Never expand the budget or mark the task complete.
        self.server.replies = [locate, (True, "完成")]
        row = list(stream(self.api, self.lib, task + "再检索值班制度核对命中。"))[-1][1]
        self.assertEqual("partial", row["status"])
        self.assertEqual(2, sum(s["corrective"] for s in row["steps"]))
        self.assertIn("未完成", row["answer"])

        def disable():
            self.api.call("/chat/agent/tools/getDocumentStatus", library=self.lib, method="PUT",
                          data={"enabled": False}, status=204)
            return "完成"

        self.server.replies = [locate, (True, disable)]
        row = list(stream(self.api, self.lib, task))[-1][1]
        self.assertEqual("partial", row["status"])
        self.assertEqual(["ok", "disabled"], [s["status"] for s in row["steps"]])
        self.assertFalse(row["steps"][1]["items"])

    def test_clarification_does_not_trust_a_chosen_id_or_a_model_guess(self):
        first = self.api.upload(self.lib, "服务规范", 201)
        other = upload(self.api, self.lib, "policy-backup.md", "存档".encode())
        unrelated = upload(self.api, self.lib, "unrelated.md", "其他".encode())
        for doc in (first, other, unrelated):
            wait_version(self.api, self.lib, doc["documentId"], 1)
        for task in ("这份文档的索引正常吗？", "这个知识源上次同步成功了吗？"):
            row = list(stream(self.api, self.lib, task))[-1][1]
            self.assertEqual(("clarification", []), (row["status"], row["steps"]))
        self.assertEqual([], self.server.requests)

        def run(**choice):
            self.server.replies = [(True, {"role": "assistant", "content": "", "tool_calls": [
                {"function": {"name": "listDocuments", "arguments": {"keyword": "unrelated"}}}
            ]}), (True, "完成")]
            return self.api.call("/chat/agent/runs", library=self.lib, method="POST",
                                 data={"task": "找到《policy》，检查索引。", **choice})

        for choice in ({}, {"documentId": unrelated["documentId"]}, {"documentId": str(uuid.uuid4())}):
            row = run(**choice)
            self.assertEqual("clarification", row["status"])
            self.assertEqual(["listDocuments"], [s["tool"] for s in row["steps"]])
            self.assertNotIn(unrelated["documentId"], json.dumps(row))
        row = run(documentId=other["documentId"])
        self.assertEqual("completed", row["status"])
        self.assertEqual(other["documentId"], row["steps"][1]["items"][0]["file"]["documentId"])

    def test_agent_tool_trace(self):
        doc = self.api.upload(self.lib, "# 杭州差旅\n杭州出差住宿费上限为 450 元。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        term = "杭州差旅住宿标准"
        tool = {
            "role": "assistant",
            "content": "",
            "tool_calls": [{"function": {"name": "searchKnowledge", "arguments": {"query": term}}}],
        }
        self.server.replies = [
            (False, '{"verdict":"资料不足","ids":[]}'),
            (True, tool),
            (False, '{"answer":"450","verdict":"原文直接支持","ids":[1]}'),
            (True, "住宿费上限为 450 元 [1]。"),
        ]
        result = self.api.ask(self.lib, str(uuid.uuid4()), rerank=True)
        detail = self.api.call("/chat/runs/" + result["runId"], library=self.lib)
        self.assertEqual("completed", result["status"], detail["spans"])
        self.assertEqual([], self.server.replies)
        call = next(s for s in detail["spans"] if s["stage"] == "searchKnowledge")
        self.assertEqual((term, 2, "ok"), (call["argument"], call["step"], call["status"]))
        step = detail["searches"][call["step"] - 1]
        self.assertEqual(term, step["query"])
        self.assertEqual(1, step["hits"][0]["number"])
        sources = self.api.call(EXPERIENCES + "/sources?kind=supplement", library=self.lib)
        source = sources["items"][0]
        self.assertEqual(result["runId"], source["ref"]["runId"])
        self.assertEqual(term, source["queries"][-1])
        saved = self.api.call(EXPERIENCES, library=self.lib, method="POST", status=201,
                              data={"content": CONTENT, "source": source["ref"]})
        self.assertEqual(source, saved["source"])
        if step["trace"]["rerank"]["status"] == "missing":
            self.assertTrue(
                all(s["status"] == "fallback" for s in detail["spans"] if s["stage"] == "retrieval")
            )

    def test_claims_are_checked_even_after_fallback(self):
        doc = self.api.upload(self.lib, "# 参数\n型号 AX-410B 使用 65W 电源。", 201)
        wait_version(self.api, self.lib, doc["documentId"], 1)
        for claim, status in [
            ("AX-410B 使用 65W 电源 [1]。", "completed"),
            ("AX-410B 使用 410W 电源 [1]。", "insufficient"),
            ("AX-410D 使用 65W 电源 [1]。", "insufficient"),
        ]:
            with self.subTest(claim=claim):
                result, plan = self.ask("AX-410B 电源功率是多少？", ["AX-410D 电源功率"], claim)
                self.assertEqual("invalid", plan["status"])
                self.assertEqual(status, result["status"])
                self.assertEqual(status == "completed", bool(result["citations"]))


if __name__ == "__main__":
    unittest.main()
