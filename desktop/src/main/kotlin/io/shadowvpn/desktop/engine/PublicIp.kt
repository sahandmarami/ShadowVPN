package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** The public IP and its country (same public sources as the Android app). */
object PublicIp {
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private fun get(url: String): String? = runCatching {
        val req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8))
            .header("User-Agent", "ShadowVPN-Desktop/1.0").GET().build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() in 200..299) r.body() else null
    }.getOrNull()

    suspend fun lookup(): IpView? = withContext(Dispatchers.IO) {
        get("https://api.ip.sb/geoip")?.let { body ->
            runCatching {
                val j = JSONObject(body)
                val ip = j.optString("ip")
                if (ip.isNotBlank()) return@withContext IpView(ip, j.optString("country_code"), j.optString("country"), j.optString("city"))
            }
        }
        get("https://ipwho.is/")?.let { body ->
            runCatching {
                val j = JSONObject(body)
                val ip = j.optString("ip")
                if (ip.isNotBlank()) return@withContext IpView(ip, j.optString("country_code"), j.optString("country"), j.optString("city"))
            }
        }
        get("https://1.1.1.1/cdn-cgi/trace")?.let { body ->
            val map = body.lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            val ip = map["ip"].orEmpty()
            if (ip.isNotBlank()) return@withContext IpView(ip, map["loc"].orEmpty(), "", "")
        }
        null
    }
}
