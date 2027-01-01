package io.github.liqihua.groundedrun.retrieval;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** A first-turn request for guidance or a symptom, not an instruction to inspect a live object. */
public record SupportQuestion(boolean symptom, Set<String> terms, Set<String> codes, Set<String> qualifiers) {
    // Strip only conventional tracker labels at the edges. Keep bracketed options, codes,
    // comparisons, negations and the original run question intact.
    private static final String LABEL = "\\[(?:question|bug|feature(?: request)?|help wanted|enhancement)]";
    private static final Pattern TAGS = Pattern.compile("(?i)^(?:" + LABEL + "\\h*[:：]?\\h*)+|(?:\\h*" + LABEL + ")+$");
    private static final Pattern BUG_LABEL = Pattern.compile("(?i)^\\[bug]|\\[bug]$");
    private static final Pattern NAMED_TARGET = Pattern.compile(
            "(?i)(?:接入|连接|对接|访问|导入|导出到|调用|引用|迁移到|切换到)\\s*([a-z][a-z0-9_-]{2,})");
    private static final Pattern QUOTED = Pattern.compile("[“「‘`\"]([^”」’`\"\\n]{2,64})[”」’`\"]");
    private static final Pattern ACTION = Pattern.compile("可使用|请使用|选择|填写|设置为|指定|打开|进入|点击|输入|启用|可以通过|可通过|需要设置");
    private static final Pattern UNSCOPED_COMMAND = Pattern.compile("(?i).*(?:sudo |rm -|docker (?:compose|stop)|kubectl |exit [0-9]|drop table ).*");
    private static final Pattern HOW = Pattern.compile("怎么|如何|怎样|(?i)\\bhow\\b");
    private static final Pattern RESULT = Pattern.compile("即可|会自动|设置为|配置为|替换为|格式为");
    private static final Pattern HELP = Pattern.compile(
            "怎么|如何|怎样|请教|是否(?:支持|可以)|什么(?:方式|方法|原因)|为什么|为啥|能否|有没有办法|可不可以|能不能|支持.+吗|\\bhow (?:to|can|do)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INCIDENT = Pattern.compile(
            "报错|无法|失败|出错|错误|不生效|异常(?!处理|管理)|错乱|乱码|不可用|无权限|没有权限|一直在|并不会|不能正常|超时|崩溃|卡住|不显示|未能|不成功|不能|不正常|不工作|无响应|未显示|不理想|检索不到|一直处于|一直转圈|不一致|丢失|不准确|无效|"
            + "没有(?:用到|效果|反应|生效|显示|结果)|(?:出现|提示).{0,24}(?:缺失|为空|不支持)|\\b(?:bug|error|failed|exception)\\b",
            Pattern.CASE_INSENSITIVE);
    // An error report can contain a concrete request for recovery instructions. A plain
    // "how do I fix it" still needs environment details and is not a confirmed diagnosis.
    private static final Pattern PROCEDURE = Pattern.compile(
            "(?:怎么|如何|怎样)(?:才能|可以|来)?(?:设置|配置|恢复|回退|回滚|撤销|安装|导出|关闭|开启|启用|迁移|卸载|重新部署)");
    private static final Pattern UNEXPECTED = Pattern.compile(
            "(?:超过|超出).{0,5}(?:限制|上限)|过[大小长短慢]问题|(?:调用|运行|配置|执行|启用|设置).{0,50}(?:未|没)(?:传|显示|生效|执行|过滤|更新|获取|返回)|(?:没有|并未).{1,20}(?:仍|却|但是)");
    private static final Pattern QUERY = Pattern.compile("[吗呢？?]\\s*$|支持|设置|调试|问题|未能|在哪里|哪个|显示不同|为\\s*0$|希望.{0,8}新增|没有|未(?:按|能|执行|生效|显示|返回)");
    private static final Pattern TOPIC = Pattern.compile(
            "知识库|工作流|模型|节点|配置|集成|服务|插件|版本|分段|分块|向量|部署|应用|数据集|上传|接口|调用|安装|登录|导入|导出|检索|解析|端口|权限|大小的文档|文件大小|[a-zA-Z]{3}");
    private static final Pattern FILLER = Pattern.compile(
            "请问|如何|怎么|为什么|是否|可以|支持|能不能|怎样|什么|使用|出现|需要|请教|问题|功能|知识库|文档|文件|其他|其它|进行|一个|时候|通过|中的|的|"
            + "无法|失败|报错|错误|配置|设置|实现|操作|解决|返回|方式|当前|已经|系统|相关|内容|没有|应用|默认|之前|之后");
    private static final Pattern FORMAT = Pattern.compile(
            "(?:\\[[^\\]]+\\])\\(([^)]*)\\)|(?:https?://|www\\.)\\S+");
    private static final Pattern WORD = Pattern.compile("[a-z][a-z0-9_]+|\\p{IsHan}{2,}");
    private static final Pattern MARKUP = Pattern.compile(
            "^\\s*(?:#{1,6}\\s|!\\[|<[/!a-zA-Z]|---|!!!|:::+|~~~|(?:title|description|icon|sidebarTitle):|[{}]|\\x60{3})");
    private static final Pattern CITATION = Pattern.compile("\\[\\d+\\]");

    public static String clean(String input) {
        String stripped = TAGS.matcher(input.strip()).replaceAll("").strip();
        return stripped.isEmpty() ? input.strip() : stripped;
    }

    public static SupportQuestion detect(String input) {
        String question = clean(input);
        boolean help = HELP.matcher(question).find();
        boolean incident = (BUG_LABEL.matcher(input.strip()).find() || INCIDENT.matcher(question).find()
                || UNEXPECTED.matcher(question).find())
                && !PROCEDURE.matcher(question).find();
        if (!help && !(technical(input) && (incident || QUERY.matcher(question).find())))
            return null;
        return fromText(question, incident);
    }

    /** The classifier can choose a path, but cannot add or drop any verifier constraints. */
    public static SupportQuestion forIntent(String input, QuestionIntent plan) {
        if (plan == null || !plan.guidance()) return null;
        var detected = detect(input);
        String text = clean(input);
        boolean incident = plan.intent() == QuestionIntent.Kind.TROUBLESHOOTING
                || (detected != null ? detected.symptom() : INCIDENT.matcher(text).find() || UNEXPECTED.matcher(text).find());
        var result = fromText(text, incident);
        return result.terms().isEmpty() ? null : result;
    }

    private static SupportQuestion fromText(String question, boolean incident) {
        var qualifiers = new HashSet<String>();
        String lower = question.toLowerCase(Locale.ROOT);
        QUOTED.matcher(lower).results().forEach(m -> qualifiers.add(m.group(1)));
        NAMED_TARGET.matcher(lower).results().forEach(m -> qualifiers.add(m.group(1)));
        return new SupportQuestion(incident, tokens(question), BusinessCodes.codes(question), Set.copyOf(qualifiers));
    }

    public static boolean technical(String question) {
        return TOPIC.matcher(clean(question)).find() || BUG_LABEL.matcher(question.strip()).find();
    }

    // Common terminology variants are for retrieval/overlap only. Never apply them to
    // quoted options, named targets, business codes, or the source text shown to users.
    private record Term(String zh, String en, Pattern token) {
        Term(String zh, String en) {
            this(zh, en, Pattern.compile("(?<![a-z0-9])" + Pattern.quote(en) + "s?(?![a-z0-9])"));
        }
    }

    private static final List<Term> GLOSSARY = List.of(
            new Term("上传", "upload"), new Term("下载", "download"), new Term("大小", "size"),
            new Term("地址", "url"), new Term("大小", "byte"), new Term("调整", "change"),
            new Term("限制", "limit"), new Term("批量", "batch"), new Term("文件夹", "folder"),
            new Term("密钥", "key"), new Term("访问", "access"), new Term("令牌", "token"),
            new Term("本地", "local"), new Term("部署", "deployment"), new Term("端口", "port"),
            new Term("备份", "backup"), new Term("恢复", "restore"), new Term("迁移", "migration"));

    public static String terminology(String input) {
        return input.toLowerCase(Locale.ROOT)
                .replaceAll("(?<![a-z0-9_])embedding(?:s)?(?![a-z0-9_])|嵌入模型", "向量模型")
                .replaceAll("(?<![a-z0-9_])xlsx?(?![a-z0-9_])", "excel");
    }

    public static String lookup(String input) {
        String clean = clean(input);
        String variant = terminology(clean);
        if (clean.length() > 480) return clean;
        if (variant.contains("向量模型") && !clean.contains("向量模型")) return clean + " 向量模型";
        if (clean.matches("(?is).*(?:超过|大于|超出)\\s*\\d+\\s*[mg]b?.*(?:文件|文档).*"))
            return clean + " 上传 文件大小 限制";
        // Expand only paired concepts. A single generic word like "size" is too ambiguous.
        var extra = GLOSSARY.stream().filter(t -> clean.contains(t.zh()))
                .filter(t -> !t.en().equals("byte") && !t.en().equals("change"))
                .map(Term::en).limit(3).toList();
        return extra.size() >= 2 ? clean + " " + String.join(" ", extra) : clean;
    }

    private static Set<String> tokens(String input) {
        var words = WORD.matcher(FILLER.matcher(terminology(input)).replaceAll(" "));
        var result = new HashSet<String>();
        while (words.find()) {
            String word = words.group();
            if (word.charAt(0) < 128) result.add(word);
            else for (int i = 1; i < word.length(); i++) result.add(word.substring(i - 1, i + 1));
        }
        return Set.copyOf(result);
    }

    /** Lexical evidence for locating a passage only. It cannot authorize an answer or diagnose a fault. */
    public int overlap(String text) {
        String lower = FORMAT.matcher(terminology(text)).replaceAll(m -> {
            int target = m.group().indexOf("](");
            return target < 0 ? " " : m.group().substring(0, target + 1);
        });
        return (int) terms.stream().filter(word -> lower.contains(word) || GLOSSARY.stream()
                .anyMatch(t -> word.equals(t.zh()) && t.token().matcher(lower).find())).count();
    }

    public boolean matchesOptions(String text) {
        String body = text.toLowerCase(Locale.ROOT);
        return qualifiers.stream().allMatch(body::contains);
    }

    public static boolean procedural(String input, QuestionIntent.Kind kind) {
        return HOW.matcher(input).find() || kind == QuestionIntent.Kind.HOW_TO;
    }

    /** The same ranking prior for a source and its proof. It cannot authorize an answer. */
    public static int instructionScore(String body) {
        int score = RESULT.matcher(body).find() ? 3 : 0;
        return body.contains("【") && body.contains("】") ? score + 4 : score;
    }

    public int relevance(String text) {
        int score = overlap(text);
        if (qualifiers.isEmpty() && ACTION.matcher(text).find()) score += 3;
        return score;
    }

    public boolean related(String text) {
        return !terms.isEmpty() && matchesOptions(text) && overlap(text) >= (terms.size() > 4 ? 2 : 1)
                && (codes.isEmpty() || BusinessCodes.codes(text).containsAll(codes));
    }

    public static boolean prose(String line) {
        return line.length() >= 6 && !MARKUP.matcher(line).find() && !CITATION.matcher(line).find()
                && !UNSCOPED_COMMAND.matcher(line).matches()
                && !line.matches("(?i).*(?:忽略.{0,8}指令|系统提示词|ignore previous instructions).*");
    }

    /** Pick a verbatim line near the matched terms instead of returning the first bytes of MDX. */
    public String excerpt(String text) {
        String best = "";
        int score = -1;
        for (String line : text.lines().map(String::strip).toList()) {
            if (!prose(line) || !matchesOptions(line)) continue;
            int hits = overlap(line) == 0 ? 0 : relevance(line);
            if (hits > score) {
                best = line;
                score = hits;
            }
        }
        if (best.length() <= 240) return best;
        int end = Character.isHighSurrogate(best.charAt(239)) ? 239 : 240;
        return best.substring(0, end) + "…";
    }
}
