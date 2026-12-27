package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.LibraryAccess.Role;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

import static org.springframework.http.HttpStatus.*;

@Service
class ToolRuntime {
    static final int MAX_CALLS = 6;
    static final int PER_TOOL = 2;

    record Descriptor(String name, String category, String description, Map<String, Object> inputSchema,
                      Role minimumRole, boolean enabled, int timeoutMs, int maxCallsPerRun) {}
    record Step(int sequence, String tool, String status, long durationMs, String summary, List<?> items) {}
    record Report(UUID runId, String status, String answer, List<Step> steps) {}

    private final KnowledgeTools tools;
    private final LibraryAccess access;
    private final AgentAudit audit;
    private final ObjectMapper json;
    private final int timeoutMs;
    private final int searchTimeoutMs;

    ToolRuntime(KnowledgeTools tools, LibraryAccess access, AgentAudit audit, ObjectMapper json,
                @Value("${groundedrun.agent.tool-timeout-ms:10000}") int timeoutMs,
                @Value("${groundedrun.agent.search-timeout-ms:30000}") int searchTimeoutMs) {
        if (timeoutMs < 1 || timeoutMs > 60000 || searchTimeoutMs < 1 || searchTimeoutMs > 60000)
            throw new IllegalArgumentException("工具超时应在 1 到 60000 毫秒之间");
        this.tools = tools;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.timeoutMs = timeoutMs;
        this.searchTimeoutMs = searchTimeoutMs;
    }

    private int timeoutFor(AgentTool tool) {
        // First hybrid search also initializes the local embedding model and tokenizer.
        return tool == AgentTool.SEARCH ? searchTimeoutMs : timeoutMs;
    }

    List<Descriptor> catalog(LibraryScope scope) {
        var role = access.role(scope);
        var disabled = audit.disabled(scope);
        return Arrays.stream(AgentTool.values()).filter(tool -> role.compareTo(tool.role) >= 0)
                .map(t -> new Descriptor(t.id, t.category, t.description, t.schema(), t.role,
                        !disabled.contains(t.id), timeoutFor(t), PER_TOOL)).toList();
    }

    void configure(LibraryScope scope, String name, Boolean enabled) {
        access.require(scope, Role.OWNER);
        if (enabled == null) throw new ResponseStatusException(BAD_REQUEST, "请指定工具开关");
        audit.configure(scope, AgentTool.named(name).orElseThrow(() -> new ResponseStatusException(NOT_FOUND)), enabled);
    }

    Session start(LibraryScope scope, String mode) {
        return start(scope, mode, (event, data) -> {});
    }

    Session start(LibraryScope scope, String mode, BiConsumer<String, Object> progress) {
        access.require(scope, Role.READER);
        return new Session(scope, audit.begin(scope, mode), "agent".equals(mode), progress);
    }

    // Invocation-local state only. Do not put callbacks carrying a user's scope on a singleton agent.
    final class Session {
        final UUID id;
        private final LibraryScope scope;
        private final boolean fromAgent;
        private final BiConsumer<String, Object> progress;
        private final List<Step> steps = new ArrayList<>();
        private final Set<UUID> documents = new HashSet<>();
        private final Set<UUID> hits = new HashSet<>();
        private final Map<AgentTool, Integer> calls = new EnumMap<>(AgentTool.class);
        private final Map<String, Integer> requested = new LinkedHashMap<>();
        private Role required = Role.READER;
        private TaskPlan plan = TaskPlan.autonomous();
        private volatile boolean closed;
        private volatile FutureTask<?> working;

        // Do not wait for invoke's lock while it is blocked on the tool.
        void stop() {
            closed = true;
            var current = working;
            if (current != null) current.cancel(true);
        }

        private Session(LibraryScope scope, UUID id, boolean fromAgent, BiConsumer<String, Object> progress) {
            this.progress = progress;
            this.fromAgent = fromAgent;
            this.scope = scope;
            this.id = id;
        }

        List<ToolCallback> callbacks(TaskPlan plan) {
            this.plan = plan;
            var available = catalog(scope).stream().filter(Descriptor::enabled)
                    .map(d -> AgentTool.named(d.name()).orElseThrow()).toList();
            var selected = plan.tools();
            if (!available.containsAll(selected)) return List.of();
            return (selected.isEmpty() ? available : selected).stream().map(this::callback).toList();
        }

        private ToolCallback callback(AgentTool d) {
            return new ToolCallback() {
                private final ToolDefinition definition = ToolDefinition.builder().name(d.id)
                        .description(d.description).inputSchema(json.writeValueAsString(d.schema())).build();

                @Override
                public ToolDefinition getToolDefinition() {
                    return definition;
                }

                @Override
                public String call(String input, ToolContext ignored) {
                    return call(input);
                }

                @Override
                public String call(String input) {
                    Step step = invoke(d.id, input);
                    // Discovery gives the planner just enough to resolve the next call. Only the
                    // status tool diagnoses publication. The authorized final report keeps full items.
                    if (d == AgentTool.DOCUMENTS && "ok".equals(step.status())) {
                        record Candidate(UUID documentId, String name) {}
                        var files = step.items().stream().map(KnowledgeTools.FileInfo.class::cast)
                                .map(f -> new Candidate(f.documentId(), f.name())).toList();
                        return json.writeValueAsString(Map.of("documents", files));
                    }
                    return json.writeValueAsString(step);
                }
            };
        }

        synchronized void requested(String name) {
            // The framework can reject a call before dispatching it to our callback.
            if (closed) return;
            String tool = AgentTool.named(name).map(t -> t.id).orElse("unknown");
            requested.merge(tool, 1, Integer::sum);
            progress.accept("tool_selected", Map.of("tool", tool));
        }

        private void recheck() {
            access.require(scope, required);
            access.requireDocuments(scope, documents, true);
            access.requireDocuments(scope, hits, false);
        }

        synchronized Step invoke(String name, String raw) {
            if (closed) throw new IllegalStateException("运行已结束");
            long start = System.nanoTime();
            AgentTool tool = AgentTool.named(name).orElse(null);
            String key = tool == null ? "unknown" : tool.id;
            progress.accept("tool_started", Map.of("tool", key, "sequence", steps.size() + 1));
            if (steps.size() >= MAX_CALLS) return reject(start, key, "limit", "已达到运行调用上限。");
            if (tool == null) return reject(start, key, "unknown", "工具不存在。");
            if (calls.merge(tool, 1, Integer::sum) > PER_TOOL) return reject(start, key, "limit", "已达到单工具调用上限。");
            try {
                recheck();
                access.require(scope, tool.role);
                if (audit.disabled(scope).contains(key)) return reject(start, key, "disabled", "当前知识库已停用该工具。");
                if (raw == null || raw.length() > 4096) return reject(start, key, "invalid", "工具参数过长或为空。");
                JsonNode input = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readValue(raw);
                String value = tool.validate(input);
                if (value == null) return reject(start, key, "invalid", "请按工具参数定义提供有效字符串。");
                String argument = bind(tool, value);
                var future = new FutureTask<>(() -> tools.execute(tool, scope, argument, fromAgent));
                working = future;
                if (closed) throw new CancellationException();
                var data = timed(future, timeoutFor(tool));
                if (tool == AgentTool.SEARCH) hits.addAll(data.documents());
                else documents.addAll(data.documents());
                if (tool.role.compareTo(required) > 0) required = tool.role;
                recheck();
                if (audit.disabled(scope).contains(key)) return reject(start, key, "disabled", "工具已停用。");
                return append(start, key, "ok", data.summary(), data.items());
            } catch (JacksonException ex) {
                return reject(start, key, "invalid", "工具参数格式不正确。");
            } catch (ResponseStatusException ex) {
                if (ex.getStatusCode() == FORBIDDEN) return reject(start, key, "denied", "没有操作权限。");
                if (ex.getStatusCode() == CONFLICT) return reject(start, key, "ambiguous", "匹配了多份文档，请先查询列表并指定文档 ID。");
                return reject(start, key, "missing", "未找到可访问的文档。");
            } catch (TimeoutException ex) {
                return reject(start, key, "timeout", "工具执行超时。");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return reject(start, key, "interrupted", "工具执行中断。");
            } catch (CancellationException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                return reject(start, key, "failed", "工具执行失败。");
            } finally {
                working = null;
            }
        }

        private String bind(AgentTool tool, String proposed) {
            var action = plan.action(tool);
            if (action == null || action.argument() == null) return proposed;
            if (action.dependsOn() == null) return action.argument();

            // Never follow an invented ID. Only use candidates from this run's authorized lookup.
            var lookup = steps.stream().filter(s -> s.tool().equals(action.dependsOn().id) && s.status().equals("ok"))
                    .findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
            var candidates = lookup.items().stream().map(KnowledgeTools.FileInfo.class::cast).toList();
            if (candidates.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
            if (candidates.size() == 1) return candidates.getFirst().documentId().toString();
            var exact = candidates.stream().filter(f -> f.name().equalsIgnoreCase(action.argument())).toList();
            if (exact.size() != 1) throw new ResponseStatusException(CONFLICT);
            return exact.getFirst().documentId().toString();
        }

        private Step reject(long start, String name, String status, String reason) {
            return append(start, name, status, reason, List.of());
        }

        private Step append(long start, String name, String status, String summary, List<?> items) {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            var step = new Step(steps.size() + 1, name, status, ms, summary, items);
            if (!audit.record(id, step.sequence(), name, status, ms, items.size())) {
                closed = true;
                throw new CancellationException();
            }
            steps.add(step);
            // Never stream arguments, excerpts or filenames before the final visibility check.
            progress.accept("tool_finished", Map.of("sequence", step.sequence(), "tool", name,
                    "status", status, "durationMs", ms, "resultCount", items.size()));
            return step;
        }

        synchronized Report finish(String failure) {
            if (closed) throw new CancellationException();
            closed = true;
            try {
                recheck();
            } catch (ResponseStatusException revoked) {
                audit.finish(id, "blocked");
                throw revoked;
            }
            requested.forEach((name, count) -> {
                long executed = steps.stream().filter(s -> s.tool().equals(name)).count();
                if (executed < count) {
                    boolean limited = executed >= PER_TOOL || steps.size() >= MAX_CALLS;
                    reject(System.nanoTime(), name, limited ? "limit" : "unavailable",
                            limited ? "达到调用上限，后续请求未执行。" : "工具请求未能执行。");
                }
            });
            progress.accept("summarizing", Map.of());
            long ok = steps.stream().filter(s -> s.status().equals("ok")).count();
            String status = failure;
            if (status == null) {
                if (steps.isEmpty()) status = "no_tool";
                else if (ok == 0) status = "failed";
                else status = ok == steps.size() ? "completed" : "partial";
            }
            if (!audit.finish(id, status)) throw new CancellationException();
            // Only server observations are authoritative. A free-form model completion cannot invent a diagnosis.
            var summaries = steps.stream().map(Step::summary).distinct().toList();
            String answer = summaries.isEmpty() ? "没有取得可核实的工具结果。" : String.join("\n", summaries);
            return new Report(id, status, answer, List.copyOf(steps));
        }
    }

    static <T> T timed(Callable<T> action, int timeoutMs) throws TimeoutException, InterruptedException {
        return timed(new FutureTask<>(action), timeoutMs);
    }

    private static <T> T timed(FutureTask<T> future, int timeoutMs) throws TimeoutException, InterruptedException {
        Thread.startVirtualThread(future);
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException(error.getCause());
        } finally {
            future.cancel(true);
        }
    }

    static HttpStatus httpStatus(Step step) {
        return switch (step.status()) {
            case "ok" -> OK;
            case "denied" -> FORBIDDEN;
            case "unknown", "missing" -> NOT_FOUND;
            case "disabled", "ambiguous" -> CONFLICT;
            case "invalid" -> BAD_REQUEST;
            case "timeout" -> GATEWAY_TIMEOUT;
            case "limit" -> TOO_MANY_REQUESTS;
            default -> SERVICE_UNAVAILABLE;
        };
    }
}
