<#
  PC Power Remote 에이전트 설치 스크립트
  관리자 권한 PowerShell 에서 실행:
    powershell -ExecutionPolicy Bypass -File .\install.ps1 -NasIp 172.30.1.20 -Token "에이전트토큰"

  -NasIp      : 시놀로지 NAS 의 집 안 IP (이 IP 에서 온 요청만 받습니다)
  -Token      : NAS docker-compose.yml 의 AGENT_TOKEN 과 같은 값
  -SkipWolSetup : Windows 쪽 Wake-on-LAN 설정을 건드리지 않으려면 지정
#>
param(
  [Parameter(Mandatory = $true)][string]$NasIp,
  [Parameter(Mandatory = $true)][string]$Token,
  [int]$Port = 8788,
  [switch]$SkipWolSetup
)

$ErrorActionPreference = "Stop"
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
  throw "관리자 권한 PowerShell 에서 실행하세요."
}
if ($Token.Length -lt 16) { throw "Token 은 16자 이상이어야 합니다." }
$parsed = $null
if (-not [System.Net.IPAddress]::TryParse($NasIp, [ref]$parsed)) { throw "NasIp 형식이 올바르지 않습니다 (예: 172.30.1.20)" }

$dir = "$env:ProgramFiles\PcPowerAgent"
$svc = "PcPowerAgent"

if (Get-Service $svc -ErrorAction SilentlyContinue) {
  Stop-Service $svc -Force -ErrorAction SilentlyContinue
  sc.exe delete $svc | Out-Null
  Start-Sleep 2
}
# 화면 도우미(같은 exe)가 남아 있으면 파일을 덮어쓸 수 없으므로 종료
Get-Process PcPowerAgent -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep 1

New-Item -ItemType Directory -Force -Path $dir | Out-Null
Copy-Item "$PSScriptRoot\PcPowerAgent.exe" $dir -Force

$settings = @{
  Agent   = @{ Port = $Port; Token = $Token; AllowedIps = $NasIp }
  Logging = @{ LogLevel = @{ Default = "Information"; "Microsoft.AspNetCore" = "Warning" } }
}
$settings | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 "$dir\appsettings.json"
# 토큰 파일은 관리자/SYSTEM 만 읽도록 제한
icacls "$dir\appsettings.json" /inheritance:r /grant:r "SYSTEM:F" "Administrators:F" | Out-Null

New-Service -Name $svc -BinaryPathName "`"$dir\PcPowerAgent.exe`"" -DisplayName "PC Power Remote Agent" `
  -Description "휴대폰 앱에서 PC 원격 종료" -StartupType Automatic | Out-Null
sc.exe failure $svc reset= 86400 actions= restart/5000/restart/5000/restart/5000 | Out-Null

Get-NetFirewallRule -DisplayName "PC Power Remote Agent" -ErrorAction SilentlyContinue | Remove-NetFirewallRule
New-NetFirewallRule -DisplayName "PC Power Remote Agent" -Direction Inbound -Protocol TCP `
  -LocalPort $Port -RemoteAddress $NasIp -Action Allow | Out-Null

Start-Service $svc
Write-Host "에이전트 설치 완료 (포트 $Port, 허용 IP $NasIp)" -ForegroundColor Green

if (-not $SkipWolSetup) {
  # 1) 빠른 시작 끄기 (켜져 있으면 Wake-on-LAN 이 안 되는 경우가 많음)
  Set-ItemProperty "HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager\Power" HiberbootEnabled 0 -Type DWord
  # 2) 유선 랜카드의 매직 패킷 깨우기 켜기
  Get-NetAdapter -Physical | Where-Object { $_.MediaType -eq "802.3" -and $_.Status -eq "Up" } | ForEach-Object {
    try {
      Set-NetAdapterPowerManagement -Name $_.Name -WakeOnMagicPacket Enabled -ErrorAction Stop
      Set-NetAdapterAdvancedProperty -Name $_.Name -RegistryKeyword "*WakeOnMagicPacket" -RegistryValue 1 -ErrorAction SilentlyContinue
      Write-Host "[$($_.Name)] 매직 패킷 깨우기 켬. MAC: $($_.MacAddress)  ← NAS 의 PC_MAC 에 입력" -ForegroundColor Cyan
    } catch {
      Write-Warning "[$($_.Name)] 자동 설정 실패: 장치관리자 > 네트워크 어댑터 > 속성 > 전원 관리/고급 에서 직접 켜세요."
    }
  }
  Write-Host "빠른 시작을 껐습니다. BIOS 의 Wake on LAN(또는 Power On By PCI-E) 은 직접 켜야 합니다." -ForegroundColor Yellow
}
