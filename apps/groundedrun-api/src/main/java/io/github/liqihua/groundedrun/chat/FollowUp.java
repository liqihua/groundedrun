package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.retrieval.BusinessCodes;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Replay only visible user questions. A complete question replaces the previous frame. */
record FollowUp(String subject, String priorQuestion, List<Expense> expenses, String codeQuery,
                boolean inherited, List<FollowUp> parts) {
    private FollowUp(String subject, String priorQuestion, List<Expense> expenses, String codeQuery, boolean inherited) {
        this(subject, priorQuestion, expenses, codeQuery, inherited, List.of());
    }

    record Intent(String topic, String subject, List<String> items, String intent,
                  boolean inherited, List<String> queries) {}

    enum Expense {
        HOTEL("住宿费", "住宿|住酒店|住宾馆|住一晚|房费|酒店费|酒店房价|客房"),
        TRANSPORT("市内交通费", "交通|车费|打车|出租车|地铁"),
        MEAL("伙食补助", "伙食|餐补|餐费|用餐|吃饭");

        final String label;
        final Pattern pattern;

        Expense(String label, String names) {
            this.label = label;
            this.pattern = Pattern.compile(names);
        }

        boolean in(String text) {
            return pattern.matcher(text).find();
        }

        static List<Expense> parse(String text) {
            return Arrays.stream(values()).filter(item -> item.in(text)).toList();
        }
    }

    private static final Pattern ELLIPSIS = Pattern.compile(
            "^(?:那(?:么)?|换成|换到|改成|改为)?\\s*(\\p{IsHan}{2,6})\\s*呢[？?！!。]*$");
    private static final Pattern OTHER = Pattern.compile(
            "怎么|如何|多少|多久|哪|什么|为何|是否|可以|能否|具体|还有|其他|这个|那个|它们|[的与或]|.和.");
    private static final Pattern PRICE = Pattern.compile("多少|几元|限额|费用?上限|报销标准|住宿标准");
    private static final Pattern VALUE = Pattern.compile(
            "[0-9零一二两三四五六七八九十百千万]+\\s*(?:元|块|圆|美元|人民币)|[¥￥$]\\s*\\d|不予报销|不得报销|不报销|免费|不限额|实报实销");
    private static final Pattern PLACE = Pattern.compile(
            "^(?:去|到|在|前往)?(\\p{IsHan}{2,6}?)(?=出差|差旅|的?住宿|的?市内交通|的?交通费|的?伙食|的?餐补|住酒店)");
    private static final Pattern CHANGE_ITEM = Pattern.compile(
            "^(?:那(?:么)?|换成|改为)?(?:住宿费?|(?:市内)?交通费?|伙食补助|餐补|餐费|打车费|房费|酒店费)"
            + "(?:[和与、及](?:住宿费?|(?:市内)?交通费?|伙食补助|餐补|餐费|打车费|房费|酒店费))*"
            + "(?:呢|(?:各|分别)?(?:能报|报销|是|能报销)?多少(?:钱|元)?)?[？?！!。]*$");
    private static final Pattern SHORT_CODE = Pattern.compile("^(?:那|换成|改为)?\\s*[a-zA-Z0-9._-]+\\s*呢[？?。]*$");
    private static final Pattern REFERENCE = Pattern.compile("^(?:它|这款|该型号|该合同|这个编号|该错误码)");
    private static final Pattern INDEPENDENT = Pattern.compile(
            "^(?!那|这|它|该|此|上述|上一|还|继续|换|改|如果|是否|能否|其中).{4,}(?:什么|多久|怎么|如何|在哪|是谁|哪里|几天|多少).*");

    static boolean independent(String question) {
        // Length alone cannot distinguish a short new topic from a reference.
        return INDEPENDENT.matcher(question).matches() && !question.contains("呢");
    }

    private static final Pattern CODE_PAIR = Pattern.compile(
            "^(?:型号\\s*)?([\\w.-]+)\\s*[和与、]\\s*([\\w.-]+)\\s*(的?.*分别.*)$");
    private static final Pattern CITY_PAIR = Pattern.compile(
            "^(\\p{IsHan}{2,6}?)[和与、](\\p{IsHan}{2,6}?)(?:的)?((?:住宿|交通费|市内交通|餐补|伙食).*分别.*)$");

    // Split only two explicitly named subjects with a shared predicate. Do not bind a later
    // pronoun to either alternative. Keep dates, exclusions and other conditions intact.
    private static FollowUp compare(String text) {
        var codes = BusinessCodes.codes(text);
        var match = (codes.size() == 2 ? CODE_PAIR : CITY_PAIR).matcher(text);
        if (!match.matches()) return null;
        String suffix = match.group(3).replace("分别", "");
        var left = next(null, match.group(1) + suffix);
        var right = next(null, match.group(2) + suffix);
        if (left == null || right == null || left.subject.equals(right.subject)
                || !left.expenses.equals(right.expenses) || left.expenses.size() > 1) return null;
        return new FollowUp(left.subject + "、" + right.subject, text, left.expenses, null,
                false, List.of(left, right));
    }

    static FollowUp resolve(String question, List<ChatRuns.Turn> history) {
        var comparison = compare(question);
        if (comparison != null) return comparison;
        FollowUp state = null;
        for (var turn : history) {
            String text = turn.question().strip();
            state = compare(text) == null ? next(state, text) : null;
        }
        var current = next(state, question.strip());
        if (current != null) return current;
        // Preserve generic short substitutions outside the structured domains.
        String subject = subjectOf(question);
        if (subject == null || !Expense.parse(subject).isEmpty()) return null;
        for (var turn : history.reversed()) {
            if (subjectOf(turn.question()) == null) return new FollowUp(subject, turn.question(), List.of(), null, true);
        }
        return null;
    }

    private static FollowUp next(FollowUp previous, String text) {
        var codes = BusinessCodes.codes(text);
        if (codes.size() == 1) {
            String code = codes.iterator().next().toUpperCase(Locale.ROOT);
            if (SHORT_CODE.matcher(text).matches() && previous != null && previous.codeQuery != null) {
                String query = Pattern.compile(Pattern.quote(previous.subject), Pattern.CASE_INSENSITIVE)
                        .matcher(previous.codeQuery).replaceAll(code);
                return new FollowUp(code, previous.codeQuery, List.of(), query, true);
            }
            return new FollowUp(code, text, List.of(), text, false);
        }
        if (!codes.isEmpty()) return null;
        if (previous != null && previous.codeQuery != null && REFERENCE.matcher(text).find()) {
            return new FollowUp(previous.subject, previous.codeQuery, List.of(), previous.subject + " " + text, true);
        }
        if (previous != null && !previous.expenses.isEmpty()) {
            if (CHANGE_ITEM.matcher(text).matches()) {
                return new FollowUp(previous.subject, previous.resolved(), Expense.parse(text), null, true);
            }
            String subject = subjectOf(text);
            if (subject != null && Expense.parse(subject).isEmpty() && !subject.endsWith("费")) {
                return new FollowUp(subject, previous.inherited ? previous.resolved() : previous.priorQuestion,
                        previous.expenses, null, true);
            }
        }
        var place = PLACE.matcher(text);
        var expenses = Expense.parse(text);
        if (!place.find() || expenses.isEmpty() || !PRICE.matcher(text).find()
                || !BusinessCodes.numbers(text).isEmpty() || text.matches(".*(?:不含|除外|不超过|特殊|实习|经理|总监|节假日|周末).*")
                || OTHER.matcher(place.group(1)).find() || text.matches(".*[、，,和与及].*(?:出差|差旅).*")) return null;
        return new FollowUp(place.group(1), text, expenses, null, false);
    }

    private static String subjectOf(String question) {
        var match = ELLIPSIS.matcher(question.strip());
        return match.matches() && !OTHER.matcher(match.group(1)).find() ? match.group(1) : null;
    }

    boolean structured() {
        return !parts.isEmpty() || !expenses.isEmpty() || codeQuery != null;
    }

    boolean needsContext(boolean hasHistory) {
        return inherited || hasHistory || expenses.size() > 1 || !parts.isEmpty();
    }

    Intent intent() {
        if (!parts.isEmpty()) {
            var first = parts.getFirst().intent();
            return new Intent(first.topic(), subject, first.items(), "分别核对", false,
                    parts.stream().map(FollowUp::resolved).toList());
        }
        if (codeQuery != null) return new Intent("业务编号", subject, List.of(), "按编号查询", inherited, List.of(codeQuery));
        var items = expenses.stream().map(e -> e.label).toList();
        boolean limit = priorQuestion.contains("上限") || priorQuestion.contains("限额");
        String suffix = limit ? "上限是多少？" : "能报销多少钱？";
        var queries = !inherited && items.size() == 1 ? List.of(priorQuestion) :
                items.stream().map(item -> subject + "出差" + item + suffix).toList();
        return new Intent("差旅报销", subject, items, limit ? "查询报销上限" : "查询报销金额", inherited, queries);
    }

    String resolved() {
        return String.join(" ", intent().queries());
    }

    boolean preserves(String query) {
        if (!parts.isEmpty()) return parts.stream().anyMatch(part -> part.preserves(query));
        if (codeQuery != null) return BusinessCodes.codes(query).contains(subject.toLowerCase(Locale.ROOT));
        if (!query.contains(subject)) return false;
        if (expenses.isEmpty()) return true;
        var requested = Expense.parse(query);
        return !requested.isEmpty() && expenses.containsAll(requested);
    }

    // Always include a deterministic query for each requested item, with the original last.
    List<String> queries(List<String> planned) {
        var queries = new LinkedHashSet<>(intent().queries());
        String raw = planned.getLast();
        for (var q : planned) {
            if (queries.size() < 3 && !q.equals(raw) && preserves(q)) queries.add(q);
        }
        queries.remove(raw);
        queries.add(raw);
        return List.copyOf(queries);
    }

    boolean relevant(ChatRuns.Evidence hit) {
        if (!parts.isEmpty()) return parts.stream().anyMatch(part -> part.relevant(hit));
        String heading = hit.source().heading();
        if (codeQuery != null) return BusinessCodes.codes(heading + "\n" + hit.text())
                .contains(subject.toLowerCase(Locale.ROOT));
        return (heading.contains(subject) || hit.text().contains(subject))
                && expenses.stream().anyMatch(e -> e.in(heading) || e.in(hit.text()));
    }

    boolean matches(String heading, String sentence) {
        if (!parts.isEmpty()) return parts.stream().anyMatch(part -> part.matches(heading, sentence));
        if (codeQuery != null) {
            var codes = BusinessCodes.codes(sentence);
            if (codes.isEmpty()) codes = BusinessCodes.codes(heading);
            return codes.size() == 1 && codes.contains(subject.toLowerCase(Locale.ROOT));
        }
        if (!heading.contains(subject) && !sentence.contains(subject)) return false;
        if (expenses.isEmpty()) return true;
        return VALUE.matcher(sentence).find() && expenses.stream().anyMatch(e -> supports(e, heading, sentence));
    }

    private static boolean supports(Expense item, String heading, String sentence) {
        return item.in(sentence) || (Expense.parse(sentence).isEmpty() && item.in(heading));
    }

    boolean binds(String claim, List<ChatRuns.Evidence> sources) {
        if (BusinessCodes.numbers(claim).isEmpty()) return true;
        if (parts.isEmpty()) {
            if (expenses.size() < 2) return true;
            var items = Expense.parse(claim);
            return items.size() == 1 && sources.stream()
                    .allMatch(c -> supports(items.getFirst(), c.source().heading(), c.excerpt()));
        }
        // A shared footer cannot establish which value belongs to which subject.
        var named = parts.stream().filter(p -> claim.toUpperCase(Locale.ROOT).contains(p.subject)).toList();
        if (named.size() != 1) return false;
        return sources.stream().allMatch(c -> named.getFirst().matches(c.source().heading(), c.excerpt()));
    }

    boolean covers(List<ChatRuns.Evidence> citations) {
        if (!parts.isEmpty()) return parts.stream().allMatch(part -> citations.stream()
                .anyMatch(c -> part.matches(c.source().heading(), c.excerpt())));
        return expenses.stream().allMatch(item -> citations.stream()
                .anyMatch(c -> supports(item, c.source().heading(), c.excerpt())));
    }
}
