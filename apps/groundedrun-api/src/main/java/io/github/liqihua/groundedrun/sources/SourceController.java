package io.github.liqihua.groundedrun.sources;

import io.github.liqihua.groundedrun.access.LibraryScope;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/knowledge/sources")
class SourceController {
    private final SourceManager manager;

    SourceController(SourceManager manager) {
        this.manager = manager;
    }

    @GetMapping
    List<SourceManager.Summary> list(@RequestAttribute("scope") LibraryScope scope) {
        return manager.list(scope);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> create(
            @RequestAttribute("scope") LibraryScope scope, @RequestBody SourceManager.Form form) {
        return Map.of("id", manager.save(scope, null, form));
    }

    @PutMapping("/{sourceId}")
    Map<String, UUID> update(
            @RequestAttribute("scope") LibraryScope scope,
            @PathVariable UUID sourceId,
            @RequestBody SourceManager.Form form) {
        return Map.of("id", manager.save(scope, sourceId, form));
    }

    @PostMapping({"/test", "/{sourceId}/test"})
    Map<String, Integer> test(
            @RequestAttribute("scope") LibraryScope scope,
            @PathVariable(required = false) UUID sourceId,
            @RequestBody SourceManager.Form form) {
        return Map.of("documents", manager.test(scope, sourceId, form));
    }

    @GetMapping("/{sourceId}/runs")
    List<SourceManager.Run> runs(
            @RequestAttribute("scope") LibraryScope scope, @PathVariable UUID sourceId) {
        return manager.runs(scope, sourceId);
    }

    @PostMapping({"/{sourceId}/sync", "/{sourceId}/runs/{runId}/retry"})
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, UUID> start(
            @RequestAttribute("scope") LibraryScope scope,
            @PathVariable UUID sourceId,
            @PathVariable(required = false) UUID runId) {
        return Map.of("runId", manager.enqueue(scope, sourceId, runId));
    }

    @ExceptionHandler(SourceFailure.class)
    @ResponseStatus(HttpStatus.BAD_GATEWAY)
    Map<String, String> failure(SourceFailure failure) {
        return Map.of("detail", failure.getMessage());
    }
}
