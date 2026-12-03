package dev.subt.trainingwidget

import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.URL

/**
 * Every intervals.icu request goes through here: spaced by the one shared [Pacing.Throttle] (at most 2 per second, across all
 * threads), and an HTTP 429 is retried after Retry-After / backoff (see [Pacing.withRetry]). The key is only sent in the
 * Authorization header; it is never logged.
 */
object IcuHttp {
    val throttle = Pacing.Throttle()
    private const val BASE = "https://intervals.icu/api/v1"

    /** Set by a bulk run to show "waiting 4 s" while a retry pauses. */
    @Volatile var onWait: ((tryNo: Int, waitMs: Long) -> Unit)? = null

    /** [pathOrUrl]: a path under /api/v1 (starts with "/") or a full URL. Returns the response body. */
    fun request(creds: Credentials, method: String, pathOrUrl: String, body: JSONObject? = null, notFoundText: String? = null): String {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else BASE + pathOrUrl
        return Pacing.withRetry(onWait = { n, ms ->
            DebugLog.log(null, DebugLog.ERR, "intervals.icu $method ${shortPath(url)}: HTTP 429, try $n, waiting ${ms / 1000} s")
            onWait?.invoke(n, ms)
        }) { once(creds, method, url, body, notFoundText) }
    }

    private fun shortPath(url: String) = url.removePrefix(BASE).substringBefore('?')

    private fun once(creds: Credentials, method: String, url: String, body: JSONObject?, notFoundText: String?): String {
        val conn = Net.open(URL(url))
        try {
            throttle.acquire()
            conn.requestMethod = method
            conn.connectTimeout = 15_000; conn.readTimeout = 25_000
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("API_KEY:${creds.apiKey}".toByteArray(), Base64.NO_WRAP))
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            DebugLog.net(conn, code)
            if (code == 429) {
                val ra = Pacing.parseRetryAfter(conn.getHeaderField("Retry-After"))
                throttle.holdOff(Pacing.backoffMs(1, ra))
                throw TooManyRequests(ra)
            }
            if (code == 401 || code == 403) { DebugLog.log(null, DebugLog.ERR, "intervals.icu $method ${shortPath(url)} rejected: HTTP $code"); throw AuthException() }
            if (code == 404 && notFoundText != null) throw IOException(notFoundText)
            if (code !in 200..299) {
                val err = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(200) }.getOrNull().orEmpty()
                DebugLog.log(null, DebugLog.ERR, "intervals.icu $method ${shortPath(url)} failed: HTTP $code $err")
                throw IOException("intervals.icu returned HTTP $code")
            }
            return if (code == 204) "" else conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }
}
