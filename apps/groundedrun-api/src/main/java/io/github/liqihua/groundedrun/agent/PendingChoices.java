package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;

/** Short-lived, single-use choices. Only bound plans and candidate IDs live here, never observations or prompts. */
@Component
final class PendingChoices {
    enum Kind { EACH, ANY_BOTH, ALL_BOTH, FIRST, SECOND, DOCUMENT }
    record Option(String key, String label, UUID documentId) {}
    record Prompt(Instant expiresAt, List<Option> options) {}
    record Selection(UUID parent, Kind kind, TaskPlan plan, UUID documentId) {}
    private record Pending(LibraryScope owner, Instant expiresAt, Map<String, Selection> choices) {}

    private final Map<UUID, Pending> pending = new LinkedHashMap<>();
    private final ExecutionRouter router;
    private final Clock clock;

    @Autowired
    PendingChoices(ExecutionRouter router) {
        this(router, Clock.systemUTC());
    }

    PendingChoices(ExecutionRouter router, Clock clock) {
        this.router = router;
        this.clock = clock;
    }

    Prompt offer(LibraryScope owner, UUID parent, TaskPlan plan, List<KnowledgeTools.FileInfo> files) {
        var choices = new LinkedHashMap<String, Selection>();
        var options = new ArrayList<Option>();
        var condition = plan.perFileCondition();
        if (("ask_scope".equals(plan.mode()) || "scope".equals(plan.mode())) && condition != null) {
            for (var kind : Kind.values()) {
                if (kind == Kind.DOCUMENT) continue;
                var resolved = resolve(plan, condition, kind);
                if (!router.canResume(resolved)) return null;
                choices.put(kind.name(), new Selection(parent, kind, resolved, null));
                options.add(new Option(kind.name(), label(kind, condition.label), null));
            }
        } else if (!files.isEmpty() && plan.actions().stream().anyMatch(a -> a.dependsOn() == DOCUMENTS)) {
            var bound = new TaskPlan("rules", plan.actions());
            if (!router.canResume(bound)) return null;
            for (var file : files) {
                String key = "DOCUMENT_" + choices.size();
                choices.put(key, new Selection(parent, Kind.DOCUMENT, bound, file.documentId()));
                options.add(new Option(key, file.name(), file.documentId()));
            }
        }
        if (choices.isEmpty()) return null;
        var expiresAt = clock.instant().plusSeconds(600);
        synchronized (pending) {
            if (pending.size() >= 1024) pending.remove(pending.keySet().iterator().next());
            pending.put(parent, new Pending(owner, expiresAt, Map.copyOf(choices)));
        }
        return new Prompt(expiresAt, List.copyOf(options));
    }

    private TaskPlan resolve(TaskPlan plan, HistoryCondition condition, Kind kind) {
        var actions = new ArrayList<>(plan.actions().subList(0, 2));
        var group = new HistoryGuard(kind == Kind.ANY_BOTH ? HistoryGuard.Operator.ANY : HistoryGuard.Operator.ALL,
                List.of(new HistoryGuard.Term(1, condition), new HistoryGuard.Term(2, condition)));
        for (int n = 1; n <= 2; n++) {
            if (kind == Kind.FIRST && n == 2 || kind == Kind.SECOND && n == 1) continue;
            var guard = kind == Kind.ANY_BOTH || kind == Kind.ALL_BOTH ? group : HistoryGuard.single(n, condition);
            actions.add(new TaskPlan.Action(VERSIONS, actions.get(n - 1).argument(), STATUS, guard));
        }
        return new TaskPlan("rules", actions);
    }

    private String label(Kind kind, String state) {
        return switch (kind) {
            case EACH -> "只查" + state + "的文档";
            case ANY_BOTH -> "任一份" + state + "就查两份";
            case ALL_BOTH -> "两份都" + state + "才查两份";
            case FIRST -> "仅当第一份" + state + "时查第一份";
            case SECOND -> "仅当第二份" + state + "时查第二份";
            case DOCUMENT -> throw new IllegalArgumentException();
        };
    }

    Selection take(LibraryScope owner, UUID parent, String key, Set<AgentTool> available) {
        synchronized (pending) {
            var request = pending.get(parent);
            if (request == null || !request.owner().equals(owner) || !clock.instant().isBefore(request.expiresAt()))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "确认请求已失效，请重新排查");
            var choice = request.choices().get(key);
            if (choice == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择本次排查提供的选项");
            if (!router.canResume(choice.plan()) || !available.containsAll(choice.plan().tools()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "所需工具不可用，请检查权限和工具开关");
            pending.remove(parent);
            return choice;
        }
    }

    @Scheduled(fixedDelay = 60000)
    void expire() {
        var now = clock.instant();
        synchronized (pending) {
            pending.values().removeIf(entry -> !now.isBefore(entry.expiresAt()));
        }
    }
}
