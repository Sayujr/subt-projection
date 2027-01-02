package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/** One free photo taken near a route. [alongM]: where on the way out it belongs; [offM]: how far from the route it was taken. */
data class RoutePhoto(
    val id: String, val thumb: String, val full: String, val at: LL, val alongM: Double, val offM: Double,
    val caption: String, val taken: String?, val by: String, val license: String, val on: LL = at,
) {
    fun toJson(): JSONObject = JSONObject().put("i", id).put("t", thumb).put("f", full).put("la", at.lat).put("lo", at.lon).put("d", alongM).put("o", offM)
        .put("c", caption).putOpt("w", taken).put("b", by).put("l", license).put("oa", on.lat).put("oo", on.lon)

    companion object {
        fun fromJson(o: JSONObject) = RoutePhoto(o.getString("i"), o.getString("t"), o.getString("f"), LL(o.getDouble("la"), o.getDouble("lo")), o.getDouble("d"),
            o.getDouble("o"), o.getString("c"), o.optString("w").ifBlank { null }, o.optString("b"), o.optString("l"), LL(o.getDouble("oa"), o.getDouble("oo")))
    }
}

/** Which photos to ask Wikimedia Commons for and which to show. Only area centres rounded to 2 decimals (about 1 km) are ever asked for. */
object PhotoRules {
    const val MAX_AREAS = 10
    const val MAX_OFF_M = 150.0
    const val MAX_PHOTOS = 8
    const val NEAR_M = 1000.0
    private const val RADIUS_M = 1100

    /** The rough areas a route passes, in order. */
    fun areas(route: List<LL>): List<Pair<String, String>> =
        RouteProfile.resample(route, 300.0).map { (p, _) -> String.format(Locale.US, "%.2f", p.lat) to String.format(Locale.US, "%.2f", p.lon) }.distinct().take(MAX_AREAS)

    fun url(area: Pair<String, String>): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=geosearch&ggsprimary=all&ggsnamespace=6" +
            "&ggsradius=$RADIUS_M&ggslimit=50&ggscoord=${e(area.first + "|" + area.second)}&prop=${e("coordinates|imageinfo")}&colimit=50" +
            "&iiprop=${e("url|mime|size|extmetadata")}&iiurlwidth=500&iiextmetadatafilter=${e("ImageDescription|Artist|LicenseShortName|DateTimeOriginal")}"
    }

    class Raw(val id: String, val thumb: String, val full: String, val at: LL, val w: Int, val h: Int, val caption: String, val taken: String?, val by: String, val license: String)

    /** HTML to plain words on one line. */
    fun plain(html: String): String = html.replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#039;", "'").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()

    private fun short(s: String, n: Int) = if (s.length <= n) s else s.take(n).substringBeforeLast(' ').trimEnd(',', '.', ';', ' ') + "…"

    /** "2019-06-12 10:11:12" → "June 2019"; just a year when that is all there is. */
    fun taken(s: String): String? {
        val t = plain(s)
        Regex("\\b((?:19|20)\\d{2})[-:](\\d{2})\\b").find(t)?.let { m ->
            val mo = m.groupValues[2].toInt()
            if (mo in 1..12) return java.time.Month.of(mo).getDisplayName(java.time.format.TextStyle.FULL, Locale.US) + " " + m.groupValues[1]
        }
        return Regex("\\b(19|20)\\d{2}\\b").find(t)?.value
    }

    private val NOT_A_VIEW = Regex("\\b(map|diagram|logo|scan|seal|plan|chart|document|portrait|menu|coat of arms|interior)\\b", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Raw> {
        val pages = JSONObject(body).optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
        return (0 until pages.length()).mapNotNull { i ->
            runCatching {
                val p = pages.getJSONObject(i)
                val c = p.getJSONArray("coordinates").getJSONObject(0)
                val ii = p.getJSONArray("imageinfo").getJSONObject(0)
                if (ii.optString("mime") != "image/jpeg") return@runCatching null
                val title = p.getString("title").removePrefix("File:")
                val meta = ii.optJSONObject("extmetadata")
                fun m(k: String) = meta?.optJSONObject(k)?.optString("value").orEmpty()
                val thumb = ii.getString("thumburl")
                val w = ii.getInt("width")
                val full = if (w > 1280 && "/500px-" in thumb) thumb.replace("/500px-", "/1280px-") else ii.getString("url")
                val name = title.substringBeforeLast('.').replace('_', ' ')
                if (NOT_A_VIEW.containsMatchIn(name)) return@runCatching null
                Raw(title, thumb, full, LL(c.getDouble("lat"), c.getDouble("lon")), w, ii.getInt("height"), short(plain(m("ImageDescription")).ifBlank { name }, 80),
                    taken(m("DateTimeOriginal")), short(plain(m("Artist")).ifBlank { "unknown" }, 40), plain(m("LicenseShortName")).ifBlank { "see Wikimedia" })
            }.getOrNull()
        }
    }

    /** The photos nearest to one place ([alongM]: how far from it), not all taken at the same spot. */
    fun near(raw: List<Raw>, at: LL, hidden: Set<String> = emptySet(), max: Int = 6): List<RoutePhoto> {
        val out = ArrayList<RoutePhoto>()
        for (r in raw.filter { it.id !in hidden && it.w >= 600 && it.h > 0 && it.w.toDouble() / it.h in 0.6..2.6 }.distinctBy { it.id }.sortedBy { RGeo.dist(at.lat, at.lon, it.at.lat, it.at.lon) }) {
            if (out.size >= max) break
            val m = RGeo.dist(at.lat, at.lon, r.at.lat, r.at.lon)
            if (m <= NEAR_M && out.none { RGeo.dist(it.at.lat, it.at.lon, r.at.lat, r.at.lon) < 60 }) out += RoutePhoto(r.id, r.thumb, r.full, r.at, m, 0.0, r.caption, r.taken, r.by, r.license, r.at)
        }
        return out
    }

    /**
     * The photos to show: taken within [MAX_OFF_M] of the way out ([route]), the nearest one to the start first, then spread along the route;
     * in the order you'd pass them.
     */
    fun pick(raw: List<Raw>, route: List<LL>, hidden: Set<String> = emptySet(), max: Int = MAX_PHOTOS): List<RoutePhoto> {
        val line = RouteProfile.resample(route, 25.0)
        if (line.size < 2) return emptyList()
        val total = line.last().second
        val near = raw.filter { it.id !in hidden && it.w >= 600 && it.h > 0 && it.w.toDouble() / it.h in 0.6..2.6 }.distinctBy { it.id }.mapNotNull { r ->
            val (p, d) = line.minBy { (q, _) -> RGeo.dist(q.lat, q.lon, r.at.lat, r.at.lon) }
            val off = RGeo.dist(p.lat, p.lon, r.at.lat, r.at.lon)
            if (off > MAX_OFF_M) null else RoutePhoto(r.id, r.thumb, r.full, r.at, d, off, r.caption, r.taken, r.by, r.license, p) to (r.w >= r.h)
        }
        // close to the route is better, and a wide picture shows more of it
        fun score(p: Pair<RoutePhoto, Boolean>) = p.first.offM + if (p.second) 0.0 else 60.0
        val out = ArrayList<RoutePhoto>()
        near.filter { it.first.alongM <= 300 }.minByOrNull { score(it) + it.first.alongM / 2 }?.let { out += it.first }
        val gap = max(120.0, total / (max + 1))
        for (c in near.sortedBy { score(it) }) {
            if (out.size >= max) break
            if (out.none { abs(it.alongM - c.first.alongM) < gap }) out += c.first
        }
        return out.sortedBy { it.alongM }
    }

    /** "0.0 mi (0.0 km) · start", "2.4 mi (3.9 km) · top". [topM]: where the highest point is, when known. */
    fun where(p: RoutePhoto, topM: Double?): String =
        RouteProfile.mi(p.alongM) + if (p.alongM < 160) " · start" else if (topM != null && abs(topM - p.alongM) < 200) " · top" else ""

    /** The full-screen page's lines under the photo. */
    fun distanceLine(p: RoutePhoto): String {
        val off = if (p.offM < 15) "Taken on the route" else String.format(Locale.US, "Taken about %d ft (%d m) from the route", Math.round(p.offM / RGeo.M_PER_FT / 10) * 10, Math.round(p.offM / 5) * 5)
        return off + (p.taken?.let { ", in $it" } ?: "")
    }

    fun creditLine(p: RoutePhoto) = "Photo: ${p.by} · ${p.license} · Wikimedia Commons"
}

/** Fetches and keeps route photos on the phone: the lists for 14 days, the pictures in the cache folder ([MAX_MB]). Never throws to the screen. */
object RoutePhotos {
    private const val UA = "TrainingToday-Android/1.0 (free photos near a running route)"
    private const val MAX_MB = 40L
    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var pausedUntil = 0L
    private val mem = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(k: String, b: Bitmap) = b.byteCount }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("routemap", Context.MODE_PRIVATE)
    fun hidden(ctx: Context): Set<String> = sp(ctx).getStringSet("photos_hidden", null)?.toSet().orEmpty()
    fun hide(ctx: Context, id: String) = sp(ctx).edit().putStringSet("photos_hidden", hidden(ctx) + id).apply()
    fun unhide(ctx: Context, id: String) = sp(ctx).edit().putStringSet("photos_hidden", hidden(ctx) - id).apply()

    private fun bytes(url: String): ByteArray {
        val conn = Net.open(URL(url))
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", UA)
            val code = conn.responseCode
            // not DebugLog.net: the address would say which area you look at
            DebugLog.log(null, DebugLog.NET, "route photos: ${conn.url.host} answered $code")
            if (code == 429 || code == 403) pausedUntil = System.currentTimeMillis() + 3600_000L
            if (code != 200) throw java.io.IOException("photos answered $code")
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }

    private fun key(a: Pair<String, String>) = "photos|${a.first}|${a.second}"

    /** The photos along [route] (the way out). Blocking. Offline or refused: what is kept on the phone, and no new try for a while. */
    fun find(ctx: Context, route: List<LL>): List<RoutePhoto> = if (route.size < 2) emptyList() else PhotoRules.pick(raw(ctx, route), route, hidden(ctx))

    private fun raw(ctx: Context, route: List<LL>): List<PhotoRules.Raw> {
        val raw = ArrayList<PhotoRules.Raw>()
        for (a in PhotoRules.areas(route)) {
            var body = RouteStore.cacheGet(ctx, key(a))
            if (body == null && System.currentTimeMillis() >= pausedUntil) {
                body = runCatching { String(bytes(PhotoRules.url(a)), Charsets.UTF_8) }.onFailure {
                    DebugLog.log(null, DebugLog.NET, "route photos: not loaded (${it.javaClass.simpleName})")
                    pausedUntil = max(pausedUntil, System.currentTimeMillis() + 10 * 60_000L)
                }.getOrNull()
                if (body != null && runCatching { JSONObject(body).has("batchcomplete") || JSONObject(body).has("query") }.getOrDefault(false)) RouteStore.cachePut(ctx, key(a), body)
            }
            if (body != null) raw += runCatching { PhotoRules.parse(body) }.getOrDefault(emptyList())
        }
        return raw
    }

    private fun file(ctx: Context, url: String): File {
        val n = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(ctx.cacheDir, "photos").apply { mkdirs() }, "$n.jpg")
    }

    /** One picture, at most about [maxPx] wide. Blocking; null when it can't be had. */
    fun image(ctx: Context, url: String, maxPx: Int = 1280): Bitmap? {
        mem.get(url)?.let { return it }
        return runCatching {
            val f = file(ctx, url)
            if (!f.isFile) {
                if (System.currentTimeMillis() < pausedUntil) return null
                val tmp = File(f.parentFile, f.name + ".${System.nanoTime()}.tmp")
                tmp.writeBytes(bytes(url)); tmp.renameTo(f)
                trim(f.parentFile)
            }
            f.setLastModified(System.currentTimeMillis())
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (o.outWidth / (s * 2) >= maxPx) s *= 2
            val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            if (b == null) f.delete() else mem.put(url, b)
            b
        }.getOrNull()
    }

    private fun trim(d: File?) = runCatching {
        val fs = d?.listFiles()?.sortedBy { it.lastModified() } ?: return@runCatching
        var total = fs.sumOf { it.length() }
        for (f in fs) { if (total <= MAX_MB * 1024 * 1024) break; total -= f.length(); f.delete() }
    }

    /** In the background: the photos along [route] whose pictures could be loaded (at most [max]); [done] on the screen's thread, only when there are any. */
    fun load(ctx: Context, route: List<LL>, max: Int, done: (List<Pair<RoutePhoto, Bitmap>>) -> Unit) {
        val app = ctx.applicationContext
        exec.execute {
            val r = runCatching { spread(find(app, route), max).mapNotNull { p -> image(app, p.thumb)?.let { p to it } } }
                .onFailure { DebugLog.error("route photos", it) }.getOrNull().orEmpty()
            if (r.isNotEmpty()) main.post { done(r) }
        }
    }

    /** The same round one place: the nearest photos to [at] first. The areas about 1 km round it are asked for, never the place itself. */
    fun loadNear(ctx: Context, at: LL, max: Int, done: (List<Pair<RoutePhoto, Bitmap>>) -> Unit) {
        val app = ctx.applicationContext
        exec.execute {
            val r = runCatching { PhotoRules.near(raw(app, listOf(at, LL(at.lat + 0.0005, at.lon))), at, hidden(app), max).mapNotNull { p -> image(app, p.thumb)?.let { p to it } } }
                .onFailure { DebugLog.error("hike photos", it) }.getOrNull().orEmpty()
            if (r.isNotEmpty()) main.post { done(r) }
        }
    }

    fun loadImage(ctx: Context, url: String, done: (Bitmap?) -> Unit) {
        val app = ctx.applicationContext
        exec.execute { val b = image(app, url); main.post { done(b) } }
    }

    /** [n] of [l], evenly, always with the first. */
    fun <T> spread(l: List<T>, n: Int): List<T> =
        if (l.size <= n) l else if (n <= 1) l.take(n) else (0 until n).map { l[it * (l.size - 1) / (n - 1)] }

    fun toJson(l: List<RoutePhoto>): String = JSONArray().apply { l.forEach { put(it.toJson()) } }.toString()
    fun fromJson(s: String?): List<RoutePhoto> = runCatching { val a = JSONArray(s!!); (0 until a.length()).map { RoutePhoto.fromJson(a.getJSONObject(it)) } }.getOrDefault(emptyList())
}
