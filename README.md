# PC 전원 리모컨

휴대폰(안드로이드, 세로 전용)에서 집 데스크탑을 켜고 끄는 앱입니다. 집 밖에서도 동작합니다.

| 폴더 | 내용 |
|---|---|
| `android-app/` | 안드로이드 앱 (Kotlin + Jetpack Compose) |
| `nas-relay/` | 시놀로지 NAS 중계 서버 (공식 python 이미지 + relay.py, NAS 설정 변경 없음) |
| `pc-agent/` | Windows 에이전트 (.NET 8, Windows 서비스) + 설치 스크립트 |
| `docs/SETUP.md` | 설치 가이드 |

중계 서버 테스트: `cd nas-relay && python3 test_relay.py`
