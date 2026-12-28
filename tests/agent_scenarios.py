"""Synthetic domains for diagnostics-13.5-v1. Keep prompts independent of the server rules."""
from dataclasses import dataclass

from evaluate_agent import LIST, SEARCH, STATUS, SYNC, VERSIONS


@dataclass(frozen=True)
class File:
    name: str
    body: str
    previous: str = ""
    broken_update: bool = False
    withdrawn: bool = False
    recovered: bool = False

    @property
    def revisions(self):
        """Chronological originals. None is a deliberately invalid PDF."""
        if self.recovered:
            if not self.previous or self.broken_update:
                raise ValueError("A recovered document needs an old and a corrected revision")
            return self.previous, None, self.body
        if self.broken_update:
            return self.body, None
        return (self.previous, self.body) if self.previous else (self.body,)

    @property
    def published(self):
        return None if self.withdrawn else len(self.revisions) - int(self.broken_update)


FILES = {
    "leave": File("休假细则.md", "星芽计划的陪护假每年可申请 9 天，需主管签字。",
                  "星芽计划的陪护假每年可申请 6 天。"),
    "intern": File("休假实习生版.txt", "实习生请假须提前两个工作日登记。", withdrawn=True),
    "invoice": File("票据报销指引.md", "远航项目的电子票据补交时限是 17 个工作日。", broken_update=True),
    "meal": File("票据餐补规则.txt", "夜班餐券的报销限额是每次 38 元。"),
    "pump": File("水泵巡检卡.txt", "PX-73 循环泵的滤芯更换周期为 460 小时。", broken_update=True),
    "pump_old": File("水泵速查表.md", "老式循环泵的滤芯更换周期为 300 小时。", withdrawn=True),
    "return": File("退货受理规范.md", "云雀系列耳机的到货破损反馈窗口为签收后 72 小时。",
                   "云雀系列耳机的到货破损反馈窗口为签收后 24 小时。"),
    "freight": File("退货运费说明.txt", "星河系列耳机的返修运费由服务站垫付。"),
}
SOURCES = ("人事公告", "财务共享中心", "设备值班站", "售后专栏")


@dataclass(frozen=True)
class Scenario:
    key: str
    domain: str
    kind: str
    task: str
    required: tuple
    targets: tuple = ()
    source: str = ""
    optional: tuple = ()

    @property
    def expected(self):
        return "clarification" if self.kind == "clarify" else "completed"

    @property
    def split(self):
        if self.kind in ("planning", "dynamic"):
            return "model"
        if self.kind == "transfer":
            return "transfer"
        if self.kind == "joint":
            return "stress"
        return "dev" if self.domain in ("人事", "财务") else "holdout"


# Tool multiplicities matter. A comparison requires two statuses AND two histories.
PAIR = (STATUS, VERSIONS, STATUS, VERSIONS)
DIAGNOSE = (LIST, STATUS, VERSIONS, SEARCH)
LIMITED = (LIST, STATUS, VERSIONS)
COMBINED = (STATUS, VERSIONS, SYNC)
SCENARIOS = (
    Scenario("hr-leave", "人事", "search", "星芽计划里陪护假一年能休几天呀，帮我翻下原文。",
             (SEARCH,), ("leave",)),
    Scenario("hr-feed", "人事", "source", "人事公告这个知识源上回同步成了吗？", (SYNC,), source=SOURCES[0]),
    Scenario("hr-which", "人事", "clarify", "帮忙找到《休假》，看看现在生效的是哪版。",
             (LIST,), ("leave", "intern")),
    Scenario("hr-only", "人事", "negative", "不用搜正文，只看《休假细则.md》的版本历史。", (VERSIONS,), ("leave",)),
    Scenario("hr-verify", "人事", "diagnose", "帮我找到休假细则，翻翻修订记录、查下索引，再搜星芽计划陪护假，确认实际命中。",
             DIAGNOSE, ("leave",)),
    Scenario("hr-intern", "人事", "negative", "先找一下休假实习生版.txt，核对是否下架和历史版本，别查正文。",
             LIMITED, ("intern",)),
    Scenario("hr-pair", "人事", "compare", "对比《休假细则.md》和《休假实习生版.txt》的版本历史和当前可检索版本。",
             PAIR, ("leave", "intern")),
    Scenario("hr-combo", "人事", "combined", "看看《休假细则.md》的索引和历史版本，顺便确认《人事公告》这个知识源的同步情况。",
             COMBINED, ("leave",), SOURCES[0], (LIST,)),

    Scenario("fin-late", "财务", "search", "远航项目的电子票据最晚多久补交？麻烦给我找出那段话。",
             (SEARCH,), ("invoice",)),
    Scenario("fin-feed", "财务", "source", "知识源财务共享中心最近同步顺利吗？", (SYNC,), source=SOURCES[1]),
    Scenario("fin-which", "财务", "clarify", "那份文件的索引已经就绪了吗？", ()),
    Scenario("fin-only", "财务", "negative", "不要查版本历史，只想知道《票据餐补规则.txt》有没有下架。",
             (STATUS,), ("meal",)),
    Scenario("fin-verify", "财务", "diagnose", "定位《票据报销指引》，核实解析、索引和以往版本，然后用远航项目电子票据补交时限试搜。",
             DIAGNOSE, ("invoice",)),
    Scenario("fin-meal", "财务", "negative", "无需检索片段，先找出《票据餐补规则》，检查索引状态和版本记录。",
             LIMITED, ("meal",)),
    Scenario("fin-pair", "财务", "compare", "《票据餐补规则.txt》和《票据报销指引.md》各自出过几版，现在生效的是哪个版本？",
             PAIR, ("meal", "invoice")),
    Scenario("fin-combo", "财务", "combined", "先查《财务共享中心》知识源的同步记录，再看《票据报销指引.md》解析是否正常和历次版本。",
             COMBINED, ("invoice",), SOURCES[1], (LIST,)),

    Scenario("ops-filter", "运维", "search", "PX-73 的循环泵隔多久换滤芯？库里有原文吗？", (SEARCH,), ("pump",)),
    Scenario("ops-feed", "运维", "source", "能帮我看看设备值班站上次同步有没有问题？", (SYNC,), source=SOURCES[2]),
    Scenario("ops-which", "运维", "clarify", "找一下水泵，确认现在能搜到哪一版。", (LIST,), ("pump", "pump_old")),
    Scenario("ops-only", "运维", "negative", "《水泵巡检卡.txt》目前哪版能查到？别查正文。", (STATUS,), ("pump",)),
    Scenario("ops-verify", "运维", "diagnose", "先翻出水泵巡检卡.txt，核对版本历史及解析结果，最后拿 PX-73 滤芯更换周期查查命中的是哪版。",
             DIAGNOSE, ("pump",)),
    Scenario("ops-old", "运维", "negative", "找找水泵速查表，确认撤下了没、以前有哪些版本，不用搜原文。",
             LIMITED, ("pump_old",)),
    Scenario("ops-pair", "运维", "compare", "水泵巡检卡.txt 跟水泵速查表.md 分别有几版？哪版还能检索？",
             PAIR, ("pump", "pump_old")),
    Scenario("ops-combo", "运维", "combined", "《水泵巡检卡.txt》前几次的版本和索引都帮我核实一下，另外看一下设备值班站这个来源同步了没有。",
             COMBINED, ("pump",), SOURCES[2], (LIST,)),

    Scenario("cs-window", "售后", "search", "云雀耳机签收后发现破损，多久内得反馈？查一下相关条款。", (SEARCH,), ("return",)),
    Scenario("cs-feed", "售后", "source", "想知道「售后专栏」最近一次同步的结果。", (SYNC,), source=SOURCES[3]),
    Scenario("cs-which", "售后", "clarify", "这个知识源最近同步过没？", ()),
    Scenario("cs-only", "售后", "negative", "只要《退货运费说明.txt》的修订记录，不要搜任何条款。", (VERSIONS,), ("freight",)),
    Scenario("cs-verify", "售后", "diagnose", "帮我查找退货受理规范，看看过去的版本和索引，再检索云雀耳机到货破损，核对返回的版本。",
             DIAGNOSE, ("return",)),
    Scenario("cs-freight", "售后", "negative", "别查原文，翻出退货运费说明.txt 后，看看出过几版，现在可检索的是哪版？",
             LIMITED, ("freight",)),
    Scenario("cs-pair", "售后", "compare", "请比较《退货受理规范.md》与《退货运费说明.txt》的历史版本和生效情况。",
             PAIR, ("return", "freight")),
    Scenario("cs-combo", "售后", "combined", "《售后专栏》这个来源上次同步咋样？也查查《退货受理规范.md》的版本记录和可检索版本。",
             COMBINED, ("return",), SOURCES[3], (LIST,)),

    Scenario("cross-1", "跨部门", "compare", "分别列出《票据报销指引.md》和《水泵巡检卡.txt》的版本历史，告诉我现在各是哪版生效。",
             PAIR, ("invoice", "pump")),
    Scenario("cross-2", "跨部门", "compare", "休假实习生版.txt 与退货受理规范.md 各自的版本记录和当前可检索版本呢？",
             PAIR, ("intern", "return")),
    Scenario("cross-3", "跨部门", "compare", "把《退货运费说明.txt》和《休假细则.md》的解析情况、版本历史放一块儿比较下。",
             PAIR, ("freight", "leave")),
    Scenario("cross-4", "跨部门", "compare", "对比一下水泵速查表.md 和票据餐补规则.txt 的历次版本、是否下架。",
             PAIR, ("pump_old", "meal")),
)


# Additional five-tool probes. Keep them out of the original 36-case denominator.
JOINT = (*DIAGNOSE, SYNC)
STRESS = (
    Scenario("joint-hr", "人事", "joint",
             "先找出《休假细则》，查版本记录和索引，再搜星芽计划陪护假核对命中，最后确认《人事公告》的同步情况。",
             JOINT, ("leave",), SOURCES[0]),
    Scenario("joint-fin", "财务", "joint",
             "定位票据报销指引，翻下历史版本和解析结果，用远航项目电子票据试搜，顺便看下财务共享中心同步成功了吗？",
             JOINT, ("invoice",), SOURCES[1]),
    Scenario("joint-ops", "运维", "joint",
             "帮忙找一下水泵巡检卡，核实历次版本和索引，搜 PX-73 循环泵滤芯看看命中，再看看《设备值班站》这个来源的同步记录。",
             JOINT, ("pump",), SOURCES[2]),
    Scenario("joint-cs", "售后", "joint",
             "先翻出退货受理规范，看看以前有哪些版本、哪版能检索，再用云雀耳机到货破损试搜，另查《售后专栏》上次同步的结果。",
             JOINT, ("return",), SOURCES[3]),
    Scenario("joint-cross-a", "跨部门", "joint",
             "先查找《票据餐补规则》，核实索引与修订记录，拿夜班餐券报销限额试搜一下，同时确认《人事公告》同步了没？",
             JOINT, ("meal",), SOURCES[0]),
    Scenario("joint-cross-b", "跨部门", "joint",
             "找到退货运费说明.txt 后看它的版本历史、解析状态，再查星河耳机返修运费对应的原文，也帮我看一下财务共享中心上次同步成功了吗？",
             JOINT, ("freight",), SOURCES[1]),
    Scenario("joint-cross-c", "跨部门", "joint",
             "先定位《水泵巡检卡》，核对现在生效的版本和更新记录，然后检索 PX-73 滤芯更换周期，另外看看售后专栏这个知识源的同步情况。",
             JOINT, ("pump",), SOURCES[3]),
    Scenario("joint-cross-d", "跨部门", "joint",
             "找找休假细则，核实索引、修订记录，用星芽计划的陪护假天数试搜一下。设备值班站最近一次同步顺利吗？",
             JOINT, ("leave",), SOURCES[2]),
)


# Freeze these new cross-department prompts before comparing the two execution paths.
TRANSFER = (
    Scenario("transfer-1", "跨部门", "transfer",
             "定位《退货受理规范》，看下解析和历次版本，搜一下云雀耳机到货破损确认命中。财务共享中心最近一次同步正常吗？",
             JOINT, ("return",), SOURCES[1]),
    Scenario("transfer-2", "跨部门", "transfer",
             "请找到《票据报销指引》，看看以前有哪些版本和当前索引，拿远航项目票据补交时限试搜，另外查查《售后专栏》同步结果。",
             JOINT, ("invoice",), SOURCES[3]),
    Scenario("transfer-3", "跨部门", "transfer",
             "翻出水泵巡检卡，再对一下修订记录和解析情况，用 PX-73 滤芯更换周期试搜。人事公告上回同步怎么样？",
             JOINT, ("pump",), SOURCES[0]),
    Scenario("transfer-4", "跨部门", "transfer",
             "先帮忙找到休假细则，核实出过几版和哪版能检索，再检索星芽计划陪护假，顺便确认财务共享中心上次同步结果。",
             JOINT, ("leave",), SOURCES[1]),
    Scenario("transfer-5", "跨部门", "transfer",
             "请定位《退货运费说明》，查状态和版本历史，确认索引后搜星河耳机返修运费，再看《设备值班站》这个知识源最近同步过没？",
             JOINT, ("freight",), SOURCES[2]),
    Scenario("transfer-6", "跨部门", "transfer",
             "找一下票据餐补规则.txt，看看过去的版本和索引状态。检索夜班餐券报销限额核实命中，也帮我看看售后专栏最近一次同步。",
             JOINT, ("meal",), SOURCES[3]),
    Scenario("transfer-7", "跨部门", "transfer",
             "先定位休假细则.md，核实修订记录、解析和索引情况，再用星芽计划的陪护假试搜，顺带问下《售后专栏》的同步情况。",
             JOINT, ("leave",), SOURCES[3]),
    Scenario("transfer-8", "跨部门", "transfer",
             "查找《水泵巡检卡》，翻下版本记录和生效情况，试搜 PX-73 循环泵的滤芯，最后查一下《财务共享中心》这个知识源的同步状态。",
             JOINT, ("pump",), SOURCES[1]),
)


# Tasks requiring a model on 14.2. Keep exact wording and tool contracts across versions.
MODEL = (
    Scenario("plan-1", "人事", "planning", "先定位《休假细则》，看看索引和修订记录，用“星芽计划陪护假”试搜。",
             DIAGNOSE, ("leave",)),
    Scenario("plan-2", "财务", "planning", "帮忙找到《票据报销指引》，核实解析状态和历史版本，再搜“远航项目电子票据补交时限”核对首条命中。",
             DIAGNOSE, ("invoice",)),
    Scenario("plan-3", "运维", "planning", "我想分别了解水泵巡检卡的索引和版本历史，先找到这个文件，再查这些状态。",
             LIMITED, ("pump",)),
    Scenario("plan-4", "售后", "planning", "先找出《退货受理规范》，分别给我版本历史和当前可检索版本。",
             LIMITED, ("return",)),
    Scenario("plan-5", "跨部门", "planning", "找到《票据餐补规则》，看索引和历史版本，拿“夜班餐券报销限额”试搜，再查《设备值班站》同步情况。",
             JOINT, ("meal",), SOURCES[2]),
    Scenario("plan-6", "跨部门", "planning", "请定位《水泵巡检卡》，核对解析状态和修订记录，再检索“PX-73 滤芯更换周期”，另外看看《人事公告》最近同步过没。",
             JOINT, ("pump",), SOURCES[0]),
    Scenario("plan-7", "跨部门", "planning", "翻出退货运费说明，分别核实解析、历次版本、检索星河耳机返修运费的命中和财务共享中心的同步情况。",
             JOINT, ("freight",), SOURCES[1]),
    Scenario("plan-8", "跨部门", "planning", "先找一下《休假细则》，检查历史版本和可检索状态，检索“星芽计划陪护假”验证命中，顺便确认售后专栏同步成功了吗？",
             JOINT, ("leave",), SOURCES[3]),
    Scenario("dynamic-1", "财务", "dynamic", "为什么新版没有生效？请定位《票据报销指引》，检查索引和历史版本，再搜远航项目电子票据补交时限验证命中。",
             DIAGNOSE, ("invoice",)),
    Scenario("dynamic-2", "运维", "dynamic", "定位《水泵巡检卡》，看历史版本、解析状态，再用 PX-73 滤芯更换周期试搜，分析原因。",
             DIAGNOSE, ("pump",)),
    Scenario("dynamic-3", "跨部门", "dynamic", "为什么查到的版本不同？找到《休假细则》，检查索引和修订记录，检索星芽计划陪护假，再核对《设备值班站》的同步情况。",
             JOINT, ("leave",), SOURCES[2]),
    Scenario("dynamic-4", "跨部门", "dynamic", "定位《退货受理规范》，核实解析、版本历史，检索云雀耳机到货破损确认实际命中，再查《人事公告》的同步情况，分析原因。",
             JOINT, ("return",), SOURCES[0]),
)
