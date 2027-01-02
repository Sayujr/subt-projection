package dev.subt.trainingwidget

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Where to run, on the phone: your stay per trip stop (exact, never sent anywhere), the getting-there limits (defaults and per day),
 * the ranking orders, the cached map data (14 days), and the short summary the Focus view and the travel widgets read.
 * Nothing here is ever logged.
 */
object RouteStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("routes", Context.MODE_PRIVATE)
    const val CACHE_DAYS = 14L

    // ---------------------------------------------------------------- stays

    data class Stay(val ll: LL, val label: String)

    fun stopKey(s: Travel.Stop): String = "${s.from}|${s.city.trim().lowercase()}"

    fun stay(ctx: Context, key: String): Stay? = runCatching {
        val o = JSONObject(sp(ctx).getString("stay_$key", null) ?: return null)
        Stay(LL(o.getDouble("la"), o.getDouble("lo")), o.optString("l", "Your stay"))
    }.getOrNull()

    fun saveStay(ctx: Context, key: String, ll: LL, label: String) {
        sp(ctx).edit().putString("stay_$key", JSONObject().put("la", ll.lat).put("lo", ll.lon).put("l", label.take(60)).toString())
            .remove("centre_$key").apply()
    }

    fun clearStay(ctx: Context, key: String) = sp(ctx).edit().remove("stay_$key").apply()

    /** "Use city centre" for a stop: its own stay goes, and an earlier stay in the same city isn't reused for it (until you set one). */
    fun useCentre(ctx: Context, key: String) = sp(ctx).edit().remove("stay_$key").putBoolean("centre_$key", true).apply()

    fun isCentre(ctx: Context, key: String): Boolean = sp(ctx).getBoolean("centre_$key", false)

    /** The stop keys that hold a stay or a "Use city centre" choice. */
    fun stayKeys(ctx: Context): Set<String> = sp(ctx).all.keys.mapNotNull { k ->
        when { k.startsWith("stay_") -> k.removePrefix("stay_"); k.startsWith("centre_") -> k.removePrefix("centre_"); else -> null }
    }.toSet()

    /** A stop's stay, city-centre choice and saved pick move to its new key (the itinerary was re-read and its dates shifted). */
    fun moveStop(ctx: Context, from: String, to: String) {
        if (from == to) return
        val p = sp(ctx); val e = p.edit()
        p.getString("stay_$from", null)?.let { e.putString("stay_$to", it) }
        if (p.getBoolean("centre_$from", false)) e.putBoolean("centre_$to", true)
        p.getString("saved_$from", null)?.let { e.putString("saved_$to", it) }
        e.remove("stay_$from").remove("centre_$from").remove("saved_$from").apply()
    }

    /** A stop that is no longer in the trip: its stay and city-centre choice are deleted from the phone. */
    fun dropStop(ctx: Context, key: String) = sp(ctx).edit().remove("stay_$key").remove("centre_$key").apply()

    // ---------------------------------------------------------------- limits

    enum class Lim(val key: String, val label: String) { RUN("runmi", "Run there"), WALK("walk", "Walk"), DRIVE("drive", "Drive") }

    val CHOICES = listOf(5, 10, 15, 20, 25, 30, 40)
    /** Run there: tenths of a mile. */
    val RUN_CHOICES = listOf(5, 10, 15, 20, 30)

    /** What is offered for [l]: running there 0.5 to 3 mi (in tenths), walking 5 / 10 / 15 / 20 min, driving up to 40 min. */
    fun choices(l: Lim): List<Int> = when (l) { Lim.RUN -> RUN_CHOICES; Lim.WALK -> RouteFinder.Limits.WALK_CHOICES; Lim.DRIVE -> CHOICES }

    /** "≤ 2 mi (3.2 km)", "≤ 10 min". */
    fun limitWord(l: Lim, v: Int): String = if (l == Lim.RUN) "≤ " + (if (v % 10 == 0) "${v / 10}" else "${v / 10}.${v % 10}") + " mi (${Fmt.km(v / 10.0 * Fmt.KM_PER_MI)} km)" else "≤ $v min"

    /** Defaults: run there ≤ 2 mi, walk ≤ 10 min; drive off until you switch it on. */
    private fun defOf(l: Lim) = when (l) { Lim.RUN -> 20; Lim.WALK -> 10; Lim.DRIVE -> 0 }

    /** The default for [l] (minutes; running there: tenths of a mile), or null when off. */
    fun defaultLimit(ctx: Context, l: Lim): Int? { migrate(ctx); return sp(ctx).getInt("lim_${l.key}", defOf(l)).takeIf { it > 0 } }

    /**
     * Once: the old defaults (run in 15, drive 15, as stored by Settings when untouched) become the new ones (off), and a default walk
     * outside 5–20 min snaps to the nearest offered. A choice made for one day ("limd_…") is never changed.
     */
    @Synchronized private fun migrate(ctx: Context) {
        val p = sp(ctx)
        if (p.getBoolean("lim_v2", false)) return
        val e = p.edit()
        for (k in listOf("lim_run", "lim_drive")) if (p.contains(k) && p.getInt(k, 0) == 15) e.remove(k)
        if (p.contains("lim_walk")) {
            val w = p.getInt("lim_walk", 10)
            if (w > 0 && w !in RouteFinder.Limits.WALK_CHOICES) e.putInt("lim_walk", RouteFinder.Limits.WALK_CHOICES.minBy { kotlin.math.abs(it - w) })
        }
        e.putBoolean("lim_v2", true).apply()
    }

    fun setDefaultLimit(ctx: Context, l: Lim, min: Int?) = sp(ctx).edit().putInt("lim_${l.key}", min ?: 0).apply()

    /** The limits for [date]: that day's own choice where you made one, the defaults otherwise. */
    fun limits(ctx: Context, date: LocalDate): RouteFinder.Limits {
        val o = runCatching { JSONObject(sp(ctx).getString("limd_$date", "{}")) }.getOrDefault(JSONObject())
        fun v(l: Lim): Int? = if (o.has(l.key)) o.optInt(l.key).takeIf { it > 0 } else defaultLimit(ctx, l)
        return RouteFinder.Limits(v(Lim.RUN)?.let { it * 160.9344 }, v(Lim.WALK), v(Lim.DRIVE))
    }

    fun setDayLimit(ctx: Context, date: LocalDate, l: Lim, min: Int?) {
        val o = runCatching { JSONObject(sp(ctx).getString("limd_$date", "{}")) }.getOrDefault(JSONObject())
        o.put(l.key, min ?: 0)
        sp(ctx).edit().putString("limd_$date", o.toString()).apply()
    }

    // ---------------------------------------------------------------- ranking orders

    fun order(ctx: Context, night: Boolean): List<RouteFinder.Crit> {
        val def = if (night) RouteFinder.Crit.NIGHT else RouteFinder.Crit.DAY
        val raw = sp(ctx).getString(if (night) "ord_night" else "ord_day", null) ?: return def
        val l = raw.split(',').mapNotNull { n -> RouteFinder.Crit.entries.firstOrNull { it.name == n } }
        return if (l.toSet() == def.toSet()) l else def
    }

    fun setOrder(ctx: Context, night: Boolean, l: List<RouteFinder.Crit>) =
        sp(ctx).edit().putString(if (night) "ord_night" else "ord_day", l.joinToString(",") { it.name }).apply()

    // ---------------------------------------------------------------- saved for the trip

    fun savedPick(ctx: Context, key: String): String? = sp(ctx).getString("saved_$key", null)
    fun savePick(ctx: Context, key: String, name: String?) = sp(ctx).edit().apply { if (name == null) remove("saved_$key") else putString("saved_$key", name) }.apply()

    // ---------------------------------------------------------------- the easy pace fallback (read-only intervals.icu history)

    fun paceFallback(ctx: Context): Pair<Double, Long>? {
        val s = sp(ctx).getFloat("pace_fb", 0f).toDouble().takeIf { it > 0 } ?: return null
        return s to sp(ctx).getLong("pace_fb_at", 0L)
    }

    fun paceCheckedAt(ctx: Context): Long = sp(ctx).getLong("pace_fb_at", 0L)

    fun setPaceFallback(ctx: Context, speed: Double?) =
        sp(ctx).edit().putFloat("pace_fb", (speed ?: 0.0).toFloat()).putLong("pace_fb_at", System.currentTimeMillis()).apply()

    // ---------------------------------------------------------------- summary for Today and the widgets

    /** One pick, as Today and the widgets show it. */
    data class Brief(val name: String, val access: String, val shadePct: Int?, val tags: String, val lat: Double, val lon: Double, val zoom: Int,
                     val byHour: List<Int>, val night: Boolean, val kindWord: String,
                     /** For the mini-map on the travel Focus home (kept on this phone): the trail, the way there (walk / run in), one way along. */
                     val trail: List<Pair<Double, Double>> = emptyList(), val way: List<Pair<Double, Double>> = emptyList(), val outM: Double? = null,
                     /** Times out and back or laps, and how much of the run is on the path (%; null when not known). */
                     val reps: Int = 1, val nicePct: Int? = null)

    /** At most [max] points, evenly picked (first and last kept), rounded to 5 decimals. */
    fun thin(pts: List<Pair<Double, Double>>, max: Int = 40): List<Pair<Double, Double>> {
        val r = { v: Double -> Math.round(v * 1e5) / 1e5 }
        val n = pts.size
        val pick = if (n <= max) pts else (0 until max).map { pts[(it.toLong() * (n - 1) / (max - 1)).toInt()] }
        return pick.map { r(it.first) to r(it.second) }
    }

    private fun ptsJson(p: List<Pair<Double, Double>>) = JSONArray().apply { p.forEach { put(it.first); put(it.second) } }
    private fun ptsOf(a: JSONArray?): List<Pair<Double, Double>> = if (a == null) emptyList() else (0 until a.length() / 2).map { a.getDouble(2 * it) to a.getDouble(2 * it + 1) }

    data class Summary(val key: String, val date: LocalDate, val at: Long, val window: String?, val startMin: Int, val night: Boolean,
                       val picks: List<Brief>, val tip: String?, val nightLine: String?,
                       /** Where they start ([RouteInputs.startWord]); null = not known, never checked. */
                       val start: String? = null)

    private const val SUM_V = 5

    fun saveSummary(ctx: Context, s: Summary) {
        val o = JSONObject().put("k", s.key).put("d", s.date.toString()).put("at", s.at).putOpt("w", s.window).put("sm", s.startMin)
            .put("v", SUM_V).put("av", SafeAreas.key(ctx)).put("n", s.night).putOpt("tip", s.tip).putOpt("nl", s.nightLine).putOpt("st", s.start)
            .put("p", JSONArray().apply {
                s.picks.forEach { b ->
                    put(JSONObject().put("n", b.name).put("a", b.access).putOpt("s", b.shadePct).put("t", b.tags).put("la", b.lat).put("lo", b.lon)
                        .put("z", b.zoom).put("h", JSONArray(b.byHour)).put("ni", b.night).put("kw", b.kindWord)
                        .apply { if (b.trail.isNotEmpty()) put("tr", ptsJson(b.trail)); if (b.way.isNotEmpty()) put("wy", ptsJson(b.way)); b.outM?.let { put("om", it) }; put("rp", b.reps); b.nicePct?.let { put("np", it) } })
                }
            })
        sp(ctx).edit().putString("sum_${s.key}", o.toString()).apply()
        runCatching { PlanWidgets.renderAll(ctx) }
    }

    fun summary(ctx: Context, key: String): Summary? = runCatching {
        val o = JSONObject(sp(ctx).getString("sum_$key", null) ?: return null)
        if (o.optInt("v") < SUM_V || o.optInt("av") != SafeAreas.key(ctx)) return null   // worked out before the safety rules, or for other areas to avoid: again
        // your stay was found, changed or taken away since: again from there
        val st = o.optString("st").ifBlank { null }
        if (st != null) RouteInputs.startNow(ctx, key, LocalDate.parse(o.getString("d")))?.let { if (it != st) return null }
        val a = o.getJSONArray("p")
        Summary(o.getString("k"), LocalDate.parse(o.getString("d")), o.getLong("at"), o.optString("w").ifBlank { null }, o.optInt("sm"), o.optBoolean("n"),
            (0 until a.length()).map { i ->
                val b = a.getJSONObject(i)
                val h = b.optJSONArray("h")
                Brief(b.getString("n"), b.optString("a"), if (b.has("s")) b.getInt("s") else null, b.optString("t"), b.getDouble("la"), b.getDouble("lo"),
                    b.optInt("z", 15), if (h == null) emptyList() else (0 until h.length()).map { h.getInt(it) }, b.optBoolean("ni"), b.optString("kw"),
                    ptsOf(b.optJSONArray("tr")), ptsOf(b.optJSONArray("wy")), if (b.has("om")) b.getDouble("om") else null, b.optInt("rp", 1), if (b.has("np")) b.getInt("np") else null)
            }, o.optString("tip").ifBlank { null }, o.optString("nl").ifBlank { null }, st)
    }.getOrNull()

    /** The summary for the stop you're at on [date] (null when not travelling or nothing worked out yet). */
    fun summaryFor(ctx: Context, date: LocalDate = LocalDate.now()): Summary? {
        val s = runCatching { TravelStore.uiStop(ctx, date) }.getOrNull() ?: return null   // display: the preview's stop while previewing
        return summary(ctx, stopKey(s))
    }

    private val lastAuto = HashMap<String, Long>()

    /** True at most every [everyMs] per key: background work started from a screen draw. */
    /** Lets everything whose key starts with [prefix] run again now: what it read was dropped. */
    @Synchronized fun dueAgain(prefix: String) { lastAuto.keys.filter { it.startsWith(prefix) }.forEach { lastAuto.remove(it) } }

    @Synchronized fun due(key: String, everyMs: Long): Boolean {
        val now = System.currentTimeMillis()
        val l = lastAuto[key] ?: 0L
        if (now - l < everyMs) return false
        lastAuto[key] = now
        return true
    }

    // ---------------------------------------------------------------- the on-device cache (14 days)

    private fun dir(ctx: Context) = File(ctx.filesDir, "routes").apply { mkdirs() }

    private fun name(key: String): String = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    fun cacheGet(ctx: Context, key: String, maxAgeMs: Long = CACHE_DAYS * 86_400_000L): String? {
        val f = File(dir(ctx), name(key))
        if (!f.isFile || System.currentTimeMillis() - f.lastModified() > maxAgeMs) return null
        return runCatching { f.readText() }.getOrNull()
    }

    fun cacheDrop(ctx: Context, key: String) { runCatching { File(dir(ctx), name(key)).delete() } }

    fun cacheAge(ctx: Context, key: String): Long? = File(dir(ctx), name(key)).takeIf { it.isFile }?.let { System.currentTimeMillis() - it.lastModified() }

    fun cachePut(ctx: Context, key: String, text: String) {
        runCatching {
            val d = dir(ctx)
            val tmp = File(d, name(key) + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(File(d, name(key)))
            // drop what is older than 14 days
            d.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > CACHE_DAYS * 86_400_000L }?.forEach { it.delete() }
        }
    }

    fun clearCache(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }
}

/**
 * Keys for the route sources (Strava client ID / secret / tokens, OpenRouteService), each encrypted with an Android Keystore AES-GCM key
 * like the Rainbow key, kept out of backups and logs. A phone without a working Keystore stores nothing.
 */
object RouteKeys {
    private const val ALIAS = "routes_keys"
    private const val PROVIDER = "AndroidKeyStore"
    const val STRAVA_ID = "strava_id"
    const val STRAVA_SECRET = "strava_secret"
    const val STRAVA_ACCESS = "strava_access"
    const val STRAVA_REFRESH = "strava_refresh"
    const val ORS = "ors"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("routes_keys", Context.MODE_PRIVATE)

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return gen.generateKey()
    }

    /** Keys and ids as pasted: letters, digits and the - _ = . characters of tokens; spaces, line breaks and invisible characters go. */
    fun clean(raw: String): String = raw.filter { (it.isLetterOrDigit() || it in "-_=.") && it.code < 128 }

    fun save(ctx: Context, name: String, plain: String): Boolean = runCatching {
        val v = clean(plain)
        if (v.isEmpty()) { remove(ctx, name); return@runCatching true }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret())
        val enc = c.doFinal(v.toByteArray(Charsets.UTF_8))
        sp(ctx).edit().putString("${name}_e", Base64.encodeToString(enc, Base64.NO_WRAP)).putString("${name}_i", Base64.encodeToString(c.iv, Base64.NO_WRAP)).apply()
        true
    }.getOrDefault(false)

    fun has(ctx: Context, name: String) = sp(ctx).contains("${name}_e")

    fun load(ctx: Context, name: String): String? = runCatching {
        val enc = Base64.decode(sp(ctx).getString("${name}_e", null) ?: return@runCatching null, Base64.NO_WRAP)
        val iv = Base64.decode(sp(ctx).getString("${name}_i", null) ?: return@runCatching null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
        clean(String(c.doFinal(enc), Charsets.UTF_8)).takeIf { it.isNotBlank() }
    }.getOrNull()

    fun remove(ctx: Context, name: String) = sp(ctx).edit().remove("${name}_e").remove("${name}_i").apply()

    /** "••••abcd". */
    fun masked(ctx: Context, name: String): String? = if (!has(ctx, name)) null else "••••" + (load(ctx, name)?.takeLast(4) ?: "")

    fun putLong(ctx: Context, k: String, v: Long) = sp(ctx).edit().putLong(k, v).apply()
    fun getLong(ctx: Context, k: String) = sp(ctx).getLong(k, 0L)
    fun putStr(ctx: Context, k: String, v: String?) = sp(ctx).edit().apply { if (v == null) remove(k) else putString(k, v) }.apply()
    fun getStr(ctx: Context, k: String): String? = sp(ctx).getString(k, null)

    /** Every saved route key, for the debug log's redaction. */
    fun all(ctx: Context): List<String> = listOf(STRAVA_SECRET, STRAVA_ACCESS, STRAVA_REFRESH, ORS).mapNotNull { load(ctx, it) }
}

/**
 * Your easy pace for turn distances: the easy runs of the last six weeks that the app already has from intervals.icu (distance ÷ time),
 * else the easy rate from your own intervals.icu run history (the mileage-build estimate, read-only, cached a week). Never a guess:
 * without either the pace is unknown and no distance is shown.
 */
object RoutePace {
    fun fromRuns(runs: List<RunMetric>, today: LocalDate): Double? {
        val since = today.minusDays(42).toString()
        val easy = runs.filter {
            it.date >= since && (it.distanceM ?: 0.0) > 0 && it.seconds >= 600 &&
                MileageBuild.classify(it.name, it.seconds / 60) == MileageBuild.Seg.EASY
        }
        if (easy.size < 2) return null
        val v = easy.sumOf { it.distanceM ?: 0.0 } / easy.sumOf { it.seconds }.toDouble()
        return v.takeIf { it in 1.5..6.0 }
    }

    /** (speed m/s, where it came from), or null. */
    fun speed(ctx: Context): Pair<Double, String>? {
        val snap = Prefs.snapshot(ctx)
        snap?.let { s -> fromRuns(s.runs, LocalDate.now())?.let { return it to "your easy runs, last 6 weeks" } }
        RouteStore.paceFallback(ctx)?.let { return it.first to "your easy runs, last 6 months" }
        return null
    }

    /** Blocking, read-only: the easy rate from the last six months on intervals.icu, when the recent runs gave none. */
    fun fetchFallback(ctx: Context) {
        if (System.currentTimeMillis() - RouteStore.paceCheckedAt(ctx) < 7 * 86_400_000L) return
        val snap = Prefs.snapshot(ctx)
        if (snap != null && fromRuns(snap.runs, LocalDate.now()) != null) return
        val creds = Prefs.credentials(ctx) ?: return
        val today = LocalDate.now()
        val hist = IcuApi(creds).fetchBuildHistory(today.minusDays(183), today)
        val est = MileageBuild.estimate(hist)
        RouteStore.setPaceFallback(ctx, if ((est.counts["easy"] ?: 0) > 0) est.easy.speed else null)
    }
}
