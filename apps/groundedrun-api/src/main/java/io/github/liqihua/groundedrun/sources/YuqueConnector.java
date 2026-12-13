package io.github.liqihua.groundedrun.sources;

import static io.github.liqihua.groundedrun.sources.KnowledgeSourceConnector.required;

import okhttp3.Request;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

@Component
final class YuqueConnector implements KnowledgeSourceConnector {
    private final SourceHttp http;
    private final String api;

    YuqueConnector(
            SourceHttp http,
            @Value("${groundedrun.sources.yuque-api:https://www.yuque.com/api/v2}") String api) {
        this.http = http;
        this.api = api;
    }

    public String kind() {
        return "yuque";
    }

    private JsonNode fetch(Connection source, String suffix) {
        return http.json(
                new Request.Builder()
                        .url(api + "/repos/" + source.repository() + "/docs" + suffix)
                        .header("X-Auth-Token", source.token()));
    }

    public List<Entry> list(Connection source, Runnable heartbeat) {
        var entries = new ArrayList<Entry>();
        var seen = new HashSet<String>();
        int offset = 0;
        int total = -1;
        while (true) {
            heartbeat.run();
            var page = fetch(source, "?limit=100&offset=" + offset);
            var rows = page.path("data");
            if (!rows.isArray()) throw new SourceFailure("语雀文档清单缺失，请检查令牌权限");
            int count = page.path("meta").path("total").asInt(-1);
            if (count >= 0) {
                if (total >= 0 && total != count) throw new SourceFailure("语雀清单在分页期间发生变化，请重试");
                total = count;
            }
            if (rows.isEmpty()) break;
            for (var item : rows) {
                String key = required(item, "id");
                if (!key.matches("[0-9]+") || !seen.add(key))
                    throw new SourceFailure("语雀文档分页重复或文档 ID 无效");
                if (!"Doc".equalsIgnoreCase(item.path("type").asString("Doc"))) continue;
                if (!"1".equals(required(item, "status")) || item.hasNonNull("deleted_at"))
                    continue;
                String title = required(item, "title").strip();
                String name =
                        title.replace('/', '-').replace('\\', '-').replaceAll("\\p{Cntrl}", " ");
                if (name.length() > 240)
                    name =
                            name.substring(
                                    0,
                                    name.offsetByCodePoints(
                                            0,
                                            Math.min(120, name.codePointCount(0, name.length()))));
                String contentVersion = item.path("content_updated_at").asString("");
                String modified = item.path("updated_at").asString("");
                String revision =
                        contentVersion.isBlank() ? modified : contentVersion + "|" + modified;
                String slug = item.path("slug").asString(key);
                if (!slug.matches("[A-Za-z0-9_-]+")) slug = key;
                entries.add(new Entry(key, title, name + ".md", revision, slug));
            }
            offset += rows.size();
            if (offset == total) break;
            if (offset > 20000) throw new SourceFailure("语雀文档数量超过单次同步上限");
        }
        if (total >= 0 && total != offset) throw new SourceFailure("语雀返回的清单不完整，请重试");
        return entries;
    }

    public byte[] read(Connection source, Entry entry) {
        var doc = fetch(source, "/" + entry.locator()).path("data");
        if (!entry.key().equals(required(doc, "id"))) throw new SourceFailure("语雀返回了其他文档，请检查来源");
        if (!"1".equals(required(doc, "status")) || doc.hasNonNull("deleted_at"))
            throw new SourceFailure("语雀文档已取消发布", SourceFailure.Reason.DENIED);
        return required(doc, "body").getBytes(StandardCharsets.UTF_8);
    }
}
