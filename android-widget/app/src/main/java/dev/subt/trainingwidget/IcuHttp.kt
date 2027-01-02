package dev.subt.trainingwidget

import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.URL

/**
 * Every intervals.icu request goes through here: writes are spaced by the one shared [Pacing.Throttle] (at most 2 per second, across all
 * threads), reads by the [Pacing.Bucket] (burst 8, then 4 per second), and an HTTP 429 is retried after Retry-After / backoff (see [Pacing.withRetry]). The key is only sent in the
 * Authorization header; it is never logged.
 */
object IcuHttp {
    /** Writes: at most 2 a second. */
    val throttle = Pacing.Throttle()
    /** Reads (GET): a burst of 8, then 4 a second. */
    val readBucket = Pacing.Bucket()
    private const val BASE = "https://intervals.icu/api/v1"

    /** Set by a bulk run to show "waiting 4 s" while a retry pauses. */
    @Volatile var onWait: ((tryNo: Int, waitMs: Long) -> Unit)? = null

    /**
     * [pathOrUrl]: a path under /api/v1 (starts with "/") or a full URL. Returns the response body. [bodyText]: a JSON body that isn't
     * an object (a list, e.g. an activity's intervals); used when [body] is null.
     */
    fun request(creds: Credentials, method: String, pathOrUrl: String, body: JSONObject? = null, notFoundText: String? = null, okOn404: Boolean = false,
                bodyText: String? = null): String {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else BASE + pathOrUrl
        testServer?.let { return it(method, shortPath(url), body?.toString() ?: bodyText) }
        return Pacing.withRetry(onWait = { n, ms ->
            DebugLog.log(null, DebugLog.ERR, "intervals.icu $method ${shortPath(url)}: HTTP 429, try $n, waiting ${ms / 1000} s")
            onWait?.invoke(n, ms)
        }) { once(creds, method, url, body?.toString() ?: bodyText, notFoundText, okOn404) }
    }

    /** Tests only: a pretend calendar that answers in place of intervals.icu (method, path, body). Null in the app. */
    @Volatile internal var testServer: ((String, String, String?) -> String)? = null

    private fun shortPath(url: String) = url.removePrefix(BASE).substringBefore('?')

    /** A run's original file; null when it has none (typed in by hand, or kept from another service). Reads only. */
    fun file(creds: Credentials, path: String): ByteArray? {
        val conn = Net.open(URL(BASE + path))
        try {
            readBucket.acquire()
            conn.connectTimeout = 15_000; conn.readTimeout = 40_000
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("API_KEY:${creds.apiKey}".toByteArray(), Base64.NO_WRAP))
            val code = conn.responseCode
            if (code == 404 || code == 422) return null
            if (code == 401 || code == 403) throw AuthException()
            if (code !in 200..299) throw IOException("intervals.icu returned HTTP $code")
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }

    private fun once(creds: Credentials, method: String, url: String, body: String?, notFoundText: String?, okOn404: Boolean): String {
        val conn = Net.open(URL(url))
        try {
            // the network time starts after the wait for a slot; the wait is logged on its own
            val waited = if (method == "GET") readBucket.acquire() else throttle.acquire()
            DebugLog.started()
            conn.requestMethod = method
            conn.connectTimeout = 15_000; conn.readTimeout = 25_000
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("API_KEY:${creds.apiKey}".toByteArray(), Base64.NO_WRAP))
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            DebugLog.net(conn, code, waited)
            if (code == 429) {
                val ra = Pacing.parseRetryAfter(conn.getHeaderField("Retry-After"))
                throttle.holdOff(Pacing.backoffMs(1, ra)); readBucket.holdOff(Pacing.backoffMs(1, ra))
                throw TooManyRequests(ra)
            }
            if (code == 401 || code == 403) { DebugLog.log(null, DebugLog.ERR, "intervals.icu $method ${shortPath(url)} rejected: HTTP $code"); throw AuthException() }
            // already gone: deleting it again is done, not an error
            if (code == 404 && okOn404) return ""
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
