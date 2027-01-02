package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.ManagementChange;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/chat/agent")
class AgentController {
    record Setting(Boolean enabled) {}
    record Task(String task, UUID documentId, Integer maxModelCalls, AgentApps.Target app, Boolean memory) {}

    private final AgentApps apps;
    private final ToolRuntime runtime;
    private final AgentAudit audit;
    private final DiagnosticAgent agent;

    AgentController(ToolRuntime runtime, AgentAudit audit, DiagnosticAgent agent, AgentApps apps) {
        this.apps = apps;
        this.runtime = runtime;
        this.audit = audit;
        this.agent = agent;
    }

    @GetMapping("/tools")
    List<ToolRuntime.Descriptor> tools(@RequestAttribute("scope") LibraryScope scope) {
        return runtime.catalog(scope);
    }

    @PutMapping("/tools/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @ManagementChange("AGENT_CONFIGURE")
    void configure(@RequestAttribute("scope") LibraryScope scope, @PathVariable String name, @RequestBody Setting setting) {
        runtime.configure(scope, name, setting.enabled());
    }

    @PostMapping(value = "/tools/{name}/invoke", consumes = "application/json")
    ResponseEntity<ToolRuntime.Report> invoke(@RequestAttribute("scope") LibraryScope scope,
                                              @PathVariable String name, @RequestBody String input) {
        var session = runtime.start(scope, "manual");
        try {
            var step = session.invoke(name, input);
            return ResponseEntity.status(ToolRuntime.httpStatus(step)).body(session.finish(null));
        } catch (org.springframework.web.server.ResponseStatusException denied) {
            runtime.blocked(session);
            throw denied;
        }
    }

    @GetMapping("/runs")
    List<AgentAudit.Recent> recent(@RequestAttribute("scope") LibraryScope scope) {
        return audit.recent(scope);
    }

    @PostMapping("/runs/{runId}/cancel")
    AgentAudit.Run cancel(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId) {
        return agent.cancel(scope, runId);
    }

    @PostMapping(value = "/runs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter stream(@RequestAttribute("scope") LibraryScope scope, @RequestBody Task task, HttpServletResponse response) {
        return stream(scope, validate(scope,task), response);
    }

    @PostMapping("/runs/{runId}/resume")
    ToolRuntime.Report resume(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId,
                              @RequestBody JsonNode input) {
        return agent.run(scope, selection(scope, runId, input));
    }

    @PostMapping(value = "/runs/{runId}/resume/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter resumeStream(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId,
                            @RequestBody JsonNode input, HttpServletResponse response) {
        return stream(scope, selection(scope, runId, input), response);
    }

    private DiagnosticAgent.Request selection(LibraryScope scope, UUID id, JsonNode input) {
        if (!input.isObject() || input.size() != 1 || !input.path("choice").isString()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅接受原任务提供的确认选项");
        }
        var choice = runtime.resume(scope, id, input.get("choice").asString());
        return new DiagnosticAgent.Request(null, choice.documentId(), 0, choice, null, false);
    }

    private SseEmitter stream(LibraryScope scope, DiagnosticAgent.Request request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        return agent.stream(scope, request);
    }

    @GetMapping("/runs/{runId}")
    AgentAudit.Detail detail(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId) {
        return audit.detail(scope, runId);
    }

    @PostMapping("/runs")
    ToolRuntime.Report run(@RequestAttribute("scope") LibraryScope scope, @RequestBody Task task) {
        return agent.run(scope, validate(scope,task));
    }

    private DiagnosticAgent.Request validate(LibraryScope scope, Task task) {
        if (task.task() == null || task.task().isBlank() || task.task().length() > 1024 || task.task().indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1 至 1024 个字符的排查任务");
        }
        if (task.maxModelCalls() != null && (task.maxModelCalls() < 0 || task.maxModelCalls() > ToolRuntime.MAX_CALLS + 1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "模型调用上限应为 0 至 7 次");
        if (task.app() != null && task.documentId() != null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "自定义 Agent 不接受诊断任务的候选文档");
        var app = task.app() == null ? null : apps.open(scope,task.app());
        boolean memory = Boolean.TRUE.equals(task.memory());
        if (memory) AgentMemoryAccess.requireLocal(app);
        return new DiagnosticAgent.Request(task.task().strip(), task.documentId(), task.maxModelCalls(), null, app, memory);
    }
}
