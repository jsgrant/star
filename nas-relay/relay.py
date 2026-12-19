"""PC Power Remote - NAS relay server.

Runs on the Synology NAS (always on, same LAN as the PC).
- POST /api/wake      : sends Wake-on-LAN magic packets to the PC
- POST /api/shutdown  : asks the PC agent to shut Windows down (optional delay)
- POST /api/cancel    : asks the PC agent to cancel a pending shutdown
- GET  /api/status    : reports whether the PC is on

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
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        for _ in range(3):
            for addr in targets:
                for port in (9, 7):
                    try:
                        s.sendto(packet, (addr, port))
                    except OSError:
                        pass
            time.sleep(0.1)


def agent_request(method: str, path: str, body: dict | None = None, timeout: float = 2.0):
    url = f"http://{PC_IP}:{AGENT_PORT}{path}"
    data = json.dumps(body or {}).encode() if method == "POST" else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {AGENT_TOKEN}")
    req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read() or b"{}")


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
                "pendingShutdown": info.get("pendingShutdown", False)}
    except Exception:
        pass
    if PC_IP and any(port_open(PC_IP, p) for p in STATUS_PORTS):
        return {"power": "on", "agent": False}
    return {"power": "off", "agent": False}


class Handler(BaseHTTPRequestHandler):
    server_version = "PcPowerRelay/1.0"

    def log_message(self, fmt, *args):
        # 앱이 5초마다 상태를 묻기 때문에, 정상 상태 조회는 기록하지 않음 (NAS 로그가 쌓이지 않게)
        if self.path == "/api/status" and len(args) > 1 and str(args[1]) == "200":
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

    def _json_body(self) -> dict:
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0 or length > 10_000:
            return {}
        try:
            return json.loads(self.rfile.read(length))
        except ValueError:
            return {}

    def do_GET(self):
        try:
            self._get()
        except Exception as e:  # 연결을 끊지 말고 원인을 앱에 알려줌
            print(f"GET {self.path} 처리 중 오류: {e!r}", flush=True)
            self._send(500, {"error": f"NAS 중계 서버 오류: {type(e).__name__}"})

    def _get(self):
        if self.path == "/health":
            return self._send(200, {"ok": True, "version": 2})
        if not self._authorized():
            return self._send(401, {"error": "인증 실패"})
        if self.path == "/api/status":
            return self._send(200, pc_status())
        self._send(404, {"error": "not found"})

    def do_POST(self):
        try:
            self._post()
        except Exception as e:
            print(f"POST {self.path} 처리 중 오류: {e!r}", flush=True)
            self._send(500, {"error": f"NAS 중계 서버 오류: {type(e).__name__}"})

    def _post(self):
        if not self._authorized():
            return self._send(401, {"error": "인증 실패"})
        body = self._json_body()
        try:
            if self.path == "/api/wake":
                send_wol(PC_MAC)
                return self._send(200, {"ok": True, "message": "켜기 신호를 보냈습니다"})
            if self.path == "/api/shutdown":
                delay = max(0, min(int(body.get("delaySeconds", 10)), 3600))
                result = agent_request("POST", "/shutdown", {"delaySeconds": delay})
                return self._send(200, {"ok": True, **result})
            if self.path == "/api/cancel":
                result = agent_request("POST", "/cancel")
                return self._send(200, {"ok": True, **result})
        except ValueError as e:
            return self._send(400, {"error": str(e)})
        except (urllib.error.URLError, OSError):
            return self._send(502, {"error": "PC 에이전트에 연결할 수 없습니다 (PC가 꺼져 있거나 에이전트가 실행 중이 아닙니다)"})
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
