// PC 전원 리모컨 - 노트북용 (Windows)
// 휴대폰 앱처럼 NAS 중계 서버(Tailscale)를 통해 집 PC를 켜고 끄고, 화면을 보며 조작합니다.
namespace PcPowerDesktop;

static class Program
{
    [STAThread]
    static void Main()
    {
        // 두 번 실행하면 이미 떠 있는 창을 쓰도록
        using var mutex = new Mutex(true, @"Local\PcPowerDesktop", out var first);
        if (!first)
        {
            MessageBox.Show("PC 전원 리모컨이 이미 실행 중입니다. 작업 표시줄 오른쪽 트레이 아이콘을 확인하세요.",
                "PC 전원 리모컨", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }
        ApplicationConfiguration.Initialize();
        Application.Run(new MainForm());
    }
}
