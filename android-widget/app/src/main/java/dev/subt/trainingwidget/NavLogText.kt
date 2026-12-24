package dev.subt.trainingwidget

/**
 * What the navigation, route-map and Strava-routes code writes to the debug log, with nothing personal in it (pure, unit tested): no
 * street names or spoken text, no map tile numbers (they pin down where you are), no Strava athlete id.
 */
object NavLogText {
    /** A Strava API path with the athlete id taken out: "/api/v3/athletes/123/routes" → "/api/v3/athletes/…/routes". */
    fun stravaPath(path: String): String = path.replace(Regex("(/athletes/)\\d+"), "$1…")

    /** A Strava request line for the log: method, host, path without the athlete id, the query (page numbers only) and the answer. */
    fun stravaRequest(method: String, host: String, path: String, query: String?, code: Int): String =
        "$method $host${stravaPath(path)}${query?.let { "?$it" } ?: ""} -> $code"

    /** A terrain tile request for the log: host and zoom, not the tile's x / y. */
    fun tileRequest(host: String, z: Int, code: Int?): String = "GET $host (terrain tile, zoom $z)" + (code?.let { " -> $it" } ?: "")

    /** A spoken line for the log: its length only (it can hold street names). */
    fun spoken(text: String): String = "${text.length} chars"
}
