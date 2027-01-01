package io.github.liqihua.groundedrun.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.HistoryGuard.Operator.*;
import static io.github.liqihua.groundedrun.agent.HistoryGuard.Term;
import static io.github.liqihua.groundedrun.agent.TaskPlan.Action;

/** A bounded grammar for status checks followed by read-only history queries. No free-form callbacks. */
final class GuardPlanner {
    private static final TaskPlan CLARIFY = new TaskPlan("clarify", List.of());
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "(?:没(?:有)?|未|不)(?:能)?(?:解析|索引)(?:失败|异常|出错|报错)|(?:解析|索引)(?:没(?:有)?|不|未)(?:异常|出错|报错)"
            + "|解析中|索引中|仍在|还在处理|尚在|并不|未必|不一定|尚未|未完成|没完成|未建好|没建好|还没好"
            + "|否则|除非|若非|并非|不论|无论|不管|不满足|未满足|不符合|忽略|取决于|视情况|决定是否|另外|另一个|另一份|不(?:是|失败|正常|通过|就绪|符合|顺利|查|看|要|用|必)|没(?:有)?失败|未失败|未就绪|没有?通过|无需|禁止|停止|跳过|上架|下架|检索|搜索|换成|超时|大于|小于|超过");
    private static final Pattern JOIN = Pattern.compile("并且|而且|且|或者|或是|或|但是|但|而|同时|并|以及|和|与|也要");
    private static final Pattern ANY_OF = Pattern.compile("至少(?:有)?一|任意?一|有一|其中一|任何一|之一");
    private static final Pattern ALL_OF = Pattern.compile("都|均|全部|同时|两者|二者");
    private static final Pattern FILTER = Pattern.compile(
            "仅对|只对|仅查|只查|仅看|只看|只列|只给|仅列|仅给|仅检索其中|哪(?:一)?份|某(?:一)?份|各自满足|符合条件的|成功的那份|失败的那份");
    // A restriction on the objects returned or a relative clause selects a subset.
    // "成功后再查" alone describes order and must still go through scope confirmation.
    private static final Pattern ONLY_MATCHING = Pattern.compile(
            "(?:仅|只)(?:调出|提取|展示|显示|返回|获取)(?:其中)?(?:解析|索引)(?:结果|状态)?(?:为)?");
    private static final Pattern MATCHING_ACTION = Pattern.compile(
            "^的(?:才|再|就|则)(?:需要?|应该?)?(?:查|看|列|调出|翻|展示|进行|提取|返回)");
    // With two named documents an implicit filter may refer to the matching subset. It must
    // not become a query for BOTH simply because the second clause contains a plural pronoun.
    private static final Pattern DISTRIBUTIVE = Pattern.compile(
            "逐(?:个|一|份)|筛(?:选|出)|分开(?:查看|看|核对|检查)|分别(?:确认|核查|检查|核对|排查)|每(?:份|个)(?:文件|文档)?"
            + "|(?:之?中|对)(?:的)?(?:解析|索引)(?:状态|结果)?(?:成功|失败|异常|正常|就绪|通过)"
            + "|(?:成功|失败|异常|正常|就绪|通过)的(?:那|各|每|文件|文档|才|就|再|才需要)");
    private static final Pattern BOTH = Pattern.compile("两(?:个|份|者)|二者|双方|各自|各查|各列|分别|都");
    private static final Pattern FIELD = Pattern.compile("解析|索引");
    private static final Pattern OUTCOME = Pattern.compile(HistoryCondition.NEGATIVE.pattern() + "|" + HistoryCondition.POSITIVE.pattern());
    private static final String FIRST = "\uE000";
    private static final String SECOND = "\uE001";
    private static final Pattern REF = Pattern.compile(FIRST + "|" + SECOND);
    private static final Pattern SHARED_FIELD = Pattern.compile(
            "(解析|索引)(?:情况|结果|状态)[，,。？?](?:若|如果|如)(?=前者)");
    private static final Pattern QUESTION = Pattern.compile(
            "是否(?:有)?(解析|索引)(?:成功|失败|正常|异常|通过|就绪)(?:的情况)?[，,。？?](?:若|如果|如)");
    private static final Pattern ORDINAL = Pattern.compile("前者|前一份|第一份|后者|后一份|第二份");

    // Only accept a complete action followed by one complete condition. The masked names
    // occur in history-first order here, which can be the reverse of execution order.
    private static final String OPTIONAL_READ =
            "(?:(?:列出|调出|展示|显示|查看|查询|查阅|给出|翻阅|调取|列|翻|查|看)(?:一下|一眼|下|看)?)?";
    private static final Pattern HISTORY_OBJECT = Pattern.compile(
            "(?:请|麻烦|劳驾)?(?:先)?(?:帮我|给我|帮忙)?(?:将|把)?" + OPTIONAL_READ + FIRST
            + "(?<pair>(?:和|与|及|、|以及)" + SECOND + ")?的?");
    private static final String TRAILING_IF = "(?:若|如果|仅当|前提是|前提为|条件是|要是|假如|只有在|但要)";
    private static final Pattern TRAILING_CONDITION = Pattern.compile(
            OPTIONAL_READ + "(?:来)?[，,；;。]" + TRAILING_IF + "(?:先确认|先核实)?"
            + "(?<owner>" + REF + "|其|该文档|该文件|(?:两者|二者|两份)(?:都|均)?|都|均"
            + "|(?:其中)?(?:有一份|任意?一份|至少有?一份))?"
            + "的?(?:已经|已)?(?<state>(?:解析|索引)(?:状态|结果)?(?:已|为)?(?:" + OUTCOME + "))(?:时|的话|后|了)?[。！.!？?]?");
    // Only the scope may be missing. Never offer a rewrite for an unknown operation,
    // another target, a compound predicate, an exclusion or a contradictory destination.
    private static final Pattern OPEN_SCOPE = Pattern.compile(
            "(?:请|麻烦)?(?:帮我)?(?:先)?(?:检查|核对|查看|排查|确认|核实|查|看)?"
            + FIRST + "(?:和|与|及|、|以及|跟)" + SECOND
            + "(?:的?(?:解析|索引)(?:情况|结果|状态))?[，,；;。]?(?:若|如果|一旦|要是|假如|仅当)?"
            + "(?:解析|索引)(?:" + OUTCOME + ")(?:时|后|的话|了)?[，,]?(?:就|则|才|再)?"
            + "(?:查阅|查看|查询|列出|看|查|调出|展示|翻)(?:它|其|该文档|该文件)?的?");
    private static final Pattern SHARED_SUCCESS = Pattern.compile(
            "(?:解析(?:和|与|及)索引|索引(?:和|与|及)解析)(?:已)?(?:成功|正常|就绪|通过)$");

    private GuardPlanner() {}

    static TaskPlan plan(String text, Pattern titles, Pattern history, String fallback) {
        if (REF.matcher(text).find()) return CLARIFY;
        // Mask names before interpreting condition words. Repeated titles denote the same document.
        var names = new ArrayList<String>();
        String masked = titles.matcher(text).replaceAll(match -> {
            String name = match.group(1);
            if (name == null) {
                name = match.group().replaceFirst("^(?:请|先|核对|检查|看|查|如果|若|只有|要是|和|与|跟|则|再|就|才|列出)++", "");
            }
            name = name.strip();
            if (!names.contains(name)) names.add(name);
            return names.indexOf(name) == 0 ? FIRST : SECOND;
        });
        masked = masked.replaceAll("(历次|历史)版本的历史记录", "版本历史");
        var historyMatch = history.matcher(masked);
        if (!historyMatch.find() || names.size() > 2) return CLARIFY;
        String clause = masked.substring(0, historyMatch.start()).replaceAll("\\s+", "");
        String tail = masked.substring(historyMatch.end()).replaceAll("\\s+", "");
        if (historyMatch.find()) return CLARIFY;
        if (tail.matches(".*" + TRAILING_IF + ".*")) return trailing(names, clause, normalizeStates(tail));
        // An explicit stop is a no-op. Any other alternative still needs clarification.
        tail = tail.replaceFirst("^[，,；;。]?否则(?:到此为止|不再继续|停止|结束|停下|只报状态|不查)[。.!！]?$", "");
        tail = tail.replaceAll("(?:解析|索引)?(?:失败|成功)(?:了)?就(?:停|只报状态|结束)", "");
        clause = normalize(clause);
        if (REF.matcher(tail).find() || ORDINAL.matcher(tail).find()
                || tail.matches(".*(?:否则|除非|不查|不要|无需|也查|忽略|而且|删除|修改|重试|重新生成).*")
                || tail.matches("(?s).*(?:下架|上架|解析|索引|检索|搜索|文件|文档|再查|再看|继续查|继续看).*")
                || UNSUPPORTED.matcher(clause).find()) return CLARIFY;

        var states = OUTCOME.matcher(clause);
        if (!states.find()) return CLARIFY;
        int firstEnd = states.end();
        int lastEnd = states.find() ? states.end() : firstEnd;
        if (states.find()) return CLARIFY;
        String predicate = clause.substring(0, lastEnd);
        String action = clause.substring(lastEnd);
        if (FIELD.matcher(action).find() || action.matches(".*(?:且|或者?|如果|除非).*")) return CLARIFY;

        if (names.size() < 2) {
            if (!names.isEmpty() && TaskPlanner.fullFilename(names.getFirst()) && !predicate.contains(FIRST))
                return CLARIFY;
            if (fallback == null || ORDINAL.matcher(clause).find() || BOTH.matcher(action).find()) return CLARIFY;
            var guard = condition(predicate, false);
            if (guard == null || guard.terms().size() > 1 && !TaskPlanner.fullFilename(fallback)) return CLARIFY;
            if (names.size() == 1 && names.getFirst().isBlank()) return CLARIFY;
            boolean lookup = !TaskPlanner.fullFilename(fallback) || masked.matches("(?s).*(?:找|定位|翻出).*");
            var steps = new ArrayList<Action>();
            if (lookup) steps.add(new Action(DOCUMENTS, fallback));
            steps.add(new Action(STATUS, fallback, lookup ? DOCUMENTS : null));
            steps.add(new Action(VERSIONS, fallback, STATUS, guard));
            return new TaskPlan("rules", steps);
        }
        if (names.stream().anyMatch(n -> !TaskPlanner.fullFilename(n))
                || names.getFirst().equalsIgnoreCase(names.getLast())) return CLARIFY;
        if (OPEN_SCOPE.matcher(clause).matches() && tail.matches("[。！.!？?]?")
                && !(predicate.contains("解析") && predicate.contains("索引"))) {
            var template = bind(names, true, Scope.EACH, condition(predicate, false));
            if (template.perFileCondition() != null) return new TaskPlan("ask_scope", template.actions());
        }
        return pair(names, predicate, action);
    }

    // Normalize terminal states only. A pending index is neither a failure nor a successful build.
    private static String normalizeStates(String clause) {
        return clause.replaceAll("(解析|索引)(?:结果|状态)?(?:没有|没|未)(?:能)?(?:过关|通过|过)(?!关)", "$1失败")
                .replaceAll("(?:未能|未|没能|没有|没)通过(解析|索引)", "$1失败")
                .replaceAll("(?<!没)(?<!未)(?<!不)(?<!没有)(解析|索引)(?:顺利完成|已完成|过关|顺利)", "$1成功")
                .replaceAll("(解析|索引)(?:时|出现了?|环节)?(?:报错|出错|出问题|出了问题|有问题)", "$1失败")
                .replaceAll("(?<!未)(?<!没)(?<!不)(?<!没有)索引(?:已经|已)?(?:建立成功|建好了?|构建完成)", "索引就绪")
                .replaceAll("(?<!未)(?<!没)(?<!不)(?<!没有)通过了?(解析|索引)(?!和|与|及)", "$1成功");
    }

    // Normalize only the masked condition, never names, search terms or returned document contents.
    private static String normalize(String clause) {
        // A yes/no lead-in is context, not the desired polarity. In “是否解析成功，若失败”
        // only the latter outcome is a guard. Never inherit a field across named documents.
        // Put the field first before resolving the answer to “是否通过解析，若通过…”.
        clause = clause.replaceAll("是否通过了?(解析|索引)", "是否$1通过")
                .replaceAll("(解析|索引)是否(成功|失败|正常|异常|通过|就绪)(?=[，,。？?](?:若|如果|如)(?:未|没|失|成|正|异|通|就))", "是否$1$2");
        clause = normalizeStates(clause)
                .replace('兩', '两')
                .replaceAll("(?:两者|二者|两份(?:文档|文件)?)之?中(?=至少|任|有一|任何)", "其中")
                .replaceAll("第一个(?:文档|文件)?", "第一份").replaceAll("第二个(?:文档|文件)?", "第二份");
        var question = QUESTION.matcher(clause);
        if (question.find()) {
            String prefix = clause.substring(0, question.start());
            String field = question.group(1);
            String rest = clause.substring(question.end());
            if (OUTCOME.matcher(rest).lookingAt()) {
                clause = prefix + field + rest;
            } else if (rest.matches("(?:其中)?(?:有|任|至少|任何).*") && rest.contains(field)) {
                clause = prefix + rest;
            } else if (rest.startsWith("前者")) {
                clause = prefix + field + "结果，若" + rest;
            }
        }
        // “核对甲乙的解析结果，若前者成功而后者失败” shares the field, not the state.
        var shared = SHARED_FIELD.matcher(clause);
        if (shared.find()) {
            String rest = clause.substring(shared.end());
            if (rest.contains("后者") && !FIELD.matcher(rest).find()) {
                String field = shared.group(1);
                clause = clause.substring(0, shared.start())
                        + rest.replaceFirst("前者", "前者" + field).replaceFirst("后者", "后者" + field);
            }
        }
        return clause
                // 检索历史版本 is a history read. A free-text search must not be swallowed by this rule.
                .replaceFirst("(?:检索|搜索)(?=(?:其|该|对应|相关|两份|各自|所有|文件|文档|的|" + ORDINAL + "|" + REF + ")*$)", "查看")
                .replaceFirst("仅检索其中(?=解析)", "仅对")
                .replaceAll("(?<!不)符合(解析|索引)(成功|失败|正常|异常|就绪)的(?:文件|文档)", "只对$1$2的文件")
                .replaceAll("(?:未|没有|没)被?正确(解析|索引)", "$1失败")
                .replaceAll("(?:(?:未能|没能)(?:成功)?|(?:未|没有|没)成功)(解析|索引)(?!成功|失败|通过|就绪|完成)", "$1失败")
                .replaceAll("(解析|索引)(?:未能|未|没有|没)(?:成功|通过)", "$1失败")
                .replaceAll("(解析|索引)(?:过程|状态|结果)?(?:无误|没(?:有)?问题|无问题)", "$1正常")
                .replaceAll("(解析|索引)(?:过程|状态|结果)?(?:出现|存在)?(?:问题|报错|出问题)", "$1失败")
                .replaceAll("(?<!未)(?<!没)(?<!没有)(?<!不)(?:完成|通过)了?(解析|索引)(?=并|且|和|与|后|时|[，,。])", "$1成功")
                .replaceAll("(?<!没)(?<!未)(?<!不)(?<!没有)成功(解析|索引)(?:与|和|及)(索引|解析)", "$1与$2都成功")
                .replaceAll("(?<!没)(?<!未)(?<!不)(?<!没有)(成功|通过)(解析|索引)(?:验证|判断)?", "$2$1")
                .replaceAll("(?:并|且|及)(?:完成|建立)索引(?:构建)?", "且索引就绪")
                .replaceAll("已解析且索引就绪", "解析成功且索引就绪")
                .replaceAll("解析(?:与|及|和)索引(?:均|都)?(?:已)?(?:完成|通过)", "解析和索引都成功")
                .replaceAll("(均|都)(?:已)?完成", "$1成功")
                // An introductory question about state is not an additional predicate.
                .replaceAll("(解析|索引)(?:结果|状态)?是否(?:正常|成功)[。；，,](?=(?:若|如果|仅当)(?:解析|索引))", "$1，")
                .replaceAll("[，,]若同时", "且")
                // A restated outcome after a yes/no check adds no new condition.
                .replaceAll("是否(成功|失败|正常|异常)[，,。](?:若|如果|如)\\1", "$1")
                .replaceAll("是否(成功|失败|正常|异常)[，,。](?:若|如果|如)是", "$1")
                .replaceAll("(解析|索引)(?:结果|状态)?(?:为|是)?(成功|正常|就绪|失败|异常)的情况下", "$1$2时")
                .replaceAll("(?:若|如果|如)(?:两者|二者)(?:均|都)(?:满足|符合)(?:条件|要求)", "");
    }

    private enum Scope {
        FIRST_ONLY, SECOND_ONLY, BOTH_FILES, EACH, CONFIRM_EACH, UNCLEAR;

        boolean perFile() {
            return this == EACH || this == CONFIRM_EACH;
        }
    }

    private static Scope scope(String predicate, String action, boolean joint) {
        String destination = references(action);
        boolean first = destination.contains(FIRST);
        boolean second = destination.contains(SECOND);
        boolean all = ALL_OF.matcher(predicate).find();
        boolean aggregate = all || ANY_OF.matcher(predicate).find();
        boolean both = BOTH.matcher(action).find() || all && action.contains("对应")
                || aggregate && (action.contains("它们") || action.matches("(?:时|情况下)的")
                && predicate.matches(".*(?:列出|查看|查询|调出).*"));
        // "只查后者" restricts the destination of an aggregate test. It is not a
        // per-document filter. Keep any explicit filtering instructions in the predicate.
        String filterText = predicate + (first || second ? action.replaceFirst("(?:仅|只)(?=查|看|列|给)", "") : action);
        boolean each = FILTER.matcher(filterText).find()
                || ONLY_MATCHING.matcher(predicate).find() && action.matches("的?(?:文件|文档|条目|项目)的?")
                || MATCHING_ACTION.matcher(action).find()
                || predicate.matches(".*(?:分别|逐一|各自).*") && action.contains("各自");
        boolean implicit = !each && !both && !first && !second && DISTRIBUTIVE.matcher(predicate + action).find();
        if (joint && (each || implicit)) {
            // A repeated title or ordinal can restrict the test to one document. Do not
            // lift it onto both, even if the request starts with “逐个检查”.
            if (first || second || aggregate || ORDINAL.matcher(predicate).find()
                    || REF.matcher(predicate).results().limit(3).count() != 2
                    || action.matches(".*(?:两份|两个|两者|二者|双方|(?:所有|全部)(?:文件|文档)).*"))
                return Scope.UNCLEAR;
            return each ? Scope.EACH : Scope.CONFIRM_EACH;
        }
        if (both && first != second || !joint && (both || first)) return Scope.UNCLEAR;
        if (both || first && second) return Scope.BOTH_FILES;
        if (first) return Scope.FIRST_ONLY;
        return second ? Scope.SECOND_ONLY : Scope.UNCLEAR;
    }

    private static TaskPlan pair(List<String> names, String predicate, String action) {
        boolean joint = predicate.contains(SECOND);
        if (!joint && (!action.contains(SECOND) || ORDINAL.matcher(predicate).find())) return CLARIFY;
        String subject = references(predicate);
        if (joint && subject.matches(".*" + SECOND + ".*" + FIRST + ".*")
                && OUTCOME.matcher(subject).results().limit(2).count() == 1)
            return CLARIFY;

        Scope scope = scope(predicate, action, joint);
        if (scope == Scope.UNCLEAR) return CLARIFY;
        return bind(names, joint, scope, condition(subject, joint && !scope.perFile()));
    }

    private static TaskPlan trailing(List<String> names, String clause, String tail) {
        var object = HISTORY_OBJECT.matcher(clause);
        var test = TRAILING_CONDITION.matcher(tail);
        if (!object.matches() || !test.matches() || names.stream().anyMatch(n -> !TaskPlanner.fullFilename(n)))
            return CLARIFY;

        String owner = test.group("owner");
        String state = test.group("state");
        if (object.group("pair") != null) {
            // The whole pair is requested. A missing quantifier could mean independent filtering.
            if (owner == null || !ALL_OF.matcher(owner).find() && !ANY_OF.matcher(owner).find()) return CLARIFY;
            return bind(names, true, Scope.BOTH_FILES, condition(owner + state, true));
        }
        if (SECOND.equals(owner)) {
            // “查甲的历史，若乙解析成功” observes only 乙, then conditionally reads 甲.
            return bind(List.of(names.getLast(), names.getFirst()), false, Scope.SECOND_ONLY, condition(state, false));
        }
        if (owner != null && !FIRST.equals(owner) && !owner.matches("其|该文档|该文件")) return CLARIFY;
        return bind(names, false, Scope.FIRST_ONLY, condition(state, false));
    }

    private static TaskPlan bind(List<String> names, boolean joint, Scope scope, HistoryGuard guard) {
        if (scope == Scope.UNCLEAR || guard == null || scope.perFile() && guard.terms().size() != 1) return CLARIFY;
        var steps = new ArrayList<Action>();
        steps.add(new Action(STATUS, names.getFirst()));
        if (joint) steps.add(new Action(STATUS, names.getLast()));
        if (scope.perFile()) {
            for (int i = 0; i < names.size(); i++)
                steps.add(new Action(VERSIONS, names.get(i), STATUS,
                        HistoryGuard.single(i + 1, guard.terms().getFirst().condition())));
        } else {
            if (scope == Scope.FIRST_ONLY || scope == Scope.BOTH_FILES)
                steps.add(new Action(VERSIONS, names.getFirst(), STATUS, guard));
            if (scope == Scope.SECOND_ONLY || scope == Scope.BOTH_FILES)
                steps.add(new Action(VERSIONS, names.getLast(), STATUS, guard));
        }
        return new TaskPlan(scope == Scope.CONFIRM_EACH ? "scope" : "rules", steps);
    }

    private static String references(String clause) {
        return ORDINAL.matcher(clause).replaceAll(m -> m.group().matches("前.*|第一份") ? FIRST : SECOND);
    }

    private static HistoryGuard condition(String subject, boolean joint) {
        var result = OUTCOME.matcher(subject);
        if (!result.find()) return null;
        String part = subject.substring(0, result.end());
        // The two predicates can refer to different fields of one status or to distinct documents.
        if (result.find()) {
            String rest = subject.substring(part.length()).replaceFirst("^(?:了|时|的话)?[，,、；;]*", "");
            var join = JOIN.matcher(rest);
            if (!join.lookingAt()) return null;
            String right = rest.substring(join.end());
            var a = HistoryCondition.parse(part);
            var b = HistoryCondition.parse(right);
            if (a == null || b == null) return null;
            int leftTarget = joint ? lastTarget(part) : 1;
            int rightTarget = joint ? lastTarget(right) : 1;
            if (joint ? leftTarget == 0 || rightTarget == 0 || leftTarget == rightTarget
                    : a.parseField() == b.parseField()) return null;
            return new HistoryGuard(join.group().startsWith("或") ? ANY : ALL,
                    List.of(new Term(leftTarget, a), new Term(rightTarget, b)));
        }
        boolean any = ANY_OF.matcher(subject).find();
        boolean all = ALL_OF.matcher(subject).find();
        if (joint && subject.matches(".*" + FIRST + "(?:或|或者|或是)" + SECOND + ".*")) {
            any = true;
            subject = subject.replace("或者", "或");
        }
        if (!joint && subject.matches(".*(?:解析或(?:者)?索引|索引或(?:者)?解析).*")) any = true;
        // “解析和索引成功” shares a positive outcome across fields of ONE document.
        // Never infer a collective guard for two documents or for a negated outcome.
        if (!joint && !any && SHARED_SUCCESS.matcher(subject).find()) all = true;
        if (joint || subject.contains("解析") && subject.contains("索引")) {
            if (any == all) return null;
            var op = any ? ANY : ALL;
            if (joint) {
                var predicate = HistoryCondition.parse(subject);
                if (predicate == null) return null;
                return new HistoryGuard(op, List.of(new Term(1, predicate), new Term(2, predicate)));
            }
            if (!subject.matches(".*(?:解析(?:和|与|、|及|或者?)索引|索引(?:和|与|、|及|或者?)解析).*")) return null;
            boolean failed = HistoryCondition.NEGATIVE.matcher(subject).find();
            return new HistoryGuard(op, List.of(
                    new Term(1, failed ? HistoryCondition.PARSE_FAILED : HistoryCondition.PARSE_READY),
                    new Term(1, failed ? HistoryCondition.INDEX_FAILED : HistoryCondition.INDEX_READY)));
        }
        var single = HistoryCondition.parse(subject);
        return single == null ? null : HistoryGuard.single(1, single);
    }

    private static int lastTarget(String part) {
        int a = part.lastIndexOf(FIRST);
        int b = part.lastIndexOf(SECOND);
        return a == b ? 0 : a > b ? 1 : 2;
    }
}
