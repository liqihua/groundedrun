package io.github.liqihua.groundedrun.access;

import static io.github.liqihua.groundedrun.access.LibraryAccess.Role.OWNER;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/libraries")
class LibraryController {
    record Library(UUID id, String name, String role) {}

    record Member(String username, LibraryAccess.Role role) {}

    record Create(String name) {}

    private final JdbcTemplate db;
    private final LibraryAccess access;

    LibraryController(JdbcTemplate db, LibraryAccess access) {
        this.db = db;
        this.access = access;
    }

    @GetMapping
    List<Library> libraries(@RequestAttribute("account") String user) {
        return db.query(
                """
                SELECT l.id,l.name,m.role FROM groundedrun.library l JOIN groundedrun.library_member m ON m.library_id=l.id
                WHERE m.username=? ORDER BY l.name,l.id
                """,
                (rs, i) ->
                        new Library(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)),
                user);
    }

    @PostMapping
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    Library create(@RequestAttribute("account") String user, @RequestBody Create form) {
        if (!"admin".equals(user))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要平台管理员");
        String name = form.name() == null ? "" : form.name().strip();
        if (name.isEmpty() || name.length() > 120)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "知识库名称须为 1 至 120 个字符");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO groundedrun.library VALUES (?,?)", id, name);
        db.update("INSERT INTO groundedrun.library_member VALUES (?,?,'OWNER')", id, user);
        return new Library(id, name, "OWNER");
    }

    @GetMapping("/{library}/members")
    List<Member> members(@RequestAttribute("account") String user, @PathVariable UUID library) {
        access.require(new LibraryScope(library, user), OWNER);
        return db.query(
                "SELECT username,role FROM groundedrun.library_member WHERE library_id=? ORDER BY"
                    + " username",
                (rs, i) -> new Member(rs.getString(1), LibraryAccess.Role.valueOf(rs.getString(2))),
                library);
    }

    @PutMapping("/{library}/members")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void grant(
            @RequestAttribute("account") String user,
            @PathVariable UUID library,
            @RequestBody Member member) {
        access.require(new LibraryScope(library, user), OWNER);
        if (member.role() == null || member.role() == OWNER)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择编辑或只读角色");
        String name = SessionController.username(member.username());
        if (db.update(
                        """
                        INSERT INTO groundedrun.library_member(library_id,username,role)
                        SELECT ?,username,? FROM groundedrun.account WHERE username=?
                        ON CONFLICT(library_id,username) DO UPDATE SET role=excluded.role WHERE library_member.role<>'OWNER'
                        """,
                        library,
                        member.role().name(),
                        name)
                == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "请确认账号已注册，所有者角色固定");
    }

    @DeleteMapping("/{library}/members/{username}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(
            @RequestAttribute("account") String user,
            @PathVariable UUID library,
            @PathVariable String username) {
        access.require(new LibraryScope(library, user), OWNER);
        if (db.update(
                        "DELETE FROM groundedrun.library_member WHERE library_id=? AND username=?"
                            + " AND role<>'OWNER'",
                        library,
                        SessionController.username(username))
                == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "该成员不存在或为知识库所有者");
    }
}
