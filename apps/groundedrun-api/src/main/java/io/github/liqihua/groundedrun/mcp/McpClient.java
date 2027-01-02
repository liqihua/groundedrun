package io.github.liqihua.groundedrun.mcp;

import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.io.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** Short-lived Streamable HTTP session per operation. No session, cookies or credentials shared across endpoints. */
@Component
final class McpClient {
    private static final String VERSION = "2025-11-25";
    private static final int MAX_BYTES = 256 * 1024;
    private static final Set<String> VERSIONS = Set.of(VERSION,"2025-06-18","2025-03-26");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final ObjectReader reader;

    McpClient(ObjectMapper json) {
        this.json = json;
        reader = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    static final class Failure extends RuntimeException {
        final String code;
        Failure(String code) { super(code); this.code=code; }
    }

    private static Failure invalid() { return new Failure("protocol_error"); }

    List<McpSpec> discover(McpCatalog.Endpoint endpoint) {
        return exchange(endpoint, Session::list);
    }

    String call(McpCatalog.Endpoint endpoint, McpSpec approved, JsonNode arguments, Runnable guard) {
        return exchange(endpoint, session -> {
            // Pin both schema and description to the approved snapshot, including between manual refreshes.
            if (!session.list().contains(approved)) throw new Failure("changed");
            guard.run();
            var result = session.request("tools/call", Map.of("name",approved.name(),"arguments",arguments));
            if (result.has("isError") && !result.get("isError").isBoolean()) throw invalid();
            if (result.path("isError").asBoolean(false)) throw new Failure("remote_error");
            var content = result.path("content");
            if (!content.isArray() || content.isEmpty()) throw new Failure("unsupported_result");
            var text = new StringJoiner("\n");
            for (var item : content) {
                if (!"text".equals(item.path("type").asString("")) || !item.path("text").isString())
                    throw new Failure("unsupported_result");
                text.add(item.get("text").asString());
                if (text.length()>4096) throw new Failure("unsupported_result");
            }
            if (text.toString().isBlank()) throw new Failure("unsupported_result");
            return text.toString();
        });
    }

    private <T> T exchange(McpCatalog.Endpoint endpoint, Function<Session,T> operation) {
        if (!endpoint.ready()) throw new Failure("unavailable");
        var future = new FutureTask<>(() -> {
            var session = new Session(endpoint);
            try {
                session.initialize();
                return operation.apply(session);
            } finally {
                session.close();
            }
        });
        Thread.startVirtualThread(future);
        try {
            return future.get(8,TimeUnit.SECONDS);
        } catch (TimeoutException expired) {
            throw new Failure("timeout");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException error) throw error;
            throw invalid();
        } finally {
            future.cancel(true);
        }
    }

    private final class Session {
        private final McpCatalog.Endpoint endpoint;
        private String session;
        private String version;
        private int counter;

        Session(McpCatalog.Endpoint endpoint) { this.endpoint=endpoint; }

        private HttpRequest.Builder headers() {
            var request = HttpRequest.newBuilder(endpoint.uri()).timeout(Duration.ofSeconds(5))
                    .header("Accept","application/json, text/event-stream");
            if (endpoint.keyRef()!=null) request.header("Authorization","Bearer "+endpoint.token());
            if (version!=null) request.header("MCP-Protocol-Version",version);
            if (session!=null) request.header("MCP-Session-Id",session);
            return request;
        }

        void initialize() {
            var result = request("initialize",Map.of("protocolVersion",VERSION,"capabilities",Map.of(),
                    "clientInfo",Map.of("name","GroundedRun","version","1")));
            version = result.path("protocolVersion").asString("");
            if (!VERSIONS.contains(version) || !result.path("capabilities").path("tools").isObject()) throw invalid();
            post(Map.of("jsonrpc","2.0","method","notifications/initialized"),null);
        }

        List<McpSpec> list() {
            var tools = new LinkedHashMap<String,McpSpec>();
            var cursors = new HashSet<String>();
            String cursor = null;
            do {
                var page = request("tools/list",cursor==null ? Map.of() : Map.of("cursor",cursor));
                if (!page.path("tools").isArray()) throw invalid();
                for (var entry : page.get("tools")) {
                    String name = entry.path("name").asString("");
                    String description = entry.path("description").asString("");
                    var schema = entry.path("inputSchema");
                    if (!entry.path("name").isString() || !McpCatalog.validName(name) || tools.containsKey(name)
                            || entry.has("description") && !entry.get("description").isString()
                            || description.indexOf(0)>=0 || !schema.isObject() || schema.toString().contains("\\u0000")
                            || description.length()>2048 || tools.size()>=100) throw invalid();
                    var hints = entry.path("annotations");
                    if (entry.has("annotations") && !hints.isObject()
                            || hints.has("readOnlyHint") && !hints.get("readOnlyHint").isBoolean()
                            || hints.has("destructiveHint") && !hints.get("destructiveHint").isBoolean()) throw invalid();
                    boolean unsafe = hints.has("readOnlyHint") && !hints.path("readOnlyHint").asBoolean(false)
                            || hints.has("destructiveHint") && hints.path("destructiveHint").asBoolean(true);
                    tools.put(name,new McpSpec(name,description,schema,unsafe));
                }
                if (!page.has("nextCursor") || page.get("nextCursor").isNull()) break;
                cursor = page.path("nextCursor").asString("");
                if (!page.get("nextCursor").isString() || cursor.isBlank() || cursor.length()>1024 || !cursors.add(cursor) || cursors.size()>=10) throw invalid();
            } while (true);
            return List.copyOf(tools.values());
        }

        JsonNode request(String method, Object params) {
            String id = String.valueOf(++counter);
            return post(Map.of("jsonrpc","2.0","method",method,"id",id,"params",params),id);
        }

        private JsonNode post(Object payload, String id) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            try {
                var request = headers().header("Content-Type","application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload))).build();
                var response = http.send(request,HttpResponse.BodyHandlers.ofInputStream());
                try (var body = response.body()) {
                    int status = response.statusCode();
                    if (status==401 || status==403) throw new Failure("auth_failed");
                    if (id==null && status==202) return null;
                    if (status!=200 || id==null) throw new Failure("remote_error");
                    if (version==null) {
                        session = response.headers().firstValue("MCP-Session-Id").orElse(null);
                        if (session!=null && !session.matches("[!-~]{1,256}")) {
                            session=null;
                            throw invalid();
                        }
                    }
                    String type = response.headers().firstValue("Content-Type").orElse("").split(";")[0].trim();
                    JsonNode message;
                    if ("text/event-stream".equalsIgnoreCase(type)) message=event(body,id);
                    else if ("application/json".equalsIgnoreCase(type)) {
                        var data=body.readNBytes(MAX_BYTES+1);
                        if (data.length>MAX_BYTES) throw invalid();
                        message=reader.readValue(data);
                    } else throw invalid();
                    if (message==null || !"2.0".equals(message.path("jsonrpc").asString(""))
                            || !message.path("id").isString() || !id.equals(message.get("id").asString())) throw invalid();
                    if (message.has("error")) throw new Failure("remote_error");
                    // Reject accidental bearer echoes even in server-supplied tool metadata.
                    if (endpoint.keyRef()!=null && message.toString().contains(endpoint.token())) throw invalid();
                    if (!message.path("result").isObject()) throw invalid();
                    return message.get("result");
                }
            } catch (HttpTimeoutException timeout) {
                throw new Failure("timeout");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            } catch (IOException unreachable) {
                throw new Failure("unavailable");
            } catch (tools.jackson.core.JacksonException | IllegalArgumentException invalid) {
                throw new Failure("protocol_error");
            }
        }

        void close() {
            if (session==null) return;
            try {
                // Termination is best effort. A server may reject DELETE with 405.
                http.sendAsync(headers().DELETE().build(),HttpResponse.BodyHandlers.ofInputStream())
                        .thenAccept(response -> {
                            try { response.body().close(); } catch (IOException ignored) {}
                        });
            } catch (RuntimeException ignored) {}
        }
    }

    // Stop on the matching JSON-RPC result even if the server leaves the SSE stream open.
    private JsonNode event(InputStream input,String id) throws IOException {
        var stream = new BufferedInputStream(input);
        var line = new ByteArrayOutputStream();
        var data = new StringBuilder();
        for (int n=0; n<MAX_BYTES; n++) {
            int b=stream.read();
            if (b<0) break;
            if (b=='\r') continue;
            if (b!='\n') { line.write(b); continue; }
            var s=line.toString(StandardCharsets.UTF_8);
            line.reset();
            if (s.startsWith("data:")) data.append(s.substring(5).stripLeading()).append('\n');
            if (s.isEmpty() && !data.toString().isBlank()) {
                JsonNode message=reader.readValue(data.toString());
                if (id.equals(message.path("id").asString(""))) return message;
                data.setLength(0);
            }
        }
        throw invalid();
    }
}
