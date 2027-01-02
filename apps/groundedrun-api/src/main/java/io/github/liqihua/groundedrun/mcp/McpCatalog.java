package io.github.liqihua.groundedrun.mcp;

import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Component
public final class McpCatalog {
    public record Option(String id, boolean credential, boolean ready) {}
    private record Source(String id, String url, String keyRef, List<String> workspaces, List<String> readOnlyTools) {}

    // Neither a browser nor a model can supply an endpoint, a header or a credential reference.
    record Endpoint(URI uri, String keyRef, Set<String> readOnlyTools, String binding) {
        String token() { return keyRef == null ? null : System.getenv(keyRef); }
        boolean ready() { return keyRef == null || token() != null && !token().isBlank(); }
    }

    private final Map<String,Endpoint> endpoints = new LinkedHashMap<>();
    private final Map<String,Set<String>> allowed = new HashMap<>();

    McpCatalog(ObjectMapper json) {
        try {
            Source[] sources = json.readerFor(Source[].class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(System.getenv().getOrDefault("GROUNDEDRUN_MCP_SERVERS","[]"));
            for (var d : sources) {
                var uri = URI.create(d.url);
                if (!d.id.matches("[a-z][a-z0-9_-]{0,47}") || endpoints.containsKey(d.id)
                        || uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null
                        || uri.getRawFragment()!=null || !("https".equals(uri.getScheme())
                        || "http".equals(uri.getScheme()) && Set.of("localhost","127.0.0.1","[::1]").contains(uri.getHost()))
                        || d.keyRef!=null && !d.keyRef.matches("GROUNDEDRUN_MCP_KEY_[A-Z0-9_]{1,64}")
                        || d.workspaces.isEmpty() || d.workspaces.stream()
                            .anyMatch(w -> !w.equals("*") && !UUID.fromString(w).toString().equals(w))
                        || d.readOnlyTools.stream().anyMatch(t -> !validName(t)))
                    throw new IllegalArgumentException();
                var binding = MessageDigest.getInstance("SHA-256").digest(
                        (d.url+"\n"+d.keyRef).getBytes(StandardCharsets.UTF_8));
                endpoints.put(d.id,new Endpoint(uri,d.keyRef,Set.copyOf(d.readOnlyTools),HexFormat.of().formatHex(binding)));
                allowed.put(d.id,Set.copyOf(d.workspaces));
            }
        } catch (RuntimeException | NoSuchAlgorithmException invalid) {
            throw new IllegalArgumentException("请检查 GROUNDEDRUN_MCP_SERVERS 的地址、授权范围和只读工具清单");
        }
    }

    static boolean validName(String name) {
        return name!=null && name.matches("[A-Za-z0-9_.-]{1,128}");
    }

    Endpoint find(UUID workspace, String id) {
        var list = allowed.get(id);
        return list!=null && (list.contains("*") || list.contains(workspace.toString())) ? endpoints.get(id) : null;
    }

    public List<Option> options(UUID workspace) {
        return endpoints.keySet().stream().filter(id -> find(workspace,id)!=null).map(id -> {
            var d = endpoints.get(id);
            return new Option(id,d.keyRef!=null,d.ready());
        }).toList();
    }
}
