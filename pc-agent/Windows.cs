// Taskbar for the phone: lists the open windows (like Alt+Tab), switches to one,
// and moves/maximizes/minimizes windows. Runs inside the desktop helper (console session).
using System.Collections.Concurrent;
using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Text;

record WindowInfo(long Id, string Title, string? Process, bool Active, bool Minimized, bool HasIcon);

static class Windows
{
    private delegate bool EnumProc(IntPtr hwnd, IntPtr lParam);

    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumProc cb, IntPtr lParam);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool IsWindow(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool IsZoomed(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern IntPtr GetWindow(IntPtr hwnd, uint cmd);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool BringWindowToTop(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr hwnd, int cmd);
    [DllImport("user32.dll")] private static extern IntPtr GetAncestor(IntPtr hwnd, uint flags);
    [DllImport("user32.dll")] private static extern IntPtr WindowFromPoint(POINT pt);
    [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr hwnd, out RECT rect);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr hwnd, StringBuilder sb, int max);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassName(IntPtr hwnd, StringBuilder sb, int max);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] private static extern IntPtr GetWindowLongPtr(IntPtr hwnd, int index);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);
    [DllImport("user32.dll")] private static extern IntPtr SendMessageTimeout(IntPtr hwnd, uint msg, IntPtr w, IntPtr l, uint flags, uint timeout, out IntPtr result);
    [DllImport("user32.dll", EntryPoint = "GetClassLongPtrW")] private static extern IntPtr GetClassLongPtr(IntPtr hwnd, int index);
    [DllImport("user32.dll")] private static extern void keybd_event(byte vk, byte scan, uint flags, UIntPtr extra);
    [DllImport("user32.dll")] private static extern bool PostMessage(IntPtr hwnd, uint msg, IntPtr w, IntPtr l);
    [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr hwnd, int attr, out int value, int size);
    [DllImport("kernel32.dll", SetLastError = true)] private static extern IntPtr OpenProcess(uint access, bool inherit, uint pid);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] private static extern bool QueryFullProcessImageName(IntPtr proc, int flags, StringBuilder sb, ref int size);
    [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr h);

    [StructLayout(LayoutKind.Sequential)] private struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] private struct RECT { public int Left, Top, Right, Bottom; }

    private const uint GW_OWNER = 4, GA_ROOT = 2;
    private const int GWL_EXSTYLE = -20, GCLP_HICON = -14, GCLP_HICONSM = -34;
    private const long WS_EX_TOOLWINDOW = 0x80, WS_EX_APPWINDOW = 0x40000;
    private const int DWMWA_CLOAKED = 14;
    private const int SW_RESTORE = 9, SW_MAXIMIZE = 3, SW_MINIMIZE = 6;
    private const uint SWP_NOSIZE = 0x1, SWP_NOZORDER = 0x4, SWP_NOACTIVATE = 0x10;
    private const uint WM_GETICON = 0x7F, WM_CLOSE = 0x10, SMTO_ABORTIFHUNG = 0x2;
    private const uint PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;

    private static readonly HashSet<string> HiddenClasses = new(StringComparer.Ordinal)
    {
        "Progman", "WorkerW", "Shell_TrayWnd", "Shell_SecondaryTrayWnd", "Windows.UI.Core.CoreWindow",
    };

    private static readonly ConcurrentDictionary<string, byte[]?> ExeIcons = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>Alt+Tab 에 나오는 창들 (최근에 쓴 순서)</summary>
    public static List<WindowInfo> List()
    {
        var fg = GetForegroundWindow();
        var list = new List<WindowInfo>();
        EnumWindows((h, _) =>
        {
            if (IsTaskbarWindow(h))
            {
                var path = ProcessPath(h);
                list.Add(new WindowInfo(h.ToInt64(), Title(h), path != null ? Path.GetFileNameWithoutExtension(path) : null,
                    h == fg, IsIconic(h), true));
            }
            return true;
        }, IntPtr.Zero);
        return list;
    }

    private static bool IsTaskbarWindow(IntPtr h)
    {
        if (!IsWindowVisible(h)) return false;
        var ex = GetWindowLongPtr(h, GWL_EXSTYLE).ToInt64();
        if ((ex & WS_EX_TOOLWINDOW) != 0) return false;
        if (GetWindow(h, GW_OWNER) != IntPtr.Zero && (ex & WS_EX_APPWINDOW) == 0) return false;
        if (DwmGetWindowAttribute(h, DWMWA_CLOAKED, out var cloaked, sizeof(int)) == 0 && cloaked != 0) return false;
        var cls = new StringBuilder(256);
        GetClassName(h, cls, cls.Capacity);
        if (HiddenClasses.Contains(cls.ToString())) return false;
        return Title(h).Length > 0;
    }

    private static string Title(IntPtr h)
    {
        var sb = new StringBuilder(512);
        GetWindowText(h, sb, sb.Capacity);
        return sb.ToString().Trim();
    }

    private static string? ProcessPath(IntPtr h)
    {
        GetWindowThreadProcessId(h, out var pid);
        var proc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
        if (proc == IntPtr.Zero) return null;
        try
        {
            var sb = new StringBuilder(1024);
            var size = sb.Capacity;
            return QueryFullProcessImageName(proc, 0, sb, ref size) ? sb.ToString() : null;
        }
        finally { CloseHandle(proc); }
    }

    private static IntPtr Checked(long id)
    {
        var h = new IntPtr(id);
        if (!IsWindow(h)) throw new ArgumentException("창이 이미 닫혔습니다");
        return h;
    }

    /// <summary>창 아이콘 (PNG). 창 자체 아이콘 → 프로그램 파일 아이콘 순서로 찾음.</summary>
    public static byte[]? Icon(long id)
    {
        var h = Checked(id);
        SendMessageTimeout(h, WM_GETICON, (IntPtr)1 /* ICON_BIG */, IntPtr.Zero, SMTO_ABORTIFHUNG, 200, out var hIcon);
        if (hIcon == IntPtr.Zero) SendMessageTimeout(h, WM_GETICON, (IntPtr)2 /* ICON_SMALL2 */, IntPtr.Zero, SMTO_ABORTIFHUNG, 200, out hIcon);
        if (hIcon == IntPtr.Zero) hIcon = GetClassLongPtr(h, GCLP_HICON);
        if (hIcon == IntPtr.Zero) hIcon = GetClassLongPtr(h, GCLP_HICONSM);
        if (hIcon != IntPtr.Zero)
        {
            try
            {
                using var icon = (System.Drawing.Icon)System.Drawing.Icon.FromHandle(hIcon).Clone();
                return ToPng(icon);
            }
            catch { /* fall back to the exe icon */ }
        }
        var path = ProcessPath(h);
        if (path == null) return null;
        return ExeIcons.GetOrAdd(path, p =>
        {
            try { using var icon = System.Drawing.Icon.ExtractAssociatedIcon(p); return icon == null ? null : ToPng(icon); }
            catch { return null; }
        });
    }

    private static byte[] ToPng(System.Drawing.Icon icon)
    {
        using var bmp = icon.ToBitmap();
        using var ms = new MemoryStream();
        bmp.Save(ms, ImageFormat.Png);
        return ms.ToArray();
    }

    /// <summary>창을 앞으로 가져옴 (최소화되어 있으면 복원)</summary>
    public static void Activate(long id)
    {
        var h = Checked(id);
        if (IsIconic(h)) ShowWindow(h, SW_RESTORE);
        // 백그라운드 프로세스는 바로 앞으로 가져올 수 없으므로, Alt 키를 한 번 눌러 허용을 받음
        keybd_event(0x12, 0, 0, UIntPtr.Zero);
        keybd_event(0x12, 0, 2, UIntPtr.Zero);
        BringWindowToTop(h);
        SetForegroundWindow(h);
    }

    public static void Minimize(long id) => ShowWindow(Checked(id), SW_MINIMIZE);

    public static void ToggleMaximize(long id)
    {
        var h = Checked(id);
        ShowWindow(h, IsZoomed(h) ? SW_RESTORE : SW_MAXIMIZE);
        Activate(id);
    }

    public static void Close(long id) => PostMessage(Checked(id), WM_CLOSE, IntPtr.Zero, IntPtr.Zero);

    /// <summary>
    /// (x, y) 지점(화면 비율 0~1)에 있는 창을 (dx, dy)(화면 비율) 만큼 옮김.
    /// 최대화된 창은 먼저 원래 크기로 되돌림. 옮긴 창의 id 를 돌려줌.
    /// </summary>
    public static long? MoveAt(double x, double y, double dx, double dy)
    {
        int sw = Native.GetSystemMetrics(Native.SM_CXSCREEN), sh = Native.GetSystemMetrics(Native.SM_CYSCREEN);
        var pt = new POINT { X = (int)Math.Round(Math.Clamp(x, 0, 1) * (sw - 1)), Y = (int)Math.Round(Math.Clamp(y, 0, 1) * (sh - 1)) };
        var h = WindowFromPoint(pt);
        if (h == IntPtr.Zero) return null;
        h = GetAncestor(h, GA_ROOT);
        if (h == IntPtr.Zero || !IsTaskbarWindow(h)) return null;
        if (IsZoomed(h)) ShowWindow(h, SW_RESTORE);
        if (!GetWindowRect(h, out var r)) return null;
        int nx = r.Left + (int)Math.Round(dx * sw), ny = r.Top + (int)Math.Round(dy * sh);
        // 제목 표시줄이 화면 밖으로 완전히 나가지 않게 제한
        nx = Math.Clamp(nx, -(r.Right - r.Left) + 80, sw - 80);
        ny = Math.Clamp(ny, 0, sh - 40);
        SetWindowPos(h, IntPtr.Zero, nx, ny, 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
        return h.ToInt64();
    }
}
