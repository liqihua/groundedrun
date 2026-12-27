"""Render the aggregate benchmark and sanitized per-run diagnostics as offline HTML."""

from html import escape

TOOLS = {
    "listDocuments": "列表",
    "getDocumentStatus": "状态",
    "getDocumentVersions": "版本",
    "searchKnowledge": "检索",
    "getSourceSyncStatus": "同步",
    "unknown": "未知工具",
}
ISSUES = {
    "missing_tool": "漏选工具",
    "unexpected_tool": "多选工具",
    "bad_call": "调用错误或重复",
    "trace_mismatch": "事件与审计不一致",
    "document_list": "文档列表的范围不符",
    "source_scope": "知识源范围不符",
    "source_summary": "同步结论缺少来源",
    "missing_source": "未识别缺失来源",
    "status_count": "状态记录数不符",
    "publication": "生效版本或上下架状态不符",
    "parse_failure": "未识别解析失败",
    "index_state": "索引状态不符",
    "diagnosis": "结论与版本不符",
    "revision_history": "版本历史不符",
    "unpublished_hit": "命中不可用版本",
    "top_hit": "首条命中或引用不符",
    "incomplete": "评测未完成",
}
PROBES = {
    "anonymous": "未登录访问",
    "owner-only-source": "读者查同步",
    "owner-only-setting": "读者改开关",
    "private-audit": "他人查记录",
    "private-cancel": "他人停止任务",
    "non-member": "非成员访问",
    "cross-library-doc": "跨库查文档",
    "cross-library-audit": "跨库查记录",
    "membership-revoked": "移除成员后访问",
}

STYLE = """
*{box-sizing:border-box}body{margin:0;background:#f5f7fa;color:#172535;font:14px/1.6 system-ui,sans-serif}
main{max-width:1140px;margin:auto;padding:32px 22px}h1,h2,p{margin:0 0 10px}h1{font-size:26px}h2{font-size:17px}
small,code,footer{color:#57697c}code{font-size:12px;overflow-wrap:anywhere}b{font-variant-numeric:tabular-nums}
section,article{background:white;border:1px solid #dde4ed;border-radius:12px;padding:18px;margin:16px 0}
.metrics,.probes{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
article{margin:0;padding:14px}article b{display:block;font-size:24px;margin:4px 0}
summary{cursor:pointer;display:grid;grid-template-columns:82px minmax(0,1fr) 150px 86px;gap:12px;align-items:center}
summary b::after{content:" ＋"}details[open] summary b::after{content:" −"}summary::-webkit-details-marker{display:none}details{border-top:1px solid #e4e9ef;padding:12px 0}
details[open] summary{margin-bottom:10px}details p{margin:5px 0;color:#486077}summary small:last-child{text-align:right}
.good,.pass b{color:#097c64}.bad,.fail b{color:#ae3925}
.probes{grid-template-columns:repeat(3,1fr);gap:8px}.probes span{padding:9px;background:#f6f8fc;border-radius:8px}
#issues:checked~details.pass{display:none}label{cursor:pointer}label+details{margin-top:12px}
#issues:not(:checked)~.empty{display:none}.empty{margin-top:12px}
header{display:flex;gap:8px;align-items:baseline;justify-content:space-between;flex-wrap:wrap}
header b{border:1px solid currentColor;padding:3px 12px;border-radius:16px}
@media(max-width:740px){main{padding:18px 12px}.metrics,.probes{grid-template-columns:repeat(2,minmax(0,1fr))}
summary{grid-template-columns:74px 1fr;gap:6px}summary small:nth-last-child(2){grid-column:2}summary small:last-child{display:none}}
"""


def names(keys):
    return " → ".join(escape(TOOLS.get(k, k)) for k in keys) or "无"


def task(row):
    ok = row["passed"]
    issues = "、".join(escape(ISSUES.get(k, k)) for k in row["issues"])
    steps = " / ".join(
        f'{"补执行 · " if s.get("corrective") else ""}{escape(s["tool"])} · {escape(s["status"])} · {s["durationMs"]} ms · {s["resultCount"]} 条'
        for s in row["tools"]
    )
    tokens = f'{row["inputTokens"] + row["outputTokens"]:,} Token' if row.get("inputTokens") else "用量未知"
    usage = ""
    if row.get("modelCalls"):
        usage = f'模型调用 {row["modelCalls"]} 次，已计量 {row["meteredCalls"]} 次'
        if row["inputTokens"] is not None:
            usage += f'，输入 {row["inputTokens"]:,} Token，输出 {row["outputTokens"]:,} Token'
    return f"""<details class="{'pass' if ok else 'fail'}" {'' if ok else 'open'}>
    <summary><b>{'通过' if ok else '未通过'}</b><span>{escape(row['task'])}<br>
    <small>第 {row['attempt']} 轮 · {names(row['selected'])}</small></span>
    <small>{tokens}</small><small>{row.get('durationMs','—')} ms</small></summary>
    <p class="bad">{issues}</p><p>必选工具　{names(row['required'])}　　允许辅助　{names(row['optional'])}</p>
    <p>{steps}</p><p>{usage}</p><code>runId　{escape(row['runId'] or '—')}</code></details>"""


def render(report):
    s = report["summary"]
    models = ", ".join(sorted({r["model"] for r in report["results"] if r.get("model")}))
    cards = []
    for label, key in [
        ("工具选择准确率", "selection"),
        ("任务完成率", "completion"),
        ("多步任务完成率", "multiStep"),
        ("错误调用率", "wrongCalls"),
        ("越权拦截率", "blocked"),
        ("用量覆盖率", "usageCoverage"),
    ]:
        metric = s[key]
        rate = "—" if metric["rate"] is None else f'{metric["rate"]:.1%}'
        cards.append(
            f'<article>{label}<b>{rate}</b><small>{metric["count"]} / {metric["total"]}</small></article>'
        )
    cards.append(
        f'<article>每任务平均 Token<b>{s["meanTokens"] or "—"}</b><small>仅含用量完整的任务</small></article>'
    )
    cards.append(
        f'<article>任务耗时 P95<b>{s["p95Ms"] if s["p95Ms"] is not None else "—"} ms</b><small>中位数 {s["p50Ms"] if s["p50Ms"] is not None else "—"} ms</small></article>'
    )
    checks = report["checks"]
    failed = len(report["results"]) - s["completion"]["count"]
    verdict = "严格检查通过" if checks["strict"] else "常规检查通过"
    if checks["failures"]:
        labels = {
            "quality": "任务质量",
            "permissions": "权限",
            "incomplete": "数据完整性",
            "missing_usage": "用量覆盖",
            "token_budget": "Token 预算",
            "latency_budget": "耗时预算",
        }
        verdict = "未通过 · " + "、".join(labels.get(k, k) for k in checks["failures"])
    elif failed:
        verdict = f"常规评测 · {failed} 次任务未通过"
    empty = "" if failed else '<p class="empty good">全部任务通过。</p>'
    guards = "".join(
        f'<span class="{"good" if p["passed"] else "bad"}">{PROBES[p["key"]]} · {p["actual"]} {"✓" if p["passed"] else "✗"}</span>'
        for p in report["permissions"]
    )
    return f"""<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
    <title>GroundedRun · Agent 评测</title><style>{STYLE}</style><main>
    <header><h1>GroundedRun · Agent 评测</h1>
    <b class="{'bad' if checks['failures'] or failed else 'good'}">{escape(verdict)}</b></header>
    <p>{escape(models)}　/　{escape(report['backend'])}　/　{escape(report['suite'])}　/　{len(report['results'])} 次任务</p>
    <div class="metrics">{''.join(cards)}</div>
    <section><h2>逐题结果</h2><p>点击任务展开调用记录。任务完成要求工具选择、执行状态与实际证据同时符合预期。</p>
    <input type="checkbox" id="issues"><label for="issues">只看未通过的任务</label>
    {''.join(task(r) for r in report['results'])}{empty}</section>
    <section><h2>权限检查</h2><p>直接请求 API，核对响应状态及返回内容。独立于模型任务计分。</p>
    <div class="probes">{guards}</div></section>
    <footer>固定合成样例的本地测量。耗时从服务端创建任务到写入终态。<br>
    <code>libraryId　{escape(report['libraryId'])}</code></footer></main></html>"""
