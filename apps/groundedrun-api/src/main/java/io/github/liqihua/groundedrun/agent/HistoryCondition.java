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

    boolean parseField() {
        return this == PARSE_READY || this == PARSE_FAILED;
    }

    Decision evaluate(KnowledgeTools.Status status) {
        if (status == null) return Decision.UNKNOWN;
        String state = parseField() ? status.parseState() : status.indexState();
        if (!"ready".equals(state) && !"failed".equals(state)) return Decision.UNKNOWN;
        return expected.equals(state) ? Decision.MATCH : Decision.SKIP;
    }

    static final Pattern NEGATIVE = Pattern.compile("(?:没(?:有)?|未|不)(?:能)?(?:解析|索引)?成功|失败|出错|错误|有误|异常|未通过|未能通过");
    static final Pattern POSITIVE = Pattern.compile("成功|正常|已?就绪|通过");
    private static final Pattern SIGNAL = Pattern.compile(
            "(?:条件|要求)(?:成立|满足|不满足|达成)|(?:满足|符合)(?:条件|要求)|仅在|只在|一旦|某(?:一)?份|前提是"
            + "|(?:条件是|前提为|但要|假若|倘若|仅限于|只有在|如遇|遇到|方能|才许)"
            + "|(?:解析|索引).{0,12}(?:没过|过关|出错|报错|顺利|建好|完成|没问题|有问题|不通过|没通过)"
            + "(?=.{0,16}(?:就|便|时|后|再|才|则|只|的|查看|查询|列出|调出))"
            + "|(?:没(?:有)?|未|不)(?:解析|索引)(?:失败|出错|异常)|(?:通过|完成|成功)了?(?:解析|索引)(?:之)?(?:后|时|才|则|便|就)"
            + "|(?:如|当)(?!前)(?=.{0,40}(?:解析|索引|条件))|如果|假如|要是|若|假使|倘使|只有|仅当|否则|的话"
            + "|(?:解析|索引).{0,14}(?:都|均|任意一|至少一).{0,6}(?:成功|通过|正常|就绪|失败|异常)"
            // The field may be in a preceding question: “确认解析情况，如未成功再查历史”。
            + "|(?:如|若)(?:有|无|尚|其|未|没|不|发现|已|均|都|任|是|为|出|成|失|通|正|异|两|前者|后者)"
            + "|只要(?=[^，,。；;]{0,50}(?:成功|通过|失败|正常|异常|就绪|出错|错误))"
            + "|(?:逐(?:一|份|个)|筛(?:选|出))(?=.{0,120}(?:失败|异常|成功|正常|就绪|通过|出错))"
            + "|只对|仅对|哪(?:一)?份|方可|才能|满足后|仅限|至少一|任一份|任意一份|任何一份|一经|当且仅当|才会|才需要|才允许|才应|才可"
            + "|(?:只|仅)(?:查|看|列|给|调出|提取|展示|显示|返回|获取).{0,12}(?:失败|成功|正常|异常|就绪|通过|出错|错误)"
            + "|(?:成功|失败|就绪|正常|异常|出错|错误|通过|无误|完成)(?:了|之)?(?:时|后|才|则|便)"
            + "|才(?:查|看|列|翻|继续)|(?<!是否)(?:成功|失败|就绪|异常|正常|出错|错误|有误|通过)(?:了|时|后)?"
            + "(?:的|才|就|则|并且|且|或|再|但|[，,\\s]*(?:就|再|才|继续|查看|查询))");
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "或者|并且|且|除非|不(?:是|失败|正常|通过)|没(?:有)?失败|未失败|未就绪|没有?通过|取决于|视情况|决定是否|不要|不用|无需|不必|别查|不查");

    static boolean requested(String signals) {
        return SIGNAL.matcher(signals).find();
    }

    /** Parse a single atom after the planner has separated its target and operator. */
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
