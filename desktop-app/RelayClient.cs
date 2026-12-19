// NAS 중계 서버와 통신 (휴대폰 앱과 같은 /api 경로 사용)
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace PcPowerDesktop;

class RelayException(string message) : Exception(message);

record PcStatus(bool On, bool Agent, string? Hostname, bool Pending, string? PendingAction,
    DateTimeOffset? ShutdownAt, bool Screen, string? AgentError);

record Metrics(double? Cpu, double? Gpu, double? RamPercent, double? RamUsedGb, double? RamTotalGb,
    double? DownBps, double? UpBps);

record PcApp(int Id, string Name, bool HasIcon);

record PcWindow(long Id, string Title, string? Process, bool Active, bool Minimized);

record ScreenFrame(byte[] Jpeg, int Width, int Height);

sealed class RelayClient : IDisposable
{
    private readonly HttpClient _http;

    public RelayClient(string baseUrl, string token)
    {
        _http = new HttpClient
        {
            BaseAddress = new Uri(baseUrl.TrimEnd('/') + "/"),
            Timeout = TimeSpan.FromSeconds(12),
        };
        _http.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);
    }

    public void Dispose() => _http.Dispose();

    private async Task<HttpResponseMessage> Send(HttpMethod method, string path, object? body = null)
    {
        using var req = new HttpRequestMessage(method, path.TrimStart('/'));
        if (method == HttpMethod.Post)
            req.Content = new StringContent(JsonSerializer.Serialize(body ?? new { }), Encoding.UTF8, "application/json");
        HttpResponseMessage resp;
        try
        {
            resp = await _http.SendAsync(req);
        }
        catch (HttpRequestException e)
        {
            throw new RelayException($"NAS에 연결할 수 없습니다. 노트북의 Tailscale 이 켜져 있는지 확인하세요 ({e.Message})");
        }
        catch (TaskCanceledException)
        {
            throw new RelayException("NAS 응답 시간이 초과되었습니다. 노트북의 Tailscale 연결을 확인하세요");
        }
        if (resp.IsSuccessStatusCode) return resp;

        string? err = null;
        try { err = JsonNode.Parse(await resp.Content.ReadAsStringAsync())?["error"]?.GetValue<string>(); }
        catch { /* not JSON */ }
        var code = (int)resp.StatusCode;
        resp.Dispose();
        throw new RelayException(code switch
        {
            401 => "앱 토큰이 맞지 않습니다. 설정을 확인하세요",
            404 when err == "not found" => "NAS 중계 서버가 예전 버전입니다. relay.py 를 새 버전으로 바꾸세요",
            _ => err ?? $"NAS 오류 ({code})",
        });
    }

    private async Task<JsonNode> Json(HttpMethod method, string path, object? body = null)
    {
        using var resp = await Send(method, path, body);
        return JsonNode.Parse(await resp.Content.ReadAsStringAsync()) ?? new JsonObject();
    }

    private async Task<byte[]> Bytes(string path)
    {
        using var resp = await Send(HttpMethod.Get, path);
        return await resp.Content.ReadAsByteArrayAsync();
    }

    private static double? D(JsonNode? n) => n is JsonValue v && v.TryGetValue<double>(out var d) ? d : null;
    private static string? S(JsonNode? n) => n is JsonValue v && v.TryGetValue<string>(out var s) && s.Length > 0 ? s : null;
    private static bool B(JsonNode? n) => n is JsonValue v && v.TryGetValue<bool>(out var b) && b;

    public async Task<PcStatus> Status()
    {
        var j = await Json(HttpMethod.Get, "/api/status");
        DateTimeOffset? at = DateTimeOffset.TryParse(S(j["shutdownAt"]), out var t) ? t : null;
        return new PcStatus(S(j["power"]) == "on", B(j["agent"]), S(j["hostname"]), B(j["pendingShutdown"]),
            S(j["pendingAction"]), at, B(j["screen"]), S(j["agentError"]));
    }

    public async Task<Metrics> Metrics()
    {
        var j = await Json(HttpMethod.Get, "/api/metrics");
        var ram = j["ram"];
        return new Metrics(D(j["cpu"]), D(j["gpu"]), D(ram?["percent"]), D(ram?["usedGb"]), D(ram?["totalGb"]),
            D(j["netDownBps"]), D(j["netUpBps"]));
    }

    public Task Wake() => Json(HttpMethod.Post, "/api/wake");
    public Task Shutdown(int delay) => Json(HttpMethod.Post, "/api/shutdown", new { delaySeconds = delay });
    public Task Restart(int delay) => Json(HttpMethod.Post, "/api/restart", new { delaySeconds = delay });
    public Task Cancel() => Json(HttpMethod.Post, "/api/cancel");
    public Task Sleep() => Json(HttpMethod.Post, "/api/sleep");
    public Task Lock() => Json(HttpMethod.Post, "/api/lock");

    public async Task<List<PcApp>> Apps()
    {
        var items = (await Json(HttpMethod.Get, "/api/apps"))["items"] as JsonArray ?? [];
        return items.OfType<JsonObject>()
            .Select((o, i) => new PcApp((int)(D(o["id"]) ?? i), S(o["name"]) ?? "?", B(o["hasIcon"])))
            .ToList();
    }

    public Task<byte[]> AppIcon(int id) => Bytes($"/api/apps/{id}/icon");
    public Task Launch(int id) => Json(HttpMethod.Post, "/api/launch", new { id });

    public async Task<List<PcWindow>> Windows()
    {
        var items = (await Json(HttpMethod.Get, "/api/windows"))["items"] as JsonArray ?? [];
        return items.OfType<JsonObject>()
            .Select(o => new PcWindow((long)(D(o["id"]) ?? 0), S(o["title"]) ?? "", S(o["process"]), B(o["active"]), B(o["minimized"])))
            .Where(w => w.Id != 0)
            .ToList();
    }

    public Task<byte[]> WindowIcon(long id) => Bytes($"/api/windows/{id}/icon");
    public Task WindowAction(long id, string action) => Json(HttpMethod.Post, $"/api/windows/{id}/{action}");

    public async Task<ScreenFrame> Screen(int width, int quality)
    {
        using var resp = await Send(HttpMethod.Get, $"/api/screen?w={width}&q={quality}");
        int Header(string name) =>
            resp.Headers.TryGetValues(name, out var v) && int.TryParse(v.FirstOrDefault(), out var n) ? n : 0;
        return new ScreenFrame(await resp.Content.ReadAsByteArrayAsync(), Header("X-Screen-Width"), Header("X-Screen-Height"));
    }

    public Task Input(JsonObject ev) => Json(HttpMethod.Post, "/api/input", ev);
}
