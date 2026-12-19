// PC 화면을 보여 주고, 노트북의 마우스/키보드 입력을 그대로 PC에 전달하는 컨트롤
using System.Drawing.Drawing2D;
using System.Text.Json.Nodes;

namespace PcPowerDesktop;

sealed class ScreenView : Control
{
    private Image? _frame;
    private string? _message = "불러오는 중…";
    private readonly HashSet<int> _pressedKeys = [];
    private bool _leftDown, _rightDown, _middleDown;

    /// <summary>PC로 보낼 입력 이벤트</summary>
    public event Action<JsonObject>? Input;

    public ScreenView()
    {
        SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.AllPaintingInWmPaint |
                 ControlStyles.UserPaint | ControlStyles.Selectable | ControlStyles.ResizeRedraw, true);
        TabStop = true;
        BackColor = Color.Black;
        ForeColor = Theme.Sub;
        // 한글 입력은 노트북이 아니라 PC 쪽 입력기가 처리하도록 (한/영 키도 PC로 전달)
        ImeMode = ImeMode.Disable;
        Cursor = Cursors.Default;
    }

    public bool HasFrame => _frame != null;

    public void SetFrame(Image image)
    {
        var old = _frame;
        _frame = image;
        old?.Dispose();
        Invalidate();
    }

    public void ClearFrame(string message)
    {
        _frame?.Dispose();
        _frame = null;
        _message = message;
        Invalidate();
    }

    /// <summary>화면은 그대로 두고 위에 안내 문구만 표시 (null 이면 지움)</summary>
    public void SetMessage(string? message)
    {
        _message = message;
        Invalidate();
    }

    private Rectangle FitRect()
    {
        if (_frame == null || _frame.Width == 0 || _frame.Height == 0) return ClientRectangle;
        var scale = Math.Min((double)Width / _frame.Width, (double)Height / _frame.Height);
        int w = (int)(_frame.Width * scale), h = (int)(_frame.Height * scale);
        return new Rectangle((Width - w) / 2, (Height - h) / 2, w, h);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(Color.Black);
        if (_frame != null)
        {
            g.InterpolationMode = InterpolationMode.HighQualityBilinear;
            g.DrawImage(_frame, FitRect());
        }
        if (_message != null)
        {
            using var font = new Font("Segoe UI", 12f);
            var size = g.MeasureString(_message, font, Width - 40);
            var box = new RectangleF((Width - size.Width) / 2 - 16, (Height - size.Height) / 2 - 10, size.Width + 32, size.Height + 20);
            if (_frame != null)
            {
                using var bg = new SolidBrush(Color.FromArgb(200, 14, 21, 20));
                g.FillRectangle(bg, box);
            }
            using var brush = new SolidBrush(Theme.Sub);
            g.DrawString(_message, font, brush, new RectangleF(box.X + 16, box.Y + 10, size.Width + 2, size.Height + 2));
        }
        if (Focused && _frame != null)
        {
            using var pen = new Pen(Theme.Green, 2);
            g.DrawRectangle(pen, 1, 1, Width - 3, Height - 3);
        }
    }

    protected override void OnGotFocus(EventArgs e) { base.OnGotFocus(e); Invalidate(); }

    protected override void OnLostFocus(EventArgs e)
    {
        base.OnLostFocus(e);
        // 노트북 다른 창으로 넘어가면 PC에서 눌린 채로 남은 키/버튼을 모두 뗌
        foreach (var vk in _pressedKeys) Send(new JsonObject { ["type"] = "keyup", ["vk"] = vk });
        _pressedKeys.Clear();
        if (_leftDown) Send(new JsonObject { ["type"] = "up", ["button"] = "left" });
        if (_rightDown) Send(new JsonObject { ["type"] = "up", ["button"] = "right" });
        if (_middleDown) Send(new JsonObject { ["type"] = "middleup" });
        _leftDown = _rightDown = _middleDown = false;
        Invalidate();
    }

    /// <summary>컨트롤 좌표 → PC 화면 비율(0~1)</summary>
    private (double x, double y)? Fraction(Point p)
    {
        if (_frame == null) return null;
        var r = FitRect();
        if (r.Width <= 0 || r.Height <= 0) return null;
        double fx = (p.X - r.X) / (double)r.Width, fy = (p.Y - r.Y) / (double)r.Height;
        if (fx < -0.01 || fx > 1.01 || fy < -0.01 || fy > 1.01) return null;
        return (Math.Clamp(fx, 0, 1), Math.Clamp(fy, 0, 1));
    }

    private void Send(JsonObject ev) => Input?.Invoke(ev);

    private void SendPoint(string type, Point p, string? button = null)
    {
        var f = Fraction(p);
        if (f == null && type == "move") return;
        var ev = new JsonObject { ["type"] = type };
        if (f is { } v)
        {
            ev["x"] = v.x;
            ev["y"] = v.y;
        }
        if (button != null) ev["button"] = button;
        Send(ev);
    }

    protected override void OnMouseMove(MouseEventArgs e)
    {
        base.OnMouseMove(e);
        SendPoint("move", e.Location);
    }

    protected override void OnMouseDown(MouseEventArgs e)
    {
        base.OnMouseDown(e);
        Focus();
        if (Fraction(e.Location) == null) return;
        switch (e.Button)
        {
            case MouseButtons.Left: _leftDown = true; SendPoint("down", e.Location, "left"); break;
            case MouseButtons.Right: _rightDown = true; SendPoint("down", e.Location, "right"); break;
            case MouseButtons.Middle: _middleDown = true; SendPoint("middledown", e.Location); break;
        }
    }

    protected override void OnMouseUp(MouseEventArgs e)
    {
        base.OnMouseUp(e);
        switch (e.Button)
        {
            case MouseButtons.Left when _leftDown: _leftDown = false; SendPoint("up", e.Location, "left"); break;
            case MouseButtons.Right when _rightDown: _rightDown = false; SendPoint("up", e.Location, "right"); break;
            case MouseButtons.Middle when _middleDown: _middleDown = false; SendPoint("middleup", e.Location); break;
        }
    }

    private int _wheelRemainder;

    protected override void OnMouseWheel(MouseEventArgs e)
    {
        base.OnMouseWheel(e);
        SendPoint("move", e.Location);
        _wheelRemainder += e.Delta;
        var notches = _wheelRemainder / 120;
        if (notches == 0) return;
        _wheelRemainder -= notches * 120;
        Send(new JsonObject { ["type"] = "scroll", ["delta"] = notches });
    }

    // 방향키, Tab, Enter 등도 이 컨트롤이 받도록
    protected override bool IsInputKey(Keys keyData) => true;

    protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
    {
        // 화면에 포커스가 있을 때는 노트북 단축키(Alt+F4 등) 대신 PC로 보냄
        const int WM_KEYDOWN = 0x100, WM_SYSKEYDOWN = 0x104;
        if (Focused && (msg.Msg == WM_KEYDOWN || msg.Msg == WM_SYSKEYDOWN)) return false;
        return base.ProcessCmdKey(ref msg, keyData);
    }

    protected override void OnKeyDown(KeyEventArgs e)
    {
        e.Handled = true;
        e.SuppressKeyPress = true;
        var vk = (int)e.KeyCode;
        if (vk is <= 0 or >= 255) return;
        _pressedKeys.Add(vk);
        Send(new JsonObject { ["type"] = "keydown", ["vk"] = vk });
    }

    protected override void OnKeyUp(KeyEventArgs e)
    {
        e.Handled = true;
        var vk = (int)e.KeyCode;
        if (vk is <= 0 or >= 255) return;
        _pressedKeys.Remove(vk);
        Send(new JsonObject { ["type"] = "keyup", ["vk"] = vk });
    }

    protected override void WndProc(ref Message m)
    {
        // Alt 키를 눌렀다 뗄 때 노트북 창의 메뉴가 활성화되지 않게
        const int WM_SYSKEYDOWN = 0x104, WM_SYSKEYUP = 0x105, WM_SYSCHAR = 0x106;
        if (m.Msg == WM_SYSCHAR) return;
        if (m.Msg == WM_SYSKEYDOWN || m.Msg == WM_SYSKEYUP)
        {
            var e = new KeyEventArgs((Keys)(int)m.WParam | ModifierKeys);
            if (m.Msg == WM_SYSKEYDOWN) OnKeyDown(e); else OnKeyUp(e);
            return;
        }
        base.WndProc(ref m);
    }
}
