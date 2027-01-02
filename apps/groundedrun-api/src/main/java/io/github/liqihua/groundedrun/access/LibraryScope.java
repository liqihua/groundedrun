package io.github.liqihua.groundedrun.access;

import org.springframework.ai.rag.Query;

import java.util.Map;
import java.util.UUID;

/** Bound from the database on each request. Re-enrolment must not revive a pending Agent choice. */
public record LibraryScope(UUID library, String username, UUID tenant, UUID workspace, UUID grant, UUID epoch) {
    // Jobs loaded from storage recheck the current grant in LibraryAccess before running.
    public LibraryScope(UUID library, String username) {
        this(library, username, null, null, null, null);
    }

    public Query query(String text) {
        return Query.builder().text(text).context(Map.of("libraryScope", this)).build();
    }

    public static final UUID DEFAULT = UUID.fromString("00000000-0000-0000-0000-000000000001");
}
