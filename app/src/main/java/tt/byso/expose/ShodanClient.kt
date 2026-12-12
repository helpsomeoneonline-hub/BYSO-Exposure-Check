package tt.byso.expose

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** A single open service Shodan sees on the host. */
data class Service(
    val port: Int,
    val transport: String,
    val product: String,
    val isCameraPort: Boolean
)

data class ExposureResult(
    val ip: String,
    val org: String,
    val isp: String,
    val country: String,
    val city: String,
    val os: String,
    val services: List<Service>,
    val lastUpdate: String
)

/**
 * Live TCP reachability check. By design it only ever targets the caller's own
 * current public IP (fetched fresh from Shodan's myip), never a typed address,
 * so it can't be aimed at other people's hosts. Like canyouseeme.org, it answers
 * "is this port on my own connection open right now?".
 */
object LiveProbe {
    sealed class Result {
        data class Open(val ip: String, val port: Int) : Result()
        data class Closed(val ip: String, val port: Int) : Result()
        data class Failed(val message: String) : Result()
    }

    fun check(ownIp: String, port: Int): Result {
        return try {
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress(ownIp, port), 4000)
                Result.Open(ownIp, port)
            }
        } catch (e: java.net.SocketTimeoutException) {
            Result.Closed(ownIp, port)
        } catch (e: java.net.ConnectException) {
            Result.Closed(ownIp, port)
        } catch (e: Exception) {
            Result.Failed(e.message ?: "Could not run the check.")
        }
    }
}

sealed class LookupOutcome {
    data class Found(val result: ExposureResult) : LookupOutcome()
    /** 404 from Shodan = host not in its index = not visibly exposed. */
    object NotIndexed : LookupOutcome()
    data class Error(val message: String) : LookupOutcome()
}

/**
 * Talks to the Shodan API. Rotates between two keys: if the first is out of
 * credits or unauthorized, it retries the same request with the second.
 */
class ShodanClient(private val keys: List<String>) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val usableKeys = keys.filter { it.isNotBlank() }

    /** Returns the caller's public IP as Shodan sees it, or null on failure. */
    fun myIp(): String? {
        for (key in usableKeys) {
            val req = Request.Builder()
                .url("https://api.shodan.io/tools/myip?key=$key")
                .build()
            try {
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        return body.trim().trim('"')
                    }
                    if (!shouldRotate(resp.code)) return null
                }
            } catch (e: Exception) {
                // try next key
            }
        }
        return null
    }

    fun lookup(ip: String): LookupOutcome {
        if (usableKeys.isEmpty()) return LookupOutcome.Error("No Shodan API key is set.")
        var lastError = "Could not reach Shodan."
        for ((index, key) in usableKeys.withIndex()) {
            val req = Request.Builder()
                .url("https://api.shodan.io/shodan/host/$ip?key=$key")
                .build()
            try {
                http.newCall(req).execute().use { resp ->
                    when {
                        resp.isSuccessful -> {
                            val body = resp.body?.string().orEmpty()
                            return LookupOutcome.Found(parse(ip, JSONObject(body)))
                        }
                        resp.code == 404 -> return LookupOutcome.NotIndexed
                        shouldRotate(resp.code) -> {
                            lastError = "Key ${index + 1} rejected (HTTP ${resp.code})."
                            // fall through to next key
                        }
                        else -> {
                            lastError = "Shodan error (HTTP ${resp.code})."
                            return LookupOutcome.Error(lastError)
                        }
                    }
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Network error."
            }
        }
        return LookupOutcome.Error(lastError)
    }

    /** 401 unauthorized, 403 forbidden, 429 rate/credit limit -> try the other key. */
    private fun shouldRotate(code: Int): Boolean = code == 401 || code == 403 || code == 429

    private fun parse(ip: String, o: JSONObject): ExposureResult {
        val services = mutableListOf<Service>()
        val data = o.optJSONArray("data")
        if (data != null) {
            for (i in 0 until data.length()) {
                val d = data.getJSONObject(i)
                val port = d.optInt("port")
                val transport = d.optString("transport", "tcp")
                val product = d.optString("product", "")
                val module = d.optJSONObject("_shodan")?.optString("module", "").orEmpty()
                val cam = port == 554 || port == 37777 || port == 8554 ||
                    module.contains("rtsp", true) || module.contains("webcam", true) ||
                    product.contains("camera", true) || product.contains("rtsp", true) ||
                    product.contains("hikvision", true) || product.contains("dahua", true)
                services.add(Service(port, transport, product, cam))
            }
        }
        services.sortBy { it.port }
        val location = o.optJSONObject("location") ?: o
        return ExposureResult(
            ip = ip,
            org = o.optString("org", ""),
            isp = o.optString("isp", ""),
            country = location.optString("country_name", o.optString("country_name", "")),
            city = location.optString("city", o.optString("city", "")),
            os = o.optString("os", "").let { if (it == "null") "" else it },
            services = services,
            lastUpdate = o.optString("last_update", "")
        )
    }
}
