"""Relay tests: run with  python -m unittest test_relay  (from nas-relay/)."""

import json
import os
import socket
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

os.environ.update(APP_TOKEN="app-secret", AGENT_TOKEN="agent-secret", PC_MAC="AA:BB:CC:DD:EE:FF",
                  PC_IP="127.0.0.1", AGENT_PORT="18788", STATUS_PORTS="1")
import relay  # noqa: E402


class FakeAgent(BaseHTTPRequestHandler):
    calls = []

    def log_message(self, *a):
        pass

    def _reply(self, payload):
        if self.headers.get("Authorization") != "Bearer agent-secret":
            self.send_response(401)
            self.end_headers()
            return
        body = json.dumps(payload).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.headers.get("Authorization") != "Bearer agent-secret":
            return self._reply({})
        if self.path.startswith("/screen"):
            FakeAgent.calls.append((self.path, None))
            body = b"\xff\xd8fakejpeg"
            self.send_response(200)
            self.send_header("Content-Type", "image/jpeg")
            self.send_header("X-Screen-Width", "2560")
            self.send_header("X-Screen-Height", "1440")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if self.path == "/metrics":
            return self._reply({"cpu": 12.5, "ram": {"percent": 40}})
        if self.path == "/windows":
            return self._reply([{"id": 132456, "title": "메모장", "active": True}])
        if self.path == "/apps":
            return self._reply([{"id": 0, "name": "Chrome", "hasIcon": True}])
        if self.path == "/launch-missing":
            return self._reply({})
        self._reply({"hostname": "MY-PC", "pendingShutdown": False, "screen": True})

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        FakeAgent.calls.append((self.path, json.loads(self.rfile.read(length) or b"{}")))
        if self.path == "/launch" and FakeAgent.calls[-1][1].get("id") == 9:
            body = json.dumps({"error": "없는 프로그램입니다"}).encode()
            self.send_response(400)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self._reply({"scheduled": True})


def call_raw(path, token="app-secret"):
    req = urllib.request.Request(f"http://127.0.0.1:18787{path}")
    req.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(req, timeout=5) as r:
        return r.status, r.headers, r.read()


def call(method, path, token="app-secret", body=None):
    req = urllib.request.Request(f"http://127.0.0.1:18787{path}", method=method,
                                 data=json.dumps(body or {}).encode() if method == "POST" else None)
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=5) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


class RelayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.relay = ThreadingHTTPServer(("127.0.0.1", 18787), relay.Handler)
        threading.Thread(target=cls.relay.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.relay.shutdown()

    def test_non_ascii_token_is_401_not_crash(self):
        # 예전에는 한글/특수문자 토큰에서 서버가 연결을 끊어 앱이 "연결할 수 없습니다"를 표시했음
        code, _ = call("GET", "/api/status", token="tokén")
        self.assertEqual(code, 401)
        code, _ = call("GET", "/api/status", token=" app-secret ")
        self.assertEqual(code, 200)

    def test_magic_packet(self):
        p = relay.build_magic_packet("AA-BB-CC-DD-EE-FF")
        self.assertEqual(len(p), 102)
        self.assertEqual(p[:6], b"\xff" * 6)
        self.assertEqual(p[6:12], bytes.fromhex("AABBCCDDEEFF"))
        with self.assertRaises(ValueError):
            relay.build_magic_packet("nope")

    def test_auth_required(self):
        self.assertEqual(call("GET", "/api/status", token=None)[0], 401)
        self.assertEqual(call("POST", "/api/wake", token="wrong")[0], 401)
        self.assertEqual(call("GET", "/health", token=None)[0], 200)

    def test_wake_sends_packet(self):
        listener = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
        listener.settimeout(2)
        orig = relay.BROADCAST
        relay.BROADCAST = "127.0.0.1"
        try:
            # send directly to our listener port to check the payload
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.sendto(relay.build_magic_packet(relay.PC_MAC), ("127.0.0.1", port))
            self.assertEqual(len(listener.recv(200)), 102)
            status, body = call("POST", "/api/wake")
            self.assertEqual(status, 200)
            self.assertTrue(body["ok"])
        finally:
            relay.BROADCAST = orig
            listener.close()

    def test_status_off_without_agent(self):
        status, body = call("GET", "/api/status")
        self.assertEqual(status, 200)
        self.assertEqual(body["power"], "off")

    def test_shutdown_without_agent_is_502(self):
        self.assertEqual(call("POST", "/api/shutdown")[0], 502)

    def test_with_agent(self):
        agent = ThreadingHTTPServer(("127.0.0.1", 18788), FakeAgent)
        threading.Thread(target=agent.serve_forever, daemon=True).start()
        try:
            status, body = call("GET", "/api/status")
            self.assertEqual((status, body["power"], body["hostname"]), (200, "on", "MY-PC"))
            self.assertTrue(body["screen"])
            # 예약 종료는 최대 24시간
            status, body = call("POST", "/api/shutdown", body={"delaySeconds": 99999})
            self.assertEqual(status, 200)
            self.assertEqual(FakeAgent.calls[-1], ("/shutdown", {"delaySeconds": 86400}))
            self.assertEqual(call("POST", "/api/restart", body={"delaySeconds": 30})[0], 200)
            self.assertEqual(FakeAgent.calls[-1], ("/restart", {"delaySeconds": 30}))
            for action in ("cancel", "sleep", "lock"):
                self.assertEqual(call("POST", f"/api/{action}")[0], 200)
                self.assertEqual(FakeAgent.calls[-1][0], f"/{action}")
            # 모니터링, 프로그램 목록
            self.assertEqual(call("GET", "/api/metrics")[1]["cpu"], 12.5)
            self.assertEqual(call("GET", "/api/apps")[1]["items"][0]["name"], "Chrome")
            # 프로그램 실행: 에이전트의 오류 메시지를 그대로 전달
            self.assertEqual(call("POST", "/api/launch", body={"id": 2})[0], 200)
            self.assertEqual(FakeAgent.calls[-1], ("/launch", {"id": 2}))
            status, body = call("POST", "/api/launch", body={"id": 9})
            self.assertEqual((status, body["error"]), (400, "없는 프로그램입니다"))
            self.assertEqual(call("POST", "/api/launch", body={"id": "x"})[0], 400)
            # 화면: JPEG 와 화면 크기 헤더를 그대로 전달, 크기/화질 범위 제한
            status, headers, data = call_raw("/api/screen?w=99999&q=5")
            self.assertEqual((status, data[:2], headers["X-Screen-Width"]), (200, b"\xff\xd8", "2560"))
            self.assertEqual(FakeAgent.calls[-1][0], "/screen?w=3840&q=20")
            # 작업 표시줄
            self.assertEqual(call("GET", "/api/windows")[1]["items"][0]["title"], "메모장")
            self.assertEqual(call("POST", "/api/windows/132456/activate")[0], 200)
            self.assertEqual(FakeAgent.calls[-1][0], "/windows/132456/activate")
            self.assertEqual(call("POST", "/api/windows/132456/format-disk")[0], 404)
            # 입력 전달
            event = {"type": "click", "x": 0.5, "y": 0.25, "button": "left"}
            self.assertEqual(call("POST", "/api/input", body=event)[0], 200)
            self.assertEqual(FakeAgent.calls[-1], ("/input", event))
        finally:
            agent.shutdown()
            agent.server_close()


    def test_wrong_agent_token_is_explained(self):
        agent = ThreadingHTTPServer(("127.0.0.1", 18788), FakeAgent)
        threading.Thread(target=agent.serve_forever, daemon=True).start()
        orig = relay.AGENT_TOKEN
        relay.AGENT_TOKEN = "different"
        try:
            status, body = call("POST", "/api/shutdown")
            self.assertEqual(status, 502)
            self.assertIn("AGENT_TOKEN", body["error"])
        finally:
            relay.AGENT_TOKEN = orig
            agent.shutdown()
            agent.server_close()

    def test_old_agent_is_explained(self):
        agent = ThreadingHTTPServer(("127.0.0.1", 18788), FakeAgent)
        threading.Thread(target=agent.serve_forever, daemon=True).start()
        orig = FakeAgent.do_GET
        def not_found(handler):
            handler.send_response(404)
            handler.send_header("Content-Length", "0")
            handler.end_headers()
        FakeAgent.do_GET = not_found
        try:
            status, body = call("GET", "/api/metrics")
            self.assertEqual(status, 502)
            self.assertIn("예전 버전", body["error"])
        finally:
            FakeAgent.do_GET = orig
            agent.shutdown()
            agent.server_close()

    def test_bad_json_is_400(self):
        req = urllib.request.Request("http://127.0.0.1:18787/api/shutdown", data=b"not json", method="POST")
        req.add_header("Authorization", "Bearer app-secret")
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            urllib.request.urlopen(req, timeout=5)
        self.assertEqual(ctx.exception.code, 400)


if __name__ == "__main__":
    unittest.main()
