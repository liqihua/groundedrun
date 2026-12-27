"""Create a disposable benchmark using the existing retrieval fixture and emit a paired report."""

import argparse
import json
import os

from evaluate_retrieval import corpus
from test_evaluation import JOBS, SETS, wait_job
from test_experience_recall import HOTEL, ROOT, wait_index
from test_library_access import Client

# The procedure in HOTEL has no answer values. Keep both positive and negative controls.
CASES = [
    ("杭州出差住酒店能报销多少钱？", [], "杭州住宿", "450 元"),
    ("在上海出差，酒店一晚能报销多少？", [], "上海住宿", "600 元"),
    ("那广州呢？", ["杭州出差住酒店能报销多少钱？"], "广州住宿", "500 元"),
    ("杭州出差市内交通费上限是多少？", [], "杭州交通", "80 元"),
    ("ERR_10068 如何处理？", [], "配额检查", "申请扩容"),
    ("火星上有水吗？", [], None, None),
]


def attach_trace(api, library, row):
    detail = api.call("/chat/runs/" + row["runId"], library=library)
    row["trace"] = {
        "queries": [search["query"] for search in detail["searches"]],
        "reviews": [span["summary"] for span in detail["spans"] if span["stage"] == "review"],
        "citations": [item["source"]["heading"] for item in detail["run"]["citations"]],
        "experiences": detail["experiences"],
        "experienceDecision": next(
            (span["summary"] for span in detail["spans"] if span["stage"] == "experience"), None
        ),
        "modelSteps": [
            {key: span[key] for key in ("stage", "status", "inputTokens", "outputTokens")}
            for span in detail["spans"]
            if span["stage"] in ("rewrite", "review", "agent")
        ],
    }


def benchmark(api, strategy):
    library, chunks = corpus(api, None)

    def post(path, body, status=201):
        return api.call(path, library=library, method="POST", data=body, status=status)

    item = post(ROOT, {"content": HOTEL})
    path = ROOT + "/" + item["id"]
    post(path + "/review", {"action": "approve", "version": 1}, 200)
    wait_index(api, library, path)
    dataset = post(SETS, {"name": "经验效果 · 差旅与对照题"})["id"]
    for question, context, heading, phrase in CASES:
        sample = {"question": question, "context": context}
        if heading:
            sample.update(expectedAnswer=phrase, expectedChunkIds=[chunks[heading]])
        else:
            sample.update(abstain=True)
        post(f"{SETS}/{dataset}/cases", sample, 204)

    job = post(JOBS, {"datasetId": dataset, "strategies": [strategy], "compareExperience": True}, 202)
    report = wait_job(api, library, JOBS + "/" + job["id"])
    for row in report["results"]:
        attach_trace(api, library, row)
    return {"libraryId": library, **report}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--strategy", choices=["hybrid", "rerank", "rewrite", "rewrite_rerank"], default="hybrid"
    )
    args = parser.parse_args()
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    result = benchmark(client, args.strategy)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    if result["job"]["status"] != "completed" or not result["comparisons"][0]["measured"]:
        raise SystemExit("No completed comparison. Inspect the job message and excluded pairs.")
