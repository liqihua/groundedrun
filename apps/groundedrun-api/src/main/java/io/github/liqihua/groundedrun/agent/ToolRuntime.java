package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.models.WorkspaceModels;
import io.github.liqihua.groundedrun.mcp.McpTools;
import io.github.liqihua.groundedrun.models.ModelRun;
import io.github.liqihua.groundedrun.memory.PersonalMemory;
import io.github.liqihua.groundedrun.access.WorkAccess;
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

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
    record Step(int sequence, String tool, String status, long durationMs, String summary, List<?> items, boolean corrective) {}
    record Report(UUID runId, String status, String answer, List<Step> steps, PendingChoices.Prompt clarification, List<AgentSkills.Use> skills) {}

    private final KnowledgeTools tools;
    private final LibraryAccess access;
    private final AgentAudit audit;
    private final ObjectMapper json;
    private final AgentLimits limits;
    private final PendingChoices choices;
    private final int timeoutMs;
    private final int searchTimeoutMs;
    private final WorkAccess work;
    private final WorkspaceModels models;
    private final AgentApps apps;
    private final McpTools mcp;

    ToolRuntime(McpTools mcp, AgentApps apps, WorkspaceModels models, WorkAccess work, KnowledgeTools tools, LibraryAccess access, AgentAudit audit, ObjectMapper json, AgentLimits limits, PendingChoices choices,
                @Value("${groundedrun.agent.tool-timeout-ms:10000}") int timeoutMs,
                @Value("${groundedrun.agent.search-timeout-ms:30000}") int searchTimeoutMs) {
        this.apps = apps;
        this.mcp = mcp;
        this.work = work;
        this.models = models;
        if (timeoutMs < 1 || timeoutMs > 60000 || searchTimeoutMs < 1 || searchTimeoutMs > 60000)
            throw new IllegalArgumentException("工具超时应在 1 到 60000 毫秒之间");
        this.limits = limits;
        this.choices = choices;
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
        work.publish(scope, Role.OWNER, () -> {
            audit.configure(scope, AgentTool.named(name).orElseThrow(() -> new ResponseStatusException(NOT_FOUND)), enabled);
            return null;
        });
    }

    void blocked(Session session) {
        session.stop();
        audit.finish(session.id, "blocked");
    }

    Session start(LibraryScope scope, String mode) {
        return start(scope, mode, (event, data) -> {}, null, null, null);
    }

    Session start(LibraryScope scope, String mode, BiConsumer<String, Object> progress, PendingChoices.Selection selection,
                  AgentApps.Launch app, WorkspaceModels.Policy pinned) {
        access.require(scope, Role.READER);
        var policy = pinned == null ? models.policy(scope.workspace()) : pinned;
        var id = work.publish(scope, Role.READER, () -> {
            if (app != null) apps.check(scope,app,policy);
            return audit.begin(scope, mode, selection, policy.model(), app, pinned != null);
        });
        return new Session(scope, id, "agent".equals(mode), progress, models.run(scope, id, policy, pinned == null ? "AGENT" : "EVALUATION"),
                app, policy);
    }

    void checkApp(LibraryScope scope, AgentApps.Launch app) {
        if (app != null) apps.check(scope,app,models.policy(scope.workspace()));
    }

    PendingChoices.Selection resume(LibraryScope scope, UUID parent, String key) {
        var available = EnumSet.noneOf(AgentTool.class);
        catalog(scope).stream().filter(Descriptor::enabled)
                .forEach(d -> available.add(AgentTool.named(d.name()).orElseThrow()));
        return choices.take(scope, parent, key, available);
    }

    // Invocation-local state only. Do not put callbacks carrying a user's scope on a singleton agent.
    final class Session {
        final UUID id;
        final LibraryScope scope;
        PersonalMemory.Context memory = PersonalMemory.Context.EMPTY;
        final ModelRun models;
        private final AgentApps.Launch app;
        private final WorkspaceModels.Policy policy;
        private final boolean fromAgent;
        private final BiConsumer<String, Object> progress;
        private final List<Step> steps = new ArrayList<>();
        private final Set<UUID> documents = new HashSet<>();
        private final Set<UUID> hits = new HashSet<>();
        private final Map<AgentTool, Integer> calls = new EnumMap<>(AgentTool.class);
        private final Map<String,Integer> remoteCalls=new HashMap<>();
        private final Map<String, Integer> requested = new LinkedHashMap<>();
        private Role required = Role.READER;
        private TaskPlan plan = TaskPlan.autonomous();
        private UUID choice;
        private TaskPlan pendingScope;
        private String clarificationReason;
        private ExecutionRouter.Reason routeReason;
        private boolean repairing;
        private boolean scheduled;
        final RunBudget budget = new RunBudget(limits, System::nanoTime);
        private volatile boolean waitingForChoice;
        private volatile boolean closed;
        private volatile FutureTask<?> working;

        // Do not wait for invoke's lock while it is blocked on the tool.
        void stop() {
            closed = true;
            var current = working;
            if (current != null) current.cancel(true);
        }

        private Session(LibraryScope scope, UUID id, boolean fromAgent, BiConsumer<String, Object> progress, ModelRun models,
                        AgentApps.Launch app, WorkspaceModels.Policy policy) {
            this.app = app;
            this.policy = policy;
            if (app != null && app.debug()) required = Role.OWNER;
            this.models = models;
            this.progress = (event, data) -> {
                work.check(scope, Role.READER);
                progress.accept(event, data);
            };
            this.fromAgent = fromAgent;
            this.scope = scope;
            this.id = id;
        }

        void route(String mode, ExecutionRouter.Reason reason) {
            budget.restrict(switch (mode) {
                case null -> 0;
                case "planned" -> 1;
                case "react" -> limits.calls();
                default -> 0;
            });
            routeReason = budget.allowed() == 0 && ("planned".equals(mode) || "react".equals(mode))
                    ? ExecutionRouter.Reason.MODEL_REQUIRED : reason;
            audit.route(id, mode, routeReason, budget.allowed(), limits);
        }

        private List<AgentSkills.Use> skills = List.of();
        private boolean recordedSkills;
        private OffsetDateTime skillStarted;
        private Double skillMs;

        String skillContext(String task) {
            if (app == null || app.definition().skills().isEmpty()) return "";
            recheck();
            skillStarted = OffsetDateTime.now(ZoneOffset.UTC);
            long start = System.nanoTime();
            var context = apps.context(scope, app, task);
            skillMs = (System.nanoTime() - start) / 1_000_000d;
            skills = context.uses();
            return context.text();
        }

        void beforeModel() {
            recheck();
            budget.beforeModel();
            audit.beforeModel(id, recordedSkills ? List.of() : skills, skillStarted, skillMs);
            recordedSkills = true;
        }

        void planning(String event, Map<String, Object> data) {
            var fields = new LinkedHashMap<>(data);
            fields.put("routeReason", routeReason);
            fields.put("maxModelCalls", budget.allowed());
            progress.accept(event, fields);
        }

        String clarify(TaskPlan candidate, String reason) {
            clarificationReason = reason;
            if (candidate.perFileCondition() != null) pendingScope = candidate;
            plan = new TaskPlan("clarify", List.of());
            return "clarification";
        }

        List<AgentTool> prepare(TaskPlan plan, UUID choice) {
            if (choice != null && plan.actions().stream().noneMatch(a -> a.dependsOn() == AgentTool.DOCUMENTS)) {
                throw new ResponseStatusException(BAD_REQUEST, "当前任务不能指定候选文档");
            }
            this.choice = choice;
            this.plan = plan;
            var available = catalog(scope).stream().filter(Descriptor::enabled)
                    .filter(d -> app == null || app.definition().tools().contains(d.name()))
                    .map(d -> AgentTool.named(d.name()).orElseThrow()).toList();
            var selected = plan.tools().stream().distinct().toList();
            if (!available.containsAll(selected)) return List.of();
            return selected.isEmpty() ? available : selected;
        }

        void execute(List<TaskPlan.PlanStep> planned) {
            scheduled = true;
            var executor = new PlanExecutor(planned, progress, (step, reason) -> audit.skipped(id, step, reason));
            executor.execute(action -> {
                var tool = action.tool();
                var step = invoke(tool.id, json.writeValueAsString(tool.arguments(action.argument())), action);
                if (waitingForChoice) return PlanExecutor.State.WAITING_USER;
                return "ok".equals(step.status()) ? PlanExecutor.State.SUCCEEDED : PlanExecutor.State.FAILED;
            }, action -> verifier().decision(action));
        }

        <T> T propose(Callable<T> action) {
            beforeModel();
            var future = new FutureTask<>(action);
            working = future;
            try {
                if (closed) throw new CancellationException();
                var result = timed(future, budget.remainingMs());
                recheck();
                return result;
            } catch (TimeoutException timeout) {
                throw budget.exhaust("timeout");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } finally {
                working = null;
            }
        }

        // Only a fully bound rule plan can replace prior messages with verified observations.
        private boolean canCompact() {
            return limits.compact() && "rules".equals(plan.mode()) && !steps.isEmpty()
                    && plan.actions().stream().noneMatch(a -> a.argument() == null)
                    && steps.stream().allMatch(s -> "ok".equals(s.status()));
        }

        synchronized TaskPlan pending() {
            if (!canCompact()) return null;
            return new TaskPlan("rules", verifier().missing());
        }

        synchronized String observations() {
            return json.writeValueAsString(steps.stream().map(this::compact).toList());
        }

        private Map<String, Object> compact(Step step) {
            var result = new LinkedHashMap<String, Object>();
            result.put("tool", step.tool());
            result.put("status", step.status());
            result.put("count", step.items().size());
            if (!step.items().isEmpty()) {
                Object first = step.items().getFirst();
                if (first instanceof KnowledgeTools.Status s) {
                    result.put("latest", s.latestVersion());
                    result.put("searchable", s.searchableVersion());
                    result.put("parse", s.parseState());
                    result.put("index", s.indexState());
                    result.put("withdrawn", s.file().withdrawn());
                } else if (first instanceof KnowledgeTools.Revision r) {
                    result.put("latest", r.number());
                    result.put("parse", r.parseState());
                } else if (first instanceof KnowledgeTools.Hit h) {
                    result.put("version", h.version());
                    result.put("target", documents.contains(h.documentId()));
                } else if (first instanceof io.github.liqihua.groundedrun.sources.SourceManager.SyncStatus s) {
                    result.put("sync", s.status());
                }
            }
            return result;
        }

        ToolCallback callback(AgentTool d) {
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
                    return json.writeValueAsString(canCompact() ? compact(step) : step);
                }
            };
        }

        ToolCallback callback(McpTools.Bound binding) {
            return new ToolCallback() {
                private final ToolDefinition definition = ToolDefinition.builder().name(binding.alias())
                        .description(binding.provider()+" / "+binding.name()+" "+binding.description())
                        .inputSchema(binding.schema().toString()).build();

                @Override public ToolDefinition getToolDefinition() { return definition; }
                @Override public String call(String input, ToolContext ignored) { return call(input); }
                @Override public String call(String input) {
                    Step step = remote(binding,input);
                    // Never feed untrusted remote text back into the model or another tool.
                    return json.writeValueAsString(Map.of("status",step.status(),"count",step.items().size()));
                }
            };
        }

        private synchronized Step remote(McpTools.Bound binding, String raw) {
            if (closed) throw new CancellationException();
            String name=binding.alias();
            if (app==null || !binding.equals(app.remote().get(name))) throw new WorkAccess.Revoked();
            long start=System.nanoTime();
            progress.accept("tool_started",Map.of("tool",name,"sequence",steps.size()+1));
            if (steps.size()>=MAX_CALLS || remoteCalls.merge(name,1,Integer::sum)>PER_TOOL)
                return reject(start,name,"limit","已达到工具调用上限。");
            try {
                var future = new FutureTask<>(() -> mcp.execute(scope,binding,raw,()->{
                    if (closed || Thread.currentThread().isInterrupted()) throw new CancellationException();
                    apps.check(scope,app,policy);
                    budget.remainingMs();
                }));
                working=future;
                if (closed) throw new CancellationException();
                var result=timed(future,Math.min(timeoutMs,budget.remainingMs()));
                recheck();
                if (result.text()==null) return reject(start,name,result.status(),result.message());
                if (binding.role().compareTo(required)>0) required=binding.role();
                return append(start,name,"ok",result.message(),List.of(Map.of("mcpText",result.text())));
            } catch (TimeoutException timeout) {
                return reject(start,name,"timeout","MCP 调用超时。");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            } finally {
                working=null;
            }
        }

        synchronized void requested(String name) {
            // The framework can reject a call before dispatching it to our callback.
            if (closed) return;
            String tool = app!=null && name!=null && app.remote().containsKey(name)
                    ? name : AgentTool.named(name).map(t -> t.id).orElse("unknown");
            requested.merge(tool, 1, Integer::sum);
            progress.accept("tool_selected", Map.of("tool", tool));
        }

        private void recheck() {
            memory.check();
            if (app != null) apps.check(scope,app,policy);
            access.require(scope, required);
            access.requireDocuments(scope, documents, true);
            access.requireDocuments(scope, hits, false);
        }

        synchronized boolean lookupComplete() {
            return steps.stream().anyMatch(s -> s.tool().equals(AgentTool.DOCUMENTS.id) && s.status().equals("ok"));
        }

        boolean waitingForChoice() {
            return waitingForChoice;
        }

        Step invoke(String name, String raw) {
            return invoke(name, raw, null);
        }

        private synchronized Step invoke(String name, String raw, TaskPlan.Action scheduledAction) {
            if (waitingForChoice) throw new IllegalStateException("等待确认目标");
            if (closed) throw new IllegalStateException("运行已结束");
            if (fromAgent) budget.remainingMs();
            long start = System.nanoTime();
            AgentTool tool = AgentTool.named(name).orElse(null);
            String key = tool == null ? "unknown" : tool.id;
            memory.check();
            progress.accept("tool_started", Map.of("tool", key, "sequence", steps.size() + 1));
            if (steps.size() >= MAX_CALLS) return reject(start, key, "limit", "已达到运行调用上限。");
            if (tool == null) return reject(start, key, "unknown", "工具不存在。");
            if (app != null && !app.definition().tools().contains(key))
                return reject(start, key, "denied", "该工具未绑定到当前 Agent。");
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
                // The empty sync filter lists every source. Require an explicit, bound scope from the user.
                if (fromAgent && tool == AgentTool.SYNC && value.isEmpty()
                        && (plan.action(tool) == null || plan.action(tool).argument() == null))
                    return reject(start, key, "invalid", "请指定知识源，或明确要求查询全部知识源。");
                String argument = bind(tool, value, scheduledAction);
                boolean exact = !plan.conditional() && plan.comparison() || fromAgent && TaskPlanner.fullFilename(argument);
                int sequence = steps.size() + 1;
                var future = new FutureTask<>(() -> {
                    access.require(scope, tool.role);
                    if (app != null) apps.check(scope,app,policy);
                    if (closed) throw new CancellationException();
                    memory.check();
                    return tools.execute(tool, scope, argument, fromAgent, exact, plan.support(), id, sequence);
                });
                working = future;
                if (closed) throw new CancellationException();
                int timeout = timeoutFor(tool);
                if (fromAgent) timeout = Math.min(timeout, budget.remainingMs());
                var data = timed(future, timeout);
                if (tool == AgentTool.SEARCH) hits.addAll(data.documents());
                else documents.addAll(data.documents());
                if (tool.role.compareTo(required) > 0) required = tool.role;
                recheck();
                if (audit.disabled(scope).contains(key)) return reject(start, key, "disabled", "工具已停用。");
                return append(start, key, "ok", data.summary(), data.items());
            } catch (JacksonException ex) {
                return reject(start, key, "invalid", "工具参数格式不正确。");
            } catch (ResponseStatusException ex) {
                if (ex instanceof WorkAccess.Revoked) throw ex;
                if (ex.getStatusCode() == FORBIDDEN) return reject(start, key, "denied", "没有操作权限。");
                if (ex.getStatusCode() == CONFLICT) return reject(start, key, "ambiguous",
                        tool == AgentTool.SYNC ? "匹配了多个知识源。" : "文档匹配结果不唯一，请指定文档 ID。");
                return reject(start, key, "missing", "未找到可访问的文档。");
            } catch (TimeoutException ex) {
                var step = reject(start, key, "timeout", "工具执行超时。");
                if (fromAgent) budget.remainingMs();
                return step;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return reject(start, key, "interrupted", "工具执行中断。");
            } catch (CancellationException | RunBudget.Exhausted ex) {
                throw ex;
            } catch (RuntimeException ex) {
                return reject(start, key, "failed", "工具执行失败。");
            } finally {
                working = null;
            }
        }

        private String bind(AgentTool tool, String proposed, TaskPlan.Action scheduledAction) {
            // A skipped history consumes no tool call. Bind scheduled work by action, never by call count.
            var action = scheduledAction != null ? scheduledAction
                    : plan.action(tool, plan.comparison() ? calls.get(tool) - 1 : 0);
            if (action == null || action.argument() == null) return proposed;
            if (action.dependsOn() == null) return action.argument();

            if (action.condition() != null) {
                var check = verifier();
                if (check.decision(action) != HistoryCondition.Decision.MATCH) throw new ResponseStatusException(CONFLICT);
                var target = check.observedTarget(action.argument());
                if (target != null) return target.file().documentId().toString();
                // A condition on A can explicitly request B. Resolve B by exact name only after the guard matched.
                if (plan.action(AgentTool.STATUS, 1) == null && plan.multipleTargets()
                        && TaskPlanner.fullFilename(action.argument())) return action.argument();
                throw new ResponseStatusException(CONFLICT);
            }
            // Never follow an invented ID. Only use candidates from this run's authorized lookup.
            var target = verifier().target();
            if (target != null) return target.documentId().toString();
            boolean found = steps.stream().anyMatch(s -> s.tool().equals(action.dependsOn().id)
                    && s.status().equals("ok") && !s.items().isEmpty());
            throw new ResponseStatusException(found ? CONFLICT : NOT_FOUND);
        }

        private TaskVerifier verifier() {
            return new TaskVerifier(plan, steps, choice);
        }

        // One pass only. Never repeat a rejected call or guess an argument the user did not provide.
        synchronized void verifyAndRepair() {
            if (closed) throw new CancellationException();
            if (scheduled) {
                progress.accept("verifying", Map.of());
                return;
            }
            if (!"rules".equals(plan.mode()) || steps.stream().anyMatch(s -> !"ok".equals(s.status()))
                    || requested.entrySet().stream().anyMatch(e -> steps.stream()
                    .filter(s -> s.tool().equals(e.getKey())).count() < e.getValue())) return;
            progress.accept("verifying", Map.of());
            var check = verifier();
            int budget = Math.min(2, MAX_CALLS - steps.size());
            for (var action : check.missing()) {
                if (budget-- <= 0 || check.clarification() != null || action.argument() == null) break;
                var tool = action.tool();
                if (action.dependsOn() != null && check.target() == null) break;
                if (closed) throw new CancellationException();
                progress.accept("repairing", Map.of("tool", tool.id));
                repairing = true;
                try {
                    var result = invoke(tool.id, json.writeValueAsString(tool.arguments(action.argument())));
                    if (!"ok".equals(result.status())) break;
                } finally {
                    repairing = false;
                }
            }
        }

        private Step reject(long start, String name, String status, String reason) {
            return append(start, name, status, reason, List.of());
        }

        private Step append(long start, String name, String status, String summary, List<?> items) {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            var step = new Step(steps.size() + 1, name, status, ms, summary, items, repairing);
            if (!work.publish(scope, required,
                    () -> audit.record(id, step.sequence(), name, status, ms, items.size(), repairing,
                            app == null ? null : app.remote().get(name)))) {
                closed = true;
                throw new CancellationException();
            }
            steps.add(step);
            if (!plan.actions().isEmpty() && verifier().clarification() != null) waitingForChoice = true;
            // Never stream arguments, excerpts or filenames before the final visibility check.
            progress.accept("tool_finished", Map.of("sequence", step.sequence(), "tool", name,
                    "status", status, "durationMs", ms, "resultCount", items.size(), "corrective", repairing));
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
            if (budget.reason() != null) {
                failure = "partial";
                progress.accept("budget_exhausted", Map.of("reason", budget.reason()));
            } else requested.forEach((name, count) -> {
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
            // A manual tool probe records whether the call ran. Only Agent tasks have a user goal to verify.
            var review = fromAgent && (failure == null || failure.equals("clarification")) ? verifier().review() : null;
            if (review != null && ("clarification".equals(review.status()) || "completed".equals(status))) {
                status = review.status();
            }
            boolean waiting = "clarification".equals(status);
            if (waiting && clarificationReason == null && review != null) clarificationReason = review.reason();
            String outcome = status;
            if (!work.publish(scope, required, () -> {
                recheck();
                return audit.finish(id, outcome, budget.reason(), waiting ? clarificationReason : null);
            }))
                throw new CancellationException();
            // Only server observations are authoritative. A free-form model completion cannot invent a diagnosis.
            var summaries = steps.stream().map(Step::summary).distinct().toList();
            String answer = summaries.isEmpty() ? "没有取得可核实的工具结果。" : String.join("\n", summaries);
            if (review != null) answer = review.message() +
                    (summaries.isEmpty() || "clarification".equals(status) ? "" : "\n" + answer);
            if (budget.reason() != null) {
                String reason = switch (budget.reason()) {
                    case "model_calls" -> "已达到模型调用次数上限";
                    case "input_tokens" -> "已达到输入 Token 上限";
                    case "total_tokens" -> "已达到总 Token 上限";
                    case "missing_usage" -> "模型用量不完整，无法继续核算预算";
                    default -> "任务已超时";
                };
                answer = reason + "，已停止排查。" + (summaries.isEmpty() ? "" : "\n" + String.join("\n", summaries));
            }
            PendingChoices.Prompt prompt = null;
            if (waiting && pendingScope != null) {
                prompt = choices.offer(scope, id, pendingScope, List.of());
                if (prompt != null) answer = "已识别条件为“" + pendingScope.perFileCondition().label
                        + "”。请按原任务中文档的先后顺序，确认要查哪些文档的版本历史。";
            } else if (waiting && ("DOCUMENT_CHOICE".equals(clarificationReason)
                    || "CANDIDATE_CHANGED".equals(clarificationReason))) {
                prompt = choices.offer(scope, id, plan, verifier().candidates());
            }
            if ("failed".equals(status) && summaries.isEmpty() && budget.reason() == null)
                answer = "模型调用失败或超时，请检查模型服务后重试。";
            if (models.blocked() != null) answer = models.blocked() + "，已停止排查。";
            return new Report(id, status, answer, List.copyOf(steps), prompt, skills);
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
