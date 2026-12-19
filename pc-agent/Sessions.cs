// Starting processes in the interactive (console) session from the service in session 0.
//  - UserLauncher: runs a program as the signed-in user (Chrome, lock screen, ...).
//  - HelperManager: keeps the desktop helper (screen capture + mouse/keyboard) running in the
//    console session as SYSTEM, so it can also show the login/lock screen and UAC prompts.
using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;

static class UserLauncher
{
    public class NoUserException() : Exception("PC에 로그인한 사용자가 없습니다. 먼저 'PC 화면'에서 로그인하세요.");

    /// <summary>Runs <paramref name="commandLine"/> on the signed-in user's desktop.</summary>
    public static void Run(string commandLine, string? workingDir = null)
    {
        var session = Native.WTSGetActiveConsoleSessionId();
        if (session == 0xFFFFFFFF) throw new NoUserException();
        if (!Native.WTSQueryUserToken(session, out var token)) throw new NoUserException();
        var env = IntPtr.Zero;
        try
        {
            Native.CreateEnvironmentBlock(out env, token, false);
            var si = new Native.STARTUPINFO { cb = Marshal.SizeOf<Native.STARTUPINFO>(), lpDesktop = @"winsta0\default" };
            var ok = Native.CreateProcessAsUser(token, null, new StringBuilder(commandLine), IntPtr.Zero, IntPtr.Zero, false,
                Native.CREATE_UNICODE_ENVIRONMENT, env, workingDir, ref si, out var pi);
            if (!ok) throw new Win32Exception(Marshal.GetLastWin32Error(), "프로그램을 실행하지 못했습니다");
            Native.CloseHandle(pi.hThread);
            Native.CloseHandle(pi.hProcess);
        }
        finally
        {
            if (env != IntPtr.Zero) Native.DestroyEnvironmentBlock(env);
            Native.CloseHandle(token);
        }
    }
}

class HelperManager(ILogger<HelperManager> log) : BackgroundService
{
    public const int Port = 8789;
    public string Token { get; } = Convert.ToHexString(RandomNumberGenerator.GetBytes(24));
    private Process? _proc;
    private uint _session = uint.MaxValue;

    public bool Running => _proc is { HasExited: false };

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var s = Native.WTSGetActiveConsoleSessionId();
                if (s != 0xFFFFFFFF && (!Running || s != _session))
                {
                    Kill();
                    Launch(s);
                }
            }
            catch (Exception e)
            {
                log.LogWarning("화면 도우미 시작 실패: {Error}", e.Message);
            }
            await Task.Delay(3000, ct).ContinueWith(_ => { });
        }
        Kill();
    }

    private void Kill()
    {
        try { if (Running) _proc!.Kill(); } catch { }
        _proc = null;
    }

    private void Launch(uint session)
    {
        if (!Native.OpenProcessToken(Native.GetCurrentProcess(), Native.TOKEN_ALL_ACCESS, out var own))
            throw new Win32Exception(Marshal.GetLastWin32Error());
        IntPtr primary = IntPtr.Zero, env = IntPtr.Zero;
        try
        {
            if (!Native.DuplicateTokenEx(own, Native.MAXIMUM_ALLOWED, IntPtr.Zero, Native.SecurityImpersonation, Native.TokenPrimary, out primary))
                throw new Win32Exception(Marshal.GetLastWin32Error());
            if (!Native.SetTokenInformation(primary, Native.TokenSessionId, ref session, sizeof(uint)))
                throw new Win32Exception(Marshal.GetLastWin32Error());

            // Pass the helper's port/token through its environment (not visible on the command line).
            var vars = Environment.GetEnvironmentVariables().Cast<System.Collections.DictionaryEntry>()
                .ToDictionary(e => (string)e.Key, e => (string?)e.Value ?? "", StringComparer.OrdinalIgnoreCase);
            vars["PCPOWER_HELPER_TOKEN"] = Token;
            vars["PCPOWER_HELPER_PORT"] = Port.ToString();
            vars["PCPOWER_PARENT_PID"] = Environment.ProcessId.ToString();
            var block = string.Concat(vars.OrderBy(v => v.Key, StringComparer.OrdinalIgnoreCase).Select(v => $"{v.Key}={v.Value}\0")) + "\0";
            env = Marshal.StringToHGlobalUni(block);

            var exe = Environment.ProcessPath!;
            var si = new Native.STARTUPINFO { cb = Marshal.SizeOf<Native.STARTUPINFO>(), lpDesktop = @"winsta0\default" };
            if (!Native.CreateProcessAsUser(primary, null, new StringBuilder($"\"{exe}\" --desktop"), IntPtr.Zero, IntPtr.Zero, false,
                    Native.CREATE_UNICODE_ENVIRONMENT | Native.CREATE_NO_WINDOW, env, Path.GetDirectoryName(exe), ref si, out var pi))
                throw new Win32Exception(Marshal.GetLastWin32Error());
            Native.CloseHandle(pi.hThread);
            Native.CloseHandle(pi.hProcess);
            _proc = Process.GetProcessById(pi.dwProcessId);
            _session = session;
            log.LogInformation("화면 도우미 시작 (세션 {Session}, PID {Pid})", session, pi.dwProcessId);
        }
        finally
        {
            if (env != IntPtr.Zero) Marshal.FreeHGlobal(env);
            if (primary != IntPtr.Zero) Native.CloseHandle(primary);
            Native.CloseHandle(own);
        }
    }
}
