package io.shadowvpn.desktop.engine

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * One V2Ray-style config the user added: the share link as pasted plus the sing-box
 * outbound it turns into. Shared word for word by the Android and Windows apps.
 */
data class V2RayProfile(
    val id: String,
    val name: String,
    /** vless / vmess / trojan / shadowsocks / hysteria2 / tuic */
    val protocol: String,
    val host: String,
    val port: Int,
    val link: String,
    /** Subscription URL this profile came from ("" when pasted by hand). */
    val subscription: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("protocol", protocol)
        .put("host", host).put("port", port).put("link", link).put("subscription", subscription)

    /** The sing-box outbound for this profile, tagged "proxy". */
    fun outbound(): JSONObject = V2RayLinks.parse(link).getOrThrow().outbound

    val protocolLabel: String
        get() = when (protocol) {
            "vless" -> "VLESS"
            "vmess" -> "VMess"
            "trojan" -> "Trojan"
            "shadowsocks" -> "Shadowsocks"
            "hysteria2" -> "Hysteria2"
            "tuic" -> "TUIC"
            else -> protocol.uppercase()
        }

    companion object {
        fun fromJson(o: JSONObject) = V2RayProfile(
            id = o.optString("id"),
            name = o.optString("name"),
            protocol = o.optString("protocol"),
            host = o.optString("host"),
            port = o.optInt("port"),
            link = o.optString("link"),
            subscription = o.optString("subscription"),
        )
    }
}

object V2RayLinks {

    class Parsed(val name: String, val protocol: String, val host: String, val port: Int, val outbound: JSONObject)

    private val SCHEMES = listOf("vless://", "vmess://", "trojan://", "ss://", "hysteria2://", "hy2://", "tuic://")

    fun isLink(s: String): Boolean = SCHEMES.any { s.trim().startsWith(it, ignoreCase = true) }

    fun isSubscriptionUrl(s: String): Boolean {
        val t = s.trim()
        return (t.startsWith("http://", true) || t.startsWith("https://", true)) && !t.contains('\n') && !t.contains(' ')
    }

    /**
     * Pulls every share link out of pasted text or a subscription body: plain lines,
     * or the whole thing base64-encoded (the usual subscription format).
     */
    fun extractLinks(text: String): List<String> {
        val direct = text.split('\n', '\r', ' ', '\t').map { it.trim() }.filter { isLink(it) }
        if (direct.isNotEmpty()) return direct.distinct()
        val decoded = b64(text.trim().replace("\n", "").replace("\r", "")) ?: return emptyList()
        return decoded.split('\n', '\r').map { it.trim() }.filter { isLink(it) }.distinct()
    }

    fun toProfiles(links: List<String>, subscription: String = ""): Pair<List<V2RayProfile>, Int> {
        var failed = 0
        val out = links.mapNotNull { link ->
            parse(link).fold(
                onSuccess = {
                    V2RayProfile(
                        id = java.util.UUID.nameUUIDFromBytes(link.toByteArray()).toString(),
                        name = it.name.ifBlank { "${it.host}:${it.port}" },
                        protocol = it.protocol, host = it.host, port = it.port,
                        link = link, subscription = subscription,
                    )
                },
                onFailure = { failed++; null },
            )
        }
        return out to failed
    }

    fun parse(raw: String): Result<Parsed> = runCatching {
        val link = raw.trim()
        when {
            link.startsWith("vmess://", true) -> vmess(link)
            link.startsWith("vless://", true) -> vlessTrojan(link, "vless")
            link.startsWith("trojan://", true) -> vlessTrojan(link, "trojan")
            link.startsWith("ss://", true) -> shadowsocks(link)
            link.startsWith("hysteria2://", true) || link.startsWith("hy2://", true) -> hysteria2(link)
            link.startsWith("tuic://", true) -> tuic(link)
            else -> error("unsupported link")
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Standard or URL-safe base64, padded or not (pure Kotlin: java.util.Base64 needs API 26). */
    fun b64(s: String): String? {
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
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun dec(s: String?): String = if (s == null) "" else runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun query(q: String?): Map<String, String> {
        if (q.isNullOrBlank()) return emptyMap()
        return q.split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i).lowercase() to dec(it.substring(i + 1))
        }.toMap()
    }

    private class Parts(val user: String, val host: String, val port: Int, val q: Map<String, String>, val name: String)

    /** scheme://user@host:port?query#name, tolerant of IPv6 brackets and unencoded names. */
    private fun split(link: String): Parts {
        val noScheme = link.substringAfter("://")
        val name = dec(noScheme.substringAfter('#', ""))
        val body = noScheme.substringBefore('#')
        val q = query(body.substringAfter('?', ""))
        val main = body.substringBefore('?').trimEnd('/')
        val at = main.lastIndexOf('@')
        val user = if (at >= 0) dec(main.substring(0, at)) else ""
        val hostPort = if (at >= 0) main.substring(at + 1) else main
        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            host = hostPort.substring(1, hostPort.indexOf(']'))
            port = hostPort.substringAfter("]:", "").toIntOrNull() ?: 443
        } else {
            host = hostPort.substringBeforeLast(':')
            port = hostPort.substringAfterLast(':', "").toIntOrNull() ?: 443
        }
        require(host.isNotBlank()) { "missing host" }
        return Parts(user, host, port, q, name)
    }

    private fun alpn(s: String?): JSONArray? =
        s?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.let { JSONArray(it) }

    private fun truthy(s: String?) = s == "1" || s.equals("true", true)

    private fun tls(security: String, sni: String, host: String, q: Map<String, String>, fp: String?): JSONObject? {
        if (security != "tls" && security != "reality" && security != "xtls") return null
        val t = JSONObject().put("enabled", true)
        val serverName = sni.ifBlank { q["host"]?.substringBefore(',').orEmpty() }.ifBlank { host }
        t.put("server_name", serverName)
        if (truthy(q["allowinsecure"]) || truthy(q["insecure"])) t.put("insecure", true)
        alpn(q["alpn"])?.let { t.put("alpn", it) }
        val fingerprint = (fp ?: q["fp"]).orEmpty().ifBlank { if (security == "reality") "chrome" else "" }
        if (fingerprint.isNotBlank() && fingerprint != "none") {
            t.put("utls", JSONObject().put("enabled", true).put("fingerprint", if (fingerprint == "random" || fingerprint == "randomized") "random" else fingerprint))
        }
        if (security == "reality") {
            val pbk = q["pbk"].orEmpty()
            require(pbk.isNotBlank()) { "reality without public key" }
            t.put("reality", JSONObject().put("enabled", true).put("public_key", pbk).put("short_id", q["sid"].orEmpty()))
        }
        return t
    }

    /** sing-box transport for the V2Ray `type` / `net` value; null = raw TCP. */
    private fun transport(net: String, headerType: String, host: String, path: String, serviceName: String): JSONObject? {
        return when (net.lowercase()) {
            "", "tcp", "raw" -> {
                if (headerType == "http") {
                    JSONObject().put("type", "http").put("method", "GET").put("path", path.ifBlank { "/" })
                        .apply { if (host.isNotBlank()) put("host", JSONArray(host.split(',').map { it.trim() })) }
                } else null
            }
            "ws", "websocket" -> {
                val t = JSONObject().put("type", "ws")
                var p = path.ifBlank { "/" }
                // ?ed=2048 in the path = early data in Sec-WebSocket-Protocol (Xray convention).
                val ed = Regex("[?&]ed=(\\d+)").find(p)?.groupValues?.get(1)?.toIntOrNull()
                if (ed != null) {
                    p = p.replace(Regex("[?&]ed=\\d+"), "")
                    t.put("max_early_data", ed).put("early_data_header_name", "Sec-WebSocket-Protocol")
                }
                t.put("path", p.ifBlank { "/" })
                if (host.isNotBlank()) t.put("headers", JSONObject().put("Host", host))
                t
            }
            "grpc", "gun" -> JSONObject().put("type", "grpc").put("service_name", serviceName.ifBlank { path.trim('/') })
            "http", "h2" -> JSONObject().put("type", "http").put("path", path.ifBlank { "/" })
                .apply { if (host.isNotBlank()) put("host", JSONArray(host.split(',').map { it.trim() })) }
            "httpupgrade" -> JSONObject().put("type", "httpupgrade").put("path", path.ifBlank { "/" })
                .apply { if (host.isNotBlank()) put("host", host) }
            "quic" -> JSONObject().put("type", "quic")
            else -> error("transport '$net' is not supported")
        }
    }

    // ------------------------------------------------------------------ protocols

    private fun vlessTrojan(link: String, proto: String): Parsed {
        val p = split(link)
        val q = p.q
        require(p.user.isNotBlank()) { "missing id" }
        val o = JSONObject().put("type", proto).put("tag", "proxy").put("server", p.host).put("server_port", p.port)
        if (proto == "vless") {
            o.put("uuid", p.user)
            q["flow"]?.takeIf { it.isNotBlank() }?.let { o.put("flow", it.removeSuffix("-udp443")) }
            o.put("packet_encoding", "xudp")
        } else {
            o.put("password", p.user)
        }
        val security = q["security"].orEmpty().lowercase().ifBlank { if (proto == "trojan") "tls" else "none" }
        tls(security, q["sni"].orEmpty().ifBlank { q["peer"].orEmpty() }, p.host, q, null)?.let { o.put("tls", it) }
        transport(q["type"].orEmpty(), q["headertype"].orEmpty(), q["host"].orEmpty(), q["path"].orEmpty(), q["servicename"].orEmpty())
            ?.let { o.put("transport", it) }
        return Parsed(p.name, proto, p.host, p.port, o)
    }

    private fun vmess(link: String): Parsed {
        val payload = link.substringAfter("://").substringBefore('#')
        val json = b64(payload)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: error("bad vmess payload")
        val host = json.optString("add").trim()
        val port = json.opt("port").toString().trim().toIntOrNull() ?: 443
        require(host.isNotBlank()) { "missing host" }
        val o = JSONObject().put("type", "vmess").put("tag", "proxy").put("server", host).put("server_port", port)
            .put("uuid", json.optString("id"))
            .put("security", json.optString("scy").ifBlank { "auto" })
            .put("alter_id", json.opt("aid").toString().toIntOrNull() ?: 0)
            .put("packet_encoding", "xudp")
        val q = mutableMapOf<String, String>()
        json.optString("alpn").takeIf { it.isNotBlank() }?.let { q["alpn"] = it }
        if (json.optString("allowInsecure") == "1" || json.optBoolean("allowInsecure", false)) q["allowinsecure"] = "1"
        json.optString("host").takeIf { it.isNotBlank() }?.let { q["host"] = it }
        tls(json.optString("tls").lowercase(), json.optString("sni"), host, q, json.optString("fp").ifBlank { null })?.let { o.put("tls", it) }
        transport(json.optString("net"), json.optString("type"), json.optString("host"), json.optString("path"), json.optString("path"))
            ?.let { o.put("transport", it) }
        return Parsed(json.optString("ps"), "vmess", host, port, o)
    }

    private fun shadowsocks(link: String): Parsed {
        val noScheme = link.substringAfter("://")
        val name = dec(noScheme.substringAfter('#', ""))
        var body = noScheme.substringBefore('#')
        val q = query(body.substringAfter('?', ""))
        body = body.substringBefore('?').trimEnd('/')
        // SIP002: base64(method:password)@host:port, or legacy base64(method:password@host:port).
        if (!body.contains('@')) body = b64(body) ?: error("bad ss link")
        val at = body.lastIndexOf('@')
        var userInfo = body.substring(0, at)
        val hostPort = body.substring(at + 1)
        userInfo = dec(userInfo)
        if (!userInfo.contains(':')) userInfo = b64(userInfo) ?: error("bad ss user info")
        val method = userInfo.substringBefore(':')
        val password = userInfo.substringAfter(':')
        val host = if (hostPort.startsWith("[")) hostPort.substring(1, hostPort.indexOf(']')) else hostPort.substringBeforeLast(':')
        val port = hostPort.substringAfterLast(':').toIntOrNull() ?: error("missing port")
        require(q["plugin"].isNullOrBlank()) { "shadowsocks plugins are not supported" }
        val o = JSONObject().put("type", "shadowsocks").put("tag", "proxy").put("server", host).put("server_port", port)
            .put("method", method).put("password", password)
        return Parsed(name, "shadowsocks", host, port, o)
    }

    private fun hysteria2(link: String): Parsed {
        val p = split(link)
        val q = p.q
        val o = JSONObject().put("type", "hysteria2").put("tag", "proxy").put("server", p.host).put("server_port", p.port)
            .put("password", p.user)
        val ports = q["mport"].orEmpty().ifBlank { q["ports"].orEmpty() }
        if (ports.isNotBlank()) o.put("server_ports", JSONArray(ports.split(',').map { it.trim().replace('-', ':') }))
        if (q["obfs"].orEmpty().isNotBlank() && q["obfs"] != "none") {
            o.put("obfs", JSONObject().put("type", q["obfs"]).put("password", q["obfs-password"].orEmpty()))
        }
        val t = JSONObject().put("enabled", true).put("server_name", q["sni"].orEmpty().ifBlank { p.host })
        if (truthy(q["insecure"]) || truthy(q["allowinsecure"])) t.put("insecure", true)
        t.put("alpn", alpn(q["alpn"]) ?: JSONArray(listOf("h3")))
        o.put("tls", t)
        return Parsed(p.name, "hysteria2", p.host, p.port, o)
    }

    private fun tuic(link: String): Parsed {
        val p = split(link)
        val q = p.q
        val o = JSONObject().put("type", "tuic").put("tag", "proxy").put("server", p.host).put("server_port", p.port)
            .put("uuid", p.user.substringBefore(':')).put("password", p.user.substringAfter(':', ""))
        q["congestion_control"]?.takeIf { it.isNotBlank() }?.let { o.put("congestion_control", it) }
        q["udp_relay_mode"]?.takeIf { it.isNotBlank() }?.let { o.put("udp_relay_mode", it) }
        val t = JSONObject().put("enabled", true).put("server_name", q["sni"].orEmpty().ifBlank { p.host })
        if (truthy(q["insecure"]) || truthy(q["allow_insecure"]) || truthy(q["allowinsecure"])) t.put("insecure", true)
        t.put("alpn", alpn(q["alpn"]) ?: JSONArray(listOf("h3")))
        o.put("tls", t)
        return Parsed(p.name, "tuic", p.host, p.port, o)
    }

    // ------------------------------------------------------------------ full config

    /**
     * A complete sing-box config: one local mixed (SOCKS5 + HTTP) inbound on 127.0.0.1:[port],
     * the profile as "proxy", Iranian sites and private ranges direct, DNS through the proxy.
     * [hijackDns] = answer DNS packets that arrive through the inbound (Android's TUN bridge).
     * [bootstrapDns] = plain resolver for the server's own name (the network's DNS).
     */
    fun buildConfig(
        profile: V2RayProfile,
        port: Int,
        bootstrapDns: String,
        hijackDns: Boolean,
        logFile: String? = null,
        clashApi: String? = null,
    ): JSONObject {
        val proxy = profile.outbound()
        val cfg = JSONObject()
        cfg.put("log", JSONObject().put("level", "warn").put("timestamp", true).apply { if (logFile != null) put("output", logFile) })
        cfg.put(
            "dns",
            JSONObject()
                .put("servers", JSONArray()
                    .put(JSONObject().put("type", "tcp").put("tag", "remote").put("server", "1.1.1.1").put("detour", "proxy"))
                    .put(bootstrapServer(bootstrapDns)))
                .put("final", "remote")
                .put("strategy", "ipv4_only"),
        )
        cfg.put(
            "inbounds",
            JSONArray().put(
                JSONObject().put("type", "mixed").put("tag", "local").put("listen", "127.0.0.1").put("listen_port", port),
            ),
        )
        cfg.put("outbounds", JSONArray().put(proxy).put(JSONObject().put("type", "direct").put("tag", "direct")))
        val rules = JSONArray().put(JSONObject().put("action", "sniff"))
        if (hijackDns) rules.put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
        rules.put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
        rules.put(JSONObject().put("domain_suffix", JSONArray(listOf(".ir"))).put("outbound", "direct"))
        cfg.put(
            "route",
            JSONObject().put("rules", rules).put("final", "proxy")
                .put("default_domain_resolver", JSONObject().put("server", "bootstrap").put("strategy", "prefer_ipv4")),
        )
        if (clashApi != null) {
            cfg.put("experimental", JSONObject().put("clash_api", JSONObject().put("external_controller", clashApi)))
        }
        return cfg
    }

    /**
     * A throwaway sing-box config for measuring real delays: every profile becomes an outbound
     * tagged "t<index>", no inbounds, and the Clash API on [controller] answers
     * GET /proxies/t<index>/delay — a real HTTPS request through each server.
     */
    fun buildTestConfig(profiles: List<V2RayProfile>, bootstrapDns: String, controller: String): JSONObject {
        val outs = JSONArray()
        profiles.forEachIndexed { i, p ->
            val o = runCatching { p.outbound() }.getOrNull() ?: return@forEachIndexed
            o.put("tag", "t$i")
            outs.put(o)
        }
        outs.put(JSONObject().put("type", "direct").put("tag", "direct"))
        return JSONObject()
            .put("log", JSONObject().put("level", "error"))
            .put("dns", JSONObject().put("servers", JSONArray().put(
                bootstrapServer(bootstrapDns))))
            .put("outbounds", outs)
            .put("route", JSONObject().put("final", "direct")
                .put("default_domain_resolver", JSONObject().put("server", "bootstrap").put("strategy", "prefer_ipv4")))
            .put("experimental", JSONObject().put("clash_api", JSONObject().put("external_controller", controller)))
    }

    /** "local" = the system resolver (Windows); otherwise a plain UDP DNS server address. */
    private fun bootstrapServer(dns: String): JSONObject =
        if (dns == "local") JSONObject().put("type", "local").put("tag", "bootstrap")
        else JSONObject().put("type", "udp").put("tag", "bootstrap").put("server", dns.ifBlank { "8.8.8.8" })

    /**
     * Delay test target, as Hiddify / v2rayNG measure it: a plain-HTTP 204, so the number is the
     * server's round trip and not an extra TLS handshake to Google on top of it.
     */
    const val TEST_URL = "http://cp.cloudflare.com/generate_204"
}
