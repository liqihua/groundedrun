package io.github.liqihua.groundedrun.mcp;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.WorkAccess;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class McpTools {
    public record Bound(String alias, String provider, String name, String description, JsonNode schema,
                        LibraryAccess.Role role, UUID grant, UUID revision) {}
    public record Result(String status,String message,String text) {}

    private final JdbcTemplate db;
    private final McpClient client;
    private final McpCatalog catalog;
    private final ObjectMapper json;
    private final LibraryAccess access;

    McpTools(JdbcTemplate db,McpClient client,McpCatalog catalog,ObjectMapper json,LibraryAccess access) {
        this.db=db;
        this.client=client;
        this.catalog=catalog;
        this.json=json;
        this.access=access;
    }

    public Map<String,Bound> available(LibraryScope scope) {
        var role=access.role(scope);
        var result=new LinkedHashMap<String,Bound>();
        db.query("""
                SELECT t.id,t.spec,s.provider,s.binding,s.revision,g.role,g.grant_id
                FROM groundedrun.mcp_grant g JOIN groundedrun.mcp_tool t ON t.id=g.tool_id
                JOIN groundedrun.mcp_server s ON s.id=t.server_id
                WHERE g.tenant_id=? AND g.workspace_id=? AND g.library_id=? AND s.enabled
                ORDER BY s.provider,t.name
                """, r -> {
            var required=LibraryAccess.Role.valueOf(r.getString("role"));
            String provider=r.getString("provider");
            var endpoint=catalog.find(scope.workspace(),provider);
            if (role.compareTo(required)<0 || endpoint==null || !endpoint.ready()
                    || !endpoint.binding().equals(r.getString("binding"))) return;
            var spec=json.readValue(r.getString("spec"),McpSpec.class);
            if (spec.blocked(endpoint)!=null) return;
            String alias=McpRegistry.alias(spec.name(),r.getObject("id",UUID.class));
            result.put(alias,new Bound(alias,provider,spec.name(),spec.description(),spec.inputSchema(),required,
                    r.getObject("grant_id",UUID.class),r.getObject("revision",UUID.class)));
        },scope.tenant(),scope.workspace(),scope.library());
        return result;
    }

    public Result execute(LibraryScope scope,Bound binding, String raw, Runnable guard) {
        JsonNode args;
        var spec=new McpSpec(binding.name,binding.description,binding.schema,false);
        var invalid=new Result("invalid","参数不符合 MCP 工具定义。",null);
        if (raw==null || raw.length()>4096) return invalid;
        try {
            args=json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(raw);
            if (!spec.accepts(args)) return invalid;
        } catch (tools.jackson.core.JacksonException malformed) {
            return invalid;
        }
        guard.run();
        var endpoint=catalog.find(scope.workspace(),binding.provider);
        if (endpoint==null || !binding.equals(available(scope).get(binding.alias))) throw new WorkAccess.Revoked();
        try {
            String text=client.call(endpoint,spec,args,guard);
            guard.run();
            return new Result("ok",binding.provider+" / "+binding.name+" 返回了外部查询结果。",text);
        } catch (McpClient.Failure e) {
            String message=switch(e.code) {
                case "changed" -> "远端工具定义已变化，请重新发现工具并核对授权。";
                case "invalid" -> "工具参数无效。";
                case "timeout" -> "MCP 请求超时。";
                case "unsupported_result" -> "MCP 结果不是可显示的文本或超过长度上限。";
                case "auth_failed" -> "MCP 服务认证失败。";
                default -> "MCP 服务调用失败，请联系空间管理员。";
            };
            return new Result(e.code,message,null);
        }
    }
}
