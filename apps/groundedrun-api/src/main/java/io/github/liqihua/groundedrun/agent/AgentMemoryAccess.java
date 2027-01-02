package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
public class AgentMemoryAccess {
    private final AgentApps apps;

    AgentMemoryAccess(AgentApps apps) {
        this.apps = apps;
    }

    public void require(LibraryScope scope, UUID app, UUID publication) {
        if (app == null && publication == null) return;
        requireLocal(apps.open(scope, new AgentApps.Target(app, publication, null)));
    }

    static void requireLocal(AgentApps.Launch app) {
        if (app == null || app.debug() || !app.remote().isEmpty())
            throw new ResponseStatusException(BAD_REQUEST, "仅已发布且未绑定外部工具的应用可使用个人记忆");
    }
}
