// PC Power Remote - Windows agent.
// Runs as a Windows service, listens on the LAN and accepts commands only
// from the NAS relay (bearer token + IP allow-list).
// With "--desktop" the same exe runs as the desktop helper (screen + input) in the console session.
using System.Diagnostics;
using System.Net;
using System.Security.Cryptography;
using System.Text;

if (args.Contains("--desktop"))
{
    DesktopHelper.Run(args.Where(a => a != "--desktop").ToArray());
    return;
}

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
builder.Services.AddSingleton<MetricsSampler>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<MetricsSampler>());
builder.Services.AddSingleton<HelperManager>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<HelperManager>());
var app = builder.Build();

var state = new PowerState();
var helperHttp = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{HelperManager.Port}"), Timeout = TimeSpan.FromSeconds(10) };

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
    try { await next(); }
    catch (UserLauncher.NoUserException e) { await Error(ctx, 409, e.Message); }
    catch (Exception e) when (e is ArgumentException or FileNotFoundException or InvalidOperationException or System.ComponentModel.Win32Exception)
    {
        await Error(ctx, 400, e.Message);
    }
});

app.MapGet("/status", (HelperManager helper) => new
{
    hostname = Environment.MachineName,
    pendingShutdown = state.Pending,
    pendingAction = state.Pending ? state.Action : null,
    shutdownAt = state.At,
    uptimeSeconds = Environment.TickCount64 / 1000,
    screen = helper.Running,
});

app.MapGet("/metrics", (MetricsSampler m) => m.Snapshot());

// 종료/다시 시작: 최대 24시간 뒤까지 예약 가능 (예약 종료)
app.MapPost("/shutdown", (PowerRequest? req) => Schedule("shutdown", "/s", req));
app.MapPost("/restart", (PowerRequest? req) => Schedule("restart", "/r", req));

app.MapPost("/cancel", () =>
{
    var code = RunShutdown("/a"); // 1116 = 예약된 종료가 없음
    state.Clear();
    return Results.Ok(new { cancelled = code == 0 });
});

app.MapPost("/sleep", () =>
{
    // 응답을 먼저 보낸 뒤 절전에 들어갑니다.
    _ = Task.Run(async () => { await Task.Delay(1500); Native.SetSuspendState(false, false, false); });
    return Results.Ok(new { ok = true });
});

app.MapPost("/lock", () =>
{
    var rundll = Path.Combine(Environment.SystemDirectory, "rundll32.exe");
    UserLauncher.Run($"\"{rundll}\" user32.dll,LockWorkStation");
    return Results.Ok(new { ok = true });
});

app.MapGet("/apps", () => Apps.Load().Select((a, i) => new
{
    id = i,
    name = a.Name,
    path = a.Path,
    hasIcon = Apps.IsExe(a) && File.Exists(a.Path),
}));

app.MapGet("/apps/{id:int}/icon", (int id) =>
{
    var list = Apps.Load();
    if (id < 0 || id >= list.Count) return Results.NotFound();
    var png = Apps.Icon(list[id]);
    return png == null ? Results.NotFound() : Results.Bytes(png, "image/png");
});

app.MapPost("/launch", (LaunchRequest req) =>
{
    var list = Apps.Load();
    if (req.Id is not { } id || id < 0 || id >= list.Count) throw new ArgumentException("없는 프로그램입니다");
    Apps.Launch(list[id]);
    return Results.Ok(new { ok = true, name = list[id].Name });
});

// 화면/입력은 콘솔 세션의 도우미에게 그대로 전달
app.MapGet("/screen", async (HttpContext ctx, HelperManager helper) =>
{
    using var req = new HttpRequestMessage(HttpMethod.Get, "/screen" + ctx.Request.QueryString);
    using var resp = await SendToHelper(helper, req);
    if (resp == null) { await Error(ctx, 503, "화면 도우미가 아직 준비되지 않았습니다. 잠시 후 다시 시도하세요"); return; }
    ctx.Response.StatusCode = (int)resp.StatusCode;
    foreach (var h in new[] { "X-Screen-Width", "X-Screen-Height" })
        if (resp.Headers.TryGetValues(h, out var v)) ctx.Response.Headers[h] = v.First();
    ctx.Response.ContentType = resp.Content.Headers.ContentType?.ToString() ?? "image/jpeg";
    await resp.Content.CopyToAsync(ctx.Response.Body);
});

app.MapPost("/input", (HttpContext ctx, HelperManager helper) => ProxyToHelper(ctx, helper, HttpMethod.Post, "/input"));

// 작업 표시줄 (창 목록 / 아이콘 / 전환)
app.MapGet("/windows", (HttpContext ctx, HelperManager helper) => ProxyToHelper(ctx, helper, HttpMethod.Get, "/windows"));
app.MapGet("/windows/{id:long}/icon", (HttpContext ctx, HelperManager helper, long id) =>
    ProxyToHelper(ctx, helper, HttpMethod.Get, $"/windows/{id}/icon"));
app.MapPost("/windows/{id:long}/{action}", (HttpContext ctx, HelperManager helper, long id, string action) =>
    ProxyToHelper(ctx, helper, HttpMethod.Post, $"/windows/{id}/{Uri.EscapeDataString(action)}"));

app.Run();

IResult Schedule(string action, string flag, PowerRequest? req)
{
    var delay = Math.Clamp(req?.DelaySeconds ?? 10, 0, 86400);
    var what = action == "restart" ? "다시 시작" : "종료";
    var code = RunShutdown($"{flag} /t {delay} /c \"휴대폰에서 원격 {what}를 요청했습니다.\"");
    if (code == 1190) // 이미 예약된 종료가 있음 → 취소 후 다시 예약
    {
        RunShutdown("/a");
        code = RunShutdown($"{flag} /t {delay} /c \"휴대폰에서 원격 {what}를 요청했습니다.\"");
    }
    if (code != 0) return Results.Json(new { error = $"Windows가 {what} 요청을 거부했습니다 (코드 {code})" }, statusCode: 500);
    state.Set(action, DateTimeOffset.Now.AddSeconds(delay));
    return Results.Ok(new { scheduled = true, action, delaySeconds = delay, at = state.At });
}

async Task ProxyToHelper(HttpContext ctx, HelperManager helper, HttpMethod method, string path)
{
    using var req = new HttpRequestMessage(method, path);
    if (method == HttpMethod.Post)
    {
        using var body = new StreamReader(ctx.Request.Body);
        req.Content = new StringContent(await body.ReadToEndAsync(), Encoding.UTF8, "application/json");
    }
    using var resp = await SendToHelper(helper, req);
    if (resp == null) { await Error(ctx, 503, "화면 도우미가 아직 준비되지 않았습니다"); return; }
    ctx.Response.StatusCode = (int)resp.StatusCode;
    ctx.Response.ContentType = resp.Content.Headers.ContentType?.ToString() ?? "application/json";
    await resp.Content.CopyToAsync(ctx.Response.Body);
}

async Task<HttpResponseMessage?> SendToHelper(HelperManager helper, HttpRequestMessage req)
{
    if (!helper.Running) return null;
    req.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", helper.Token);
    try { return await helperHttp.SendAsync(req); }
    catch (Exception e) when (e is HttpRequestException or TaskCanceledException) { return null; }
}

static async Task Error(HttpContext ctx, int code, string message)
{
    ctx.Response.StatusCode = code;
    await ctx.Response.WriteAsJsonAsync(new { error = message });
}

static int RunShutdown(string arguments)
{
    using var p = Process.Start(new ProcessStartInfo("shutdown.exe", arguments)
    {
        CreateNoWindow = true,
        UseShellExecute = false,
    });
    if (p == null) return -1;
    p.WaitForExit(5000);
    return p.HasExited ? p.ExitCode : 0;
}

record PowerRequest(int? DelaySeconds);
record LaunchRequest(int? Id);

class PowerState
{
    private DateTimeOffset? _at;
    public string Action { get; private set; } = "shutdown";
    public bool Pending => _at is { } t && t > DateTimeOffset.Now.AddSeconds(-180);
    public DateTimeOffset? At => Pending ? _at : null;
    public void Set(string action, DateTimeOffset at) { Action = action; _at = at; }
    public void Clear() => _at = null;
}
