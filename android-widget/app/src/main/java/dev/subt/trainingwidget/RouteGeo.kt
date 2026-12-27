package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Where to run, the pure geometry (no Android): distances, a local metre projection, bounding boxes, coordinate rounding for every
 * request that leaves the phone, the sun's position (NOAA), the units shown, and the links built for other apps.
 * Exact coordinates of a stay never leave the device: outside services get a bounding box or coordinates rounded to 3 decimals.
 */
object RGeo {
    private const val R = 6371008.8
    const val M_PER_MI = 1609.344
    const val M_PER_FT = 0.3048

    fun rad(d: Double) = d * PI / 180.0
    fun deg(r: Double) = r * 180.0 / PI

    /** Great-circle distance in metres. */
    fun dist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = rad(lat2 - lat1); val dLon = rad(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(rad(lat1)) * cos(rad(lat2)) * sin(dLon / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(a)))
    }

    /** Rounded to 3 decimals (about 100 m): the most precise a coordinate is ever sent anywhere. */
    fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    fun fmt3(v: Double): String = String.format(Locale.US, "%.3f", round3(v))

    /** Local flat projection in metres around a centre: x east, y north. Good to a few metres over 20 km. */
    class Proj(val lat0: Double, val lon0: Double) {
        private val kx = cos(rad(lat0)) * 111_320.0
        private val ky = 110_540.0
        fun x(lon: Double) = (lon - lon0) * kx
        fun y(lat: Double) = (lat - lat0) * ky
        fun lon(x: Double) = lon0 + x / kx
        fun lat(y: Double) = lat0 + y / ky
    }

    /** South, west, north, east in degrees. */
    data class BBox(val s: Double, val w: Double, val n: Double, val e: Double) {
        fun contains(lat: Double, lon: Double) = lat in s..n && lon in w..e
        fun covers(o: BBox) = o.s >= s && o.n <= n && o.w >= w && o.e <= e
        fun union(o: BBox) = BBox(min(s, o.s), min(w, o.w), max(n, o.n), max(e, o.e))
        val centerLat get() = (s + n) / 2
        val centerLon get() = (w + e) / 2
        /** Grown outward to whole multiples of 10^-[decimals] degrees (never more precise than 3 decimals). */
        fun outward(decimals: Int = 3): BBox {
            val f = 10.0.pow(min(decimals, 3))
            return BBox(floor(s * f) / f, floor(w * f) / f, ceil(n * f) / f, ceil(e * f) / f)
        }
        fun pad(m: Double): BBox {
            val dLat = m / 110_540.0; val dLon = m / (111_320.0 * cos(rad((s + n) / 2)))
            return BBox(s - dLat, w - dLon, n + dLat, e + dLon)
        }
        /** "s,w,n,e" as Overpass reads it, each value with at most 3 decimals. */
        fun overpass(): String = listOf(s, w, n, e).joinToString(",") { fmt3(it) }
        /** Strava's "sw_lat,sw_lng,ne_lat,ne_lng". */
        fun strava(): String = listOf(s, w, n, e).joinToString(",") { fmt3(it) }
        val key get() = overpass()
        fun quarters(): List<BBox> {
            val ml = (s + n) / 2; val mo = (w + e) / 2
            return listOf(BBox(s, w, ml, mo), BBox(s, mo, ml, e), BBox(ml, w, n, mo), BBox(ml, mo, n, e))
        }

        companion object {
            fun around(lat: Double, lon: Double, radiusM: Double): BBox = BBox(lat, lon, lat, lon).pad(radiusM)
            fun of(points: List<Pair<Double, Double>>): BBox? {
                if (points.isEmpty()) return null
                return BBox(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
            }
        }
    }

    // ---------------------------------------------------------------- units

    /** "2.3 mi (3.7 km)". */
    fun miKm(m: Double): String = String.format(Locale.US, "%.1f mi (%.1f km)", m / M_PER_MI, m / 1000.0)

    /** "2.3 mi". */
    fun mi(m: Double): String = String.format(Locale.US, "%.1f mi", m / M_PER_MI)

    /** "+300 ft (+91 m)". */
    fun ftM(m: Double): String = String.format(Locale.US, "+%d ft (+%d m)", Math.round(m / M_PER_FT), Math.round(m))

    /** "07:10". */
    fun hhmm(min: Int): String { val m = ((min % 1440) + 1440) % 1440; return String.format(Locale.US, "%02d:%02d", m / 60, m % 60) }

    /** "7am", "12pm", "5pm". */
    fun hourWord(h: Int): String = when { h == 0 -> "12am"; h < 12 -> "${h}am"; h == 12 -> "12pm"; else -> "${h - 12}pm" }

    /** "N", "ESE"… for an azimuth in degrees. */
    fun compass(az: Double): String {
        val names = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        return names[(((az % 360 + 360) % 360) / 22.5 + 0.5).toInt() % 16]
    }

    // ---------------------------------------------------------------- links

    /** Map zoom (14–16) that fits a route of this size on a phone screen. */
    fun heatZoom(spanM: Double): Int = when {
        spanM > 4500 -> 14
        spanM > 1800 -> 15
        else -> 16
    }

    /** Strava's global heatmap (running, dark, hot) centred on [lat]/[lon], rounded to 3 decimals; opened in the browser. */
    fun heatmapUrl(lat: Double, lon: Double, zoom: Int, sport: String = "Run"): String =
        "https://www.strava.com/maps/global-heatmap?style=dark&sport=$sport&gColor=hot&gOpacity=100#${zoom.coerceIn(14, 16)}/${fmt3(lat)}/${fmt3(lon)}"

    /** Google Maps turn-by-turn to [lat]/[lon] (the join point, not the stay): walking or driving. */
    fun mapsNavUri(lat: Double, lon: Double, drive: Boolean): String =
        String.format(Locale.US, "google.navigation:q=%.6f,%.6f&mode=%s", lat, lon, if (drive) "d" else "w")

    /** The same in a browser when the Maps app isn't there. */
    fun mapsWebUrl(lat: Double, lon: Double, drive: Boolean): String =
        String.format(Locale.US, "https://www.google.com/maps/dir/?api=1&destination=%.6f,%.6f&travelmode=%s", lat, lon, if (drive) "driving" else "walking")

    /** The older Where to run callback path; still received (a sign-in started before the update), new sign-ins use [StravaCore.REDIRECT]. */
    const val STRAVA_REDIRECT = "trainingtoday://localhost/strava"

    /** Strava's mobile OAuth page: the app's one read-only scope (read + read_all, [StravaCore.SCOPE]). No secret in it. */
    fun stravaAuthUrl(clientId: String, state: String, redirect: String = STRAVA_REDIRECT): String =
        StravaCore.authUrl(clientId, state, redirect, StravaCore.SCOPE)


    // ---------------------------------------------------------------- Strava's encoded polyline

    fun decodePolyline(s: String): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var i = 0; var lat = 0; var lon = 0
        while (i < s.length) {
            for (k in 0..1) {
                var shift = 0; var result = 0
                while (true) {
                    if (i >= s.length) return out
                    val b = s[i++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                    if (b < 0x20) break
                }
                val d = if (result and 1 != 0) (result shr 1).inv() else result shr 1
                if (k == 0) lat += d else lon += d
            }
            out += lat / 1e5 to lon / 1e5
        }
        return out
    }

    // ---------------------------------------------------------------- GPX

    /** A GPX 1.1 track of the given points (lat, lon), with a name; for the watch (via the share sheet). */
    fun gpx(name: String, pts: List<Pair<Double, Double>>): String = buildString {
        val safe = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Training Today\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("<trk><name>").append(safe).append("</name><trkseg>\n")
        for ((la, lo) in pts) append(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>\n", la, lo))
        append("</trkseg></trk>\n</gpx>\n")
    }
}

/**
 * The sun's position with NOAA's solar position equations (the NOAA Solar Calculator spreadsheet), including atmospheric
 * refraction. Accurate to well under 0.1° for dates near the present. Azimuth: degrees clockwise from north.
 */
object SolarPos {
    data class Pos(val azimuth: Double, val elevation: Double)

    fun at(epochMs: Long, lat: Double, lon: Double): Pos {
        val jd = epochMs / 86_400_000.0 + 2440587.5
        val jc = (jd - 2451545.0) / 36525.0
        val l0 = ((280.46646 + jc * (36000.76983 + jc * 0.0003032)) % 360 + 360) % 360
        val m = 357.52911 + jc * (35999.05029 - 0.0001537 * jc)
        val e = 0.016708634 - jc * (0.000042037 + 0.0000001267 * jc)
        val c = sin(RGeo.rad(m)) * (1.914602 - jc * (0.004817 + 0.000014 * jc)) + sin(RGeo.rad(2 * m)) * (0.019993 - 0.000101 * jc) +
            sin(RGeo.rad(3 * m)) * 0.000289
        val trueLong = l0 + c
        val omega = 125.04 - 1934.136 * jc
        val appLong = trueLong - 0.00569 - 0.00478 * sin(RGeo.rad(omega))
        val meanObliq = 23 + (26 + (21.448 - jc * (46.815 + jc * (0.00059 - jc * 0.001813))) / 60) / 60
        val obliq = meanObliq + 0.00256 * cos(RGeo.rad(omega))
        val decl = RGeo.deg(asin(sin(RGeo.rad(obliq)) * sin(RGeo.rad(appLong))))
        val y = tan(RGeo.rad(obliq / 2)).pow(2)
        val eqTime = 4 * RGeo.deg(
            y * sin(2 * RGeo.rad(l0)) - 2 * e * sin(RGeo.rad(m)) + 4 * e * y * sin(RGeo.rad(m)) * cos(2 * RGeo.rad(l0)) -
                0.5 * y * y * sin(4 * RGeo.rad(l0)) - 1.25 * e * e * sin(2 * RGeo.rad(m)),
        )
        val minutesUtc = ((epochMs % 86_400_000L + 86_400_000L) % 86_400_000L) / 60_000.0
        val tst = ((minutesUtc + eqTime + 4 * lon) % 1440 + 1440) % 1440
        val ha = if (tst / 4 < 0) tst / 4 + 180 else tst / 4 - 180
        val cosZen = (sin(RGeo.rad(lat)) * sin(RGeo.rad(decl)) + cos(RGeo.rad(lat)) * cos(RGeo.rad(decl)) * cos(RGeo.rad(ha))).coerceIn(-1.0, 1.0)
        val zen = RGeo.deg(acos(cosZen))
        val elev = 90 - zen
        val te = tan(RGeo.rad(elev))
        val refr = when {
            elev > 85 -> 0.0
            elev > 5 -> 58.1 / te - 0.07 / te.pow(3) + 0.000086 / te.pow(5)
            elev > -0.575 -> 1735 + elev * (-518.2 + elev * (103.4 + elev * (-12.79 + elev * 0.711)))
            else -> -20.772 / te
        } / 3600.0
        val azDen = cos(RGeo.rad(lat)) * sin(RGeo.rad(zen))
        val az = if (abs(azDen) < 1e-9) 180.0 else {
            val a = RGeo.deg(acos(((sin(RGeo.rad(lat)) * cos(RGeo.rad(zen)) - sin(RGeo.rad(decl))) / azDen).coerceIn(-1.0, 1.0)))
            if (ha > 0) (a + 180) % 360 else (540 - a) % 360
        }
        return Pos(az, elev + refr)
    }

    /** Sunrise and sunset (epoch ms) of the day that starts at [dayStartMs] (local midnight), by the −0.833° crossing; null at polar day / night. */
    fun riseSet(dayStartMs: Long, lat: Double, lon: Double): Pair<Long, Long>? {
        val noon = (0 until 24 * 4).map { dayStartMs + it * 15 * 60_000L }.maxByOrNull { at(it, lat, lon).elevation } ?: return null
        fun up(t: Long) = at(t, lat, lon).elevation > -0.833
        if (!up(noon)) return null
        fun cross(lo0: Long, hi0: Long, rising: Boolean): Long? {
            var lo = lo0; var hi = hi0
            if (up(lo) == up(hi)) return null
            repeat(30) {
                val mid = (lo + hi) / 2
                if (up(mid) == rising) hi = mid else lo = mid
            }
            return (lo + hi) / 2
        }
        val rise = cross(noon - 14 * 3600_000L, noon, true) ?: return null
        val set = cross(noon, noon + 14 * 3600_000L, false) ?: return null
        return rise to set
    }

    /** Dark (before sunrise or after sunset) at [epochMs]: the sun at or below −0.833°. */
    fun dark(epochMs: Long, lat: Double, lon: Double): Boolean = at(epochMs, lat, lon).elevation <= -0.833

}

/**
 * Every request the route finder sends, built here so the tests can check that nothing more precise than 3 decimals (or a bounding box)
 * leaves the phone. No keys in here: they go in headers / bodies added by the caller.
 */
object RouteReq {
    const val OVERPASS = "https://overpass-api.de/api/interpreter"
    const val OVERPASS_FALLBACK = "https://overpass.private.coffee/api/interpreter"
    const val OVERPASS_FALLBACK2 = "https://overpass.kumi.systems/api/interpreter"
    /** Tried in order; each gets a short client timeout and the whole fetch has a deadline ([RouteApis.overpass]). */
    val OVERPASS_SERVERS = listOf(OVERPASS, OVERPASS_FALLBACK, OVERPASS_FALLBACK2)
    /** Server-side limit for every query, seconds: small areas answer in a few seconds; a busy server gives up instead of queueing. */
    const val OVERPASS_TIMEOUT_S = 25
    /** openrouteservice.org moved here; the old address (api.openrouteservice.org) was switched off in 2026 and answers 410. */
    const val ORS = "https://api.heigit.org/openrouteservice/v2/directions/"
    const val STRAVA_API = "https://www.strava.com/api/v3/"
    const val STRAVA_TOKEN = "https://www.strava.com/oauth/token"
    /** A generic name for the app; no personal data. */
    const val USER_AGENT = "TrainingToday-Android/1.0 (route finder; OpenStreetMap data via Overpass)"

    /**
     * The area around a stay: every street in [inner] (the walk graph near you), and in [outer] (at most 8 km) the paths (no sidewalks), main roads,
     * water, parks, woods, trees in [inner], drinking water, toilets, crossings and signals, and spot heights.
     */
    fun overpassArea(inner: RGeo.BBox, outer: RGeo.BBox): String {
        val i = inner.overpass(); val o = outer.overpass()
        return "[out:json][timeout:$OVERPASS_TIMEOUT_S];(" +
            "way[\"highway\"]($i);" +
            "way[\"highway\"~\"^(path|footway|cycleway|track|pedestrian|bridleway|steps|living_street|motorway|motorway_link|trunk|trunk_link|primary|primary_link|secondary|secondary_link|tertiary|tertiary_link|unclassified)$\"][\"footway\"!=\"sidewalk\"]($o);" +
            "way[\"waterway\"~\"^(river|stream|canal)$\"]($o);" +
            "way[\"natural\"~\"^(water|wood|tree_row)$\"]($o);" +
            "relation[\"natural\"~\"^(water|wood)$\"]($o);" +
            "way[\"landuse\"=\"forest\"]($o);relation[\"landuse\"=\"forest\"]($o);" +
            "way[\"leisure\"~\"^(park|nature_reserve|garden)$\"]($o);relation[\"leisure\"~\"^(park|nature_reserve)$\"]($o);" +
            "node[\"natural\"=\"tree\"]($i);" +
            "node[\"amenity\"~\"^(drinking_water|toilets)$\"]($o);" +
            "node[\"highway\"~\"^(traffic_signals|crossing)$\"]($i);node[\"highway\"=\"traffic_signals\"]($o);node[\"crossing\"=\"traffic_signals\"]($o);" +
            "node[\"ele\"]($o);" +
            ");out body geom qt;"
    }

    /** Buildings (height, levels) and trees in tight boxes around the top routes only. */
    fun overpassBuildings(boxes: List<RGeo.BBox>): String = "[out:json][timeout:$OVERPASS_TIMEOUT_S];(" +
        boxes.joinToString("") { b -> val s = b.overpass(); "way[\"building\"]($s);node[\"natural\"=\"tree\"]($s);way[\"natural\"=\"tree_row\"]($s);" } +
        ");out body geom qt;"

    /** OpenRouteService directions body: [from] and [to] rounded to 3 decimals; on foot with the green and quiet weightings. */
    fun orsBody(from: LL, to: LL, foot: Boolean): String {
        val c = "[[${RGeo.fmt3(from.lon)},${RGeo.fmt3(from.lat)}],[${RGeo.fmt3(to.lon)},${RGeo.fmt3(to.lat)}]]"
        return if (foot) "{\"coordinates\":$c,\"options\":{\"profile_params\":{\"weightings\":{\"green\":1,\"quiet\":1}}}}" else "{\"coordinates\":$c}"
    }

    fun orsUrl(foot: Boolean) = ORS + (if (foot) "foot-walking" else "driving-car") + "/geojson"

    fun stravaExplore(b: RGeo.BBox) = STRAVA_API + "segments/explore?bounds=" + b.strava() + "&activity_type=running"

    fun stravaSegment(id: Long) = STRAVA_API + "segments/" + id
}
