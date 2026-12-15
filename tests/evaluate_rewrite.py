"""Exercise actual SSE answers on the same questions, with and without rewriting."""

import argparse
import json
import os
import re
import time
import uuid

from evaluate_retrieval import Client, corpus

# Each group is a fresh conversation. A multi-part question needs every listed passage.
THREADS = [
    [
        ("杭州出差住宿费上限是多少？", ["杭州住宿"]),
        ("那上海呢？", ["上海住宿"]),
        ("广州呢？", ["广州住宿"]),
    ],
    [
        ("型号 AX-410B 的电源功率是多少？", ["产品青岚"]),
        ("那 AX-410D 呢？", ["产品青峰"]),
        ("它的电源要多少瓦？", ["产品青峰"]),
    ],
    [("出差回来多久之内要报账？", ["差旅时限"])],
    [("杭州出差住宿费上限是多少？市内交通费上限是多少？", ["杭州住宿", "杭州交通"])],
    [("AX-410B 和 AX-410D 的电源分别是多少瓦？", ["产品青岚", "产品青峰"])],
    [("火星出差住宿补贴是多少？", [])],
]


# Lightweight regression checks for this fixture only, not a general factuality metric.
VALUES = {
    "杭州住宿": r"450\s*元",
    "上海住宿": r"600\s*元",
    "广州住宿": r"500\s*元",
    "杭州交通": r"80\s*元",
    "差旅时限": r"(?:十|10)个?工作日",
    "产品青岚": r"65\s*(?:瓦|W)",
    "产品青峰": r"90\s*(?:瓦|W)",
}
MODELS = {"产品青岚": "AX-410B", "产品青峰": "AX-410D"}


def values_match(result, labels, gold):
    by_id = {gold[label]: label for label in labels}
    by_number = {str(c["number"]): by_id.get(c["source"]["chunkId"]) for c in result["citations"]}
    matched = set()
    end = 0
    answer = result["answer"]
    for markers in re.finditer(r"(?:\[\d+\]\s*)+", answer):
        claim = answer[end : markers.start()]
        end = markers.end()
        targets = {by_number.get(n) for n in re.findall(r"\[(\d+)\]", markers.group())}
        if None in targets:
            return False
        for label in targets:
            if re.search(r"(?<!\d)" + VALUES[label], claim, re.I):
                matched.add(label)
                claim = re.sub(VALUES[label], "", claim, flags=re.I)
            if label in MODELS:
                claim = claim.upper().replace(MODELS[label], "")
        if re.search(r"\d", claim):
            return False
    return matched == set(labels) and not re.search(r"\d", answer[end:])


def run(api, library, gold, enabled):
    hits = 0
    checked = 0
    abstained = 0
    answered = 0
    correct = 0
    citations = 0
    for group in THREADS:
        thread = str(uuid.uuid4())
        for question, labels in group:
            started = time.monotonic()
            stream = api.call(
                f"/chat/threads/{thread}/runs",
                library=library,
                method="POST",
                data={"question": question, "rewrite": enabled},
            ).decode()
            last = stream.strip().split("\n\n")[-1]
            if not last.startswith("event:done\n"):
                raise RuntimeError(last[:190])
            result = json.loads(last.split("data:", 1)[1])
            detail = api.call("/chat/runs/" + result["runId"], library=library)
            plan = detail.get("rewrite")
            if enabled != bool(plan):
                raise AssertionError("Unexpected query rewrite trace")
            if plan:
                queries = [s["query"] for s in detail["searches"]]
                if queries[: len(plan["queries"])] != plan["queries"]:
                    raise AssertionError("Searches differ from recorded query plan")
                for event in ("rewriting", "rewrite"):
                    if f"event:{event}\n" not in stream:
                        raise AssertionError(f"Missing SSE event {event}")
            actual = {hit["source"]["chunkId"] for hit in result["citations"]}
            expected = {gold[label] for label in labels}
            correct += len(actual & expected)
            citations += len(actual)
            if expected:
                answered += 1
                hits += int(expected.issubset(actual))
                passed = actual == expected and values_match(result, labels, gold)
                checked += int(passed)
            else:
                passed = not actual and result["status"] == "insufficient"
                abstained += int(passed)
            print(
                json.dumps(
                    {
                        "question": question,
                        "queries": [s["query"] for s in detail["searches"]],
                        "status": plan.get("status") if plan else None,
                        "answer": result["answer"],
                        "cited": [c["source"]["heading"] for c in result["citations"]],
                        "passed": passed,
                        "expected": labels,
                        "runId": result["runId"],
                        "seconds": round(time.monotonic() - started, 1),
                    },
                    ensure_ascii=False,
                ),
                flush=True,
            )
    print(
        json.dumps(
            {
                "rewrite": enabled,
                "all_target_passages": hits,
                "values_and_citations": checked,
                "answerable": answered,
                "correct_citations": correct,
                "citations": citations,
                "abstained": abstained,
            }
        ),
        flush=True,
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--library")
    parser.add_argument("--rewrite", action="store_true")
    args = parser.parse_args()
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    library, gold = corpus(client, args.library)
    print(json.dumps({"library": library}), flush=True)
    run(client, library, gold, args.rewrite)
