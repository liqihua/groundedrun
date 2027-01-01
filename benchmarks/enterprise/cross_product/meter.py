"""A loopback-only streaming bridge for counting Ollama chat requests. No prompts or outputs are stored."""
import argparse
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading

lock = threading.Lock()
calls = []


class Meter(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path != "/counts":
            return self.send_error(404)
        with lock:
            data = json.dumps(calls).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        limit = 8_388_608
        if self.path != "/api/chat":
            return self.send_error(404)
        if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
            body = bytearray()
            while True:
                size = int(self.rfile.readline(128).split(b";")[0], 16)
                if not 0 <= size <= limit - len(body):
                    return self.send_error(413)
                body.extend(self.rfile.read(size))
                if self.rfile.read(2) != b"\r\n":
                    return self.send_error(400)
                if not size:
                    break
        else:
            size = int(self.headers.get("Content-Length", 0))
            if not 0 < size <= limit:
                return self.send_error(413)
            body = self.rfile.read(size)
        call = {}
        with lock:
            calls.append(call)
        upstream = http.client.HTTPConnection("127.0.0.1", 11434, timeout=120)
        try:
            upstream.request("POST", "/api/chat", body=body, headers={"Content-Type": "application/json"})
            response = upstream.getresponse()
            self.send_response(response.status)
            self.send_header("Content-Type", response.getheader("Content-Type"))
            self.end_headers()
            for line in response:
                if line.strip():
                    obj = json.loads(line)
                    if obj.get("done"):
                        with lock:
                            call.update(model=obj.get("model"), input=obj.get("prompt_eval_count"),
                                        output=obj.get("eval_count"))
                self.wfile.write(line)
                self.wfile.flush()
        finally:
            upstream.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, required=True)
    ThreadingHTTPServer(("127.0.0.1", parser.parse_args().port), Meter).serve_forever()
