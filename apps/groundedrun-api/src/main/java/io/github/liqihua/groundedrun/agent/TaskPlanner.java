package io.github.liqihua.groundedrun.agent;

import java.util.UUID;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.TaskPlan.Action;

/** Interpret only the user's request, before seeing any document or model output. */
@Component
class TaskPlanner {
    private static final Pattern FILE = Pattern.compile(
            "(?i)([\\p{L}\\p{N}_().-]+\\.(?:md|txt|pdf|docx?|xlsx?))(?![a-z0-9])");
    static boolean fullFilename(String value) {
        return value != null && value.matches("(?is).+\\.(?:md|txt|pdf|docx?|xlsx?)");
    }

    private static final Pattern TITLE = Pattern.compile("[《「“\"]([^》」”\"]{1,255})[》」”\"]");
    private static final Pattern FIND = Pattern.compile(
            "(?:查找|找到|找出|找一下|找一找|定位|找找|找着|翻出|查一下|查看|核对|检查|排查|找)\\s*(?:这份|一下)?\\s*");
    // Identify the noun before a trailing lookup verb instead of treating “来” as the target.
    private static final Pattern NAMED_DOCUMENT = Pattern.compile(
            "(?:文件|文档)(?:名(?:字)?(?:里|中)?(?:包含|有|是|叫做?)|叫做?|名为)\\s*([^，,。？！?!；;]{1,128}?)"
                    + "(?:什么的|之类的?|来着|[，,。？！?!；;]|$)");
    private static final Pattern OBJECT_FIRST = Pattern.compile(
            "(?:把|将)\\s*([^，,。？！?!；;]{1,128}?)(?:(?:这|那)(?:个|份)(?:文件|文档)?|从(?:目录|库|列表)(?:里|中))?"
                    + "(?:给我|帮我)?(?:找|翻|查|捞)出来?");
    private static final Pattern BOUNDARY = Pattern.compile(
            "文档|文件|(?:的|换成了?|换了|刚发了|已发了|改成了?)?(?:新版本?|旧版本?|更新|上传|版本|索引|解析|下架|是否|有没有|状态|出过|历次|以前的|之前的|过往|历史版|修订记录|共计|有几|一共|还在|能否|现在|目前|怎么|为啥)|后(?:看|查|检|再)|[，,。？?！!；;]");
    private static final Pattern CATALOG = Pattern.compile(
            "清单|目录|列出|列表|(?:最近|近期|新传|新收|刚上传).{0,12}(?:文件|文档|资料)|(?:哪些|有什么|有啥)(?:文件|文档|资料)|(?:文档|文件|资料).{0,4}(?:有哪些|都有啥|有些什么)");
    // A question about the active version is not a request for a full-text search.
    private static final Pattern PUBLICATION = Pattern.compile(
            "(?:能|可以|可|支持)(?:被)?(?:检索|搜索|搜到|查到)|(?:检索|搜索|搜|查)(?:时|的时候)?(?:用的|返回的)(?:是)?哪|(?:检索|搜索)(?:用|使用|走|对应)的?(?:是|哪)|哪[^，,。？！?!；;]{0,3}版[^，,。？！?!；;]{0,5}?(?:搜|查|检索)");
    private static final Pattern STATUS_CHECK = Pattern.compile(
            "解析|索引|下架|上架|在架|撤下|生效|发布|上线|在不在架|文档状态|文件状态|(?:新版本?|更新|改过).{0,42}(?:旧|老)|旧.{0,32}新");
    private static final Pattern HISTORY = Pattern.compile(
            "歷史版本|歷次版本|版本(?:历史|记录|列表|变更|回溯|沿革|追溯|清单|轨迹)|历版(?:记录|清单)?|历史(?:修订|变更)?记录|历次记录|(?:修订|变更|更新)(?:历史|清单|轨迹)|各次版本|(?:历次|历史|以前|之前|过去|以往|过往|所有|各个|全部|前(?:[几一二两三四五六七八九十]|[0-9]{1,2})次)"
            + "(?:都?有过?(?:哪些|什么|几种)?|出过)?的?版本|(?:更新|修订|变更|修改|改动)(?:记录|日志)|几(?:个)?版|多少(?:个)?版|(?:改|修订|更新)过几次");
    private static final Pattern TEXT = Pattern.compile(
            "原文|原句|原话|片段|段落|条款|正文|那段话|命中|实际(?:返回|搜|查|检索)|(?:搜|查)(?:出来|到).{0,8}(?:旧|老)|试搜");
    private static final Pattern QUANTITY = Pattern.compile("多大|多高|几[天瓦伏元年个件米次]|多少(?!版|个版)|上限|费用|功率");
    private static final Pattern EXPLICIT_SEARCH = Pattern.compile(
            "(?:用|拿|以)\\s*(.{2,100}?)\\s*(?:试搜|搜一下|搜索|检索|查查|验证|再查|试一下|搜搜)");
    private static final Pattern VERB = Pattern.compile("(?<!可)(?:检索|搜索|搜一下|搜搜|搜(?!到|出|不出|不到)|查一下|查查|查一查|查询)\\s*");
    private static final Pattern SOURCE = Pattern.compile("知识源|在线来源|数据源|同步|来源.{0,12}(?:拉取|更新)");
    private static final Pattern ALL_SOURCES = Pattern.compile("(?:全部|各个?|所有|每个)(?:的)?(?:在线)?(?:知识源|来源|数据源)");
    private static final Pattern SOURCE_NAME = Pattern.compile(
            "([^，,。？?！!；;]{1,100}?)(?:这个|这条|这一个|那个|的)?(?:知识源|数据源|来源)");
    private static final Pattern NAMED_SOURCE = Pattern.compile(
            "(?:知识源|数据源|来源)(?:叫做?|名为|是|[:：])?\\s*(.{1,64}?)(?:的|最近|上次|上回|上一次|最后|同步|[，,。？?！!；;])");
    private static final Pattern IMPLICIT_SOURCE = Pattern.compile(
            "^([^，,。？！?!；;]{1,128}?)(?:(?:那边|这边)的?(?:资料|数据|内容)?|(?:这个|那个|这条)源)?的?"
                    + "(?:(?:最近|最后|上次|上回|上一次)(?:一次)?的?)?(?:同步|(?:把(?:资料|数据|内容))?拉(?:过来|取))");
    private static final Pattern GENERIC_SOURCE = Pattern.compile(
            "(?:在线)?(?:知识源|数据源|来源)?(?:的)?(?:整体|全部|最近|上次|上回|最后一次)?同步(?:情况|结果|状态|记录|得怎么样|怎么样|如何|了吗)?[？?。]?");
    private static final Pattern SOURCE_REQUEST = Pattern.compile(
            "^(?:(?:我?想(?:看|查|了解|确认)的是|顺手|顺带|顺便|最后|同时|另外|还要|还想看|再|也(?=帮|看|查|确认)|帮忙|帮我|请|确认|核实|看看|查查|查看|检查|查|看)(?:一下)?)++");
    private static final Pattern REQUEST = Pattern.compile(
            "^(?:(?:能不能|能否|可以|帮个忙|麻烦|帮忙|帮我|我想知道|我想|给我|请问|请|先|再|顺便|另外|同时|然后|接着|也(?=帮|麻烦|请|看|查)|能帮我|帮着|"
            + "核实|确认|瞅瞅|看看|看下|看一看|看一下|查一下|查查|查找|找到|找出|定位|找一下|查看|检查|找|核对|一下|"
            + "有个|有一个|名叫|名为|叫做|叫|那份|这份|关于|把)\\s*)++");
    private static final Pattern PRONOUN = Pattern.compile("^(?:这|那|它|该|上面|刚才|之前|前面)(?:个|份|条|本)?(?:的)?(?:文档|文件|资料|手册)?$");
    private static final Pattern TARGET = Pattern.compile(TITLE.pattern() + "|" + FILE.pattern());
    // A shared metadata request can name a pair without using the word “compare”.
    private static final Pattern SHARED_PAIR = Pattern.compile(
            TITLE.pattern() + "\\s*(?:和|与|以及|、|及|跟)\\s*" + TITLE.pattern()
                    + "\\s*(?:这)?(?:两份(?:文件|文档)?)?的?(?:最新|当前)?(?:解析|索引|版本|历次|历史|修订)");
    private static final Pattern COMPARE = Pattern.compile("分别|对比|比较|各自|各是");
    private static final Pattern NEGATION = Pattern.compile("不要|无需|不用|不必|(?<!分)别(?:查|看|搜|检索)");
    private static final Pattern EXCLUSION = Pattern.compile(
            TITLE.pattern() + "|(?:不要|无需|不用|不必|(?<!分)别)(?:再|去)?(?:查(?:看|询)?|搜(?:索)?|检索|看|翻)?(?:任何|相关|文档的?)?"
                    + "(正文|原文|片段|条款|内容|版本历史|版本记录|历史版本|修订记录|知识源同步|同步状态)"
                    + "|(?:不要|不用|无需|不必)(?:检索|搜索)(?=[，,。；;]|$)");
    private static final Pattern MULTIPLE = Pattern.compile("分别|对比|比较|各自|以及另一|和另|或者|不要|无需|不用|别查");
    private static final Pattern PRECEDING_QUERY = Pattern.compile("^(.{2,100}?)(?:搜|查)(?:出来|到)的?(?:还|仍|总|一直|却)");
    private static final Pattern STALE_QUERY = Pattern.compile("(?:查|搜)(?:一下)?(.{2,80}?)(?:怎么|为啥|为什么|时)?(?:还|仍|总|一直)是");
    private static final Pattern IDENTIFIER = Pattern.compile("(?i)(?<![a-z0-9])[a-z0-9]+(?:[-_][a-z0-9]+)+(?![a-z0-9])");
    // Local operations (especially conditional, excluded or multi-step actions) take precedence
    // over similarly worded questions about a product feature. Do not infer a file from quoted UI labels.
    private static final Pattern STALE_CONTENT = Pattern.compile("(?:新版本?|更新|改过|换成).{0,42}(?:旧|老)");
    private static final Pattern OPERATION = Pattern.compile(
            "《|「|可检索版本|(?:解析|索引|发布|同步)(?:情况|进度|状态|成功了吗|好了吗|是否成功)|"
            + "这份|那份|该(?:文档|文件).{0,8}(?:解析|索引|状态|版本|下架)|文档状态|文件状态|(?:先|再|才|就|只|并|请|帮我|然后)(?:去)?(?:查|看|搜|找|列|核实|核对|检查)|"
            + "排查|查一下|找一下|查看.{0,8}(?:历史|状态)|检索一下|试搜|列出|查找|文件名|文档名|"
            + "(?:如果|当|若|仅在).{0,40}(?:失败|成功|就绪|下架|正常).{0,24}(?:查|看|列|取|读)|"
            + "(?:怎么|如何)(?:样|了)?[?？。]?$");
    private static final Pattern STATUS_REQUEST = Pattern.compile(
            "(?:(?:对应|相关|目标|涉及的|现场|出错的|本次|当前)?(?:文档|文件)(?:是|为|[:：])?[ \\t]*)?《([^》\\r\\n]{1,255})》[。，, ]*"
            + "(?:请|帮我)?(?:检查|查看|核实|确认|核对)(?:一下)?(?:它的|该文件的|其)?"
            + "(?=.*(?:解析|索引|可检索版本))(?:解析|索引|状态|可检索版本|当前|最新|是否|成功|正常|[，,、及和与的 ])++[。？?]?");
    private static final Pattern PRECONDITION = Pattern.compile(
            "如果|若|当|只有|一旦|除非|否则|才|不要|无需|禁止|不能查|不查|别查|请|核实|查[看询]|检查|确认|再查|历史|记录|知识源|同步|《|》|仅限|前提|条件|生效时|不允许|不得|勿|的话");
    private final IntentMatcher semantic;
    private final boolean enabled;

    TaskPlanner(IntentMatcher semantic, @Value("${groundedrun.agent.planning-enabled:true}") boolean enabled) {
        this.semantic = semantic;
        this.enabled = enabled;
    }

    private static String withoutExtensionExamples(String text) {
        return text.replaceAll("(?i)(?:上传|拖拽|导入|选择)\\.(?:md|txt|pdf|docx?|xlsx?)文件", "文件");
    }

    private static TaskPlan supportPlan(String text, String signals) {
        // A passive symptom on its own line may precede a fully scoped, unconditional status request.
        // Never strip a prerequisite, an exclusion, another named file, or a history request.
        int split = text.indexOf('\n');
        if (split > 0) {
            String context = text.substring(0, split);
            var request = STATUS_REQUEST.matcher(text.substring(split + 1).strip());
            if (request.matches() && fullFilename(request.group(1)) && !has(PRECONDITION, context)
                    && !has(NEGATION, context) && !has(FILE, withoutExtensionExamples(context))) {
                var issue = SupportQuestion.detect(context);
                if (issue != null && issue.symptom()) return TaskPlan.single("rules", STATUS, request.group(1));
            }
        }
        if (SEARCH.validateValue(text) == null || has(OPERATION, text) || has(FILE, withoutExtensionExamples(text))
                || has(NEGATION, text) || has(HISTORY, signals) || has(PUBLICATION, signals)
                || has(STALE_CONTENT, signals)) return null;
        if (has(SOURCE, signals) && (!signals.matches("(?s).*同步.{0,5}功能(?:吗|呢|[？?]).*")
                || signals.matches("(?s).*(?:来源|知识源|数据源|最近|上次|结果|成功|失败).*"))) return null;
        if (has(CATALOG, signals) && !signals.matches("(?s).*(?:如何|怎么|无法)(?:获取|生成|创建).*")) return null;
        var support = SupportQuestion.detect(text);
        return support == null ? null : TaskPlan.single(support.symptom() ? "symptom" : "guide", SEARCH, text.strip());
    }

    TaskPlan plan(String text) {
        return plan(text, null, null);
    }

    TaskPlan plan(String text, LibraryScope scope, UUID runId) {
        String signals = FILE.matcher(TITLE.matcher(text).replaceAll(" ")).replaceAll(" ");
        var support = enabled ? supportPlan(text, signals) : null;
        if (support != null) return support;
        // An unfamiliar name for the requested operation must not send a conditional status
        // check to ReAct where the prerequisite could be bypassed in the first tool batch.
        if (HistoryCondition.requested(signals) && (has(HISTORY, signals)
                || signals.matches("(?s).*(?:历史|版本|修订|记录|日志|解析|索引).*"))) {
            if (!enabled || has(SOURCE, signals) || has(TEXT, signals) || has(NEGATION, signals))
                return new TaskPlan("clarify", List.of());
            return GuardPlanner.plan(text, TARGET, HISTORY, document(text));
        }
        if (!enabled) return TaskPlan.autonomous();
        // Handle only explicit exclusions. Never give a denied capability back to the model.
        var exclusions = EXCLUSION.matcher(text);
        var denied = new ArrayList<AgentTool>();
        String positive = exclusions.replaceAll(match -> {
            if (match.group(1) != null) return java.util.regex.Matcher.quoteReplacement(match.group());
            denied.add(switch (match.group(2) == null ? "" : match.group(2)) {
                case "版本历史", "版本记录", "历史版本", "修订记录" -> VERSIONS;
                case "知识源同步", "同步状态" -> SYNC;
                default -> SEARCH;
            });
            return "";
        }).replaceAll("^[\\s，,。；;]+|[\\s，,。；;]+$", "");
        if (positive.isBlank() || has(NEGATION, TITLE.matcher(positive).replaceAll(" ")))
            return new TaskPlan("clarify", List.of());
        if (denied.isEmpty()) return compose(text, scope, runId);
        var allowed = compose(positive, scope, runId);
        if (allowed.actions().isEmpty() || allowed.tools().stream().anyMatch(denied::contains))
            return new TaskPlan("clarify", List.of());
        return allowed;
    }

    private TaskPlan compose(String text, LibraryScope scope, UUID runId) {
        String signals = FILE.matcher(TITLE.matcher(text).replaceAll(" ")).replaceAll(" ");
        // Resolve document and source clauses separately. A late pronoun can refer back to one named source.
        if (has(SOURCE, signals) && (has(STATUS_CHECK, signals) || has(HISTORY, signals)
                || has(PUBLICATION, signals)) && !has(NEGATION, signals)) {
            return combined(text, scope, runId);
        }
        if ((has(COMPARE, signals) || has(SHARED_PAIR, text)
                || text.matches("(?s)^(?:请)?(?:分别|比较|对比).*")) && !has(NEGATION, signals)) {
            return comparison(text, signals);
        }
        return single(text, scope, runId);
    }

    private TaskPlan combined(String text, LibraryScope scope, UUID runId) {
        var other = new ArrayList<String>();
        String sync = null;
        boolean sourceFirst = false;
        for (String clause : text.split("[，,。？?！!；;]|(?<=试搜)后(?=看|查|确认)")) {
            if (!has(SOURCE, TITLE.matcher(clause).replaceAll(" "))) {
                // A quoted search term after a verb is not an additional document title.
                other.add(clause.replaceFirst("(再搜|试搜|检索|搜索)[“「\"]([^”」\"]+)[”」\"]$", "$1$2"));
            } else if (sync == null) {
                sync = clause;
                sourceFirst = other.isEmpty();
            } else if (clause.matches(".*(?:这个|那个|该)(?:知识源|数据源|来源)(?:的同步情况)?")) {
                sourceFirst = false;
            } else {
                return TaskPlan.single("clarify", SYNC, null);
            }
        }
        if (sync == null || other.isEmpty()) return TaskPlan.autonomous();
        String documentTask = String.join("，", other);
        if (TARGET.matcher(documentTask).results().limit(2).count() < 2)
            documentTask = documentTask.replaceFirst("，分别(?=核对|查看|检查|看|查)", "，");
        var metadata = single(documentTask, scope, runId);
        var source = single(sync, scope, runId);
        if ("clarify".equals(source.mode())) return source;
        if (!source.tools().equals(List.of(SYNC)) || !"rules".equals(source.mode())
                || !"rules".equals(metadata.mode()) || metadata.action(SYNC) != null
                || (metadata.action(STATUS) == null && metadata.action(VERSIONS) == null))
            return TaskPlan.autonomous();
        var actions = new ArrayList<>(metadata.actions());
        actions.add(sourceFirst ? 0 : actions.size(), source.action(SYNC));
        return new TaskPlan("rules", actions);
    }

    private TaskPlan comparison(String text, String signals) {
        // Only symmetric metadata comparisons of two full filenames. Never infer which file a
        // keyword or a free-text search belongs to in a mixed request.
        var names = new ArrayList<String>();
        var matcher = TARGET.matcher(text);
        int previousEnd = 0;
        while (matcher.find()) {
            String between = text.substring(previousEnd, matcher.start());
            if (!names.isEmpty() && (has(HISTORY, between) || has(STATUS_CHECK, between)
                    || has(PUBLICATION, between))) return TaskPlan.autonomous();
            previousEnd = matcher.end();
            String name = matcher.group(1);
            if (name == null) {
                name = matcher.group().replaceFirst(names.isEmpty()
                        ? "^(?:请)?(?:分别|对比|比较)(?:一下)?" : "^(?:和|与|跟)", "");
            } else if (!fullFilename(name)) {
                return TaskPlan.autonomous();
            }
            if (name.length() > 255) return TaskPlan.autonomous();
            names.add(name);
        }
        if (names.size() != 2 || names.getFirst().equalsIgnoreCase(names.getLast())
                || has(TEXT, signals) || has(SOURCE, signals) || !has(HISTORY, signals)
                || !(has(STATUS_CHECK, signals) || has(PUBLICATION, signals))) return TaskPlan.autonomous();
        var actions = new ArrayList<Action>();
        for (String name : names) {
            actions.add(new Action(STATUS, name));
            actions.add(new Action(VERSIONS, name));
        }
        return new TaskPlan("rules", actions);
    }

    private TaskPlan single(String text, LibraryScope scope, UUID runId) {
        // Exclude quoted names and filename stems such as "索引指南.pdf" from intent signals.
        String signals = TITLE.matcher(text).replaceAll(" ");
        if (has(MULTIPLE, signals) || FILE.matcher(text).results().limit(2).count() > 1
                || TITLE.matcher(text).results().limit(2).count() > 1) return TaskPlan.autonomous();
        signals = FILE.matcher(signals).replaceAll(" ");
        // A revision list is about the selected file. It must not suppress a separate search clause.
        boolean listing = has(CATALOG, HISTORY.matcher(signals).replaceAll(" "));
        boolean history = has(HISTORY, signals);
        boolean status = has(STATUS_CHECK, signals) || has(PUBLICATION, signals);
        boolean sync = has(SOURCE, signals);
        if (sync && !signals.matches("(?s).*(?:文档|文件|资料).*")) {
            listing = false;
            history = false;
        }
        String document = document(text);
        String query = query(PUBLICATION.matcher(text).replaceAll(" "));
        boolean separateQuery = query != null && document != null && !query.contains(document) && !query.contains("版本");
        boolean businessQuestion = !status && !history && !sync && !listing && has(QUANTITY, signals);
        boolean search = has(TEXT, signals) || businessQuestion || (query != null && !sync && !listing
                && ((!status && !history) || separateQuery));
        var steps = new ArrayList<Action>();

        if (status || history) {
            if (sync) return TaskPlan.autonomous();
            if (document == null) {
                if (signals.matches("(?s).*(?:这份|那份|该文档|该文件|它的|这个文件|这本|那本).*")) {
                    return TaskPlan.single("clarify", status ? STATUS : VERSIONS, null);
                }
                return TaskPlan.autonomous();
            }
            boolean lookup = !has(FILE, text) || text.matches("(?s).*(?:找|定位|翻出).*");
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
        if (sync) {
            String name = source(text);
            if (name == null) return TaskPlan.single("clarify", SYNC, null);
            steps.add(new Action(SYNC, name));
        }
        if (!steps.isEmpty()) return new TaskPlan("rules", steps);

        if (text.length() <= 128 && !text.matches("(?s).*[，,。；;].+")) {
            var intent = semantic.match(text, scope, runId);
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
        for (var pattern : List.of(NAMED_DOCUMENT, OBJECT_FIRST)) {
            var target = pattern.matcher(text);
            if (target.find()) {
                String value = target.group(1).strip();
                if (!value.isBlank() && !has(PRONOUN, value)) return value;
            }
        }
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
        String name = text.substring(offset, end.start()).strip()
                .replaceFirst("(?:明明|已经|刚刚|刚才|刚|昨天|今天|又|的|是不是|到底|之前|最近|好像|不是|都|早就|不是说)++$", "");
        name = stripRequest(name);
        if (name == null || name.length() > 255 || name.matches(".*(?:这份|那个|文档|文件|[和与、]|帮我|最近|全部|知识库).*")
                || has(VERB, name) || has(SOURCE, name)) return null;
        if (offset == 0 && end.group().matches("[，,。？?！!；;]")
                && !name.matches(".*(?:制度|说明|指南|手册|规范|规程|流程|方案|政策|清单|报告)")) return null;
        return name;
    }

    private static String stripRequest(String name) {
        String value = REQUEST.matcher(name.strip()).replaceFirst("").strip();
        return value.isEmpty() || has(PRONOUN, value) ? null : value;
    }

    private static String source(String text) {
        var title = TITLE.matcher(text);
        if (title.find()) {
            String name = title.group(1).strip();
            return name.isEmpty() || title.find() ? null : name;
        }
        if (has(ALL_SOURCES, text)) return "";
        var name = SOURCE_NAME.matcher(text);
        if (name.find()) {
            String value = sourceName(name.group(1));
            if (value != null && !value.matches("在线|最近|库里|当前|本库|这个|那个|该")) return value;
        }
        if (text.matches("(?s).*(?:这个|那个|该)(?:知识源|来源|数据源).*")) return null;
        var after = NAMED_SOURCE.matcher(text);
        if (after.find() && !after.group(1).isBlank()
                && !after.group(1).matches("最近|上次|上回|上一次|最后|的|都|有|有没有|同步.*|的.*")) {
            return after.group(1).strip();
        }
        // No category word: distinguish a named sync from a general request for sync health.
        for (String part : text.split("[，,。？！?!；;]")) {
            var implicit = IMPLICIT_SOURCE.matcher(part.strip());
            if (implicit.find() && !has(SOURCE, implicit.group(1))) {
                String value = sourceName(implicit.group(1));
                if (value != null && !value.matches("全部|整体|在线|所有|最近|上次|最后一次|上回|上一次|我想知道"))
                    return value;
            }
        }
        // An unrecognized named request must never widen to all sources.
        String first = text.split("[，,。？！?!；;]", 2)[0];
        String general = REQUEST.matcher(first).replaceFirst("");
        return GENERIC_SOURCE.matcher(general).matches() ? "" : null;
    }

    private static String sourceName(String raw) {
        String value = stripRequest(raw);
        return value == null ? null : stripRequest(SOURCE_REQUEST.matcher(value).replaceFirst(""));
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
                    .replaceFirst("(?:验证|核对|核验|确认|看看|看用的|看一下).*$", "")
                    .replaceFirst("的(?:实际)?命中(?:情况)?$", "").strip();
            if (!value.isEmpty() && !value.matches("(?:相关|对应|具体|那段|一下|它的|的)*(?:段落|原文|条款|片段|内容|正文)")
                    && value.length() <= 512 && !has(FILE, value)
                    && !value.contains("文档") && !value.contains("文件") && !has(STATUS_CHECK, value)
                    && !has(HISTORY, value)) return value;
        }
        return null;
    }
}
