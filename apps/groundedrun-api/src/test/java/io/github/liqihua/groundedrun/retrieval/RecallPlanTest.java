package io.github.liqihua.groundedrun.retrieval;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecallPlanTest {
    private static final List<RetrievalTerms.Entry> TERMS = List.of(
            new RetrievalTerms.Entry(null, "差旅", "出差", "synonym"),
            new RetrievalTerms.Entry(null, "差旅", "交通补贴", "related"));

    @Test
    void synonymsGoBothWaysButRelatedWordsOnlyExpandForward() {
        var queries = RecallPlan.expand("差旅如何报销", TERMS);
        assertEquals(List.of("synonym", "related"), queries.stream().map(RecallPlan.Query::kind).toList());
        assertEquals("出差", queries.getFirst().text());
        assertEquals("差旅如何报销 交通补贴", queries.getLast().text());
        assertEquals("差旅", RecallPlan.expand("出差报销", TERMS).getFirst().text());
        assertTrue(RecallPlan.expand("交通补贴", TERMS).isEmpty());
        assertTrue(RecallPlan.expand("差旅报销", List.of()).isEmpty());
        assertEquals(2, RecallPlan.expand("差旅系统如何迁移部署？", TERMS).size());
    }

    @Test
    void preserveExplicitOptionsCodesVersionsAndExclusions() {
        for (var q : List.of("差旅编号 AX-410", "差旅系统V3", "差旅系统3.1", "差旅“外出”", "差旅不包括住宿")) {
            assertTrue(RecallPlan.expand(q, TERMS).isEmpty(), q);
        }
        assertEquals(List.of("concept", "english"), RecallPlan.expand("部署能不能迁移？", TERMS)
                .stream().map(RecallPlan.Query::kind).toList());
        assertTrue(RecallPlan.expand("如何休假", TERMS).isEmpty());
    }

    private static SearchResult.Match hit(String id, int rank) {
        return new SearchResult.Match(Document.builder().id(id).text("正文").score(0.1).build(),
                new SearchResult.Ranking(rank, SearchResult.Mode.HYBRID, rank, 0.7, null, null, 0.1, rank, null));
    }

    @Test
    void fusionKeepsSingleSearchStableAndCountsEachQueryOnce() {
        var primary = new SearchResult.Route("primary", "差旅", 2, 0);
        var extra = new SearchResult.Route("related", "差旅 交通补贴", 2, 0);
        var hits = List.of(hit("a", 1), hit("b", 2));
        assertEquals(hits, RouteFusion.merge(List.of(primary), List.of(hits)).matches());
        var result = RouteFusion.merge(List.of(primary, extra), List.of(hits, List.of(hit("c", 1), hit("b", 2))));
        assertEquals(List.of("b", "a", "c"), result.matches().stream().map(m -> m.document().getId()).toList());
        assertEquals(1.55 / 12, result.matches().getFirst().ranking().score(), 1e-6);
        assertEquals(2, result.origins().get("b").size());
        assertEquals("related", result.origins().get("c").getFirst().route());
    }
}
