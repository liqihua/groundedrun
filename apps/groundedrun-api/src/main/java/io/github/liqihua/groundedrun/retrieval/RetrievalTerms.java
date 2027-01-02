package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/knowledge/retrieval-terms")
class RetrievalTerms {
    record Entry(UUID termId, String phrase, String target, String relation) {}
    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final WorkAccess work;

    RetrievalTerms(WorkAccess work, JdbcTemplate db, LibraryAccess access) {
        this.work = work;
        this.db = db;
        this.access = access;
    }

    static List<Entry> entries(JdbcTemplate db, UUID library) {
        return db.query("""
                SELECT term_id,phrase,target,relation FROM groundedrun.retrieval_term
                WHERE library_id=? ORDER BY length(phrase) DESC, phrase, target
                """, (rs, i) -> new Entry(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getString(3), rs.getString(4)), library);
    }

    @GetMapping
    List<Entry> list(@RequestAttribute("scope") LibraryScope scope) {
        access.require(scope, LibraryAccess.Role.READER);
        return entries(db, scope.library());
    }

    private static String word(String raw) {
        if (raw == null || !raw.strip().matches("[\\p{L}\\p{N}][\\p{L}\\p{N} ._+#/-]{1,47}")
                || !BusinessCodes.codes(raw).isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "术语限 2 至 48 个字符，不能包含业务编号");
        return raw.strip();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Entry add(@RequestAttribute("scope") LibraryScope scope, @RequestBody Entry input) {
        access.require(scope, LibraryAccess.Role.EDITOR);
        work.beforeCommit(scope, LibraryAccess.Role.EDITOR);
        var phrase = word(input.phrase());
        var target = word(input.target());
        if (phrase.equalsIgnoreCase(target) ||
                !("synonym".equals(input.relation()) || "related".equals(input.relation())))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供不同的术语和有效的关系");
        db.queryForObject("SELECT id FROM groundedrun.library WHERE id=? FOR UPDATE", UUID.class, scope.library());
        if (entries(db, scope.library()).size() >= 200)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "每个知识库最多设置 200 组术语");
        var key = UUID.randomUUID();
        try {
            db.update("INSERT INTO groundedrun.retrieval_term(library_id,term_id,phrase,target,relation) VALUES (?,?,?,?,?)",
                    scope.library(), key, phrase, target, input.relation());
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已存在相同的术语映射");
        }
        return new Entry(key, phrase, target, input.relation());
    }

    @DeleteMapping("/{termId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void remove(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID termId) {
        work.beforeCommit(scope, LibraryAccess.Role.EDITOR);
        access.require(scope, LibraryAccess.Role.EDITOR);
        if (db.update("DELETE FROM groundedrun.retrieval_term WHERE library_id=? AND term_id=?",
                scope.library(), termId) != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到该术语");
    }
}
