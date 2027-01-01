package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.retrieval.SupportQuestion;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** A related topic is insufficient when the user asks for a particular property or action. */
final class GuideIntent {
    private record Requirement(Pattern ask, Pattern answer) {
        Requirement(String ask, String answer) {
            this(Pattern.compile(ask, Pattern.CASE_INSENSITIVE), Pattern.compile(answer, Pattern.CASE_INSENSITIVE));
        }
    }

    private static final List<Requirement> REQUIRED = List.of(
            new Requirement("为什么|为何|原因", "因为|由于|导致|原因|为了|因此|取决于|because|caused by"),
            new Requirement("默认", "默认|default"),
            new Requirement("登录", "登录|登陆|sign in|login"),
            new Requirement("注册", "注册|sign up|register"),
            new Requirement("更换|切换|变更", "更换|切换|变更|修改|替换|change|switch"),
            new Requirement("在哪里|在哪儿|哪里设置", "页面|面板|菜单|控制台|设置中|点击|创建|进入"),
            new Requirement("兼容", "兼容|支持|compatible"),
            new Requirement("怎么|如何|怎样", "选择|填写|输入|启用|点击|设置为|配置为|添加|指定|必须|应当|通过|调用|使用|执行|打开|创建|进入|切换|替换|可配置|可在|修改|格式为|\\b(?:set|configure|select|use|enable)\\b"),
            new Requirement("(?:如何|怎么|怎样)(?:才能|可以)?添加", "添加|新增|创建|\\badd\\b"),
            new Requirement("(?:如何|怎么|怎样)获取", "获取|生成|申请|复制|颁发|obtain|generate"),
            new Requirement("请求地址|接口地址", "地址|url|endpoint"),
            new Requirement("如何导出|怎么导出", "导出|export"),
            new Requirement("如何导入|怎么导入", "导入|import"));

    private static final Pattern COMPLEX = Pattern.compile(
            "如果|只有|除非|前提|不|未|没有|失败|为什么|为何|默认|或者|分别|同时|以及|[“「‘\"]");
    private static final Pattern ACTION = Pattern.compile(
            "(?:如何|怎么|怎样)(添加|创建|启用|关闭|开启|删除|下载|导出|导入)(?:其他|其它|新的?)?([\\p{IsHan}]{2,8})?[？?。]?$");
    private static final Pattern FORMAT = Pattern.compile("(?i)格式为|格式如下|替换为|设置为|配置为|\\bset\\b.{1,80}\\b(?:to|in)\\b");
    private static final Pattern TARGET = Pattern.compile("(?i)(?<![a-z0-9_])([a-z][a-z0-9_-]{2,})(?![a-z0-9_])");
    private static final Pattern OBJECT = Pattern.compile("知识库|文档|账号|用户|模型|应用|工作流|报表|数据集|项目|文件夹");
    private static final Pattern PLACE = Pattern.compile("点击|选择|打开|进入|填写|输入|指定");
    private static final Pattern CAPTION = Pattern.compile("图示|如下图|示意图|截图|详见下图");

    static boolean addresses(String asked, String text) {
        if (CAPTION.matcher(text).find() && !text.contains("\n")) return false;
        for (var requirement : REQUIRED) {
            if (requirement.ask().matcher(asked).find() && !requirement.answer().matcher(text).find()) return false;
        }
        return true;
    }

    // Prefer an unambiguous literal instruction to a model's choice between neighbouring snippets.
    // This path still goes through version, number, option, subject and quote checks.
    static Map<String, List<String>> instruction(String input, SupportQuestion request, List<GuideReview.Line> lines) {
        if (COMPLEX.matcher(input).find() || request.symptom() || !request.qualifiers().isEmpty()) return Map.of();
        var action = ACTION.matcher(input);
        boolean procedural = action.find();
        boolean format = input.matches("(?is).*(?:兼容|格式|地址|参数|上限|限制).*");
        if (!procedural && !format) return Map.of();
        var matches = lines.stream().filter(line -> {
            String text = line.text();
            if (!addresses(input, text) || !GuideReview.covers(input, text, request)) return false;
            if (procedural && text.contains(action.group(1)) && PLACE.matcher(text).find()) {
                String subject = action.group(2);
                return subject == null ? OBJECT.matcher(input).results().anyMatch(m -> text.contains(m.group()))
                        : text.contains(subject) && request.overlap(text) >= 2;
            }
            if (!format || !FORMAT.matcher(text).find() || request.overlap(text) < 2) return false;
            if (input.contains("兼容") && !text.contains("兼容")) return false;
            if (input.contains("地址") && !text.matches("(?is).*\\b(?:url|https?|endpoint)\\b.*")) return false;
            return TARGET.matcher(input).results().anyMatch(t -> text.toLowerCase(Locale.ROOT)
                    .contains(t.group().toLowerCase(Locale.ROOT))) || request.overlap(text) >= 3;
        }).toList();
        if (matches.size() != 1) return Map.of();
        var line = matches.getFirst();
        return Map.of(line.chunk(), List.of(line.text()));
    }

    private GuideIntent() {}
}
