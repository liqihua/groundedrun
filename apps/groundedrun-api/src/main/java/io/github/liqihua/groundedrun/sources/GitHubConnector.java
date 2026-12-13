package io.github.liqihua.groundedrun.sources;

import static io.github.liqihua.groundedrun.sources.KnowledgeSourceConnector.required;

import okhttp3.Request;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
final class GitHubConnector implements KnowledgeSourceConnector {
    private static final Set<String> EXTENSIONS =
            Set.of("md", "txt", "pdf", "doc", "docx", "xls", "xlsx");
    private final SourceHttp http;
    private final String api;

    GitHubConnector(
            SourceHttp http,
            @Value("${groundedrun.sources.github-api:https://api.github.com}") String api) {
        this.http = http;
        this.api = api;
    }

    public String kind() {
        return "github";
    }

    private Request.Builder request(Connection source, String path) {
        var request =
                new Request.Builder().url(api + "/repos/" + source.repository() + "/git/" + path);
        if (!source.token().isEmpty()) request.header("Authorization", "Bearer " + source.token());
        return request;
    }

    public List<Entry> list(Connection source, Runnable heartbeat) {
        var result = http.json(request(source, "trees/HEAD?recursive=1"));
        if (!result.path("tree").isArray()
                || !result.path("truncated").isBoolean()
                || result.path("truncated").asBoolean()) {
            throw new SourceFailure("GitHub 文件清单被截断或缺失，已停止本次同步");
        }
        var entries = new ArrayList<Entry>();
        var seen = new HashSet<String>();
        for (var file : result.path("tree")) {
            if (!"blob".equals(required(file, "type"))) continue;
            String mode = required(file, "mode");
            if (!mode.equals("100644") && !mode.equals("100755")) continue;
            String path = required(file, "path");
            if (!source.path().isEmpty()
                    && !path.equals(source.path())
                    && !path.startsWith(source.path() + "/")) continue;
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (!name.contains(".")
                    || !EXTENSIONS.contains(
                            name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)))
                continue;
            String sha = required(file, "sha");
            if (!sha.matches("[a-f0-9]{40}") || !seen.add(path))
                throw new SourceFailure("GitHub 文件清单异常");
            entries.add(new Entry(path, path, name, sha, sha));
        }
        return entries;
    }

    public byte[] read(Connection source, Entry entry) {
        var request =
                request(source, "blobs/" + entry.locator())
                        .header("Accept", "application/vnd.github.raw+json");
        byte[] bytes = http.get(request, 20 * 1024 * 1024);
        try {
            var hash = MessageDigest.getInstance("SHA-1");
            hash.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.UTF_8));
            if (!HexFormat.of().formatHex(hash.digest(bytes)).equals(entry.revision()))
                throw new SourceFailure("GitHub 文件与清单中的版本不一致，请重试");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return bytes;
    }
}
