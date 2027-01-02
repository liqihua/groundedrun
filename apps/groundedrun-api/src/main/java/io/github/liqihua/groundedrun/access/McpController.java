package io.github.liqihua.groundedrun.access;

import io.github.liqihua.groundedrun.mcp.McpRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.function.Supplier;

@RestController
@RequestMapping("/tenants/{tenantId}/workspaces/{workspaceId}/mcp")
class McpController {
    record Register(String provider) {}
    record Revision(UUID revision) {}
    record Toggle(UUID revision,Boolean enabled) {}
    record Grant(UUID revision,UUID libraryId,LibraryAccess.Role role) {}
    record Probe(int tools) {}

    private final TenantAccess access;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final McpRegistry registry;

    McpController(TenantAccess access,JdbcTemplate db,TransactionTemplate tx,McpRegistry registry) {
        this.access=access;
        this.db=db;
        this.tx=tx;
        this.registry=registry;
    }

    private <T> T authorized(UUID tenant,UUID space,String actor,boolean write,Supplier<T> action) {
        return tx.execute(status -> {
            if (write) access.lock(tenant,false);
            else if (db.queryForList("SELECT id FROM groundedrun.tenant WHERE id=? AND active FOR SHARE",
                    UUID.class,tenant).isEmpty()) throw TenantAccess.missing();
            if (access.workspaceRole(tenant,space,actor)!=TenantAccess.WorkspaceRole.WORKSPACE_ADMIN)
                throw TenantAccess.forbidden();
            return action.get();
        });
    }

    private McpRegistry.Directory change(UUID tenant,UUID space,String actor,Runnable mutation) {
        return authorized(tenant,space,actor,true,()->{
            mutation.run();
            return registry.directory(space,actor);
        });
    }

    @GetMapping
    McpRegistry.Directory directory(@RequestAttribute("account") String user,@PathVariable UUID tenantId,
                                    @PathVariable UUID workspaceId) {
        return authorized(tenantId,workspaceId,user,false,()->registry.directory(workspaceId,user));
    }

    @PostMapping
    @ManagementChange("MCP_REGISTER")
    McpRegistry.Directory register(@RequestAttribute("account") String user,@PathVariable UUID tenantId,
                                   @PathVariable UUID workspaceId,@RequestBody Register form) {
        authorized(tenantId,workspaceId,user,false,()->null);
        var scan=registry.discover(workspaceId,form.provider());
        return change(tenantId,workspaceId,user,()->registry.save(tenantId,workspaceId,null,null,scan));
    }

    @PostMapping("/{server}/test")
    Probe test(@RequestAttribute("account") String user,@PathVariable UUID tenantId,@PathVariable UUID workspaceId,
               @PathVariable UUID server,@RequestBody Revision form) {
        Supplier<String> provider=()->registry.provider(workspaceId,server,form.revision());
        var id=authorized(tenantId,workspaceId,user,false,provider);
        var scan=registry.discover(workspaceId,id);
        authorized(tenantId,workspaceId,user,false,provider);
        return new Probe(scan.tools().size());
    }

    @PostMapping("/{server}/sync")
    @ManagementChange("MCP_SYNC")
    McpRegistry.Directory sync(@RequestAttribute("account") String user,@PathVariable UUID tenantId,
                               @PathVariable UUID workspaceId,@PathVariable UUID server,@RequestBody Revision form) {
        var id=authorized(tenantId,workspaceId,user,false,()->registry.provider(workspaceId,server,form.revision()));
        var scan=registry.discover(workspaceId,id);
        return change(tenantId,workspaceId,user,()->registry.save(tenantId,workspaceId,server,form.revision(),scan));
    }

    @PutMapping("/{server}")
    @ManagementChange("MCP_STATE")
    McpRegistry.Directory toggle(@RequestAttribute("account") String user,@PathVariable UUID tenantId,
                                 @PathVariable UUID workspaceId,@PathVariable UUID server,@RequestBody Toggle form) {
        return change(tenantId,workspaceId,user,()->registry.toggle(workspaceId,server,form.revision(),form.enabled()));
    }

    @DeleteMapping("/{server}")
    @ManagementChange("MCP_REMOVE")
    McpRegistry.Directory remove(@RequestAttribute("account") String user,@PathVariable UUID tenantId,
                                 @PathVariable UUID workspaceId,@PathVariable UUID server,@RequestParam UUID revision) {
        return change(tenantId,workspaceId,user,()->registry.remove(workspaceId,server,revision));
    }

    @PutMapping("/{server}/tools/{tool}/grant")
    @ManagementChange("MCP_GRANT")
    McpRegistry.Directory grant(@RequestAttribute("account") String user,@PathVariable UUID tenantId,
                                @PathVariable UUID workspaceId,@PathVariable UUID server,@PathVariable UUID tool,
                                @RequestBody Grant form) {
        return change(tenantId,workspaceId,user,()->registry.grant(tenantId,workspaceId,server,form.revision(),tool,
                form.libraryId(),form.role(),user));
    }
}
