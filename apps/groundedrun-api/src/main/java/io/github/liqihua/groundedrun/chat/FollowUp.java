package io.github.liqihua.groundedrun.chat;

import java.util.List;
import java.util.regex.Pattern;

/** A short, explicit substitution. Only user questions can supply the subject and the omitted intent. */
record FollowUp(String subject, String priorQuestion, Pattern expense) {
    private static final Pattern ELLIPSIS = Pattern.compile(
            "^(?:那(?:么)?|换成|换到|改成|改为)?\\s*(\\p{IsHan}{2,6})\\s*呢[？?！!。]*$");
    private static final Pattern OTHER = Pattern.compile(
            "怎么|如何|多少|多久|哪|什么|为何|是否|可以|能否|具体|还有|其他|这个|那个|它们|[的与或]|.和.");
    private static final Pattern PRICE = Pattern.compile("多少钱|多少元|报销多少|能报多少|费用?上限|金额是多少");
    private static final Pattern VALUE = Pattern.compile(
            "[0-9零一二两三四五六七八九十百千万]+\\s*(?:元|块|圆|美元|人民币)|[¥￥$]\\s*\\d|不予报销|不得报销|不报销|免费|不限额|实报实销");
    // A small set of unambiguous expense categories can veto a same-place, wrong-item match.
    // They never supply an answer, expand a search or override a negative model verdict.
    private static final List<Pattern> EXPENSES = List.of(
            Pattern.compile("住宿|住酒店|住宾馆|住一晚|房费|酒店费|酒店房价|客房"),
            Pattern.compile("交通|车费|打车|出租车|地铁"),
            Pattern.compile("伙食|餐补|餐费|用餐|吃饭"));

    static FollowUp resolve(String question, List<ChatRuns.Turn> history) {
        String subject = subjectOf(question);
        if (subject == null) return null;
        // In a chain of substitutions, the last complete question carries the omitted intent.
        for (var turn : history.reversed()) {
            if (subjectOf(turn.question()) == null) {
                String prior = turn.question();
                return new FollowUp(subject, prior, expenseFor(subject, prior));
            }
        }
        return null;
    }

    private static String subjectOf(String question) {
        var match = ELLIPSIS.matcher(question.strip());
        return match.matches() && !OTHER.matcher(match.group(1)).find() ? match.group(1) : null;
    }

    private static Pattern expenseFor(String subject, String prior) {
        if (!PRICE.matcher(prior).find()) return null;
        // A new expense (e.g. "那交通费呢") replaces the old category.
        String topic = hasExpense(subject) ? subject : prior;
        var matches = EXPENSES.stream().filter(p -> p.matcher(topic).find()).toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private static boolean hasExpense(String text) {
        return EXPENSES.stream().anyMatch(p -> p.matcher(text).find());
    }

    boolean matches(String heading, String sentence) {
        if (!heading.contains(subject) && !sentence.contains(subject)) return false;
        if (expense == null) return true;
        if (!VALUE.matcher(sentence).find()) return false;
        // A heading can supply missing context, never an amount or a competing expense type.
        return expense.matcher(sentence).find()
                || (!hasExpense(sentence) && expense.matcher(heading).find());
    }
}
