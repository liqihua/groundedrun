"""Isolated end-to-end MCP management, permissions and Spring AI tool calling tests."""
from concurrent.futures import ThreadPoolExecutor
from http.server import ThreadingHTTPServer
import os
import threading
import unittest

from check_rewrite_fallback import OllamaStub
from check_tenant_upgrade import login
from mcp_fixture import McpServer
from test_agent_apps import ROOT
from test_agent_stream import RUNS, stream
from test_tenant_access import Company, account, request_status


@unittest.skipUnless(os.getenv("GROUNDEDRUN_TEST_MCP")=="1" and os.getenv("GROUNDEDRUN_TEST_MULTI_TENANT")=="1",
                     "requires disposable MCP and model fixtures")
class McpTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.platform=login("admin")
        cls.name,cls.admin=account(cls.platform.base)
        cls.user,cls.reader=account(cls.platform.base)
        cls.mcp=McpServer()
        cls.model=ThreadingHTTPServer(("127.0.0.1",18173),OllamaStub)
        for server in [cls.mcp,cls.model]:
            threading.Thread(target=server.serve_forever,daemon=True).start()
            cls.addClassCleanup(server.server_close)
            cls.addClassCleanup(server.shutdown)

    def setUp(self):
        self.mcp.reset()
        self.addCleanup(self.mcp.release.set)
        self.model.requests,self.model.replies=[],[]
        self.org=Company(self.platform,self.name,self.admin)
        self.org.invite(self.user)
        self.lib=self.org.library
        self.ws=self.org.path+"/workspaces/"+self.org.workspace
        self.root=self.ws+"/mcp"
        initial=self.admin.call(self.ws+"/models")["policy"]
        self.admin.call(self.ws+"/models",method="PUT",data=dict(initial,provider="lab",model="demo"))
        self.update(self.admin.call(self.root,method="POST",data=dict(provider="handbook")))

    def update(self,directory):
        self.server=directory["servers"][0]
        self.rev=self.server["revision"]
        self.path=self.root+"/"+self.server["id"]
        self.tool=next((t for t in self.server["tools"] if t["name"]=="lookup"),None)

    def operation(self,path,method="POST",status=200,**data):
        result=self.admin.call(self.path+path,method=method,status=status,data=dict(revision=self.rev,**data))
        if status==200 and "servers" in result:
            self.update(result)
        return result

    def grant(self,role="READER",status=200,lib=None,tool=None):
        self.operation("/tools/"+(tool or self.tool)["id"]+"/grant",method="PUT",
                       libraryId=lib or self.lib,role=role,status=status)

    def publish(self,role="READER"):
        self.grant(role)
        self.form=dict(name="MCP 出差助手",tools=[self.tool["alias"]],model="demo",provider="lab",
                       prompt="使用差旅工具查询杭州。",variables={})
        self.app=self.admin.call(ROOT,method="POST",data=self.form,library=self.lib,status=201)
        self.admin.call(ROOT+"/"+self.app["id"]+"/releases",library=self.lib,method="POST",data=dict(
            action="PUBLISH",version=1,revision=self.app["revision"]))
        item=self.admin.call(ROOT,library=self.lib)[0]
        self.assertEqual(["handbook / lookup"],item["externalTools"])
        self.target={k:item[k] for k in ["id","publication"]}

    def run_agent(self,arguments=None):
        args={"city":"杭州"} if arguments is None else arguments
        call=dict(role="assistant",content="",tool_calls=[dict(function=dict(name=self.tool["alias"],arguments=args))])
        self.model.replies=[(True,call,(50,10)),(True,"完成",(60,4))]
        return list(stream(self.reader,self.lib,"杭州的差旅额度？",app=self.target))

    def test_memory_forbidden_for_external_tools(self):
        self.publish()
        path = "/chat/memories?appId={id}&publication={publication}".format(**self.target)
        self.reader.call(path, library=self.lib, status=400)
        self.reader.call(RUNS, library=self.lib, method="POST", status=400,
                         data=dict(task="杭州的差旅额度？", app=self.target, memory=True))
        self.assertNotIn("tools/call", self.mcp.methods)

    def test_registration_discovery_and_protocol(self):
        self.assertEqual(["initialize","notifications/initialized","tools/list","tools/list"],self.mcp.methods)
        state=self.admin.call(self.root)
        self.assertEqual(["handbook"],[p["id"] for p in state["providers"]])
        self.assertEqual(4,len(self.server["tools"]))
        self.assertEqual(4,self.operation("/test")["tools"])
        self.assertEqual([],self.tool["grants"])
        self.assertIsNone(self.tool["blocked"])
        for tool in self.server["tools"]:
            if tool!=self.tool:
                self.assertTrue(tool["blocked"])
                self.grant(tool=tool,status=409)
        self.assertEqual([],self.admin.call(ROOT+"/manage",library=self.lib)["remote"])
        for form,status in [(dict(provider="private"),404),(dict(provider="handbook",url="https://example.org"),400)]:
            self.admin.call(self.root,method="POST",data=form,status=status)
        self.assertEqual(403,request_status(self.admin,self.root,"POST",dict(provider="handbook")))
        self.assertNotIn("127.0.0.1",str(state))
        self.assertNotIn("GROUNDEDRUN_MCP_",str(state))
        self.assertNotIn(os.environ["GROUNDEDRUN_MCP_KEY_TEST"],str(state))

    def test_agent_dispatch_and_audit(self):
        self.publish()
        events=self.run_agent()
        self.assertEqual("done",events[-1][0],events)
        report=events[-1][1]
        self.assertEqual("completed",report["status"],report)
        self.assertEqual([dict(name="lookup",arguments={"city":"杭州"})],self.mcp.calls)
        self.assertIn("485",str(report["steps"]))
        self.assertNotIn("485 元",str(self.model.requests))
        self.assertEqual([self.tool["alias"]],[t["function"]["name"] for t in self.model.requests[0]["tools"]])
        run=self.reader.call(RUNS+"/"+report["runId"],library=self.lib)
        self.assertEqual("ok",run["steps"][0]["status"])
        self.assertGreaterEqual(run["steps"][0]["durationMs"],0)
        self.assertNotIn("杭州",str(run))
        self.assertNotIn("485 元",str(run))
        audit=self.admin.call(self.org.path+"/audit?action=MCP_GRANT&result=SUCCESS")
        self.assertEqual(1,len(audit["items"]))
        self.assertEqual(self.lib,audit["items"][0]["libraryId"])
        self.assertNotIn(os.environ["GROUNDEDRUN_MCP_KEY_TEST"],str(audit))
        self.assertEqual(2,self.admin.call(self.ws+"/models/usage")["totals"]["calls"])

    def test_cross_workspace_and_roles(self):
        self.publish("EDITOR")
        self.reader.call(self.root,status=403)
        self.reader.call(self.path+"/test",method="POST",data=dict(revision=self.rev),status=403)
        self.reader.call(self.path+"/tools/"+self.tool["id"]+"/grant",method="PUT",
                         data=dict(libraryId=self.lib,revision=self.rev,role="READER"),status=403)
        self.assertEqual([],self.reader.call(ROOT,library=self.lib))
        task=dict(task="额度",app=self.target)
        self.reader.call(RUNS,library=self.lib,method="POST",data=task,status=403)
        self.org.grant(self.user,"EDITOR")
        self.assertEqual(1,len(self.reader.call(ROOT,library=self.lib)))
        self.org.grant(self.user,"READER")
        spaces=self.org.path+"/workspaces"
        wid=self.admin.call(spaces,method="POST",status=201,data=dict(name="乙",administrator=self.name))["id"]
        other=self.admin.call("/libraries?tenantId="+self.org.id+"&workspaceId="+wid,
                              method="POST",status=201,data={"name":"乙手册"})["id"]
        peer=Company(self.platform,self.name,self.admin)
        self.admin.call(self.root.replace(self.org.id,peer.id),status=404)
        self.admin.call(self.path.replace(self.org.workspace,wid)+"/sync",method="POST",
                        data=dict(revision=self.rev),status=404)
        for library in [peer.library,other]:
            self.grant(lib=library,status=404)
            # Match the other space's own model so the rejection tests the foreign tool.
            model=self.admin.call(ROOT+"/manage",library=library)["binding"]
            local=dict(self.form,provider=model["provider"],model=model["model"])
            self.admin.call(ROOT,library=library,method="POST",data=local,status=403)
            self.admin.call(RUNS,library=library,method="POST",data=task,status=404)
        sibling=self.admin.call("/libraries"+self.org.query,method="POST",status=201,data={"name":"丙库"})["id"]
        self.admin.call(ROOT,library=sibling,method="POST",data=self.form,status=403)
        self.assertEqual([],self.mcp.calls)
        self.assertEqual([],self.model.requests)

    def test_revoke_disable_remove_and_optimistic_lock(self):
        stale=self.rev
        self.publish()
        self.admin.call(self.path,method="PUT",status=409,data=dict(revision=stale,enabled=False))
        self.grant(None)
        self.assertEqual([],self.reader.call(ROOT,library=self.lib))
        self.grant()
        self.admin.call(self.path+"?revision="+self.rev,method="DELETE",status=409)
        self.operation("",method="PUT",enabled=False)
        self.grant(status=409)
        self.reader.call(RUNS,method="POST",library=self.lib,status=403,data=dict(task="额度",app=self.target))
        self.assertEqual([],self.model.requests)
        after=self.admin.call(self.path+"?revision="+self.rev,method="DELETE")
        self.assertEqual([],after["servers"])
        self.assertEqual([],self.admin.call(ROOT+"/manage",library=self.lib)["remote"])

    def test_discovery_is_atomic_and_changed_schema_invalidates_grants(self):
        self.publish()
        before=self.tool
        self.operation("/sync")
        self.assertEqual(before,self.tool)
        for mode in ("loop","auth","wrong_id","echo","nul","bad_hint"):
            self.mcp.mode=mode
            failure=self.operation("/sync",status=502)
            self.assertNotIn("private-credential-error",str(failure))
            self.assertNotIn(os.environ["GROUNDEDRUN_MCP_KEY_TEST"],str(failure))
            self.assertEqual(self.server,self.admin.call(self.root)["servers"][0])
        self.mcp.mode="changed"
        report=self.run_agent()[-1][1]
        self.assertEqual("changed",report["steps"][0]["status"])
        self.assertEqual([],self.mcp.calls)
        self.operation("/sync")
        self.assertNotEqual(before["id"],self.tool["id"])
        self.assertEqual([],self.tool["grants"])
        self.grant()
        self.assertEqual([],self.reader.call(ROOT,library=self.lib))
        self.mcp.mode="removed"
        self.operation("/sync")
        self.assertIsNone(self.tool)
        self.assertEqual([],self.admin.call(ROOT+"/manage",library=self.lib)["remote"])

    def test_rejects_invalid_arguments_before_network(self):
        self.publish()
        count=len(self.mcp.methods)
        for args in [{},{"city":42},{"city":"x"*17},{"city":"杭州","tenantId":self.org.id}]:
            result=self.run_agent(args)[-1][1]
            self.assertEqual("invalid",result["steps"][0]["status"],result)
        self.assertEqual(count,len(self.mcp.methods))

    def test_failure_and_large_result_are_not_exposed(self):
        self.publish()
        for mode,status in [("error","remote_error"),("oversize","unsupported_result")]:
            self.mcp.mode=mode
            events=self.run_agent()
            step=events[-1][1]["steps"][0]
            self.assertEqual(status,step["status"])
            self.assertEqual([],step["items"])
            self.assertNotIn("private-remote-diagnostic",str((events,self.model.requests)))

    def test_timeout_is_audited(self):
        self.publish()
        self.mcp.mode="delay"
        try:
            report=self.run_agent()[-1][1]
        finally:
            self.mcp.release.set()
        self.assertEqual("timeout",report["steps"][0]["status"])
        run=self.reader.call(RUNS+"/"+report["runId"],library=self.lib)
        self.assertEqual("timeout",run["steps"][0]["status"])
        self.assertEqual(1,len(self.mcp.calls))

    def test_withdraw_while_in_flight_and_regrant(self):
        self.publish()
        self.mcp.mode="delay"
        with ThreadPoolExecutor(max_workers=1) as pool:
            future=pool.submit(self.run_agent)
            try:
                self.assertTrue(self.mcp.started.wait(6))
                self.grant(None)
                self.grant()
            finally:
                self.mcp.release.set()
            events=future.result()
        self.assertEqual("failed",events[-1][0])
        self.assertNotIn("485 元",str(events))
        self.assertEqual(1,len(self.model.requests))
        run=self.reader.call(RUNS+"/"+events[0][1]["runId"],library=self.lib)
        self.assertEqual("blocked",run["run"]["status"])

    def test_disable_during_discovery_blocks_dispatch(self):
        self.publish()
        self.mcp.mode="delay_list"
        with ThreadPoolExecutor(max_workers=1) as pool:
            future=pool.submit(self.run_agent)
            try:
                self.assertTrue(self.mcp.started.wait(6))
                self.operation("",method="PUT",enabled=False)
            finally:
                self.mcp.release.set()
            events=future.result()
        self.assertEqual("failed",events[-1][0])
        self.assertEqual([],self.mcp.calls)
        self.assertEqual(1,len(self.model.requests))

    def test_revoked_admin_cannot_commit_pending_sync(self):
        self.org.enroll(self.user,"WORKSPACE_ADMIN")
        self.mcp.mode="delay_list"
        with ThreadPoolExecutor(max_workers=1) as pool:
            future=pool.submit(self.reader.call,self.path+"/sync",method="POST",data=dict(revision=self.rev),status=403)
            try:
                self.assertTrue(self.mcp.started.wait(6))
                self.org.enroll(self.user,"WORKSPACE_MEMBER")
            finally:
                self.mcp.release.set()
            future.result()
        self.assertEqual(self.rev,self.admin.call(self.root)["servers"][0]["revision"])
