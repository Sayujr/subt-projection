package dev.subt.trainingwidget

import android.content.Context
import java.io.File
import java.net.URL

/**
 * "My Strava routes": the athlete's own routes and their GPX, read only (GET requests and the OAuth token exchange; nothing is ever written
 * to Strava). Uses the same Strava API app, encrypted keys and token refresh as the route finder ([RouteApis], [RouteKeys]).
 * The token goes in the Authorization header only, never in a URL or a log ([DebugLog.net] logs no headers). Blocking: call off the main thread.
 */
object StravaRoutes {
    private const val K_ATHLETE = "strava_athlete"
    private const val K_SCOPE = "strava_scope"
    /** The route finder's state slot: [RouteApis.stravaFinish] checks the callback against it. */
    private const val K_STATE = "strava_state"

    sealed class Res<out T> {
        class Ok<T>(val v: T) : Res<T>()
        class Err(val msg: String, val reconnect: Boolean = false) : Res<Nothing>()
    }

    /**
     * The one Strava sign-in for the whole app (My Strava routes and the route finder's popularity): the authorize URL, always with
     * read + read_all, and a fresh state; null when no Client ID is saved. Both use the same tokens ([RouteApis.stravaToken]).
     */
    fun authStart(ctx: Context, redirect: String = StravaCore.REDIRECT): String? {
        val id = RouteKeys.load(ctx, RouteKeys.STRAVA_ID) ?: return null
        val state = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        RouteKeys.putStr(ctx, K_STATE, state)
        return StravaCore.authUrl(id, state, redirect, StravaCore.SCOPE)
    }

    /**
     * The callback, from either path (/strava-routes, or the older /strava of Where to run): the code is exchanged by
     * [RouteApis.stravaFinish] (state checked there), and the granted scopes are stored.
     */
    fun finish(ctx: Context, code: String?, state: String?, error: String?, scope: String?): String {
        val msg = RouteApis.stravaFinish(ctx, code, state, error)
        if (RouteApis.stravaConnected(ctx) && error == null && !code.isNullOrBlank()) {
            RouteKeys.putStr(ctx, K_SCOPE, scope?.takeIf { it.isNotBlank() })
            // a new sign-in may be another account: look the athlete up again
            RouteKeys.putStr(ctx, K_ATHLETE, null)
        }
        return msg
    }

    /** Whether the last sign-in allowed private routes. */
    fun hasPrivate(ctx: Context): Boolean = StravaCore.hasPrivate(RouteKeys.getStr(ctx, K_SCOPE))

    /** The granted scopes of the last sign-in, or null. */
    fun scope(ctx: Context): String? = RouteKeys.getStr(ctx, K_SCOPE)

    /** Ends the connection on this phone: the tokens, the athlete id and the granted scopes go (the Client ID and Secret stay). */
    fun disconnect(ctx: Context) {
        RouteApis.stravaDisconnect(ctx)
        RouteKeys.putStr(ctx, K_ATHLETE, null)
        RouteKeys.putStr(ctx, K_SCOPE, null)
    }

    /** Disconnects and removes the Client ID and Secret from this phone. */
    fun removeKeys(ctx: Context) {
        disconnect(ctx)
        RouteKeys.remove(ctx, RouteKeys.STRAVA_ID)
        RouteKeys.remove(ctx, RouteKeys.STRAVA_SECRET)
    }

    private class Resp(val code: Int, val body: String)

    private fun get(url: String, token: String, accept: String = "application/json"): Resp {
        val conn = Net.open(URL(url))
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", RouteReq.USER_AGENT)
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("Authorization", "Bearer $token")
            val code = conn.responseCode
            // not DebugLog.net: the request path holds the athlete id
            DebugLog.log(null, DebugLog.NET, NavLogText.stravaRequest("GET", conn.url.host, conn.url.path, conn.url.query, code))
            val s = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Resp(code, s)
        } finally { conn.disconnect() }
    }

    /** A good access token (refreshed when it expires within 5 minutes), or why there isn't one. */
    private fun token(ctx: Context): Res<String> {
        if (!RouteApis.stravaConfigured(ctx)) return Res.Err("Set up Strava in Settings › Strava first")
        if (!RouteApis.stravaConnected(ctx)) return Res.Err(StravaCore.MSG_RECONNECT, reconnect = true)
        if (!RouteApis.rateOk(ctx)) return Res.Err(StravaCore.MSG_LIMIT)
        val t = runCatching { RouteApis.stravaToken(ctx) }.getOrNull()
        if (t != null) return Res.Ok(t)
        // stravaToken drops the connection when Strava refuses the refresh
        return if (!RouteApis.stravaConnected(ctx)) Res.Err(StravaCore.MSG_RECONNECT, reconnect = true)
        else Res.Err("Couldn't reach Strava. Check the connection and try again")
    }

    /** One counted GET; 429 and 401 become the screen's messages. */
    private fun call(ctx: Context, url: String, token: String, accept: String = "application/json"): Res<String> {
        if (!RouteApis.rateOk(ctx)) return Res.Err(StravaCore.MSG_LIMIT)
        val r = runCatching { get(url, token, accept) }.getOrElse { DebugLog.netError(URL(url).host + NavLogText.stravaPath(URL(url).path), it); return Res.Err("Couldn't reach Strava. Check the connection and try again") }
        RouteApis.countCall(ctx)
        if (r.code in 200..299) return Res.Ok(r.body)
        return Res.Err(StravaCore.errorText(r.code), reconnect = r.code == 401 || r.code == 403)
    }

    private fun athleteId(ctx: Context, token: String): Res<Long> {
        RouteKeys.getStr(ctx, K_ATHLETE)?.toLongOrNull()?.let { return Res.Ok(it) }
        return when (val r = call(ctx, StravaCore.athleteUrl(), token)) {
            is Res.Err -> r
            is Res.Ok -> StravaCore.parseAthleteId(r.v)?.let { RouteKeys.putStr(ctx, K_ATHLETE, it.toString()); Res.Ok(it) }
                ?: Res.Err("Strava sent an answer the app couldn't read")
        }
    }

    /** All the athlete's routes, page by page (at most [StravaCore.MAX_PAGES] pages). */
    fun routes(ctx: Context): Res<List<StravaCore.Route>> {
        val token = when (val t = token(ctx)) { is Res.Err -> return t; is Res.Ok -> t.v }
        val ath = when (val a = athleteId(ctx, token)) { is Res.Err -> return a; is Res.Ok -> a.v }
        val out = ArrayList<StravaCore.Route>()
        var page = 1
        while (true) {
            val body = when (val r = call(ctx, StravaCore.routesUrl(ath, page), token)) {
                is Res.Err -> return if (out.isEmpty()) r else Res.Ok(out)
                is Res.Ok -> r.v
            }
            val got = StravaCore.parseRoutes(body)
            out += got
            if (!StravaCore.morePages(got.size, page)) break
            page++
        }
        DebugLog.log(ctx, "NET", "strava routes: ${out.size} listed")
        return Res.Ok(out)
    }

    fun gpxFile(ctx: Context, routeId: String): File = File(File(ctx.filesDir, "routes").apply { mkdirs() }, StravaCore.gpxFileName(routeId))

    /**
     * Downloads the route's GPX to filesDir/routes/strava_<id>.gpx (written to a temp file first, so a failed download never leaves half a
     * file). When Strava can't be reached but an earlier copy exists, that copy is used.
     */
    fun downloadGpx(ctx: Context, routeId: String): Res<File> {
        val f = gpxFile(ctx, routeId)
        val token = when (val t = token(ctx)) { is Res.Err -> return if (f.exists() && !t.reconnect) Res.Ok(f) else t; is Res.Ok -> t.v }
        return when (val r = call(ctx, StravaCore.gpxUrl(routeId), token, "application/gpx+xml, application/xml, */*")) {
            is Res.Err -> if (f.exists() && !r.reconnect) Res.Ok(f) else r
            is Res.Ok -> {
                if (!StravaCore.looksLikeGpx(r.v)) return if (f.exists()) Res.Ok(f) else Res.Err("Strava didn't send a GPX file")
                val tmp = File(f.parentFile, f.name + ".tmp")
                val saved = runCatching {
                    tmp.writeText(r.v, Charsets.UTF_8)
                    var ok = tmp.renameTo(f)
                    if (!ok) { f.delete(); ok = tmp.renameTo(f) }
                    ok
                }.getOrDefault(false)
                if (!saved) { tmp.delete(); return Res.Err("Couldn't save the route on this phone") }
                Res.Ok(f)
            }
        }
    }
}
