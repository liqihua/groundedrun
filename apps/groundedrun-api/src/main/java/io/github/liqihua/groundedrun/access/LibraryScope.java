package io.github.liqihua.groundedrun.access;

import org.springframework.ai.rag.Query;

import java.util.Map;
import java.util.UUID;

public record LibraryScope(UUID library, String username) {
    public Query query(String text) {
        return Query.builder().text(text).context(Map.of("libraryScope", this)).build();
    }

    public static final UUID DEFAULT = UUID.fromString("00000000-0000-0000-0000-000000000001");
}
