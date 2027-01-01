package io.github.liqihua.groundedrun.retrieval;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class EvidencePlanTest {
    private static final String QUESTION = "异地发运怎么预约货位和签收货单";
    private static final SupportQuestion REQUEST =
            new SupportQuestion(false, Set.of("货位", "货单"), Set.of(), Set.of());

    private static EvidencePlan compound() {
        var intent = new QuestionIntent(QuestionIntent.Kind.HOW_TO, List.of("货位", "货单"),
                List.of("预约", "签收"), List.of("异地"), List.of("预约货位", "签收货单")).grounded(QUESTION);
        return EvidencePlan.create(QUESTION, REQUEST, intent);
    }

    private static SearchResult.Match hit(int rank, String body) {
        var doc = Document.builder().id("id" + rank).text(body).metadata("heading", "异地 / 预约货位").build();
        return new SearchResult.Match(doc, new SearchResult.Ranking(rank, SearchResult.Mode.HYBRID, rank,
                0.7, null, null, 0.02, rank, null));
    }

    @Test
    void prioritizesComplementaryBodyOverDecorationsAndDuplicates() {
        var match = hit(1, "预约货位时登记车号");
        var ordered = compound().order(List.of(match, hit(2, match.document().getText()),
                hit(3, "# 货单签收"), hit(4, "![签收货单](image.png)"), hit(5, "异地发运后请签收货单")));
        var first = ordered.matches().subList(0, 2);
        assertEquals(Set.of("id1", "id5"), Set.of(first.get(0).document().getId(), first.get(1).document().getId()));
        assertEquals(5, ordered.selection().covered());
        assertEquals(5, ordered.matches().stream().map(m -> m.document().getId()).distinct().count());
        for (int i = 0; i < ordered.matches().size(); i++) {
            var m = ordered.matches().get(i);
            assertEquals(i + 1, m.ranking().rank());
            assertEquals("id" + m.ranking().rrfRank(), m.document().getId());
        }
    }

    @Test
    void boundedLanesKeepOriginalConstraintsAndRespectGlossaryAndProtectedQueries() {
        var plan = compound();
        var routes = plan.expand(QUESTION, List.of());
        assertEquals(List.of("need", "focus"), routes.stream().map(RecallPlan.Query::kind).toList());
        assertTrue(routes.stream().allMatch(r -> r.text().contains("异地")));
        var synonym = new RecallPlan.Query("synonym", "货物");
        assertEquals(List.of(synonym, routes.getFirst()), plan.expand(QUESTION, List.of(synonym)));
        for (String q : List.of("不包括货位", "货位 V2.1", "如何签收“货单”"))
            assertTrue(EvidencePlan.create(q, REQUEST, null).expand(q, List.of()).isEmpty());
        assertNull(EvidencePlan.create("a", null, null));
        assertNull(EvidencePlan.create("a", new SupportQuestion(true, Set.of("a"), Set.of(), Set.of()), null));
        assertNull(EvidencePlan.create("a", new SupportQuestion(false, Set.of("a"), Set.of("ax-711"), Set.of()), null));
    }

    private static SearchResult.Match versioned(int rank, String body, String version) {
        var m = hit(rank, body);
        return new SearchResult.Match(m.document().mutate().metadata("versionId", version).build(), m.ranking());
    }

    @Test
    void doesNotCombineTwoPartialMatchesAcrossVersions() {
        var plan = EvidencePlan.create(QUESTION, REQUEST, null);
        var first = versioned(1, "请登记货位", "a");
        var other = versioned(2, "打印货单", "b");
        assertTrue(plan.order(List.of(first, other)).selection().reviewRanks().isEmpty());
        var same = versioned(2, "打印货单", "a");
        assertEquals(List.of(1, 2), plan.order(List.of(first, same)).selection().reviewRanks());
        assertTrue(plan.order(List.of(hit(1, "# 货位和货单"))).selection().reviewRanks().isEmpty());
    }

    @Test
    void variesBudgetAndDoesNotInventHits() {
        var simple = EvidencePlan.create(QUESTION, REQUEST, null);
        var many = IntStream.rangeClosed(1, 40).mapToObj(n -> hit(n, "货位和货单" + n)).toList();
        assertEquals(30, simple.limit());
        assertEquals(50, compound().limit());
        assertEquals(0, simple.order(List.of()).selection().window());
        assertEquals(5, simple.order(many).selection().window());
        assertEquals(8, compound().order(many).selection().window());
    }

    @Test
    void complementarySectionsCanQualifyTogetherButDifferentDocumentsCannot() {
        var first = versioned(1, "请登记货位", "v");
        var second = versioned(2, "请签收货单", "v");
        var doc = second.document().mutate().metadata("heading", "异地 / 货单签收").build();
        var plan = EvidencePlan.create(QUESTION, REQUEST, null);
        var secondSection = new SearchResult.Match(doc, second.ranking());
        var other = versioned(3, "请签收货单", "v").document().mutate().metadata("documentId", "other").build();
        var anotherDoc = new SearchResult.Match(other, second.ranking());
        assertEquals(List.of(1, 2), plan.order(List.of(first, secondSection)).selection().reviewRanks());
        assertTrue(plan.order(List.of(first, anotherDoc)).selection().reviewRanks().isEmpty());
    }

    @Test
    void concreteProcedureSurvivesCompetitionFromTopicOverviews() {
        var first = versioned(1, "货位和货单的一般说明。", "v1");
        var other = versioned(2, "货位和货单的常用术语。", "v2");
        var method = versioned(3, "选择货位，点击【签收】即可登记货单。", "v3");
        var result = EvidencePlan.create(QUESTION, REQUEST, null).order(List.of(first, other, method));
        assertEquals(List.of(1, 3), result.selection().reviewRanks());
        assertEquals(List.of("id1", "id2", "id3"),
                result.matches().stream().map(m -> m.document().getId()).toList());
    }
}
