package io.github.liqihua.groundedrun.agent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.regex.Pattern;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.TaskPlan.Action;

/** Interpret only the user's request, before seeing any document or model output. */
@Component
class TaskPlanner {
    private static final Pattern FILE = Pattern.compile(
            "(?i)([\\p{L}\\p{N}_().-]+\\.(?:md|txt|pdf|docx?|xlsx?))(?![a-z0-9])");
    private static final Pattern TITLE = Pattern.compile("[《「“\"]([^》」”\"]{1,255})[》」”\"]");
    private static final Pattern FIND = Pattern.compile(
            "(?:查找|找到|找出|找一下|定位|找找|查一下|查看|核对|检查|排查|找)\\s*(?:这份|一下)?\\s*");
    private static final Pattern BOUNDARY = Pattern.compile(
            "文档|文件|(?:的|换成了?|换了|刚发了|已发了|改成了?)?(?:新版本?|旧版本?|更新|上传|版本|索引|解析|下架|是否|有没有|状态|出过)|后(?:看|查|检|再)|[，,。？?！!；;]");
    private static final Pattern CATALOG = Pattern.compile(
            "清单|目录|列出|列表|最近.{0,12}(?:文件|文档|资料)|哪些(?:文件|文档|资料)");
    private static final Pattern STATUS_CHECK = Pattern.compile(
            "解析|索引|下架|上架|在架|生效|发布|可检索|哪.{0,3}版.{0,4}(?:搜|查)|能搜到|能查到|文档状态|文件状态|新版.{0,32}旧|旧.{0,32}新");
    private static final Pattern HISTORY = Pattern.compile(
            "版本(?:历史|记录|列表)|历(?:次|史)版本|修订记录|几版|多少(?:个)?版");
    private static final Pattern TEXT = Pattern.compile(
            "原文|片段|段落|条款|正文|那段话|命中|(?:搜|查)(?:出来|到).{0,8}(?:旧|老)|试搜");
    private static final Pattern QUANTITY = Pattern.compile("多大|多高|几[天瓦伏元年个件米次]|多少(?!版|个版)|上限|费用|功率");
    private static final Pattern EXPLICIT_SEARCH = Pattern.compile(
            "(?:用|拿|以)\\s*(.{2,100}?)\\s*(?:试搜|搜索|检索|查查|验证|再查|试一下)");
    private static final Pattern VERB = Pattern.compile("(?<!可)(?:检索|搜索|搜一下|搜搜|搜(?!到|出)|查一下|查询)\\s*");
    private static final Pattern SOURCE = Pattern.compile("知识源|在线来源|数据源|同步|来源.{0,8}拉取");
    private static final Pattern ALL_SOURCES = Pattern.compile("(?:在线|全部|各个?|所有)(?:的)?(?:知识源|来源|数据源)");
    private static final Pattern SOURCE_NAME = Pattern.compile(
            "(?:^|叫|名为|查看|看看|检查|查一下)([^，,。？?！!；;\\s]{1,64}?)(?:这个|的)?(?:知识源|数据源|来源)");
    private static final Pattern MULTIPLE = Pattern.compile("分别|对比|比较|各自|以及另一|和另|或者|不要|无需|不用|别查");
    private static final Pattern PRECEDING_QUERY = Pattern.compile("^(.{2,100}?)(?:搜|查)(?:出来|到)的?(?:还|仍|总|一直|却)");
    private static final Pattern STALE_QUERY = Pattern.compile("(?:查|搜)(?:一下)?(.{2,80}?)(?:还|仍|总|一直)是");
    private static final Pattern IDENTIFIER = Pattern.compile("(?i)\\b[a-z0-9]+(?:[-_][a-z0-9]+)+\\b");
    private final IntentMatcher semantic;
    private final boolean enabled;

    TaskPlanner(IntentMatcher semantic, @Value("${groundedrun.agent.planning-enabled:true}") boolean enabled) {
        this.semantic = semantic;
        this.enabled = enabled;
    }

    TaskPlan plan(String text) {
        if (!enabled || has(MULTIPLE, text) || FILE.matcher(text).results().limit(2).count() > 1
                || TITLE.matcher(text).results().limit(2).count() > 1) return TaskPlan.autonomous();
        // Exclude quoted names and filename stems such as "索引指南.pdf" from intent signals.
        String signals = TITLE.matcher(text).replaceAll(" ");
        signals = FILE.matcher(signals).replaceAll(" ");
        boolean listing = has(CATALOG, signals);
        boolean history = has(HISTORY, signals);
        boolean status = has(STATUS_CHECK, signals);
        boolean sync = has(SOURCE, signals);
        if (sync && !signals.matches("(?s).*(?:文档|文件|资料).*")) {
            listing = false;
        }
        String document = document(text);
        String query = query(text);
        boolean separateQuery = query != null && document != null && !query.contains(document) && !query.contains("版本");
        boolean businessQuestion = !status && !history && !sync && !listing && has(QUANTITY, signals);
        boolean search = has(TEXT, signals) || businessQuestion || (query != null && !sync && !listing
                && ((!status && !history) || separateQuery));
        var steps = new ArrayList<Action>();

        if (status || history) {
            // Without a single explicit target let the agent resolve the reference from the catalog.
            if (document == null || sync) return TaskPlan.autonomous();
            boolean lookup = !has(FILE, text) || text.matches(".*(?:找|定位).*");
            if (lookup) steps.add(new Action(DOCUMENTS, document));
            if (status) steps.add(new Action(STATUS, document, lookup ? DOCUMENTS : null));
            if (history) steps.add(new Action(VERSIONS, document, lookup ? DOCUMENTS : null));
        } else if (listing || (document != null && !search && !sync)) {
            boolean all = listing && !has(FILE, text) && !has(TITLE, text);
            steps.add(new Action(DOCUMENTS, all || document == null ? "" : document));
        }
        if (search) {
            String subject = query == null || query.isBlank() ? text : query;
            // Preserve a product code from an earlier clause ("…？搜一下相关段落").
            var ids = IDENTIFIER.matcher(text);
            while (ids.find()) {
                if (!subject.contains(ids.group()) && (document == null || !document.contains(ids.group()))) {
                    subject = text;
                    break;
                }
            }
            steps.add(new Action(SEARCH, subject.length() <= 512 ? subject : null));
        }
        if (sync) steps.add(new Action(SYNC, source(text)));
        if (!steps.isEmpty()) return new TaskPlan("rules", steps);

        if (text.length() <= 128 && !text.matches("(?s).*[，,。；;].+")) {
            var intent = semantic.match(text);
            if (intent != null) return TaskPlan.single("semantic", intent, null);
        }
        return TaskPlan.autonomous();
    }

    private static boolean has(Pattern pattern, String text) {
        return pattern.matcher(text).find();
    }

    private static String document(String text) {
        var title = TITLE.matcher(text);
        if (title.find()) return title.group(1).isBlank() ? null : title.group(1).strip();
        var file = FILE.matcher(text);
        if (file.find()) {
            String raw = file.group(1);
            var verb = FIND.matcher(raw);
            String value = verb.find() ? raw.substring(verb.end()) : stripRequest(raw);
            return value != null && !value.isBlank() && value.length() <= 255 ? value : null;
        }

        // A name may precede a request ("…的新版本") or follow a locating verb.
        var find = FIND.matcher(text);
        int offset = find.find() ? find.end() : 0;
        var end = BOUNDARY.matcher(text);
        if (!end.find(offset)) return null;
        String name = text.substring(offset, end.start()).strip().replaceFirst("的$", "");
        if (name.isBlank() || name.length() > 255 || name.matches(".*(?:这份|那个|文档|文件|[和与、]|帮我|最近|全部|知识库).*")
                || has(VERB, name) || has(SOURCE, name)) return null;
        if (offset == 0 && end.group().matches("[，,。？?！!；;]")) return null;
        return stripRequest(name);
    }

    private static String stripRequest(String name) {
        String value = name.replaceFirst("^(?:请|先|帮忙|帮我|麻烦|能否|再|查一下|查找|找到|找出|定位|找一下|查看|检查|找|核对|一下)++", "");
        return value.isBlank() ? null : value;
    }

    private static String source(String text) {
        var title = TITLE.matcher(text);
        if (title.find()) return title.group(1).isBlank() ? null : title.group(1).strip();
        if (has(ALL_SOURCES, text)) return "";
        var name = SOURCE_NAME.matcher(text);
        if (!name.find()) return null;
        String value = name.group(1).replaceFirst("^.*(?:叫|名为|查看|看看|检查|查一下)", "");
        return value.isBlank() ? null : value;
    }

    private static String query(String text) {
        for (String clause : text.split("[，,。？?！!；;]")) {
            var argument = EXPLICIT_SEARCH.matcher(clause);
            if (argument.find()) return argument.group(1).strip();
            var subject = PRECEDING_QUERY.matcher(clause);
            if (subject.find()) return subject.group(1).strip();
            var old = STALE_QUERY.matcher(clause);
            if (old.find()) return old.group(1).strip();
            var verb = VERB.matcher(clause);
            if (!verb.find()) continue;
            String value = clause.substring(verb.end()).strip()
                    .replaceFirst("(?:验证|核对|确认|看看|看用的|看一下).*$", "").strip();
            if (!value.isEmpty() && !value.matches("(?:相关|对应|具体|那段|一下|它的|的)*(?:段落|原文|条款|片段|内容|正文)")
                    && value.length() <= 512 && !has(FILE, value)
                    && !value.contains("文档") && !value.contains("文件") && !has(STATUS_CHECK, value)) return value;
        }
        return null;
    }
}
