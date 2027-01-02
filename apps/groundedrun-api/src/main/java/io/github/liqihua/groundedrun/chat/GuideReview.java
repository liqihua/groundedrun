package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.retrieval.BusinessCodes;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Review standalone usage questions as numbered documentation lines. No generated answer text is trusted. */
final class GuideReview {
    private static final Pattern TERM = Pattern.compile("(?i)[a-z][a-z0-9_]+");
    private static final Pattern CONDITION = Pattern.compile("(?:当|若|如果)([^，,。\\n]{0,24}(?:未|不|没有)[^，,。\\n]{1,18})");
    private static final Pattern TARGET = Pattern.compile(
            "(?:配置|设置|调整|更改|修改|切换|变更|转换|指定|改)(?:为|成|到)\\h*([\\p{IsHan}a-zA-Z0-9_./-]{2,48})");
    private static final Pattern VERSION = Pattern.compile("(?i)\\bv?\\d+\\.\\d+\\.\\d+\\b");
    record Line(String chunk, String heading, String text, String section, int ordinal, String source) {
        Line(String chunk, String heading, String text, String section, int ordinal) {
            this(chunk, heading, text, section, ordinal, section);
        }

        Line(String chunk, String heading, String text, String section) {
            this(chunk, heading, text, section, 0);
        }

        Line(String chunk, String heading, String text) {
            this(chunk, heading, text, chunk);
        }
    }

    static List<Line> lines(List<ChatRuns.Evidence> candidates) {
        var lines = new ArrayList<Line>();
        for (var hit : candidates) {
            String chunk = hit.source().chunkId();
            // Skip front matter, component wrappers, examples inside code fences and navigation.
            boolean frontMatter = hit.text().stripLeading().startsWith("---\n");
            boolean first = true, code = false;
            for (var raw : hit.text().strip().lines().toList()) {
                String line = raw.strip();
                if (frontMatter) {
                    if (!first && line.equals("---")) frontMatter = false;
                    first = false;
                    continue;
                }
                if (line.startsWith("```") || line.startsWith("~~~")) code = !code;
                if (code || !SupportQuestion.prose(line) || line.length() > 400) continue;
                String heading = hit.source().heading();
                String source = hit.source().documentId() + ":" + hit.source().versionId();
                String section = heading.isBlank() ? chunk : source + "/" + heading;
                lines.add(new Line(chunk, heading, line, section, hit.source().ordinal(), source));
            }
        }
        return lines;
    }

    static Map<String, List<String>> verified(String input, SupportQuestion question, List<Line> lines, List<Integer> ids,
                                               Boolean supported) {
        if (!Boolean.TRUE.equals(supported) || ids == null || ids.isEmpty() || ids.size() > 4) return Map.of();
        if (ids.stream().distinct().count() != ids.size()) return Map.of();
        var chosen = new ArrayList<Line>();
        for (Integer id : ids) {
            if (id == null || id < 1 || id > lines.size()) return Map.of();
            chosen.add(lines.get(id - 1));
        }
        if (!compatible(question, chosen)) return Map.of();
        String body = chosen.stream().map(Line::text).collect(Collectors.joining("\n"));
        return covers(input, body, question) ? quotes(lines, chosen) : Map.of();
    }

    static Map<String, List<String>> quotes(List<Line> original, List<Line> proof) {
        var result = new LinkedHashMap<String, List<String>>();
        proof.stream().sorted(Comparator.comparingInt(Line::ordinal).thenComparingInt(original::indexOf))
                .forEach(l -> result.computeIfAbsent(l.chunk(), k -> new ArrayList<>()).add(l.text()));
        return result;
    }

    // Scope comes from the authorized hit, never from a model-provided heading or identifier.
    // Each additional section must supply a distinct part of the question. Nearby siblings may
    // split a procedure, while distant sections also need a common subject in their bodies.
    static boolean compatible(SupportQuestion question, List<Line> proof) {
        return compatible(question, proof, List.of());
    }

    static boolean compatible(SupportQuestion question, List<Line> proof, List<String> objects) {
        if (proof.isEmpty() || proof.stream().map(Line::source).distinct().count() != 1) return false;
        var sections = proof.stream().collect(Collectors.groupingBy(Line::section));
        String body = proof.stream().map(Line::text).collect(Collectors.joining("\n"));
        if (!question.related(body)) return false;
        if (sections.size() == 1) return true;
        if (sections.size() != 2 || proof.stream().anyMatch(l -> l.heading().isBlank())) return false;
        var parts = List.copyOf(sections.values());
        var left = parts.getFirst();
        var right = parts.getLast();
        String a = visible(left.stream().map(Line::text).collect(Collectors.joining("\n")));
        String b = visible(right.stream().map(Line::text).collect(Collectors.joining("\n")));
        int combined = question.overlap(a + "\n" + b);
        if (Math.max(question.overlap(a), question.overlap(b)) >= combined) return false;
        var ordinals = proof.stream().mapToInt(Line::ordinal).summaryStatistics();
        if (sameParent(left.getFirst(), right.getFirst()) && ordinals.getMax() - ordinals.getMin() <= 3)
            return true;

        // Outside a short sibling procedure, a shared fragment of a compound noun can
        // refer to different objects. Bind both sections to an actual user-supplied phrase.
        String first = SupportQuestion.terminology(a);
        String second = SupportQuestion.terminology(b);
        if (!objects.isEmpty()) {
            return objects.stream().map(SupportQuestion::terminology)
                    .anyMatch(name -> first.contains(name) && second.contains(name));
        }
        // Without an intent plan require a complete Latin identifier or overlapping
        // adjacent Chinese bigrams in both passages, never a single generic bigram.
        var shared = question.terms().stream().filter(t -> first.contains(t) && second.contains(t)).toList();
        for (String term : shared) {
            if (term.matches("[a-z][a-z0-9_]+")) return true;
            for (String next : shared) {
                if (term.charAt(term.length() - 1) != next.charAt(0)) continue;
                String phrase = term + next.substring(1);
                if (first.contains(phrase) && second.contains(phrase)) return true;
            }
        }
        return false;
    }

    // Unlike model-selected lines, structured proof has already bound the action and object.
    // A paired operation can have two leaves under one named parent in one version.
    static Map<String, List<String>> bound(String input, SupportQuestion question, List<Line> proof, boolean siblings) {
        if (proof.isEmpty() || proof.size() > 4) return Map.of();
        var first = proof.getFirst();
        for (var line : proof) {
            if (Math.abs(line.ordinal() - first.ordinal()) > 3) return Map.of();
            if (!line.section().equals(first.section()) && !(siblings && sameParent(first, line))) return Map.of();
        }
        String body = proof.stream().map(Line::text).collect(Collectors.joining("\n"));
        if (!question.related(body) || !constraints(input, body, question)) return Map.of();
        var result = new LinkedHashMap<String, List<String>>();
        for (var line : proof) result.computeIfAbsent(line.chunk(), k -> new ArrayList<>()).add(line.text());
        return result;
    }

    static boolean sameParent(Line first, Line second) {
        int a = first.section().lastIndexOf(" / ");
        int b = second.section().lastIndexOf(" / ");
        return a > 0 && b > 0 && first.section().substring(0, a).equals(second.section().substring(0, b));
    }

    // Do not pair the right verb with the wrong integration, version, option or prerequisite.
    static boolean covers(String input, String body, SupportQuestion question) {
        return constraints(input, body, question)
                && question.overlap(visible(body)) >= Math.min(3, Math.max(1, (question.terms().size() + 1) / 2));
    }

    static String visible(String body) {
        return body.replaceAll("\\]\\([^)]*\\)", "]").toLowerCase(Locale.ROOT);
    }

    // A target state is mandatory even if the procedure and its object match.
    // Keep the head noun of possessive phrases. A matching word in a link URL is not evidence.
    static boolean matchesTarget(String input, String body) {
        var targets = TARGET.matcher(input.toLowerCase(Locale.ROOT));
        String text = visible(body);
        while (targets.find()) {
            String value = targets.group(1).replaceFirst("[吗呢啊呀]+$", "");
            String head = value.substring(value.lastIndexOf('的') + 1);
            if (!text.contains(head.length() >= 2 ? head : value)) return false;
        }
        return true;
    }

    private static boolean constraints(String input, String body, SupportQuestion question) {
        return constraints(input, body, question, true);
    }

    static boolean constraints(String input, String body, SupportQuestion question, boolean allowLabel) {
        String visible = visible(body);
        String asked = SupportQuestion.clean(input).toLowerCase(Locale.ROOT);
        if (VERSION.matcher(visible).results().anyMatch(v -> !asked.contains(v.group()))) return false;
        if (!question.matchesOptions(visible) || !matchesTarget(input, body)) return false;
        if (CONDITION.matcher(asked).results().anyMatch(c -> !c.group(1).equals("不是")
                && !visible.contains(c.group(1)))) return false;
        String canonical = SupportQuestion.terminology(visible);
        var term = TERM.matcher(asked);
        while (term.find()) {
            String word = term.group();
            // A leading label may be omitted only with strong evidence for the specific action.
            if (allowLabel && term.start() == 0 && term.end() < asked.length() && Character.isWhitespace(asked.charAt(term.end()))
                    && question.overlap(visible) >= (question.qualifiers().isEmpty() ? 4 : 3)) continue;
            if ((word.equals("embedding") || word.equals("embeddings")) && canonical.contains("向量模型")) continue;
            if (word.equals("excel") && canonical.contains("excel")) continue;
            if (!Pattern.compile("(?i)(?<![a-z0-9_])" + Pattern.quote(word) + "(?![a-z0-9_])")
                    .matcher(visible).find()) return false;
        }
        if (!BusinessCodes.numbers(visible).containsAll(BusinessCodes.numbers(asked))) return false;
        return GuideIntent.addresses(asked, visible);
    }

    private GuideReview() {}
}
