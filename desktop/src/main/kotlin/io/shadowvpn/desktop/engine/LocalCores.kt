package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Small process helpers (used by SystemProxy). */
internal object CoreProc {
    fun freePort(prefer: Int = 0): Int {
        if (prefer > 0) {
            val free = runCatching { ServerSocket(prefer, 1, java.net.InetAddress.getByName("127.0.0.1")).use { true } }.getOrDefault(false)
            if (free) return prefer
        }
        return ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    suspend fun waitPort(p: Int, proc: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", p), 300) } }.isSuccess) return true
            delay(200)
        }
        return false
    }

    fun tail(f: File, n: Int = 500): String = runCatching { f.readText().takeLast(n).trim() }.getOrDefault("")

    fun stop(p: Process?) {
        if (p == null) return
        runCatching {
            p.destroy()
            if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }

    fun run(timeoutSec: Long, vararg cmd: String): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val t = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText()) } }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) p.destroyForcibly()
        t.join(1000)
        return (runCatching { p.exitValue() }.getOrDefault(-1)) to out.toString()
    }
}

/**
 * The Windows system proxy (WinINet). Kept only to clean up a proxy an earlier build left set.
 * The port we set is remembered so a crash leaves nothing behind: [clearIfOurs] runs at
 * start-up and on disconnect.
 */
object SystemProxy {
    private const val KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"

    fun set(port: Int) {
        if (!AppPaths.isWindows) return
        CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyServer", "/t", "REG_SZ", "/d", "127.0.0.1:$port", "/f")
        CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyOverride", "/t", "REG_SZ", "/d", "localhost;127.*;10.*;172.16.*;192.168.*;<local>", "/f")
        CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyEnable", "/t", "REG_DWORD", "/d", "1", "/f")
        AppSettings.set("sysproxy_port", port.toString())
        notifyWinInet()
        AppLog.write("system proxy set to 127.0.0.1:$port")
    }

    fun clearIfOurs() {
        if (!AppPaths.isWindows) return
        val ours = AppSettings.get("sysproxy_port", "").ifBlank { return }
        runCatching {
            val q = CoreProc.run(10, "reg.exe", "query", KEY, "/v", "ProxyServer").second
            if (q.contains("127.0.0.1:$ours")) {
                CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyEnable", "/t", "REG_DWORD", "/d", "0", "/f")
                notifyWinInet()
                AppLog.write("system proxy 127.0.0.1:$ours cleared")
            }
        }
        AppSettings.set("sysproxy_port", "")
    }

    private fun notifyWinInet() {
        CoreProc.run(
            20, "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
            "\$s='[DllImport(\"wininet.dll\")] public static extern bool InternetSetOption(IntPtr h,int o,IntPtr b,int l);';" +
                "\$t=Add-Type -MemberDefinition \$s -Name W -Namespace SVP -PassThru;" +
                "\$t::InternetSetOption([IntPtr]::Zero,39,[IntPtr]::Zero,0)|Out-Null;\$t::InternetSetOption([IntPtr]::Zero,37,[IntPtr]::Zero,0)|Out-Null",
        )
    }
}
