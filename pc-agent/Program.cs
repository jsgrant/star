// PC Power Remote - Windows agent.
// Runs as a Windows service, listens on the LAN and accepts commands only
// from the NAS relay (bearer token + optional IP allow-list).
using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Text;

var builder = WebApplication.CreateBuilder(new WebApplicationOptions
{
    Args = args,
    ContentRootPath = AppContext.BaseDirectory,
});
builder.Host.UseWindowsService(o => o.ServiceName = "PcPowerAgent");

var port = builder.Configuration.GetValue("Agent:Port", 8788);
var token = builder.Configuration["Agent:Token"] ?? "";
var allowedIps = (builder.Configuration["Agent:AllowedIps"] ?? "")
    .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
    .Select(IPAddress.Parse)
    .ToHashSet();

if (token.Length < 16)
    throw new InvalidOperationException("appsettings.json 의 Agent:Token 을 16자 이상으로 설정하세요.");

builder.WebHost.ConfigureKestrel(k => k.ListenAnyIP(port));
var app = builder.Build();

var state = new ShutdownState();

// Auth: allow-listed source IP (if configured) + constant-time token compare.
app.Use(async (ctx, next) =>
{
    var remote = ctx.Connection.RemoteIpAddress?.MapToIPv4();
    var ipOk = allowedIps.Count == 0 || (remote != null && allowedIps.Contains(remote));
    var header = ctx.Request.Headers.Authorization.ToString();
    var given = header.StartsWith("Bearer ") ? header[7..] : "";
    var tokenOk = CryptographicOperations.FixedTimeEquals(
        Encoding.UTF8.GetBytes(given), Encoding.UTF8.GetBytes(token));
    if (!ipOk || !tokenOk)
    {
        ctx.Response.StatusCode = 401;
        await ctx.Response.WriteAsJsonAsync(new { error = "unauthorized" });
        return;
    }
    await next();
});

app.MapGet("/status", () => new
{
    hostname = Environment.MachineName,
    pendingShutdown = state.Pending,
    shutdownAt = state.At,
    uptimeSeconds = Environment.TickCount64 / 1000,
});

app.MapPost("/shutdown", (ShutdownRequest? req) =>
{
    var delay = Math.Clamp(req?.DelaySeconds ?? 10, 0, 3600);
    RunShutdown($"/s /t {delay} /c \"휴대폰에서 원격 종료를 요청했습니다.\"");
    state.Set(DateTimeOffset.Now.AddSeconds(delay));
    return Results.Ok(new { scheduled = true, delaySeconds = delay });
});

app.MapPost("/cancel", () =>
{
    RunShutdown("/a");
    state.Clear();
    return Results.Ok(new { cancelled = true });
});

app.Run();

static void RunShutdown(string arguments)
{
    using var p = Process.Start(new ProcessStartInfo("shutdown.exe", arguments)
    {
        CreateNoWindow = true,
        UseShellExecute = false,
    });
    p?.WaitForExit(5000);
}

record ShutdownRequest(int? DelaySeconds);

class ShutdownState
{
    private DateTimeOffset? _at;
    public bool Pending => _at is { } t && t > DateTimeOffset.Now.AddSeconds(-180);
    public DateTimeOffset? At => Pending ? _at : null;
    public void Set(DateTimeOffset at) => _at = at;
    public void Clear() => _at = null;
}
