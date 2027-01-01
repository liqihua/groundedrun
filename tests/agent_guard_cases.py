"""15.4 synthetic holdout. Generate the same marked tasks for both APIs without consulting their output."""
import hashlib
import json
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from random import Random

from agent_scenarios import File, Scenario
from evaluate_agent import STATUS, VERSIONS

SUITE = "diagnostics-15.4-v1"
DOMAINS = (
    ("窑炉", "烧成曲线", "釉色档案", "雾青釉保温时间为 52 分钟。", "云砂釉样板编号为 ST-207。"),
    ("航测", "测区交接单", "像控点簿", "风岬测区须在周三完成交接。", "星谷组要复核 16 处标记。"),
    ("剧本", "对白校勘表", "分镜备忘", "桦木篇对白共有 21 段。", "西风篇分为 38 个镜头。"),
    ("制茶", "采青约定", "焙火笔记", "红岩园采青于 9 点结束。", "初春批次焙火需 48 分钟。"),
    ("天文", "观星日志", "巡天排程", "碧湾站观星开放到 23 点。", "枫桥站每夜巡天 3 次。"),
    ("织造", "纬纱清册", "织机维护单", "雨丝系列纬纱共 7 色。", "竹影机组每 19 天检查一次。"),
)
FILES = {}
for i, (_, left, right, first, second) in enumerate(DOMAINS):
    FILES[f"x{i}"] = File(left + ".md", first, broken_update=True)
    FILES[f"y{i}"] = File(right + ".txt", second, right + "为试用稿。", recovered=True)
SOURCES = ("隔离公告栏",)

# Unrelated domains reserved for the final transfer test. The older version is still searchable
# on each broken update. Each healthy document has two valid revisions rather than a recovery.
TRANSFER = (
    ("水文", "水尺校准单", "河口采样卡", "湾口每隔 40 分钟采样。"),
    ("冷链", "装车验温单", "冷库交班册", "冷库每班清点 14 组托盘。"),
    ("乐器", "琴桥装配表", "音色验收册", "木管组每周试音 2 次。"),
    ("陶印", "篆刻委托书", "拓印留样簿", "天河印谱保留 8 套样张。"),
    ("制糖", "糖浆过滤表", "煮糖班次单", "夏季煮糖排班为 4 班。"),
    ("地铁", "站台巡查单", "接驳时刻表", "东门末班车为 22 点 45 分。"),
)
TRANSFER_FILES = {}
for i, (_, left, right, fact) in enumerate(TRANSFER):
    TRANSFER_FILES[f"x{i}"] = File(left + ".txt", left + "由值班员签署。", broken_update=True)
    TRANSFER_FILES[f"y{i}"] = File(right + ".md", fact, right + "由调度组登记。")


@dataclass(frozen=True)
class GuardCase(Scenario):
    histories: tuple = ()

    @property
    def split(self):
        return "guards"


def sample(seed):
    """Balance true/false, left/right and single/pair targets. Answers are authored, not inferred from task text."""
    rng = Random(seed)
    cases = []
    for i, (domain, *_) in enumerate(DOMAINS):
        bad, good = f"x{i}", f"y{i}"
        a, b = rng.sample((bad, good), 2)
        title = {key: "《" + FILES[key].name + "》" for key in (a, b)}
        both = title[a] + rng.choice(("和", "与", "、")) + title[b]

        def add(kind, text, statuses, histories):
            required = (STATUS,) * len(statuses) + (VERSIONS,) * len(histories)
            lead = rng.choice(("", "麻烦你", "请", "劳驾，", "帮我", "辛苦了，"))
            noun = rng.choice(("历次版本", "版本历史", "修订记录", "历史版本", "版本记录"))
            task = lead + text.replace("#", noun) + "。"
            cases.append(GuardCase(f"g{len(cases):02}", domain, kind, task, required, statuses, histories=histories))

        for key in (a, b):
            ready = key == good
            name = title[key]
            add("conjunction", rng.choice((
                f"如果{name}解析成功且索引就绪，再调出#",
                f"先核实{name}，只有解析通过并且索引正常才列#",
                f"看一下{name}，解析和索引都成功的话就翻翻#",
            )), (key,), (key,) if ready else ())
            add("disjunction", rng.choice((
                f"核查{name}，若解析失败或索引失败再看#",
                f"要是{name}解析出错或者索引异常，接着列#",
                f"仅当{name}的解析、索引至少一项失败时才查#",
            )), (key,), () if ready else (key,))
            other = b if key == a else a
            add("handoff", rng.choice((
                f"若{name}解析失败，去翻{title[other]}的#",
                f"看{name}最新一版的解析情况，只有失败才调出{title[other]}的#",
                f"{name}没解析成功的话，帮忙列一下{title[other]}的#",
            )), (key,), () if ready else (other,))

        # Identical operators with different truth values, and a named target repeated in the consequent.
        yes = i % 2 == 0
        left = "失败" if (a == bad) == yes else "成功"
        right = "失败" if b == bad else "成功"
        add("joint_guard", f"如果{title[a]}解析{left}且{title[b]}解析{right}，列出后者的#",
            (a, b), (b,) if yes else ())
        left = "失败" if a == good else "成功"
        right = "失败" if (b == good) == yes else "成功"
        add("joint_guard", f"若{title[a]}解析{left}或者{title[b]}解析{right}，就查看{title[a]}的#",
            (a, b), () if yes else (a,))
        for state, key in (("成功", good), ("失败", bad)):
            add("per_file", rng.choice((
                f"分别检查{both}，仅对解析{state}的文档列出#",
                f"逐一核对{both}的解析状态，哪份解析{state}就看哪份的#",
                f"检查{both}，只查解析{state}的那份的#",
            )), (a, b), (key,))
        if yes:
            add("group_guard", f"先查{both}，只要有一份解析失败就查两份的#", (a, b), (a, b))
        else:
            add("group_guard", f"看{both}，两份都解析成功才列出各自的#", (a, b), ())
        add("pair_control", f"分别核对{both}的解析状态和#，分析原因", (a, b), (a, b))
    rng.shuffle(cases)
    return tuple(cases)


def cohort(split):
    cases = sample(3828690935)
    if split == "guards":
        return cases
    filename = {"paraphrase": "agent_guard_paraphrases.json", "blind": "agent_guard_blind.json",
                "challenge": "agent_guard_transfer.json"}[split]
    prompts = json.loads(Path(__file__).with_name(filename).read_text(encoding="utf-8"))
    originals = {c.key: c for c in cases}
    result = []
    for key, text in prompts.items():
        case = originals[key]
        label = TRANSFER[int(case.targets[0][1:])][0] if split == "challenge" else case.domain
        result.append(replace(case, task=text, key=split[0] + key, domain=label))
    return tuple(result)


def fingerprint(cases, files=FILES, suite=SUITE):
    contract = dict(suite=suite, sources=SOURCES, files={k: asdict(v) for k, v in files.items()},
                    cases=[asdict(c) for c in cases])
    return hashlib.sha256(json.dumps(contract, sort_keys=True, ensure_ascii=False).encode()).hexdigest()
