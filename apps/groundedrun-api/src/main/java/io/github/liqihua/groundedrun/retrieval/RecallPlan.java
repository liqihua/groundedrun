package io.github.liqihua.groundedrun.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Alternative search vocabulary is never passed to the evidence verifier as a user requirement. */
final class RecallPlan {
    record Query(String kind, String text) {}
    private static final Pattern PROTECTED = Pattern.compile(
            "(?<!能)不(?:要|能|允许|包括|含|可|支持|得)|禁止|除外|排除|如果.{0,18}(?:未|没有)|[“「‘\"\\x60]|(?i:v?\\d+\\.\\d+|(?<![a-z0-9])v\\d+)");
    private static final Pattern FOREIGN = Pattern.compile("(?i)[a-z][a-z0-9_-]{2,}");
    private static final Pattern PROVIDER = Pattern.compile(
            "(?:请问|使用|接入|对接|连接|添加|^)([\\p{IsHan}]{2,8})\\s*(?i:api|sdk)");

    static boolean eligible(String input) {
        return input.length() <= 480 && BusinessCodes.codes(input).isEmpty() && !PROTECTED.matcher(input).find();
    }

    private static boolean contains(String text, String word) {
        return Pattern.compile("(?i)(?<![a-z0-9_])" + Pattern.quote(word) + "(?![a-z0-9_])").matcher(text).find();
    }

    static List<Query> expand(String input, List<RetrievalTerms.Entry> glossary) {
        if (!eligible(input)) return List.of();
        String q = SupportQuestion.clean(input);
        var result = new ArrayList<Query>();
        var synonyms = new LinkedHashSet<String>();
        var related = new LinkedHashSet<String>();
        for (var entry : glossary) {
            boolean direct = contains(q, entry.phrase());
            boolean reverse = entry.relation().equals("synonym") && contains(q, entry.target());
            if (direct == reverse) continue;
            String term = direct ? entry.target() : entry.phrase();
            (entry.relation().equals("synonym") ? synonyms : related).add(term);
        }
        if (!synonyms.isEmpty()) add(result, "synonym", String.join(" ", synonyms.stream().limit(4).toList()));
        if (!related.isEmpty()) add(result, "related", q + " " + String.join(" ", related.stream().limit(3).toList()));
        var request = SupportQuestion.detect(input);
        if (request == null || !SupportQuestion.technical(q)) return List.copyOf(result);
        String text = q.toLowerCase(Locale.ROOT);
        var concepts = new LinkedHashSet<String>();
        var english = new LinkedHashSet<String>();
        if (text.matches(".*(迁移|备份|还原|重新部署|换服务器|搬迁|数据恢复).*")) {
            concepts.add("迁移 备份 恢复 数据");
            english.add("backup restore migration host deployment");
        }
        if (text.matches(".*(导入|导出|上传|下载).*")) {
            String actions = (text.contains("导入") ? "导入 " : "") + (text.contains("导出") ? "导出 " : "")
                    + (text.contains("上传") ? "上传 " : "") + (text.contains("下载") ? "下载 " : "");
            if (text.contains("应用") || text.contains("智能体")) concepts.add("智能体 应用 文件 " + actions);
            if (text.contains("知识库") && !text.contains("文件夹")) concepts.add("知识库 点击 " + actions);
            if (text.matches(".*(excel|表格|xlsx?|csv).*")) concepts.add("表格 文档 XLS XLSX CSV 格式 " + actions);
            if (text.contains("文件夹")) english.add("folder batch upload");
        }
        if (text.matches(".*(embedding|向量模型|嵌入模型).*") && text.matches(".*(在哪|哪里|选择|设置|创建|配置).*"))
            concepts.add("知识库 创建 选择向量模型");
        if (text.contains("端口")) {
            concepts.add("安装配置 服务运行端口 修改");
            english.add("configure server port");
        }
        if (text.matches(".*(版面|布局|解析器|文档解析|切片|分块|切分).*")) {
            String names = String.join(" ", FOREIGN.matcher(text).results().map(m -> m.group()).limit(3).toList());
            if (text.matches(".*(版面|布局|解析器|文档解析).*")) {
                concepts.add(names + " 文档解析 版面分析");
                english.add(names + " document parser layout recognition");
            } else english.add(names + " document chunking method");
        }
        if (text.contains("模型") && text.contains("支持") && !text.contains("embedding")
                && !text.contains("向量") && !text.contains("嵌入")) {
            var names = FOREIGN.matcher(text).results().map(m -> m.group()).toList();
            if (!names.isEmpty()) concepts.add(names.getLast() + " 模型供应商");
        }
        var provider = PROVIDER.matcher(q);
        if (text.matches(".*(接入|集成|对接).*") && provider.find())
            concepts.add(provider.group(1).replaceFirst("^请问", "") + " 选择 供应商 添加 API");
        if (text.contains("api") && text.matches(".*(密钥|key).*")) english.add("API key authentication access token");
        if (!concepts.isEmpty()) add(result, "concept", String.join(" ", concepts));
        if (!english.isEmpty()) add(result, "english", String.join(" ", english));
        return List.copyOf(result);
    }

    private static void add(List<Query> routes, String kind, String words) {
        String query = words.strip().replaceAll("\\s+", " ");
        if (routes.size() < 2 && !query.isEmpty() && query.length() <= 480
                && routes.stream().noneMatch(r -> query.equalsIgnoreCase(r.text()))) routes.add(new Query(kind, query));
    }

    private RecallPlan() {}
}
