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

## 이미 1단계를 설치했다면: 2단계로 업데이트

설정값(토큰, MAC, IP)은 그대로 둡니다. 세 가지만 바꾸면 됩니다.

1. **NAS**: 새 `relay.py` 를 `docker/pc-power-relay` 폴더에 덮어쓰기로 올리고, 작업 스케줄러의 `pc-power-relay` 작업을 다시 **실행**합니다 (스크립트에 `--force-recreate` 가 있어야 새 파일이 적용됩니다). `http://NAS_IP:8787/health` 에 `"version": 3` 이 나오면 됩니다.
2. **PC**: 새 `PcPowerAgent-windows.zip` 을 풀고, 관리자 PowerShell 에서 처음과 **같은 명령**으로 `install.ps1` 을 다시 실행합니다. 기존 서비스를 지우고 새 버전으로 바꿉니다.
3. **휴대폰**: 새 APK 를 설치합니다 (업데이트로 설치되고 설정은 유지됩니다).

---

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

- 공유기에 **DHCP 고정 할당** 메뉴가 있으면 거기에 **PC 한 대만** 추가합니다. NAS 항목은 건드리지 않습니다.
- KT 기본 공유기처럼 그 메뉴가 없으면 **Windows 에서 직접 고정**합니다: 설정 → 네트워크 및 인터넷 → 이더넷 → IP 할당 → 편집 → 수동. 공유기의 DHCP 범위(공유기 관리 페이지의 "IP 할당정책"에서 확인) **밖의** 주소를 고릅니다 (예: `172.30.1.200`). 서브넷 `255.255.255.0`, 게이트웨이는 공유기 주소, DNS 는 통신사 DNS 를 넣습니다.
- 공유기의 **인터넷 연결 설정(WAN)** 은 바꾸지 않습니다.

PC 의 현재 IP 는 PowerShell 에서 `ipconfig` 로 확인합니다 (이더넷 어댑터의 IPv4 주소). Tailscale 주소(100.x)가 아닙니다.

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
> 폴더 이름은 **모두 소문자** `pc-power-relay` 로 만듭니다. NAS 는 대소문자를 구분합니다.

5. Container Manager(DSM 7.2 이상) → **프로젝트 → 생성**
   - 프로젝트 이름: `pc-power-relay`
   - 경로: `docker/pc-power-relay`
   - 원본: **기존 docker-compose.yml 사용**
   - 웹 포털 설정은 **하지 않습니다** (Web Station 이나 역방향 프록시를 건드리지 않게 하기 위해서입니다)
   **DSM 7.1 이하(Docker 패키지)** 에는 프로젝트 메뉴가 없습니다. 대신 제어판 → 작업 스케줄러 → 생성 → 예약된 작업 → 사용자 정의 스크립트에서 사용자 **root**, 활성화 **체크 해제**로 아래 스크립트를 만들고 **실행**을 누릅니다. 파일을 고칠 때마다 다시 실행하면 됩니다.
   ```bash
   export PATH=/usr/local/bin:/usr/bin:/bin:$PATH
   cd /volume1/docker/pc-power-relay
   pwd > start.log
   docker-compose up -d --force-recreate >> start.log 2>&1
   docker ps -a >> start.log 2>&1
   sleep 5
   docker logs pc-power-relay >> start.log 2>&1
   ```
   결과는 같은 폴더의 `start.log` 에 남습니다. Docker 앱의 로그 화면에 "사용 가능한 로그 없음"이 나오는 것은 정상입니다.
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

집 밖에서 쓸 때는 **폰의** Tailscale 이 켜져 있어야 합니다 (PC 의 Tailscale 은 필요 없습니다).
Tailscale 앱의 **App split tunneling(앱 분할 터널링)** 에서 `PC 전원` 앱이 제외되어 있으면 연결되지 않습니다.

## 기능 사용법

아래 탭에서 화면을 바꿉니다.

| 탭 | 하는 일 |
|---|---|
| 홈 | 전원 켜기/끄기, 다시 시작, 절전, 잠금, 예약 종료(30분~24시간), CPU·GPU·RAM·네트워크 실시간 표시 |
| 프로그램 | 아이콘을 누르면 PC 에서 바로 실행 (크롬, 엣지, 탐색기, 메모장, 계산기, 유튜브) |
| PC 화면 | PC 화면을 보면서 손가락으로 조작 |
| 설정 | NAS 주소, 앱 토큰, 종료 대기 시간 |

**PC 화면 조작**

| 동작 | PC 에서 |
|---|---|
| 탭 | 왼쪽 클릭 |
| 두 번 탭 | 더블 클릭 |
| 길게 누르기 | 오른쪽 클릭 |
| 한 손가락으로 끌기 | 마우스 끌기 (창 옮기기, 글자 선택) |
| 두 손가락 벌리기/이동 | 휴대폰 화면만 확대/이동 (PC 에는 보내지 않음) |
| 아래 버튼 | 키보드 입력, 스크롤, Enter, Esc, 시작 버튼, 한/영, 복사/붙여넣기, 볼륨 등 |

로그인 화면과 잠금 화면도 보이도록 만들었기 때문에, 잠긴 PC 에 비밀번호(PIN)를 입력해 로그인할 수 있습니다. 화질(저/보통/고)은 오른쪽 위 버튼으로 바꿉니다. 속도는 초당 5~10장 정도라 영상이나 게임용은 아닙니다. 주 모니터만 보입니다.

**프로그램 목록 바꾸기**: PC 의 `C:\Program Files\PcPowerAgent\apps.json` 을 관리자 권한 메모장으로 엽니다. 처음 실행할 때 자동으로 만들어집니다. 항목 하나는 이런 모양입니다. 저장하면 바로 반영됩니다.
```json
{ "name": "크롬", "path": "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe" }
```
`path` 에는 exe 경로, 웹 주소(`https://...`), 문서·폴더 경로를 넣을 수 있고, `"args"` 로 실행 옵션을 줄 수 있습니다. 프로그램은 **PC 에 로그인한 사용자**로 실행되므로, 로그인하지 않은 상태라면 먼저 'PC 화면'에서 로그인하세요.

**홈 화면 위젯**: 홈 화면을 길게 누르고 위젯 → `PC 전원` 을 추가합니다. `켜기` 는 바로 켜고, `끄기` 는 실수를 막기 위해 앱을 열어 확인 창을 띄웁니다. 상태 글자를 누르면 새로고침합니다.

**빠른 설정 타일**: 알림창을 두 번 내리고 연필(편집) 버튼 → `PC 전원` 타일을 끌어 놓습니다. PC 가 꺼져 있으면 누르면 켜지고, 켜져 있으면 앱이 열리며 끄기 확인 창이 뜹니다.

## 문제 해결

| 증상 | 확인할 것 |
|---|---|
| NAS에 연결되지 않음 | 폰 Tailscale 켜짐 여부, 컨테이너 실행 여부, 주소의 포트 번호 |
| 토큰이 맞지 않음 | 앱 토큰과 APP_TOKEN 이 같은지 |
| 켜기를 눌러도 안 켜짐 | PC_MAC 이 유선 랜카드의 MAC 인지, WOL_BROADCAST 값, 멀티탭 전원 |
| 켜짐인데 끄기가 안 됨 | PC 에서 services.msc 의 `PC Power Remote Agent` 가 실행 중인지, AGENT_TOKEN 과 NAS_IP 가 맞는지 |
| 절전에서는 켜지는데 완전 종료 후 안 켜짐 | 빠른 시작이 꺼졌는지 (install.ps1 이 끔) |
| "AGENT_TOKEN 이 같은지 확인하세요" | NAS docker-compose.yml 의 AGENT_TOKEN 과 install.ps1 에 넣은 토큰이 같은지 |
| PC 화면이 "화면 도우미를 기다리는 중" | PC 에이전트를 2단계 버전으로 다시 설치했는지, 서비스를 다시 시작하면 해결되는지 |
| 프로그램이 실행되지 않음 | PC 에 사용자가 로그인되어 있는지, apps.json 의 경로가 맞는지 |
| 브라우저에서는 되는데 앱만 연결 안 됨 | Tailscale 앱 분할 터널링에서 이 앱이 제외되어 있지 않은지 |
