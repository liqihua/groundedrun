package io.github.liqihua.groundedrun.retrieval;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A search plan, never a source of facts. Only needs may contain synonyms absent from the question. */
public record QuestionIntent(Kind intent, List<String> objects, List<String> actions,
                             List<String> constraints, List<String> needs) {
    public enum Kind { HOW_TO, CONFIGURATION, CAPABILITY, EXPLANATION, COMPARISON, TROUBLESHOOTING, FACT, UNKNOWN }

    private static final Pattern PLAIN = Pattern.compile("[\\p{L}\\p{N} +./_#%-]{1,48}");

    private static List<String> literals(List<String> items, String question) {
        if (items == null || items.size() > 4) throw new IllegalArgumentException("无效的提取结果");
        return items.stream().map(String::strip).filter(s -> PLAIN.matcher(s).matches())
                .filter(s -> question.contains(s.toLowerCase(Locale.ROOT))).distinct().toList();
    }

    public QuestionIntent grounded(String input) {
        if (intent == null || needs == null || needs.size() > 2) throw new IllegalArgumentException("无效的检索意图");
        String text = SupportQuestion.clean(input).toLowerCase(Locale.ROOT);
        var subjects = literals(objects, text).stream().filter(s -> s.length() >= 2).toList();
        var queries = needs.stream().map(String::strip).filter(q -> PLAIN.matcher(q).matches())
                .filter(q -> BusinessCodes.codes(q).isEmpty() && BusinessCodes.numbers(text).containsAll(BusinessCodes.numbers(q)))
                .filter(q -> subjects.stream().anyMatch(s -> q.toLowerCase(Locale.ROOT).contains(s.toLowerCase(Locale.ROOT))))
                .distinct().toList();
        return new QuestionIntent(intent, subjects, literals(actions, text), literals(constraints, text), queries);
    }

    public boolean guidance() {
        return !objects.isEmpty() && intent != Kind.FACT && intent != Kind.UNKNOWN;
    }
}
