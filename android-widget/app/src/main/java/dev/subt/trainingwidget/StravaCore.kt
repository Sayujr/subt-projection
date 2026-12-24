package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * "My Strava routes", the pure parts: the authorize URL (read-only: read + read_all, so private routes are listed too), token and
 * route-list parsing, the expiry check, request URLs, file names and the text shown per route. No Android, no network, no keys kept.
 */
object StravaCore {
    /**
     * Strava only checks the domain against the API app's "Authorization Callback Domain" (localhost); the path picks the screen that
     * gets the answer. Every sign-in starts here now; the older Where to run path ([RGeo.STRAVA_REDIRECT]) still works for a sign-in
     * started before the update.
     */
    const val REDIRECT = "trainingtoday://localhost/strava-routes"
    const val CALLBACK_DOMAIN = "localhost"
    /** Read only: public data plus private routes. Nothing that can write. */
    const val SCOPE = "read,read_all"
    const val AUTHORIZE = "https://www.strava.com/oauth/mobile/authorize"
    const val API = "https://www.strava.com/api/v3/"
    const val PER_PAGE = 50
    const val MAX_PAGES = 10
    /** Refresh when the access token expires within this many seconds. */
    const val MARGIN_S = 300L

    const val MSG_RECONNECT = "Reconnect Strava"
    const val MSG_LIMIT = "Strava limit reached, try later"

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** The authorize page (opened in the browser). The client secret never goes in it. */
    fun authUrl(clientId: String, state: String, redirect: String = REDIRECT, scope: String = SCOPE): String =
        "$AUTHORIZE?client_id=${enc(clientId)}&redirect_uri=${enc(redirect)}&response_type=code&approval_prompt=auto" +
            "&scope=${enc(scope)}&state=${enc(state)}"

    class Token(val access: String, val refresh: String, val expiresAt: Long, val athleteId: Long?)

    /** The token answer (code exchange or refresh). Null when it holds no access token. The athlete is only in the code exchange. */
    fun parseToken(body: String): Token? = runCatching {
        val o = JSONObject(body)
        val access = o.optString("access_token")
        if (access.isBlank()) return@runCatching null
        val ath = o.optJSONObject("athlete")?.optLong("id", 0L)?.takeIf { it > 0 }
        Token(access, o.optString("refresh_token"), o.optLong("expires_at", 0L), ath)
    }.getOrNull()

    /** True while the token is good for at least [margin] more seconds. 0 (unknown) counts as expired. */
    fun fresh(expiresAt: Long, nowSec: Long, margin: Long = MARGIN_S): Boolean = expiresAt > 0 && expiresAt - margin > nowSec

    /** Whether the granted scopes (the callback's "scope" parameter) include private routes. */
    fun hasPrivate(granted: String?): Boolean = granted?.split(',')?.any { it.trim() == "read_all" } == true

    /** Settings › Routes: the one Strava line (setup lives in Settings › Strava). */
    fun routesStatus(connected: Boolean): String = if (connected) "Strava ✓ connected · manage ›" else "Strava: not connected · set up ›"

    /** Settings › Strava: what the last sign-in allows ([granted]: the scopes Strava sent back, null when not known). */
    fun scopeStatus(granted: String?): String = when {
        hasPrivate(granted) -> "private routes included"
        granted.isNullOrBlank() -> "reconnect to include private routes"
        else -> "public routes only · reconnect to include private ones"
    }

    class Route(val id: String, val name: String, val distanceM: Double, val climbM: Double, val isPrivate: Boolean, val run: Boolean?)

    /**
     * One page of `GET /athletes/{id}/routes`. Ids come from "id_str" when present: route ids are too big to trust as JSON numbers.
     * Type 1 = ride, 2 = run (null when missing).
     */
    fun parseRoutes(body: String): List<Route> = runCatching {
        val a = JSONArray(body)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id_str").takeIf { s -> s.isNotBlank() && s.all { it.isDigit() } }
                ?: if (o.has("id")) o.opt("id")?.toString()?.takeIf { s -> s.isNotBlank() && s.all { it.isDigit() } } else null
            if (id == null) return@mapNotNull null
            val type = if (o.has("type") && !o.isNull("type")) o.optInt("type", 0) else 0
            Route(
                id = id,
                name = o.optString("name").trim().ifBlank { "Route $id" },
                distanceM = o.optDouble("distance", 0.0).let { if (it.isNaN()) 0.0 else it },
                climbM = o.optDouble("elevation_gain", 0.0).let { if (it.isNaN()) 0.0 else it },
                isPrivate = o.optBoolean("private", false),
                run = when (type) { 2 -> true; 1 -> false; else -> null },
            )
        }
    }.getOrDefault(emptyList())

    /** Another page is worth asking for when this one was full. */
    fun morePages(got: Int, page: Int, perPage: Int = PER_PAGE): Boolean = got >= perPage && page < MAX_PAGES

    fun athleteUrl() = API + "athlete"
    fun routesUrl(athleteId: Long, page: Int, perPage: Int = PER_PAGE) = API + "athletes/$athleteId/routes?page=$page&per_page=$perPage"
    fun gpxUrl(routeId: String) = API + "routes/" + routeId.filter { it.isDigit() } + "/export_gpx"
    fun gpxFileName(routeId: String) = "strava_" + routeId.filter { it.isDigit() } + ".gpx"

    /** The athlete id from `GET /athlete`. */
    fun parseAthleteId(body: String): Long? = runCatching { JSONObject(body).optLong("id", 0L).takeIf { it > 0 } }.getOrNull()

    /** A GPX file, not an error page. */
    fun looksLikeGpx(body: String): Boolean = body.take(600).contains("<gpx")

    /** "6.2 mi (10.0 km) · 330 ft (100 m) climb". */
    fun line(r: Route): String {
        val ft = (r.climbM * 3.28084).let { Math.round(it) }
        val m = Math.round(r.climbM)
        return Fmt.dist(r.distanceM) + " · " + String.format(Locale.US, "%d ft (%d m) climb", ft, m)
    }

    /** What to show for a failed Strava call. */
    fun errorText(code: Int): String = when (code) {
        401 -> MSG_RECONNECT
        403 -> "Strava refused (no access to this route). Reconnect Strava with private access"
        404 -> "Strava couldn't find it"
        429 -> MSG_LIMIT
        in 500..599 -> "Strava is having trouble ($code), try later"
        else -> "Strava answered $code"
    }
}
