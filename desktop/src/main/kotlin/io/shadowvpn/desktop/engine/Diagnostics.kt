package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A plain app log at %APPDATA%\ShadowVPN\logs\app.log (connect steps, checks, service updates). */
object AppLog {
    private val file get() = File(AppPaths.logs, "app.log")
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    @Synchronized
    fun write(line: String) {
        runCatching {
            val f = file
            if (f.length() > 4L * 1024 * 1024) {
                val old = File(f.parentFile, "app.1.log")
                old.delete()
                f.renameTo(old)
            }
            f.appendText("${LocalDateTime.now().format(fmt)} $line\n")
        }
    }
}

/**
 * A real "does the internet work" check: HTTP 204 from Google's connectivity endpoints, which are
 * blocked in Iran without a working tunnel. Through the TUN every request goes through the VPN;
 * for Mozilla's system-proxy mode it goes through the local proxy.
 */
object InternetCheck {
    private val urls = listOf(
        "https://www.google.com/generate_204",
        "http://www.gstatic.com/generate_204",
        "https://www.youtube.com/generate_204",
        "http://connectivitycheck.gstatic.com/generate_204",
    )

    data class Result(val ok: Boolean, val url: String = "", val ms: Long = 0, val error: String = "")

    private fun client(proxy: InetSocketAddress?): HttpClient = HttpClient.newBuilder()
        .proxy(if (proxy != null) ProxySelector.of(proxy) else HttpClient.Builder.NO_PROXY)
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private fun once(http: HttpClient, url: String): Result {
        val t0 = System.currentTimeMillis()
        return try {
            val req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(6))
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "ShadowVPN-Desktop/1.0")
                .GET().build()
            val r = http.send(req, HttpResponse.BodyHandlers.discarding())
            if (r.statusCode() == 204) Result(true, url, System.currentTimeMillis() - t0)
            else Result(false, url, error = "HTTP ${r.statusCode()}")
        } catch (e: Exception) {
            Result(false, url, error = (e.message ?: e.javaClass.simpleName).take(120))
        }
    }

    /** YouTube itself: a server that passes Google's 204 but not YouTube is no use to the user. */
    val youtube = listOf("https://www.youtube.com/generate_204", "https://i.ytimg.com/generate_204")

    /** Tries the endpoints in rounds until one answers 204 or [totalMs] runs out. */
    suspend fun check(totalMs: Long = 15_000, proxy: InetSocketAddress? = null, urls: List<String> = this.urls): Result = withContext(Dispatchers.IO) {
        val http = client(proxy)
        val deadline = System.currentTimeMillis() + totalMs
        var last = Result(false, error = "no attempt")
        while (true) {
            for (u in urls) {
                val r = once(http, u)
                if (r.ok) return@withContext r
                last = r
                if (System.currentTimeMillis() >= deadline) break
            }
            if (System.currentTimeMillis() + 1500 >= deadline) break
            delay(1500)
        }
        last
    }

    /**
     * How far the PC clock is from a web server's (seconds, positive = PC ahead), or null when
     * no server answered. Lantern's protocols reject connections from badly wrong clocks.
     */
    suspend fun clockSkewSeconds(): Long? = withContext(Dispatchers.IO) {
        val http = client(null)
        for (u in listOf("http://www.msftconnecttest.com/connecttest.txt", "http://captive.apple.com/hotspot-detect.html")) {
            runCatching {
                val req = HttpRequest.newBuilder(URI.create(u)).timeout(Duration.ofSeconds(5))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody()).build()
                val r = http.send(req, HttpResponse.BodyHandlers.discarding())
                val date = r.headers().firstValue("Date").orElse("")
                if (date.isNotBlank()) {
                    val server = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
                    return@withContext System.currentTimeMillis() / 1000 - server
                }
            }
        }
        null
    }
}

/** Streams the Lantern daemon's live log (lantern.exe logs, no admin needed) into the app logs. */
object LanternLogTail {
    private var process: Process? = null

    @Synchronized
    fun start() {
        if (process?.isAlive == true || !LanternService.available()) return
        runCatching {
            val f = File(AppPaths.logs, "lantern-daemon.log")
            if (f.length() > 8L * 1024 * 1024) {
                val old = File(f.parentFile, "lantern-daemon.1.log")
                old.delete()
                f.renameTo(old)
            }
            f.appendText("---- ${LocalDateTime.now()} tail started\n")
            val cli = LanternService.cliExe
            process = ProcessBuilder(cli.absolutePath, "logs")
                .directory(cli.parentFile)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(f))
                .start()
                .also { it.outputStream.close() }
        }
    }

    @Synchronized
    fun stop() {
        process?.let { runCatching { it.destroy() } }
        process = null
    }
}

/** Settings → Save logs: a zip of the app's and Lantern's logs on the Desktop. */
object LogExporter {
    data class Result(val zip: File?, val message: String)

    private fun desktopDir(): File {
        val home = File(System.getProperty("user.home"))
        // FileSystemView's home is the (possibly OneDrive-redirected) Desktop on Windows.
        val fsv = runCatching { javax.swing.filechooser.FileSystemView.getFileSystemView().homeDirectory }.getOrNull()
        return listOfNotNull(fsv, File(home, "Desktop"), File(home, "OneDrive\\Desktop"), home)
            .firstOrNull { it.isDirectory && it.canWrite() } ?: home
    }

    private fun shell(timeoutSec: Long, vararg cmd: String): String = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val t = Thread { runCatching { out.append(p.inputStream.bufferedReader(Charsets.UTF_8).readText()) } }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            out.append("\n(timed out)")
        }
        t.join(1000)
        out.toString()
    }.getOrElse { "(failed: ${it.message})" }

    private fun ZipOutputStream.addFile(name: String, f: File) {
        runCatching {
            if (!f.isFile || f.length() > 80L * 1024 * 1024) return
            val bytes = f.readBytes()
            putNextEntry(ZipEntry(name))
            write(bytes)
            closeEntry()
        }
    }

    private fun ZipOutputStream.addText(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun ZipOutputStream.addTree(prefix: String, dir: File) {
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            addFile(prefix + f.relativeTo(dir).invariantSeparatorsPath, f)
        }
    }

    /** Lantern's log files, readable by the user; null when Windows denies access (admin only). */
    private fun lanternLogFiles(dir: File): List<File>? {
        if (!dir.exists()) return emptyList()
        val files = runCatching { dir.walkTopDown().maxDepth(3).filter { it.isFile && ".log" in it.name }.toList() }.getOrNull()
            ?: return null
        if (dir.listFiles() == null) return null
        if (files.isEmpty()) return null
        return if (files.all { runCatching { it.inputStream().use { s -> s.read() }; true }.getOrDefault(false) }) files else null
    }

    /** Copies Lantern's logs to [dest] with one administrator prompt. null on success. */
    private fun elevatedCopy(src: File, dest: File): String? {
        val inner = """
            ${'$'}ErrorActionPreference = 'SilentlyContinue'
            Get-ChildItem -LiteralPath '${src.absolutePath.replace("'", "''")}' -File -Recurse -Depth 2 |
              Where-Object { ${'$'}_.Name -like '*.log*' -and ${'$'}_.Length -lt 80MB } |
              ForEach-Object { Copy-Item -LiteralPath ${'$'}_.FullName -Destination (Join-Path '${dest.absolutePath.replace("'", "''")}' ${'$'}_.Name) -Force }
            exit 0
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.UTF_16LE))
        val outer = "try { \$p = Start-Process -FilePath 'powershell.exe' -ArgumentList '-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass','-EncodedCommand','$encoded' -Verb RunAs -WindowStyle Hidden -Wait -PassThru; exit \$p.ExitCode } catch { exit 1223 }"
        return runCatching {
            val p = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", outer)
                .redirectErrorStream(true).start()
            p.outputStream.close()
            p.inputStream.bufferedReader().readText()
            if (!p.waitFor(120, TimeUnit.SECONDS)) {
                p.destroyForcibly(); "timed out"
            } else when (p.exitValue()) {
                0 -> null
                1223 -> "cancelled"
                else -> "exit ${p.exitValue()}"
            }
        }.getOrElse { it.message ?: "failed" }
    }

    suspend fun export(appVersion: String, fa: Boolean): Result = withContext(Dispatchers.IO) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val zip = File(desktopDir(), "ShadowVPN-logs-$stamp.zip")
        val notes = StringBuilder()
        val diag = StringBuilder()
        diag.append("Shadow VPN for Windows $appVersion\n")
        diag.append("time: ${ZonedDateTime.now()}  zone: ${java.time.ZoneId.systemDefault().id}  locale: ${java.util.Locale.getDefault()}\n")
        diag.append("os: ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}  java: ${System.getProperty("java.version")}\n")
        diag.append("method: ${AppSettings.method}  mozilla mode: ${AppSettings.mozillaMode}\n")
        diag.append("clock skew vs web (s, + = PC ahead): ${InternetCheck.clockSkewSeconds() ?: "unknown"}\n")
        val net = InternetCheck.check(8_000)
        diag.append("internet check now: ${if (net.ok) "OK ${net.url} ${net.ms}ms" else "FAILED ${net.url} ${net.error}"}\n")

        if (LanternService.available()) {
            diag.append("\n== Lantern ==\n")
            diag.append("bundled service version: ${LanternService.bundledVersion()}  installed: ${LanternService.installedVersion()}\n")
            diag.append("\n-- lantern status --json\n").append(LanternService.cli("status", "--json", timeoutSec = 20).let { it.out + it.err })
            diag.append("\n-- lantern identity\n").append(LanternService.cli("identity", timeoutSec = 20).let { it.out + it.err })
            diag.append("\n-- lantern get\n").append(LanternService.cli("get", timeoutSec = 20).let { it.out + it.err })
            diag.append("\n-- lantern features\n").append(LanternService.cli("features", timeoutSec = 20).let { it.out + it.err })
            diag.append("\n-- lantern servers list --latency --limit 25\n").append(LanternService.cli("servers", "list", "--latency", "--limit", "25", timeoutSec = 30).let { it.out + it.err })
            diag.append("\n-- sc query LanternSvc\n").append(shell(15, "sc.exe", "query", "LanternSvc"))
        }
        if (AppPaths.isWindows) {
            diag.append("\n== Network ==\n")
            diag.append("\n-- system proxy (HKCU Internet Settings)\n")
                .append(shell(15, "reg.exe", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", "ProxyEnable"))
                .append(shell(15, "reg.exe", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", "ProxyServer"))
                .append(shell(15, "reg.exe", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", "AutoConfigURL"))
            diag.append("\n-- netsh winhttp show proxy\n").append(shell(15, "netsh.exe", "winhttp", "show", "proxy"))
            diag.append("\n-- route print\n").append(shell(20, "route.exe", "print"))
            diag.append("\n-- ipconfig /all\n").append(shell(20, "ipconfig.exe", "/all"))
        }

        // Lantern's own log folder is readable only by administrators (radiance dirsecurity).
        var lanternCopied: List<File> = emptyList()
        var tempDir: File? = null
        val lDir = LanternService.dataDir
        if (AppPaths.isWindows && lDir.exists()) {
            val direct = lanternLogFiles(lDir)
            if (direct != null) {
                lanternCopied = direct
            } else {
                val tmp = Files.createTempDirectory("shadowvpn-lantern-logs").toFile()
                tempDir = tmp
                val err = elevatedCopy(lDir, tmp)
                lanternCopied = tmp.listFiles()?.filter { it.isFile }.orEmpty()
                if (err != null || lanternCopied.isEmpty()) {
                    notes.append(
                        if (err == "cancelled") (if (fa) "لاگ‌های سرویس لنترن بدون اجازهٔ مدیر برداشته نشد. " else "Lantern service logs need administrator permission and were skipped. ")
                        else (if (fa) "لاگ‌های سرویس لنترن کپی نشد. " else "Could not copy the Lantern service logs. "),
                    )
                    diag.append("\nLantern log folder copy: ${err ?: "no files"}\n")
                }
            }
        }

        try {
            ZipOutputStream(zip.outputStream().buffered()).use { z ->
                z.addText("diagnostics.txt", diag.toString())
                z.addTree("app-logs/", AppPaths.logs)
                z.addFile("app-settings.properties", File(AppPaths.home, "settings.properties"))
                // Only the Mozilla core's log folder: its accounts and config stay out of the zip.
                File(MozillaCore.dataDir, "logs").takeIf { it.isDirectory }?.let { z.addTree("mozilla-logs/", it) }
                lanternCopied.forEach { z.addFile("lantern-service-logs/${it.name}", it) }
            }
        } catch (e: Exception) {
            tempDir?.deleteRecursively()
            return@withContext Result(null, (if (fa) "ساخت فایل لاگ ناموفق بود: " else "Could not create the log file: ") + (e.message ?: ""))
        }
        tempDir?.deleteRecursively()
        if (AppPaths.isWindows) {
            runCatching { ProcessBuilder("explorer.exe", "/select,", zip.absolutePath).start() }
        }
        AppLog.write("logs saved to ${zip.absolutePath}")
        Result(zip, (if (fa) "روی دسکتاپ ذخیره شد: " else "Saved to the Desktop: ") + zip.name + (if (notes.isNotEmpty()) "\n$notes" else ""))
    }
}
