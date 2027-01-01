"""Standalone prompt check. The synthetic titles are never added to the product corpus."""
import csv
import json
from pathlib import Path
import subprocess
import textwrap
from urllib.request import Request, urlopen

HERE = Path(__file__).resolve().parent
SOURCE = "src/main/java/io/github/liqihua/groundedrun/chat/IntentPlanner.java"
TREES = ["70e391641aa4ff62059d6ded142df1781c3a4a21", "e6e0885c817d8f9e99cc89a709505e50fe9d93ec"]


def classify(tree, title):
    source = subprocess.check_output(["git", "-C", str(HERE), "show", tree + ":" + SOURCE], text=True)

    def block(key):
        return textwrap.dedent(source.split(key + ' = """')[1].split('"""')[0]).lstrip("\n")

    body = dict(model="qwen3:1.7b", stream=False, think=False, format=json.loads(block("SCHEMA")),
                messages=[dict(role="system", content=block("POLICY")), dict(role="user", content=title)],
                options=dict(temperature=0, num_ctx=12288, num_predict=144))
    request = Request("http://127.0.0.1:11434/api/chat", data=json.dumps(body).encode(),
                      headers={"Content-Type": "application/json"})
    with urlopen(request, timeout=90) as f:
        return json.loads(json.load(f)["message"]["content"])["intent"]


if __name__ == "__main__":
    with (HERE / "probe.csv").open() as f:
        cases = list(csv.DictReader(f))
    for tree in TREES:
        print(tree, sum(classify(tree, c["question"]) == c["expected"] for c in cases), "/", len(cases))
