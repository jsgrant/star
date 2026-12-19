// 노트북용 PC 전원 리모컨 메인 창
//  - 위: PC 상태, 전원 버튼(켜기/끄기/다시 시작/절전/잠금/예약 종료), 프로그램 실행, 모니터링
//  - 가운데: PC 화면 (노트북 마우스/키보드를 그대로 전달)
//  - 아래: 작업 표시줄 (열린 창 아이콘, 클릭하면 전환)
using System.Text.Json.Nodes;
using System.Threading.Channels;

namespace PcPowerDesktop;

sealed class MainForm : Form
{
    public static readonly Icon AppIcon = LoadIcon();

    private static Icon LoadIcon()
    {
        using var s = typeof(MainForm).Assembly.GetManifestResourceStream("app.ico");
        return s != null ? new Icon(s) : SystemIcons.Application;
    }

    private static readonly (string Label, int Jpeg, int MaxWidth)[] Qualities =
        [("저화질", 40, 1280), ("보통", 60, 1920), ("고화질", 80, 2560)];

    private AppSettings _settings;
    private RelayClient? _client;

    // 상태
    private PcStatus? _status;
    private bool _reachable;
    private string? _error;
    private bool _waking;

    // 위쪽
    private readonly Label _statusLabel = new() { AutoSize = true, Font = Theme.UiFont(11f, FontStyle.Bold), Margin = new Padding(10, 12, 12, 6) };
    private readonly Label _metricsLabel = new() { AutoSize = true, ForeColor = Theme.Sub, Margin = new Padding(12, 13, 6, 6) };
    private readonly Button _wakeBtn = Theme.MakeButton("⏻ 켜기", Theme.Green);
    private readonly Button _offBtn = Theme.MakeButton("⏻ 끄기", Theme.Red);
    private readonly Button _restartBtn = Theme.MakeButton("⟳ 다시 시작");
    private readonly Button _sleepBtn = Theme.MakeButton("☾ 절전");
    private readonly Button _lockBtn = Theme.MakeButton("🔒 잠금");
    private readonly Button _scheduleBtn = Theme.MakeButton("⏱ 예약 종료");
    private readonly Button _cancelBtn = Theme.MakeButton("종료 취소", Theme.Amber);
    private readonly Button _appsBtn = Theme.MakeButton("▦ 프로그램 ▾");
    private readonly Button _keysBtn = Theme.MakeButton("⌨ 특수 키 ▾");
    private readonly Button _qualityBtn = Theme.MakeButton("보통");
    private readonly Button _settingsBtn = Theme.MakeButton("⚙ 설정");
    private readonly ContextMenuStrip _appsMenu = new();
    private readonly ContextMenuStrip _keysMenu = new();

    // 가운데, 아래
    private readonly ScreenView _screen = new() { Dock = DockStyle.Fill };
    private readonly FlowLayoutPanel _taskbar = new()
    {
        Dock = DockStyle.Bottom, Height = 70, WrapContents = false, AutoScroll = true,
        BackColor = Theme.Card, Padding = new Padding(6, 4, 6, 0),
    };
    private readonly Dictionary<long, Image?> _windowIcons = [];
    private readonly Dictionary<int, Image?> _appIcons = [];
    private List<PcWindow> _windows = [];

    // 트레이
    private readonly NotifyIcon _tray = new();
    private bool _exiting;
    private bool _trayHintShown;

    private readonly Channel<JsonObject> _input = Channel.CreateUnbounded<JsonObject>();
    private readonly CancellationTokenSource _stop = new();
    private int _screenWidth, _screenHeight;
    private readonly ToolTip _tips = new();
    private bool _screenError;
    private bool _screenMessageFromToast;
    private int _toastId;

    public MainForm()
    {
        _settings = AppSettings.Load();
        Text = "PC 전원 리모컨";
        Icon = AppIcon;
        BackColor = Theme.Bg;
        ForeColor = Theme.Text;
        Font = Theme.UiFont();
        MinimumSize = new Size(900, 600);
        Size = new Size(1400, 900);
        StartPosition = FormStartPosition.CenterScreen;
        KeyPreview = false;

        var top = new FlowLayoutPanel
        {
            Dock = DockStyle.Top, AutoSize = true, WrapContents = true, BackColor = Theme.Card, Padding = new Padding(4, 0, 4, 0),
        };
        top.Controls.AddRange([_statusLabel, _wakeBtn, _offBtn, _restartBtn, _sleepBtn, _lockBtn, _scheduleBtn, _cancelBtn,
            _appsBtn, _keysBtn, _qualityBtn, _settingsBtn, _metricsLabel]);
        _cancelBtn.Visible = false;
        Theme.StyleMenu(_appsMenu);
        Theme.StyleMenu(_keysMenu);
        BuildKeysMenu();

        Controls.Add(_screen);
        Controls.Add(_taskbar);
        Controls.Add(top);

        _wakeBtn.Click += async (_, _) => await Wake();
        _offBtn.Click += async (_, _) =>
        {
            if (Confirm($"PC를 끌까요?\n{_settings.ShutdownDelaySeconds}초 뒤에 Windows가 종료됩니다. 저장하지 않은 작업은 사라질 수 있습니다."))
                await Act(c => c.Shutdown(_settings.ShutdownDelaySeconds), "PC를 끄는 중입니다");
        };
        _restartBtn.Click += async (_, _) =>
        {
            if (Confirm($"PC를 다시 시작할까요?\n{_settings.ShutdownDelaySeconds}초 뒤에 다시 시작합니다."))
                await Act(c => c.Restart(_settings.ShutdownDelaySeconds), "PC를 다시 시작합니다");
        };
        _sleepBtn.Click += async (_, _) =>
        {
            if (Confirm("PC를 절전 모드로 전환할까요?\n‘켜기’로 다시 깨울 수 있습니다."))
                await Act(c => c.Sleep(), "PC를 절전 모드로 전환합니다");
        };
        _lockBtn.Click += async (_, _) => await Act(c => c.Lock(), "PC를 잠갔습니다");
        _scheduleBtn.Click += async (_, _) =>
        {
            using var f = new ScheduleForm();
            if (f.ShowDialog(this) == DialogResult.OK)
                await Act(c => c.Shutdown(f.Minutes * 60), $"{Duration(f.Minutes * 60)} 뒤에 PC가 꺼집니다");
        };
        _cancelBtn.Click += async (_, _) => await Act(c => c.Cancel(), "종료를 취소했습니다");
        _appsBtn.Click += async (_, _) => await ShowAppsMenu();
        _keysBtn.Click += (_, _) => _keysMenu.Show(_keysBtn, new Point(0, _keysBtn.Height));
        _qualityBtn.Click += (_, _) =>
        {
            _settings = _settings with { Quality = (_settings.Quality + 1) % Qualities.Length };
            _settings.Save();
            UpdateUi();
        };
        _settingsBtn.Click += (_, _) => OpenSettings();
        _screen.Input += ev => _input.Writer.TryWrite(ev);

        SetupTray();
        UpdateUi();
    }

    // ───────────── 시작 / 종료 ─────────────

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        if (!_settings.IsConfigured) OpenSettings();
        ResetClient();
        _ = StatusLoop();
        _ = MetricsLoop();
        _ = ScreenLoop();
        _ = WindowsLoop();
        _ = Task.Run(InputLoop);
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        // 창을 닫으면 트레이로 숨김 (트레이 메뉴의 '종료'로 완전히 끝냄)
        if (!_exiting && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            if (!_trayHintShown)
            {
                _trayHintShown = true;
                _tray.ShowBalloonTip(3000, "PC 전원 리모컨", "작업 표시줄 오른쪽 트레이에서 계속 실행됩니다. 완전히 끄려면 트레이 아이콘 → 종료", ToolTipIcon.Info);
            }
            return;
        }
        _stop.Cancel();
        _tray.Visible = false;
        base.OnFormClosing(e);
    }

    private void ExitApp()
    {
        _exiting = true;
        Close();
    }

    private void SetupTray()
    {
        var menu = new ContextMenuStrip();
        Theme.StyleMenu(menu);
        menu.Items.Add("열기", null, (_, _) => ShowWindow());
        menu.Items.Add("PC 켜기", null, async (_, _) => await Wake());
        menu.Items.Add("PC 끄기", null, async (_, _) =>
        {
            ShowWindow();
            if (Confirm("PC를 끌까요?"))
                await Act(c => c.Shutdown(_settings.ShutdownDelaySeconds), "PC를 끄는 중입니다");
        });
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("종료", null, (_, _) => ExitApp());
        _tray.Icon = AppIcon;
        _tray.Text = "PC 전원 리모컨";
        _tray.ContextMenuStrip = menu;
        _tray.Visible = true;
        _tray.DoubleClick += (_, _) => ShowWindow();
    }

    private void ShowWindow()
    {
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
    }

    private void OpenSettings()
    {
        using var f = new SettingsForm(_settings);
        if (f.ShowDialog(this) == DialogResult.OK)
        {
            _settings = f.Result;
            ResetClient();
            _appIcons.Clear();
            _ = RefreshStatus();
        }
    }

    private void ResetClient()
    {
        _client?.Dispose();
        _client = _settings.IsConfigured ? new RelayClient(_settings.RelayUrl, _settings.Token) : null;
    }

    // ───────────── 상태 / 버튼 ─────────────

    private bool PcOn => _reachable && _status is { On: true };
    private bool AgentReady => PcOn && _status is { Agent: true };

    private void UpdateUi()
    {
        string text;
        Color color;
        if (!_settings.IsConfigured) { text = "● 설정이 필요합니다"; color = Theme.Dim; }
        else if (!_reachable) { text = "● NAS에 연결되지 않음"; color = Theme.Red; }
        else if (_status is { On: true, Pending: true })
        {
            var left = _status.ShutdownAt is { } at ? (int)Math.Max(0, (at - DateTimeOffset.Now).TotalSeconds) : 0;
            var what = _status.PendingAction == "restart" ? "다시 시작" : "종료";
            text = left > 0 ? $"● {Duration(left)} 후 {what}" : $"● PC {what} 중";
            color = Theme.Amber;
        }
        else if (_status is { On: true }) { text = "● PC 켜짐 · " + (_status.Hostname ?? ""); color = Theme.Green; }
        else if (_waking) { text = "● PC를 켜는 중…"; color = Theme.Amber; }
        else { text = "● PC 꺼짐"; color = Theme.Red; }
        _statusLabel.Text = text.TrimEnd(' ', '·');
        _statusLabel.ForeColor = color;

        _wakeBtn.Enabled = _reachable && !PcOn && !_waking;
        foreach (var b in new[] { _offBtn, _restartBtn, _sleepBtn, _lockBtn, _scheduleBtn, _appsBtn })
            b.Enabled = AgentReady && _status is { Pending: false };
        _cancelBtn.Visible = _status is { On: true, Pending: true };
        _keysBtn.Enabled = PcOn;
        _qualityBtn.Text = "화질: " + Qualities[_settings.Quality].Label;

        if (!PcOn)
        {
            _metricsLabel.Text = "";
            if (_taskbar.Controls.Count > 0) { _taskbar.Controls.Clear(); _windows = []; }
        }
        var screenMessage = !_settings.IsConfigured ? "⚙ 설정에서 NAS 주소와 앱 토큰을 입력하세요"
            : !_reachable ? _error ?? "NAS에 연결되지 않았습니다"
            : !PcOn ? (_waking ? "PC를 켜는 중입니다. 보통 20~60초 걸립니다." : "PC가 꺼져 있습니다. 위의 ‘⏻ 켜기’를 누르세요.")
            : _status is { Agent: false } ? _status.AgentError ?? "PC 에이전트가 응답하지 않습니다"
            : null;
        if (screenMessage != null && !_screen.HasFrame) _screen.ClearFrame(screenMessage);
        else if (screenMessage != null && !PcOn) _screen.ClearFrame(screenMessage);
    }

    private async Task RefreshStatus()
    {
        if (_client is not { } c) { _reachable = false; UpdateUi(); return; }
        try
        {
            _status = await c.Status();
            _reachable = true;
            _error = null;
            if (_status.On && _waking)
            {
                _waking = false;
                _tray.ShowBalloonTip(3000, "PC 전원 리모컨", "PC가 켜졌습니다", ToolTipIcon.Info);
            }
        }
        catch (RelayException e)
        {
            _reachable = false;
            _error = e.Message;
        }
        UpdateUi();
    }

    private async Task StatusLoop()
    {
        while (!_stop.IsCancellationRequested)
        {
            await RefreshStatus();
            await Delay(_waking ? 3000 : 5000);
        }
    }

    private async Task MetricsLoop()
    {
        while (!_stop.IsCancellationRequested)
        {
            if (AgentReady && Visible && _client is { } c)
            {
                try
                {
                    var m = await c.Metrics();
                    string P(double? v) => v is { } d ? $"{Math.Round(d)}%" : "—";
                    var ram = m.RamUsedGb is { } u && m.RamTotalGb is { } t ? $" ({u}/{t} GB)" : "";
                    _metricsLabel.Text = $"CPU {P(m.Cpu)}   GPU {P(m.Gpu)}   RAM {P(m.RamPercent)}{ram}   " +
                                         $"↓{Rate(m.DownBps)} ↑{Rate(m.UpBps)}";
                }
                catch (RelayException) { /* 다음에 다시 */ }
            }
            await Delay(2000);
        }
    }

    // ───────────── 전원 동작 ─────────────

    private async Task Wake()
    {
        if (_client is not { } c) return;
        try
        {
            await c.Wake();
            _waking = true;
            Toast("켜기 신호를 보냈습니다. 보통 20~60초 걸립니다.");
            UpdateUi();
            // 2분 안에 켜지지 않으면 알림
            var started = DateTime.Now;
            while (_waking && DateTime.Now - started < TimeSpan.FromMinutes(2)) await Delay(3000);
            if (_waking)
            {
                _waking = false;
                UpdateUi();
                MessageBox.Show(this, "2분 안에 PC가 켜지지 않았습니다. BIOS·랜카드 설정을 확인하세요.", Text,
                    MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
        }
        catch (RelayException e) { ShowError(e.Message); }
    }

    private async Task Act(Func<RelayClient, Task> action, string done)
    {
        if (_client is not { } c) return;
        try
        {
            await action(c);
            Toast(done);
        }
        catch (RelayException e) { ShowError(e.Message); }
        await RefreshStatus();
    }

    // ───────────── 프로그램 실행 ─────────────

    private async Task ShowAppsMenu()
    {
        if (_client is not { } c) return;
        _appsMenu.Items.Clear();
        try
        {
            var apps = await c.Apps();
            foreach (var app in apps)
            {
                if (app.HasIcon && !_appIcons.ContainsKey(app.Id))
                    _appIcons[app.Id] = await LoadImage(() => c.AppIcon(app.Id));
                var item = new ToolStripMenuItem(app.Name, _appIcons.GetValueOrDefault(app.Id));
                item.Click += async (_, _) => await Act(cl => cl.Launch(app.Id), $"{app.Name} 실행");
                _appsMenu.Items.Add(item);
            }
            if (apps.Count == 0) _appsMenu.Items.Add(new ToolStripMenuItem("등록된 프로그램이 없습니다") { Enabled = false });
            _appsMenu.Items.Add(new ToolStripSeparator());
            _appsMenu.Items.Add(new ToolStripMenuItem("목록은 PC의 C:\\Program Files\\PcPowerAgent\\apps.json 에서 바꿉니다") { Enabled = false });
        }
        catch (RelayException e)
        {
            _appsMenu.Items.Add(new ToolStripMenuItem(e.Message) { Enabled = false });
        }
        _appsMenu.Show(_appsBtn, new Point(0, _appsBtn.Height));
    }

    private void BuildKeysMenu()
    {
        // 노트북에서 직접 누르면 노트북 Windows 가 가로채는 키들
        foreach (var (label, combo) in new[]
                 {
                     ("⊞ 시작 메뉴 (Win)", "win"), ("Alt + Tab (창 전환)", "alt+tab"), ("Win + D (바탕 화면)", "win+d"),
                     ("Win + E (탐색기)", "win+e"), ("작업 관리자 (Ctrl+Shift+Esc)", "ctrl+shift+esc"),
                     ("한/영", "hangul"), ("창 최대화 (Win+↑)", "win+up"), ("창 최소화 (Win+↓)", "win+down"),
                     ("볼륨 +", "volup"), ("볼륨 −", "voldown"), ("음소거", "mute"), ("재생/일시정지", "playpause"),
                 })
        {
            _keysMenu.Items.Add(label, null, (_, _) =>
            {
                _input.Writer.TryWrite(new JsonObject { ["type"] = "key", ["key"] = combo });
                _screen.Focus();
            });
        }
    }

    // ───────────── PC 화면 ─────────────

    private async Task ScreenLoop()
    {
        while (!_stop.IsCancellationRequested)
        {
            if (!(AgentReady && Visible && WindowState != FormWindowState.Minimized && _client is { } c))
            {
                await Delay(500);
                continue;
            }
            var started = Environment.TickCount64;
            try
            {
                var hadError = _screenError;
                var q = Qualities[_settings.Quality];
                var width = Math.Clamp(_screen.Width, 640, q.MaxWidth);
                var frame = await c.Screen(width, q.Jpeg);
                using var ms = new MemoryStream(frame.Jpeg);
                var img = Image.FromStream(ms, false, true);
                var copy = new Bitmap(img);
                img.Dispose();
                _screen.SetFrame(copy);
                _screenError = false;
                if (hadError || !_screenMessageFromToast) _screen.SetMessage(null);
                _screenWidth = frame.Width;
                _screenHeight = frame.Height;
                Text = _screenWidth > 0 ? $"PC 전원 리모컨 · {_status?.Hostname} {_screenWidth}×{_screenHeight}" : "PC 전원 리모컨";
            }
            catch (RelayException e)
            {
                _screenError = true;
                _screenMessageFromToast = false;
                _screen.SetMessage(e.Message);
                await Delay(2000);
            }
            catch (ArgumentException)
            {
                // 깨진 이미지: 다음 장을 받음
            }
            var wait = 90 - (int)(Environment.TickCount64 - started);
            if (wait > 0) await Delay(wait);
        }
    }

    /// <summary>입력은 순서대로 보내고, 마우스 이동은 가장 최근 것만 보냄</summary>
    private async Task InputLoop()
    {
        var reader = _input.Reader;
        while (await reader.WaitToReadAsync(_stop.Token).AsTask().ContinueWith(t => !t.IsCanceled && t.Result))
        {
            while (reader.TryRead(out var ev))
            {
                if ((string?)ev["type"] == "move")
                {
                    while (reader.TryPeek(out var next) && (string?)next["type"] == "move") reader.TryRead(out ev);
                }
                var c = _client;
                if (c == null) continue;
                try { await c.Input(ev!); }
                catch (RelayException e)
                {
                    BeginInvoke(() => _screen.SetMessage(e.Message));
                }
            }
        }
    }

    // ───────────── 작업 표시줄 ─────────────

    private async Task WindowsLoop()
    {
        while (!_stop.IsCancellationRequested)
        {
            if (AgentReady && Visible && _client is { } c)
            {
                try
                {
                    var list = await c.Windows();
                    await UpdateTaskbar(c, list);
                }
                catch (RelayException) { /* 다음에 다시 */ }
            }
            await Delay(2500);
        }
    }

    private async Task UpdateTaskbar(RelayClient c, List<PcWindow> list)
    {
        if (list.SequenceEqual(_windows)) return;
        _windows = list;
        foreach (var w in list.Where(w => !_windowIcons.ContainsKey(w.Id)))
            _windowIcons[w.Id] = await LoadImage(() => c.WindowIcon(w.Id));

        _taskbar.SuspendLayout();
        var old = _taskbar.Controls.Cast<Control>().ToList();
        _taskbar.Controls.Clear();
        foreach (var o in old)
        {
            (o as Button)?.Image?.Dispose();
            o.ContextMenuStrip?.Dispose();
            o.Dispose();
        }
        foreach (var w in list)
        {
            var b = new Button
            {
                Text = w.Title.Length > 14 ? w.Title[..13] + "…" : w.Title,
                Image = _windowIcons.GetValueOrDefault(w.Id) is { } icon ? new Bitmap(icon, new Size(28, 28)) : null,
                TextImageRelation = TextImageRelation.ImageAboveText,
                Size = new Size(110, 60),
                FlatStyle = FlatStyle.Flat,
                BackColor = w.Active ? Theme.Border : Theme.Card,
                ForeColor = w.Minimized ? Theme.Dim : w.Active ? Theme.Text : Theme.Sub,
                Font = Theme.UiFont(8.5f, w.Active ? FontStyle.Bold : FontStyle.Regular),
                Margin = new Padding(3, 2, 3, 2),
                Cursor = Cursors.Hand,
                UseVisualStyleBackColor = false,
            };
            b.FlatAppearance.BorderColor = w.Active ? Theme.Green : Theme.Card;
            b.FlatAppearance.MouseOverBackColor = Theme.Border;
            _tips.SetToolTip(b, w.Title + (w.Process != null ? $"  ({w.Process})" : ""));
            b.Click += async (_, _) => await WindowAct(w, "activate");
            var menu = new ContextMenuStrip();
            Theme.StyleMenu(menu);
            menu.Items.Add("전환", null, async (_, _) => await WindowAct(w, "activate"));
            menu.Items.Add("최대화 / 원래 크기", null, async (_, _) => await WindowAct(w, "maximize"));
            menu.Items.Add("최소화", null, async (_, _) => await WindowAct(w, "minimize"));
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("닫기", null, async (_, _) => await WindowAct(w, "close"));
            b.ContextMenuStrip = menu;
            _taskbar.Controls.Add(b);
        }
        _taskbar.ResumeLayout();
    }

    private async Task WindowAct(PcWindow w, string action)
    {
        if (_client is not { } c) return;
        try { await c.WindowAction(w.Id, action); }
        catch (RelayException e) { ShowError(e.Message); }
        _screen.Focus();
        await Delay(250);
        try { await UpdateTaskbar(c, await c.Windows()); } catch (RelayException) { }
    }

    // ───────────── 도우미 ─────────────

    private static async Task<Image?> LoadImage(Func<Task<byte[]>> get)
    {
        try
        {
            var bytes = await get();
            using var ms = new MemoryStream(bytes);
            using var img = Image.FromStream(ms);
            return new Bitmap(img);
        }
        catch { return null; }
    }

    private Task Delay(int ms) => Task.Delay(ms, _stop.Token).ContinueWith(_ => { }, TaskScheduler.FromCurrentSynchronizationContext());

    private bool Confirm(string message) =>
        MessageBox.Show(this, message, "PC 전원 리모컨", MessageBoxButtons.YesNo, MessageBoxIcon.Question, MessageBoxDefaultButton.Button2) == DialogResult.Yes;

    private void ShowError(string message) =>
        MessageBox.Show(this, message, "PC 전원 리모컨", MessageBoxButtons.OK, MessageBoxIcon.Warning);

    private void Toast(string message)
    {
        if (!Visible)
        {
            _tray.ShowBalloonTip(2500, "PC 전원 리모컨", message, ToolTipIcon.Info);
            return;
        }
        _screenMessageFromToast = true;
        _screen.SetMessage(message);
        var id = ++_toastId;
        // 3초 뒤 안내 지우기
        _ = Delay(3000).ContinueWith(_ =>
        {
            if (id != _toastId) return;
            _screenMessageFromToast = false;
            if (_screen.HasFrame && !_screenError) _screen.SetMessage(null);
        }, TaskScheduler.FromCurrentSynchronizationContext());
    }

    private static string Duration(int seconds)
    {
        var parts = new List<string>();
        if (seconds >= 3600) parts.Add($"{seconds / 3600}시간");
        if (seconds % 3600 >= 60) parts.Add($"{seconds % 3600 / 60}분");
        if (seconds < 3600 && seconds % 60 > 0 || seconds == 0) parts.Add($"{seconds % 60}초");
        return string.Join(" ", parts);
    }

    private static string Rate(double? bytesPerSec)
    {
        if (bytesPerSec is not { } b) return "—";
        var bits = b * 8;
        return bits >= 1e9 ? $"{bits / 1e9:0.0} Gbps" : bits >= 1e6 ? $"{bits / 1e6:0.0} Mbps" : bits >= 1e3 ? $"{bits / 1e3:0} Kbps" : $"{bits:0} bps";
    }
}
