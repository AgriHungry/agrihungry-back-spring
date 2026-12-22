"""SCRUM-38 격리 점검 전용 가짜 R2(S3 path-style의 PUT·GET·DELETE만). 실제 R2의 동작을 증명하지 않는다.

객체는 메모리에만 둔다. 서명은 검증하지 않고, Authorization에 든 access key id가 기대값인지만 본다(아니면 403).
로그에는 메서드·경로·상태만 남긴다(헤더 출력 없음).
"""

import os
import ssl
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

EXPECTED = os.environ["EXPECTED_ACCESS_KEY"]
OBJECTS: dict[str, tuple[bytes, str]] = {}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, status, body=b"", content_type="application/xml", extra=()):
        self.send_response(status)
        for name, value in extra:
            self.send_header(name, value)
        if status != 204:
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if status != 204:
            self.wfile.write(body)
        print(f"{self.command} {self.path.split('?')[0]} {status} objects={len(OBJECTS)}", flush=True)

    def error(self, status, code):
        self.reply(status, f"<Error><Code>{code}</Code><Message>{code}</Message></Error>".encode())

    def authorized(self):
        return f"Credential={EXPECTED}/" in self.headers.get("Authorization", "")

    def key(self):
        return self.path.split("?")[0].lstrip("/")

    def do_PUT(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if not self.authorized():
            return self.error(403, "AccessDenied")
        OBJECTS[self.key()] = (body, self.headers.get("Content-Type", ""))
        self.reply(200, extra=[("ETag", '"fake"')])

    def do_GET(self):
        if not self.authorized():
            return self.error(403, "AccessDenied")
        if self.key() not in OBJECTS:
            return self.error(404, "NoSuchKey")
        body, content_type = OBJECTS[self.key()]
        self.reply(200, body, content_type)

    def do_DELETE(self):
        if not self.authorized():
            return self.error(403, "AccessDenied")
        OBJECTS.pop(self.key(), None)
        self.reply(204)


server = ThreadingHTTPServer(("0.0.0.0", 9443), Handler)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain("/srv/server.crt", "/srv/server.key")
server.socket = context.wrap_socket(server.socket, server_side=True)
print("fake r2 ready", flush=True)
server.serve_forever()
