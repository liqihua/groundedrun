"""Compare retrieval modes on a fixed corpus in an isolated GroundedRun library."""

import argparse
import json
import math
import os
import statistics
import time
import uuid

from test_library_access import Client

# Each heading and its body form exactly one passage in the uploaded Markdown file.
PASSAGES = {
    "杭州住宿": "去杭州出差，员工住宿费报销上限为每人每晚 450 元。",
    "上海住宿": "上海出差的住宿费上限为每人每晚 600 元，超出部分个人承担。",
    "广州住宿": "广州差旅住宿每夜可报销 500 元，须提供酒店发票。",
    "杭州交通": "杭州出差的市内交通费上限为每人每天 80 元。",
    "上海交通": "上海出差优先乘坐地铁，市内交通每日最多报销 100 元。",
    "杭州餐补": "杭州差旅伙食补助按每人每天 120 元发放。",
    "酒店预订": "出差住酒店须经部门负责人批准，通过商旅平台预订。",
    "差旅时限": "行程结束后十个工作日内提交差旅费报销单。",
    "合同甲": "GR-2026-001 约定验收通过后 30 天内支付全部货款。",
    "合同乙": "GR-2026-010 合同的付款条件为签约时支付三成，交付时付清尾款。",
    "合同丙": "GR-2026-100 合同的付款条件为分两期付款，每期 50%。",
    "合同丁": "GR-2025-001 约定开票后七天内支付货款。",
    "合同戊": "GR-2026-101 合同付款条件为按季度结算。",
    "合同己": "合同 GR-2026-011 的付款条件是收到发票后五日内付款。",
    "合同庚": "GR-2026-002 合同的付款条件为收到货物后一次付清。",
    "身份校验": "遇到 ERR_10086 时，请在客户端退出登录，再重新登录。",
    "配额检查": "错误码 ERR_10068 表示本月存储配额已满，需申请扩容。",
    "网关超时": "ERR_10087 的处理方法是检查上游服务响应时间并重试。",
    "附件校验": "出现 ERR_10088 请检查文件格式和大小。",
    "支付重试": "ERR_10089 表示支付超时，请先核对流水再操作。",
    "消息积压": "ERR_10090 需增加消费实例数量。",
    "导入失败": "遇到错误码 ERR_10085 如何处理？下载错误明细并修正表头。",
    "云端备份": "生产环境每天凌晨三点保存数据库快照，保留期为十四天。",
    "数据恢复": "恢复数据库前先确认备份日期，恢复后核对业务流水。",
    "借用电脑": "设备领用申请需由直属主管批准，然后到 IT 服务台领取笔记本。",
    "工位预约": "临时工位提前一天在行政系统申请。",
    "产品青岚": "型号 AX-410B 采用 65W 电源适配器。",
    "产品青峰": "型号 AX-410D 采用 90W 电源适配器。",
    "发票抬头": "增值税发票的抬头以财务系统中的公司全称为准。",
    "退换货": "未开封的商品可在收货后七天内申请退货。",
}
CASES = [
    ("杭州出差住宿费上限是多少？", "杭州住宿"),
    ("杭州出差住酒店能报多少钱？", "杭州住宿"),
    ("去广州住一晚能报多少？", "广州住宿"),
    ("杭州出差吃饭补贴是多少？", "杭州餐补"),
    ("上海出差市内交通怎么报销？", "上海交通"),
    ("出差回来多久之内要报账？", "差旅时限"),
    ("那上海呢？（上文：杭州出差住宿费上限是多少？）", "上海住宿"),
    ("GR-2026-001 合同的付款条件是什么？", "合同甲"),
    ("合同 gr-2026-010 怎么付款？", "合同乙"),
    ("GR-2026-100", "合同丙"),
    ("合同 GR-2026-011 的付款条件", "合同己"),
    ("ERR_10086 如何处理？", "身份校验"),
    ("err_10068", "配额检查"),
    ("怎样解决 ERR_10087？", "网关超时"),
    ("AX-410B 用多大功率的电源？", "产品青岚"),
    ("AX-410D", "产品青峰"),
    ("数据库备份会保存几天？", "云端备份"),
    ("领笔记本要谁审批？", "借用电脑"),
    ("发票上该写哪个名字？", "发票抬头"),
    ("买的东西没拆封可以退吗？", "退换货"),
]
# The second question deliberately reuses the preceding thread. No-answer cases are
# checked at the answer layer, where absence of supporting evidence can be determined.
CHAT = [
    ("杭州出差住宿费上限是多少？", "杭州住宿", False),
    ("那上海呢？", "上海住宿", True),
    ("GR-2026-001 合同的付款条件是什么？", "合同甲", False),
    ("ERR_10086 如何处理？", "身份校验", False),
    ("火星出差住宿补贴是多少？", None, False),
]


def corpus(client, library, passages=PASSAGES):
    body = "\n\n".join(f"# {name}\n{text}" for name, text in passages.items())
    if not library:
        library = client.call(
            "/libraries",
            method="POST",
            data={"name": "检索评测-" + uuid.uuid4().hex[:8]},
            status=201,
        )["id"]
        client.upload(library, body, 201)
    for _ in range(120):
        rows = client.call("/knowledge/documents", library=library)
        if len(rows) != 1 or rows[0]["latestVersion"] != 1:
            raise ValueError("Use a new library or an unmodified evaluation library")
        doc = rows[0]
        if doc["searchableVersion"] == 1:
            break
        time.sleep(0.5)
    else:
        raise RuntimeError("Corpus indexing failed or timed out")
    path = "/knowledge/documents/" + doc["id"] + "/versions"
    version = client.call(path, library=library)[0]
    snapshot = client.call(path + "/" + version["id"], library=library)
    gold = {chunk["heading"]: chunk["id"] for chunk in snapshot["chunks"]}
    if (
        snapshot["text"] != body
        or set(gold) != set(passages)
        or len(snapshot["chunks"]) != len(gold)
    ):
        raise ValueError("Unexpected corpus or splitting; check the fixture and library")
    return library, gold


def measure(client, library, gold, mode):
    def search(question):
        response = client.call(
            "/knowledge/search?explain=true",
            method="POST",
            library=library,
            data={"question": question, "mode": mode},
        )
        if mode == "rerank":
            trace = response["trace"]["rerank"]
            if trace["status"] not in ("applied", "empty"):
                raise RuntimeError(f"Cannot measure reranker, fallback detected: {trace}")
        # Older APIs only returned an array of vector hits.
        hits = response["hits"] if isinstance(response, dict) else response
        if mode != "vector" and hits and hits[0].get("ranking", {}).get("mode") != mode:
            raise ValueError(f"Server did not apply {mode}")
        return hits

    search(CASES[0][0])  # Warm the local embedding model and the index for each mode.
    ranks = []
    times = []
    for question, label in CASES:
        start = time.perf_counter()
        hits = search(question)
        times.append((time.perf_counter() - start) * 1000)
        ids = [row["chunkId"] for row in hits[:5]]
        ranks.append(ids.index(gold[label]) + 1 if gold[label] in ids else 0)
    return {
        "top1": ranks.count(1) / len(ranks),
        "recall@5": sum(bool(rank) for rank in ranks) / len(ranks),
        "mrr@5": round(sum(1 / rank for rank in ranks if rank) / len(ranks), 4),
        "p50_ms": round(statistics.median(times), 1),
        "p95_ms": round(sorted(times)[math.ceil(0.95 * len(times)) - 1], 1),
        "ranks": ranks,
    }


def chat(client, library, gold, rerank):
    correct, total, supported, abstained = 0, 0, 0, 0
    results = []
    for question, label, followup in CHAT:
        if not followup:
            thread = str(uuid.uuid4())
        stream = (
            client.call(
                f"/chat/threads/{thread}/runs",
                library=library,
                method="POST",
                data={"question": question, "rerank": rerank},
            )
            .decode()
            .strip()
            .split("\n\n")[-1]
        )
        if not stream.startswith("event:done\n"):
            raise RuntimeError(stream[:200])
        run = json.loads(stream.split("data:", 1)[1])
        detail = client.call("/chat/runs/" + run["runId"], library=library)
        if rerank:
            for step in detail["searches"]:
                info = step["trace"]["rerank"]
                if info["status"] not in ("applied", "empty"):
                    raise RuntimeError(f"Chat reranker unavailable: {info}")
        citations = [hit["source"]["chunkId"] for hit in run["citations"]]
        total += len(citations)
        correct += sum(cid == gold.get(label) for cid in citations)
        supported += int(label is not None and gold[label] in citations)
        abstained += int(label is None and run["status"] == "insufficient" and not citations)
        results.append(
            {
                "question": question,
                "runId": run["runId"],
                "answer": run["answer"],
                "status": run["status"],
                "cited": [hit["source"]["heading"] for hit in run["citations"]],
            }
        )
    return {
        "citation_precision": correct / total if total else None,
        "supported": supported,
        "answerable": sum(label is not None for _, label, _ in CHAT),
        "abstained": abstained,
        "results": results,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--library", help="Reuse a library created by this script")
    parser.add_argument(
        "--modes",
        nargs="+",
        choices=["vector", "bm25", "hybrid", "rerank"],
        default=["vector", "bm25", "hybrid"],
    )
    parser.add_argument(
        "--chat", action="store_true", help="Also check the configured chat retriever"
    )
    parser.add_argument(
        "--chat-rerank", action="store_true", help="Run chat with local reranking enabled"
    )
    args = parser.parse_args()
    api = Client(os.environ["GROUNDEDRUN_TEST_API"])
    api.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    library_id, expected = corpus(api, args.library)
    print(
        json.dumps({"library": library_id, "questions": len(CASES), "chunks": len(expected)}),
        flush=True,
    )
    for selected in args.modes:
        print(json.dumps({selected: measure(api, library_id, expected, selected)}), flush=True)
    if args.chat or args.chat_rerank:
        print(
            json.dumps(
                {"chat": chat(api, library_id, expected, args.chat_rerank)}, ensure_ascii=False
            ),
            flush=True,
        )
