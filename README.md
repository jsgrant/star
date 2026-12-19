# PC 전원 리모컨

휴대폰(안드로이드, 세로 전용)에서 집 데스크탑을 켜고 끄는 앱입니다. 집 밖에서도 동작합니다.

- 전원 켜기(Wake-on-LAN) / 끄기 / 다시 시작 / 절전 / 잠금 / 예약 종료
- CPU·GPU·RAM·네트워크 실시간 모니터링
- PC 프로그램 실행 아이콘
- PC 화면 보기 + 손가락으로 클릭·끌기·키보드 입력
- 홈 화면 위젯, 빠른 설정 타일
- 노트북용 Windows 프로그램(exe 하나): 같은 기능을 노트북의 마우스·키보드로

| 폴더 | 내용 |
|---|---|
| `android-app/` | 안드로이드 앱 (Kotlin + Jetpack Compose) |
| `nas-relay/` | 시놀로지 NAS 중계 서버 (공식 python 이미지 + relay.py, NAS 설정 변경 없음) |
| `pc-agent/` | Windows 에이전트 (.NET 8, Windows 서비스) + 설치 스크립트 |
| `desktop-app/` | 노트북용 리모컨 프로그램 (.NET 8 WinForms, exe 하나) |
| `docs/SETUP.md` | 설치 가이드 |

중계 서버 테스트: `cd nas-relay && python3 -m unittest test_relay`
