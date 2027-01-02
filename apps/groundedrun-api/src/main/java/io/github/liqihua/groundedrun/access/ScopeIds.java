package io.github.liqihua.groundedrun.access;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** Untrusted routing hints. Never authorize an operation on the strength of these IDs. */
record ScopeIds(UUID tenant, UUID workspace, UUID library) {
    static ScopeIds read(HttpServletRequest request) {
        return new ScopeIds(read(request, "tenantId", "X-Tenant-Id"),
                read(request, "workspaceId", "X-Workspace-Id"),
                read(request, "libraryId", "X-Library-Id"));
    }

    private static UUID read(HttpServletRequest request, String key, String header) {
        UUID id = null;
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> path
                && path.get(key) instanceof String value) id = parse(value);
        String[] values = request.getParameterValues(key);
        if (values != null) {
            if (values.length != 1) throw invalid();
            id = match(id, values[0]);
        }
        var headers = request.getHeaders(header);
        if (headers.hasMoreElements()) {
            id = match(id, headers.nextElement());
            if (headers.hasMoreElements()) throw invalid();
        }
        return id;
    }

    static UUID parse(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw invalid();
            return id;
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private static UUID match(UUID previous, String value) {
        UUID id = parse(value);
        if (previous != null && !previous.equals(id)) throw invalid();
        return id;
    }

    static ResponseStatusException invalid() {
        return new ResponseStatusException(BAD_REQUEST, "缺少必要的范围 ID，或 ID 格式、来源不一致");
    }
}
