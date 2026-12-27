package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.retrieval.BusinessCodes;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Narrow routing for short, single-fact lookups. A lexical match alone never approves a quote. */
record DirectEvidence(List<String> terms, Set<String> codes, FollowUp expense, AnswerKind kind, String channel) {
    enum AnswerKind { TEXT, NUMBER, DURATION }

    private static final Pattern ASK_DURATION = Pattern.compile("多久|多长时间|(?:几|多少)(?:个?工作日|个?月|天|日|周|年|小时|分钟|秒)(?:内)?(?:能|可)?");
    private static final Pattern DURATION = Pattern.compile(
            "[0-9零一二两三四五六七八九十百千万半]+\\h*(?:个?工作日|天|日|周|个月|月|年|小时|分钟|秒)|长期|永久|无期限|不限期");
    private static final Pattern COMPLEX = Pattern.compile(
            "条件下|如果|或者|以及|分别|除外|是否|能否|可以|不|无|[和与及吗，,、；;\\n]");
    private static final Pattern ASK_CHANNEL = Pattern.compile(
            "(?:时)?(?:应该|应当|应|需要|需|须|要)?(?:通过|经由|在|使用|用|到)(?:什么|哪一个|哪个)(平台|系统|网站)");
    private static final Pattern UNNAMED_CHANNEL = Pattern.compile("(?:通过|经由|使用|指定|相关|上述|相应|该|本|此|在|到|(?<!应)用)$");
    private static final Pattern ACTION = Pattern.compile("预订|预约|申请|提交|登记|办理|上传|下载|归档");
    private static final Pattern QUESTION = Pattern.compile(
            "怎么填(?:写)?|如何填(?:写)?|怎样填(?:写)?|怎么|如何|怎样|是什么|什么|请问|应该|应当|需要|应|的|[ ？?。]");
    private static final Pattern UNIT_SPACE = Pattern.compile("(?<=\\d)\\h+(?=[\\p{IsHan}a-zA-Z%％])");
    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+.*");

    static DirectEvidence forQuestion(String question, FollowUp state) {
        if (state != null && !state.inherited() && state.parts().isEmpty() && state.expenses().size() == 1) {
            return new DirectEvidence(List.of(), Set.of(), state, AnswerKind.TEXT, null);
        }
        var codes = BusinessCodes.codes(question);
        if (question.length() > 96 || codes.size() > 1 || COMPLEX.matcher(question).find()) return null;
        String text = normalize(question);
        if (!codes.isEmpty()) {
            text = text.replace(codes.iterator().next(), " ").replace("合同", " ");
        }
        AnswerKind kind = AnswerKind.TEXT;
        String channel = null;
        var via = ASK_CHANNEL.matcher(text);
        if (via.find() && ACTION.matcher(text).find()) {
            // The object may precede the action in the source. Keep both, including any qualifiers.
            channel = via.group(1);
            text = ACTION.matcher(via.replaceFirst(" ")).replaceAll(" $0 ");
        } else if (ASK_DURATION.matcher(text).find()) {
            kind = AnswerKind.DURATION;
            text = ASK_DURATION.matcher(text).replaceAll(" ");
            // Keep the action as a separate constraint even when the subject and verb are separated in the source.
            text = text.replaceAll("(保留|存放|保存|存储|提前|等待|持续)", " $1 ");
        } else if (text.contains("多少")) {
            kind = AnswerKind.NUMBER;
            text = text.replace("多少", " ").replace("支付", " 支付 ");
        }
        // Preserve every remaining constraint. A bare identifier is insufficient.
        var terms = QUESTION.splitAsStream(text).map(String::strip).filter(s -> !s.isEmpty()).toList();
        int length = terms.stream().mapToInt(String::length).sum();
        if (length < (codes.isEmpty() ? 4 : 2)) return null;
        return new DirectEvidence(terms, codes, null, kind, channel);
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replace("付款条件", "支付").replace("付款", "支付")
                .replace("拆封", "开封").replace("没有", "未").replace("没", "未");
    }

    static boolean heading(String line) {
        return HEADING.matcher(line.strip()).matches();
    }

    boolean matches(String heading, String text) {
        return matchesSubject(heading, text) && supportsType(text);
    }

    boolean eligible(String heading, String text, boolean extract) {
        if (extract) return matches(heading, text);
        // A product name such as OA can be valid without the literal suffix “系统”.
        // Let the full reviewer judge it, but never accept a generic “指定系统” or a different task.
        if (channel != null) return !text.contains(channel) && matchesSubject(heading, text);
        return kind != AnswerKind.DURATION || supportsType(text);
    }

    private boolean matchesSubject(String heading, String text) {
        if (expense != null) return expense.matches(heading, text);
        var actual = BusinessCodes.codes(text);
        if (actual.isEmpty()) actual = BusinessCodes.codes(heading);
        if (!codes.equals(actual)) return false;
        String body = normalize(text);
        return terms.stream().allMatch(term -> body.contains(term)
                && (term.startsWith("未") || !body.contains("未" + term)));
    }

    private boolean supportsType(String text) {
        if (channel != null) {
            int end = text.indexOf(channel);
            if (end <= 0) return false;
            String prefix = text.substring(0, end).stripTrailing();
            return prefix.length() >= 2 && !UNNAMED_CHANNEL.matcher(prefix).find();
        }
        return switch (kind) {
            case TEXT -> true;
            case NUMBER -> !BusinessCodes.numbers(text).isEmpty();
            case DURATION -> DURATION.matcher(text).find();
        };
    }

    // The model's short answer is a check only. Use the complete, unmodified source sentence downstream.
    boolean contains(String source, String answer) {
        if (answer == null || answer.isBlank() || answer.equals("资料不足")) return false;
        String fragment = answer.strip().replaceFirst("[。.]$", "").strip();
        if (!supportsType(fragment) || !fragment.codePoints().anyMatch(Character::isLetterOrDigit)
                || !BusinessCodes.numbers(source).containsAll(BusinessCodes.numbers(fragment))) return false;
        String quoted = UNIT_SPACE.matcher(fragment).replaceAll("");
        String body = UNIT_SPACE.matcher(source).replaceAll("");
        String start = Character.isDigit(quoted.charAt(0)) ? "(?<![0-9.])" : "";
        String end = Character.isDigit(quoted.charAt(quoted.length() - 1)) ? "(?![0-9]|\\.[0-9])" : "";
        return Pattern.compile(start + Pattern.quote(quoted) + end).matcher(body).find();
    }
}
