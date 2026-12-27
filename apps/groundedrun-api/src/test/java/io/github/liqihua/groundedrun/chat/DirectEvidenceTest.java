package io.github.liqihua.groundedrun.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DirectEvidenceTest {
    @Test
    void channelLookupRequiresBothActionAndObjectButNotTheirOrder() {
        var route = DirectEvidence.forQuestion("出差时应通过什么平台预订酒店？", null);
        assertNotNull(route);
        String quote = "出差住酒店须经部门负责人批准，通过商旅平台预订。";
        assertTrue(route.matches("", quote));
        assertTrue(route.contains(quote, "通过商旅平台预订"));
        assertFalse(route.contains(quote, "部门负责人"));
        assertFalse(route.contains(quote, "平台"));
        assertFalse(route.contains(quote, "其他平台"));
        assertFalse(route.matches("出差住酒店", "出差机票通过商旅平台预订。"));
        assertFalse(route.matches("", "出差住酒店通过商旅平台登记。"));
        assertFalse(route.matches("", "出差住酒店通过指定平台预订。"));
        assertFalse(route.matches("商旅平台", "出差酒店提前两天预订。"));
    }

    @Test
    void preserveConditionsAndLeaveComplexQuestionsToNormalReview() {
        var route = DirectEvidence.forQuestion("在哪个系统申请临时工位？", null);
        assertNotNull(route);
        assertTrue(route.matches("", "临时工位提前一天在行政系统申请。"));
        assertFalse(route.matches("", "长期工位在行政系统申请。"));
        assertFalse(route.matches("", "临时工位在行政网站申请。"));
        assertTrue(route.eligible("", "临时工位请在 OA 申请。", false));
        assertFalse(route.eligible("", "临时工位在指定系统申请。", false));
        assertFalse(route.matches("", "临时工位在系统申请。"));
        assertFalse(route.eligible("", "长期工位请在 OA 申请。", false));
        assertNull(DirectEvidence.forQuestion("通过什么平台预订酒店和机票？", null));
        assertNull(DirectEvidence.forQuestion("是否通过指定平台预订酒店？", null));
    }
}
