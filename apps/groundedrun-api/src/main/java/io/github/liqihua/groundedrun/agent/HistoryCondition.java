package io.github.liqihua.groundedrun.agent;

import java.util.regex.Pattern;

/** A guard on the most recent version. A pending or missing state is never a negative answer. */
enum HistoryCondition {
    PARSE_READY("解析成功", "ready"), PARSE_FAILED("解析失败", "failed"),
    INDEX_READY("索引就绪", "ready"), INDEX_FAILED("索引失败", "failed");

    enum Decision { MATCH, SKIP, UNKNOWN }

    final String label;
    private final String expected;

    HistoryCondition(String label, String expected) {
        this.label = label;
        this.expected = expected;
    }

    Decision evaluate(KnowledgeTools.Status status) {
        if (status == null) return Decision.UNKNOWN;
        String state = this == PARSE_READY || this == PARSE_FAILED ? status.parseState() : status.indexState();
        if (!"ready".equals(state) && !"failed".equals(state)) return Decision.UNKNOWN;
        return expected.equals(state) ? Decision.MATCH : Decision.SKIP;
    }

    private static final Pattern NEGATIVE = Pattern.compile("(?:没(?:有)?|未|不)(?:解析|索引)?成功|失败|出错|异常|未通过");
    private static final Pattern POSITIVE = Pattern.compile("成功|正常|已?就绪|通过");
    private static final Pattern SIGNAL = Pattern.compile(
            "如果|假如|要是|若|只有|一旦|仅当|否则|才(?:查|看|列|翻|继续)|的话|(?:成功|失败|就绪)(?:后|时|了)?[，,\\s]*(?:就|再|才|继续|查看|查询)");
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "或者|并且|且|除非|不(?:是|失败|正常|通过)|没(?:有)?失败|未失败|未就绪|没有?通过|取决于|视情况|决定是否|不要|不用|无需|不必|别查|不查");

    static boolean requested(String signals) {
        return SIGNAL.matcher(signals).find();
    }

    /** Only one predicate controlling a history read is supported. Reject compound or inverted branches. */
    static HistoryCondition parse(String beforeHistory) {
        if (UNSUPPORTED.matcher(beforeHistory).find() || beforeHistory.contains("否则")) return null;
        boolean parse = beforeHistory.contains("解析");
        if (parse == beforeHistory.contains("索引")) return null;
        int field = beforeHistory.indexOf(parse ? "解析" : "索引");
        String clause = beforeHistory.substring(Math.max(0, field - 2));
        var negative = NEGATIVE.matcher(clause);
        boolean failed = negative.find();
        if (failed && negative.find()) return null;
        var positive = POSITIVE.matcher(negative.replaceAll(" "));
        boolean ready = positive.find();
        if (failed == ready || ready && positive.find()) return null;
        if (parse) return failed ? PARSE_FAILED : PARSE_READY;
        return failed ? INDEX_FAILED : INDEX_READY;
    }
}
