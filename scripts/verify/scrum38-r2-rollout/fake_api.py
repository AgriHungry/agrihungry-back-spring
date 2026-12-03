"""SCRUM-38 offline_test.sh 전용: smoke-profile-image.sh가 부르는 경로만 흉내 낸 가짜 HTTPS API. 실제 앱의 동작을 증명하지 않는다.

FAULT로 결함을 하나 넣어 스크립트가 잡는지 본다:
  upload503  업로드가 503
  stale      교체·해제 뒤에도 이전 URL이 200
  corrupt    내려 주는 바이트가 올린 것과 다름
"""

import json
import os
import ssl
import sys
import uuid
from email.parser import BytesParser
from email.policy import HTTP
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

FAULT = os.environ.get("FAULT", "")
FE_ORIGIN = "https://app.offline.test"
STATE = {"current": None, "objects": {}}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, status, body=None, headers=(), raw=None):
        data = raw if raw is not None else (b"" if body is None else json.dumps(body).encode())
        self.send_response(status)
        for name, value in headers:
            self.send_header(name, value)
        if raw is None and body is not None:
            self.send_header("Content-Type", "application/json")
        if status not in (204, 304):
            self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if status not in (204, 304):
            self.wfile.write(data)

    def problem(self, status, code):
        self.reply(status, {"code": code})

    def url(self):
        if STATE["current"] is None:
            return None
        return f"https://{self.headers['Host']}/api/v1/profile-images/7/{STATE['current']}"

    def read_body(self):
        return self.rfile.read(int(self.headers.get("Content-Length", "0")))

    def do_OPTIONS(self):
        self.reply(200, headers=[("Access-Control-Allow-Origin", FE_ORIGIN)])

    def do_GET(self):
        if self.path == "/actuator/health":
            return self.reply(200, {"status": "UP"})
        if self.path in ("/api/v1/members/me", "/api/v1/members/7"):
            return self.reply(200, {"memberId": 7, "profileImageUrl": self.url()})
        name = self.path.rsplit("/", 1)[-1]
        live = name == STATE["current"] or (FAULT == "stale" and name in STATE["objects"])
        if not live:
            return self.problem(404, "IMAGE_NOT_FOUND")
        etag = f'"pf-{name}"'
        if self.headers.get("If-None-Match") == etag:
            return self.reply(304, headers=[("ETag", etag)])
        data = STATE["objects"][name]
        if FAULT == "corrupt":
            data = data + b"x"
        self.reply(
            200,
            raw=data,
            headers=[
                ("Content-Type", "image/png"),
                ("Cache-Control", "public, no-cache"),
                ("X-Content-Type-Options", "nosniff"),
                ("Cross-Origin-Resource-Policy", "cross-origin"),
                ("ETag", etag),
            ],
        )

    def do_POST(self):
        self.read_body()
        if self.path == "/api/v1/members":
            return self.reply(201, {"memberId": 7})
        if self.path == "/api/v1/auth/login":
            return self.reply(200, {"accessToken": "fake.access.token"}, [("Set-Cookie", "refresh_token=fake; Path=/api/v1/auth")])
        self.reply(204)

    def do_PUT(self):
        body = self.read_body()
        head = f"Content-Type: {self.headers['Content-Type']}\r\n\r\n".encode()
        data = next(iter(BytesParser(policy=HTTP).parsebytes(head + body).iter_parts())).get_payload(decode=True)
        if not data.startswith(b"\x89PNG"):
            return self.problem(400, "INVALID_IMAGE")
        if FAULT == "upload503":
            return self.problem(503, "IMAGE_STORAGE_UNAVAILABLE")
        name = f"{uuid.uuid4()}.png"
        STATE["objects"][name] = data
        STATE["current"] = name
        self.reply(200, {"profileImageUrl": self.url()})

    def do_DELETE(self):
        STATE["current"] = None
        print("DETACHED", flush=True)
        self.reply(204)


server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain(sys.argv[1], sys.argv[2])
server.socket = context.wrap_socket(server.socket, server_side=True)
print(server.server_address[1], flush=True)
server.serve_forever()
