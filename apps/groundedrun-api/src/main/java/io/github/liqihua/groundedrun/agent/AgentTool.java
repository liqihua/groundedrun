package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryAccess.Role;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static io.github.liqihua.groundedrun.access.LibraryAccess.Role.*;

/** Closed, read-only registry. The same definitions drive discovery, validation and model callbacks. */
enum AgentTool {
    DOCUMENTS("listDocuments", "documents", READER, "按文件名关键词列出最多十份文档，空串表示最近文档。",
            "keyword", "仅填文件名关键词，查询最近或全部文档填空串", 0, 255),
    STATUS("getDocumentStatus", "documents", READER, "检查指定文档的解析、索引、下架状态和当前可检索版本。",
            "document", "文件名、唯一关键词或文档 ID", 1, 255),
    VERSIONS("getDocumentVersions", "documents", READER, "查看指定文档最近十个版本的历史。",
            "document", "文件名、唯一关键词或文档 ID", 1, 255),
    SEARCH("searchKnowledge", "retrieval", READER, "用业务关键词、型号或编号检索文档正文，返回命中片段和版本。",
            "query", "待核实的业务问题或关键词", 1, 512),
    SYNC("getSourceSyncStatus", "sources", OWNER, "查询在线知识源最近一次同步结果，空串表示所有来源，最多十项。",
            "source", "知识源名称关键词或知识源 ID", 0, 255);

    final String id;
    final String category;
    final Role role;
    final String description;
    private final String argument;
    private final String hint;
    private final int min;
    private final int max;

    AgentTool(String id, String category, Role role, String description, String argument, String hint, int min, int max) {
        this.id = id;
        this.category = category;
        this.role = role;
        this.description = description;
        this.argument = argument;
        this.hint = hint;
        this.min = min;
        this.max = max;
    }

    static Optional<AgentTool> named(String name) {
        for (var tool : values()) if (tool.id.equals(name)) return Optional.of(tool);
        return Optional.empty();
    }

    Map<String, String> arguments(String value) {
        return Map.of(argument, value);
    }

    Map<String, Object> schema() {
        return Map.of("type", "object", "additionalProperties", false, "required", List.of(argument),
                "properties", Map.of(argument, Map.of("type", "string", "description", hint, "minLength", min, "maxLength", max)));
    }

    String validate(JsonNode input) {
        if (input == null || !input.isObject() || input.size() != 1 || !input.path(argument).isString()) return null;
        return validateValue(input.get(argument).asString());
    }

    String validateValue(String raw) {
        if (raw.length() > max || raw.indexOf(0) >= 0) return null;
        String value = raw.strip();
        return value.length() < min ? null : value;
    }
}
