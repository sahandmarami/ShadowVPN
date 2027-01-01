package io.aimobix.vpn.engine.serverless

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serverless method: no server at all. Xray's "freedom" outbound connects straight to each site
 * but splits the TLS ClientHello into small pieces sent a few milliseconds apart, so filters that
 * read the server name (SNI) from the first packet miss it. Names are resolved over DNS-over-HTTPS
 * (the DoH connection is fragmented the same way), so poisoned DNS answers are avoided too.
 *
 * Works against SNI/DNS filtering on a normal connection; it cannot help when the international
 * internet is cut, and sites blocked by IP stay blocked. QUIC (UDP 443) is refused so browsers
 * fall back to TLS over TCP, which is what gets fragmented.
 *
 * Shadow VPN's own config (Apache-2.0), written for this app; the idea follows the public
 * "fragment + DoH" serverless approach. Plain JVM code, shared word for word by Android and Windows.
 */
object ServerlessConfig {
    /** One fragment profile; the app tries them in order until a real request gets through. */
    data class Profile(val id: String, val length: String, val interval: String, val packets: String = "tlshello")

    val PROFILES = listOf(
        Profile("a", "100-200", "10-20"),
        Profile("b", "10-30", "5-10"),
        Profile("c", "1-5", "1-3", "1-3"),
    )

    private val PRIVATE = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8",
        "169.254.0.0/16", "100.64.0.0/10", "224.0.0.0/4", "fc00::/7", "fe80::/10", "::1/128",
    )

    /**
     * @param socksPort local SOCKS5 port (with UDP, for the Android TUN bridge).
     * @param httpPort local HTTP proxy port for the Windows system proxy, or 0 for none.
     */
    fun build(profile: Profile, socksPort: Int, httpPort: Int = 0, logLevel: String = "warning"): JSONObject {
        val sniff = JSONObject().put("enabled", true).put("destOverride", JSONArray().put("http").put("tls"))
        val inbounds = JSONArray().put(
            JSONObject().put("tag", "socks-in").put("listen", "127.0.0.1").put("port", socksPort).put("protocol", "socks")
                .put("settings", JSONObject().put("udp", true).put("ip", "127.0.0.1").put("auth", "noauth"))
                .put("sniffing", sniff),
        )
        if (httpPort > 0) {
            inbounds.put(
                JSONObject().put("tag", "http-in").put("listen", "127.0.0.1").put("port", httpPort).put("protocol", "http")
                    .put("settings", JSONObject()).put("sniffing", sniff),
            )
        }
        val fragment = JSONObject().put("tag", "fragment").put("protocol", "freedom")
            .put("settings", JSONObject().put("fragment",
                JSONObject().put("packets", profile.packets).put("length", profile.length).put("interval", profile.interval)))
            .put("streamSettings", JSONObject().put("sockopt",
                JSONObject().put("tcpNoDelay", true).put("domainStrategy", "UseIPv4")))
        val direct = JSONObject().put("tag", "direct").put("protocol", "freedom")
            .put("streamSettings", JSONObject().put("sockopt", JSONObject().put("domainStrategy", "UseIPv4")))
        val outbounds = JSONArray()
            .put(fragment)
            .put(direct)
            .put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
        val dns = JSONObject()
            .put("tag", "dns-internal")
            .put("queryStrategy", "UseIPv4")
            .put("hosts", JSONObject()
                .put("cloudflare-dns.com", JSONArray().put("104.16.248.249").put("104.16.249.249"))
                .put("dns.google", JSONArray().put("8.8.8.8").put("8.8.4.4")))
            .put("servers", JSONArray().put("https://cloudflare-dns.com/dns-query").put("https://dns.google/dns-query"))
        val rules = JSONArray()
            .put(JSONObject().put("inboundTag", JSONArray().put("dns-internal")).put("outboundTag", "fragment"))
            .put(JSONObject().put("network", "udp").put("port", "53").put("outboundTag", "dns-out"))
            .put(JSONObject().put("network", "tcp").put("port", "53").put("outboundTag", "dns-out"))
            .put(JSONObject().put("network", "udp").put("port", "443").put("outboundTag", "block"))
            .put(JSONObject().put("ip", JSONArray(PRIVATE)).put("outboundTag", "direct"))
            .put(JSONObject().put("network", "udp").put("outboundTag", "direct"))
            .put(JSONObject().put("network", "tcp").put("outboundTag", "fragment"))
        return JSONObject()
            .put("log", JSONObject().put("loglevel", logLevel))
            .put("dns", dns)
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rules))
    }

    /** Sites used to check the path: SNI-filtered in Iran, so a pass means fragmentation works. */
    val CHECK_URLS = listOf(
        "https://www.youtube.com/generate_204",
        "https://www.google.com/generate_204",
        "https://www.gstatic.com/generate_204",
    )
}
