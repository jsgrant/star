// Program launcher: the list lives in apps.json next to the agent (editable with Notepad).
using System.Drawing;
using System.Drawing.Imaging;
using System.Text.Encodings.Web;
using System.Text.Json;

record AppEntry(string Name, string Path, string? Args = null);

static class Apps
{
    private static readonly string FilePath = System.IO.Path.Combine(AppContext.BaseDirectory, "apps.json");
    private static readonly JsonSerializerOptions Json = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
    };
    private static readonly Dictionary<string, byte[]?> IconCache = new();

    /// <summary>Reads apps.json each time so edits apply without restarting the service.</summary>
    public static List<AppEntry> Load()
    {
        if (!File.Exists(FilePath)) File.WriteAllText(FilePath, JsonSerializer.Serialize(Defaults(), Json));
        try { return JsonSerializer.Deserialize<List<AppEntry>>(File.ReadAllText(FilePath), Json) ?? []; }
        catch (JsonException e) { throw new InvalidOperationException("apps.json 형식이 잘못되었습니다: " + e.Message); }
    }

    private static List<AppEntry> Defaults()
    {
        string pf = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
            pf86 = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86),
            win = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        var list = new List<AppEntry>();
        void AddFirst(string name, params string[] paths)
        {
            var found = paths.FirstOrDefault(File.Exists);
            if (found != null) list.Add(new AppEntry(name, found));
        }
        AddFirst("Chrome", $@"{pf}\Google\Chrome\Application\chrome.exe", $@"{pf86}\Google\Chrome\Application\chrome.exe");
        AddFirst("Edge", $@"{pf86}\Microsoft\Edge\Application\msedge.exe", $@"{pf}\Microsoft\Edge\Application\msedge.exe");
        AddFirst("파일 탐색기", $@"{win}\explorer.exe");
        AddFirst("메모장", $@"{win}\System32\notepad.exe");
        AddFirst("계산기", $@"{win}\System32\calc.exe");
        list.Add(new AppEntry("YouTube", "https://www.youtube.com"));
        return list;
    }

    public static bool IsExe(AppEntry a) => a.Path.EndsWith(".exe", StringComparison.OrdinalIgnoreCase);

    public static void Launch(AppEntry a)
    {
        if (IsExe(a))
        {
            if (!File.Exists(a.Path)) throw new FileNotFoundException("프로그램 파일이 없습니다: " + a.Path);
            UserLauncher.Run($"\"{a.Path}\" {a.Args}".TrimEnd(), System.IO.Path.GetDirectoryName(a.Path));
        }
        else
        {
            // 웹 주소나 문서는 Windows 기본 프로그램으로 엽니다.
            var explorer = System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "explorer.exe");
            UserLauncher.Run($"\"{explorer}\" \"{a.Path}\"");
        }
    }

    /// <summary>PNG of the program's icon, or null for URLs and missing files.</summary>
    public static byte[]? Icon(AppEntry a)
    {
        lock (IconCache)
        {
            if (IconCache.TryGetValue(a.Path, out var cached)) return cached;
            byte[]? png = null;
            try
            {
                if (IsExe(a) && File.Exists(a.Path))
                {
                    using var icon = System.Drawing.Icon.ExtractAssociatedIcon(a.Path);
                    if (icon != null)
                    {
                        using var bmp = icon.ToBitmap();
                        using var ms = new MemoryStream();
                        bmp.Save(ms, ImageFormat.Png);
                        png = ms.ToArray();
                    }
                }
            }
            catch { }
            return IconCache[a.Path] = png;
        }
    }
}
