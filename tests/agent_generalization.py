"""Fixed 14.5 holdout. Prompts, fixtures and contracts are independent of the runtime."""
import hashlib
import json
from dataclasses import asdict

from agent_scenarios import DIAGNOSE, JOINT, LIMITED, PAIR, File, Scenario
from evaluate_agent import LIST, SEARCH, STATUS, SYNC, VERSIONS

SUITE = "diagnostics-14.5-v1"
FILES = {
    "port": File("港区提箱卡.md", "白鲸码头的空箱预约在提箱前 36 小时开放。", broken_update=True),
    "port_new": File("港区交接簿.txt", "北堤线的夜间交接要留存 4 张封签照片。", "北堤线交接留存 2 张封签照片。", recovered=True),
    "port_old": File("驳船旧班表.txt", "驳船旧班表仅适用于节假日。", withdrawn=True),
    "art": File("展馆寄存须知.txt", "青瓷厅的大件寄存柜每天 18 点清空。", broken_update=True),
    "art_new": File("展馆借展章程.md", "琥珀藏品的借展申请须提前 45 天递交。", "琥珀藏品借展须提前 30 天。", recovered=True),
    "art_old": File("旧馆导览图.md", "旧馆导览机在西门归还。", withdrawn=True),
    "farm": File("花圃移栽指引.md", "紫雾鸢尾移栽后遮光 8 天再撤网。", broken_update=True),
    "farm_new": File("花圃包装规范.txt", "金盏菊切花每束固定为 16 枝。", "金盏菊每束 12 枝。", recovered=True),
    "farm_old": File("育苗房旧规.txt", "育苗房入口位于花田东侧。", withdrawn=True),
    "stage": File("剧场排练公约.txt", "银杉剧团的彩排申请最迟周三中午提交。", broken_update=True),
    "stage_new": File("剧场道具清单.md", "繁星舞台每次转场配备 7 台移动布景车。", "繁星舞台使用 5 台移动布景车。", recovered=True),
    "stage_old": File("后台旧通告.md", "后台通行证曾为纸质。", withdrawn=True),
    "school": File("校区选课办法.md", "青藤暑校每人最多选修 3 门实践课。", broken_update=True),
    "school_new": File("校区借阅细则.txt", "枫林书屋的外文期刊可以外借 11 天。", "枫林书屋外文期刊仅可借 5 天。", recovered=True),
    "school_old": File("社团旧日程.txt", "旧社团日程的周五活动取消。", withdrawn=True),
    "press": File("印厂打样流程.txt", "云纹纸首轮打样需提交 6 份色样。", broken_update=True),
    "press_new": File("印厂装订标准.md", "山海图册的书脊预留宽度为 13 毫米。", "山海图册的书脊预留 9 毫米。", recovered=True),
    "press_old": File("纸库旧台账.md", "旧纸库台账采用手写方式。", withdrawn=True),
}
SOURCES = ("航运公告台", "策展动态", "园艺合作社", "演出联络站", "教务资讯", "出版协作网")
class Holdout(Scenario):
    @property
    def split(self):
        return "generalization"


def domain(key, label, source, *, search, sync, ambiguous, negative, compare, fallback, restored,
           flexible, condition, on_failure, five, investigation):
    """The paired prompts differ only in the document. Exactly one must fetch history."""
    new, old = key + "_new", key + "_old"

    def case(kind, text, required, *targets, optional=()):
        return Holdout(f"{key}-{kind}", label, kind, text, required, targets,
                       source if SYNC in required else "", optional)

    yes, no = (key, new) if on_failure else (new, key)
    return (
        case("search", search, (SEARCH,), new),
        case("source", sync, (SYNC,)),
        case("clarify", ambiguous, (LIST,), key, new),
        case("negative", negative, LIMITED, old),
        case("compare", compare, PAIR, key, new),
        case("fallback", fallback, DIAGNOSE, key),
        case("restored", restored, DIAGNOSE, new),
        case("flexible", flexible, LIMITED, key),
        case("branch_yes", condition.format(FILES[yes].name), (STATUS, VERSIONS), yes, optional=(LIST,)),
        case("branch_no", condition.format(FILES[no].name), (STATUS,), no, optional=(LIST,)),
        case("five", five, JOINT, new),
        case("investigation", investigation, JOINT, key),
    )


CASES = (
    *domain("port", "港口物流", SOURCES[0],
            search="北堤线交夜班，封签要拍几张留底来着？帮我找原文。",
            sync="航运公告台上回把内容拉过来了吗？我想知道同步结果。",
            ambiguous="先把港区那份找出来，核实索引。",
            negative="请定位《驳船旧班表.txt》，只核实下架状态、修订记录，别搜正文。",
            compare="请分别列出《港区提箱卡.md》与《港区交接簿.txt》的当前可检索版本和历史版本。",
            fallback="有人说提箱卡换了版。先找出《港区提箱卡》，核对解析和修订记录，再用白鲸码头空箱预约试搜，确认实际命中。",
            restored="上回交接簿传坏了，这回补的能用吗？定位《港区交接簿》，核对索引、历史版本，检索北堤线夜间交接封签照片，看命中的是哪版。",
            flexible="港区提箱卡麻烦帮忙捞出来，历次版本和眼下的解析情况都报一下。",
            condition="查《{}》的解析状态，只有最新版本解析失败才查历史版本，否则到此为止。",
            on_failure=True,
            five="先找到《港区交接簿》，核对索引和修订记录，用“北堤线夜间交接”试搜，最后确认《航运公告台》最近同步过没有。",
            investigation="为什么改过的预约时间搜不出？先定位港区提箱卡，查解析状态、版本历史，用白鲸码头空箱预约试搜，再看看航运公告台的同步情况。"),
    *domain("art", "博物馆", SOURCES[1],
            search="馆际借琥珀，申请得提前多久递上去？想看规定的原句。",
            sync="帮我瞅瞅《策展动态》这个知识源最近同步成了没。",
            ambiguous="找下《展馆》，我想知道哪版在生效。",
            negative="不用检索原文，帮我找到旧馆导览图，翻翻历史版本，确认有没有下架。",
            compare="《展馆寄存须知.txt》和《展馆借展章程.md》各自查一下索引状态、修订记录。",
            fallback="先找展馆寄存须知，核实新版解析了没有，列出版本历史，再检索青瓷厅大件寄存柜清空时间核验命中。",
            restored="烦请翻出展馆借展章程，告诉我修订记录和当前可检索版本，再拿琥珀藏品借展申请试搜一把。",
            flexible="我在找展馆寄存须知，能把文件、索引状态还有之前出过的版本一块儿给我吗？",
            condition="先看《{}》的解析状态。如果最新版解析成功，再列出版本历史；解析失败就停。",
            on_failure=False,
            five="借展审批前要核实几件事。请翻出展馆借展章程，分别看历史版本、索引、检索琥珀藏品借展申请的命中，还要策展动态上次的同步结果。",
            investigation="定位《展馆寄存须知》，核对解析和修订记录，再搜“青瓷厅大件寄存柜”，顺便查《策展动态》同步状态，分析原因。"),
    *domain("farm", "花卉种植", SOURCES[2],
            search="金盏菊切花一束扎多少枝？给我翻翻包装条款。",
            sync="园艺合作社那边的资料最后一次同步是什么状态？",
            ambiguous="有个文件叫花圃什么的，先找找，再看解析状态。",
            negative="先把《育苗房旧规》找出来，别查原文，我只要下架情况和历史版本。",
            compare="核对两本手册《花圃移栽指引.md》和《花圃包装规范.txt》，分别看生效版本与版本历史。",
            fallback="请定位《花圃移栽指引》，看看解析、历史版本，再检索紫雾鸢尾移栽遮光天数来验证命中。",
            restored="包装规范补传过一次。帮忙找到花圃包装规范，看下修订记录和当前检索用的是哪一版，再搜金盏菊切花每束，给出实际命中。",
            flexible="能不能先找着花圃移栽指引，然后把解析进度跟历次修订记录一道贴出来？",
            condition="核对《{}》最新一版的解析状态。若失败，接着查修订记录；成功就只报状态。",
            on_failure=True,
            five="帮我定位花圃包装规范，检查历史版本、索引，检索金盏菊切花每束核对命中，另外确认园艺合作社的同步情况。",
            investigation="园艺合作社同步过没？我还想知道为什么新指引没生效。请先找到《花圃移栽指引》，检查索引和版本历史，用紫雾鸢尾移栽遮光试搜，最后核实这个知识源。"),
    *domain("stage", "剧场制作", SOURCES[3],
            search="繁星舞台换景那会儿得备几台布景车啊？搜一下原文。",
            sync="想看的是演出联络站的同步记录，最近那次怎样了？",
            ambiguous="定位一下剧场的文档，帮我检查下索引是否就绪。",
            negative="先定位后台旧通告，确认是否下架、过去有哪些版本，不要搜索正文。",
            compare="对比《剧场排练公约.txt》《剧场道具清单.md》，索引状态和修订记录两边都要。",
            fallback="把剧场排练公约找出来，看看版本变更记录和索引是否正常，再查银杉剧团彩排申请提交时间的实际命中。",
            restored="上次的坏文件已经重传。找到《剧场道具清单》，核对历史版本、解析状态，再用“繁星舞台移动布景车”试搜。",
            flexible="我想分别了解剧场排练公约的索引和历次版本，先帮忙定位文档再给结果。",
            condition="看一下《{}》的解析状态。仅当最新版本解析成功时，才继续查看历史版本。",
            on_failure=False,
            five="开演前找一下《剧场道具清单》，既要解析状态和版本历史，也要试搜“繁星舞台布景车”看首条命中，演出联络站同步了没也得查。",
            investigation="为什么彩排申请还是原来的？找出《剧场排练公约》看解析、版本历史，然后检索银杉剧团彩排申请验证命中，最后核对《演出联络站》的同步情况。"),
    *domain("school", "校园服务", SOURCES[4],
            search="枫林书屋借外文期刊，多少天得还？找下对应的段落。",
            sync="教务资讯这个来源上一次同步，成功还是失败，还是没跑过？",
            ambiguous="帮我找到《校区》那个文件，我要查版本历史。",
            negative="查找《社团旧日程.txt》，核实下架状态和历史版本，不必查正文。",
            compare="分别告诉我《校区选课办法.md》和《校区借阅细则.txt》的解析状态、版本历史。",
            fallback="先定位校区选课办法，核对历史版本和当前哪版能检索，再检索青藤暑校实践课上限验证命中。",
            restored="请找出《校区借阅细则》，核实解析、历次版本，并搜一搜枫林书屋外文期刊外借天数，看实际命中的版本。",
            flexible="把校区选课办法翻出来，分别查下出过几版，眼下索引好了没有。",
            condition="先核实《{}》解析状态，要是最新一版没解析成功才看历史版本，其他情况停在第一步。",
            on_failure=True,
            five="请定位《校区借阅细则》，核对解析和修订记录，以枫林书屋外文期刊外借天数检索并确认首条命中，顺手查教务资讯最近的同步结果。",
            investigation="定位《校区选课办法》核实索引及历次版本，用青藤暑校实践课试搜后看看教务资讯最近同步过没，帮我分析原因。"),
    *domain("press", "印刷出版", SOURCES[5],
            search="印山海图册时书脊要留多宽呀？把写尺寸的那段话找出来。",
            sync="查查《出版协作网》这条知识源到底有没有同步过。",
            ambiguous="我记得文件名里有印厂，帮忙找一下然后查查它有没有生效。",
            negative="别搜内容，先找到纸库旧台账，看看是否已下架，再查历次版本。",
            compare="比较《印厂打样流程.txt》与《印厂装订标准.md》现在的可检索版本和全部版本记录。",
            fallback="请帮我找印厂打样流程，确认解析和历史版本，搜云纹纸首轮打样色样确认实际返回的内容。",
            restored="装订标准第二次传错了，后来又补了一份。定位《印厂装订标准》，查看索引和版本历史，检索山海图册书脊宽度确认实际命中。",
            flexible="能把印厂打样流程从目录里翻出来吗？还有，这份文件有几版，解析到哪一步了？",
            condition="帮我检查《{}》最新的解析状态。解析成功的话就再列修订记录，否则不再继续。",
            on_failure=False,
            five="麻烦找到《印厂装订标准》，把版本历史和解析状态都查查，再拿“山海图册书脊宽度”试搜，出版协作网这个源的同步情况也一起看看。",
            investigation="先翻出印厂打样流程，分别核对解析、历次版本，用云纹纸首轮打样色样试搜，再确认出版协作网的同步状态，分析原因。"),
)


def fingerprint():
    """Independent of backend-generated IDs and the order of dictionary keys."""
    contract = dict(suite=SUITE, sources=SOURCES, files={k: asdict(f) for k, f in FILES.items()},
                    cases=[dict(asdict(c), expected=c.expected, split=c.split) for c in CASES])
    return hashlib.sha256(json.dumps(contract, sort_keys=True, ensure_ascii=False,
                                     separators=(",", ":")).encode()).hexdigest()


def branch_errors(case, events):
    if case.kind not in ("branch_yes", "branch_no"):
        return []
    # Selecting both tools in one batch before seeing status is not a conditional decision.
    observed = False
    for name, data in events:
        if name == "tool_finished" and data["tool"] == STATUS and data["status"] == "ok":
            observed = True
        if name in ("tool_selected", "tool_started", "repairing") and data["tool"] == VERSIONS:
            if case.kind == "branch_no":
                return ["branch_forbidden"]
            if not observed:
                return ["branch_early"]
    return []
