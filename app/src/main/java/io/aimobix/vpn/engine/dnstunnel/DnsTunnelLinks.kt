package io.aimobix.vpn.engine.dnstunnel

import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import kotlin.random.Random

/**
 * One DNS-tunnel config: a dnstt or Slipstream server reached through public DNS resolvers.
 * The tunnel client (dnstt-client / slipstream-client) opens a local TCP port that leads to the
 * server's backend (a SOCKS5 proxy, an SSH server or a Shadowsocks server); sing-box sits in front
 * of it as the local SOCKS/HTTP proxy. Shared word for word by the Android and Windows apps.
 */
data class DnsTunnelProfile(
    val id: String,
    val name: String,
    /** "dnstt" or "slipstream". */
    val transport: String,
    val domain: String,
    /** dnstt server public key (64 hex digits). */
    val pubkey: String = "",
    /** Resolvers named by the config itself ("ip:port"). */
    val resolvers: List<String> = emptyList(),
    /** "socks", "ssh" or "shadowsocks": what the server forwards the tunnel to. */
    val backend: String = "socks",
    val user: String = "",
    val password: String = "",
    /** SSH private key (PEM) when the SSH backend uses a key. */
    val sshKey: String = "",
    /** Shadowsocks method when backend = shadowsocks. */
    val ssMethod: String = "",
    /** Slipstream server certificate (PEM), optional. */
    val cert: String = "",
    /** The list URL this came from ("" = added by hand or bundled). */
    val source: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("transport", transport).put("domain", domain)
        .put("pubkey", pubkey).put("resolvers", JSONArray(resolvers)).put("backend", backend)
        .put("user", user).put("password", password).put("sshKey", sshKey).put("ssMethod", ssMethod)
        .put("cert", cert).put("source", source)

    val transportLabel: String get() = if (transport == "slipstream") "Slipstream" else "DNSTT"

    companion object {
        fun fromJson(o: JSONObject) = DnsTunnelProfile(
            id = o.optString("id"),
            name = o.optString("name"),
            transport = o.optString("transport", "dnstt"),
            domain = o.optString("domain"),
            pubkey = o.optString("pubkey"),
            resolvers = o.optJSONArray("resolvers")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            backend = o.optString("backend", "socks"),
            user = o.optString("user"),
            password = o.optString("password"),
            sshKey = o.optString("sshKey"),
            ssMethod = o.optString("ssMethod"),
            cert = o.optString("cert"),
            source = o.optString("source"),
        )
    }
}

/** A public resolver from the bundled lists. */
data class DnsResolver(val ip: String, val name: String = "", val port: Int = 53) {
    val address: String get() = "$ip:$port"
}

object DnsTunnelLinks {

    class ParseResult(val profiles: List<DnsTunnelProfile>, val unsupported: Int, val encrypted: Int)

    private val HEX64 = Regex("(?i)\\b[0-9a-f]{64}\\b")
    private val IPV4 = Regex("\\b((?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)){3})(?::(\\d{1,5}))?\\b")
    private val HOST = Regex("(?i)\\b((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{1,62})\\b")

    fun isListUrl(s: String): Boolean {
        val t = s.trim()
        return (t.startsWith("http://", true) || t.startsWith("https://", true)) && !t.contains('\n') && !t.contains(' ')
    }

    /**
     * Every DNS-tunnel config in pasted text or a downloaded list: slipnet:// and dnst:// links,
     * JSON objects/arrays, or the plain "domain + public key" posts shared in Telegram channels.
     */
    fun parseText(text: String, source: String = ""): ParseResult {
        val input = text.lines().filter { !it.trimStart().startsWith("#") }.joinToString("\n").trim()
        if (input.isEmpty()) return ParseResult(emptyList(), 0, 0)
        val out = ArrayList<DnsTunnelProfile>()
        var unsupported = 0
        var encrypted = 0
        val tokens = input.split('\n', '\r', ' ', '\t', ',', ';', '"', '\'', '`', '<', '>').map { it.trim() }.filter { it.isNotEmpty() }
        for (tok in tokens) {
            when {
                tok.startsWith("slipnet-enc://", true) || tok.startsWith("slipnet-bundle-enc://", true) -> encrypted++
                tok.startsWith("slipnet://", true) -> parseSlipnet(tok, source)?.let { out += it } ?: run { unsupported++ }
                tok.startsWith("dnst://", true) -> parseDnst(tok, source)?.let { out += it } ?: run { unsupported++ }
            }
        }
        if (out.isEmpty() && (input.startsWith("{") || input.startsWith("["))) {
            runCatching {
                val arr = if (input.startsWith("[")) JSONArray(input) else JSONArray().put(JSONObject(input))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    fromLooseJson(o, source)?.let { out += it } ?: run { unsupported++ }
                }
            }
        }
        if (out.isEmpty() && unsupported == 0 && encrypted == 0) {
            // A whole base64 list (like a subscription)?
            b64Text(input.replace("\n", "").replace("\r", ""))?.takeIf { it.contains("://") }?.let { decoded ->
                val r = parseText(decoded, source)
                if (r.profiles.isNotEmpty()) return r
            }
            out += parsePlainPosts(input, source)
        } else {
            // Plain "domain + key" posts mixed in with links.
            val plain = input.split(Regex("\\n\\s*\\n")).filter { !it.contains("://") }.joinToString("\n\n")
            if (plain.isNotBlank()) out += parsePlainPosts(plain, source)
        }
        return ParseResult(out.distinctBy { it.id }, unsupported, encrypted)
    }

    // ------------------------------------------------------------------ slipnet://

    /**
     * slipnet:// = base64 of "|"-separated fields (the SlipNet export format, public in its docs
     * and in server tools that generate it). Fields used here:
     * 0 version, 1 tunnel type, 2 name, 3 domain, 4 resolvers "host:port:auth,…", 11 public key,
     * 12/13 SOCKS user/password, 15/16 SSH user/password, 21 DoH URL, 23 SSH auth type,
     * 24 SSH private key (base64), 41 VayDNS dnstt-compat flag.
     */
    fun parseSlipnet(link: String, source: String = ""): DnsTunnelProfile? = runCatching {
        val body = link.substringAfter("://").substringBefore('#').trim()
        val decoded = b64Text(body) ?: return null
        val f = decoded.split('|')
        fun at(i: Int) = f.getOrNull(i)?.trim().orEmpty()
        val type = at(1).lowercase()
        val domain = at(3).trimEnd('.')
        if (domain.isBlank()) return null
        val ssh = type.endsWith("_ssh")
        val base = type.removeSuffix("_ssh")
        val transport = when (base) {
            "dnstt", "sayedns", "noizdns" -> "dnstt"
            "vaydns" -> if (at(41) == "1") "dnstt" else return null
            "slipstream" -> "slipstream"
            else -> return null
        }
        val pub = at(11).lowercase()
        if (transport == "dnstt" && !HEX64.matches(pub)) return null
        val resolvers = at(4).split(',').mapNotNull { r ->
            val p = r.trim().split(':')
            val host = p.getOrNull(0)?.trim().orEmpty()
            if (!IPV4.matches(host)) null else "$host:${p.getOrNull(1)?.toIntOrNull() ?: 53}"
        }
        val sshKey = if (ssh && at(23).equals("key", true)) b64Text(at(24)).orEmpty() else ""
        val name = at(2).ifBlank { domain }
        DnsTunnelProfile(
            id = idFor(transport, domain, pub, if (ssh) "ssh" else "socks"),
            name = name,
            transport = transport,
            domain = domain,
            pubkey = if (transport == "dnstt") pub else "",
            resolvers = resolvers,
            backend = if (ssh) "ssh" else "socks",
            user = if (ssh) at(15) else at(12),
            password = if (ssh) at(16) else at(13),
            sshKey = sshKey,
            source = source,
        )
    }.getOrNull()

    // ------------------------------------------------------------------ dnst://

    /** dnst://<domain>/<transport>/<backend>?params#tag, or dnst://<base64url JSON>. */
    fun parseDnst(link: String, source: String = ""): DnsTunnelProfile? = runCatching {
        val rest = link.substringAfter("://")
        if (!rest.contains('/')) {
            val json = JSONObject(b64Text(rest.substringBefore('#')) ?: return null)
            return fromLooseJson(json, source)
        }
        val uri = URI(link.trim())
        val domain = uri.host ?: rest.substringBefore('/')
        val parts = (uri.rawPath ?: "").trim('/').split('/')
        val q = query(uri.rawQuery)
        buildProfile(
            transport = parts.getOrNull(0).orEmpty(),
            backend = parts.getOrNull(1).orEmpty().ifBlank { "socks" },
            domain = domain,
            pubkey = q["pubkey"].orEmpty(),
            user = q["user"].orEmpty(),
            password = q["password"].orEmpty(),
            pk = q["pk"].orEmpty(),
            method = q["method"].orEmpty(),
            cert = q["cert"].orEmpty(),
            name = uri.rawFragment?.let { dec(it) }.orEmpty(),
            resolvers = q["resolver"].orEmpty(),
            source = source,
        )
    }.getOrNull()

    private fun fromLooseJson(o: JSONObject, source: String): DnsTunnelProfile? {
        val p = o.optJSONObject("params") ?: o
        fun s(vararg keys: String): String {
            for (k in keys) {
                val v = p.optString(k, o.optString(k, ""))
                if (v.isNotBlank()) return v
            }
            return ""
        }
        val transport = s("transport", "type", "protocol", "tunnel").lowercase()
        return buildProfile(
            transport = transport.ifBlank { if (s("pubkey", "publicKey", "public_key", "key").isNotBlank()) "dnstt" else "slipstream" },
            backend = s("backend").ifBlank { "socks" },
            domain = s("domain", "ns", "host", "server"),
            pubkey = s("pubkey", "publicKey", "public_key", "key"),
            user = s("user", "username"),
            password = s("password", "pass"),
            pk = s("pk", "privateKey"),
            method = s("method"),
            cert = s("cert"),
            name = s("tag", "name", "remark", "remarks"),
            resolvers = s("resolver", "resolvers", "dns"),
            source = source,
        )
    }

    private fun buildProfile(
        transport: String, backend: String, domain: String, pubkey: String, user: String, password: String,
        pk: String, method: String, cert: String, name: String, resolvers: String, source: String,
    ): DnsTunnelProfile? {
        val t = when (transport.lowercase()) {
            "dnstt", "noizdns", "sayedns" -> "dnstt"
            "slipstream" -> "slipstream"
            else -> return null
        }
        val b = when (backend.lowercase()) {
            "socks", "socks5" -> "socks"
            "ssh" -> "ssh"
            "shadowsocks", "ss" -> "shadowsocks"
            else -> return null
        }
        val d = domain.trim().trimEnd('.').lowercase()
        if (!HOST.matches(d)) return null
        val pub = pubkey.trim().lowercase()
        if (t == "dnstt" && !HEX64.matches(pub)) return null
        val res = IPV4.findAll(resolvers).map { "${it.groupValues[1]}:${it.groupValues[2].ifBlank { "53" }}" }.toList()
        return DnsTunnelProfile(
            id = idFor(t, d, pub, b),
            name = name.ifBlank { d },
            transport = t,
            domain = d,
            pubkey = if (t == "dnstt") pub else "",
            resolvers = res,
            backend = b,
            user = user,
            password = password,
            sshKey = if (pk.isNotBlank()) pem(pk, "OPENSSH PRIVATE KEY") else "",
            ssMethod = method,
            cert = if (cert.isNotBlank()) pem(cert, "CERTIFICATE") else "",
            source = source,
        )
    }

    /**
     * Plain posts as shared in Telegram channels, e.g.
     *   Domain: t.example.com   PubKey: 0123…(64 hex)   DNS: 1.2.3.4
     * or a dnstt-client / slipstream-client command line. One post = one config; posts are split
     * on blank lines.
     */
    private fun parsePlainPosts(text: String, source: String): List<DnsTunnelProfile> {
        val out = ArrayList<DnsTunnelProfile>()
        val blocks = text.split(Regex("\\n\\s*\\n")).ifEmpty { listOf(text) }
        for (block in blocks) {
            val pub = HEX64.find(block)?.value?.lowercase().orEmpty()
            val isSlip = block.contains("slipstream", true)
            if (pub.isEmpty() && !isSlip) continue
            // Prefer a host named after a "domain"/"ns" label; otherwise the first host that is
            // not an IP, a URL host of a DoH resolver or a known non-tunnel name.
            val labelled = Regex("(?i)(?:domain|dom|ns|tunnel|host|دامنه)\\s*[:=：]?\\s*((?:[a-z0-9-]+\\.)+[a-z][a-z0-9-]+)").find(block)?.groupValues?.get(1)
            val candidates = HOST.findAll(block).map { it.value.lowercase() }
                .filter { !it.startsWith("t.me") && !it.contains("telegram") && !it.endsWith("dns.google") && it != "cloudflare-dns.com" }
                .toList()
            val domain = (labelled ?: candidates.firstOrNull { h ->
                // the command line form: "... <domain> 127.0.0.1:1080"
                !h.matches(Regex("(?i)(www\\.)?(github|google|youtube|instagram)\\.com"))
            })?.lowercase() ?: continue
            val res = IPV4.findAll(block).map { it.groupValues[1] to (it.groupValues[2].ifBlank { "53" }) }
                .filter { (ip, port) -> !ip.startsWith("127.") && port == "53" }
                .map { (ip, port) -> "$ip:$port" }.toList()
            val backend = when {
                block.contains("ssh", true) -> "ssh"
                else -> "socks"
            }
            val user = Regex("(?i)(?:user(?:name)?|یوزر)\\s*[:=：]\\s*(\\S+)").find(block)?.groupValues?.get(1).orEmpty()
            val pass = Regex("(?i)(?:pass(?:word)?|پسورد|رمز)\\s*[:=：]\\s*(\\S+)").find(block)?.groupValues?.get(1).orEmpty()
            val transport = if (pub.isNotEmpty()) "dnstt" else "slipstream"
            out += DnsTunnelProfile(
                id = idFor(transport, domain, pub, backend),
                name = domain,
                transport = transport,
                domain = domain,
                pubkey = pub,
                resolvers = res,
                backend = backend,
                user = user,
                password = pass,
                source = source,
            )
        }
        return out
    }

    // ------------------------------------------------------------------ resolver lists

    /** {"servers":[{"name":…,"ip":…}]} (the CC0 list format used by dnstt_xyz_app) or plain IPs. */
    fun parseResolvers(text: String): List<DnsResolver> {
        val t = text.trim()
        val out = ArrayList<DnsResolver>()
        if (t.startsWith("{") || t.startsWith("[")) {
            runCatching {
                val arr = if (t.startsWith("[")) JSONArray(t) else JSONObject(t).optJSONArray("servers") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.opt(i)
                    if (o is JSONObject) {
                        val ip = o.optString("ip").trim()
                        if (IPV4.matches(ip)) out += DnsResolver(ip, o.optString("name"))
                    } else if (o is String && IPV4.matches(o.trim())) out += DnsResolver(o.trim())
                }
            }
        } else {
            IPV4.findAll(t).forEach { out += DnsResolver(it.groupValues[1], port = it.groupValues[2].toIntOrNull() ?: 53) }
        }
        return out.distinctBy { it.address }
    }

    /** Public resolvers outside Iran, tried when the Iranian ones do not pass the tunnel. */
    val GLOBAL_RESOLVERS = listOf(
        DnsResolver("8.8.8.8", "Google"), DnsResolver("8.8.4.4", "Google"),
        DnsResolver("1.1.1.1", "Cloudflare"), DnsResolver("1.0.0.1", "Cloudflare"),
        DnsResolver("9.9.9.9", "Quad9"), DnsResolver("149.112.112.112", "Quad9"),
        DnsResolver("208.67.222.222", "OpenDNS"), DnsResolver("94.140.14.14", "AdGuard"),
    )

    /** Encrypted fallbacks for dnstt (by IP, so they need no DNS lookup of their own). */
    val DOH_FALLBACKS = listOf("https://8.8.8.8/dns-query", "https://1.1.1.1/dns-query", "https://9.9.9.9/dns-query")
    val DOT_FALLBACKS = listOf("8.8.8.8:853", "1.1.1.1:853")

    /**
     * Quick check that [resolver] reaches the tunnel's name server: a TXT query for a random
     * name under the tunnel domain must come back with NOERROR, NXDOMAIN or FORMERR (the dnstt /
     * slipstream server answers those for junk names). SERVFAIL, REFUSED or silence = no path.
     * Returns the round trip in ms, or 0.
     */
    fun probeResolver(resolver: DnsResolver, domain: String, timeoutMs: Int = 2500): Int = runCatching {
        val label = (1..10).map { "abcdefghijklmnopqrstuvwxyz234567"[Random.nextInt(32)] }.joinToString("")
        val id = Random.nextInt(0, 65535)
        val q = buildQuery(id, "$label.$domain", 16)
        DatagramSocket().use { sock ->
            sock.soTimeout = timeoutMs
            val t0 = System.nanoTime()
            sock.send(DatagramPacket(q, q.size, InetSocketAddress(InetAddress.getByName(resolver.ip), resolver.port)))
            val buf = ByteArray(1500)
            val deadline = t0 + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                if (pkt.length < 12) continue
                val rid = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
                if (rid != id) continue
                if (buf[2].toInt() and 0x80 == 0) continue
                val rcode = buf[3].toInt() and 0x0F
                return if (rcode == 0 || rcode == 1 || rcode == 3) ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1) else 0
            }
            0
        }
    }.getOrDefault(0)

    private fun buildQuery(id: Int, name: String, qtype: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(id shr 8); out.write(id and 0xFF)
        out.write(0x01); out.write(0x00) // RD
        out.write(0); out.write(1) // QDCOUNT
        out.write(0); out.write(0); out.write(0); out.write(0)
        out.write(0); out.write(1) // ARCOUNT (EDNS0)
        for (label in name.trimEnd('.').split('.')) {
            val b = label.toByteArray(Charsets.US_ASCII)
            out.write(b.size); out.write(b)
        }
        out.write(0)
        out.write(qtype shr 8); out.write(qtype and 0xFF)
        out.write(0); out.write(1) // IN
        // OPT RR: root name, type 41, UDP payload 1232
        out.write(0); out.write(0); out.write(41); out.write(1232 shr 8); out.write(1232 and 0xFF)
        out.write(0); out.write(0); out.write(0); out.write(0); out.write(0); out.write(0)
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ tunnel client arguments

    /** Command line for the tunnel client listening on 127.0.0.1:[port]. */
    fun clientArgs(
        profile: DnsTunnelProfile,
        binary: String,
        port: Int,
        resolver: String?,
        doh: String? = null,
        dot: String? = null,
        certFile: String? = null,
    ): List<String> = if (profile.transport == "slipstream") {
        buildList {
            add(binary)
            add("--tcp-listen-host"); add("127.0.0.1")
            add("--tcp-listen-port"); add(port.toString())
            add("--resolver"); add(resolver ?: "8.8.8.8:53")
            add("--domain"); add(profile.domain)
            if (certFile != null) { add("--cert"); add(certFile) }
        }
    } else {
        buildList {
            add(binary)
            when {
                doh != null -> { add("-doh"); add(doh) }
                dot != null -> { add("-dot"); add(dot) }
                else -> { add("-udp"); add(resolver ?: "8.8.8.8:53") }
            }
            add("-pubkey"); add(profile.pubkey)
            add(profile.domain)
            add("127.0.0.1:$port")
        }
    }

    // ------------------------------------------------------------------ sing-box front

    /** The sing-box outbound that speaks to the server's backend through the tunnel port. */
    fun backendOutbound(profile: DnsTunnelProfile, tunnelPort: Int): JSONObject {
        val o = JSONObject().put("tag", "proxy").put("server", "127.0.0.1").put("server_port", tunnelPort)
        when (profile.backend) {
            "ssh" -> {
                o.put("type", "ssh").put("user", profile.user.ifBlank { "root" })
                if (profile.sshKey.isNotBlank()) o.put("private_key", profile.sshKey)
                else o.put("password", profile.password)
            }
            "shadowsocks" -> o.put("type", "shadowsocks")
                .put("method", profile.ssMethod.ifBlank { "chacha20-ietf-poly1305" })
                .put("password", profile.password)
            else -> {
                o.put("type", "socks").put("version", "5")
                if (profile.user.isNotBlank()) o.put("username", profile.user).put("password", profile.password)
            }
        }
        return o
    }

    /**
     * Local sing-box: mixed inbound on 127.0.0.1:[port] -> the backend through the tunnel.
     * The tunnel carries TCP only, so DNS goes over TCP through it and other UDP is refused
     * (apps fall back to TCP right away). Iranian sites and private ranges stay direct.
     */
    fun buildFrontConfig(
        profile: DnsTunnelProfile,
        port: Int,
        tunnelPort: Int,
        bootstrapDns: String,
        hijackDns: Boolean,
        logFile: String? = null,
    ): JSONObject {
        val cfg = JSONObject()
        cfg.put("log", JSONObject().put("level", "warn").put("timestamp", true).apply { if (logFile != null) put("output", logFile) })
        val bootstrap = if (bootstrapDns == "local") JSONObject().put("type", "local").put("tag", "bootstrap")
        else JSONObject().put("type", "udp").put("tag", "bootstrap").put("server", bootstrapDns.ifBlank { "8.8.8.8" })
        cfg.put(
            "dns",
            JSONObject()
                .put("servers", JSONArray()
                    .put(JSONObject().put("type", "tcp").put("tag", "remote").put("server", "1.1.1.1").put("detour", "proxy"))
                    .put(bootstrap))
                .put("final", "remote")
                .put("strategy", "ipv4_only"),
        )
        cfg.put("inbounds", JSONArray().put(
            JSONObject().put("type", "mixed").put("tag", "local").put("listen", "127.0.0.1").put("listen_port", port),
        ))
        cfg.put("outbounds", JSONArray().put(backendOutbound(profile, tunnelPort)).put(JSONObject().put("type", "direct").put("tag", "direct")))
        val rules = JSONArray().put(JSONObject().put("action", "sniff"))
        if (hijackDns) rules.put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        rules.put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
        rules.put(JSONObject().put("domain_suffix", JSONArray(listOf(".ir"))).put("outbound", "direct"))
        rules.put(JSONObject().put("network", "udp").put("action", "reject"))
        cfg.put(
            "route",
            JSONObject().put("rules", rules).put("final", "proxy")
                .put("default_domain_resolver", JSONObject().put("server", "bootstrap").put("strategy", "prefer_ipv4")),
        )
        return cfg
    }

    // ------------------------------------------------------------------ helpers

    fun idFor(transport: String, domain: String, pubkey: String, backend: String): String {
        val md = MessageDigest.getInstance("SHA-256").digest("$transport|$domain|$pubkey|$backend".toByteArray())
        return "dns_" + md.take(6).joinToString("") { "%02x".format(it) }
    }

    private fun pem(b64url: String, kind: String): String {
        if (b64url.contains("-----BEGIN")) return b64url
        val std = b64url.trim().replace('-', '+').replace('_', '/').let { it + "=".repeat((4 - it.length % 4) % 4) }
        return "-----BEGIN $kind-----\n" + std.chunked(64).joinToString("\n") + "\n-----END $kind-----\n"
    }

    private fun dec(s: String): String = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun query(q: String?): Map<String, String> =
        q.orEmpty().split('&').filter { it.contains('=') }.associate { dec(it.substringBefore('=')) to dec(it.substringAfter('=')) }

    /** Standard or URL-safe base64 to text (pure Kotlin: java.util.Base64 needs API 26). */
    fun b64Text(s: String): String? = b64Bytes(s)?.let { String(it, Charsets.UTF_8) }

    fun b64Bytes(s: String): ByteArray? {
        val t = s.trim().trimEnd('=')
        if (t.isEmpty()) return null
        val out = java.io.ByteArrayOutputStream(t.length * 3 / 4 + 3)
        var buf = 0
        var bits = 0
        for (ch in t) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                '\n', '\r', ' ' -> continue
                else -> return null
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
}
