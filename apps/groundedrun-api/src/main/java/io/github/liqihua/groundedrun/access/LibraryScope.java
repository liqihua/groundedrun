package io.github.liqihua.groundedrun.access;

import org.springframework.ai.rag.Query;

import java.util.Map;
import java.util.UUID;

/** Bound from the database on each request. Re-enrolment must not revive a pending Agent choice. */
public record LibraryScope(UUID library, String username, UUID tenant, UUID workspace, UUID grant, UUID epoch,
                           UUID workspaceEpoch) {
    public Query query(String text, UUID run) {
        return Query.builder().text(text).context(Map.of("libraryScope", this, "runId", run)).build();
    }

    public Query query(String text, UUID run, String parentKey) {
        return Query.builder().text(text).context(Map.of("libraryScope", this, "runId", run, "traceParent", parentKey)).build();
    }

    public Query query(String text) {
        return Query.builder().text(text).context(Map.of("libraryScope", this)).build();
    }
}
