// 노트북 프로그램 설정: %APPDATA%\PcPowerRemote\settings.json
// 앱 토큰은 Windows 사용자 계정으로 암호화(DPAPI)해서 저장합니다.
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace PcPowerDesktop;

record AppSettings(string RelayUrl = "", string Token = "", int ShutdownDelaySeconds = 10, int Quality = 1)
{
    public bool IsConfigured => RelayUrl.Length > 0 && Token.Length > 0;

    private static readonly string Dir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PcPowerRemote");
    private static readonly string FilePath = Path.Combine(Dir, "settings.json");

    private record Stored(string RelayUrl, string TokenProtected, int ShutdownDelaySeconds, int Quality);

    public static AppSettings Load()
    {
        try
        {
            if (!File.Exists(FilePath)) return new AppSettings();
            var s = JsonSerializer.Deserialize<Stored>(File.ReadAllText(FilePath));
            if (s == null) return new AppSettings();
            var token = "";
            if (!string.IsNullOrEmpty(s.TokenProtected))
            {
                var bytes = ProtectedData.Unprotect(Convert.FromBase64String(s.TokenProtected), null, DataProtectionScope.CurrentUser);
                token = Encoding.UTF8.GetString(bytes);
            }
            return new AppSettings(s.RelayUrl, token, s.ShutdownDelaySeconds, Math.Clamp(s.Quality, 0, 2));
        }
        catch
        {
            return new AppSettings();
        }
    }

    public void Save()
    {
        Directory.CreateDirectory(Dir);
        var enc = ProtectedData.Protect(Encoding.UTF8.GetBytes(Token), null, DataProtectionScope.CurrentUser);
        var s = new Stored(RelayUrl, Convert.ToBase64String(enc), ShutdownDelaySeconds, Quality);
        File.WriteAllText(FilePath, JsonSerializer.Serialize(s, new JsonSerializerOptions { WriteIndented = true }));
    }

    /// <summary>"100.101.102.103:8787" -> "http://100.101.102.103:8787"</summary>
    public static string NormalizeUrl(string input)
    {
        var t = input.Trim();
        if (t.Length == 0) return t;
        var withScheme = t.StartsWith("http://") || t.StartsWith("https://") ? t : "http://" + t;
        var host = withScheme[(withScheme.IndexOf("://", StringComparison.Ordinal) + 3)..].Split('/')[0];
        return host.Contains(':') ? withScheme.TrimEnd('/') : withScheme.TrimEnd('/') + ":8787";
    }
}
