# PC 전원 리모컨 설치 가이드

```
[휴대폰 앱] ──Tailscale──▶ [시놀로지 NAS: 중계 컨테이너] ──집 안 LAN──▶ [PC]
```

## NAS 에서 바꾸지 않는 것

이 설치는 NAS 에 **컨테이너 하나만 추가**합니다. 아래 항목은 바꾸지 않습니다.

- NAS IP (이미 고정되어 있으므로 그대로 둡니다)
- 이미 설치된 Tailscale 과 그 설정 (다시 설치하거나 로그인하지 않습니다)
- 시놀로지 방화벽, 포트포워딩, QuickConnect, 역방향 프록시, 공유 폴더 권한
- 다른 컨테이너 (이름 `pc-power-relay`, 폴더 `docker/pc-power-relay` 를 따로 씁니다)

지우고 싶으면 Container Manager 에서 이 프로젝트를 중지하고 삭제한 뒤 폴더를 지우면 됩니다. 원래 상태로 완전히 돌아갑니다.

## 진행 상황

| 단계 | 상태 |
|---|---|
| BIOS Wake on LAN 켜기, ErP 끄기 | 완료 |
| NAS·휴대폰 Tailscale 설치·로그인 | 완료 |
| 1. 값 정하기 | ← 여기서 시작 |
| 2. PC IP 고정 (PC 만) | |
| 3. PC 에이전트 설치 | |
| 4. NAS 컨테이너 실행 | |
| 5. 휴대폰 앱 설정 | |

---

## 1. 값 정하기

| 이름 | 설명 |
|---|---|
| APP_TOKEN | 휴대폰 앱이 NAS 에 보내는 비밀번호 (랜덤 40자) |
| AGENT_TOKEN | NAS 가 PC 에 보내는 비밀번호 (APP_TOKEN 과 다른 랜덤 40자) |
| NAS_IP | NAS 의 **현재** 집 안 IP (DSM → 제어판 → 네트워크 → 네트워크 인터페이스에서 확인) |

랜덤 문자열은 PC 의 PowerShell 에서 두 번 실행해 만듭니다.
```powershell
-join ((48..57)+(65..90)+(97..122) | Get-Random -Count 40 | % {[char]$_})
```

## 2. PC IP 고정 (PC 만)

NAS 가 PC 에 끄기 명령을 보내려면 PC 주소가 바뀌지 않아야 합니다.
KT 공유기 관리 페이지(기본 `172.30.1.254`)의 **DHCP 고정 할당**에서 **PC 한 대만** 추가합니다. NAS 항목은 건드리지 않습니다.

PC 의 현재 IP 는 PowerShell 에서 `ipconfig` 로 확인합니다 (이더넷 어댑터의 IPv4 주소).

## 3. PC 에이전트 설치

1. `pc-agent.zip` 을 풀어서 `PcPowerAgent.exe` 와 `install.ps1` 을 같은 폴더에 둡니다.
2. **관리자 권한 PowerShell** 을 그 폴더에서 열고 실행합니다.
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\install.ps1 -NasIp NAS_IP -Token "AGENT_TOKEN값"
   ```
3. 스크립트가 하는 일입니다.
   - 에이전트를 Windows 서비스로 등록합니다 (부팅할 때 자동 시작)
   - Windows 방화벽에 **NAS_IP 에서 오는 접속만** 허용하는 규칙을 추가합니다
   - Windows 의 빠른 시작을 끄고, 유선 랜카드의 "매직 패킷으로 깨우기"를 켭니다
4. 화면에 나온 **MAC 주소** 를 적어 둡니다. 4단계에서 PC_MAC 에 넣습니다.

## 4. NAS 컨테이너 실행

1. DSM → **패키지 센터**에 Container Manager 가 없으면 설치합니다. 이미 있으면 그대로 씁니다.
2. File Station 의 `docker` 공유 폴더 안에 `pc-power-relay` 폴더를 새로 만듭니다.
3. `nas-relay.zip` 을 풀어서 `relay.py` 와 `docker-compose.yml` 을 그 폴더에 올립니다.
4. `docker-compose.yml` 을 열어 값을 채웁니다.
   - `APP_TOKEN`, `AGENT_TOKEN`
   - `PC_MAC`: 3단계에서 적어 둔 MAC 주소
   - `PC_IP`: 2단계에서 고정한 PC IP
   - `WOL_BROADCAST`: PC IP 의 마지막 숫자를 255 로 바꾼 값 (예: `172.30.1.255`). 모르겠으면 그대로 둡니다.
5. Container Manager → **프로젝트 → 생성**
   - 프로젝트 이름: `pc-power-relay`
   - 경로: `docker/pc-power-relay`
   - 원본: **기존 docker-compose.yml 사용**
   - 웹 포털 설정은 **하지 않습니다** (Web Station 이나 역방향 프록시를 건드리지 않게 하기 위해서입니다)
6. 확인: 집 Wi-Fi 에 연결된 폰이나 PC 브라우저에서 `http://NAS_IP:8787/health` 에 접속해 `{"ok": true}` 가 나오면 정상입니다.

> **컨테이너가 바로 멈추면** 로그를 확인하세요. "포트를 이미 다른 서비스가 쓰고 있습니다"라고 나오면 `RELAY_PORT` 를 `18787` 처럼 다른 번호로 바꾸고 다시 실행합니다. 앱 설정의 포트도 같이 바꿉니다.
>
> **시놀로지 방화벽**은 기본값이 꺼짐입니다. 직접 켜 둔 경우에만, 기존 규칙은 그대로 두고 TCP 8787 허용 규칙을 **하나 추가**합니다 (소스: 100.64.0.0/10 과 집 안 대역).

## 5. 휴대폰 앱 설정

1. Tailscale 앱 또는 Tailscale 관리 페이지에서 NAS 의 주소(`100.x.x.x`)를 확인합니다.
2. `PcPower.apk` 를 설치합니다 ("출처를 알 수 없는 앱" 설치 허용 필요).
3. 처음 실행하면 나오는 설정 화면에 입력합니다.
   - NAS 주소: `100.x.x.x:8787`
   - 앱 토큰: APP_TOKEN
4. **연결 테스트**에서 성공을 확인하고 **저장**합니다.

집 밖에서 쓸 때는 폰의 Tailscale 이 켜져 있어야 합니다.

## 문제 해결

| 증상 | 확인할 것 |
|---|---|
| NAS에 연결되지 않음 | 폰 Tailscale 켜짐 여부, 컨테이너 실행 여부, 주소의 포트 번호 |
| 토큰이 맞지 않음 | 앱 토큰과 APP_TOKEN 이 같은지 |
| 켜기를 눌러도 안 켜짐 | PC_MAC 이 유선 랜카드의 MAC 인지, WOL_BROADCAST 값, 멀티탭 전원 |
| 켜짐인데 끄기가 안 됨 | PC 에서 services.msc 의 `PC Power Remote Agent` 가 실행 중인지, AGENT_TOKEN 과 NAS_IP 가 맞는지 |
| 절전에서는 켜지는데 완전 종료 후 안 켜짐 | 빠른 시작이 꺼졌는지 (install.ps1 이 끔) |
