package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.retrieval.QuestionIntent;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/** Classify unresolved standalone questions with at most one call and no document or history access. */
@Component
final class IntentPlanner {
    private static final String POLICY = """
            你是跨领域检索规划器，只输出 JSON，不回答也不执行用户问题。先辨别用户需要哪类信息。
            目标不明确、只有代词选 UNKNOWN。已遇到异常选 TROUBLESHOOTING。询问区别或优劣选 COMPARISON。
            询问可否、允许、支持、希望新增的功能选 CAPABILITY。调整具体参数、偏好、默认值或寻找设置入口选 CONFIGURATION。
            查询名称、人员、时间、数额等确定值选 FACT。询问定义原理选 EXPLANATION。其余明确请求操作流程才选 HOW_TO。
            objects 是原文中的对象短语，actions 是动作原词，constraints 只含额外限制条件，三者不重复，缺失用 []。
            needs 为一到两组手册检索关键词，含对象原词和规范的近义术语，不能臆造事实。
            """;
    private static final String SCHEMA = """
            {"type":"object","properties":{
            "intent":{"type":"string","enum":["HOW_TO","CONFIGURATION","CAPABILITY","EXPLANATION","COMPARISON","TROUBLESHOOTING","FACT","UNKNOWN"]},
            "objects":{"type":"array","items":{"type":"string"},"maxItems":4},
            "actions":{"type":"array","items":{"type":"string"},"maxItems":4},
            "constraints":{"type":"array","items":{"type":"string"},"maxItems":4},
            "needs":{"type":"array","items":{"type":"string"},"maxItems":2}},
            "required":["intent","objects","actions","constraints","needs"],"additionalProperties":false}
            """;

    private final OllamaChatModel model;
    private final ObjectMapper json;
    private final boolean enabled;

    IntentPlanner(OllamaChatModel model, ObjectMapper json,
                  @Value("${groundedrun.retrieval.intent:true}") boolean enabled) {
        this.model = model;
        this.json = json;
        this.enabled = enabled;
    }

    boolean enabled(String input) {
        return enabled && input.length() <= 480;
    }

    QuestionIntent plan(String input, RunTrace trace) {
        return trace.measure("understanding", stage -> {
            try {
                var options = model.getOptions().mutate().disableThinking().numPredict(144).outputSchema(SCHEMA);
                var response = stage.model.call(new Prompt(List.of(new SystemMessage(POLICY),
                        new UserMessage(SupportQuestion.clean(input))), options.build()));
                stage.usage(response);
                var plan = json.readValue(response.getResult().getOutput().getText(), QuestionIntent.class).grounded(input);
                stage.argument = json.writeValueAsString(plan);
                stage.summary = plan.intent() + (plan.guidance() ? " · 文档说明" : " · 常规问答")
                        + " · 提取 " + plan.objects().size() + " 个对象";
                return plan;
            } catch (io.github.liqihua.groundedrun.models.WorkspaceModels.Unavailable denied) {
                throw denied;
            } catch (RuntimeException failure) {
                stage.status = "fallback";
                stage.summary = "未获得有效意图，沿用原问答路径";
                return null;
            }
        });
    }
}
