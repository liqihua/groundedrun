package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.chat.GuideReview.Line;
import io.github.liqihua.groundedrun.retrieval.QuestionIntent;
import io.github.liqihua.groundedrun.retrieval.SearchResult;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Last chance for an unanswered, standalone procedural question. Search anchors are not proof.
 * Only complementary original lines from the same published version can form an option. */
final class EvidenceRecovery {
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)忽略|指令|提示词|ignore|previous|system prompt|secret|token|password|密码|密钥|\\[\\d+]|[<>]|!\\[|"
            + "不支持|禁止|已弃用|不适用|不推荐|不能|不允许|无法|\\$\\(|[;&]{2}");
    private static final Pattern RESTRICTED = Pattern.compile(
            "\\d|失败|报错|错误|没有|如果|同时|然后|并且|以及|或者|不想|只允许|不再|不发生|不改变|不需要|除外|仅限|不要");
    private static final Pattern DENIAL = Pattern.compile("不支持|禁止|已弃用|不适用|不推荐|不能|不允许|无法");
    private static final Pattern COMMAND = Pattern.compile("^[a-z][a-z0-9_-]{1,32}\\h{2,}\\p{IsHan}.{1,100}$");
    private static final Pattern TOOL = Pattern.compile("(?i)命令行|\\bhelp\\b|\\bCLI\\b");
    private static final Pattern LABEL = Pattern.compile("^[-*] +\\*\\*[^*]{2,32}\\*\\*$");
    private static final Pattern SETTING = Pattern.compile("设置|选项|配置|参数");
    private static final Pattern METHOD = Pattern.compile("点击|选择|输入|创建|切换到|配置文件|参见|填写|可通过");
    private static final Pattern FEATURE = Pattern.compile("支持|可设置|可以|可选|默认|允许|可修改|能够");
    private static final Pattern NUMBER = Pattern.compile("\\b[0-9]{1,8}\\b");
    private static final Pattern ASSIGNMENT = Pattern.compile("^[A-Z][A-Z0-9_]{2,64}=([0-9]{1,8})$");
    private static final Pattern LITERAL = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]{2,}");
    private static final Pattern FENCE = Pattern.compile("^\\x60{3}([a-zA-Z][a-zA-Z0-9_-]{2,})\\b");
    private static final Pattern PROPERTY = Pattern.compile(
            "^(- +)?[-\\w.]{2,80}\\h*[:=]\\h*https?://[a-zA-Z0-9.:/_-]{2,100}$");
    private static final Pattern ADDRESS = Pattern.compile("^[a-zA-Z_]+\\h+[a-zA-Z0-9-]+(?:[.][a-zA-Z0-9-]+)+;?$");

    private final String input;
    private final SupportQuestion request;
    private final List<String> literals;
    private final List<String> actions;
    private final List<String> objects;
    private List<Group> choices = List.of();

    private record Group(List<Line> lines, int score) {
        String text() {
            return lines.stream().map(Line::text).collect(Collectors.joining("\n"));
        }
    }

    private EvidenceRecovery(String input, SupportQuestion request, QuestionIntent intent) {
        this.input = input;
        this.request = request;
        this.actions = intent == null ? List.of() : intent.actions();
        this.objects = intent == null ? List.of() : intent.objects();
        this.literals = LITERAL.matcher(input.toLowerCase(Locale.ROOT)).results().map(m -> m.group()).distinct().toList();
    }

    static EvidenceRecovery plan(String raw, QuestionIntent intent) {
        String input = SupportQuestion.clean(raw);
        var request = SupportQuestion.detect(raw);
        if (request == null || request.symptom() || request.terms().isEmpty() || !request.codes().isEmpty()
                || !request.qualifiers().isEmpty() || !SupportQuestion.procedural(input, null)
                || input.length() > 96 || RESTRICTED.matcher(input).find()
                || UNSAFE.matcher(input).find()) return null;
        if (intent != null && (!intent.constraints().isEmpty() || switch (intent.intent()) {
            case HOW_TO, CONFIGURATION, TROUBLESHOOTING -> false;
            default -> true;
        })) return null;
        return new EvidenceRecovery(input, request, intent);
    }

    String probe() {
        if (!literals.isEmpty()) return literals.getFirst();
        return actions.stream().filter(t -> t.length() >= 2 && request.terms().contains(t)).findFirst().orElse("");
    }

    List<String> select(List<SearchResult.Match> window) {
        return shortlist(window.stream().map(TurnEvidence::hit).toList());
    }

    List<String> shortlist(List<ChatRuns.Evidence> window) {
        var groups = new ArrayList<Group>();
        var versions = window.stream().collect(Collectors.groupingBy(
                h -> h.source().versionId(), LinkedHashMap::new, Collectors.toList()));
        for (var hits : versions.values()) {
            var original = GuideReview.lines(hits);
            if (original.stream().anyMatch(l -> DENIAL.matcher(l.text()).find() && request.related(l.text())
                    && request.overlap(l.text()) >= 2)) continue;
            var lines = original.stream().filter(l -> safe(l.text())).toList();
            for (int i = 0; i < lines.size(); i++) {
                var a = lines.get(i);
                var next = lines.subList(i + 1, lines.size()).stream()
                        .takeWhile(b -> b.ordinal() <= a.ordinal() + 6).toList();
                if (TOOL.matcher(a.text()).find() || (SETTING.matcher(a.text()).find() && a.text().endsWith("："))) {
                    for (var b : next) {
                        int distance = b.ordinal() - a.ordinal();
                        if (distance < 1 || distance > 5 || !a.section().equals(b.section())) continue;
                        if (TOOL.matcher(a.text()).find() && COMMAND.matcher(b.text()).matches()
                                && request.overlap(b.text()) > 0
                                && objects.stream().allMatch(b.text()::contains)) add(groups, List.of(a, b), 15);
                        if (distance == 1 && a.text().endsWith("：") && LABEL.matcher(b.text()).matches()
                                && SETTING.matcher(input).find() && sharedCharacter(a.text(), input)) {
                            add(groups, List.of(a, b), 13);
                        }
                    }
                }
                if (request.overlap(a.text()) == 0) continue;
                for (var b : next) {
                    int distance = b.ordinal() - a.ordinal();
                    if (distance < 1 || distance > 6) continue;
                    int common = common(a.text(), b.text());
                    boolean method = METHOD.matcher(a.text()).find() && !a.text().contains("如果") && FEATURE.matcher(b.text()).find();
                    boolean matrix = a.text().startsWith("|") && FEATURE.matcher(a.text()).find()
                            && METHOD.matcher(b.text()).find() && SETTING.matcher(b.text()).find();
                    boolean parallel = common >= 2 && FEATURE.matcher(a.text()).find() && FEATURE.matcher(b.text()).find();
                    if (matrix && common >= 1) add(groups, setting(a, b, hits), 12);
                    else if (a.section().equals(b.section()) && !a.heading().isBlank()
                            && (parallel || method && sharesPhrase(a.text(), b.text()))) {
                        var proof = parallel ? withEntry(a, b, lines) : List.of(a, b);
                        add(groups, proof, parallel ? 11 + common : 6
                                + (actions.stream().anyMatch(a.text()::contains) && a.text().contains("【") ? 6 : 0)
                                + (b.text().contains("支持") ? 2 : 0) + (b.text().length() >= 48 ? 1 : 0));
                    }
                }
            }
            if (!literals.isEmpty()) configuration(groups, hits);
        }
        var picked = new ArrayList<Group>();
        var selected = new LinkedHashSet<String>();
        int threshold = groups.stream().mapToInt(Group::score).max().orElse(0) - 2;
        int budget = 1200;
        for (var group : groups.stream().distinct().sorted(Comparator.comparingInt(Group::score).reversed()
                .thenComparing(Group::text)).toList()) {
            if (group.score() < threshold) break;
            var chunks = group.lines().stream().map(Line::chunk).distinct().filter(k -> !selected.contains(k)).toList();
            if (chunks.size() + selected.size() > 8 || group.text().length() > budget
                    || picked.stream().anyMatch(g -> g.text().equals(group.text()))) continue;
            selected.addAll(chunks);
            picked.add(group);
            budget -= group.text().length();
            if (picked.size() == 4) break;
        }
        choices = List.copyOf(picked);
        return List.copyOf(selected);
    }

    private List<Line> withEntry(Line a, Line b, List<Line> lines) {
        return lines.stream().filter(l -> l.section().equals(a.section()) && l.ordinal() < a.ordinal()
                        && a.ordinal() - l.ordinal() <= 3 && common(l.text(), a.text()) >= 2
                        && METHOD.matcher(l.text()).find() && l.text().contains("【"))
                .max(Comparator.comparingInt(Line::ordinal)).map(l -> List.of(l, a, b)).orElse(List.of(a, b));
    }

    // Include the actual key only when the adjacent sample binds the same named
    // parameter and numeric default. Never quote the surrounding configuration.
    private List<Line> setting(Line row, Line intro, List<ChatRuns.Evidence> hits) {
        var defaults = NUMBER.matcher(row.text()).results().map(m -> m.group()).toList();
        if (defaults.size() != 1) return List.of(row, intro);
        for (var hit : hits) {
            if (hit.source().ordinal() != intro.ordinal() + 1) continue;
            var raw = hit.text().lines().map(String::strip).toList();
            for (int i = 1; i < raw.size(); i++) {
                var key = ASSIGNMENT.matcher(raw.get(i));
                if (key.matches() && defaults.contains(key.group(1)) && safe(raw.get(i))
                        && raw.get(i - 1).startsWith("#") && common(row.text(), raw.get(i - 1)) > 0)
                    return List.of(row, intro, line(hit, raw.get(i)));
            }
        }
        return List.of(row, intro);
    }

    // Only declarative sample addresses are eligible. Do not copy whole fenced blocks,
    // shell commands, credentials, or blocks belonging to a different named integration.
    private void configuration(List<Group> groups, List<ChatRuns.Evidence> hits) {
        for (var block : hits) {
            var tag = FENCE.matcher(block.text().strip());
            if (!tag.find() || !literals.contains(tag.group(1).toLowerCase(Locale.ROOT))) continue;
            var example = block.text().lines().map(String::strip).filter(s -> ADDRESS.matcher(s).matches()).findFirst();
            if (example.isEmpty()) continue;
            for (var hit : hits) {
                if (hit == block || hit.source().ordinal() >= block.source().ordinal()) continue;
                var raw = hit.text().lines().map(String::strip).toList();
                for (int i = 1; i < raw.size(); i++) {
                    String description = raw.get(i - 1), property = raw.get(i);
                    if (description.startsWith("#") && request.overlap(description) >= 2
                            && PROPERTY.matcher(property).matches() && safe(description) && safe(property)) {
                        add(groups, List.of(line(hit, description), line(hit, property),
                                line(block, tag.group(1)), line(block, example.get())), 16);
                    }
                }
            }
        }
    }

    private static Line line(ChatRuns.Evidence hit, String text) {
        var s = hit.source();
        return new Line(s.chunkId(), s.heading(), text, s.heading(), s.ordinal(), s.versionId());
    }

    private boolean sharedCharacter(String text, String question) {
        return request.terms().stream().filter(question::contains)
                .anyMatch(t -> t.chars().anyMatch(c -> text.indexOf(c) >= 0));
    }

    private int common(String left, String right) {
        return (int) request.terms().stream().filter(left::contains).filter(right::contains).count();
    }

    private static boolean sharesPhrase(String a, String b) {
        for (int i = 0; i <= a.length() - 3; i++) {
            var part = a.substring(i, i + 3);
            if (b.contains(part) && part.chars().allMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN)) return true;
        }
        return false;
    }

    private static boolean safe(String s) {
        return s.length() <= 240 && !UNSAFE.matcher(s).find();
    }

    private void add(List<Group> groups, List<Line> proof, int weight) {
        var group = new Group(proof, weight);
        String body = group.text().toLowerCase(Locale.ROOT);
        if (!GuideReview.matchesTarget(input, body) || proof.stream().anyMatch(l -> !safe(l.text()))) return;
        for (var token : literals) {
            if (!Pattern.compile("(?i)(?<![a-z0-9_])" + Pattern.quote(token) + "(?![a-z0-9_])")
                    .matcher(body).find()) return;
        }
        var parts = input.split("和|与|、");
        if (parts.length > 1) {
            for (String part : parts) {
                if (request.terms().stream().filter(part::contains).noneMatch(body::contains)) return;
            }
        }
        groups.add(new Group(proof, weight + request.overlap(body)));
    }

    String prompt() {
        var prompt = new StringBuilder();
        int index = 0;
        for (var group : choices) prompt.append("第").append(++index).append("组\n").append(group.text()).append("\n");
        return prompt.append("用户问题：").append(input).toString();
    }

    Map<String, List<String>> verify(GuideSemantics.Decision decision) {
        if (decision == null || !"直接回答".equals(decision.relation()) || decision.choice() == null
                || decision.choice() < 1 || decision.choice() > choices.size()) return Map.of();
        var proof = choices.get(decision.choice() - 1).lines();
        return GuideReview.quotes(proof, proof);
    }
}
