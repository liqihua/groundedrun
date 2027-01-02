package io.github.liqihua.groundedrun.mcp;

import io.github.liqihua.groundedrun.access.LibraryAccess.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

/** Management mutations run under the controller's tenant lock. Discovery never holds a DB connection. */
@Service
public class McpRegistry {
    public record Library(UUID id, String name) {}
    public record Grant(UUID libraryId, Role role) {}
    public record Tool(UUID id, String name, String alias, String description, JsonNode inputSchema,
                       String blocked, List<Grant> grants) {}
    public record Server(UUID id, String provider, boolean enabled, UUID revision, Instant syncedAt,
                         boolean ready, List<Tool> tools) {}
    public record Directory(List<McpCatalog.Option> providers, List<Library> libraries, List<Server> servers) {}
    public record Scan(String provider, String binding, List<McpSpec> tools) {}
    private record Row(UUID id, String provider, boolean enabled, UUID revision, Instant syncedAt, String binding) {}

    private final McpCatalog catalog;
    private final McpClient client;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    McpRegistry(McpCatalog catalog, McpClient client, JdbcTemplate db, ObjectMapper json) {
        this.catalog=catalog;
        this.client=client;
        this.db=db;
        this.json=json;
    }

    static String alias(String name, UUID id) {
        String slug = name.replaceAll("[^A-Za-z0-9_]","_");
        return "mcp_"+slug.substring(0,Math.min(slug.length(),24))+"_"+id.toString().replace("-","");
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(NOT_FOUND,"找不到 MCP 服务或工具");
    }

    private static ResponseStatusException stale() {
        return new ResponseStatusException(CONFLICT,"MCP 配置已变化，请重新加载");
    }

    private List<Row> rows(UUID workspace, UUID server) {
        return db.query("""
                SELECT id,provider,enabled,revision,synced_at,binding FROM groundedrun.mcp_server
                WHERE workspace_id=? AND (?::uuid IS NULL OR id=?) ORDER BY provider
                """,(r,i) -> new Row(r.getObject(1,UUID.class),r.getString(2),r.getBoolean(3),
                r.getObject(4,UUID.class),r.getTimestamp(5).toInstant(),r.getString(6)),workspace,server,server);
    }

    private Row current(UUID space,UUID server,UUID revision) {
        var row=rows(space,server).stream().findFirst().orElseThrow(McpRegistry::missing);
        if (!row.revision.equals(revision)) throw stale();
        return row;
    }

    private Map<UUID,McpSpec> specs(UUID server) {
        var tools=new LinkedHashMap<UUID,McpSpec>();
        db.query("SELECT id,spec FROM groundedrun.mcp_tool WHERE server_id=? ORDER BY name",r -> {
            tools.put(r.getObject(1,UUID.class),json.readValue(r.getString(2),McpSpec.class));
        },server);
        return tools;
    }

    public Directory directory(UUID space, String actor) {
        var libraries = db.query("""
                SELECT l.id,l.name FROM groundedrun.library l JOIN groundedrun.active_library_member m
                ON m.library_id=l.id AND m.username=? WHERE l.workspace_id=? ORDER BY l.name,l.id
                """,(r,i)->new Library(r.getObject(1,UUID.class),r.getString(2)),actor,space);
        var grants=new HashMap<UUID,List<Grant>>();
        db.query("SELECT tool_id,library_id,role FROM groundedrun.mcp_grant WHERE workspace_id=? ORDER BY library_id",r -> {
            grants.computeIfAbsent(r.getObject(1,UUID.class),k->new ArrayList<>())
                    .add(new Grant(r.getObject(2,UUID.class),Role.valueOf(r.getString(3))));
        },space);
        var servers=new ArrayList<Server>();
        for (var row : rows(space,null)) {
            var endpoint=catalog.find(space,row.provider);
            boolean ready=endpoint!=null && endpoint.ready() && row.binding.equals(endpoint.binding());
            var tools=new ArrayList<Tool>();
            specs(row.id).forEach((id,s)->tools.add(new Tool(id,s.name(),alias(s.name(),id),s.description(),
                    s.inputSchema(),ready ? s.blocked(endpoint) : "服务授权、地址或凭据已变更",grants.getOrDefault(id,List.of()))));
            servers.add(new Server(row.id,row.provider,row.enabled,row.revision,row.syncedAt,ready,tools));
        }
        return new Directory(catalog.options(space),libraries,servers);
    }

    public String provider(UUID space, UUID server, UUID revision) {
        var row=current(space,server,revision);
        var endpoint=catalog.find(space,row.provider);
        if (endpoint==null || !row.binding.equals(endpoint.binding()))
            throw new ResponseStatusException(CONFLICT,"服务地址或授权已变化，请移除后重新注册");
        return row.provider;
    }

    public Scan discover(UUID space,String provider) {
        var endpoint=catalog.find(space,provider);
        if (endpoint==null) throw missing();
        if (!endpoint.ready()) throw new ResponseStatusException(CONFLICT,"服务凭据不可用");
        try {
            return new Scan(provider,endpoint.binding(),client.discover(endpoint));
        } catch (McpClient.Failure error) {
            throw new ResponseStatusException(BAD_GATEWAY,"MCP 连接或工具发现失败（"+error.code+"）");
        }
    }

    public void save(UUID tenant, UUID space, UUID server, UUID revision, Scan scan) {
        if (server==null) {
            server=db.query("""
                    INSERT INTO groundedrun.mcp_server(tenant_id,workspace_id,provider,binding)
                    VALUES(?,?,?,?) ON CONFLICT DO NOTHING RETURNING id
                    """,(r,i)->r.getObject(1,UUID.class),tenant,space,scan.provider,scan.binding)
                    .stream().findFirst().orElseThrow(McpRegistry::stale);
        } else {
            if (!provider(space,server,revision).equals(scan.provider)) throw stale();
            db.update("UPDATE groundedrun.mcp_server SET revision=gen_random_uuid(),synced_at=clock_timestamp() WHERE id=?",server);
        }
        var pending=new LinkedHashMap<String,McpSpec>();
        for (var spec:scan.tools) pending.put(spec.name(),spec);
        for (var old:specs(server).entrySet()) {
            var spec=old.getValue();
            if (spec.equals(pending.get(spec.name()))) pending.remove(spec.name());
            else db.update("DELETE FROM groundedrun.mcp_tool WHERE id=?",old.getKey());
        }
        for (var spec:pending.values()) db.update("""
                INSERT INTO groundedrun.mcp_tool(workspace_id,server_id,name,spec) VALUES(?,?,?,?::jsonb)
                """,space,server,spec.name(),json.writeValueAsString(spec));
    }

    public void toggle(UUID space, UUID server, UUID revision, Boolean enabled) {
        current(space,server,revision);
        if (enabled==null) throw new ResponseStatusException(BAD_REQUEST);
        if (enabled) provider(space,server,revision);
        db.update("UPDATE groundedrun.mcp_server SET enabled=?,revision=gen_random_uuid() WHERE id=?",enabled,server);
    }

    public void remove(UUID space, UUID server, UUID revision) {
        if (current(space,server,revision).enabled)
            throw new ResponseStatusException(CONFLICT,"请先停用服务再移除");
        db.update("DELETE FROM groundedrun.mcp_server WHERE id=?",server);
    }

    public void grant(UUID tenant,UUID space,UUID server,UUID revision,UUID tool,UUID library,Role role, String actor) {
        var row=current(space,server,revision);
        var spec=specs(server).get(tool);
        if (spec==null || library==null) throw missing();
        if (role==null) {
            if (db.update("DELETE FROM groundedrun.mcp_grant WHERE tool_id=? AND library_id=?",tool,library)==0)
                throw missing();
        } else {
            if (!Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT FROM groundedrun.active_library_member WHERE workspace_id=? AND library_id=? AND username=?)
                    """,Boolean.class,space,library,actor))) throw missing();
            var endpoint=catalog.find(space,provider(space,server,revision));
            if (!row.enabled || !endpoint.ready() || spec.blocked(endpoint)!=null)
                throw new ResponseStatusException(CONFLICT,"服务或工具未获准使用");
            db.update("""
                    INSERT INTO groundedrun.mcp_grant(tenant_id,workspace_id,library_id,tool_id,role)
                    VALUES(?,?,?,?,?) ON CONFLICT (tool_id,library_id)
                    DO UPDATE SET role=excluded.role,grant_id=gen_random_uuid()
                    """,tenant,space,library,tool,role.name());
        }
        db.update("UPDATE groundedrun.mcp_server SET revision=gen_random_uuid() WHERE id=?",server);
    }
}
