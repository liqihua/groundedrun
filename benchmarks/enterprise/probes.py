"""Small answer/citation check and controlled counterfactuals, never pooled with the raw questions."""
import json
import re
import uuid

from benchmark import MODES, check_snapshot, ranked, usage
from corpus import ROOT, cases, question, read_page, save, upload
from test_agent_stream import RUNS, stream
from test_document_locations import wait_version

# Each disjunction is one factual anchor. Require every anchor in BOTH the answer and
# cited text on reference pages. This is a screening signal, not a semantic correctness judge.
ANCHORS = {
    "d4966": ["经济", "关键词|关键字", "倒排"],
    "d4964": ["创建", "知识库", "文档|文件", "索引"],
    "d3628": ["上下文", "检索", "变量|提示词|提示语"],
    "d1103": ["文档", "配额|套餐", "账单|升级"],
    "d14287": ["chat-messages|发送对话消息", "Chatflow"],
    "d2980": ["blocking", "阻塞|非流式|一次性"],
    "d1357": ["负载均衡", "密钥|Key"],
    "d5003": ["并行", "代码|模板"],
    "d377": ["docker compose", "pull", "up"],
    "d5501": ["URL", "头部|请求头|header", "正文|请求体|body"],
    "f5681": ["ragflow", "API\\s*key|密钥", "地址|baseurl"],
    "f5026": ["索引", "向量", "全文|BM25"],
    "f3552": ["自定义", "分隔符|分割符"],
    "f3438": ["xlsx", "csv"],
    "f1991": ["空|未检索|未命中", "判断|分支|兜底|固定回复"],
    "f1996": ["阈值|最低相关度", "分块|片段|测试"],
    "f4829": ["分类", "历史"],
    "f4336": ["发布", "链接|分享"],
    "f5838": ["STORAGE_S3_ENDPOINT"],
    "f4096": ["邀请", "链接|成员"],
}


def anchored(text, patterns):
    return all(re.search(p, text, re.I) for p in patterns)


def qa(api, work, cache):
    refs = {c[0]: c for c in cases()}
    folder = work / "qa"
    folder.mkdir(exist_ok=True)
    snapshots = {k: json.loads((work / (k + ".json")).read_text()) for k in "df"}
    for suite in snapshots.values():
        check_snapshot(api, suite)
    for key, anchors in ANCHORS.items():
        case = refs[key]
        text = question(cache, case)
        suite = snapshots[key[0]]
        lib = suite["library"]
        lookup = {d["id"]: (k, d) for k, d in suite["documents"].items()}
        path = folder / (key + ".json")
        if path.exists():
            existing = json.loads(path.read_text())
            if existing.get("library") != lib or not existing.get("runId"):
                raise ValueError("Review interrupted QA request " + key)
            continue
        thread = str(uuid.uuid4())
        save(path, dict(thread=thread, library=lib))
        response = api.ask(lib, thread, question=text, experience=False, rerank=False)
        audit = api.call("/chat/runs/" + response["runId"], library=lib)
        run = audit["run"]
        if (run["question"] != text or run["status"] != response["status"] or run["answer"] != response["answer"]
                or run["threadId"] != thread or run["runId"] != response["runId"]):
            raise ValueError("Mismatched answer")
        citations = run["citations"]
        pages = ranked([dict(h["source"], version=h["source"]["versionNumber"]) for h in citations], lookup)
        evidence = "\n".join(h["text"] for k, h in zip(pages, citations) if k in case[2])
        matched = bool(evidence) and run["status"] == "completed"
        full = matched and anchored(evidence, anchors) and anchored(run["answer"], anchors)
        save(path, dict(key=key, library=lib, runId=run["runId"], status=run["status"], answer=run["answer"],
                        citations=citations, pages=pages, reference=matched, anchors=full, metrics=audit["metrics"]))
        print(key, run["status"], matched, full, flush=True)
    for suite in snapshots.values():
        check_snapshot(api, suite)


# An issue is a symptom, not the state oracle. The same task is replayed with identical
# file name, issue title and scope against a broken update and a repaired copy.
FAULT_PAGES = {"d28329": "d187", "d7263": "d200", "d7829": "d183",
               "f5078": "f080", "f6145": "f079", "f4891": "f090"}


def assess_state(events, detail, doc, latest, published, parse):
    report, run = events[-1][1], detail["run"]
    evidence = [i for s in report.get("steps", []) if s["tool"] == "getDocumentStatus"
                and s["status"] == "ok" for i in s["items"]]
    correct = len(evidence) == 1 and (
        evidence[0]["file"]["documentId"], evidence[0]["latestVersion"],
        evidence[0]["searchableVersion"], evidence[0]["parseState"]) == (doc, latest, published, parse)
    answer = report.get("answer", "")
    supported = (events[-1][0] == "done" and report["runId"] == run["runId"]
                 and run["status"] == report["status"] == "completed" and correct
                 and f"当前可检索版本为 V{published}。" in answer and ("解析失败" in answer) == (parse == "failed")
                 and sum(s["tool"] == "getDocumentStatus" and s["status"] == "ok" for s in detail["steps"]) == 1)
    return dict(passed=supported, observed=correct, answer=answer, run=run, tools=detail["steps"],
                tokens=usage(run, events, detail["steps"]))


def replay(api, work, cache):
    path = work / "replay.json"
    if path.exists():
        raise ValueError("Use an empty replay output. Do not overwrite earlier results")
    refs = {c[0]: c for c in cases()}
    result = []
    for key, page in FAULT_PAGES.items():
        name, raw = read_page(cache, page)
        lib = api.call("/libraries", method="POST", status=201, data={"name": "17.2-" + uuid.uuid4().hex[:8]})["id"]
        doc = upload(api, lib, name, raw)["documentId"]
        wait_version(api, lib, doc, 1)
        task = question(cache, refs[key]) + "\n现场文件是《" + name + "》。请核实它的解析、索引状态和当前可检索版本。"
        for latest, published, parse in ((2, 1, "failed"), (3, 3, "ready")):
            broken = parse == "failed"
            upload(api, lib, "update.pdf" if broken else name, b"%PDF-invalid" if broken else raw,
                   f"{ROOT}/{doc}/versions")
            state = wait_version(api, lib, doc, latest, failed=broken)
            if (state["latestVersion"], state["searchableVersion"], state["parseState"]) != (latest, published, parse):
                raise ValueError("Failed to reproduce expected state")
            for mode, options in MODES.items():
                events = list(stream(api, lib, task, **options))
                audit = api.call(RUNS + "/" + events[0][1]["runId"], library=lib)
                obs = assess_state(events, audit, doc, latest, published, parse)
                if mode == "low" and (obs["run"]["startedCalls"] or obs["run"]["maxModelCalls"]):
                    raise ValueError("Budget violation")
                result.append(dict(key=key, mode=mode, library=lib, version=latest, **obs))
                save(path, result)
                print(key, latest, mode, obs["passed"], flush=True)


def review_window(hits, guide=False):
    """TurnEvidence.collect for a single query, no previous turns, rewrite or experience."""
    return [h for h in hits[:5 if guide else 3] if (h["ranking"].get("bm25Rank") is not None or
                                    (h["ranking"].get("vectorScore") or 0) >= .40)]


def trace_qa(api, work, cache):
    """Read stored evidence only. No new completion, generation or tool request."""
    rows = []
    refs = {c[0]: c for c in cases()}
    for key, anchors in ANCHORS.items():
        case = refs[key]
        path = work / "qa" / (key + ".json")
        r = json.loads(path.read_text())
        d = api.call("/chat/runs/" + r["runId"], library=r["library"])
        if (d["run"]["question"] != question(cache, case) or d["run"]["threadId"] is None
                or d["run"]["status"] != r["status"] or d["metrics"]["rewriteEnabled"] or d["experiences"]):
            raise ValueError("QA context mismatch")
        suite = json.loads((work / (key[0] + ".json")).read_text())
        lookup = {doc["id"]: (k, doc) for k, doc in suite["documents"].items()}
        facts = []
        reviews = [s for s in d["spans"] if s["stage"] == "review"]
        if len(reviews) != len(d["searches"]):
            raise ValueError("Review grouping changed")
        for search, review in zip(d["searches"], reviews):
            hits = search["hits"]
            candidates = review_window(hits, d["metrics"]["promptVersion"] == "qa-17.4-guide-v1")
            count = re.search(r"候选 (\d+) 条，采纳 (\d+) 个片段", review["summary"])
            if not count or int(count[1]) != len(candidates):
                raise ValueError("Unable to reconstruct review window")
            pages = ranked([dict(h["source"], version=h["source"]["versionNumber"]) for h in hits], lookup)
            selected = [p for p, hit in zip(pages, hits) if hit in candidates]
            text = "\n".join(hit["text"] for p, hit in zip(pages, hits) if p in case[2] and hit in candidates)
            facts.append(dict(pages=pages, reviewed=selected, accepted=int(count[2]), anchorMatch=anchored(text, anchors),
                              nextToReview=text, summary=review["summary"]))
        rows.append(dict(key=key, steps=facts, status=r["status"], reference=r["reference"],
                         top5=bool(set(case[2]).intersection(facts[0]["pages"][:5])),
                         reviewed=any(set(case[2]).intersection(s["reviewed"]) for s in facts),
                         clues=any(s["anchorMatch"] for s in facts), accepted=any(s["accepted"] for s in facts)))
    save(work / "qa-trace.json", rows)
    print({k: sum(r[k] for r in rows) for k in ("top5", "reviewed", "clues", "accepted", "reference")})


def retrieval(api, work, cache):
    """Separate document discovery from the Agent's tool choice. No title rewriting."""
    folder = work / "retrieval"
    folder.mkdir(exist_ok=True)
    suites = {k: json.loads((work / (k + ".json")).read_text()) for k in "df"}
    for suite in suites.values():
        check_snapshot(api, suite)
    for key, topic, gold, sha in cases():
        title = question(cache, (key, topic, gold, sha))
        suite = suites[key[0]]
        lookup = {d["id"]: (k, d) for k, d in suite["documents"].items()}
        path = folder / (key + ".json")
        row = json.loads(path.read_text()) if path.exists() else dict(library=suite["library"], key=key)
        if row["library"] != suite["library"] or key != row["key"]:
            raise ValueError("Snapshot mismatch")
        for mode in ("vector", "bm25", "rerank"):
            if mode in row:
                continue
            result = api.call("/knowledge/search?explain=true", method="POST", library=suite["library"],
                              data=dict(question=title, mode=mode))
            if mode == "rerank" and result["trace"]["rerank"]["status"] not in ("applied", "empty"):
                raise ValueError("Unexpected reranker fallback")
            hits = result["hits"]
            if any(h["ranking"]["mode"] != mode for h in hits):
                raise ValueError("Search mode mismatch")
            row[mode] = ranked([dict(h["source"], version=h["source"]["versionNumber"], chunkId=h["chunkId"])
                                for h in hits], lookup)
            save(path, row)
        print(key, flush=True)
    for suite in suites.values():
        check_snapshot(api, suite)
