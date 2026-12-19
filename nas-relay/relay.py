"""PC Power Remote - NAS relay server.

Runs on the Synology NAS (always on, same LAN as the PC).
- POST /api/wake      : sends Wake-on-LAN magic packets to the PC
- POST /api/shutdown  : asks the PC agent to shut Windows down (optional delay)
- POST /api/cancel    : asks the PC agent to cancel a pending shutdown
- POST /api/restart, /api/sleep, /api/lock : other power actions
- GET  /api/status    : reports whether the PC is on
- GET  /api/metrics   : CPU / GPU / RAM / network of the PC
- GET  /api/apps, /api/apps/<n>/icon, POST /api/launch : program launcher
- GET  /api/screen, POST /api/input : remote screen (JPEG frames + mouse/keyboard)
- GET  /api/windows, /api/windows/<id>/icon, POST /api/windows/<id>/<action> : taskbar

Every /api request needs the header  Authorization: Bearer <APP_TOKEN>.
Standard library only, so the container needs nothing but Python.
"""

import hmac
import json
import os
import re
import socket
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("RELAY_PORT", "8787"))
APP_TOKEN = os.environ.get("APP_TOKEN", "")
PC_MAC = os.environ.get("PC_MAC", "")
PC_IP = os.environ.get("PC_IP", "")
AGENT_PORT = int(os.environ.get("AGENT_PORT", "8788"))
AGENT_TOKEN = os.environ.get("AGENT_TOKEN", "")
BROADCAST = os.environ.get("WOL_BROADCAST", "255.255.255.255")
STATUS_PORTS = [int(p) for p in os.environ.get("STATUS_PORTS", "445,3389").split(",") if p.strip()]

MAC_RE = re.compile(r"^([0-9A-Fa-f]{2}[:-]?){5}[0-9A-Fa-f]{2}$")


def build_magic_packet(mac: str) -> bytes:
    if not MAC_RE.match(mac):
        raise ValueError("PC_MAC 형식이 올바르지 않습니다 (예: AA:BB:CC:DD:EE:FF)")
    raw = bytes.fromhex(re.sub(r"[:-]", "", mac))
    return b"\xff" * 6 + raw * 16


def send_wol(mac: str) -> None:
    packet = build_magic_packet(mac)
    targets = {BROADCAST, "255.255.255.255"}
    sent, last_error = 0, None
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        for _ in range(3):
            for addr in targets:
                for port in (9, 7):
                    try:
                        s.sendto(packet, (addr, port))
                        sent += 1
                    except OSError as e:
                        last_error = e
            time.sleep(0.1)
    if not sent:
        raise OSError(f"켜기 신호를 보내지 못했습니다: {last_error}")


class AgentError(Exception):
    """The agent answered with an error, or could not be reached (status 502)."""

    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


def agent_raw(method: str, path: str, body: bytes | None = None, timeout: float = 3.0):
    """Calls the PC agent and returns (status, headers, body bytes); raises AgentError on failure."""
    url = f"http://{PC_IP}:{AGENT_PORT}{path}"
    if method == "POST" and body is None:
        body = b"{}"
    req = urllib.request.Request(url, data=body if method == "POST" else None, method=method)
    req.add_header("Authorization", f"Bearer {AGENT_TOKEN}")
    req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.headers, resp.read()
    except urllib.error.HTTPError as e:
        if e.code == 401:
            raise AgentError(502, "PC 에이전트가 요청을 거부했습니다. NAS의 AGENT_TOKEN 과 PC에 설치할 때 쓴 토큰이 같은지 확인하세요")
        if e.code == 404:
            raise AgentError(502, "PC 에이전트가 예전 버전입니다. PC에서 새 install.ps1 을 다시 실행하세요")
        try:
            message = json.loads(e.read() or b"{}").get("error") or f"PC 에이전트 오류 ({e.code})"
        except ValueError:
            message = f"PC 에이전트 오류 ({e.code})"
        raise AgentError(e.code if 400 <= e.code < 600 else 502, message)
    except (urllib.error.URLError, OSError):
        raise AgentError(502, "PC 에이전트에 연결할 수 없습니다 (PC가 꺼져 있거나 에이전트가 실행 중이 아닙니다)")


def agent_request(method: str, path: str, body: dict | None = None, timeout: float = 3.0) -> dict:
    data = json.dumps(body).encode() if body is not None else None
    _, _, raw = agent_raw(method, path, data, timeout)
    try:
        result = json.loads(raw or b"{}")
    except ValueError:
        raise AgentError(502, "PC 에이전트가 알 수 없는 응답을 보냈습니다")
    return result if isinstance(result, dict) else {"items": result}


def port_open(host: str, port: int, timeout: float = 0.8) -> bool:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True
    except OSError:
        return False


def pc_status() -> dict:
    try:
        info = agent_request("GET", "/status", timeout=1.5)
        return {"power": "on", "agent": True, "hostname": info.get("hostname"),
                "pendingShutdown": info.get("pendingShutdown", False),
                "pendingAction": info.get("pendingAction"), "shutdownAt": info.get("shutdownAt"),
                "screen": info.get("screen", False)}
    except AgentError as e:
        agent_error = str(e) if "토큰" in str(e) else None
    if PC_IP and any(port_open(PC_IP, p, timeout=0.5) for p in STATUS_PORTS):
        return {"power": "on", "agent": False, "agentError": agent_error}
    return {"power": "off", "agent": False}


# 자주 불리는 요청은 성공하면 로그에 남기지 않음 (NAS 로그가 쌓이지 않게)
QUIET_PATHS = ("/api/status", "/api/metrics", "/api/screen", "/api/input", "/api/apps", "/api/windows")
ICON_RE = re.compile(r"^/api/apps/(\d{1,3})/icon$")
WINDOW_ICON_RE = re.compile(r"^/api/windows/(\d{1,20})/icon$")
WINDOW_ACTION_RE = re.compile(r"^/api/windows/(\d{1,20})/(activate|minimize|maximize|close)$")
POWER_ACTIONS = {"/api/shutdown": "/shutdown", "/api/restart": "/restart"}
SIMPLE_ACTIONS = {"/api/cancel": "/cancel", "/api/sleep": "/sleep", "/api/lock": "/lock"}
MAX_DELAY = 86400  # 예약 종료: 최대 24시간


class Handler(BaseHTTPRequestHandler):
    server_version = "PcPowerRelay/1.0"

    def log_message(self, fmt, *args):
        # 앱이 5초마다 상태를 묻기 때문에, 정상 상태 조회는 기록하지 않음 (NAS 로그가 쌓이지 않게)
        if self.path.startswith(QUIET_PATHS) and len(args) > 1 and str(args[1]) == "200":
            return
        print(f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {self.client_address[0]} {fmt % args}", flush=True)

    def _send(self, code: int, payload: dict):
        body = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _authorized(self) -> bool:
        header = self.headers.get("Authorization", "")
        token = header[7:] if header.startswith("Bearer ") else ""
        # 바이트로 비교: 한글 등 영문이 아닌 문자가 섞여 있어도 오류 없이 "인증 실패"로 처리
        return bool(APP_TOKEN) and hmac.compare_digest(token.strip().encode(), APP_TOKEN.encode())

    def _send_bytes(self, code: int, body: bytes, content_type: str, extra: dict | None = None):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _raw_body(self) -> bytes:
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0 or length > 10_000:
            return b""
        return self.rfile.read(length)

    def _json_body(self, raw: bytes) -> dict:
        try:
            body = json.loads(raw or b"{}")
        except ValueError:
            raise ValueError("요청 형식이 올바르지 않습니다 (JSON 아님)")
        return body if isinstance(body, dict) else {}

    def do_GET(self):
        try:
            self._get()
        except Exception as e:  # 연결을 끊지 말고 원인을 앱에 알려줌
            print(f"GET {self.path} 처리 중 오류: {e!r}", flush=True)
            self._send(500, {"error": f"NAS 중계 서버 오류: {type(e).__name__}"})

    def _get(self):
        path, _, query = self.path.partition("?")
        if path == "/health":
            return self._send(200, {"ok": True, "version": 4})
        if not self._authorized():
            return self._send(401, {"error": "인증 실패: 앱 토큰을 확인하세요"})
        try:
            if path == "/api/status":
                return self._send(200, pc_status())
            if path == "/api/metrics":
                return self._send(200, agent_request("GET", "/metrics"))
            if path == "/api/apps":
                return self._send(200, agent_request("GET", "/apps"))
            m = ICON_RE.match(path)
            if m:
                _, headers, data = agent_raw("GET", f"/apps/{m.group(1)}/icon")
                return self._send_bytes(200, data, headers.get("Content-Type", "image/png"))
            if path == "/api/windows":
                return self._send(200, agent_request("GET", "/windows"))
            m = WINDOW_ICON_RE.match(path)
            if m:
                _, headers, data = agent_raw("GET", f"/windows/{m.group(1)}/icon")
                return self._send_bytes(200, data, headers.get("Content-Type", "image/png"))
            if path == "/api/screen":
                params = urllib.parse.parse_qs(query)
                w = max(320, min(int(params.get("w", ["1280"])[0]), 3840))
                q = max(20, min(int(params.get("q", ["60"])[0]), 95))
                _, headers, data = agent_raw("GET", f"/screen?w={w}&q={q}", timeout=8)
                extra = {k: headers[k] for k in ("X-Screen-Width", "X-Screen-Height") if headers.get(k)}
                return self._send_bytes(200, data, headers.get("Content-Type", "image/jpeg"), extra)
        except ValueError:
            return self._send(400, {"error": "요청 값이 올바르지 않습니다"})
        except AgentError as e:
            return self._send(e.status, {"error": str(e)})
        self._send(404, {"error": "not found"})

    def do_POST(self):
        try:
            self._post()
        except Exception as e:
            print(f"POST {self.path} 처리 중 오류: {e!r}", flush=True)
            self._send(500, {"error": f"NAS 중계 서버 오류: {type(e).__name__}"})

    def _post(self):
        if not self._authorized():
            return self._send(401, {"error": "인증 실패: 앱 토큰을 확인하세요"})
        raw = self._raw_body()
        try:
            if self.path == "/api/wake":
                send_wol(PC_MAC)
                return self._send(200, {"ok": True, "message": "켜기 신호를 보냈습니다"})
            if self.path in POWER_ACTIONS:
                delay = max(0, min(int(self._json_body(raw).get("delaySeconds", 10)), MAX_DELAY))
                result = agent_request("POST", POWER_ACTIONS[self.path], {"delaySeconds": delay})
                return self._send(200, {"ok": True, **result})
            if self.path in SIMPLE_ACTIONS:
                result = agent_request("POST", SIMPLE_ACTIONS[self.path], {})
                return self._send(200, {"ok": True, **result})
            if self.path == "/api/launch":
                app_id = int(self._json_body(raw).get("id"))
                result = agent_request("POST", "/launch", {"id": app_id}, timeout=10)
                return self._send(200, {"ok": True, **result})
            m = WINDOW_ACTION_RE.match(self.path)
            if m:
                result = agent_request("POST", f"/windows/{m.group(1)}/{m.group(2)}", {})
                return self._send(200, {"ok": True, **result})
            if self.path == "/api/input":
                self._json_body(raw)  # 형식만 확인하고 그대로 전달
                result = agent_request("POST", "/input", None if not raw else json.loads(raw), timeout=5)
                return self._send(200, {"ok": True, **result})
        except (ValueError, TypeError) as e:
            return self._send(400, {"error": str(e) or "요청 값이 올바르지 않습니다"})
        except AgentError as e:
            return self._send(e.status, {"error": str(e)})
        except OSError as e:
            return self._send(500, {"error": str(e)})
        self._send(404, {"error": "not found"})


def main():
    missing = [n for n, v in (("APP_TOKEN", APP_TOKEN), ("PC_MAC", PC_MAC), ("PC_IP", PC_IP),
                              ("AGENT_TOKEN", AGENT_TOKEN)) if not v]
    if missing:
        raise SystemExit(f"환경변수가 비어 있습니다: {', '.join(missing)}")
    for name, value in (("APP_TOKEN", APP_TOKEN), ("AGENT_TOKEN", AGENT_TOKEN)):
        if not value.isascii() or value.startswith("여기에"):
            raise SystemExit(f"{name} 에 예시 값이나 한글이 들어 있습니다. 영문/숫자로 된 토큰으로 바꾸세요.")
    build_magic_packet(PC_MAC)
    try:
        server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    except OSError:
        raise SystemExit(f"포트 {PORT} 를 이미 NAS의 다른 서비스가 쓰고 있습니다. "
                         f"docker-compose.yml 의 RELAY_PORT 를 다른 번호(예: 18787)로 바꾸세요.")
    print(f"PC Power relay listening on :{PORT} (PC {PC_IP}, MAC {PC_MAC}, broadcast {BROADCAST})", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
