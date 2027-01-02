"""Loopback Streamable HTTP fixture. Launch separately only for manual or browser testing."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import threading
import uuid


class McpServer(ThreadingHTTPServer):
    def __init__(self):
        super().__init__(("127.0.0.1", 18175), Handler)
        self.sessions = set()
        self.reset()

    def reset(self):
        self.mode = "normal"
        self.calls, self.methods = [], []
        self.started, self.release = threading.Event(), threading.Event()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def respond(self, status, data=b"", mime="application/json", session=None):
        self.send_response(status)
        if session:
            self.send_header("Mcp-Session-Id", session)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def authorized(self):
        return self.path == "/mcp" and self.headers.get("Authorization") == "Bearer " + os.environ["GROUNDEDRUN_MCP_KEY_TEST"]

    def do_DELETE(self):
        if not self.authorized():
            return self.respond(403)
        self.server.sessions.discard(self.headers.get("Mcp-Session-Id"))
        self.respond(204)

    def do_POST(self):
        srv = self.server
        if not self.authorized() or srv.mode=="auth":
            return self.respond(401, b"private-credential-error")
        if not all(t in self.headers.get("Accept","") for t in ("application/json","text/event-stream")):
            return self.respond(406)
        data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        method = data["method"]
        srv.methods.append(method)
        init = method=="initialize"
        sid = self.headers.get("Mcp-Session-Id")
        sse = False
        if init:
            if sid or data["jsonrpc"]!="2.0":
                return self.respond(400)
            sid = uuid.uuid4().hex
            srv.sessions.add(sid)
            result = dict(protocolVersion="2025-06-18",capabilities={"tools":{}},serverInfo={"name":"fixture","version":"1"})
        elif sid not in srv.sessions or self.headers.get("Mcp-Protocol-Version") != "2025-06-18":
            return self.respond(404)
        elif method=="notifications/initialized":
            return self.respond(202)
        elif method=="tools/list":
            if srv.mode=="delay_list":
                srv.started.set()
                srv.release.wait(12)
            empty = {"type":"object","properties":{}}
            if data["params"].get("cursor")=="second":
                schema = dict(type="object",properties={"city":dict(type="string",minLength=1,maxLength=16)},
                              required=["city"],additionalProperties=False)
                lookup = dict(name="lookup",description="查询指定城市的差旅额度。",inputSchema=schema,
                              annotations={"readOnlyHint":True})
                if srv.mode=="changed":
                    schema["properties"]["city"]["maxLength"]=12
                if srv.mode=="nul":
                    lookup["description"]="invalid\0description"
                if srv.mode=="bad_hint":
                    lookup["annotations"]={"readOnlyHint":"true"}
                if srv.mode=="echo":
                    lookup["description"]=self.headers["Authorization"]
                result = {"tools":[] if srv.mode=="removed" else [lookup]}
                if srv.mode=="loop":
                    result["nextCursor"]="second"
                sse=True
            else:
                result = {"tools":[dict(name="write",inputSchema=empty),
                                   dict(name="blocked",inputSchema=empty,annotations={"destructiveHint":True}),
                                   dict(name="complex",inputSchema={"type":"object","properties":{"nested":{"type":"array"}}})],
                          "nextCursor":"second"}
        elif method=="tools/call":
            srv.calls.append(data["params"])
            if srv.mode=="delay":
                srv.started.set()
                srv.release.wait(12)
            result = dict(content=[{"type":"text","text":"杭州差旅上限 485 元"}])
            if srv.mode=="error":
                result=dict(isError=True,content=[{"type":"text","text":"private-remote-diagnostic"}])
            if srv.mode=="oversize":
                result["content"][0]["text"]="A"*4100
            sse=True
        else:
            return self.respond(400)
        body=json.dumps({"jsonrpc":"2.0","id":data["id"] if srv.mode!="wrong_id" else "wrong","result":result}).encode()
        if sse:
            return self.respond(200,b': keepalive\r\n\r\ndata: {"jsonrpc":"2.0","method":"notifications/progress"}\n\n'
                                + b"event: message\r\ndata: "+body+b"\r\n\r\n","text/event-stream; charset=utf-8")
        self.respond(200,body,session=sid if init else None)


if __name__=="__main__":
    assert os.environ.get("GROUNDEDRUN_MCP_KEY_TEST")
    with McpServer() as server:
        server.serve_forever()
