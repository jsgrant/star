// Desktop helper: runs in the console session (started by the service with "--desktop").
// Captures the screen as JPEG and replays mouse/keyboard input from the phone.
// Listens on 127.0.0.1 only; the service proxies requests to it.
using System.Collections.Concurrent;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using static Native;

static class DesktopHelper
{
    public static void Run(string[] args)
    {
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        var token = Environment.GetEnvironmentVariable("PCPOWER_HELPER_TOKEN") ?? "";
        var port = int.TryParse(Environment.GetEnvironmentVariable("PCPOWER_HELPER_PORT"), out var p) ? p : HelperManager.Port;
        if (token.Length < 16) return;
        WatchParent();

        var builder = WebApplication.CreateBuilder(new WebApplicationOptions { Args = args, ContentRootPath = AppContext.BaseDirectory });
        builder.WebHost.ConfigureKestrel(k => k.ListenLocalhost(port));
        builder.Logging.ClearProviders();
        var app = builder.Build();
        var worker = new DesktopWorker();

        app.Use(async (ctx, next) =>
        {
            if (ctx.Request.Headers.Authorization.ToString() != $"Bearer {token}") { ctx.Response.StatusCode = 401; return; }
            await next();
        });

        app.MapGet("/screen", async (HttpContext ctx, int? w, int? q) =>
        {
            var (jpeg, sw, sh) = await worker.Run(() => Capture(Math.Clamp(w ?? 1280, 320, 3840), Math.Clamp(q ?? 60, 20, 95)));
            ctx.Response.Headers["X-Screen-Width"] = sw.ToString();
            ctx.Response.Headers["X-Screen-Height"] = sh.ToString();
            ctx.Response.Headers.CacheControl = "no-store";
            return Results.Bytes(jpeg, "image/jpeg");
        });

        app.MapPost("/input", async (InputEvent ev) =>
        {
            var moved = await worker.Run(() => Input.Apply(ev));
            return Results.Ok(new { ok = true, window = moved });
        });

        // 작업 표시줄: 열린 창 목록, 아이콘, 전환/최소화/최대화/닫기
        app.MapGet("/windows", async () => Results.Ok(await worker.Run(Windows.List)));
        app.MapGet("/windows/{id:long}/icon", async (long id) =>
        {
            var png = await worker.Run(() => Windows.Icon(id));
            return png == null ? Results.NotFound() : Results.Bytes(png, "image/png");
        });
        app.MapPost("/windows/{id:long}/{action}", async (long id, string action) =>
        {
            Action<long> fn = action switch
            {
                "activate" => Windows.Activate,
                "minimize" => Windows.Minimize,
                "maximize" => Windows.ToggleMaximize,
                "close" => Windows.Close,
                _ => throw new ArgumentException("알 수 없는 창 동작: " + action),
            };
            try
            {
                await worker.Run(() => { fn(id); return true; });
                return Results.Ok(new { ok = true });
            }
            catch (ArgumentException e)
            {
                return Results.Json(new { error = e.Message }, statusCode: 400);
            }
        });

        app.Run();
    }

    /// <summary>Exit when the service that started us is gone.</summary>
    private static void WatchParent()
    {
        if (!int.TryParse(Environment.GetEnvironmentVariable("PCPOWER_PARENT_PID"), out var pid)) return;
        new Thread(() =>
        {
            while (true)
            {
                Thread.Sleep(5000);
                try { if (System.Diagnostics.Process.GetProcessById(pid).HasExited) Environment.Exit(0); }
                catch { Environment.Exit(0); }
            }
        }) { IsBackground = true }.Start();
    }

    private static readonly ImageCodecInfo Jpeg = ImageCodecInfo.GetImageEncoders().First(c => c.MimeType == "image/jpeg");

    private static (byte[] jpeg, int w, int h) Capture(int maxWidth, int quality)
    {
        int sw = GetSystemMetrics(SM_CXSCREEN), sh = GetSystemMetrics(SM_CYSCREEN);
        var screenDc = GetDC(IntPtr.Zero);
        var memDc = CreateCompatibleDC(screenDc);
        var hbmp = CreateCompatibleBitmap(screenDc, sw, sh);
        var old = SelectObject(memDc, hbmp);
        try
        {
            BitBlt(memDc, 0, 0, sw, sh, screenDc, 0, 0, SRCCOPY | CAPTUREBLT);
            DrawCursor(memDc);
            SelectObject(memDc, old);
            using var full = Image.FromHbitmap(hbmp);
            var scale = Math.Min(1.0, (double)maxWidth / sw);
            int tw = Math.Max(1, (int)(sw * scale)), th = Math.Max(1, (int)(sh * scale));
            using var outBmp = new Bitmap(tw, th, PixelFormat.Format24bppRgb);
            using (var g = Graphics.FromImage(outBmp))
            {
                g.InterpolationMode = scale < 1 ? InterpolationMode.HighQualityBilinear : InterpolationMode.NearestNeighbor;
                g.DrawImage(full, 0, 0, tw, th);
            }
            using var ms = new MemoryStream();
            using var ep = new EncoderParameters(1);
            ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)quality);
            outBmp.Save(ms, Jpeg, ep);
            return (ms.ToArray(), sw, sh);
        }
        finally
        {
            DeleteObject(hbmp);
            DeleteDC(memDc);
            ReleaseDC(IntPtr.Zero, screenDc);
        }
    }

    private static void DrawCursor(IntPtr hdc)
    {
        var ci = new CURSORINFO { cbSize = Marshal.SizeOf<CURSORINFO>() };
        if (!GetCursorInfo(ref ci) || (ci.flags & 1) == 0 || ci.hCursor == IntPtr.Zero) return;
        int hx = 0, hy = 0;
        if (GetIconInfo(ci.hCursor, out var info))
        {
            hx = info.xHotspot; hy = info.yHotspot;
            if (info.hbmMask != IntPtr.Zero) DeleteObject(info.hbmMask);
            if (info.hbmColor != IntPtr.Zero) DeleteObject(info.hbmColor);
        }
        DrawIconEx(hdc, ci.pt.X - hx, ci.pt.Y - hy, ci.hCursor, 0, 0, 0, IntPtr.Zero, 3);
    }
}

/// <summary>
/// Runs desktop work on one dedicated thread that follows the input desktop
/// (normal desktop, lock/login screen, UAC prompt).
/// </summary>
class DesktopWorker
{
    private readonly BlockingCollection<Action> _queue = new();
    private IntPtr _desk;

    public DesktopWorker()
    {
        new Thread(() =>
        {
            foreach (var job in _queue.GetConsumingEnumerable()) job();
        }) { IsBackground = true, Name = "desktop" }.Start();
    }

    public Task<T> Run<T>(Func<T> fn)
    {
        var tcs = new TaskCompletionSource<T>(TaskCreationOptions.RunContinuationsAsynchronously);
        _queue.Add(() =>
        {
            try { SwitchToInputDesktop(); tcs.SetResult(fn()); }
            catch (Exception e) { tcs.SetException(e); }
        });
        return tcs.Task;
    }

    private void SwitchToInputDesktop()
    {
        var d = OpenInputDesktop(0, false, 0x10000000 /* GENERIC_ALL */);
        if (d == IntPtr.Zero) return;
        if (SetThreadDesktop(d))
        {
            if (_desk != IntPtr.Zero) CloseDesktop(_desk);
            _desk = d;
        }
        else CloseDesktop(d);
    }
}

/// <summary>Input from the phone. x/y are 0..1 fractions of the primary screen.</summary>
/// movewindow: (x, y) 에 있는 창을 (dx, dy) 만큼 이동 (모두 화면 비율)
/// keydown/keyup: vk(가상 키 코드)를 누르거나 뗌 (노트북 프로그램이 실제 키보드를 그대로 전달할 때)
record InputEvent(string Type, double? X, double? Y, string? Button, int? Delta, string? Text, string? Key, double? Dx = null, double? Dy = null, int? Vk = null);

static class Input
{
    /// <summary>Returns the id of the moved window for "movewindow", otherwise null.</summary>
    public static long? Apply(InputEvent ev)
    {
        switch (ev.Type)
        {
            case "movewindow":
                return ev.X is { } x && ev.Y is { } y ? Windows.MoveAt(x, y, ev.Dx ?? 0, ev.Dy ?? 0) : null;
            case "move": Move(ev); break;
            case "click": Move(ev); Click(ev.Button); break;
            case "doubleclick": Move(ev); Click(ev.Button); Click(ev.Button); break;
            case "down": Move(ev); Mouse(ev.Button == "right" ? MOUSEEVENTF_RIGHTDOWN : MOUSEEVENTF_LEFTDOWN); break;
            case "up": Move(ev); Mouse(ev.Button == "right" ? MOUSEEVENTF_RIGHTUP : MOUSEEVENTF_LEFTUP); break;
            case "scroll": Mouse(MOUSEEVENTF_WHEEL, (uint)((ev.Delta ?? 0) * 120)); break;
            case "text": TypeText(ev.Text ?? ""); break;
            case "key": PressCombo(ev.Key ?? ""); break;
            case "keydown":
            case "keyup":
                if (ev.Vk is not (> 0 and < 255)) throw new ArgumentException("키 코드가 올바르지 않습니다");
                var vk = (ushort)ev.Vk.Value;
                Key(vk, '\0', (ev.Type == "keyup" ? KEYEVENTF_KEYUP : 0) | (Extended.Contains(vk) ? KEYEVENTF_EXTENDEDKEY : 0));
                break;
            case "middledown": Move(ev); Mouse(0x20 /* MIDDLEDOWN */); break;
            case "middleup": Move(ev); Mouse(0x40 /* MIDDLEUP */); break;
            default: throw new ArgumentException("알 수 없는 입력 종류: " + ev.Type);
        }
        return null;
    }

    private static void Move(InputEvent ev)
    {
        if (ev.X is not { } x || ev.Y is not { } y) return;
        var mi = new MOUSEINPUT
        {
            dx = (int)Math.Round(Math.Clamp(x, 0, 1) * 65535),
            dy = (int)Math.Round(Math.Clamp(y, 0, 1) * 65535),
            dwFlags = MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE,
        };
        Send(new INPUT { type = INPUT_MOUSE, U = new InputUnion { mi = mi } });
    }

    private static void Click(string? button)
    {
        var right = button == "right";
        Mouse(right ? MOUSEEVENTF_RIGHTDOWN : MOUSEEVENTF_LEFTDOWN);
        Mouse(right ? MOUSEEVENTF_RIGHTUP : MOUSEEVENTF_LEFTUP);
    }

    private static void Mouse(uint flags, uint data = 0) =>
        Send(new INPUT { type = INPUT_MOUSE, U = new InputUnion { mi = new MOUSEINPUT { dwFlags = flags, mouseData = data } } });

    private static void TypeText(string text)
    {
        foreach (var ch in text)
        {
            if (ch == '\n') { PressCombo("enter"); continue; }
            Key(0, ch, KEYEVENTF_UNICODE);
            Key(0, ch, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP);
        }
    }

    private static readonly Dictionary<string, ushort> Vk = new(StringComparer.OrdinalIgnoreCase)
    {
        ["enter"] = 0x0D, ["backspace"] = 0x08, ["tab"] = 0x09, ["esc"] = 0x1B, ["space"] = 0x20,
        ["pageup"] = 0x21, ["pagedown"] = 0x22, ["end"] = 0x23, ["home"] = 0x24,
        ["left"] = 0x25, ["up"] = 0x26, ["right"] = 0x27, ["down"] = 0x28, ["delete"] = 0x2E,
        ["win"] = 0x5B, ["ctrl"] = 0x11, ["alt"] = 0x12, ["shift"] = 0x10, ["hangul"] = 0x15,
        ["f4"] = 0x73, ["f5"] = 0x74, ["f11"] = 0x7A,
        ["volup"] = 0xAF, ["voldown"] = 0xAE, ["volume up"] = 0xAF, ["volume down"] = 0xAE, ["mute"] = 0xAD, ["playpause"] = 0xB3,
    };
    // 확장 키: Page Up/Down, End, Home, 방향키, Insert, Delete, Win, 메뉴 키, 숫자패드 /, Num Lock
    private static readonly HashSet<ushort> Extended = [0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2D, 0x2E, 0x5B, 0x5C, 0x5D, 0x6F, 0x90];

    /// <summary>"ctrl+c", "alt+tab", "win+d", "enter" ...</summary>
    private static void PressCombo(string combo)
    {
        var keys = combo.Split('+', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Select(k => Vk.TryGetValue(k, out var v) ? v : k.Length == 1 && char.IsLetterOrDigit(k[0]) ? (ushort)char.ToUpperInvariant(k[0])
                : throw new ArgumentException("알 수 없는 키: " + k)).ToList();
        foreach (var k in keys) Key(k, '\0', Extended.Contains(k) ? KEYEVENTF_EXTENDEDKEY : 0);
        foreach (var k in Enumerable.Reverse(keys)) Key(k, '\0', KEYEVENTF_KEYUP | (Extended.Contains(k) ? KEYEVENTF_EXTENDEDKEY : 0));
    }

    private static void Key(ushort vk, char scan, uint flags) =>
        Send(new INPUT { type = INPUT_KEYBOARD, U = new InputUnion { ki = new KEYBDINPUT { wVk = vk, wScan = scan, dwFlags = flags } } });

    private static void Send(INPUT input) => SendInput(1, [input], Marshal.SizeOf<INPUT>());
}
