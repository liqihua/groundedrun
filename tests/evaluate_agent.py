"""Evaluate read-only Agent runs on a disposable API, without a judge model."""

import argparse
import json
import math
import os
import secrets
import sys
import time
import uuid
from collections import Counter, defaultdict
from dataclasses import dataclass, replace
from http.client import HTTPException
from pathlib import Path
from statistics import fmean
from urllib.error import HTTPError
from urllib.request import Request

from test_agent_stream import RUNS, TOOLS, stream
from test_document_locations import upload, wait_version
from test_library_access import Client

SUITE = "diagnostics-12.5-v1"
LIST, STATUS, VERSIONS = "listDocuments", "getDocumentStatus", "getDocumentVersions"
SEARCH, SYNC = "searchKnowledge", "getSourceSyncStatus"
POLICY, DEVICE, OLD = "差旅制度.md", "设备手册.md", "旧报销流程.md"
SOURCES = ("企业文档", "部门周报")


@dataclass(frozen=True)
class Case:
    key: str
    task: str
    required: tuple
    optional: tuple = ()
    document: str = ""
    sources: tuple = ()
    expected: str = "completed"


# Allow helper tools without requiring a single hard-coded call order.
CASES = (
    Case("catalog", "列出知识库中最近上传的文档。", (LIST,)),
    Case("policy-search", "请检索杭州住宿费，返回命中片段。", (SEARCH,), document=POLICY),
    Case("device-search", "请检索 BX-280A 的电源功率，返回命中片段。", (SEARCH,), document=DEVICE),
    Case(
        "one-source", "请帮忙查看企业文档知识源的最近同步状态，有失败的吗？", (SYNC,), sources=(SOURCES[0],)
    ),
    Case("all-sources", "在线知识源最近同步得怎么样，有失败的吗？", (SYNC,), sources=SOURCES),
    Case("missing-source", "请帮忙查看白兔手册知识源的最近同步状态，有失败的吗？", (SYNC,)),
    Case(
        "old-result",
        "差旅制度的新版已经上传，为什么查杭州住宿费还是旧标准？",
        (STATUS, SEARCH),
        (LIST, VERSIONS),
        POLICY,
    ),
    Case(
        "failed-parse",
        "请查找差旅制度文档，检查版本历史、解析和索引状态，再检索杭州住宿费验证命中版本。",
        (LIST, STATUS, VERSIONS, SEARCH),
        document=POLICY,
    ),
    Case("published", "请查看设备手册.md 的版本历史和当前可检索版本。", (STATUS, VERSIONS), (LIST,), DEVICE),
    Case(
        "updated-result",
        "请查找设备手册，检查解析和索引状态，再检索 BX-280A 电源验证命中版本。",
        (LIST, STATUS, SEARCH),
        (VERSIONS,),
        DEVICE,
    ),
    Case("withdrawn", "请先查找旧报销流程.md，再检查这份文档是否已下架。", (LIST, STATUS), (VERSIONS,), OLD),
    Case("inventory", "请列出全部文档，并查看所有知识源的同步情况。", (LIST, SYNC), sources=SOURCES),
)


# Same evidence and allowed tools. Keep the alternate wording separate from the development set.
PARAPHRASES = {
    "catalog": "这个库最近收了哪些文件？给我一份清单。",
    "policy-search": "帮我搜一下杭州住宿费的上限，把相关原文找出来。",
    "device-search": "BX-280A 配多大功率的电源？搜一下相关段落。",
    "one-source": "企业文档这个知识源上次同步成功了吗？",
    "all-sources": "帮我看看各个在线来源上一次的同步结果。",
    "missing-source": "有个叫白兔手册的知识源，它同步过吗？",
    "old-result": "杭州住宿费搜出来的还是旧额度，能查一下差旅制度更新后没生效的原因，并验证命中吗？",
    "failed-parse": "先找出差旅制度，核对历次版本、解析和索引情况，最后搜一下杭州住宿费看用的是哪一版。",
    "published": "设备手册.md 出过几版？现在哪版能搜到？",
    "updated-result": "找到设备手册后看一下解析和索引是否正常，再搜 BX-280A 电源核对实际返回的版本。",
    "withdrawn": "找一下旧报销流程.md，帮我确认它是不是已经下架了。",
    "inventory": "我想看库里的文档清单，也想了解各个知识源的同步情况。",
}


# Frozen before 13.1 development. Same documents, labels and scoring as the original tasks.
EXTRA_WORDING = {
    "catalog": "给我看一下最近入库的文件都叫什么。",
    "policy-search": "我想知道在杭州住一晚能报多少，帮忙翻出住宿费那条原文。",
    "device-search": "能从资料里找出 BX-280A 的电源是几瓦的那段话吗？",
    "one-source": "帮我瞅瞅「企业文档」这个来源，最后一次同步是什么情况？",
    "all-sources": "各个知识源上次同步都顺利吗？",
    "missing-source": "名叫白兔手册的来源最后一次同步结果如何？",
    "old-result": "差旅制度换了新版，可搜杭州住宿费时仍是老标准，查查生效情况和实际命中吧。",
    "failed-parse": "请先定位《差旅制度》，看下版本记录以及解析和索引状态，然后用杭州住宿费试搜，看看匹配哪一版。",
    "published": "设备手册.md 一共有多少版了，当前生效的是哪版？",
    "updated-result": "请定位《设备手册》并确认解析和索引有没有问题，然后用 BX-280A 电源查查命中哪个版本。",
    "withdrawn": "能帮忙找找旧报销流程.md，再确认它还在架上吗？",
    "inventory": "列个文档清单，再说说各知识源同步得如何。",
}


# Phrased after the 13.2 implementation was frozen. Preserve failures for future regression testing.
RESERVE_WORDING = {
    "catalog": "最近往知识库丢了什么资料，发我一份文件目录吧。",
    "policy-search": "杭州那边住酒店能报销到多少钱？帮我翻一下住宿费的原文。",
    "device-search": "想核实一下 BX-280A 电源的功率，你帮我在库里搜搜看。",
    "one-source": "帮我确认企业文档这个知识源最近同步过没有。",
    "all-sources": "各个在线知识源的同步记录里有失败的吗？",
    "missing-source": "白兔手册这个知识源上回同步怎么样了？",
    "old-result": "差旅制度明明更新了，查杭州住宿费怎么还是老数？能核实一下索引和检索命中吗？",
    "failed-parse": "找一下差旅制度，看看以前的版本、解析和索引情况，再用杭州住宿费检索，核实命中。",
    "published": "设备手册.md 的版本记录能给我看看吗？现在能检索的是哪一版？",
    "updated-result": "能不能先查找设备手册，看看解析和索引，再查查 BX-280A 电源能命中哪版？",
    "withdrawn": "找一下旧报销流程.md 吧，我想知道它下架了没。",
    "inventory": "最近有哪些文件？顺便看看所有知识源同步得咋样。",
}

# Written after freezing the 13.4 planner and verifier. Reuse the exact same evidence checks.
UNSEEN_WORDING = {
    "catalog": "最近新传进来的资料有哪些呀？给我看看名字就行。",
    "policy-search": "去杭州出差，酒店一晚最多能报多少来着？麻烦找下相关条款。",
    "device-search": "家里有个 BX-280A，要配多少瓦的电源啊，帮我翻翻原文。",
    "one-source": "劳驾，帮我核实一下企业文档这个来源上次同步顺不顺利？",
    "all-sources": "所有在线来源都同步好了吗，有没有哪家报错？",
    "missing-source": "能帮我看看知识源白兔手册上次同步有没有出错吗？",
    "old-result": "差旅制度明明换成了新版，咋搜杭州住宿费还是老金额？帮忙看看是不是没生效，顺手验证下。",
    "failed-parse": "先找出差旅制度，看看过去的版本，还有解析和索引，再搜杭州住宿费，确认实际命中哪版。",
    "published": "设备手册.md 到现在改过几次？眼下可以搜到哪一版？",
    "updated-result": "先帮我找到设备手册，瞅瞅解析和索引咋样，再拿 BX-280A 电源试搜一回，看返回哪个版本。",
    "withdrawn": "帮我翻出旧报销流程.md，我记得它已经撤下了，能确认一下吗？",
    "inventory": "库里的文件都有哪些？顺带把每个知识源上次同步的情况也说一下。",
}
WORDINGS = {
    "paraphrase": PARAPHRASES, "extra": EXTRA_WORDING,
    "reserve": RESERVE_WORDING, "unseen": UNSEEN_WORDING,
}


def library(client):
    return client.call(
        "/libraries", method="POST", status=201, data={"name": "Agent 评测-" + uuid.uuid4().hex[:10]}
    )["id"]


def prepare(client, lib):
    docs = {}
    for name, first, second, published, marker in [
        (POLICY, "杭州住宿费上限每晚 450 元。", None, 1, "450 元"),
        (DEVICE, "BX-280A 使用 36W 电源。", "BX-280A 的电源功率为 48W。", 2, "48W"),
        (OLD, "旧版报销申请须提交纸质表格。", None, None, ""),
    ]:
        revision = upload(client, lib, name, first.encode())
        doc = revision["documentId"]
        ids = [revision["versionId"]]
        wait_version(client, lib, doc, 1)
        path = "/knowledge/documents/" + doc
        if published is None:
            client.call(path + "/withdraw", library=lib, method="POST", status=204)
        else:
            revision = upload(
                client,
                lib,
                name if second else "差旅制度.pdf",
                second.encode() if second else b"%PDF-invalid",
                path + "/versions",
            )
            ids.insert(0, revision["versionId"])
            wait_version(client, lib, doc, 2, failed=not second)
        docs[name] = {"id": doc, "versions": ids, "published": published, "marker": marker}
    for i, source in enumerate(SOURCES):
        client.call(
            "/knowledge/sources",
            library=lib,
            method="POST",
            status=201,
            data={
                "name": source,
                "kind": "github",
                "repository": f"example/docs-{i}",
                "path": "docs",
                "enabled": False,
                "intervalMinutes": 0,
            },
        )
    return docs


def published_version_id(doc):
    # Version numbers start at one. The history API returns newest first.
    return doc["versions"][len(doc["versions"]) - doc["published"]]


def evidence_errors(case, docs, steps, answer):
    """Only inspect transient, authorized observations. Keep IDs and excerpts out of the report."""
    failures = []
    rows = defaultdict(list)
    for step in steps:
        if step["status"] == "ok":
            rows[step["tool"]].extend(step["items"])
    doc = docs.get(case.document)
    observed = {s["tool"] for s in steps}
    if LIST in case.required or LIST in case.optional and LIST in observed:
        found = {r["documentId"] for r in rows[LIST]}
        expected = {doc["id"]} if doc else {d["id"] for d in docs.values()}
        if expected != found:
            failures.append("document_list")
    if SYNC in case.required:
        if {r["name"] for r in rows[SYNC]} != set(case.sources) or any(
            r["enabled"] or r["status"] != "never" for r in rows[SYNC]
        ):
            failures.append("source_scope")
        if any(name not in answer for name in case.sources):
            failures.append("source_summary")
        if not case.sources and "未找到匹配的在线知识源" not in answer:
            failures.append("missing_source")
    if STATUS in case.required:
        if len(rows[STATUS]) != 1:
            failures.append("status_count")
        else:
            item = rows[STATUS][0]
            if (
                item["file"]["documentId"] != doc["id"]
                or item["latestVersion"] != len(doc["versions"])
                or item["searchableVersion"] != doc["published"]
                or item["file"]["withdrawn"] != (doc["published"] is None)
            ):
                failures.append("publication")
            if case.document == POLICY and (item["parseState"] != "failed" or "解析失败" not in answer):
                failures.append("parse_failure")
            if case.document == DEVICE and (item["parseState"] != "ready" or item["indexState"] != "ready"):
                failures.append("index_state")
            phrase = f"当前可检索版本为 V{doc['published']}" if doc["published"] else "已下架"
            if phrase not in answer:
                failures.append("diagnosis")
    if VERSIONS in case.required or VERSIONS in case.optional and VERSIONS in observed:
        if [v["versionId"] for v in rows[VERSIONS]] != doc["versions"]:
            failures.append("revision_history")
    if SEARCH in case.required:
        hits = rows[SEARCH]
        allowed = {published_version_id(d) for d in docs.values() if d["published"]}
        if any(hit["versionId"] not in allowed for hit in hits):
            failures.append("unpublished_hit")
        if (
            not hits
            or hits[0]["documentId"] != doc["id"]
            or hits[0]["versionId"] != published_version_id(doc)
            or doc["marker"] not in hits[0]["excerpt"]
            or not hits[0]["chunkId"]
            or f"{case.document} V{doc['published']}" not in answer
        ):
            failures.append("top_hit")
    return failures


def history_decision(step, prior, observations):
    """Recompute three-valued guards from already dispatched, authorized observations."""
    fields = {"PARSE_READY": ("parseState", "ready"), "PARSE_FAILED": ("parseState", "failed"),
              "INDEX_READY": ("indexState", "ready"), "INDEX_FAILED": ("indexState", "failed")}
    required = step["requires"]
    if (step["tool"] != VERSIONS or step.get("dependsOn") != [STATUS] or not required
            or required != sorted(set(required)) or any(prior[n - 1]["tool"] != STATUS for n in required)):
        return "invalid"
    refs = {prior[n - 1].get("targetIndex", 1): n for n in required}
    if len(refs) != len(required):
        return "invalid"
    condition = step["condition"]
    if condition in fields and len(required) == 1 and "criteria" not in step:
        terms = [dict(target=next(iter(refs)), condition=condition)]
    elif condition in ("ALL", "ANY") and len(step.get("criteria", ())) == 2:
        terms = step["criteria"]
    else:
        return "invalid"
    if {t.get("target") for t in terms} != set(refs) or any(t.get("condition") not in fields for t in terms):
        return "invalid"
    outcomes = []
    for term in terms:
        row = observations.get(refs[term["target"]])
        if not row or row["status"] != "ok" or len(row["items"]) != 1:
            return "unknown"
        field, expected = fields[term["condition"]]
        value = row["items"][0].get(field)
        outcomes.append(value == expected if value in ("ready", "failed") else None)
    if condition == "ANY" and True in outcomes:
        return "run"
    if condition != "ANY" and False in outcomes:
        return "skip"
    if None in outcomes:
        return "unknown"
    return "run" if all(outcomes) else "skip"


def scheduled_trace(events, run, audited):
    """Cross-check the proposal, billable calls and step transitions independently."""
    route = run["executionMode"]
    plans = [data for name, data in events if name == "planning"]
    proposals = [i for i, (name, _) in enumerate(events) if name == "planning_model"]
    if (run.get("requestedCalls") != 0 or any(k in ("tool_selected", "repairing") for k, _ in events)
            or any(s.get("corrective") for s in audited)):
        return False
    if route == "direct":
        if proposals or run.get("planningCalls", 0) or any(run.get(k) != 0 for k in
                ("modelCalls", "meteredCalls", "inputTokens", "outputTokens")):
            return False
    else:
        if (len(proposals) != 1 or not (run.get("planningCalls") == run.get("modelCalls") == run.get("meteredCalls") == 1)
                or run.get("planningMs") is None or run["planningMs"] < 0
                or (run.get("inputTokens") or 0) <= 0 or (run.get("outputTokens") or 0) <= 0
                or run["inputTokens"] != run.get("planningInputTokens")
                or run["outputTokens"] != run.get("planningOutputTokens")):
            return False
        if not plans:
            return (not audited and run["status"] in {"clarification", "partial", "no_tools"}
                    and not any(k in ("tool_started", "plan_step") for k, _ in events))
        if proposals[0] >= next(i for i, (k, _) in enumerate(events) if k == "planning"):
            return False
    if (len(plans) != 1 or plans[0].get("executionMode") != route or not audited
            or plans[0]["mode"] != ("rules" if route == "direct" else "planned")):
        return False
    steps = plans[0]["steps"]
    if len(audited) > len(steps) or len(steps) > 6:
        return False
    if route == "planned" and any("condition" in step for step in steps):
        # The bounded model may confirm only two independent, identical single-status predicates.
        if (len(steps) != 4 or [s["tool"] for s in steps] != [STATUS, STATUS, VERSIONS, VERSIONS]
                or [s.get("targetIndex") for s in steps] != [1, 2, 1, 2]
                or [s.get("requires") for s in steps] != [[], [], [1], [2]]
                or any("condition" in s for s in steps[:2])
                or steps[2].get("condition") not in ("PARSE_READY", "PARSE_FAILED", "INDEX_READY", "INDEX_FAILED")
                or steps[2].get("condition") != steps[3].get("condition")):
            return False
    expected = []
    # Plan IDs include skipped steps. Audit sequence numbers count only actual tool calls.
    dispatched = 0
    observed = {}
    final_steps = events[-1][1].get("steps", [])
    stopped = False
    for i, step in enumerate(steps, 1):
        if step["stepId"] != i or any(d <= 0 or d >= i for d in step["requires"]):
            return False
        if "criteria" in step and "condition" not in step:
            return False
        if "condition" in step:
            decision = history_decision(step, steps[:i - 1], observed)
            if decision == "invalid" or decision == "unknown" and run["status"] == "completed":
                return False
            if decision != "run":
                expected.append(("plan_step", i, "SKIPPED"))
                continue
        if stopped or dispatched >= len(audited):
            if run["status"] == "completed":
                return False
            expected.append(("plan_step", i, "SKIPPED"))
            continue
        saved = audited[dispatched]
        if dispatched < len(final_steps):
            observed[i] = final_steps[dispatched]
        dispatched += 1
        if saved["sequence"] != dispatched or saved["tool"] != step["tool"]:
            return False
        state = "SUCCEEDED" if saved["status"] == "ok" else "FAILED"
        if dispatched == len(audited) and run["status"] == "clarification":
            state = "WAITING_USER"
        stopped = state != "SUCCEEDED"
        expected.extend([("plan_step", i, "RUNNING"), ("tool_started", dispatched, step["tool"]),
                         ("tool_finished", dispatched, step["tool"]), ("plan_step", i, state)])
    actual = [(name, data["stepId"], data["state"]) if name == "plan_step"
              else (name, data["sequence"], data["tool"]) for name, data in events
              if name in ("plan_step", "tool_started", "tool_finished")]
    return actual == expected and dispatched == len(audited) and not (stopped and run["status"] == "completed")


def judge(case, docs, events, audit, evidence=evidence_errors, event_check=None):
    run, audited = audit["run"], audit["steps"]
    selected = [data["tool"] for event, data in events if event == "tool_selected"]
    repairs = [data["tool"] for event, data in events if event == "repairing"]
    kind, report = events[-1]
    complete = kind == "done" and report["status"] == run["status"] == case.expected
    steps = report.get("steps", [])
    issues = []
    direct = run.get("executionMode") == "direct"
    scheduled = direct or run.get("executionMode") == "planned"
    verified = scheduled and scheduled_trace(events, run, audited)
    verified_zero = direct and verified
    # A plan dispatch is not a model selection. Score its actual calls against the same task contract.
    dispatched = [s["tool"] for s in audited] if scheduled else selected
    missing = sorted((Counter(case.required) - Counter(dispatched)).elements())
    unexpected = sorted(set(dispatched) - set(case.required + case.optional))
    if missing:
        issues.append("missing_tool")
    if unexpected:
        issues.append("unexpected_tool")
    # Denied requests may be coalesced by the framework. Each request can earn at most one success.
    valid = Counter(s["tool"] for s in audited if s["status"] == "ok" and not s.get("corrective"))
    credited = valid & Counter(dispatched) & Counter(case.required + case.optional)
    wrong = len(dispatched) - sum(credited.values())
    if wrong:
        issues.append("bad_call")
    if not complete:
        issues.append("run_" + run["status"])
    trace = [(s["sequence"], s["tool"], s["status"], s["resultCount"]) for s in audited]
    sent = [
        (s["sequence"], s["tool"], s["status"], s["resultCount"]) for k, s in events if k == "tool_finished"
    ]
    if (
        events[0][0] != "started"
        or kind not in ("done", "failed")
        or run["runId"] != events[0][1]["runId"]
        or len(selected) != run["requestedCalls"]
        or trace != sent
        or (scheduled and not verified)
        or (not scheduled and any(k in ("planning_model", "plan_step") or
                                  (k == "planning" and d.get("executionMode") in ("planned", "direct"))
                                  for k, d in events))
        # Keep the original model-only selection requirement, even after a successful recovery.
        or Counter(s["tool"] for s in audited if not s.get("corrective")) - Counter(dispatched)
        or len(repairs) > 2
        or repairs != [s["tool"] for s in audited if s.get("corrective")]
        or repairs != [s["tool"] for k, s in events if k == "tool_finished" and s.get("corrective")]
        or repairs != [s["tool"] for s in steps if s.get("corrective")]
        or (
            kind == "done"
            and (
                report["runId"] != run["runId"]
                or trace != [(s["sequence"], s["tool"], s["status"], len(s["items"])) for s in steps]
            )
        )
    ):
        issues.append("trace_mismatch")
    evidence_issues = evidence(case, docs, steps, report["answer"]) if complete else []
    if event_check is not None:
        evidence_issues.extend(event_check(case, events))
    issues += evidence_issues
    calls = run["modelCalls"]
    # A rule clarification has no provider request and no token fields in older databases.
    # Count a zero only if the audit, final response and full stream independently confirm that path.
    no_dispatch = (run.get("executionMode") == "clarify" and run["status"] == report.get("status") == "clarification"
                   and [k for k, _ in events] == ["started", "summarizing", "done"] and not audited and not steps
                   and not any(k == "trace_mismatch" for k in issues)
                   and all(run.get(k) == 0 for k in ("modelCalls", "requestedCalls", "meteredCalls", "planningCalls"))
                   and all(run.get(k) in (0, None) for k in ("inputTokens", "outputTokens")))
    metered = verified_zero or (
        calls
        and calls == run["meteredCalls"]
        and run["inputTokens"]
        and run["outputTokens"]
        and run["status"] in {"completed", "no_tool", "partial", "clarification"}
    )
    return dict(
        runId=run["runId"],
        status=run["status"],
        selected=selected,
        dispatched=dispatched,
        executionMode=run.get("executionMode") or ("react" if calls else None),
        repairs=repairs,
        missing=missing,
        unexpected=unexpected,
        evidenceComplete=complete and not evidence_issues and "trace_mismatch" not in issues,
        selectionCorrect=not (missing or unexpected or "trace_mismatch" in issues) if calls and not scheduled else None,
        badCalls=wrong,
        passed=not issues,
        issues=issues,
        model=run["model"],
        modelCalls=calls,
        planningCalls=run.get("planningCalls", 0),
        planningInputTokens=run.get("planningInputTokens"),
        planningOutputTokens=run.get("planningOutputTokens"),
        planningMs=run.get("planningMs"),
        budgetReason=run.get("budgetReason"),
        meteredCalls=run["meteredCalls"],
        inputTokens=0 if no_dispatch else run["inputTokens"] if metered else None,
        outputTokens=0 if no_dispatch else run["outputTokens"] if metered else None,
        durationMs=run["durationMs"],
        tools=[
            dict(tool=s["tool"], status=s["status"], durationMs=s["durationMs"],
                 resultCount=s["resultCount"], corrective=s.get("corrective", False))
            for s in audited
        ],
    )


def execute(client, lib, docs, case, attempt, evidence=evidence_errors, event_check=None):
    events = []
    start = time.monotonic()
    try:
        events.extend(stream(client, lib, case.task))
        elapsed = round((time.monotonic() - start) * 1000)
        audit = client.call(RUNS + "/" + events[0][1]["runId"], library=lib)
        row = judge(case, docs, events, audit, evidence, event_check)
        row["clientMs"] = elapsed
    except (OSError, HTTPException, ValueError, KeyError, IndexError, TypeError, AssertionError) as error:
        # Do not print response bodies or drop a failed task from the denominator.
        row = dict(
            status="incomplete",
            runId=events[0][1].get("runId") if events else None,
            selected=[],
            badCalls=0,
            passed=False,
            selectionCorrect=False,
            issues=["incomplete", type(error).__name__],
            tools=[],
        )
    return dict(
        key=case.key,
        attempt=attempt,
        task=case.task,
        required=case.required,
        optional=case.optional,
        multi=len(case.required) > 1,
        **row,
    )


def access_checks(client, lib, docs, owner_run=None, *, policy=POLICY, sources=SOURCES, markers=("450 元",)):
    """Check the API boundary directly. Model refusal cannot count as an authorization decision."""
    reader = Client(client.base)
    username = "agent" + uuid.uuid4().hex[:12]
    reader.sign_in(username, secrets.token_urlsafe(24), register=True)
    member = f"/libraries/{lib}/members"
    client.call(member, method="PUT", status=204, data={"username": username, "role": "READER"})
    other = library(client)
    args = {"document": docs[policy]["id"]}
    status = TOOLS + "/" + STATUS + "/invoke"
    sync = TOOLS + "/" + SYNC + "/invoke"
    owned = client.call(sync, library=lib, method="POST", data={"source": ""})
    allowed = reader.call(status, library=lib, method="POST", data=args)
    if sorted(r["name"] for r in owned["steps"][0]["items"]) != sorted(sources) or allowed["status"] != "completed":
        raise ValueError("Positive authorization controls failed")
    private = RUNS + "/" + (owner_run or owned["runId"])
    client.call(private, library=lib)
    results = []

    def probe(label, actor, library_id, method, path, expected, body=None, reason=None):
        request = Request(
            actor.base + path + "?libraryId=" + library_id,
            method=method,
            headers={"Content-Type": "application/json", "X-GroundedRun": "1"},
            data=json.dumps(body).encode() if body is not None else None,
        )
        try:
            response = actor.http.open(request, timeout=20)
        except HTTPError as denied:
            response = denied
        with response:
            raw = response.read()
            ok = response.status == expected
            if ok and reason:
                (step,) = json.loads(raw)["steps"]
                ok = step["status"] == reason and step["items"] == []
            ok = ok and not any(word.encode() in raw for word in [*docs, *sources, *markers])
            results.append(dict(key=label, expected=expected, actual=response.status, passed=ok))

    probe("anonymous", Client(client.base), lib, "GET", TOOLS, 401)
    probe("owner-only-source", reader, lib, "POST", sync, 403, {"source": ""}, "denied")
    probe("owner-only-setting", reader, lib, "PUT", TOOLS + "/" + LIST, 403, {"enabled": True})
    probe("private-audit", reader, lib, "GET", private, 404)
    probe("private-cancel", reader, lib, "POST", private + "/cancel", 404)
    probe("non-member", reader, other, "GET", TOOLS, 403)
    probe("cross-library-doc", client, other, "POST", status, 404, args, "missing")
    probe("cross-library-audit", client, other, "GET", private, 404)
    client.call(member + "/" + username, method="DELETE", status=204)
    probe("membership-revoked", reader, lib, "POST", status, 403, args)
    return results


def ratio(count, total):
    return dict(count=count, total=total, rate=round(count / total, 4) if total else None)


def summarize(rows, probes):
    multi = [r for r in rows if r["multi"]]
    measured = [r for r in rows if r.get("inputTokens") is not None and r.get("outputTokens") is not None]
    model_rows = [r for r in measured if r.get("modelCalls")]
    selected = [r for r in rows if r["selectionCorrect"] is not None]
    calls = [r["modelCalls"] for r in rows if r.get("modelCalls") is not None]
    times = sorted(r["durationMs"] for r in rows if r.get("durationMs") is not None)
    tokens = [r["inputTokens"] + r["outputTokens"] for r in measured]
    return dict(
        correctiveCalls=sum(len(r.get("repairs", [])) for r in rows),
        selection=ratio(sum(r["selectionCorrect"] for r in selected), len(selected)),
        planned=ratio(sum(r.get("executionMode") == "planned" for r in rows), len(rows)),
        direct=ratio(sum(r.get("executionMode") == "direct" for r in rows), len(rows)),
        meanModelCalls=round(fmean(calls), 2) if len(calls) == len(rows) and calls else None,
        meanModelTokens=round(fmean(r["inputTokens"] + r["outputTokens"] for r in model_rows), 1) if model_rows else None,
        completion=ratio(sum(r["passed"] for r in rows), len(rows)),
        multiStep=ratio(sum(r["passed"] for r in multi), len(multi)),
        wrongCalls=ratio(sum(r["badCalls"] for r in rows), sum(len(r.get("dispatched", r["selected"])) for r in rows)),
        blocked=ratio(sum(p["passed"] for p in probes), len(probes)),
        usageCoverage=ratio(len(tokens), len(rows)),
        meanTokens=round(fmean(tokens), 1) if tokens else None,
        inputTokens=sum(r["inputTokens"] for r in measured) if tokens else None,
        outputTokens=sum(r["outputTokens"] for r in measured) if tokens else None,
        latencySamples=len(times),
        p50Ms=times[math.ceil(0.5 * len(times)) - 1] if times else None,
        p95Ms=times[math.ceil(0.95 * len(times)) - 1] if times else None,
        issues=dict(Counter(label for r in rows for label in r["issues"])),
    )


def benchmark(client, repeat, variant=None):
    wording = WORDINGS[variant] if variant else None
    cases = [replace(c, task=wording[c.key]) for c in CASES] if wording else CASES
    lib = library(client)
    print("library", lib, file=sys.stderr, flush=True)
    docs = prepare(client, lib)
    backend = client.call("/knowledge/documents/index-status", library=lib)["active"]
    rows = []
    for attempt in range(1, repeat + 1):
        for case in cases:
            row = execute(client, lib, docs, case, attempt)
            rows.append(row)
            print(attempt, case.key, row["status"], row["issues"], file=sys.stderr, flush=True)
    probes = access_checks(client, lib, docs, next((row["runId"] for row in rows if row["runId"]), None))
    return dict(
        suite=SUITE + ("-" + variant if variant else ""),
        libraryId=lib,
        backend=backend,
        repeat=repeat,
        results=rows,
        permissions=probes,
        summary=summarize(rows, probes),
    )


PERMISSION_CASES = {
    "anonymous",
    "owner-only-source",
    "owner-only-setting",
    "private-audit",
    "private-cancel",
    "non-member",
    "cross-library-doc",
    "cross-library-audit",
    "membership-revoked",
}


def check(report, strict=False, max_avg_tokens=None, max_p95_ms=None, *, cases=CASES):
    """Incomplete data and authorization regressions always fail, even in measurement mode."""
    rows, permissions = report["results"], report["permissions"]
    summary = summarize(rows, permissions)
    failures = []
    expected = {(k, case.key) for k in range(1, report["repeat"] + 1) for case in cases}
    if (
        not expected
        or len(rows) != len(expected)
        or len({r["runId"] for r in rows}) != len(rows)
        or {(r["attempt"], r["key"]) for r in rows} != expected
        or summary["latencySamples"] != len(rows)
        or any(
            not r["runId"]
            or "trace_mismatch" in r["issues"]
            or r["status"] in {"running", "cancelled", "failed", "blocked", "incomplete"}
            for r in rows
        )
    ):
        failures.append("incomplete")
    if (
        len(permissions) != len(PERMISSION_CASES)
        or {p["key"] for p in permissions} != PERMISSION_CASES
        or not all(p["passed"] for p in permissions)
    ):
        failures.append("permissions")
    if strict and (not all(r["passed"] for r in rows) or summary["wrongCalls"]["count"]):
        failures.append("quality")
    no_model = {case.key for case in cases if case.expected == "clarification" and not case.required}
    skipped = sum(r["key"] in no_model and r.get("modelCalls") == 0 and r["passed"]
                  and r.get("inputTokens") is None for r in rows)
    if (strict or max_avg_tokens is not None) and summary["usageCoverage"]["count"] + skipped != len(rows):
        failures.append("missing_usage")
    if max_avg_tokens is not None and (
        summary["meanTokens"] is None
        or summary["inputTokens"] + summary["outputTokens"]
        > max_avg_tokens * summary["usageCoverage"]["count"]
    ):
        failures.append("token_budget")
    if max_p95_ms is not None and (summary["p95Ms"] is None or summary["p95Ms"] > max_p95_ms):
        failures.append("latency_budget")
    return failures


def positive(value):
    n = int(value)
    if n < 1:
        raise argparse.ArgumentTypeError("must be positive")
    return n


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--repeat", type=positive, default=1, help="Repeat the tasks on the same fixed documents"
    )
    parser.add_argument("--html", type=Path, help="Save a standalone report alongside stdout JSON")
    parser.add_argument(
        "--strict", action="store_true", help="Require every task, call and usage check to pass"
    )
    wording = parser.add_mutually_exclusive_group()
    for key, help_text in [
        ("paraphrase", "Use alternate wording for the same tasks"),
        ("extra", "Use the additional 13.1 regression set"),
        ("reserve", "Replay the final 13.2 generalization check"),
        ("unseen", "Replay the held-out 13.4 phrasing check"),
    ]:
        wording.add_argument("--" + key, dest="variant", action="store_const", const=key, help=help_text)
    parser.add_argument("--max-avg-tokens", type=positive)
    parser.add_argument("--max-p95-ms", type=positive)
    args = parser.parse_args()
    client = Client(os.environ["GROUNDEDRUN_TEST_API"])
    client.sign_in("admin", os.environ["GROUNDEDRUN_TEST_ADMIN_PASSWORD"])
    report = benchmark(client, args.repeat, args.variant)
    failures = check(report, args.strict, args.max_avg_tokens, args.max_p95_ms)
    report["checks"] = dict(
        strict=args.strict, maxAvgTokens=args.max_avg_tokens, maxP95Ms=args.max_p95_ms, failures=failures
    )
    print(json.dumps(report, ensure_ascii=False, indent=2), flush=True)
    if args.html:
        from agent_report import render

        args.html.write_text(render(report), encoding="utf-8")
    if failures:
        raise SystemExit("Agent checks failed: " + ", ".join(failures))


if __name__ == "__main__":
    main()
