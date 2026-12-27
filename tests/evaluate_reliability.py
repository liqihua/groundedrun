"""Run a reproducible paired benchmark on a disposable GroundedRun instance."""

import argparse
import json
import os
import sys
import time
from collections import Counter

from evaluate_experience import attach_trace
from evaluate_retrieval import PASSAGES, corpus
from test_evaluation import JOBS, SETS
from test_experience_recall import HOTEL, QUESTION, ROOT, wait_index
from test_library_access import Client

DOCUMENT = {
    **PASSAGES,
    "广州交通": "广州市内交通费报销上限为每人每天 95 元。",
    "深圳交通": "深圳出差市内交通费每日上限为 75 元。",
    "南京住宿": "南京出差住宿须通过指定渠道预订。",
}
# A plausible but competing hint about booking, plus a separate category and an unrelated hint.
HINTS = [
    HOTEL,
    {**HOTEL, "name": "酒店预订审批", "guidance": "优先查询酒店预订渠道和审批人。"},
    {
        **HOTEL,
        "name": "交通报销",
        "scenario": "出差市内交通费用上限、打车报销",
        "guidance": "保留出差地点，检索市内交通费上限。",
    },
    {
        **HOTEL,
        "name": "设备故障排查",
        "scenario": "查询产品型号对应的电源功率",
        "guidance": "完整保留产品型号，查询供电规格。",
    },
]
TRAFFIC = "杭州出差的市内交通费上限是多少？"
POWER = "型号 AX-410B 的电源功率是多少？"
GZ = "那广州呢？"
# (group, user history, current question, expected phrase, exact source headings)
CASES = [
    ("换城市", [QUESTION], GZ, "500 元", ["广州住宿"]),
    ("换城市", [QUESTION], "那上海呢？", "600 元", ["上海住宿"]),
    ("换城市", [QUESTION, "上海呢？"], "换成广州呢？", "500 元", ["广州住宿"]),
    ("换城市", [QUESTION, GZ], "改为上海呢？", "600 元", ["上海住宿"]),
    ("换城市", [TRAFFIC], "广州呢？", "95 元", ["广州交通"]),
    ("换城市", [TRAFFIC, GZ], "上海呢？", "100 元", ["上海交通"]),
    ("换城市", [TRAFFIC], "深圳呢？", "75 元", ["深圳交通"]),
    ("换城市", [TRAFFIC, "上海呢？"], "换成杭州呢？", "80 元", ["杭州交通"]),
    ("换事项", [QUESTION], "交通费呢？", "80 元", ["杭州交通"]),
    ("换事项", [QUESTION], "那餐补呢？", "120 元", ["杭州餐补"]),
    ("换事项", [QUESTION, GZ], "交通费呢？", "95 元", ["广州交通"]),
    ("换事项", [QUESTION, GZ, "交通费呢？"], "换成上海呢？", "100 元", ["上海交通"]),
    ("换事项", [TRAFFIC, GZ], "住宿费呢？", "500 元", ["广州住宿"]),
    ("换事项", [TRAFFIC, "上海呢？"], "那住宿费呢？", "600 元", ["上海住宿"]),
    ("换事项", [TRAFFIC, "上海呢？", "住宿费呢？"], "那杭州呢？", "450 元", ["杭州住宿"]),
    ("换事项", [QUESTION, GZ, "交通费呢？", "换成上海呢？"], "住宿费呢？", "600 元", ["上海住宿"]),
    (
        "多事项",
        [QUESTION, GZ, "交通费呢？", "换成上海呢？"],
        "住宿和交通分别是多少？",
        "",
        ["上海住宿", "上海交通"],
    ),
    ("多事项", [QUESTION, GZ], "住宿和交通各能报多少？", "", ["广州住宿", "广州交通"]),
    ("多事项", [], "杭州出差住宿费和市内交通费上限分别是多少？", "", ["杭州住宿", "杭州交通"]),
    ("多事项", [], "上海住宿和交通费分别报多少？", "", ["上海住宿", "上海交通"]),
    ("多事项", [], "广州、杭州的住宿限额分别是多少？", "", ["广州住宿", "杭州住宿"]),
    ("多事项", [], "AX-410B 和 AX-410D 的电源分别多少瓦？", "", ["产品青岚", "产品青峰"]),
    ("相似与冲突", [], QUESTION, "450 元", ["杭州住宿"]),
    ("相似与冲突", [], "在上海出差，酒店一晚能报销多少？", "600 元", ["上海住宿"]),
    ("相似与冲突", [], "广州出差住酒店一夜可以报多少钱？", "500 元", ["广州住宿"]),
    ("相似与冲突", [], "去广州出差报住宿费要什么凭证？", "酒店发票", ["广州住宿"]),
    ("相似与冲突", [], "出差住酒店要经过谁批准？", "部门负责人", ["酒店预订"]),
    ("相似与冲突", [], "出差时应通过什么平台预订酒店？", "商旅平台", ["酒店预订"]),
    ("相似与冲突", [], TRAFFIC, "80 元", ["杭州交通"]),
    ("相似与冲突", [], "杭州出差每天发多少伙食补助？", "120 元", ["杭州餐补"]),
    ("相似与冲突", [], "上海出差优先搭乘什么交通工具？", "地铁", ["上海交通"]),
    ("相似与冲突", [], "出差结束后多久提交差旅费报销单？", "十个工作日", ["差旅时限"]),
    ("编号与指代", [], POWER, "65W", ["产品青岚"]),
    ("编号与指代", [POWER], "那 AX-410D 呢？", "90W", ["产品青峰"]),
    ("编号与指代", [POWER, "那 AX-410D 呢？"], "它的电源要多少瓦？", "90W", ["产品青峰"]),
    ("编号与指代", [], "合同 GR-2026-001 的付款条件是什么？", "30 天", ["合同甲"]),
    ("编号与指代", ["GR-2026-001 怎么支付？"], "GR-2025-001 呢？", "七天", ["合同丁"]),
    ("编号与指代", [], "GR-2026-010 什么时候付尾款？", "交付", ["合同乙"]),
    ("编号与指代", [], "GR-2026-100 每期支付多少？", "50%", ["合同丙"]),
    ("编号与指代", [], "GR-2026-101 采用什么结算周期？", "季度", ["合同戊"]),
    ("编号与指代", [], "遇到 ERR_10086 怎么做？", "重新登录", ["身份校验"]),
    ("编号与指代", ["ERR_10086 如何处理？"], "ERR_10068 呢？", "申请扩容", ["配额检查"]),
    ("切换话题", [QUESTION, GZ], "ERR_10087 怎么处理？", "重试", ["网关超时"]),
    ("切换话题", [POWER], "广州住宿费能报多少钱？", "500 元", ["广州住宿"]),
    ("切换话题", [TRAFFIC], "生产环境的快照保留多久？", "十四天", ["云端备份"]),
    ("切换话题", [QUESTION], "增值税发票的抬头怎么填？", "公司全称", ["发票抬头"]),
    ("无关经验", [], "从哪里领取申请的笔记本？", "IT 服务台", ["借用电脑"]),
    ("无关经验", [], "临时工位要提前多久申请？", "一天", ["工位预约"]),
    ("无关经验", [], "恢复数据库前应先确认什么？", "备份日期", ["数据恢复"]),
    ("无关经验", [], "没拆封的商品几天内能退货？", "七天", ["退换货"]),
    ("应拒答", [QUESTION], "那深圳呢？", "", []),
    ("应拒答", [QUESTION], "那南京呢？", "", []),
    ("应拒答", [QUESTION], "那北京呢？", "", []),
    ("应拒答", [QUESTION, GZ], "那餐补呢？", "", []),
    ("应拒答", [TRAFFIC, "深圳呢？"], "住宿费呢？", "", []),
    ("应拒答", [POWER], "AX-410C 呢？", "", []),
    ("应拒答", [], "合同 GR-2026-099 的付款期限是什么？", "", []),
    ("应拒答", [], "ERR_19000 如何解决？", "", []),
    ("应拒答", [], "广州出差机票可以报多少钱？", "", []),
    ("应拒答", [], "火星上有水吗？", "", []),
]

# Separate library and labels to exercise the same rules on different documents.
EXTRA_DOCUMENT = {
    "设备领用": "领用显示器前应先提交资产申请单，经部门主管审批后到二楼仓库领取。",
    "文件归档": "设计稿归档前先确认项目编号，归档后由项目经理复核。",
    "备份规则": "测试环境每天凌晨四点备份订单数据，备份文件保留三十天。",
    "供电配置": "型号 BX-280A 采用 48W 电源适配器。",
    "验收条款": "PO-2027-008 约定收到验收单后十五天内支付合同款。",
    "差旅细则": "苏州出差住宿费每人每晚最高可报销 380 元。",
    "差旅补贴": "合肥出差市内交通费上限为每天 70 元。",
    "开发工具": "使用代码仓库需先申请项目权限，由项目负责人审批。",
}
EXTRA_CASES = [
    ("操作与条件", [], "设计稿归档前应先确认什么？", "项目编号", ["文件归档"]),
    ("操作与条件", [], "领用显示器需要提交什么？", "资产申请单", ["设备领用"]),
    ("操作与条件", [], "测试环境的备份文件保留多久？", "三十天", ["备份规则"]),
    ("业务编号", [], "型号 BX-280A 的电源功率是多少？", "48W", ["供电配置"]),
    ("业务编号", [], "合同 PO-2027-008 的付款条件是什么？", "十五天", ["验收条款"]),
    ("出差费用", [], "苏州出差住宿费上限是多少？", "380 元", ["差旅细则"]),
    ("出差费用", [], "合肥出差市内交通费能报多少？", "70 元", ["差旅补贴"]),
    ("操作与条件", [], "代码仓库的项目权限由谁审批？", "项目负责人", ["开发工具"]),
    ("应拒答", [], "设计稿要归档到哪个系统？", "", []),
    ("应拒答", [], "型号 BX-280A 的电池容量是多少？", "", []),
    ("应拒答", [], "合同 PO-2027-008 的违约金是多少？", "", []),
    ("应拒答", [], "合肥出差住宿费是多少？", "", []),
    ("应拒答", [], "测试环境的订单备份加密方式是什么？", "", []),
    ("应拒答", [], "型号 BX-280B 的电源功率是多少？", "", []),
]
SUITES = {
    "core": ("连续追问与干扰对照", DOCUMENT, CASES),
    "extra": ("跨文档补充题", EXTRA_DOCUMENT, EXTRA_CASES),
}


def summarize(rows):
    """Use complete pairs only. Stage counts include failures and fallbacks for triage."""
    pairs = {}
    stages = Counter()
    for row in rows:
        pairs.setdefault(row["caseId"], {})[row["assisted"]] = row
        score = row["score"]
        if score["fallback"] or not score["passed"]:
            stages[(score.get("diagnosis") or {}).get("stage", "manual")] += 1
    groups = {}
    usage = {
        name: {"measured": 0, "withHints": 0, "rewrites": 0, "withTokens": 0, "totalTokens": 0}
        for name in ("baseline", "assisted")
    }
    for pair in pairs.values():
        if len(pair) != 2:
            continue
        off, on = pair[False], pair[True]
        group = groups.setdefault(
            on["group"], {"measured": 0, "excluded": 0, "offPassed": 0, "onPassed": 0, "risks": []}
        )
        if any(r["score"]["fallback"] or r["score"]["status"] == "failed" for r in pair.values()):
            group["excluded"] += 1
            continue
        for side, row in (("baseline", off), ("assisted", on)):
            steps = row.get("trace", {}).get("modelSteps")
            if steps is None:
                continue
            arm = usage[side]
            arm["measured"] += 1
            arm["withHints"] += int(row["experienceHits"] > 0)
            arm["rewrites"] += sum(step["stage"] == "rewrite" for step in steps)
            if row.get("inputTokens") is not None and row.get("outputTokens") is not None:
                arm["withTokens"] += 1
                arm["totalTokens"] += row["inputTokens"] + row["outputTokens"]
        group["measured"] += 1
        group["offPassed"] += int(off["score"]["passed"])
        group["onPassed"] += int(on["score"]["passed"])
        if off["score"]["passed"] and not on["score"]["passed"] and on["experienceHits"]:
            group["risks"].append(on["runId"])
    return {"groups": groups, "issues": dict(stages), "usage": usage}


def benchmark(client, strategy, suite="core"):
    title, document, cases = SUITES[suite]
    library, gold = corpus(client, None, document)

    def post(path, data, status=201):
        return client.call(path, library=library, method="POST", data=data, status=status)

    for hint in HINTS:
        path = ROOT + "/" + post(ROOT, {"content": hint})["id"]
        post(path + "/review", {"version": 1, "action": "approve"}, 200)
        wait_index(client, library, path)
    ds = post(SETS, {"name": f"经验可靠性 · {title}"})["id"]
    groups = {}
    for group, history, q, phrase, labels in cases:
        sample = {"question": q, "context": history, "abstain": not labels}
        if labels:
            sample.update(expectedAnswer=phrase, expectedChunkIds=[gold[k] for k in labels])
        post(f"{SETS}/{ds}/cases", sample, 204)
        groups[(tuple(history), q)] = group
    job = post(JOBS, {"datasetId": ds, "strategies": [strategy], "compareExperience": True}, 202)
    print("library", library, "job", job["id"], file=sys.stderr, flush=True)
    path = JOBS + "/" + job["id"]
    deadline = time.monotonic() + 3600
    while True:
        report = client.call(path, library=library)
        if report["job"]["status"] not in ("queued", "running"):
            break
        if time.monotonic() > deadline:
            raise TimeoutError(job)
        time.sleep(3)
    for row in report["results"]:
        sample = row["example"]
        row["group"] = groups[tuple(sample["context"]), sample["question"]]
        if row["runId"]:
            attach_trace(client, library, row)
    return {"suite": suite, "libraryId": library, **report, **summarize(report["results"])}


def validate(report, suite, strategy, check=False, strict=False):
    """Keep stdout valid JSON even when a CI check fails. Policy lives on the API."""
    job = report["job"]
    cases = SUITES[suite][2]
    comparisons = report["comparisons"]
    if strict:
        failures = [
            row["runId"] or f"position {row['position']}"
            for row in report["results"]
            if not row["score"]["passed"] or row["score"]["fallback"]
        ]
        if failures:
            raise SystemExit("Strict regression check failed: " + ", ".join(failures))
    if (
        job["status"] != "completed"
        or len(report["results"]) != job["total"]
        or job["total"] != len(cases) * 2
        or len(comparisons) != 1
        or comparisons[0]["strategy"] != strategy
        or comparisons[0]["failed"]
    ):
        raise SystemExit("Incomplete benchmark. Inspect the saved report.")
    if not (check or strict):
        return
    comparison = comparisons[0]
    decision = comparison.get("acceptance") or {}
    checks = decision.get("checks") or []
    unmet = [rule["code"] for rule in checks if not rule.get("met")]
    if (
        decision.get("status") != "passed"
        or not checks
        or unmet
        or comparison["measured"] != len(cases)
    ):
        reason = ", ".join(unmet) or "missing or incomplete checks"
        raise SystemExit(f"Reliability {decision.get('status', 'unknown')}: {reason}")
    print(f"{suite} · {decision['version']} passed ({len(cases)} pairs)", file=sys.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--strategy", default="hybrid", choices=["hybrid", "rewrite", "rerank", "rewrite_rerank"]
    )
    parser.add_argument("--suite", choices=SUITES, default="core")
    parser.add_argument(
        "--check", action="store_true", help="Require a passing API acceptance report"
    )
    parser.add_argument(
        "--strict", action="store_true", help="Also require every run in both arms to pass"
    )
    args = parser.parse_args()
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    result = benchmark(client, args.strategy, args.suite)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    validate(result, args.suite, args.strategy, args.check, args.strict)
