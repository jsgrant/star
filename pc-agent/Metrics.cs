// System usage sampled in the background: CPU, RAM, GPU (3D engine), network.
using System.Diagnostics;
using System.Net.NetworkInformation;

class MetricsSampler : BackgroundService
{
    private readonly object _lock = new();
    private double? _cpu, _gpu;
    private double _down, _up;
    private long _prevIdle, _prevTotal, _prevRx, _prevTx;
    private DateTime _prevNetAt;
    private readonly Dictionary<string, PerformanceCounter> _gpuCounters = new();
    private DateTime _gpuScanAt = DateTime.MinValue;
    private bool _gpuBroken;

    public object Snapshot()
    {
        var mem = new Native.MEMORYSTATUSEX { dwLength = (uint)System.Runtime.InteropServices.Marshal.SizeOf<Native.MEMORYSTATUSEX>() };
        Native.GlobalMemoryStatusEx(ref mem);
        const double gb = 1024.0 * 1024 * 1024;
        lock (_lock)
        {
            return new
            {
                cpu = _cpu is { } c ? Math.Round(c, 1) : (double?)null,
                gpu = _gpu is { } g ? Math.Round(g, 1) : (double?)null,
                ram = new
                {
                    percent = (double)mem.dwMemoryLoad,
                    usedGb = Math.Round((mem.ullTotalPhys - mem.ullAvailPhys) / gb, 1),
                    totalGb = Math.Round(mem.ullTotalPhys / gb, 1),
                },
                netDownBps = Math.Round(_down),
                netUpBps = Math.Round(_up),
                uptimeSeconds = Environment.TickCount64 / 1000,
            };
        }
    }

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var tick = 0;
        while (!ct.IsCancellationRequested)
        {
            try { SampleCpu(); } catch { }
            try { SampleNet(); } catch { }
            if (tick++ % 2 == 0) { try { SampleGpu(); } catch { _gpuBroken = true; } }
            await Task.Delay(1000, ct).ContinueWith(_ => { });
        }
    }

    private void SampleCpu()
    {
        if (!Native.GetSystemTimes(out var idle, out var kernel, out var user)) return;
        var total = kernel + user; // kernel time includes idle time
        if (_prevTotal != 0 && total > _prevTotal)
        {
            var busy = 1.0 - (double)(idle - _prevIdle) / (total - _prevTotal);
            lock (_lock) _cpu = Math.Clamp(busy * 100, 0, 100);
        }
        _prevIdle = idle; _prevTotal = total;
    }

    private void SampleNet()
    {
        long rx = 0, tx = 0;
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
            var d = ni.Description;
            // VPN/가상 어댑터는 같은 트래픽을 두 번 세지 않도록 제외
            if (d.Contains("Tailscale", StringComparison.OrdinalIgnoreCase) || d.Contains("Wintun", StringComparison.OrdinalIgnoreCase)
                || d.Contains("Hyper-V", StringComparison.OrdinalIgnoreCase) || d.Contains("Virtual", StringComparison.OrdinalIgnoreCase)) continue;
            var s = ni.GetIPStatistics();
            rx += s.BytesReceived; tx += s.BytesSent;
        }
        var now = DateTime.UtcNow;
        if (_prevNetAt != default)
        {
            var sec = (now - _prevNetAt).TotalSeconds;
            if (sec > 0 && rx >= _prevRx && tx >= _prevTx)
                lock (_lock) { _down = (rx - _prevRx) / sec; _up = (tx - _prevTx) / sec; }
        }
        _prevRx = rx; _prevTx = tx; _prevNetAt = now;
    }

    private void SampleGpu()
    {
        if (_gpuBroken) return;
        if (DateTime.UtcNow - _gpuScanAt > TimeSpan.FromSeconds(15))
        {
            _gpuScanAt = DateTime.UtcNow;
            var names = new PerformanceCounterCategory("GPU Engine").GetInstanceNames()
                .Where(n => n.Contains("engtype_3D", StringComparison.OrdinalIgnoreCase)).ToHashSet();
            foreach (var gone in _gpuCounters.Keys.Where(k => !names.Contains(k)).ToList())
            {
                _gpuCounters[gone].Dispose();
                _gpuCounters.Remove(gone);
            }
            foreach (var n in names.Where(n => !_gpuCounters.ContainsKey(n)))
            {
                var pc = new PerformanceCounter("GPU Engine", "Utilization Percentage", n, true);
                pc.NextValue(); // first read is always 0
                _gpuCounters[n] = pc;
            }
        }
        double sum = 0;
        foreach (var (name, pc) in _gpuCounters.ToList())
        {
            try { sum += pc.NextValue(); }
            catch { pc.Dispose(); _gpuCounters.Remove(name); }
        }
        lock (_lock) _gpu = Math.Clamp(sum, 0, 100);
    }
}
