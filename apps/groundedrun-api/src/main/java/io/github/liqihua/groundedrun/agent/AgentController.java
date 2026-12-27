package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/chat/agent")
class AgentController {
    record Setting(Boolean enabled) {}
    record Task(String task, UUID documentId) {}

    private final ToolRuntime runtime;
    private final AgentAudit audit;
    private final DiagnosticAgent agent;

    AgentController(ToolRuntime runtime, AgentAudit audit, DiagnosticAgent agent) {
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
    void configure(@RequestAttribute("scope") LibraryScope scope, @PathVariable String name, @RequestBody Setting setting) {
        runtime.configure(scope, name, setting.enabled());
    }

    @PostMapping(value = "/tools/{name}/invoke", consumes = "application/json")
    ResponseEntity<ToolRuntime.Report> invoke(@RequestAttribute("scope") LibraryScope scope,
                                              @PathVariable String name, @RequestBody String input) {
        var session = runtime.start(scope, "manual");
        var step = session.invoke(name, input);
        return ResponseEntity.status(ToolRuntime.httpStatus(step)).body(session.finish(null));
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
        String text = validate(task);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        return agent.stream(scope, text, task.documentId());
    }

    @GetMapping("/runs/{runId}")
    AgentAudit.Detail detail(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId) {
        return audit.detail(scope, runId);
    }

    @PostMapping("/runs")
    ToolRuntime.Report run(@RequestAttribute("scope") LibraryScope scope, @RequestBody Task task) {
        return agent.run(scope, validate(task), task.documentId());
    }

    private String validate(Task task) {
        if (task.task() == null || task.task().isBlank() || task.task().length() > 1024 || task.task().indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入 1 至 1024 个字符的排查任务");
        }
        return task.task().strip();
    }
}
