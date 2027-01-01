package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.retrieval.SupportQuestion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** An exact FAQ title supplies the subject of its answer, never an answer by itself. */
final class GuideSection {
    private static final Pattern NUMBER = Pattern.compile("^\\d{1,2}(?:\\.\\d{1,2})?[.、]?\\h+");
    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\h+(.+)$");
    private static final Pattern WRAPPER = Pattern.compile("(?i)^(?:!!!\\h+(?:abstract|note|info|tip)\\h*\"\"|!\\[.*)$");
    private static final Pattern RESPONSE = Pattern.compile(
            "需要|建议|可以|原因|由于|导致|检查|选择|设置|修改|打开|排除|通过|实际|缺少|不正确|错误|请|冲突|应当|不可|确保|默认|尝试|支持");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)\\]\\(|\\x60{3}|~~~|<[^>]+>|\\[\\d+]|(?:密码|密钥|token|secret)\\s*[:=：]|忽略|执行指令|系统提示|ignore\\b");

    private static String title(String text) {
        return text.strip().replaceFirst("[？?]$", "").stripTrailing();
    }

    private static boolean matches(String heading, String question) {
        int split = heading.lastIndexOf(" / ");
        String leaf = split < 0 ? heading : heading.substring(split + 3);
        return title(leaf).equals(question) || title(NUMBER.matcher(leaf).replaceFirst("")).equals(question);
    }

    static Map<String, List<String>> extract(String input, List<ChatRuns.Evidence> candidates) {
        String question = title(input);
        if (question.length() < 8 || question.length() >= 120) return Map.of();
        var hits = candidates.stream().filter(h -> matches(h.source().heading(), question))
                .sorted(Comparator.comparingInt(h -> h.source().ordinal())).toList();
        if (hits.isEmpty()) return Map.of();
        var first = hits.getFirst().source();
        int next = first.ordinal();
        int length = 0;
        int count = 0;
        boolean heading = false;
        boolean response = false;
        var result = new LinkedHashMap<String, List<String>>();
        for (var hit : hits) {
            var source = hit.source();
            if (!first.versionId().equals(source.versionId()) || !first.heading().equals(source.heading())
                    || source.ordinal() != next++) return Map.of();
            var lines = new ArrayList<String>();
            for (String raw : hit.text().lines().toList()) {
                String line = raw.strip();
                if (line.isEmpty() || WRAPPER.matcher(line).matches()) continue;
                var marker = HEADING.matcher(line);
                if (marker.matches()) {
                    if (heading || count != 0 || !matches(marker.group(1), question)) return Map.of();
                    heading = true;
                    continue;
                }
                if (!heading || !SupportQuestion.prose(line) || UNSAFE.matcher(line).find()
                        || ++count > 4 || (length += line.length()) > 650) return Map.of();
                response |= RESPONSE.matcher(line).find();
                lines.add(line);
            }
            if (!lines.isEmpty()) result.put(source.chunkId(), List.copyOf(lines));
        }
        return response ? result : Map.of();
    }

    private GuideSection() {}
}
