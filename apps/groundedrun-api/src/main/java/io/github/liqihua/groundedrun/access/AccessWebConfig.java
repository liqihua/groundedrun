package io.github.liqihua.groundedrun.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;
import java.util.UUID;

@Configuration
class AccessWebConfig implements WebMvcConfigurer {
    private final LibraryAccess access;

    AccessWebConfig(LibraryAccess access) {
        this.access = access;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(
                        new HandlerInterceptor() {
                            @Override
                            public boolean preHandle(
                                    HttpServletRequest req,
                                    HttpServletResponse res,
                                    Object handler) {
                                res.setHeader("Cache-Control", "no-store");
                                if (!HttpMethod.GET.matches(req.getMethod())
                                        && !HttpMethod.HEAD.matches(req.getMethod())
                                        && !"1".equals(req.getHeader("X-GroundedRun")))
                                    throw new ResponseStatusException(
                                            HttpStatus.FORBIDDEN, "请求缺少同源操作标记");
                                return true;
                            }
                        })
                .addPathPatterns("/auth/**", "/libraries/**", "/knowledge/**", "/chat/**");
        registry.addInterceptor(
                        new HandlerInterceptor() {
                            @Override
                            public boolean preHandle(
                                    HttpServletRequest req,
                                    HttpServletResponse res,
                                    Object handler) {
                                var session = req.getSession(false);
                                var user = session == null ? null : session.getAttribute("account");
                                if (!(user instanceof String))
                                    throw new ResponseStatusException(
                                            HttpStatus.UNAUTHORIZED, "请先登录");
                                req.setAttribute("account", user);
                                return true;
                            }
                        })
                .addPathPatterns("/auth/**", "/libraries/**", "/knowledge/**", "/chat/**")
                .excludePathPatterns("/auth/login", "/auth/register");
        registry.addInterceptor(
                        new HandlerInterceptor() {
                            @Override
                            public boolean preHandle(
                                    HttpServletRequest req,
                                    HttpServletResponse res,
                                    Object handler) {
                                String value = req.getParameter("libraryId");
                                UUID library;
                                try {
                                    library =
                                            value == null
                                                    ? LibraryScope.DEFAULT
                                                    : UUID.fromString(value);
                                } catch (IllegalArgumentException ex) {
                                    throw new ResponseStatusException(
                                            HttpStatus.BAD_REQUEST, "知识库 ID 无效");
                                }
                                var scope =
                                        new LibraryScope(
                                                library, (String) req.getAttribute("account"));
                                access.require(scope, LibraryAccess.Role.READER);
                                req.setAttribute("scope", scope);
                                var path =
                                        (Map<?, ?>)
                                                req.getAttribute(
                                                        HandlerMapping
                                                                .URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                                if (path != null && path.get("id") instanceof String id) {
                                    try {
                                        access.requireDocument(scope, UUID.fromString(id));
                                    } catch (IllegalArgumentException ex) {
                                        throw new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST, "文档 ID 无效");
                                    }
                                }
                                return true;
                            }
                        })
                .addPathPatterns("/knowledge/**", "/chat/**");
    }
}
