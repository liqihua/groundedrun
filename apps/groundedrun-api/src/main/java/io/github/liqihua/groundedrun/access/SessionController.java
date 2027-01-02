package io.github.liqihua.groundedrun.access;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/auth")
class SessionController implements ApplicationRunner {
    record Credentials(String userName, String password) {}

    private final JdbcTemplate db;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(12);
    private final String bootstrap;
    private final TenantAccess tenants;
    private final String dummyHash = passwords.encode(java.util.UUID.randomUUID().toString());

    SessionController(JdbcTemplate db, TenantAccess tenants, @Value("${groundedrun.admin-password:}") String bootstrap) {
        this.db = db;
        this.bootstrap = bootstrap;
        this.tenants = tenants;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!bootstrap.isEmpty()
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                "SELECT password_hash IS NULL FROM groundedrun.account WHERE"
                                    + " username='admin'",
                                Boolean.class))) {
            validatePassword(bootstrap);
            db.update(
                    "UPDATE groundedrun.account SET password_hash=? WHERE username='admin' AND"
                        + " password_hash IS NULL",
                    passwords.encode(bootstrap));
        }
    }

    static String username(String value) {
        if (value == null || !value.matches("[a-zA-Z0-9._-]{2,64}"))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "用户名须为 2 至 64 位字母、数字、点、横线或下划线");
        return value.toLowerCase(Locale.ROOT);
    }

    private static void validatePassword(String password) {
        if (password == null
                || password.length() < 12
                || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "密码至少 12 个字符，最多 72 个 UTF-8 字节");
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@RequestBody Credentials form) {
        String user = username(form.userName());
        validatePassword(form.password());
        if (db.update(
                        "INSERT INTO groundedrun.account VALUES (?,?) ON CONFLICT DO NOTHING",
                        user,
                        passwords.encode(form.password()))
                == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "用户名已被使用");
    }

    @PostMapping("/login")
    Map<String, Object> login(@RequestBody Credentials form, HttpServletRequest request) {
        String user = username(form.userName());
        var hashes =
                db.queryForList(
                        "SELECT password_hash FROM groundedrun.account WHERE username=? AND"
                            + " password_hash IS NOT NULL",
                        String.class,
                        user);
        if (form.password() == null
                || form.password().getBytes(StandardCharsets.UTF_8).length > 72
                || !passwords.matches(
                        form.password(), hashes.isEmpty() ? dummyHash : hashes.getFirst())
                || hashes.isEmpty())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        var old = request.getSession(false);
        if (old != null) old.invalidate();
        request.getSession(true).setAttribute("account", user);
        // Soybean's navigation marker. Authentication uses only the HttpOnly session cookie.
        return Map.of("code", "0000", "data", Map.of("token", "session", "refreshToken", ""));
    }

    @GetMapping("/getUserInfo")
    Map<String, Object> info(@RequestAttribute("account") String user) {
        return Map.of(
                "code",
                "0000",
                "data",
                Map.of(
                        "userId",
                        user,
                        "userName",
                        user,
                        "roles",
                        tenants.platformAdmin(user) ? List.of("MEMBER", "PLATFORM_ADMIN") : List.of("MEMBER"),
                        "multiTenant",
                        tenants.multiTenant,
                        "buttons",
                        tenants.canCreateDefaultLibrary(user) ? List.of("library:create") : List.of()));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request) {
        request.getSession(false).invalidate();
    }
}
