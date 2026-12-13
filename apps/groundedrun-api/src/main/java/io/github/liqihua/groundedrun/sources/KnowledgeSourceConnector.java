package io.github.liqihua.groundedrun.sources;

import tools.jackson.databind.JsonNode;

import java.util.List;

interface KnowledgeSourceConnector {
    record Entry(String key, String name, String filename, String revision, String locator) {}

    record Connection(String repository, String path, String token) {
        @Override
        public String toString() {
            return repository;
        }
    }

    String kind();

    List<Entry> list(Connection connection, Runnable heartbeat);

    byte[] read(Connection connection, Entry entry);

    static String required(JsonNode node, String key) {
        String value = node.path(key).asString("");
        if (value.isBlank() || value.indexOf(0) >= 0) throw new SourceFailure("上游文档信息不完整，请检查来源后重试");
        return value;
    }
}
