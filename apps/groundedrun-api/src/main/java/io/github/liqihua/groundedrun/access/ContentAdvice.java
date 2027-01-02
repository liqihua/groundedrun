package io.github.liqihua.groundedrun.access;

import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** Recheck after long reads (including object storage) outside the service's data snapshot. */
@ControllerAdvice
class ContentAdvice implements ResponseBodyAdvice<Object> {
    private final LibraryAccess access;

    ContentAdvice(LibraryAccess access) {
        this.access = access;
    }

    public boolean supports(MethodParameter type, Class<? extends HttpMessageConverter<?>> converter) {
        return type.getContainingClass().getPackageName().startsWith("io.github.liqihua.groundedrun.");
    }

    public Object beforeBodyWrite(Object body, MethodParameter type, MediaType media,
                                  Class<? extends HttpMessageConverter<?>> converter,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body != null && request instanceof ServletServerHttpRequest servlet) {
            var req = servlet.getServletRequest();
            if (req.getAttribute("scope") instanceof LibraryScope scope
                    && (req.getServletPath().startsWith("/chat/") || req.getServletPath().startsWith("/knowledge/")))
                access.require(scope, type.getContainingClass() == SkillController.class
                        ? LibraryAccess.Role.EDITOR : LibraryAccess.Role.READER);
        }
        return body;
    }
}
