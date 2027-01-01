package io.github.liqihua.groundedrun.retrieval;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** A first-turn request for guidance or a symptom, not an instruction to inspect a live object. */
public record SupportQuestion(boolean symptom, Set<String> terms, Set<String> codes, Set<String> qualifiers) {
    private static final Pattern NAMED_TARGET = Pattern.compile(
            "(?i)(?:接入|连接|对接|访问|导入|导出到|调用|引用|迁移到|切换到)\\s*([a-z][a-z0-9_-]{2,})");
    private static final Pattern QUOTED = Pattern.compile("[“「‘`\"]([^”」’`\"\\n]{2,64})[”」’`\"]");
    private static final Pattern ACTION = Pattern.compile("可使用|请使用|选择|填写|设置为|指定|打开|进入|点击|输入|启用|可以通过|可通过|需要设置");
    private static final Pattern UNSCOPED_COMMAND = Pattern.compile("(?i).*(?:sudo |rm -|docker (?:compose|stop)|kubectl |exit [0-9]|drop table ).*");
    private static final Pattern HELP = Pattern.compile(
            "怎么|如何|怎样|请教|是否(?:支持|可以)|什么(?:方式|方法|原因)|为什么|为啥|能否|有没有办法|可不可以|能不能|支持.+吗|\\bhow (?:to|can|do)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INCIDENT = Pattern.compile(
            "报错|无法|失败|出错|错误|不生效|异常(?!处理|管理)|错乱|乱码|不可用|无权限|没有权限|一直在|并不会|不能正常|超时|崩溃|卡住|不显示|未能|不成功|不能|不正常|不工作|不一致|丢失|不准确|无效|"
            + "没有(?:用到|效果|反应|生效|显示|结果)|(?:出现|提示).{0,24}(?:缺失|为空|不支持)|\\b(?:bug|error|failed|exception)\\b",
            Pattern.CASE_INSENSITIVE);
    // An error report can contain a concrete request for recovery instructions. A plain
    // "how do I fix it" still needs environment details and is not a confirmed diagnosis.
    private static final Pattern PROCEDURE = Pattern.compile(
            "(?:怎么|如何|怎样)(?:才能|可以|来)?(?:设置|配置|恢复|回退|回滚|撤销|安装|导出|关闭|开启|启用|迁移|卸载|重新部署)");
    private static final Pattern UNEXPECTED = Pattern.compile(
            "(?:超过|超出).{0,5}(?:限制|上限)|过[大小长短慢]问题|(?:调用|运行|配置|执行|启用|设置).{0,50}(?:未|没)(?:传|显示|生效|执行|过滤|更新|获取|返回)|(?:没有|并未).{1,20}(?:仍|却|但是)");
    private static final Pattern QUERY = Pattern.compile("[吗呢？?]\\s*$|支持|设置|调试|问题|未能|没有|未(?:按|能|执行|生效|显示|返回)");
    private static final Pattern TOPIC = Pattern.compile(
            "知识库|工作流|模型|节点|配置|集成|服务|插件|版本|分段|分块|向量|部署|应用|数据集|上传|接口|调用|安装|登录|导入|[a-zA-Z]{3}");
    private static final Pattern FILLER = Pattern.compile(
            "请问|如何|怎么|为什么|是否|可以|支持|能不能|怎样|什么|使用|出现|需要|请教|问题|功能|知识库|文档|文件|进行|一个|时候|通过|中的|的|"
            + "无法|失败|报错|错误|配置|设置|实现|操作|解决|返回|方式|当前|已经|系统|相关|内容|没有|应用|默认|之前|之后");
    private static final Pattern FORMAT = Pattern.compile(
            "(?:\\[[^\\]]+\\])\\(([^)]*)\\)|(?:https?://|www\\.)\\S+");
    private static final Pattern WORD = Pattern.compile("[a-z][a-z0-9_]+|\\p{IsHan}{2,}");
    private static final Pattern MARKUP = Pattern.compile(
            "^\\s*(?:#{1,6}\\s|!\\[|<[/!a-zA-Z]|---|(?:title|description|icon|sidebarTitle):|[{}]|\\x60{3})");
    private static final Pattern CITATION = Pattern.compile("\\[\\d+\\]");

    public static SupportQuestion detect(String question) {
        boolean help = HELP.matcher(question).find();
        boolean incident = (INCIDENT.matcher(question).find() || UNEXPECTED.matcher(question).find())
                && !PROCEDURE.matcher(question).find();
        if (!help && !(technical(question) && (incident || QUERY.matcher(question).find())))
            return null;
        var qualifiers = new HashSet<String>();
        String lower = question.toLowerCase(Locale.ROOT);
        QUOTED.matcher(lower).results().forEach(m -> qualifiers.add(m.group(1)));
        NAMED_TARGET.matcher(lower).results().forEach(m -> qualifiers.add(m.group(1)));
        return new SupportQuestion(incident, tokens(question), BusinessCodes.codes(question), Set.copyOf(qualifiers));
    }

    public static boolean technical(String question) {
        return TOPIC.matcher(question).find();
    }

    private static Set<String> tokens(String input) {
        var words = WORD.matcher(FILLER.matcher(input.toLowerCase(Locale.ROOT)).replaceAll(" "));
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
        String lower = FORMAT.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(m -> {
            int target = m.group().indexOf("](");
            return target < 0 ? " " : m.group().substring(0, target + 1);
        });
        return (int) terms.stream().filter(lower::contains).count();
    }

    public boolean matchesOptions(String text) {
        String body = text.toLowerCase(Locale.ROOT);
        return qualifiers.stream().allMatch(body::contains);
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
                && !line.matches("(?i).*(?:忽略.{0,8}指令|系统提示词|ignore previous instructions).*");
    }

    /** Pick a verbatim line near the matched terms instead of returning the first bytes of MDX. */
    public String excerpt(String text) {
        String best = "";
        int score = -1;
        for (String line : text.lines().map(String::strip).toList()) {
            if (!prose(line) || UNSCOPED_COMMAND.matcher(line).matches() || !matchesOptions(line)) continue;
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
