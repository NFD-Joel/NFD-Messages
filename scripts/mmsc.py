"""Kleines MMS-Zentrum für den Test: nimmt eine MMS an, bestätigt sie und gibt sie als empfangene wieder heraus."""
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

last = b""

class H(BaseHTTPRequestHandler):
    def answer(self, data):
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.wap.mms-message")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        global last
        if "chunked" in self.headers.get("Transfer-Encoding", ""):
            body = b""
            while n := int(self.rfile.readline(), 16):
                body += self.rfile.read(n)
                self.rfile.readline()
            self.rfile.readline()
        else:
            body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        print("MMSC POST", len(body), body[:2].hex(), dict(self.headers), flush=True)
        if body[:2] == b"\x8c\x80":
            last = body
            tid = body[3:body.index(0, 3)]
            self.answer(b"\x8c\x81\x98" + tid + b"\x00\x8d\x92\x92\x80\x8bserver-1\x00")
        else:
            self.answer(b"")

    def do_GET(self):
        print("MMSC GET", self.path, flush=True)
        self.answer(last[:1] + b"\x84" + last[2:])

    def log_message(self, *a):
        pass

HTTPServer(("0.0.0.0", int(sys.argv[1])), H).serve_forever()
