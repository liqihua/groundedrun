package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AgentSkillsTest {
    private AgentSkills.Candidate skill(String name, String... keywords) {
        return new AgentSkills.Candidate(UUID.randomUUID(),name,1, LibraryAccess.Role.READER,
                UUID.randomUUID(),"描述不参与匹配",List.of(keywords));
    }

    @Test
    void literalKeywordsAndWordBoundaries() {
        var bound = List.of(skill("travel","trip","出行","C++"));
        assertTrue(AgentSkills.select(bound,"travel-team triplet 描述不参与匹配").isEmpty());
        assertEquals("NAME",AgentSkills.select(bound,"请用 /TRAVEL 查询").getFirst().reason());
        assertEquals("KEYWORD",AgentSkills.select(bound,"2026出行建议").getFirst().reason());
        assertEquals("KEYWORD",AgentSkills.select(bound,"团队 C++ 手册").getFirst().reason());
    }

    @Test
    void nameThenKeywordCountThenBindingOrderWithTwoSkillCap() {
        var bound = List.of(skill("first","差旅"),skill("second","差旅","政策"),skill("third","差旅"),skill("fourth"));
        var ranked = AgentSkills.select(bound, "使用 fourth 查差旅政策");
        assertEquals(List.of("fourth","second"), ranked.stream().map(AgentSkills.Use::name).toList());
        var tied = AgentSkills.select(bound, "差旅");
        assertEquals(List.of("first","second"), tied.stream().map(AgentSkills.Use::name).toList());
    }
}
