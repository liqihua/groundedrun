package io.github.liqihua.groundedrun.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** Only literal, owner-supplied variables. The task stays in the user message. */
record AgentDefinition(String name, String provider, String model, List<String> tools,
                       String prompt, Map<String,String> variables,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<UUID> skills) {
    AgentDefinition {
        skills = skills == null ? List.of() : skills;
    }

    private static final Pattern SLOT = Pattern.compile("\\{\\{([a-zA-Z][a-zA-Z0-9_]{0,31})}}");

    private static boolean valid(String text, int length) {
        return text != null && !text.isBlank() && text.length() <= length && text.indexOf(0) < 0;
    }

    AgentDefinition checked() {
        if (!valid(name, 64) || !valid(provider, 48) || !valid(model, 120))
            throw new ResponseStatusException(BAD_REQUEST, "请填写名称并绑定工作空间模型");
        if (tools == null || tools.isEmpty() || tools.size() > 12
                || new HashSet<>(tools).size() != tools.size() || tools.stream().anyMatch(t ->
                AgentTool.named(t).isEmpty() && (t==null || !t.matches("mcp_[A-Za-z0-9_]{1,24}_[a-f0-9]{32}"))))
            throw new ResponseStatusException(BAD_REQUEST, "请选择 1 至 12 个可用工具，不可重复");
        if (skills.size() > 8 || skills.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(skills).size() != skills.size())
            throw new ResponseStatusException(BAD_REQUEST, "最多绑定 8 个技能版本，不可重复");
        render();
        return new AgentDefinition(name.strip(), provider, model, List.copyOf(tools), prompt, Map.copyOf(variables), List.copyOf(skills));
    }

    String render() {
        if (!valid(prompt, 4000) || variables == null || variables.size() > 12)
            throw new ResponseStatusException(BAD_REQUEST, "提示词限 1 至 4000 字符，最多 12 个变量");
        var slots = SLOT.matcher(prompt);
        var used = new HashSet<String>();
        var out = new StringBuilder();
        int cursor = 0;
        while (slots.find()) {
            literal(out, prompt.substring(cursor, slots.start()));
            var key = slots.group(1);
            String value = variables.get(key);
            if (!valid(value, 256)) throw new ResponseStatusException(BAD_REQUEST, "请为每个变量提供 1 至 256 字符的值");
            used.add(key);
            out.append(value);
            cursor = slots.end();
        }
        literal(out, prompt.substring(cursor));
        if (!used.equals(variables.keySet()) || out.length() > 6000)
            throw new ResponseStatusException(BAD_REQUEST, "存在未使用的变量，或渲染结果超过 6000 字符");
        return out.toString();
    }

    private static void literal(StringBuilder out, String text) {
        if (text.contains("{{") || text.contains("}}"))
            throw new ResponseStatusException(BAD_REQUEST, "变量使用 {{name}}，名称以英文字母开头，只含字母、数字或下划线");
        out.append(text);
    }
}
