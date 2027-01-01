package io.github.liqihua.groundedrun.retrieval;

import org.junit.jupiter.api.Test;
import java.util.List;
import static io.github.liqihua.groundedrun.retrieval.QuestionIntent.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class QuestionIntentTest {
    @Test
    void onlySearchTermsCanIntroduceVocabulary() {
        String input = "能在异地预约货位吗";
        var plan = new QuestionIntent(CAPABILITY, List.of("货位", "车位"), List.of("预约", "付款"),
                List.of("异地", "收费"), List.of("异地预约货位 仓储", "预约货位 123")).grounded(input);
        assertEquals(List.of("货位"), plan.objects());
        assertEquals(List.of("预约"), plan.actions());
        assertEquals(List.of("异地"), plan.constraints());
        assertEquals(List.of("异地预约货位 仓储"), plan.needs());
        var request = SupportQuestion.forIntent(input, plan);
        assertFalse(request.symptom());
        assertEquals(0, request.overlap("仓储"));
        assertTrue(request.overlap("货位") > 0);
    }

    @Test
    void unsupportedObjectAndUnclearQuestionCannotChangeRouting() {
        var plan = new QuestionIntent(HOW_TO, List.of("仓单"), List.of(), List.of(), List.of("仓单签发"));
        assertNull(SupportQuestion.forIntent("这个怎么办", plan.grounded("这个怎么办")));
        assertTrue(plan.grounded("这个怎么办").needs().isEmpty());
        assertThrows(IllegalArgumentException.class, () ->
                new QuestionIntent(FACT, null, List.of(), List.of(), List.of()).grounded("x"));
    }

    @Test
    void preserveQuotedConstraintsAndIncidentEvenIfClassifierMissesThem() {
        String input = "无法提交「待审」工单";
        var plan = new QuestionIntent(HOW_TO, List.of("工单"), List.of(), List.of(), List.of()).grounded(input);
        var request = SupportQuestion.forIntent(input, plan);
        assertTrue(request.symptom());
        assertFalse(request.matchesOptions("提交工单"));
    }
}
