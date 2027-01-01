"""Render only into the private workspace. Issue titles, excerpts and responses are untrusted text."""
import argparse
from html import escape
import json
import os
from pathlib import Path
from urllib.parse import quote

from dataset import HERE, MANIFEST, PRODUCTS, cases, question
from score import BACKENDS, TREES, read, summarize


def page_link(page):
    repo = MANIFEST["roots"][page[0]]
    path = quote(MANIFEST["pages"][page][0])
    href = f"https://github.com/{repo['repo']}/blob/{repo['commit']}/{path}"
    return f'<a href="{href}" target="_blank" rel="noopener noreferrer">{page}</a>'


def detail(record, trial, reviews):
    qa = record["qa"]
    review = reviews.get(qa["review"], {})
    intro = ("严格通过" if qa["correct"] else "等价证据" if qa["reviewed_full"] else "未通过" if qa["completed"] else "资料不足")
    lines = [f'<article><b>{qa["version"]} · {intro}</b>']
    for mode, label in (("auto", "自动"), ("low", "低成本"), ("qa", "问答")):
        score = record[mode]
        status = escape(score["status"])
        pages = " ".join(page_link(p) for p in trial[mode]["pages"][:5]) or "无"
        lines.append(f'<p>{label} · {status} · {score["calls"]} 次 · {score["tokens"]:,} Token<br>{pages}</p>')
    run = trial["qa"]["run"]
    lines.append(f'<pre>{escape(run["answer"])}</pre>')
    for c, key in zip(run["citations"], trial["qa"]["cited"], strict=True):
        label = "支撑" if c["number"] in review.get("supports", []) else "未计入"
        lines.append(f'<blockquote>[{c["number"]}] {page_link(key)} · V1 §{c["source"]["ordinal"]} · '
                     f'{label}<br>{escape(c["excerpt"])}</blockquote>')
    if review:
        lines.append(f'<p class="note">{escape(review["note"])}</p>')
    lines.append(f'<small>问答运行号 {escape(run["runId"])}</small></article>')
    return "".join(lines)


def render(work, reviews):
    content = []
    for db, name in BACKENDS.items():
        rows = list(read(work, db, reviews))
        sums = summarize(rows)
        records = {(r["id"], r["mode"], r["version"]): r for r in rows}
        content.append(f'<section id="{db}"><h2>{name}</h2><div class="scroll"><table><thead><tr>'
                       '<th>样本 · 基线 → 初测 → 两次修正</th><th>完成</th><th>命中</th><th>完成且命中</th>'
                       '<th>严格正确</th><th>有效引用 / 总引用</th><th>调用</th><th>Token</th></tr></thead><tbody>')
        for group, mode, label in (("issues", "auto", "真实问题 · 自动"), ("issues", "low", "真实问题 · 低成本"),
                                   ("issues", "qa", "真实问题 · 问答"), ("supported", "qa", "有直接依据 · 问答"),
                                   ("open", "qa", "证据不全 · 问答"), ("faq", "qa", "FAQ · 问答")):
            scores = [sums[f"{group}/{mode}/{v}"] for v in TREES]
            content.append(f'<tr><th>{label} ({scores[0]["n"]})</th>')
            for k in ("completed", "hit", "grounded", "correct", "relevant", "calls", "tokens"):
                pair = " → ".join(f'{s[k]}/{s["citations"]}' if k == "relevant" else f"{s[k]:,}"
                                  for s in scores if k in s and not (k == "correct" and group == "open"))
                content.append(f'<td>{pair or "—"}</td>')
            content.append("</tr>")
        content.append("</tbody></table></div><h3>逐题核验</h3>")
        for case in cases():
            key = case["id"]
            label = "FAQ" if "line" in case else "RAGFlow" if key.startswith("r") else "MaxKB"
            title = question(work / "data", case)
            qa = [records[key, "qa", v] for v in TREES]
            outcome = ["正确" if q["correct"] else "等价证据" if q["reviewed_full"] else "未通过" if q["completed"] else "拒答" for q in qa]
            flags = [label]
            if case["facts"] and not qa[-1]["completed"]:
                flags.append("仍误拒")
            if not qa[0]["completed"] and qa[-1]["correct"]:
                flags.append("已改善")
            if qa[-1]["completed"] and not qa[-1]["correct"]:
                flags.append("严格未通过")
            url = f"https://github.com/{PRODUCTS[key[0]]}/issues/{key[1:]}"
            origin = "" if label == "FAQ" else f'<a href="{url}" target="_blank" rel="noopener noreferrer">原问题</a>'
            refs = " ".join(page_link(p) for p in case["pages"])
            content.append(f'<details data-flags="{" ".join(flags)}"><summary><span>{label} · {key}</span> '
                           f'{escape(title)}<b>{" → ".join(outcome)}</b></summary>'
                           f'<p>{origin}　参考页 {refs}　{"有直接依据" if case["facts"] else "证据不全"}</p><div class="pair">')
            for version, tree in TREES.items():
                record = {m: records[key, m, version] for m in ("auto", "low", "qa")}
                trial = json.loads((work / db / tree / (key + ".json")).read_text())
                content.append(detail(record, trial, reviews))
            content.append("</div></details>")
        content.append("</section>")
    return (HERE / "report.html").read_text().replace("<!--CONTENT-->", "".join(content))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workspace", type=Path)
    parser.add_argument("--reviews", type=Path, default=HERE / "reviews.json")
    args = parser.parse_args()
    os.umask(0o077)
    if args.workspace.resolve().is_relative_to(HERE.parents[2]):
        parser.error("Use a private directory outside the checkout")
    html = render(args.workspace, json.loads(args.reviews.read_text()))
    (args.workspace / "report.html").write_text(html, encoding="utf-8")
