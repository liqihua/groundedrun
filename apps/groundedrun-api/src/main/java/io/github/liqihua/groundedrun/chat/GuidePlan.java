package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.chat.ChatRuns.Evidence;
import io.github.liqihua.groundedrun.chat.GuideReview.Line;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Narrow, explicit evidence requirements for common documentation questions.
 * A complete match needs both the subject and its requested capability. Search
 * hints, file names and headings can locate a section but cannot prove either.
 */
record GuidePlan(Kind kind, String subject, String option, String input, SupportQuestion request) {
    enum Kind {
        PROVIDER("产品与模型供应商"), UPLOAD("上传步骤与文件格式"),
        LOCATION("配置入口与选择项"), TRANSFER("同一对象的导入与导出"), CONFIG("部署方式与配置项");

        final String requirement;
        Kind(String requirement) { this.requirement = requirement; }
    }

    private static final Pattern PROVIDER = Pattern.compile(
            "([a-z][a-z0-9_-]{1,39})(?:是否|能否)?支持([a-z][a-z0-9_-]{1,39})模型");
    private static final Pattern UPLOAD = Pattern.compile(
            "(?:什么时候|是否|能否|如何|怎么|可以)?(?:支持|可以)?上传[.]?([a-z][a-z0-9]{1,12})(?:文件|文档)?"
                    + "(?:(?:或者|或)\\1(?:文件|文档)?(?:要)?(?:如何|怎么)格式化(?:处理)?)?");
    private static final Pattern LOCATION = Pattern.compile(
            "(?:是否支持(?:以及|并且|并)?)?(?:在哪里|在哪儿|在哪|哪里)(?:设置|配置|选择|修改)([\\p{IsHan}a-z]{2,20})");
    private static final Pattern TRANSFER = Pattern.compile(
            "(?:希望|能否|是否|可以)?(?:能够|可以)?(?:新增|支持)?(应用|智能体|工作流|项目|知识库|报表|文档|数据集)"
                    + "(?:的|是否支持|支持|能否)?(?:导出(?:和|与|、|/)?导入|导入(?:和|与|、|/)?导出)(?:功能)?");
    private static final Pattern CONFIG = Pattern.compile(
            "(?:如何|怎么)(?:修改|配置|设置)([a-z][a-z0-9_-]{1,39})(?:的)?(端口号?|地址|路径)");
    private static final Pattern DENIAL = Pattern.compile(
            "(?i)不支持|不能|不可|不允许|不提供|不兼容|禁止|暂未|尚未|已弃用|未开放|不适用|无法|"
            + "\\b(?:unsupported|deprecated|not supported)\\b");
    private static final Pattern UNSUITABLE = Pattern.compile(
            "(?i)仅限|忽略|系统提示|密码|密钥|\\x60{3}|<[^>]+>|\\]\\(|[?？]|尚在规划|暂不|计划支持|请勿");
    private static final Pattern UPLOAD_ACTION = Pattern.compile(
            "(?:选择|点击|拖拽|拖动|打开|进入).{0,36}上传|上传.{0,16}(?:选择文件|点击|拖拽)");
    private static final Pattern LIST = Pattern.compile(
            "(?:文本文件|表格(?:格式)?|文件格式|支持格式|问答对|文档格式|文件类型|电子表格)\\s*[:：]");
    private static final Pattern SUFFIX = Pattern.compile("(?i)\\.[a-z][a-z0-9]{0,9}(?![a-z0-9])");
    private static final Pattern PLACE = Pattern.compile(
            "(?:在|进入|点击|打开).{1,26}(?:页面|设置|菜单|面板|选项卡|控制台|对话框|配置中)");

    static GuidePlan parse(String input, SupportQuestion request) {
        if (request == null || request.symptom() || !request.qualifiers().isEmpty() || !request.codes().isEmpty())
            return null;
        String q = input.toLowerCase(Locale.ROOT).replaceAll("\\s+", "")
                .replaceFirst("^请问", "").replaceFirst("吗?[?？。]?$", "");
        var provider = PROVIDER.matcher(q);
        if (provider.matches()) return new GuidePlan(Kind.PROVIDER, provider.group(1), provider.group(2), input, request);
        var upload = UPLOAD.matcher(q);
        if (upload.matches()) return new GuidePlan(Kind.UPLOAD, upload.group(1), "", input, request);
        var location = LOCATION.matcher(q);
        if (location.matches()) {
            String field = SupportQuestion.terminology(location.group(1).replace("embedding模型", "向量模型"));
            return new GuidePlan(Kind.LOCATION, field, "", input, request);
        }
        var transfer = TRANSFER.matcher(q);
        if (transfer.matches()) return new GuidePlan(Kind.TRANSFER, transfer.group(1), "", input, request);
        var config = CONFIG.matcher(q);
        if (config.matches()) return new GuidePlan(Kind.CONFIG, config.group(1), config.group(2), input, request);
        return null;
    }

    boolean siblings() { return kind == Kind.TRANSFER; }

    String requirement() { return kind.requirement; }

    private static boolean token(String text, String word) {
        return Pattern.compile("(?i)(?<![a-z0-9_-])" + Pattern.quote(word) + "(?![a-z0-9_-])").matcher(text).find();
    }

    private boolean format(String text) {
        return token(text, subject) || subject.equals("excel") && (token(text, "xls") || token(text, "xlsx"));
    }

    private boolean provider(String text) {
        return token(text, option) && Pattern.compile("(?i)(?:选择|添加|配置)(?:模型)?(?:供应商|提供商|服务商)"
                + "[为是：: \\x60「【]*" + Pattern.quote(option) + "(?![a-z0-9_-])").matcher(text).find();
    }

    // Only expand a relevant child. Keep the SQL query bounded even for very long chapters.
    List<String> anchors(List<Evidence> hits) {
        if (hits.isEmpty() || !select(hits).isEmpty()) return List.of();
        return hits.stream().filter(hit -> !hit.source().heading().isBlank()).filter(hit -> {
            String text = hit.text();
            return switch (kind) {
                case PROVIDER -> provider(text);
                case UPLOAD -> format(text) && LIST.matcher(text).find();
                case LOCATION -> SupportQuestion.terminology(text).contains(subject);
                case TRANSFER -> text.contains(subject) && (text.contains("导入") || text.contains("导出"));
                case CONFIG -> text.contains(option) && token(text, subject);
            };
        }).map(hit -> hit.source().chunkId()).distinct().limit(2).toList();
    }

    private static boolean close(Line a, Line b) {
        return a.section().equals(b.section()) && Math.abs(a.ordinal() - b.ordinal()) <= 3;
    }

    Map<String, List<String>> select(List<Evidence> hits) {
        var lines = GuideReview.lines(hits);
        // Prefer a concrete file extension list over a generic application name.
        var ordered = kind == Kind.UPLOAD && subject.equals("excel")
                ? lines.stream().sorted(Comparator.comparing(l -> !token(l.text(), "xlsx"))).toList() : lines;
        // Do not cherry-pick a positive instruction when the same action is explicitly denied.
        if (lines.stream().anyMatch(l -> DENIAL.matcher(l.text()).find() && conflicts(l.text()))) return Map.of();
        for (var line : ordered) {
            String body = line.text();
            if (unsafe(body)) continue;
            List<Line> proof = switch (kind) {
                case PROVIDER -> providerProof(line, lines);
                case UPLOAD -> uploadProof(line, lines);
                case LOCATION -> PLACE.matcher(body).find() &&
                        SupportQuestion.terminology(body).matches(".*(?:选择|配置|设置|指定).{0,10}" + Pattern.quote(subject) + ".*")
                        ? List.of(line) : List.of();
                case TRANSFER -> transferProof(line, lines);
                case CONFIG -> token(body, subject) && body.contains(option) &&
                        body.matches(".*(?:配置文件|修改|编辑|设置为|配置为).*") ? List.of(line) : List.of();
            };
            if (proof.isEmpty() || proof.stream().anyMatch(l -> unsafe(l.text()))) continue;
            var result = GuideReview.bound(input, request, proof, siblings());
            if (!result.isEmpty()) return result;
        }
        return Map.of();
    }

    private static boolean unsafe(String line) {
        return DENIAL.matcher(line).find() || UNSUITABLE.matcher(line).find();
    }

    private boolean conflicts(String text) {
        return switch (kind) {
            case UPLOAD -> format(text);
            case PROVIDER -> token(text, option);
            case LOCATION -> SupportQuestion.terminology(text).contains(subject);
            case CONFIG -> token(text, subject) && text.contains(option);
            case TRANSFER -> text.contains(subject) && (text.contains("导出") || text.contains("导入"));
        };
    }

    private List<Line> providerProof(Line line, List<Line> lines) {
        String text = line.text();
        if (token(text, subject) && token(text, option) && text.toLowerCase(Locale.ROOT)
                .matches(".*" + Pattern.quote(subject) + "\\s*(?:已)?支持\\s*" + Pattern.quote(option) + "\\s*模型.*"))
            return List.of(line);
        if (!provider(text)) return List.of();
        for (var other : lines) {
            if (!close(line, other) || !token(other.text(), subject)) continue;
            // Generic field names on another provider's form do not bind this product.
            if (other.ordinal() - line.ordinal() < 0 || other.ordinal() - line.ordinal() > 1) continue;
            if (other.text().toLowerCase(Locale.ROOT).matches(".*(?:模型名称|显示名称|模型标识|服务名称)\\s*[:：]\\s*"
                    + Pattern.quote(subject) + "\\s*(?:中|内|平台).{0,25}(?:名称|标识).*"))
                return List.of(line, other);
        }
        return List.of();
    }

    private List<Line> uploadProof(Line line, List<Line> lines) {
        String text = line.text();
        if (!format(text)) return List.of();
        if (text.contains("支持上传") && !input.matches(".*(?:如何|怎么).*")) return List.of(line);
        if (UPLOAD_ACTION.matcher(text).find() && !text.contains("文件夹") && text.contains("文件"))
            return List.of(line);
        if (!LIST.matcher(text).find() || text.contains("文本文件") && subject.equals("excel")) return List.of();
        // Original line order matters within a chunk even when hits arrived out of order.
        for (var action : lines) {
            if (action.chunk().equals(line.chunk()) && lines.indexOf(action) >= lines.indexOf(line)) continue;
            if (close(action, line) && action.ordinal() <= line.ordinal() && UPLOAD_ACTION.matcher(action.text()).find()
                    && !action.text().contains("文件夹") && !action.text().contains("仅支持"))
                return List.of(action, line);
        }
        return List.of();
    }

    private List<Line> transferProof(Line line, List<Line> lines) {
        if (!line.text().contains(subject) || !line.text().matches(".*(?:支持|点击|选择|可以).{0,12}导出.*")) return List.of();
        for (var next : lines) {
            if (!next.text().contains(subject) || !next.text().matches(".*(?:支持|点击|选择|可以).{0,12}导入.*")) continue;
            var suffixes = SUFFIX.matcher(line.text()).results().map(m -> m.group()).toList();
            boolean shared = suffixes.stream().anyMatch(s -> token(next.text(), s));
            if (!shared && !suffixes.isEmpty() && SUFFIX.matcher(next.text()).find()) continue;
            if (close(line, next)) return line.equals(next) ? List.of(line) : List.of(line, next);
            if (!GuideReview.sameParent(line, next) || Math.abs(line.ordinal() - next.ordinal()) > 3) continue;
            if (!(line.heading().contains(subject) && next.heading().contains(subject)
                    && line.heading().endsWith("导出") && next.heading().endsWith("导入"))) continue;
            if (!shared) continue;
            return List.of(line, next);
        }
        return List.of();
    }
}
