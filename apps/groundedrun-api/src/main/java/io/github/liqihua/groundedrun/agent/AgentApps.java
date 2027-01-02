package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.ManagementAudit;
import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.mcp.McpTools;
import io.github.liqihua.groundedrun.models.WorkspaceModels;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;

import static io.github.liqihua.groundedrun.access.LibraryAccess.Role.*;
import static org.springframework.http.HttpStatus.*;

@Service
class AgentApps {
    record Binding(String provider, String model, boolean enabled) {}
    record Summary(UUID id, String name, int draft, Integer live) {}
    record Remote(String alias, String provider, String name, String description, LibraryAccess.Role role) {}
    record Studio(String library, Binding binding, List<Summary> apps, List<Remote> remote, List<AgentSkills.Candidate> skills) {}
    record Version(int number, String author, Instant createdAt, boolean published) {}
    record Release(String action, Integer version, String actor, Instant createdAt) {}
    record Detail(UUID id, UUID revision, int draft, Integer live, AgentDefinition definition,
                  List<Version> versions, List<Release> releases) {}
    record Published(UUID id, UUID publication, String name, int version, List<String> tools,
                     List<String> externalTools) {}
    record Target(UUID id, UUID publication, UUID draftRevision) {}
    record Launch(UUID id, int version, UUID token, boolean debug, AgentDefinition definition,
                  Authorization authorization) {
        Map<String,McpTools.Bound> remote() { return authorization.remote; }
    }
    record Authorization(Map<String,McpTools.Bound> remote, List<AgentSkills.Candidate> skills) {}
    enum Action { PUBLISH, ROLLBACK, OFFLINE }
    private record State(UUID revision, int draft, UUID publication, Integer live) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final LibraryAccess access;
    private final WorkAccess work;
    private final WorkspaceModels models;
    private final AgentAudit audit;
    private final McpTools mcp;
    private final AgentSkills skills;

    AgentApps(JdbcTemplate db, ObjectMapper json, LibraryAccess access, WorkAccess work,
              WorkspaceModels models, AgentAudit audit, McpTools mcp, AgentSkills skills) {
        this.skills = skills;
        this.mcp=mcp;
        this.db = db;
        this.json = json;
        this.access = access;
        this.work = work;
        this.models = models;
        this.audit = audit;
    }

    private static final String BASE = """
            FROM groundedrun.agent_app a
            LEFT JOIN groundedrun.agent_app_release r ON r.app_id=a.id AND r.id=a.publication
            """;

    private State state(LibraryScope scope, UUID id, String lock) {
        return db.query("SELECT a.revision,a.draft_version,a.publication,r.version " + BASE
                + "WHERE a.library_id=? AND a.id=? " + lock,
                (rs,i) -> new State(rs.getObject(1,UUID.class),rs.getInt(2),
                        rs.getObject(3,UUID.class),rs.getObject(4,Integer.class)),scope.library(),id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(CONFLICT, "Agent 版本或发布状态已变化，请刷新后重试");
    }

    @Transactional
    Studio studio(LibraryScope scope) {
        work.fence(scope, OWNER);
        var policy = models.policy(scope.workspace());
        var library = db.queryForObject("SELECT name FROM groundedrun.library WHERE id=?",String.class,scope.library());
        var apps = db.query("SELECT a.id,v.definition->>'name',a.draft_version,r.version " + BASE + """
                JOIN groundedrun.agent_app_version v ON v.app_id=a.id AND v.version=a.draft_version
                WHERE a.library_id=? ORDER BY a.updated_at DESC,a.id
                """, (rs,i) -> new Summary(rs.getObject(1,UUID.class),rs.getString(2),rs.getInt(3),
                rs.getObject(4,Integer.class)),scope.library());
        var tools = mcp.available(scope).values().stream().map(t -> new Remote(t.alias(),t.provider(),t.name(),
                t.description(),t.role())).toList();
        return new Studio(library,new Binding(policy.provider(),policy.model(),policy.enabled()),apps,tools,List.copyOf(skills.available(scope).values()));
    }

    @Transactional
    List<Published> published(LibraryScope scope) {
        work.fence(scope, READER);
        var role = access.role(scope);
        var remote=mcp.available(scope);
        var activeSkills = skills.available(scope).keySet();
        // Only published metadata is visible to callers. Never expose draft names, prompts or variables.
        return db.query("SELECT a.id,a.publication,v.definition->>'name',v.version,v.definition->'tools',v.definition->'skills' " + BASE + """
                JOIN groundedrun.agent_app_version v ON v.app_id=a.id AND v.version=r.version
                WHERE a.library_id=? ORDER BY r.created_at DESC
                """, (rs,i) -> {
            String pinned = rs.getString(6);
            if (pinned != null && !activeSkills.containsAll(List.of(json.readValue(pinned, UUID[].class)))) return null;
            var names = List.of(json.readValue(rs.getString(5), String[].class));
            var external = names.stream().filter(remote::containsKey).map(remote::get)
                    .map(tool -> tool.provider() + " / " + tool.name()).toList();
            return new Published(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),
                    rs.getInt(4),names,external);
        },scope.library()).stream()
                .filter(java.util.Objects::nonNull)
                .filter(app -> app.tools.stream().allMatch(t -> AgentTool.named(t)
                        .map(local -> role.compareTo(local.role)>=0).orElseGet(() -> remote.containsKey(t))))
                .toList();
    }

    @Transactional
    Detail detail(LibraryScope scope, UUID id) {
        work.fence(scope, OWNER);
        var s = state(scope,id,"FOR SHARE OF a");
        var versions = db.query("""
                SELECT v.version,author,created_at,EXISTS(SELECT FROM groundedrun.agent_app_release r
                    WHERE r.app_id=v.app_id AND r.version=v.version)
                FROM groundedrun.agent_app_version v WHERE app_id=? ORDER BY version DESC
                """, (rs,i) -> new Version(rs.getInt(1),rs.getString(2),rs.getTimestamp(3).toInstant(),rs.getBoolean(4)),id);
        var releases = db.query("""
                SELECT action,version,actor,created_at FROM groundedrun.agent_app_release
                WHERE app_id=? ORDER BY created_at DESC
                """, (rs,i) -> new Release(rs.getString(1),rs.getObject(2,Integer.class),rs.getString(3),
                rs.getTimestamp(4).toInstant()),id);
        return new Detail(id,s.revision,s.draft,s.live,definition(id,s.draft),versions,releases);
    }

    @Transactional
    AgentDefinition history(LibraryScope scope, UUID id, int number) {
        work.fence(scope, OWNER);
        state(scope,id,"");
        return definition(id,number);
    }

    private AgentDefinition definition(UUID id, int version) {
        return db.query("SELECT definition FROM groundedrun.agent_app_version WHERE app_id=? AND version=?",
                (rs,i) -> json.readValue(rs.getString(1),AgentDefinition.class),id,version)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    private Authorization authorized(LibraryScope scope, AgentDefinition def, boolean running) {
        var policy = models.policy(scope.workspace());
        if (!policy.provider().equals(def.provider()) || !policy.model().equals(def.model()))
            throw new ResponseStatusException(CONFLICT,"工作空间已切换模型，请重新绑定并保存版本");
        if (running && !policy.enabled()) throw new ResponseStatusException(CONFLICT,"工作空间已停用模型");
        if (running && !models.ready(scope.workspace(),policy))
            throw new ResponseStatusException(CONFLICT,"模型未授权或密钥不可用，请联系空间管理员");
        var disabled = audit.disabled(scope);
        var role = access.role(scope);
        var selected=new LinkedHashMap<String,McpTools.Bound>();
        var available=def.tools().stream().anyMatch(n -> n.startsWith("mcp_")) ? mcp.available(scope) : Map.<String,McpTools.Bound>of();
        for (String name : def.tools()) {
            if (name.startsWith("mcp_")) {
                var binding=available.get(name);
                if (binding==null) throw new ResponseStatusException(FORBIDDEN,"MCP 工具不可用或未获授权");
                selected.put(name,binding);
                continue;
            }
            var tool = AgentTool.named(name).orElseThrow(() -> new ResponseStatusException(CONFLICT,"绑定工具已失效"));
            if (role.compareTo(tool.role)<0) throw new ResponseStatusException(FORBIDDEN,"没有使用绑定工具的权限");
            if (disabled.contains(name)) throw new ResponseStatusException(CONFLICT,"绑定工具已停用，请核对工具配置");
        }
        return new Authorization(Map.copyOf(selected), skills.bind(scope, def.skills()));
    }

    private void write(LibraryScope scope) {
        work.fence(scope,OWNER);
        // Serialize with the library's built-in tool switches in the same lock order.
        ManagementAudit.bindToolChange(db,scope.library());
    }

    @Transactional
    Detail save(LibraryScope scope, UUID id, UUID revision, AgentDefinition input) {
        write(scope);
        if (input == null) throw new ResponseStatusException(BAD_REQUEST);
        var def = input.checked();
        int next;
        if (id == null) {
            id = UUID.randomUUID();
            next = 1;
            db.update("INSERT INTO groundedrun.agent_app(id,library_id) VALUES(?,?)",id,scope.library());
        } else {
            var s = state(scope,id,"FOR UPDATE OF a");
            if (!s.revision.equals(revision)) throw stale();
            next = s.draft+1;
            db.update("""
                    UPDATE groundedrun.agent_app SET draft_version=?,revision=gen_random_uuid(),updated_at=clock_timestamp()
                    WHERE id=?
                    """, next,id);
        }
        authorized(scope,def,false);
        db.update("""
                INSERT INTO groundedrun.agent_app_version(app_id,version,definition,author) VALUES(?,?,?::jsonb,?)
                """,id,next,json.writeValueAsString(def),scope.username());
        return detail(scope,id);
    }

    @Transactional
    Detail release(LibraryScope scope, UUID id, UUID revision, Action action, Integer target) {
        write(scope);
        var s = state(scope,id,"FOR UPDATE OF a");
        if (!s.revision.equals(revision)) throw stale();
        if (action==null) throw new ResponseStatusException(BAD_REQUEST);
        switch (action) {
            case PUBLISH -> {
                if (target == null || target != s.draft) throw stale();
            }
            case ROLLBACK -> {
                if (target == null || !Boolean.TRUE.equals(db.queryForObject("""
                        SELECT EXISTS(SELECT FROM groundedrun.agent_app_release WHERE app_id=? AND version=?)
                        """, Boolean.class,id,target))) throw new ResponseStatusException(CONFLICT,"仅可回滚到已发布的版本");
            }
            case OFFLINE -> {
                if (target != null || s.live==null) throw stale();
            }
        }
        if (target != null) {
            if (target.equals(s.live)) throw new ResponseStatusException(CONFLICT,"该版本已上线");
            authorized(scope,definition(id,target),true);
        }
        var publication = db.queryForObject("""
                INSERT INTO groundedrun.agent_app_release(app_id,version,action,actor)
                VALUES(?,?,?,?) RETURNING id
                """, UUID.class,id,target,action.name(),scope.username());
        db.update("""
                UPDATE groundedrun.agent_app SET publication=?,revision=gen_random_uuid(),updated_at=clock_timestamp()
                WHERE id=?
                """, publication,id);
        // Personal context is consented to this exact release. Rollback also issues a new token.
        if (s.publication()!=null) db.update("DELETE FROM groundedrun.personal_memory WHERE app_id=? AND publication=?",
                id,s.publication());
        return detail(scope,id);
    }

    @Transactional
    Launch open(LibraryScope scope, Target target) {
        boolean debug = target.draftRevision != null;
        if (target.id == null || debug == (target.publication != null)) throw new ResponseStatusException(BAD_REQUEST);
        work.fence(scope,debug ? OWNER : READER);
        var s = state(scope,target.id,"FOR SHARE OF a");
        if (!debug && s.live == null) throw new ResponseStatusException(NOT_FOUND);
        var token = debug ? s.revision : s.publication;
        if (!token.equals(debug ? target.draftRevision : target.publication)) throw stale();
        int number = debug ? s.draft : s.live;
        var def = definition(target.id,number);
        return new Launch(target.id,number,token,debug,def,authorized(scope,def,true));
    }

    AgentSkills.Context context(LibraryScope scope, Launch app, String task) {
        return skills.load(scope, app.authorization.skills, task);
    }

    // Recheck before inference, tools and delivery. A rollback cannot resurrect an earlier run.
    void check(LibraryScope scope, Launch app, WorkspaceModels.Policy model) {
        var s = state(scope,app.id,"");
        if (app.debug) access.require(scope,OWNER);
        var def = app.definition;
        if (!app.token.equals(app.debug ? s.revision : s.publication)
                || !def.provider().equals(model.provider()) || !def.model().equals(model.model()))
            throw new WorkAccess.Revoked();
        try {
            if (!app.authorization.equals(authorized(scope,def,true))) throw new WorkAccess.Revoked();
        } catch (ResponseStatusException changed) {
            throw new WorkAccess.Revoked();
        }
    }
}
