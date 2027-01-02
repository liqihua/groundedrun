package io.github.liqihua.groundedrun.mcp;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class McpSpecTest {
    private final ObjectMapper json = new ObjectMapper();

    private McpSpec spec(String schema) {
        return new McpSpec("lookup", "Lookup", json.readTree(schema), false);
    }

    @Test
    void emptySchemaOnlyPermitsEmptyArguments() {
        var tool = spec("""
                {"type":"object"}
                """);
        assertTrue(tool.accepts(json.readTree("{}")));
        assertFalse(tool.accepts(json.readTree("[]")));
        assertFalse(tool.accepts(json.readTree("{\"extra\":true}")));
    }

    @Test
    void validateScalarTypesEnumRangeAndLengthBeforeDispatch() {
        var tool = spec("""
                {"type":"object","properties":{
                  "city":{"type":"string","minLength":1,"maxLength":2},
                  "size":{"type":"integer","enum":[1,2]},
                  "ratio":{"type":"number","minimum":0,"maximum":1},
                  "live":{"type":"boolean"}
                },"required":["city"]}
                """);
        assertTrue(tool.accepts(json.readTree("""
                {"city":"杭州","size":1,"ratio":0.5,"live":true}
                """)));
        for (var invalid : new String[] {"{}", "{\"city\":\"\"}", "{\"city\":\"abc\"}",
                "{\"city\":\"x\",\"size\":3}", "{\"city\":\"x\",\"size\":1.5}",
                "{\"city\":\"x\",\"ratio\":-1}", "{\"city\":\"x\",\"ratio\":2}",
                "{\"city\":\"x\",\"live\":\"true\"}", "{\"city\":\"x\",\"tenantId\":\"a\"}"})
            assertFalse(tool.accepts(json.readTree(invalid)), invalid);
    }

    @Test
    void unsupportedSchemaCannotBeOffered() {
        for (var schema : new String[] {"{\"type\":\"object\",\"required\":[\"missing\"]}",
                "{\"type\":\"object\",\"properties\":{\"nested\":{\"type\":\"object\"}}}",
                "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\",\"pattern\":\".*\"}}}"})
            assertFalse(McpSpec.supported(json.readTree(schema)), schema);
    }

    @Test
    void aliasesAreDistinctAndFitModelToolNames() {
        String name = "a-b.".repeat(32);
        String alias = McpRegistry.alias(name, UUID.randomUUID());
        assertTrue(alias.matches("[a-zA-Z0-9_]{1,64}"));
        assertNotEquals(alias, McpRegistry.alias(name, UUID.randomUUID()));
    }
}
