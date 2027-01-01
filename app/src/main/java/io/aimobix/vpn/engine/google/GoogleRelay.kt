package io.aimobix.vpn.engine.google

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Google method: web traffic relayed by the person's own Google Apps Script web app.
 *
 * A local HTTP proxy on 127.0.0.1 opens every request (HTTPS through a per-device certificate
 * authority that only this app, or this user's Windows account, trusts), sends it as JSON to the
 * Apps Script deployment, whose UrlFetchApp fetches the real site, and returns the answer.
 * The request to Google leaves with TLS SNI www.google.com and HTTP Host script.google.com
 * (Google's front end routes by Host), so only "google.com" is visible on the wire.
 *
 * Plain JVM code, shared word for word by the Android and Windows apps.
 */
class GoogleRelay(
    private val dir: File,
    private val log: (String) -> Unit = {},
) {
    @Volatile var deploymentId: String = ""
    @Volatile var authKey: String = ""
    /** Optional fixed Google front-end IP ("" = resolve www.google.com, then built-in IPs). */
    @Volatile var frontIp: String = ""

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "google-relay").apply { isDaemon = true } }
    private val hostContexts = ConcurrentHashMap<String, SSLContext>()
    @Volatile var port: Int = 0
        private set
    @Volatile var requests: Long = 0
        private set

    val running: Boolean get() = server?.isClosed == false

    // ------------------------------------------------------------------ certificate authority

    private val ca: Pair<PrivateKey, X509Certificate> by lazy { loadOrCreateCa() }
    private val leafKey: KeyPair by lazy { ecKeyPair() }

    val caCertificate: X509Certificate get() = ca.second

    /** DER bytes of the CA certificate (what Windows' certutil installs). */
    fun caDer(): ByteArray = ca.second.encoded

    fun caPem(): String = "-----BEGIN CERTIFICATE-----\n" +
        Codec.b64(caDer()).chunked(64).joinToString("\n") + "\n-----END CERTIFICATE-----\n"

    /** SHA-256 fingerprint of the CA, upper-case hex. */
    fun caFingerprint(): String = MessageDigest.getInstance("SHA-256").digest(caDer()).joinToString("") { "%02X".format(it) }

    /** True when [cert] was issued by this device's CA (the in-app browser trusts only these). */
    fun isOurs(cert: X509Certificate): Boolean = runCatching { cert.verify(ca.second.publicKey); true }.getOrDefault(false)

    private fun loadOrCreateCa(): Pair<PrivateKey, X509Certificate> {
        dir.mkdirs()
        val keyFile = File(dir, "ca.key")
        val certFile = File(dir, "ca.der")
        if (keyFile.exists() && certFile.exists()) {
            runCatching {
                val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val cert = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream()) as X509Certificate
                if (cert.notAfter.time > System.currentTimeMillis() + 30L * 86_400_000) return key to cert
            }
        }
        val kp = ecKeyPair()
        val now = System.currentTimeMillis()
        val cn = "Shadow VPN Local CA " + Codec.hex(randomBytes(4))
        val der = X509.build(
            subjectCn = cn, issuerCn = cn, subjectKey = kp.public.encoded, issuerKey = kp.public.encoded,
            signer = kp.private, notBefore = Date(now - 86_400_000L), notAfter = Date(now + 3650L * 86_400_000),
            isCa = true, dnsNames = emptyList(),
        )
        keyFile.writeBytes(kp.private.encoded)
        certFile.writeBytes(der)
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
        log("Google: new device certificate authority $cn")
        return kp.private to cert
    }

    private fun contextFor(host: String): SSLContext = hostContexts.getOrPut(host.lowercase()) {
        val now = System.currentTimeMillis()
        val der = X509.build(
            subjectCn = host, issuerCn = X509.cnOf(ca.second), subjectKey = leafKey.public.encoded,
            issuerKey = ca.second.publicKey.encoded, signer = ca.first,
            notBefore = Date(now - 86_400_000L), notAfter = Date(now + 390L * 86_400_000),
            isCa = false, dnsNames = listOf(host),
        )
        val leaf = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        val pw = "shadow".toCharArray()
        ks.setKeyEntry("k", leafKey.private, pw, arrayOf(leaf, ca.second))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, pw) }
        SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
    }

    // ------------------------------------------------------------------ local proxy

    /** Starts the local proxy (HTTP + CONNECT) on 127.0.0.1 and returns its port. */
    @Synchronized
    fun start(preferPort: Int = 0): Int {
        if (running) return port
        ca // make sure the CA exists before the first connection
        val ss = runCatching { ServerSocket(preferPort, 64, InetAddress.getByName("127.0.0.1")) }
            .getOrElse { ServerSocket(0, 64, InetAddress.getByName("127.0.0.1")) }
        server = ss
        port = ss.localPort
        pool.execute {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                pool.execute { runCatching { handleClient(s) }.onFailure { runCatching { s.close() } } }
            }
        }
        log("Google: local proxy on 127.0.0.1:$port")
        return port
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun handleClient(sock: Socket) {
        sock.soTimeout = 120_000
        val input = BufferedInputStream(sock.getInputStream())
        val out = sock.getOutputStream()
        val head = Http.readHead(input) ?: run { sock.close(); return }
        val (method, target) = head.requestLine()
        if (method.equals("CONNECT", true)) {
            val host = target.substringBeforeLast(':').trim('[', ']')
            val tport = target.substringAfterLast(':').toIntOrNull() ?: 443
            out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
            out.flush()
            val tls = contextFor(host).socketFactory.createSocket(sock, host, sock.port, true) as SSLSocket
            tls.useClientMode = false
            tls.startHandshake()
            val tin = BufferedInputStream(tls.inputStream)
            val tout = tls.outputStream
            val origin = if (tport == 443) "https://$host" else "https://$host:$tport"
            while (true) {
                val h = Http.readHead(tin) ?: break
                if (!serve(h, tin, tout, origin)) break
            }
            runCatching { tls.close() }
        } else {
            var h: Http.Head? = head
            while (h != null) {
                if (!serve(h, input, out, null)) break
                h = Http.readHead(input)
            }
            sock.close()
        }
    }

    /** Relays one request; returns false when the connection should close. */
    private fun serve(head: Http.Head, input: InputStream, out: OutputStream, origin: String?): Boolean {
        val (method, target) = head.requestLine()
        val body = Http.readBody(input, head)
        val url = when {
            origin != null -> origin + (if (target.startsWith("/")) target else "/$target")
            target.startsWith("http://", true) || target.startsWith("https://", true) -> target
            else -> "http://" + (head.header("host") ?: return false) + target
        }
        requests++
        val resp = runCatching { relay(method, url, head.headers, body) }.getOrElse { e ->
            log("Google relay failed for ${url.take(80)}: ${e.message}")
            RelayResponse(502, listOf("Content-Type" to "text/plain; charset=utf-8"),
                ("Shadow VPN · Google relay: ${e.message}").toByteArray())
        }
        val sb = StringBuilder("HTTP/1.1 ${resp.status} ${Http.reason(resp.status)}\r\n")
        for ((k, v) in resp.headers) {
            val lk = k.lowercase()
            if (lk in Http.HOP || lk == "content-length" || lk == "content-encoding" && !resp.gzipped) continue
            sb.append(k).append(": ").append(v.replace("\r", "").replace("\n", " ")).append("\r\n")
        }
        sb.append("Content-Length: ").append(resp.body.size).append("\r\n")
        val close = head.header("connection")?.equals("close", true) == true
        sb.append(if (close) "Connection: close\r\n\r\n" else "Connection: keep-alive\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (!method.equals("HEAD", true)) out.write(resp.body)
        out.flush()
        return !close
    }

    // ------------------------------------------------------------------ relay through Google

    class RelayResponse(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray) {
        val gzipped: Boolean get() = body.size > 2 && body[0] == 0x1f.toByte() && body[1] == 0x8b.toByte()
    }

    fun relay(method: String, url: String, headers: List<Pair<String, String>>, body: ByteArray): RelayResponse {
        val id = deploymentId.ifBlank { throw IllegalStateException("no Apps Script deployment yet") }
        val h = JSONObject()
        for ((k, v) in headers) {
            val lk = k.lowercase()
            if (lk in Http.HOP || lk == "host" || lk == "content-length" || lk == "accept-encoding" || lk.startsWith("proxy-")) continue
            h.put(k, if (h.has(k)) h.optString(k) + ", " + v else v)
        }
        val req = JSONObject().put("k", authKey).put("u", url).put("m", method.lowercase()).put("h", h)
        if (body.isNotEmpty()) req.put("b", Codec.b64(body))
        val payload = req.toString().toByteArray(Charsets.UTF_8)
        var r = fronted("POST", "script.google.com", "/macros/s/$id/exec", payload)
        var hops = 0
        while (r.status in 300..399 && hops < 4) {
            val loc = r.header("location") ?: break
            val u = URI(loc)
            r = fronted("GET", u.host, (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: ""), ByteArray(0))
            hops++
        }
        if (r.status != 200) {
            val text = String(r.body, Charsets.UTF_8)
            throw IllegalStateException(
                when {
                    r.status == 404 -> "deployment not found (check the web app URL)"
                    r.status == 401 || r.status == 403 -> "access denied (deploy as: Execute as Me, Who has access: Anyone)"
                    text.contains("quota", true) -> "daily Google quota used up"
                    else -> "Google answered HTTP ${r.status}"
                },
            )
        }
        val text = String(r.body, Charsets.UTF_8)
        val o = runCatching { JSONObject(text) }.getOrElse {
            throw IllegalStateException(if (text.contains("<html", true)) "the script returned a web page (is it deployed as a web app with access Anyone?)" else "bad answer from the script")
        }
        if (o.has("e")) throw IllegalStateException("script: " + o.optString("e"))
        val outHeaders = ArrayList<Pair<String, String>>()
        o.optJSONObject("h")?.let { hs ->
            for (k in hs.keys()) {
                when (val v = hs.get(k)) {
                    is JSONArray -> for (i in 0 until v.length()) outHeaders += k to v.optString(i)
                    else -> outHeaders += k to v.toString()
                }
            }
        }
        val bodyBytes = o.optString("b").takeIf { it.isNotEmpty() }?.let { Codec.unb64(it) } ?: ByteArray(0)
        return RelayResponse(o.optInt("s", 502), outHeaders, bodyBytes)
    }

    private class Raw(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray) {
        fun header(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
    }

    /** One HTTP/1.1 request to Google's front end: SNI www.google.com, Host [host]. */
    private fun fronted(method: String, host: String, path: String, body: ByteArray): Raw {
        var last: Throwable? = null
        for (ip in frontCandidates()) {
            try {
                return frontedOnce(ip, method, host, path, body)
            } catch (t: Throwable) {
                last = t
                badFronts[ip] = System.currentTimeMillis()
            }
        }
        throw IllegalStateException("cannot reach Google (${last?.message})")
    }

    private val badFronts = ConcurrentHashMap<String, Long>()

    private fun frontCandidates(): List<String> {
        val list = ArrayList<String>()
        if (frontIp.isNotBlank()) list += frontIp.trim()
        runCatching { InetAddress.getAllByName(FRONT_SNI).filter { it is java.net.Inet4Address }.take(2).forEach { list += it.hostAddress!! } }
        list += FRONT_IPS
        val now = System.currentTimeMillis()
        return list.distinct().sortedBy { if ((badFronts[it] ?: 0L) > now - 60_000) 1 else 0 }
    }

    private fun frontedOnce(ip: String, method: String, host: String, path: String, body: ByteArray): Raw {
        val plain = Socket()
        plain.connect(InetSocketAddress(InetAddress.getByName(ip), 443), 8000)
        plain.soTimeout = 45_000
        val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, FRONT_SNI, 443, true) as SSLSocket
        tls.use { s ->
            // Check the certificate is www.google.com's (works on the JDK and on Android).
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            s.startHandshake()
            val req = StringBuilder()
                .append("$method $path HTTP/1.1\r\n")
                .append("Host: $host\r\n")
                .append("User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n")
            if (method == "POST") req.append("Content-Type: application/json\r\nContent-Length: ${body.size}\r\n")
            req.append("\r\n")
            val o = s.outputStream
            o.write(req.toString().toByteArray(Charsets.ISO_8859_1))
            if (body.isNotEmpty()) o.write(body)
            o.flush()
            val input = BufferedInputStream(s.inputStream)
            val head = Http.readHead(input) ?: throw IllegalStateException("no answer")
            val status = head.first.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            val b = Http.readBody(input, head, untilClose = true)
            return Raw(status, head.headers, b)
        }
    }

    companion object {
        const val FRONT_SNI = "www.google.com"
        /** Google front-end addresses tried when www.google.com does not resolve. */
        val FRONT_IPS = listOf("216.239.38.120", "216.239.36.120", "216.239.34.120", "216.239.32.120")

        /** The deployment id from a pasted web-app URL (…/macros/s/<id>/exec) or the bare id. */
        fun parseDeploymentId(input: String): String? {
            val t = input.trim()
            Regex("/macros/(?:u/\\d+/)?s/([A-Za-z0-9_-]{20,})").find(t)?.let { return it.groupValues[1] }
            return Regex("^[A-Za-z0-9_-]{30,}$").find(t)?.value
        }

        fun newAuthKey(): String = Codec.hex(randomBytes(16))

        private fun randomBytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

        private fun ecKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        }.generateKeyPair()

        /** The Apps Script code the person pastes into script.google.com (own code, Apache-2.0). */
        fun appsScript(authKey: String): String = """
// Shadow VPN · Google relay (Apps Script). Deploy > New deployment > Web app,
// Execute as: Me, Who has access: Anyone. Keep KEY secret: it lets only your app use it.
const KEY = "$authKey";
const SKIP = ["host", "content-length", "connection", "accept-encoding", "transfer-encoding", "proxy-connection", "keep-alive", "upgrade", "te"];

function doPost(e) {
  try {
    const req = JSON.parse(e.postData.contents);
    if (req.k !== KEY) return reply({ e: "bad key" });
    const headers = {};
    let contentType = null;
    const h = req.h || {};
    for (const name in h) {
      const low = name.toLowerCase();
      if (SKIP.indexOf(low) >= 0) continue;
      if (low === "content-type") { contentType = h[name]; continue; }
      headers[name] = h[name];
    }
    const opts = { method: req.m || "get", headers: headers, muteHttpExceptions: true, followRedirects: false, validateHttpsCertificates: true };
    if (req.b) {
      opts.payload = Utilities.base64Decode(req.b);
      if (contentType) opts.contentType = contentType;
    }
    const r = UrlFetchApp.fetch(req.u, opts);
    return reply({ s: r.getResponseCode(), h: r.getAllHeaders(), b: Utilities.base64Encode(r.getContent()) });
  } catch (err) {
    return reply({ e: String(err) });
  }
}

function doGet(e) {
  return ContentService.createTextOutput("Shadow VPN relay is running.");
}

function reply(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}
""".trimStart()
    }
}

/** Minimal HTTP/1.1 reading for the proxy and the relay. */
internal object Http {
    val HOP = setOf("connection", "keep-alive", "proxy-connection", "proxy-authorization", "proxy-authenticate", "te", "trailer", "transfer-encoding", "upgrade")

    class Head(val first: String, val headers: List<Pair<String, String>>) {
        fun header(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
        fun requestLine(): Pair<String, String> {
            val p = first.split(' ')
            return p.getOrElse(0) { "" } to p.getOrElse(1) { "/" }
        }
        operator fun component1() = first
    }

    fun readLine(input: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("ISO-8859-1")
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 65_536) throw IllegalStateException("header line too long")
        }
        return b.toString("ISO-8859-1")
    }

    fun readHead(input: InputStream): Head? {
        var first = readLine(input) ?: return null
        while (first.isEmpty()) first = readLine(input) ?: return null
        val headers = ArrayList<Pair<String, String>>()
        while (true) {
            val l = readLine(input) ?: break
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers += l.substring(0, i).trim() to l.substring(i + 1).trim()
            if (headers.size > 200) break
        }
        return Head(first, headers)
    }

    fun readBody(input: InputStream, head: Head, untilClose: Boolean = false): ByteArray {
        val te = head.header("transfer-encoding")
        if (te != null && te.contains("chunked", true)) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input) ?: break
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (size == 0) {
                    while (true) { val l = readLine(input) ?: break; if (l.isEmpty()) break }
                    break
                }
                out.write(readExactly(input, size))
                readLine(input)
            }
            return out.toByteArray()
        }
        val len = head.header("content-length")?.trim()?.toLongOrNull()
        if (len != null) return readExactly(input, len.toInt())
        return if (untilClose) input.readBytes() else ByteArray(0)
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else buf.copyOf(off)
    }

    fun reason(code: Int) = when (code) {
        200 -> "OK"; 204 -> "No Content"; 206 -> "Partial Content"; 301 -> "Moved Permanently"; 302 -> "Found"
        303 -> "See Other"; 304 -> "Not Modified"; 307 -> "Temporary Redirect"; 308 -> "Permanent Redirect"
        400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 502 -> "Bad Gateway"
        else -> "Status"
    }
}

/** Base64 / hex without java.util.Base64 (Android API 24). */
internal object Codec {
    private const val ALPHA = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun b64(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else -1
            sb.append(ALPHA[b0 shr 2])
            sb.append(ALPHA[((b0 and 3) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            sb.append(if (b1 >= 0) ALPHA[((b1 and 15) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)] else '=')
            sb.append(if (b2 >= 0) ALPHA[b2 and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun unb64(s: String): ByteArray {
        val out = ByteArrayOutputStream(s.length * 3 / 4)
        var buf = 0
        var bits = 0
        for (ch in s) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> continue
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}

/** Just enough DER to issue an EC certificate authority and per-site certificates. */
internal object X509 {
    private fun len(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        else -> byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun tlv(tag: Int, content: ByteArray) = byteArrayOf(tag.toByte()) + len(content.size) + content
    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun bool(v: Boolean) = tlv(0x01, byteArrayOf(if (v) 0xFF.toByte() else 0))
    private fun octet(b: ByteArray) = tlv(0x04, b)
    private fun bits(b: ByteArray, unused: Int = 0) = tlv(0x03, byteArrayOf(unused.toByte()) + b)
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun explicit(n: Int, content: ByteArray) = tlv(0xA0 + n, content)

    private fun oid(dotted: String): ByteArray {
        val p = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((p[0] * 40 + p[1]).toInt())
        for (v in p.drop(2)) {
            val stack = ArrayList<Int>()
            var x = v
            stack += (x and 0x7F).toInt()
            x = x shr 7
            while (x > 0) { stack += ((x and 0x7F) or 0x80).toInt(); x = x shr 7 }
            for (b in stack.reversed()) out.write(b)
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun time(d: Date): ByteArray {
        val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = d }
        return if (cal.get(java.util.Calendar.YEAR) < 2050) {
            tlv(0x17, SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        } else {
            tlv(0x18, SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        }
    }

    private fun name(cn: String) = seq(
        set(seq(oid("2.5.4.10"), utf8("Shadow VPN"))),
        set(seq(oid("2.5.4.3"), utf8(cn))),
    )

    private fun keyId(spki: ByteArray) = MessageDigest.getInstance("SHA-1").digest(spki)

    private fun ext(id: String, critical: Boolean, value: ByteArray) =
        if (critical) seq(oid(id), bool(true), octet(value)) else seq(oid(id), octet(value))

    fun cnOf(cert: X509Certificate): String =
        Regex("CN=([^,]+)").find(cert.subjectX500Principal.name)?.groupValues?.get(1) ?: "Shadow VPN Local CA"

    fun build(
        subjectCn: String,
        issuerCn: String,
        subjectKey: ByteArray,
        issuerKey: ByteArray,
        signer: PrivateKey,
        notBefore: Date,
        notAfter: Date,
        isCa: Boolean,
        dnsNames: List<String>,
    ): ByteArray {
        val algId = seq(oid("1.2.840.10045.4.3.2"))
        val serial = BigInteger(1, ByteArray(16).also { SecureRandom().nextBytes(it) }).setBit(127)
        val exts = ArrayList<ByteArray>()
        if (isCa) {
            exts += ext("2.5.29.19", true, seq(bool(true), int(BigInteger.ZERO)))
            exts += ext("2.5.29.15", true, bits(byteArrayOf(0x86.toByte()), 1))
        } else {
            exts += ext("2.5.29.19", true, seq())
            exts += ext("2.5.29.15", true, bits(byteArrayOf(0x80.toByte()), 7))
            exts += ext("2.5.29.37", false, seq(oid("1.3.6.1.5.5.7.3.1")))
            val sans = dnsNames.map { n ->
                val ip = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(n)
                if (ip) tlv(0x87, n.split('.').map { it.toInt().toByte() }.toByteArray())
                else tlv(0x82, n.toByteArray(Charsets.US_ASCII))
            }
            exts += ext("2.5.29.17", false, seq(*sans.toTypedArray()))
        }
        exts += ext("2.5.29.14", false, octet(keyId(subjectKey)))
        exts += ext("2.5.29.35", false, seq(tlv(0x80, keyId(issuerKey))))
        val tbs = seq(
            explicit(0, int(BigInteger.valueOf(2))),
            int(serial),
            algId,
            name(issuerCn),
            seq(time(notBefore), time(notAfter)),
            name(subjectCn),
            subjectKey,
            explicit(3, seq(*exts.toTypedArray())),
        )
        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(signer); update(tbs) }.sign()
        return seq(tbs, algId, bits(sig))
    }
}
