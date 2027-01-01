"""15.5 transfer set. The oracle comes from the synthetic document states, never the API or a judge model."""
from dataclasses import replace
import json
from pathlib import Path

from agent_guard_cases import GuardCase
from agent_scenarios import File
from evaluate_agent import STATUS, VERSIONS

SUITE = "diagnostics-15.5-v1"
# V2 outcomes include both ready, both broken and both mixed orders.
PILOT = (
    ("陶笛", "调音手册", "开孔工单", False, True),
    ("灌溉", "渠首放水表", "机井台账", True, False),
    ("园林", "乔木编号册", "苗圃轮值表", False, False),
    ("客运", "班车派车单", "车站换乘图", True, True),
    ("刺绣", "绣线登记册", "样片收发单", True, False),
    ("摄影", "灯位说明", "镜头借用表", False, True),
    ("烘焙", "烤箱点检表", "出炉记录单", True, True),
    ("档案", "移交签收单", "借卷须知", False, False),
)
VARIANTS = (
    ("制帽", "帽檐样式表", "裁剪规程", True, True),
    ("蜂场", "蜂箱巡检簿", "取蜜日程", False, False),
    ("皮划艇", "艇库清单", "桨叶规格", True, False),
    ("灯塔", "值守日志", "灯器校准表", False, True),
    ("皮影", "影偶装箱单", "戏台搭建图", False, False),
    ("铸造", "砂型卡片", "浇注顺序表", True, True),
    ("育种", "田间测记表", "种子留样单", False, True),
    ("展陈", "布展详图", "展柜点交簿", True, False),
)


HOLDOUT = (
    ("潜水", "气瓶清册", "下潜计划", False, False),
    ("版画", "木刻技法", "套印说明", True, False),
    ("葡萄园", "嫁接台账", "采收批次表", False, True),
    ("钟表", "摆轮图册", "机芯调试单", True, True),
    ("漆器", "描金样本", "打磨工序单", True, True),
    ("越野", "补给点分布表", "路标布置图", False, True),
    ("速递", "包装指引", "包裹交接单", True, False),
    ("舞蹈", "排练日历", "服装领取表", False, False),
)
DOMAINS = {"pilot": PILOT, "variants": VARIANTS, "hybrid": HOLDOUT}


def documents(domains):
    files = {}
    for n, (domain, left, right, x, y) in enumerate(domains):
        for key, title, ext, failed in (("a", left, ".md", x), ("b", right, ".txt", y)):
            files[f"{key}{n}"] = File(title + ext, f"{domain}组请在周三复核{title}。",
                                     "" if failed else f"{title}原在周二复核。", broken_update=failed)
    return files


FILES = {split: documents(domains) for split, domains in DOMAINS.items()}


def contracts(split="hybrid"):
    """Keep the reference request and the expected observations separate from its paraphrase."""
    domains, files = DOMAINS[split], FILES[split]
    rows = []
    for n, (domain, _, _, x, y) in enumerate(domains):
        a, b = f"a{n}", f"b{n}"
        pair = (a, b)
        left, right = (f"《{files[k].name}》" for k in pair)
        both = left + ("与" if n % 2 else "和") + right
        noun = ("历史版本", "历次版本", "修订记录", "版本历史")[n % 4]

        def add(kind, request, targets, histories):
            required = (STATUS,) * len(targets) + (VERSIONS,) * len(histories)
            rows.append(GuardCase(f"h{len(rows):03}", domain, kind, request.replace("#", noun) + "。",
                                  required, targets, histories=histories))

        # Mix the two directions on new material, with both directions for every state combination.
        if split == "variants" or split == "hybrid" and n % 2:
            noun = ("更新记录", "历史版本", "版本记录", "修订历史")[n % 4]
            add("conjunction", f"{left}的解析和索引都成功后才能查#", (a,), () if x else (a,))
            add("disjunction", f"若{right}解析或索引有一个失败，就调出#", (b,), (b,) if y else ())
            add("handoff", f"确认{left}是否解析成功，如果失败就查询{right}的#", (a,), (b,) if x else ())
            add("handoff", f"如果{right}解析正常，请给我{left}的#", (b,), () if y else (a,))
            add("joint_guard", f"仅当{left}解析失败并且{right}解析成功，才查前者的#",
                pair, (a,) if x and not y else ())
            add("joint_guard", f"如果{left}解析成功或{right}解析失败，就展示后者的#",
                pair, (b,) if not x or y else ())
            for failed in (False, True):
                state = "失败" if failed else "成功"
                subset = tuple(k for k in pair if files[k].broken_update == failed)
                add("per_file", f"逐一核对{both}，解析{state}的才查其#", pair, subset)
            add("group_guard", f"若{both}都解析失败，请列出两份的#", pair, pair if x and y else ())
            add("group_guard", f"{both}中只要有一份解析成功，就把两份的#列出来", pair,
                pair if not x or not y else ())
            add("joint_guard", f"请核对{both}，如果前者解析成功且后者解析失败，列出各自的#",
                pair, pair if not x and y else ())
            add("pair_control", f"请分析{both}各自的解析状态和#，说明原因", pair, pair)
            continue

        add("conjunction", f"只有{left}解析成功且索引就绪才列出#", (a,), () if x else (a,))
        add("disjunction", f"如果{right}解析失败或索引出错，才查看#", (b,), (b,) if y else ())
        add("handoff", f"先核对{right}，若解析失败再去查{left}的#", (b,), (a,) if y else ())
        add("handoff", f"若{left}通过解析，就列出{right}的#", (a,), () if x else (b,))
        add("joint_guard", f"若{left}解析成功并且{right}解析失败，调出后者的#",
            pair, (b,) if not x and y else ())
        add("joint_guard", f"若{left}解析失败或{right}解析成功，就查看前者的#",
            pair, (a,) if x or not y else ())
        for failed in (True, False):
            expect = "失败" if failed else "成功"
            subset = tuple(k for k in pair if files[k].broken_update == failed)
            request = (f"逐个检查{both}，只调出解析{expect}的文件的#" if failed
                       else f"逐份确认{both}的解析情况，解析{expect}的才需要查它的#")
            add("per_file", request, pair, subset)
        add("group_guard", f"{both}两份都解析成功时，才各自列出#", pair, pair if not x and not y else ())
        add("group_guard", f"检查{both}，若其中有一份解析失败就列出两份的#", pair, pair if x or y else ())
        add("joint_guard", f"先检查{both}，若前者解析失败且后者解析成功，调出两份的#",
            pair, pair if x and not y else ())
        add("pair_control", f"请核对{both}各自的解析状态和#，并分析原因", pair, pair)
    return tuple(rows)


def cohort(split="hybrid"):
    path = "agent_hybrid_questions.json" if split == "hybrid" else f"agent_hybrid_{split}.json"
    prompts = json.loads(Path(__file__).with_name(path).read_text(encoding="utf-8"))
    cases = contracts(split)
    if prompts.keys() != {case.key for case in cases}:
        raise ValueError("Hybrid cohort is missing tasks or contains unexpected keys")
    return tuple(replace(c, task=prompts[c.key]) for c in cases)


def branch_metrics(rows):
    conditional = [r for r in rows if r["kind"] != "pair_control"]

    def unsafe(row):
        return any(i.startswith("branch_") for i in row["issues"])

    return dict(tasks=len(conditional), violations=sum(unsafe(r) for r in conditional),
                firstViolations=sum(unsafe(r) for r in conditional if r["attempt"] == 1))


def gate(report):
    failures = []
    if any(m["completion"]["count"] * 10 < m["completion"]["total"] * 9
           for m in report["generalization"]["rounds"]):
        failures.append("completion_target")
    if report["branches"]["violations"]:
        failures.append("unsafe_branch")
    if report["summary"]["usageCoverage"]["count"] != len(report["results"]):
        failures.append("missing_usage")
    return failures
