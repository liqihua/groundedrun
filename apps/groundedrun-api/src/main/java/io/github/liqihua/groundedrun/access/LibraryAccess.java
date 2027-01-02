package io.github.liqihua.groundedrun.access;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class LibraryAccess {
    private final JdbcTemplate db;
    private final TenantAccess tenants;

    LibraryAccess(JdbcTemplate db, TenantAccess tenants) {
        this.tenants = tenants;
        this.db = db;
    }

    public enum Role {
        READER,
        EDITOR,
        OWNER
    }

    private record Grant(LibraryScope scope, Role role) {}

    private Grant current(UUID library, String user) {
        return db.query("""
                SELECT tenant_id,workspace_id,grant_id,access_epoch,role FROM groundedrun.active_library_member
                WHERE library_id=? AND username=?
                """, (rs,i) -> new Grant(new LibraryScope(library, user, rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)),
                        Role.valueOf(rs.getString(5))), library, user)
                .stream().findFirst().orElseThrow(() ->
                        tenants.multiTenant ? TenantAccess.missing() : TenantAccess.forbidden());
    }

    LibraryScope resolve(ScopeIds ids, String user) {
        UUID library = ids.library();
        if (library == null) {
            if (tenants.multiTenant || ids.tenant() != null || ids.workspace() != null) throw ScopeIds.invalid();
            library = LibraryScope.DEFAULT;
        }
        var scope = current(library, user).scope();
        if ((ids.tenant() != null && !ids.tenant().equals(scope.tenant()))
                || (ids.workspace() != null && !ids.workspace().equals(scope.workspace())))
            throw TenantAccess.missing();
        return scope;
    }

    public Role role(LibraryScope scope) {
        var grant = current(scope.library(), scope.username());
        if (scope.grant() != null && !scope.equals(grant.scope())) throw TenantAccess.missing();
        return grant.role();
    }

    public void require(LibraryScope scope, Role minimum) {
        if (role(scope).compareTo(minimum) < 0)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "没有该知识库的操作权限");
    }

    /** Manual withdrawal preserves version metadata but must suppress fresh search results. */
    public void requireDocuments(LibraryScope scope, Set<UUID> documents, boolean allowWithdrawn) {
        if (documents.isEmpty()) return;
        var count = new NamedParameterJdbcTemplate(db).queryForObject("""
                SELECT count(*) FROM groundedrun.readable_document
                WHERE library_id=:library AND id IN (:ids) AND (:history OR withdrawn_at IS NULL)
                """, Map.of("library", scope.library(), "ids", documents, "history", allowWithdrawn), Integer.class);
        if (count == null || count != documents.size()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到文档");
        }
    }

    public void requireDocument(LibraryScope scope, UUID document) {
        if (!Boolean.TRUE.equals(
                db.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM groundedrun.readable_document WHERE id=? AND"
                            + " library_id=?)",
                        Boolean.class,
                        document,
                        scope.library())))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到文档");
    }
}
