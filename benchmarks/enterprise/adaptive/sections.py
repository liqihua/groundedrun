"""Small layout controls. Run after each checkout starts, outside the issue metering session."""
import argparse
import csv
import json
import os
from pathlib import Path
import uuid

from measure import COMBINATION, HERE
from trial import verify_checkout
from material import api_client
from assess import GUIDES
from test_document_locations import upload, wait_version

# Synthetic, disclosed development examples. Both steps are required in every question.
TASKS = {
    "dispatch": ("如何预约货位和签收货单？", "打开排期页面，点击预约货位。", "在交接页选择签收货单。"),
    "export": ("应用中如何导出交接记录并且设置文件格式？", "进入交接记录页面，点击【导出】。", "选择交接记录的文件格式并点击保存。"),
    "equipment": ("如何在应用中登记设备和分配工位？", "打开资产清单，点击登记设备。", "进入排班页面，选择分配工位。"),
}
LAYOUTS = ("paragraphs", "chapters", "missing", "separate")


def documents(layout, first, last):
    a = "# 操作手册\n\n## 第一步\n\n" + first
    b = "## 第二步\n\n" + last
    return {"paragraphs": [a + "\n\n" + last], "chapters": [a + "\n\n" + b],
            "missing": [a], "separate": [a, "# 其他手册\n\n" + b]}[layout]


def prepare(api, folder):
    target = folder / "libraries.json"
    if target.exists():
        return json.loads(target.read_text())
    libraries = {}
    for key, (_, first, last) in TASKS.items():
        for layout in LAYOUTS:
            lib = api.call("/libraries", method="POST", status=201,
                           data={"name": "段落对照-" + uuid.uuid4().hex[:12]})["id"]
            versions = []
            for i, raw in enumerate(documents(layout, first, last)):
                doc = upload(api, lib, f"source-{i}.md", raw.encode())
                wait_version(api, lib, doc["documentId"], 1)
                versions.append(doc["versionId"])
            libraries[key + "/" + layout] = dict(library=lib, versions=versions)
    target.write_text(json.dumps(libraries))
    return libraries


def run(folder, version, checkout):
    verify_checkout(checkout, version, COMBINATION)
    api = api_client()
    libraries = prepare(api, folder)
    with (folder / f"layout-{version}.csv").open("x", newline="") as f:
        writer = csv.writer(f, lineterminator="\n")
        writer.writerow(["version", "task", "layout", "status", "citations", "exact_pair", "cross_section"])
        for key, (question, first, last) in TASKS.items():
            for layout in LAYOUTS:
                info = libraries[key + "/" + layout]
                lib = info["library"]
                answer = api.ask(lib, str(uuid.uuid4()), question=question, experience=False, rewrite=False, rerank=False)
                audit = api.call("/chat/runs/" + answer["runId"], library=lib)
                run = audit["run"]
                if (audit["metrics"]["promptVersion"] != GUIDES.get(version, GUIDES["18.4"])
                        or run["status"] not in ("completed", "insufficient")
                        or run["citations"] != answer["citations"]
                        or audit["searches"][0]["trace"]["backend"] != "pgvector"):
                    raise ValueError("Unexpected configuration or output")
                citations = run["citations"]
                if any(c["source"]["versionId"] not in info["versions"] or c["excerpt"] not in c["text"]
                       or f'{c["excerpt"]} [{c["number"]}]' not in run["answer"] for c in citations):
                    raise ValueError("Unlinked citation")
                pair = ([c["excerpt"] for c in citations] == [first, last]
                        and len({c["source"]["versionId"] for c in citations}) == 1
                        and len({c["source"]["chunkId"] for c in citations}) == 2)
                cross = len({c["source"]["heading"] for c in citations}) > 1
                writer.writerow([version, key, layout, run["status"], len(citations), int(pair), int(cross)])
                f.flush()
    verify_checkout(checkout, version, COMBINATION)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("release", choices=COMBINATION)
    parser.add_argument("checkout", type=Path)
    args = parser.parse_args()
    if args.folder.resolve().is_relative_to(HERE.parents[2]):
        parser.error("Use a private workspace outside this checkout")
    os.umask(0o077)
    args.folder.mkdir(exist_ok=True)
    run(args.folder, args.release, args.checkout)
