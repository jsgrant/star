namespace PcPowerDesktop;

/// <summary>NAS 주소와 앱 토큰 입력 (휴대폰 앱 설정과 같은 값)</summary>
sealed class SettingsForm : Form
{
    private readonly TextBox _url = new() { Width = 360 };
    private readonly TextBox _token = new() { Width = 360, UseSystemPasswordChar = true };
    private readonly NumericUpDown _delay = new() { Minimum = 0, Maximum = 600, Width = 80 };
    private readonly Label _result = new() { AutoSize = true, MaximumSize = new Size(440, 0) };
    private readonly Button _test = Theme.MakeButton("연결 테스트");
    private readonly Button _save = Theme.MakeButton("저장", Theme.Green);

    public AppSettings Result { get; private set; }

    public SettingsForm(AppSettings current)
    {
        Result = current;
        Text = "설정 - PC 전원 리모컨";
        Icon = MainForm.AppIcon;
        BackColor = Theme.Bg;
        ForeColor = Theme.Text;
        Font = Theme.UiFont();
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = MinimizeBox = false;
        StartPosition = FormStartPosition.CenterParent;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Padding = new Padding(16);

        _url.Text = current.RelayUrl;
        _token.Text = current.Token;
        _delay.Value = Math.Clamp(current.ShutdownDelaySeconds, 0, 600);
        foreach (var c in new Control[] { _url, _token, _delay })
        {
            c.BackColor = Theme.Card;
            c.ForeColor = Theme.Text;
        }

        var layout = new TableLayoutPanel { ColumnCount = 2, AutoSize = true, Dock = DockStyle.Fill };
        void Row(string label, Control c)
        {
            layout.Controls.Add(new Label { Text = label, AutoSize = true, ForeColor = Theme.Sub, Anchor = AnchorStyles.Left, Margin = new Padding(0, 8, 12, 8) });
            layout.Controls.Add(c);
        }
        var hint = new Label
        {
            Text = "휴대폰 앱 설정과 같은 값을 넣으세요.\nNAS 주소: Tailscale 주소 (예: 100.x.x.x:8787), 앱 토큰: APP_TOKEN",
            AutoSize = true, ForeColor = Theme.Dim, Margin = new Padding(0, 0, 0, 10),
        };
        layout.Controls.Add(hint);
        layout.SetColumnSpan(hint, 2);
        Row("NAS 주소", _url);
        Row("앱 토큰", _token);
        Row("종료 대기 시간(초)", _delay);
        layout.Controls.Add(_result);
        layout.SetColumnSpan(_result, 2);
        var buttons = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.RightToLeft, Dock = DockStyle.Fill };
        buttons.Controls.Add(_save);
        buttons.Controls.Add(_test);
        layout.Controls.Add(buttons);
        layout.SetColumnSpan(buttons, 2);
        Controls.Add(layout);

        _url.TextChanged += (_, _) => _result.Text = "";
        _token.TextChanged += (_, _) => _result.Text = "";
        _test.Click += async (_, _) =>
        {
            _test.Enabled = false;
            _result.ForeColor = Theme.Sub;
            _result.Text = "확인 중…";
            try
            {
                using var c = new RelayClient(AppSettings.NormalizeUrl(_url.Text), _token.Text.Trim());
                var st = await c.Status();
                _result.ForeColor = Theme.Green;
                _result.Text = "연결 성공 · PC " + (st.On ? "켜짐" : "꺼짐");
            }
            catch (Exception ex)
            {
                _result.ForeColor = Theme.Red;
                _result.Text = ex is RelayException ? ex.Message : $"주소 형식을 확인하세요 ({ex.Message})";
            }
            finally
            {
                _test.Enabled = true;
            }
        };
        _save.Click += (_, _) =>
        {
            if (_url.Text.Trim().Length == 0 || _token.Text.Trim().Length == 0)
            {
                _result.ForeColor = Theme.Red;
                _result.Text = "NAS 주소와 앱 토큰을 모두 입력하세요";
                return;
            }
            Result = current with
            {
                RelayUrl = AppSettings.NormalizeUrl(_url.Text),
                Token = _token.Text.Trim(),
                ShutdownDelaySeconds = (int)_delay.Value,
            };
            Result.Save();
            DialogResult = DialogResult.OK;
            Close();
        };
        AcceptButton = _save;
    }
}

/// <summary>예약 종료 시간 고르기</summary>
sealed class ScheduleForm : Form
{
    public int Minutes { get; private set; }

    public ScheduleForm()
    {
        Text = "예약 종료";
        Icon = MainForm.AppIcon;
        BackColor = Theme.Bg;
        ForeColor = Theme.Text;
        Font = Theme.UiFont();
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = MinimizeBox = false;
        StartPosition = FormStartPosition.CenterParent;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Padding = new Padding(16);

        var panel = new FlowLayoutPanel { FlowDirection = FlowDirection.TopDown, AutoSize = true, Dock = DockStyle.Fill };
        panel.Controls.Add(new Label { Text = "정한 시간이 지나면 PC가 꺼집니다. 그 전에는 '종료 취소'로 멈출 수 있습니다.", AutoSize = true, ForeColor = Theme.Sub });
        var presets = new FlowLayoutPanel { AutoSize = true };
        foreach (var (min, label) in new[] { (30, "30분 뒤"), (60, "1시간 뒤"), (90, "1시간 30분 뒤"), (120, "2시간 뒤") })
        {
            var b = Theme.MakeButton(label);
            b.Click += (_, _) => { Minutes = min; DialogResult = DialogResult.OK; Close(); };
            presets.Controls.Add(b);
        }
        panel.Controls.Add(presets);
        var custom = new FlowLayoutPanel { AutoSize = true };
        var num = new NumericUpDown { Minimum = 1, Maximum = 1440, Value = 45, Width = 80, BackColor = Theme.Card, ForeColor = Theme.Text };
        custom.Controls.Add(new Label { Text = "직접 입력", AutoSize = true, ForeColor = Theme.Sub, Margin = new Padding(3, 12, 6, 3) });
        custom.Controls.Add(num);
        custom.Controls.Add(new Label { Text = "분 뒤", AutoSize = true, ForeColor = Theme.Sub, Margin = new Padding(3, 12, 6, 3) });
        var ok = Theme.MakeButton("예약", Theme.Amber);
        ok.Click += (_, _) => { Minutes = (int)num.Value; DialogResult = DialogResult.OK; Close(); };
        custom.Controls.Add(ok);
        panel.Controls.Add(custom);
        Controls.Add(panel);
    }
}
