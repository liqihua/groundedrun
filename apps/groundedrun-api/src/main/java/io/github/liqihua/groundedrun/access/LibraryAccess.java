package io.github.liqihua.groundedrun.access;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
public class LibraryAccess {
    private final JdbcTemplate db;

    public LibraryAccess(JdbcTemplate db) {
        this.db = db;
    }

    public enum Role {
        READER,
        EDITOR,
        OWNER
    }

    public void require(LibraryScope scope, Role minimum) {
        var roles =
                db.queryForList(
                        "SELECT role FROM groundedrun.library_member WHERE library_id=? AND"
                            + " username=?",
                        String.class,
                        scope.library(),
                        scope.username());
        if (roles.isEmpty() || Role.valueOf(roles.getFirst()).compareTo(minimum) < 0)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "没有该知识库的操作权限");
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
