package io.github.liqihua.groundedrun.agent;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AgentDefinitionTest {
    private AgentDefinition definition(String template, Map<String,String> variables) {
        return new AgentDefinition(" 模板 ", "local", "model", List.of("listDocuments"), template, variables, List.of());
    }

    @Test
    void replacementIsLiteralAndNeverRecursive() {
        var value = "$1\\{{next}}";
        var def = definition("{{a}}/{{a}}/{{next}}", Map.of("a",value,"next","x")).checked();
        assertEquals(value + "/" + value + "/x",def.render());
        assertEquals("模板",def.name());
    }

    @Test
    void acceptsPlainTextAndRejectsAmbiguousVariables() {
        assertEquals("查询",definition("查询", Map.of()).checked().render());
        for (String invalid : List.of("{{a", "a}}", "{{a.b}}", "{{0a}}", "{{unknown}}", "{{}}"))
            assertThrows(ResponseStatusException.class, () -> definition(invalid,Map.of()).checked());
        assertThrows(ResponseStatusException.class, () -> definition("查询",Map.of("unused","x")).checked());
    }

    @Test
    void boundsExpandedTextBeforeCallingProvider() {
        var vars = Map.of("phrase","文".repeat(250));
        assertEquals(6000,definition("{{phrase}}".repeat(24),vars).checked().render().length());
        assertThrows(ResponseStatusException.class, () -> definition("{{phrase}}".repeat(25),vars).checked());
    }
}
