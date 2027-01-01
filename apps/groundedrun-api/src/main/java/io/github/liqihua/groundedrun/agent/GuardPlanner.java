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
            "否则|除非|取决于|视情况|决定是否|另外|另一个|另一份|不(?:是|失败|正常|通过|就绪|查|看|要|用|必)|没(?:有)?失败|未失败|未就绪|没有?通过|无需|禁止|停止|跳过|上架|下架|检索|搜索|换成|超时|大于|小于|超过");
    private static final Pattern JOIN = Pattern.compile("并且|而且|且|或者|或是|或|但是|但|而|同时|并|以及|和|与");
    private static final Pattern ANY_OF = Pattern.compile("至少(?:有)?一|任意?一|有一|其中一|任何一|之一");
    private static final Pattern ALL_OF = Pattern.compile("都|均|全部|同时|两者|二者");
    private static final Pattern FILTER = Pattern.compile(
            "仅对|只对|仅查|只查|仅看|只看|只列|只给|仅检索其中|哪(?:一)?份|某(?:一)?份|各自满足|符合条件的|成功的那份|失败的那份");
    private static final Pattern BOTH = Pattern.compile("两(?:个|份|者)|二者|双方|各自|各查|各列|分别|都");
    private static final Pattern FIELD = Pattern.compile("解析|索引");
    private static final Pattern OUTCOME = Pattern.compile(HistoryCondition.NEGATIVE.pattern() + "|" + HistoryCondition.POSITIVE.pattern());
    private static final String FIRST = "\uE000";
    private static final String SECOND = "\uE001";
    private static final Pattern REF = Pattern.compile(FIRST + "|" + SECOND);
    private static final Pattern ORDINAL = Pattern.compile("前者|前一份|第一份|后者|后一份|第二份");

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
        String tail = masked.substring(historyMatch.end()).replaceAll(
                "(?:解析|索引)?(?:失败|成功)(?:了)?就(?:停|只报状态|结束)", "");
        clause = normalize(clause);
        if (historyMatch.find() || REF.matcher(tail).find() || ORDINAL.matcher(tail).find()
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
        return pair(names, predicate, action);
    }

    // Normalize only the masked condition, never names, search terms or returned document contents.
    private static String normalize(String clause) {
        return clause
                // 检索历史版本 is a history read. A free-text search must not be swallowed by this rule.
                .replaceFirst("(?:检索|搜索)(?=(?:其|该|对应|相关|两份|各自|所有|文件|文档|的|" + REF + ")*$)", "查看")
                .replaceFirst("仅检索其中(?=解析)", "仅对")
                .replaceAll("(?:未|没有)被?正确(解析|索引)", "$1失败")
                .replaceAll("(?<!没)(?<!未)(?<!不)(?<!没有)成功(解析|索引)(?:与|和|及)(索引|解析)", "$1与$2都成功")
                .replaceAll("(?<!没)(?<!未)(?<!不)(?<!没有)(成功|通过)(解析|索引)(?:验证|判断)?", "$2$1")
                .replaceAll("(?:并|且|及)(?:完成|建立)索引(?:构建)?", "且索引就绪")
                .replaceAll("已解析且索引就绪", "解析成功且索引就绪")
                .replaceAll("(均|都)(?:已)?完成", "$1成功")
                // An introductory question about state is not an additional predicate.
                .replaceAll("(解析|索引)(?:结果|状态)?是否(?:正常|成功)[。；，,](?=(?:若|如果|仅当)(?:解析|索引))", "$1，")
                .replaceAll("[，,]若同时", "且")
                .replaceAll("[。；，,](?:若|如果)(?:两者|二者)(?:都|均)满足条件", "");
    }

    private static TaskPlan pair(List<String> names, String predicate, String action) {
        boolean joint = predicate.contains(SECOND);
        var steps = new ArrayList<Action>();
        steps.add(new Action(STATUS, names.getFirst()));
        if (joint) steps.add(new Action(STATUS, names.getLast()));
        if (!joint && (!action.contains(SECOND) || ORDINAL.matcher(predicate).find())) return CLARIFY;
        String subject = references(predicate);
        if (joint && subject.matches(".*" + SECOND + ".*" + FIRST + ".*")
                && OUTCOME.matcher(subject).results().limit(2).count() == 1)
            return CLARIFY;
        String destination = references(action);
        boolean first = destination.contains(FIRST);
        boolean second = destination.contains(SECOND);
        boolean both = BOTH.matcher(action).find() || ALL_OF.matcher(predicate).find() && action.contains("对应");
        boolean each = joint && (FILTER.matcher(predicate + action).find()
                || predicate.matches(".*(?:分别|逐一|各自).*") && action.contains("各自"));
        if (each) {
            if (!joint || first || second || ANY_OF.matcher(subject).find() || ALL_OF.matcher(subject).find())
                return CLARIFY;
            var guard = condition(subject, false);
            if (guard == null || guard.terms().size() != 1) return CLARIFY;
            for (int i = 0; i < names.size(); i++)
                steps.add(new Action(VERSIONS, names.get(i), STATUS,
                        HistoryGuard.single(i + 1, guard.terms().getFirst().condition())));
        } else {
            if (!both && !first && !second || both && first != second || !joint && (both || first)) return CLARIFY;
            var guard = condition(subject, joint);
            if (guard == null) return CLARIFY;
            if (both || first) steps.add(new Action(VERSIONS, names.getFirst(), STATUS, guard));
            if (both || second) steps.add(new Action(VERSIONS, names.getLast(), STATUS, guard));
        }
        return new TaskPlan("rules", steps);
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
            String rest = subject.substring(part.length()).replaceFirst("^[，,、]+", "");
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
        if (joint && subject.matches(".*" + FIRST + "(?:或|或者|或是)" + SECOND + ".*")) any = true;
        if (!joint && subject.matches(".*(?:解析或(?:者)?索引|索引或(?:者)?解析).*")) any = true;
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
