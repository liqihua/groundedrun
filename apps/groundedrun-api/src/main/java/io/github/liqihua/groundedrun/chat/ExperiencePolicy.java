package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.experience.ExperienceRecall.Hit;
import io.github.liqihua.groundedrun.retrieval.BusinessCodes;

import java.util.regex.Pattern;

/** Decide before a hint is registered or exposed to the rewrite model. */
final class ExperiencePolicy {
    private static final Pattern BOOKING = Pattern.compile("预订|预定|审批|批准|订房|订酒店");
    private static final Pattern PAYMENT = Pattern.compile("报销|报多少|上限|费用|多少钱|限额|标准|补助");

    private ExperiencePolicy() {}

    static String skipReason(String input, FollowUp focus, boolean manualRewrite) {
        if (manualRewrite) return null;
        if (focus != null && focus.structured()) return "已按本轮意图补全检索条件";
        if (!BusinessCodes.codes(input).isEmpty()) return "已提供明确的业务编号";
        return null;
    }

    static boolean applicable(String input, Hit hit) {
        if (!"rewrite".equals(hit.category()) && !"retrieval".equals(hit.category())) return false;
        String hint = hit.guidance();
        if (!BusinessCodes.codes(input).containsAll(BusinessCodes.codes(hint))) return false;
        var requested = FollowUp.Expense.parse(input);
        var suggested = FollowUp.Expense.parse(hint);
        if (!suggested.isEmpty() && !requested.containsAll(suggested)) return false;
        // A hotel reservation workflow and an expense limit often have very similar embeddings.
        if (BOOKING.matcher(input).find()) {
            return BOOKING.matcher(hint).find() || !PAYMENT.matcher(hint).find();
        }
        return !BOOKING.matcher(hint).find() || (!PAYMENT.matcher(input).find() && requested.isEmpty());
    }
}
