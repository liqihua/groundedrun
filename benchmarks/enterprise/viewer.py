"""Build a self-contained local inspection page. Never publish the generated file."""
import json
from pathlib import Path

from benchmark import BASELINE
from compare import by_mode, load, totals
from corpus import HERE, ISSUES, MANIFEST, PRODUCTS, cases, question


def payload(work, summary):
    root = work.parent
    baseline = {}
    if summary["base"] != BASELINE:
        baseline = load(HERE / "results" / (summary["backend"] + ".csv"))
    pages = {}
    for key, (path, _, _) in MANIFEST["pages"].items():
        ref = MANIFEST["roots"][PRODUCTS[key[0]]]
        pages[key] = f"https://github.com/{ref['repo']}/blob/{ref['commit']}/{path}"
    rows = []
    for case in cases():
        key, topic, refs, _ = case
        data = json.loads((work / "trials" / (key + ".json")).read_text())
        row = dict(key=key, topic=topic, refs=refs, title=question(root / "data", case), raw=data["raw"][:5],
                   issue=f"https://github.com/{ISSUES[key[0]]}/issues/{key[1:]}", result=summary["keys"][key])
        if baseline:
            row["before"] = {m: by_mode(baseline[key], m) for m in ("auto", "low")}
        for mode in ("auto", "low"):
            item = data[mode]
            row[mode] = dict(run=item["run"], tokens=item["tokens"], answer=item["answer"], pages=item["pages"][:5],
                             tools=[t["tool"] + " / " + t["status"] for t in item["tools"]])
        answer = work / "qa" / (key + ".json")
        if answer.exists():
            qa = json.loads(answer.read_text())
            row["qa"] = {k: qa[k] for k in ("answer", "pages", "status", "runId")}
        rows.append(row)
    before = {m: totals(baseline.values(), m) for m in ("auto", "low")} if baseline else None
    return dict(summary=summary["overall"], pages=pages, rows=rows, db=summary["backend"], before=before)


def render(work, summary):
    template = Path(__file__).with_name("viewer.html").read_text(encoding="utf-8")
    if summary["base"] != BASELINE:
        template = template.replace("17.2", "17.4")
    # GitHub titles and API responses are untrusted data, including in the HTML parser.
    data = json.dumps(payload(work, summary), ensure_ascii=False).replace("<", "\\u003c")
    (work / "report.html").write_text(template.replace("/*DATA*/null", data), encoding="utf-8")
