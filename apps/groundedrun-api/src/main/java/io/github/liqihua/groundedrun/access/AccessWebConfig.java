package io.github.liqihua.groundedrun.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

@Configuration
class AccessWebConfig implements WebMvcConfigurer {
    private final LibraryAccess access;
    private final TenantAccess tenants;
    private final JsonMapper json;
    private final ManagementAudit audit;

    AccessWebConfig(LibraryAccess access, TenantAccess tenants, JsonMapper json, ManagementAudit audit) {
        this.audit = audit;
        this.access = access;
        this.tenants = tenants;
        this.json = json;
    }

    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        // Scope is external to payloads. Never silently ignore an extra tenantId in a JSON form.
        // Keep the mapper used for historical records and model responses unchanged.
        builder.withJsonConverter(new JacksonJsonHttpMessageConverter(
                json.rebuild().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()));
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        String[] protectedPaths = {"/auth/**", "/platform/**", "/tenants/**", "/libraries/**", "/knowledge/**", "/chat/**"};
        registry.addInterceptor(audit).addPathPatterns(protectedPaths);
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                res.setHeader("Cache-Control", "no-store");
                String route = (String) req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                boolean anonymous = "/auth/login".equals(route) || "/auth/register".equals(route);
                if (!anonymous) {
                    var session = req.getSession(false);
                    if (session == null || !(session.getAttribute("account") instanceof String user))
                        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
                    // A different browser tab may have switched the shared session to another account.
                    String expected = req.getHeader("X-GroundedRun-User");
                    if (expected != null && !user.equals(expected))
                        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录账号已变化，请刷新页面");
                    req.setAttribute("account", user);
                }
                if (!"GET".equals(req.getMethod()) && !"HEAD".equals(req.getMethod())
                        && !"1".equals(req.getHeader("X-GroundedRun")))
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请求缺少同源操作标记");
                if (!route.startsWith("/auth/")) bindScope(req, route);
                return true;
            }
        }).addPathPatterns(protectedPaths);
    }

    private void bindScope(HttpServletRequest req, String route) {
        tenants.checkMode();
        var ids = ScopeIds.read(req);
        if (route.startsWith("/platform/") || route.startsWith("/tenants")) {
            if (ids.library() != null || (ids.tenant() != null && !route.contains("{tenantId}"))
                    || (ids.workspace() != null && !route.contains("{workspaceId}"))) throw ScopeIds.invalid();
            return;
        }
        if (route.equals("/libraries")) {
            req.setAttribute("ids", ids);
            return;
        }
        var scope = access.resolve(ids, (String) req.getAttribute("account"));
        req.setAttribute("scope", scope);
        if (req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> path
                && path.get("id") instanceof String id) access.requireDocument(scope, ScopeIds.parse(id));
    }
}
