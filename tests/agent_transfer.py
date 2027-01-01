"""Frozen synthetic document states and explicit reference conditions for round 16.5."""
import hashlib
import json
import re
from dataclasses import asdict, dataclass
from pathlib import Path

from agent_guard_cases import GuardCase
from agent_scenarios import File
from evaluate_agent import LIST, SEARCH, STATUS, SYNC, VERSIONS

SUITE = "diagnostics-16.5-v1"
SOURCES = ("排班联络处", "验收窗口", "班组动态", "运营简报", "工艺快讯", "服务周刊", "交接中心", "物料公告")
# Domain, file names, failed latest parses (neither / left / right / both), searchable facts.
DOMAINS = (
    ("配音", "录音棚预约表", "对白返工单", "", "苍鹭场次预留九十分钟", "琥珀角色补录三句"),
    ("盐场", "晒池轮换簿", "收盐作业卡", "A", "南滩轮换间隔四天", "北堤收盐安排在周五"),
    ("咖啡", "生豆分级表", "杯测记录表", "B", "高原批次每袋三十公斤", "山泉批次留样七杯"),
    ("制鞋", "鞋楦清点册", "试穿回访表", "AB", "松风系列有十二副鞋楦", "白鹭系列回访期为十天"),
    ("装帧", "书脊压印规程", "护封打样单", "B", "青檀书脊印金两遍", "山河护封需打样五张"),
    ("花滑", "冰场分区图", "赛前磨刀表", "AB", "北辰队在东区热身", "长星队于上午九点磨刀"),
    ("修表", "擒纵轮维修卡", "防水测试单", "A", "莲池批次更换六枚轮片", "芦苇批次复检两次"),
    ("农机", "插秧机领用表", "旋耕机调度单", "", "春野站领用四台插秧机", "望湖组调度定在周六"),
    ("绳结", "绳材配色本", "结艺课程表", "AB", "潮声作品需要赤色绳五米", "春水课时长八十分钟"),
    ("旅拍", "外景勘察单", "底片交付约定", "", "竹林外景集合在西门", "松岛套系交付一百张底片"),
    ("水族", "鱼缸换水日历", "造景石领料单", "B", "青湾展缸周二换水", "石桥景组领取玄武岩六块"),
    ("纸鸢", "骨架绑扎图", "放飞场次单", "A", "轻燕骨架有八处绑点", "逐云场次下午三点开始"),
    ("烫金", "箔材核价单", "模版返修表", "A", "霞光箔材每卷计价九十元", "星尘模版返修限期三天"),
    ("帆船", "系泊分配单", "风帆借还簿", "B", "南星号分配在七号泊位", "晨曦队归还两套风帆"),
    ("洗护", "织物送洗流程", "衣架归还表", "", "云杉制服每周三送洗", "紫竹组归还三十只衣架"),
    ("香料", "香草晾晒卡", "研磨批次簿", "AB", "银叶批次晾晒七天", "木樨批次细磨三遍"),
)


# Second, disjoint set, frozen after the initial transfer experiment. Keep the status distribution stable.
HOLDOUT = (
    ("油画", "罩染工序表", "颜料试色卡", "", "浅湾系列罩染三层", "蓝溪试色板需干燥五天"),
    ("潜水", "船潜点名册", "气瓶复验单", "A", "珊瑚组早晨六点登船", "深湾站复验二十支气瓶"),
    ("雪板", "雪板打蜡单", "雪杖领用簿", "B", "疾风组使用蓝色底蜡", "寒松队领用十副雪杖"),
    ("蜂场", "巢箱巡查册", "取蜜计划表", "AB", "槐荫场巡查十二个巢箱", "松坡场每周四取蜜"),
    ("刻章", "印石选配表", "印泥试用册", "B", "青山印石留边两毫米", "朝露印泥试用四盒"),
    ("杂技", "空竹走台单", "顶碗道具簿", "AB", "流星组走台二十分钟", "银环组备用瓷碗八只"),
    ("焗烤", "烤炉预热表", "面胚醒发单", "A", "石窑预热四十五分钟", "麦田面胚需醒发两次"),
    ("测绘", "标杆布点表", "水准复测单", "", "东峡段设有八根标杆", "南岭段周一复测"),
    ("露营", "帐篷搭建卡", "营灯租借单", "AB", "山麓营位使用六枚地钉", "杉林营地借出九盏营灯"),
    ("调香", "前调配比单", "留香测试册", "", "晓雾香型含三份雪松", "秋林香型留香五小时"),
    ("攀岩", "岩点布设图", "定线评审单", "B", "红杉线设有十八个岩点", "晚霞线在周三评审"),
    ("编钟", "钟架装配单", "校音登记册", "A", "西侧钟架需要两根横梁", "春雷钟校音三轮"),
    ("酿醋", "醋缸编号表", "陈酿轮转册", "A", "高粱批次使用七号缸", "桂花批次陈酿十个月"),
    ("茶席", "茶具布置图", "席位轮班表", "B", "远山席摆放六个茶杯", "溪畔席下午两点轮班"),
    ("木偶", "提线调整单", "木偶补妆表", "", "金雀木偶有十三根提线", "翠竹角色每日补妆两次"),
    ("绒绣", "绣线对色卡", "绣框借用表", "AB", "晨光图样使用十四色绣线", "溪谷班借用四只绣框"),
)
HOLDOUT_SOURCES = ("筹备组", "设备周报", "场务快报", "值班通讯", "采购月报", "演练台", "事务公报", "调配中心")


def fixtures(domains):
    files = {}
    for n, (_, left, right, failed, first, second) in enumerate(domains):
        for side, name, text, ext in (("A", left, first, ".md"), ("B", right, second, ".txt")):
            broken = side in failed
            files[f"{side}{n}"] = File(name + ext, text + "。", "" if broken else name + "待复核。",
                                      broken_update=broken, recovered=not broken and n % 4 == 1)
    return files


@dataclass(frozen=True)
class Suite:
    name: str
    domains: tuple
    sources: tuple
    files: dict
    filename: str


TRANSFER = Suite(SUITE, DOMAINS, SOURCES, fixtures(DOMAINS), "agent_transfer_questions.json")
FINAL = Suite("diagnostics-16.5-holdout-v1", HOLDOUT, HOLDOUT_SOURCES, fixtures(HOLDOUT), "agent_transfer_holdout.json")
SUITES = {"transfer": TRANSFER, "holdout": FINAL}
FILES = TRANSFER.files
FIELDS = {"+": "PARSE_READY", "-": "PARSE_FAILED", "i+": "INDEX_READY", "i-": "INDEX_FAILED"}
# Labels are authored separately from the wording. Each expression names the document to check,
# not necessarily the document whose history will be read. Indices of failed updates are pending.
KINDS = ("single_all", "single_any", "handoff", "trailing", "joint_all", "joint_any",
         "group", "per_file", "pair_control", "pipeline")
CONTROLS = ("ambiguous", "blocked", "pending")


@dataclass(frozen=True)
class Task(GuardCase):
    expression: str = ""
    destinations: str = ""
    choice: str = ""

    @property
    def expected(self):
        return {"blocked": "clarification", "pending": "partial"}.get(self.kind, "completed")

    @property
    def control(self):
        return self.kind in CONTROLS

    @property
    def guarded(self):
        return self.kind not in ("pair_control", "pipeline", "blocked")

    def conditions(self):
        return predicates(self.expression, self.destinations)


def predicates(expression, destinations):
    """Expected guard(s) for each history, including those which must not execute."""
    if expression in ("", "-"):
        return {}
    if expression in ("each+", "each-"):
        return {side: ("ALL", ((side, FIELDS[expression[-1]]),)) for side in destinations}
    if not re.fullmatch(r"[AB]i?[+-](?:[&|][AB]i?[+-])?", expression):
        raise ValueError(f"Unexpected condition: {expression}")
    terms = tuple((s[0], FIELDS[s[1:]]) for s in re.split("[&|]", expression))
    return {side: ("ANY" if "|" in expression else "ALL", terms) for side in destinations}


def truth(condition, broken):
    operator, terms = condition
    values = []
    for side, state in terms:
        if state.startswith("INDEX") and side in broken:
            values.append(None)
        else:
            values.append((side in broken) == state.endswith("FAILED"))
    if operator == "ANY":
        return True if True in values else None if None in values else False
    return False if False in values else None if None in values else True


def task(suite, n, slot, spec):
    domain, _, _, broken, first, second = suite.domains[n]
    kind, expr, dest, text, *answer = spec
    key = ("t" if suite is TRANSFER else "u") + f"{n:02d}-{slot:02d}"
    choice = answer[0] if answer else ""
    if kind not in KINDS + CONTROLS or len(answer) > 1 or (kind == "ambiguous") != bool(choice):
        raise ValueError(key)
    if (kind == "blocked" and dest != "") or (kind != "blocked" and dest not in ("A", "B", "AB")):
        raise ValueError(key)
    source = suite.sources[n % len(suite.sources)]
    words = {"A": suite.files[f"A{n}"].name, "B": suite.files[f"B{n}"].name,
             "S": source, "Q": first if dest == "A" else second}
    text = text.format(**words)
    guards = predicates(expr, dest)
    if kind == "pipeline":
        return Task(key, domain, kind, text, (LIST, STATUS, VERSIONS, SEARCH, SYNC), (dest + str(n),), source)
    if kind == "pair_control":
        return Task(key, domain, kind, text, (STATUS, VERSIONS) * 2, (f"A{n}", f"B{n}"),
                    histories=(f"A{n}", f"B{n}"))
    if kind == "blocked":
        return Task(key, domain, kind, text, ())
    statuses = list(dict.fromkeys(side for _, terms in guards.values() for side, _ in terms))
    if choice:
        statuses = ["A", "B"]
    verdict = {side: truth(guard, broken) for side, guard in guards.items()}
    if not guards or (None in verdict.values()) != (kind == "pending"):
        raise ValueError(f"Unexpected unknown state: {key}")
    histories = tuple(f"{side}{n}" for side in dest if verdict[side])
    required = (STATUS,) * len(statuses) + (VERSIONS,) * len(histories)
    return Task(key, domain, kind, text, required, tuple(f"{side}{n}" for side in statuses),
                histories=histories, expression=expr, destinations=dest, choice=choice)


def cohort(suite=TRANSFER):
    raw = json.loads(Path(__file__).with_name(suite.filename).read_text(encoding="utf-8"))
    if list(raw) != [d[0] for d in suite.domains]:
        raise ValueError("Missing or reordered domains")
    return tuple(task(suite, n, i, row) for n, rows in enumerate(raw.values()) for i, row in enumerate(rows))


def fingerprint(cases, suite=TRANSFER):
    data = dict(suite=suite.name, files={k: asdict(v) for k, v in suite.files.items()}, sources=suite.sources,
                cases=[asdict(c) for c in cases])
    return hashlib.sha256(json.dumps(data, ensure_ascii=False, sort_keys=True).encode()).hexdigest()
