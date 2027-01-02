package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.ManagementChange;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/chat/agent/apps")
class AgentAppsController {
    record Edit(UUID revision, AgentDefinition definition) {}
    record Release(UUID revision, AgentApps.Action action, JsonNode version) {
        Integer number() {
            if (version == null || version.isNull()) return null;
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.asInt() < 1)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定有效的整数版本号");
            return version.asInt();
        }
    }

    private final AgentApps apps;

    AgentAppsController(AgentApps apps) {
        this.apps = apps;
    }

    @GetMapping
    List<AgentApps.Published> published(@RequestAttribute("scope") LibraryScope scope) {
        return apps.published(scope);
    }

    @GetMapping("/manage")
    AgentApps.Studio studio(@RequestAttribute("scope") LibraryScope scope) {
        return apps.studio(scope);
    }

    @GetMapping("/{appId}")
    AgentApps.Detail detail(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID appId) {
        return apps.detail(scope,appId);
    }

    @GetMapping("/{appId}/versions/{number}")
    AgentDefinition history(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID appId,
                            @PathVariable int number) {
        return apps.history(scope,appId,number);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @ManagementChange("AGENT_CREATE")
    AgentApps.Detail create(@RequestAttribute("scope") LibraryScope scope, @RequestBody AgentDefinition form) {
        return apps.save(scope,null,null,form);
    }

    @PutMapping("/{appId}")
    @ManagementChange("AGENT_EDIT")
    AgentApps.Detail save(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID appId,
                          @RequestBody Edit edit) {
        return apps.save(scope,appId,edit.revision(),edit.definition());
    }

    @PostMapping("/{appId}/releases")
    @ManagementChange("AGENT_RELEASE")
    AgentApps.Detail release(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID appId,
                             @RequestBody Release change) {
        return apps.release(scope,appId,change.revision(),change.action(),change.number());
    }
}
