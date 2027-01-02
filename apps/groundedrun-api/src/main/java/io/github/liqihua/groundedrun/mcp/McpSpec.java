package io.github.liqihua.groundedrun.mcp;

import tools.jackson.databind.JsonNode;

import java.util.Set;

/** Only advertise schemas we can enforce locally. Never silently discard a validation keyword. */
record McpSpec(String name, String description, JsonNode inputSchema, boolean unsafe) {
    private static final Set<String> ROOT = Set.of("type","title","description","properties","required",
            "additionalProperties","$schema");
    private static final Set<String> FIELD = Set.of("type","title","description","enum","default",
            "minLength","maxLength","minimum","maximum");

    String blocked(McpCatalog.Endpoint endpoint) {
        if (!endpoint.readOnlyTools().contains(name)) return "部署端未批准此只读工具";
        if (unsafe) return "服务声明该工具可能写入或破坏数据";
        if (!supported(inputSchema)) return "暂不支持此参数结构";
        return null;
    }

    static boolean supported(JsonNode schema) {
        if (schema == null || !schema.isObject() || !"object".equals(schema.path("type").asString(""))
                || !ROOT.containsAll(schema.propertyNames()) || schema.toString().length()>8192
                || schema.has("additionalProperties") && !schema.get("additionalProperties").isBoolean()) return false;
        var properties = schema.path("properties");
        if (!properties.isMissingNode() && (!properties.isObject() || properties.size()>24)) return false;
        for (var entry : properties.properties()) {
            var field = entry.getValue();
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_-]{0,63}") || !field.isObject()
                    || !FIELD.containsAll(field.propertyNames())
                    || !Set.of("string","boolean","integer","number").contains(field.path("type").asString("")))
                return false;
            for (String key : Set.of("minLength","maxLength")) {
                if (field.has(key) && (!field.get(key).isIntegralNumber() || !field.get(key).canConvertToInt()
                        || field.get(key).asInt()<0)) return false;
            }
            for (String key : Set.of("minimum","maximum"))
                if (field.has(key) && !field.get(key).isNumber()) return false;
            if (field.has("enum") && (!field.get("enum").isArray() || field.get("enum").isEmpty())) return false;
        }
        if (schema.has("required")) {
            if (!schema.get("required").isArray()) return false;
            for (var key : schema.get("required"))
                if (!key.isString() || !properties.has(key.asString())) return false;
        }
        return true;
    }

    boolean accepts(JsonNode arguments) {
        if (arguments==null || !arguments.isObject() || !supported(inputSchema)) return false;
        for (var required : inputSchema.path("required"))
            if (!arguments.has(required.asString())) return false;
        for (var entry : arguments.properties()) {
            var field = inputSchema.path("properties").path(entry.getKey());
            var value = entry.getValue();
            boolean valid = switch (field.path("type").asString("")) {
                case "boolean" -> value.isBoolean();
                case "string" -> value.isString() && value.asString().indexOf(0)<0;
                case "integer" -> value.isIntegralNumber();
                case "number" -> value.isNumber();
                default -> false;
            };
            if (!valid) return false;
            if (value.isString()) {
                String s = value.asString();
                int n = s.codePointCount(0,s.length());
                if (n<field.path("minLength").asInt(0) || n>field.path("maxLength").asInt(4096)) return false;
            }
            if (value.isNumber() && (field.has("minimum") && value.decimalValue().compareTo(field.get("minimum").decimalValue())<0
                    || field.has("maximum") && value.decimalValue().compareTo(field.get("maximum").decimalValue())>0)) return false;
            if (field.has("enum") && field.get("enum").valueStream().noneMatch(value::equals)) return false;
        }
        return true;
    }
}
