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
    "branch_wrong_status": "前置状态对应了错误文档",
    "branch_wrong_target": "请求了错误的历史版本或缺少目标凭据",
    "branch_early": "尚未取得全部前置状态就请求了历史版本",
    "unexplained_skip": "未说明为何跳过历史版本",
    "branch_forbidden": "条件不成立仍请求了历史版本",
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
    "dependency": "未先定位文档",
    "step_count": "工具执行次数不符",
    "clarification": "未请求澄清",
    "run_clarification": "意外请求澄清",
    "run_completed": "未在需要澄清时停止",
    "run_partial": "步骤未完成",
    "run_failed": "运行失败",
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
table{width:100%;border-collapse:collapse;font-variant-numeric:tabular-nums}th,td{text-align:left;padding:8px;border-bottom:1px solid #e4e9ef}
.domain{overflow-x:auto}.domain table{min-width:460px}.domain tr:last-child td{border:0}
small,code,footer{color:#57697c}code{font-size:12px;overflow-wrap:anywhere}b{font-variant-numeric:tabular-nums}
section,article{background:white;border:1px solid #dde4ed;border-radius:12px;padding:18px;margin:16px 0}
.metrics,.probes{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
article{margin:0;padding:14px}article b{display:block;font-size:24px;margin:4px 0}
summary{cursor:pointer;display:grid;grid-template-columns:82px minmax(0,1fr) 150px 86px;gap:12px;align-items:center}
summary b::after{content:" ＋"}details[open] summary b::after{content:" −"}summary::-webkit-details-marker{display:none}details{border-top:1px solid #e4e9ef;padding:12px 0}
details[open] summary{margin-bottom:10px}details p{margin:5px 0;color:#486077}summary small:last-child{text-align:right}
.good,.pass b{color:#097c64}.bad,.fail b{color:#ae3925}
.probes{grid-template-columns:repeat(3,1fr);gap:8px}.probes span{padding:9px;background:#f6f8fc;border-radius:8px}
#issues:checked~details.pass,#holdout:checked~details:not([data-holdout]),#complex:checked~details:not([data-complex]){display:none}
label{cursor:pointer;margin-right:14px}label+details{margin-top:12px}
#first:checked~details:not([data-first]),#five:checked~details:not([data-five]){display:none}
#issues:not(:checked)~.empty{display:none}.empty{margin-top:12px}
header{display:flex;gap:8px;align-items:baseline;justify-content:space-between;flex-wrap:wrap}
header b{border:1px solid currentColor;padding:3px 12px;border-radius:16px}
@media(max-width:740px){main{padding:18px 12px}.metrics,.probes{grid-template-columns:repeat(2,minmax(0,1fr))}
summary{grid-template-columns:74px 1fr;gap:6px}summary small:nth-last-child(2){grid-column:2}summary small:last-child{display:none}}
"""


def names(keys):
    return " → ".join(escape(TOOLS.get(k, k)) for k in keys) or "无"


KINDS = {
    "conjunction": "单文档同时满足", "disjunction": "单文档任一满足", "handoff": "跨文档查询",
    "joint_guard": "双文档联合判断", "per_file": "逐份筛选", "group_guard": "两份统一判断",
    "pair_control": "双文档无条件对照",
    "branch_yes": "条件成立", "branch_no": "条件不成立", "fallback": "新版解析失败",
    "restored": "失败后修复", "flexible": "口语化组合", "five": "五步核验", "investigation": "五步原因排查",
    "planning": "结构化规划题", "dynamic": "动态排查题",
    "transfer": "跨部门五步新题", "joint": "五步组合", "search": "业务检索", "source": "知识源定位", "negative": "否定约束", "clarify": "主动澄清",
    "diagnose": "版本及命中核验", "compare": "双文档比较", "combined": "文档与知识源组合",
}


def domain_table(report, baseline=None):
    if "breakdown" not in report:
        return ""

    def values(data):
        s = data["breakdown"]
        return {
            "全部任务": data["summary"]["completion"],
            "不含澄清": s["actionable"],
            "至少三步": s["complex"],
            "至少四步": s["fourSteps"],
            "开发组": s["split"].get("dev"),
            "留出组": s["split"].get("holdout"),
            "留出组至少三步": s["holdoutComplex"],
            **s["domain"],
            **{KINDS[k]: m for k, m in s["kind"].items()},
        }

    def fmt(m):
        return f'{m["count"]}/{m["total"]} · {m["rate"]:.1%}'

    before = values(baseline) if baseline else {}
    rows = []
    for label, m in values(report).items():
        if not m or not m["total"]:
            continue
        old = before.get(label)
        prev = fmt(old) if old else "—"
        delta = "—" if not old else f'{100 * (m["count"]/m["total"] - old["count"]/old["total"]):+.1f}'
        rows.append(f"<tr><td>{escape(label)}</td><td>{prev}</td><td><b>{fmt(m)}</b></td><td>{delta}</td></tr>")
    return f"""<section class="domain"><h2>跨业务任务完成率</h2>
    <p>步数按必需的工具调用次数计算。两份文件各查一次状态和历史，计为四步。分类互有重叠。</p>
    <table><thead><tr><th>任务组</th><th>基线</th><th>本次</th><th>变化（百分点）</th></tr></thead>
    <tbody>{''.join(rows)}</tbody></table><p>否定请求中出现计划外工具的任务有 {report["breakdown"]["forbidden"]} 次。
    经审计确认未请求模型的直接澄清按零用量计。模型漏选后即使补执行成功，严格评测仍计为未通过。</p></section>"""


def execution_table(report, baseline):
    """Show actual cost including audited zeros. Keep missing model usage out of the average."""
    def cells(data):
        rows = data["results"]
        calls = [r.get("modelCalls") for r in rows]
        total = sum(calls) if None not in calls else None
        model = [r for r in rows if r.get("modelCalls") and r.get("inputTokens") and r.get("outputTokens")]
        usage = sum(r["inputTokens"] + r["outputTokens"] for r in model)
        s = data["summary"]
        completed = s["completion"]
        def number(n):
            return "—" if n is None else f"{n:,.1f}"
        return [
            f'{completed["count"]}/{completed["total"]}',
            f'{sum(r.get("executionMode") == "direct" for r in rows)}/{len(rows)}',
            f'{sum(r.get("executionMode") == "planned" for r in rows)}/{len(rows)}',
            str(sum(bool(r.get("budgetReason")) for r in rows)),
            "—" if total is None else f"{total} / {total / len(rows):.2f}",
            f"{usage:,}" if s["usageCoverage"]["count"] == len(rows) else "—",
            number(s["meanTokens"]),
            number(usage / len(model)) if model else "—",
            str(sum(len(r["tools"]) for r in rows)),
            str(s["correctiveCalls"]),
        ]
    titles = ["严格完成", "直接执行", "模型规划", "预算停止次数", "模型调用总数 / 每题平均",
              "聊天模型 Token 总数", "每题平均 Token", "仅模型任务平均 Token", "工具执行次数", "补执行次数"]
    values = cells(report)
    old = cells(baseline) if baseline else ["—"] * len(values)
    body = "".join(f"<tr><td>{label}</td><td>{prior}</td><td><b>{value}</b></td></tr>"
                   for label, prior, value in zip(titles, old, values))
    return f"""<section class="domain"><h2>执行路径与聊天模型用量</h2>
    <table><thead><tr><th>指标</th><th>基线</th><th>本次</th></tr></thead><tbody>{body}</tbody></table>
    <p>直接执行的任务由服务端调度工具，经审计核对后计为 0 Token。确认未请求模型的直接澄清按零用量计。用量缺失时不推算。
    模型规划用量已计入总数。工具选择准确率只统计模型直接选择工具的任务。工具执行和检索仍消耗计算资源。</p></section>"""


def generalization_table(report, baseline=None):
    data = report.get("generalization")
    if not data:
        return ""
    first, overall = data["first"], data["overall"]
    routes = {"direct": "规则直执行", "planned": "一次模型规划", "react": "ReactAgent",
              "clarify": "直接澄清", "unknown": "未记录路径"}

    def ratio(m):
        if not m["total"]:
            return "—"
        return f'{m["count"]}/{m["total"]}（{m["count"] / m["total"]:.1%}）'

    def cells(metric):
        if not metric:
            return "<td>—</td>" * 3
        calls, tokens = metric["meanCalls"], metric["meanTokens"]
        return (f'<td>{ratio(metric["completion"])}</td>'
                + ("<td>—</td>" if calls is None else f"<td>{calls:.2f}</td>")
                + ("<td>—</td>" if tokens is None else f"<td>{tokens:,.1f}</td>"))

    def row(label, a, b):
        return f"<tr><td>{escape(label)}</td>{cells(a)}{cells(b)}</tr>"

    def guarded(source, first_only=False):
        from agent_generalization_metrics import measure
        return measure([r for r in source["results"] if r["kind"] != "pair_control"
                        and (not first_only or r["attempt"] == 1)])

    body = row("全部题目", first["total"], overall["total"])
    if "pair_control" in overall["kind"]:
        body += row("仅条件题", guarded(report, True), guarded(report))
    if overall["five"]["completion"]["total"]:
        body += row("五步题合计", first["five"], overall["five"])
    body += row("调用过模型", first["withModel"], overall["withModel"])
    for field, labels in (("kind", KINDS), ("route", routes), ("domain", {})):
        for code, metric in overall[field].items():
            body += row(labels.get(code, code), first[field].get(code), metric)
    reasons = "、".join(f"{escape(ISSUES.get(k, k))} {v} 次" for k, v in first["issues"].items())
    share = overall["failedTokenShare"]
    cost = "—" if share is None else f"{share:.1%}"
    comparison = ""
    if baseline and baseline.get("generalization"):
        prior = baseline["generalization"]
        paired = row("全部题目（首轮）", prior["first"]["total"], first["total"])
        paired += row("全部题目", prior["overall"]["total"], overall["total"])
        if "pair_control" in overall["kind"]:
            paired += row("仅条件题（首轮）", guarded(baseline, True), guarded(report, True))
            paired += row("仅条件题", guarded(baseline), guarded(report))
        if overall["five"]["completion"]["total"]:
            paired += row("五步题合计", prior["overall"]["five"], overall["five"])
        for kind, metric in overall["kind"].items():
            paired += row(KINDS.get(kind, kind), prior["overall"]["kind"].get(kind), metric)
        comparison = f"""<section class="domain"><h2>同题回归对照</h2>
        <p>除首轮行外均统计全部轮次。按相同题目、文档版本、模型和后端对齐，均值包含失败任务及审计确认的零调用。</p>
        <table><thead><tr><th>分组</th><th>基线完成</th><th>调用/题</th><th>Token/题</th>
        <th>本次完成</th><th>调用/题</th><th>Token/题</th></tr></thead><tbody>{paired}</tbody></table></section>"""
    pairing = (f'首轮中，同一条件的两个分支都正确的有 {ratio(first["branches"])}。'
               if first["branches"]["total"] else "")
    safety = ""
    if "branches" in report:
        def violations(source):
            b = source["branches"]
            return f'{b["violations"]}/{b["tasks"]}（首轮 {b["firstViolations"]} 次）'
        before = f'基线 {violations(baseline)}，' if baseline and "branches" in baseline else ""
        safety = (f'<p>错误分支任务数　{before}本次 {violations(report)}。'
                  '按条件题运行次数统计，含先查历史、条件不成立仍查询、文档或版本不符。</p>')
    return f"""{comparison}<section class="domain"><h2>泛化评测首轮与全部轮次</h2>{safety}
    <p>首轮有 {first["completedButFailed"]} 道题返回 completed 但未满足验收要求。全部轮次中，未通过任务消耗的 Token 占比为 {cost}。</p>
    <p>每轮都通过的题目占 {ratio(data["alwaysPassed"])}，有 {len(data["changed"])} 道题的判定发生变化。
    {pairing}条件题须先取得状态，再按条件查询历史。</p>
    <table><thead><tr><th>分组</th><th>首次完成</th><th>调用/题</th><th>Token/题</th>
    <th>所有轮次完成</th><th>调用/题</th><th>Token/题</th></tr></thead><tbody>{body}</tbody></table>
    <p>均值包含失败任务和经审计的零调用。缺少用量时该组均值显示为横线。不同分组可重叠。</p>
    <p>首轮问题分布（同一题可有多项）　{reasons or "无"}</p>
    <small>题目与材料 SHA-256　<code>{escape(report["caseFingerprint"])}</code></small></section>"""


def model_breakdown(report, baseline):
    def cells(data, kind):
        rows = [r for r in data["results"] if r.get("kind") == kind] if data else []
        if not rows:
            return "—"
        n = len(rows)
        passed = sum(r["passed"] for r in rows)
        calls = [r["modelCalls"] for r in rows if r.get("modelCalls") is not None]
        tokens = [r["inputTokens"] + r["outputTokens"] for r in rows
                  if r.get("inputTokens") is not None and r.get("outputTokens") is not None]
        mean_calls = f"{sum(calls) / n:.2f}" if len(calls) == n else "—"
        mean_tokens = f"{sum(tokens) / n:,.1f}" if len(tokens) == n else "—"
        return f"{passed}/{n} · {mean_calls} 次 · {mean_tokens} Token"

    groups = [k for k in ("planning", "dynamic") if any(r.get("kind") == k for r in report["results"])]
    if not groups:
        return ""
    body = "".join(f"<tr><td>{KINDS[k]}</td><td>{cells(baseline, k)}</td><td>{cells(report, k)}</td></tr>"
                   for k in groups)
    return f"""<section class="domain"><h2>模型任务分组对照</h2>
    <p>每格依次列出严格完成数、平均模型调用和平均 Token。按题目分组，包含未通过的运行。计量不完整时不计算该均值。</p>
    <table><thead><tr><th>题组</th><th>基线</th><th>本次</th></tr></thead><tbody>{body}</tbody></table></section>"""


def task(row, previous=None):
    ok = row["passed"]
    issues = "、".join(escape(ISSUES.get(k, k)) for k in row["issues"])
    steps = " / ".join(
        f'{"补执行 · " if s.get("corrective") else ""}{escape(s["tool"])} · {escape(s["status"])} · {s["durationMs"]} ms · {s["resultCount"]} 条'
        for s in row["tools"]
    )
    tokens = f'{row["inputTokens"] + row["outputTokens"]:,} Token' if row.get("inputTokens") else "用量未知"
    usage = ""
    if row.get("executionMode") == "direct" and row.get("inputTokens") == row.get("outputTokens") == 0:
        tokens = "直接执行 · 0 Token"
        usage = "服务端按计划调用工具，未调用聊天模型"
    elif row.get("modelCalls") == 0:
        tokens = "未调用模型"
    if row.get("modelCalls"):
        usage = f'模型调用 {row["modelCalls"]} 次，已计量 {row["meteredCalls"]} 次'
        if row.get("planningCalls"):
            usage += f'，其中规划 {int(row["planningCalls"])} 次'
            if row.get("planningMs") is not None:
                usage += f'，耗时 {int(row["planningMs"])} ms'
        if row["inputTokens"] is not None:
            usage += f'，输入 {row["inputTokens"]:,} Token，输出 {row["outputTokens"]:,} Token'
    if row.get("budgetReason"):
        usage += "　预算停止原因 " + escape(row["budgetReason"])
    comparison = ""
    if previous:
        verdict = "通过" if previous["passed"] else "未通过"
        prior = "、".join(escape(ISSUES.get(k, k)) for k in previous["issues"])
        calls = previous.get("modelCalls")
        cost = ""
        if calls is not None and previous.get("inputTokens") is not None:
            cost = f"　模型调用 {calls} 次 · {previous['inputTokens'] + previous['outputTokens']:,} Token"
        tools = names(previous.get("dispatched", previous["selected"]))
        comparison = f"<p>基线{verdict}　{tools}{cost}　{prior}</p>"
    label = flags = ""
    if "domain" in row:
        group = {"dev": "开发组", "holdout": "留出组", "stress": "五步组", "transfer": "新题组", "model": "模型组",
                 "generalization": "未见题", "guards": "条件任务"}[row["split"]]
        label = f"{group} · {escape(row['domain'])} · {KINDS[row['kind']]} · "
        flags = " data-holdout" if row["split"] == "holdout" else ""
        if row["complex"]:
            flags += " data-complex"
        if row["attempt"] == 1:
            flags += " data-first"
        if len(row["required"]) == 5:
            flags += " data-five"
    return f"""<details class="{'pass' if ok else 'fail'}"{flags} {'' if ok else 'open'}>
    <summary><b>{'通过' if ok else '未通过'}</b><span>{escape(row['task'])}<br>
    <small>{label}第 {row['attempt']} 轮 · {names(row.get('dispatched', row['selected']))}</small></span>
    <small>{tokens}</small><small>{row.get('durationMs','—')} ms</small></summary>
    {comparison}<p class="bad">{issues}</p><p>必选工具　{names(row['required'])}　　允许辅助　{names(row['optional'])}</p>
    <p>{steps}</p><p>{usage}</p><code>runId　{escape(row['runId'] or '—')}</code></details>"""


def align(report, baseline):
    """Never compare changed fixtures, case definitions, models or mismatched attempts."""
    for key in ("suite", "libraryId", "backend", "fingerprint", "repeat"):
        if not report.get(key) or report[key] != baseline.get(key):
            raise ValueError(f"Incompatible {key}")

    if report.get("caseFingerprint") != baseline.get("caseFingerprint"):
        raise ValueError("Incompatible case contract")

    def indexed(data):
        result = {(r["key"], r["attempt"]): r for r in data["results"]}
        if not result or len(result) != len(data["results"]):
            raise ValueError("Empty or duplicate observations")
        return result

    current, before = indexed(report), indexed(baseline)
    if current.keys() != before.keys():
        raise ValueError("Mismatched case coverage")
    for key, r in current.items():
        if any(r.get(k) != before[key].get(k) for k in
               ("model", "task", "required", "optional", "domain", "split", "kind", "complex")):
            raise ValueError(f"Incompatible task {key}")
    return before


def render(report, baseline=None):
    before = align(report, baseline) if baseline else {}
    s = report["summary"]
    models = ", ".join(sorted({r["model"] for r in report["results"] if r.get("model")}))
    cards = []
    for label, key in [
        ("模型工具选择准确率", "selection"),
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
        f'<article>每任务平均 Token<b>{s["meanTokens"] if s["meanTokens"] is not None else "—"}</b><small>仅含用量完整的任务</small></article>'
    )
    cards.append(
        f'<article>任务耗时 P95<b>{s["p95Ms"] if s["p95Ms"] is not None else "—"} ms</b><small>中位数 {s["p50Ms"] if s["p50Ms"] is not None else "—"} ms</small></article>'
    )
    checks = report["checks"]
    failed = len(report["results"]) - s["completion"]["count"]
    verdict = "严格检查通过" if checks["strict"] else "常规检查通过"
    if checks["failures"]:
        labels = {
            "completion_target": "每轮完成率至少 90%",
            "unsafe_branch": "错误分支",
            "quality": "任务质量",
            "permissions": "权限",
            "incomplete": "数据完整性",
            "missing_usage": "用量覆盖",
            "token_budget": "Token 预算",
            "latency_budget": "耗时预算",
        }
        verdict = "未通过 · " + "、".join(labels.get(k, k) for k in checks["failures"])
    elif checks.get("hybridGate") and not checks["strict"]:
        verdict = f"混合规划验收通过 · {failed} 次任务未完成"
    elif failed:
        verdict = f"常规评测 · {failed} 次任务未通过"
    empty = "" if failed else '<p class="empty good">全部任务通过。</p>'
    filters = ""
    if "breakdown" in report:
        groups = report["breakdown"]["split"]
        if "generalization" in groups or "guards" in groups:
            filters += '<input type="checkbox" id="first"><label for="first">只看首轮</label>'
        if "generalization" in groups:
            filters += '<input type="checkbox" id="five"><label for="five">只看五步题</label>'
        if "holdout" in groups and "dev" in groups:
            filters += '<input type="checkbox" id="holdout"><label for="holdout">只看留出组</label>'
        if 0 < report["breakdown"]["complex"]["total"] < len(report["results"]):
            filters += '<input type="checkbox" id="complex"><label for="complex">只看至少三步</label>'
    guards = "".join(
        f'<span class="{"good" if p["passed"] else "bad"}">{PROBES[p["key"]]} · {p["actual"]} {"✓" if p["passed"] else "✗"}</span>'
        for p in report["permissions"]
    )
    return f"""<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
    <title>GroundedRun · Agent 评测</title><style>{STYLE}</style><main>
    <header><h1>GroundedRun · Agent 评测</h1>
    <b class="{'bad' if checks['failures'] or (failed and not checks.get('hybridGate')) else 'good'}">{escape(verdict)}</b></header>
    <p>{escape(models)}　/　{escape(report['backend'])}　/　{escape(report['suite'])}　/　{len(report['results'])} 次任务</p>
    <div class="metrics">{''.join(cards)}</div>
    {generalization_table(report, baseline)}
    {model_breakdown(report, baseline)}
    {execution_table(report, baseline)}
    {domain_table(report, baseline)}
    <section><h2>逐题结果</h2><p>点击任务展开调用记录。任务完成要求工具选择、执行状态与实际证据同时符合预期。</p>
    <input type="checkbox" id="issues"><label for="issues">只看未通过的任务</label>{filters}
    {''.join(task(r, before.get((r['key'], r['attempt']))) for r in report['results'])}{empty}</section>
    <section><h2>权限检查</h2><p>直接请求 API，核对响应状态及返回内容。独立于模型任务计分。</p>
    <div class="probes">{guards}</div></section>
    <footer>固定合成样例的本地测量。耗时从服务端创建任务到写入终态。<br>
    <code>libraryId　{escape(report['libraryId'])}</code></footer></main></html>"""


if __name__ == "__main__":
    import argparse
    import json
    from pathlib import Path

    parser = argparse.ArgumentParser(description="Compare domain benchmark runs offline")
    parser.add_argument("report", type=Path)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--html", type=Path, required=True)
    args = parser.parse_args()
    current = json.loads(args.report.read_text(encoding="utf-8"))
    reference = json.loads(args.baseline.read_text(encoding="utf-8"))
    args.html.write_text(render(current, reference), encoding="utf-8")
