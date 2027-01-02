package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/** Everything the race page shows about one race, from your calendar or from the race search. Pure apart from [of] and [finish]. */
object RaceInfo {
    val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    const val EARLY_MIN = 60
    /** Longer than this one way and the drive belongs to the day before. */
    const val FAR_SEC = 3 * 3600

    /** [race] is null while it is only a search result. */
    class Src(val key: String, val name: String, val date: LocalDate, val startMin: Int?, val metres: Double?, val place: String?, val entry: String?, val link: String?,
              val listing: Pair<Long, Long>?, val found: RaceFind.Found?, val race: Race?)

    fun of(ctx: Context, r: Race): Src {
        val t = r.startLocal?.drop(11)?.take(5)?.takeIf { it.length == 5 && it != "00:00" }
        val key = RaceWeek.key(r)
        return Src(key, r.name, LocalDate.parse(r.date), t?.let { it.take(2).toInt() * 60 + it.drop(3).toInt() }, RaceCourse.raceM(r), RaceAdd.place(r.notes) ?: PlannerStore.text(ctx, "rp_$key"),
            RaceAdd.entry(r.notes), RaceAdd.link(r.notes), RaceAdd.listing(r.notes), null, r)
    }

    fun of(f: RaceFind.Found) = Src("f${f.eventId}", f.race, f.date, f.startMin, f.metres, f.where, null, f.url.ifBlank { null }, f.raceId to f.eventId, f, null)

    fun hm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
    /** "1h40", "45 min". */
    fun dur(sec: Double): String = (sec / 60).roundToInt().let { if (it >= 60) "${it / 60}h${String.format(Locale.US, "%02d", it % 60)}" else "$it min" }

    /** When to leave to be there an hour before the start, in five-minute steps; null when that is before midnight. */
    fun leave(startMin: Int, driveSec: Double): Int? = (startMin - EARLY_MIN - Math.ceil(driveSec / 60).toInt()).let { Math.floorDiv(it, 5) * 5 }.takeIf { it >= 0 }

    class Finish(val power: Double?, val subt: Double?, val best: Double?) { val any get() = listOfNotNull(power, subt, best).firstOrNull() }

    /** What you'd run today, by the same sums as the Power and SubT pages. Null for a distance they don't cover. */
    fun finish(ctx: Context, metres: Double?, name: String): Finish? {
        val d = RaceDistance.of(metres, name)
        val share = PowerModel.share(ctx, d) ?: return null
        val p = PowerModel.now(ctx)
        val power = if (p?.re != null && p.kg != null) PowerModel.time(d.metres, p.cp, share, p.re, p.kg) else null
        SubtModel.calibrate(ctx)
        val subt = SubtModel.currentPace(ctx)?.let { when (d) { RaceDistance.K5 -> SubtModel.fiveK(it); RaceDistance.HALF -> SubtModel.half(it); RaceDistance.FULL -> SubtModel.full(it); else -> null } }
        val pbs = Prefs.effectivePbs(ctx)
        return Finish(power, subt, when (d) { RaceDistance.K5 -> pbs.fiveK; RaceDistance.K10 -> pbs.tenK; RaceDistance.HALF -> pbs.half; else -> null }?.seconds)
    }

    /** The steepest uphill of about 0.1 mi: its grade, and the mile it is at. */
    fun steepest(p: RaceCourse.Profile): Pair<Double, Double>? = p.grades.indices.maxByOrNull { p.grades[it] }?.takeIf { p.grades[it] > 0.005 }?.let { p.grades[it] to p.pts[it].d / RGeo.M_PER_MI }

    // ------------------------------------------------------------------ links

    private fun e(t: String) = URLEncoder.encode(t, "UTF-8")
    private fun at(l: LL) = String.format(Locale.US, "%.3f,%.3f", l.lat, l.lon)
    fun mapsUrl(from: LL?, to: String, transit: Boolean) = "https://www.google.com/maps/dir/?api=1" + (from?.let { "&origin=" + e(at(it)) } ?: "") + "&destination=" + e(to) + "&travelmode=" + if (transit) "transit" else "driving"
    fun flightsUrl(town: String, date: LocalDate) = "https://www.google.com/travel/flights?q=" + e("Flights to $town on ${date.minusDays(1)}")
    fun hotelsUrl(place: String) = "https://www.google.com/travel/search?q=" + e("hotels near $place")
    fun bookingUrl(town: String, date: LocalDate) = "https://www.booking.com/searchresults.html?ss=" + e(town) + "&checkin=${date.minusDays(1)}&checkout=$date&group_adults=1"

    /** "Chicago, IL" from a start address; the text itself when it has no comma. */
    fun town(place: String): String = place.split(",").map { it.trim() }.filter { it.isNotEmpty() }.let { p ->
        if (p.size < 2) place.trim() else "${p[p.size - 2]}, ${p.last().replace(Regex("""\s*\d{5}(-\d{4})?$"""), "")}".trim().trimEnd(',') }

    /** What to look up, best first: the address without notes in brackets, then the town. */
    fun lookups(place: String): List<String> = listOf(place.replace(Regex("""\([^)]*\)"""), "").replace(Regex("""\s+,"""), ",").trim(), place.split(",").takeLast(2).joinToString(",").trim()).filter { it.isNotBlank() }.distinct()

    // ------------------------------------------------------------------ what was looked up

    class Drive(val m: Double, val sec: Double)
    /** [approx]: only the town was found. [weather] is the usual one, or the forecast when [forecast]. [done]: nothing more is coming. */
    class Info(val place: LL? = null, val approx: Boolean = false, val drive: Drive? = null, val weather: RaceWeather.Usual? = null, val forecast: Boolean = false, val price: RaceFind.Found? = null, val done: Boolean = false, val t: Long = System.currentTimeMillis())

    /** Where you drive from: a place you named, never your address unless you type it. */
    class Start(val label: String, val at: LL)
    fun start(ctx: Context): Start? = runCatching { JSONObject(PlannerStore.text(ctx, "startAt")!!).let { Start(it.getString("n"), LL(it.getDouble("la"), it.getDouble("lo"))) } }.getOrNull()
    fun saveStart(ctx: Context, s: Start?) = PlannerStore.saveText(ctx, "startAt", s?.let { JSONObject().put("n", it.label).put("la", it.at.lat).put("lo", it.at.lon).toString() })
}

/** The lookups behind the race page and the search. Blocking; every failure is a null, and no address is ever logged. */
object RaceNet {
    private const val DAY_MS = 24 * 3600_000L

    fun get(url: String): String {
        val c = Net.open(URL(url))
        try {
            c.connectTimeout = 12_000; c.readTimeout = 25_000
            c.setRequestProperty("User-Agent", "TrainingToday-Android/1.0"); c.setRequestProperty("Accept", "application/json")
            val code = c.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    fun search(zip: String, miles: Int, d: RaceFind.Dist, from: LocalDate, to: LocalDate): List<RaceFind.Found> = RaceFind.parse(get(RaceFind.url(zip, miles, d, from, to)), d, from, to, LocalDateTime.now())

    /** The race's prices, past steps included: read at most twice a day while you look at them, and when [RacePrice.maxAge] says so in the background. */
    fun price(ctx: Context, l: Pair<Long, Long>, maxAgeMs: Long = DAY_MS / 2): RaceFind.Found? {
        val k = "price_${l.second}"
        PlannerStore.cached(ctx, k, maxAgeMs)?.let { return RaceFind.Found.fromJson(it) }
        val f = runCatching { RaceFind.parseAll(get(RaceFind.allUrl(l.first)), l.second) }.onFailure { DebugLog.error("race price", it) }.getOrNull() ?: return null
        PlannerStore.cache(ctx, k, f.toJson())
        return f
    }

    /** Where the race is, and whether only its town was found. */
    fun place(ctx: Context, text: String): Pair<LL, Boolean>? {
        val k = "at_" + Integer.toHexString(text.lowercase().hashCode())
        PlannerStore.cached(ctx, k, 90 * DAY_MS)?.split(";")?.let { p -> runCatching { return LL(p[0].toDouble(), p[1].toDouble()) to (p[2] == "1") } }
        for ((i, q) in RaceInfo.lookups(text).withIndex()) {
            val f = (StaySearch.phone(ctx, q).firstOrNull() ?: StaySearch.osm(q).firstOrNull()) ?: continue
            PlannerStore.cache(ctx, k, "${f.lat};${f.lon};$i")
            return LL(f.lat, f.lon) to (i > 0)
        }
        return null
    }

    fun driveUrl(a: LL, b: LL) = "https://router.project-osrm.org/route/v1/driving/${RGeo.fmt3(a.lon)},${RGeo.fmt3(a.lat)};${RGeo.fmt3(b.lon)},${RGeo.fmt3(b.lat)}?overview=false"
    fun parseDrive(body: String): RaceInfo.Drive? = runCatching { JSONObject(body).getJSONArray("routes").getJSONObject(0).let { RaceInfo.Drive(it.getDouble("distance"), it.getDouble("duration")) } }.getOrNull()

    /** By OpenRouteService when you gave the app a key, else OpenStreetMap's own router. Both see the two points to about 100 m. */
    fun drive(ctx: Context, a: LL, b: LL): RaceInfo.Drive? {
        val k = "drive_" + Integer.toHexString(driveUrl(a, b).hashCode())
        PlannerStore.cached(ctx, k, 30 * DAY_MS)?.let { return parseDrive(it) }
        val d = runCatching { RouteApis.ors(ctx, a, b, foot = false) }.getOrNull()?.let { RaceInfo.Drive(it.meters, it.seconds) }
            ?: runCatching { parseDrive(get(driveUrl(a, b))) }.onFailure { DebugLog.error("race drive", it) }.getOrNull() ?: return null
        PlannerStore.cache(ctx, k, JSONObject().put("routes", org.json.JSONArray().put(JSONObject().put("distance", d.m).put("duration", d.sec))).toString())
        return d
    }

    private fun usualJson(u: RaceWeather.Usual) = listOf(u.startC, u.startHum, u.endC, u.endHum, u.loC, u.hiC, u.rainYears, u.years).joinToString(";")
    private fun usualOf(t: String): RaceWeather.Usual? = runCatching { t.split(";").let { RaceWeather.Usual(it[0].toDouble(), it[1].toInt(), it[2].toDouble(), it[3].toInt(), it[4].toDouble(), it[5].toDouble(), it[6].toInt(), it[7].toInt()) } }.getOrNull()

    /** The forecast from ten days before, else the usual weather. Second: whether it is the forecast. */
    fun weather(ctx: Context, at: LL, date: LocalDate, startMin: Int, endMin: Int, today: LocalDate): Pair<RaceWeather.Usual, Boolean>? {
        val k = "wx_${RGeo.fmt3(at.lat)}_${RGeo.fmt3(at.lon)}_${date}_${startMin}_${endMin / 60}"
        if (ChronoUnit.DAYS.between(today, date) in 0..10) {
            (PlannerStore.cached(ctx, k + "_f", 3 * 3600_000L)?.let { usualOf(it) } ?: runCatching { RaceWeather.usual(listOf(date to RaceWeather.parse(get(RaceWeather.forecastUrl(at.lat, at.lon, date)))), startMin, endMin, need = 1) }.getOrNull()
                ?.also { PlannerStore.cache(ctx, k + "_f", usualJson(it)) })?.let { return it to true }
        }
        PlannerStore.cached(ctx, k, 90 * DAY_MS)?.let { usualOf(it) }?.let { return it to false }
        val years = ArrayList<Pair<LocalDate, RaceWeather.Year>>()
        for (d in RaceWeather.days(date, today)) {
            val y = runCatching { RaceWeather.parse(get(RaceWeather.archiveUrl(at.lat, at.lon, d))) }.onFailure { DebugLog.error("race usual weather", it) }.getOrNull()
            if (y == null && years.isEmpty()) return null
            if (y != null) years += d to y
        }
        return RaceWeather.usual(years, startMin, endMin)?.also { PlannerStore.cache(ctx, k, usualJson(it)) }?.let { it to false }
    }

    /** Everything for [s], told step by step through [tell]. */
    fun load(ctx: Context, s: RaceInfo.Src, endMin: Int, today: LocalDate, tell: (RaceInfo.Info) -> Unit) {
        val price = s.listing?.let { price(ctx, it) } ?: s.found
        tell(RaceInfo.Info(price = price))
        val p = s.place?.let { runCatching { place(ctx, it) }.getOrNull() }
        if (p == null) { tell(RaceInfo.Info(price = price, done = true)); return }
        val d = RaceInfo.start(ctx)?.let { drive(ctx, it.at, p.first) }
        tell(RaceInfo.Info(p.first, p.second, d, price = price))
        val w = s.startMin?.let { runCatching { weather(ctx, p.first, s.date, it, endMin, today) }.getOrNull() }
        tell(RaceInfo.Info(p.first, p.second, d, w?.first, w?.second == true, price, done = true))
    }
}

/** Two notices for a race on your calendar: its price goes up (not once you've signed up), and its taper starts. Each once. */
object RaceNotify {
    const val TAPER_ID = 197
    const val PRICE_ID = 198
    const val TAB = "RACES"
    const val PRICE_DAYS = 3L

    fun signed(ctx: Context, key: String) = PlannerStore.text(ctx, "rs_$key") != null

    /** The planned load of the taper's first week beside the week before. Null without both. */
    fun loads(d: Planner.Data, from: LocalDate): Pair<Int, Int>? {
        fun sum(a: LocalDate) = d.events.filter { !it.date.isBefore(a) && it.date.isBefore(a.plusDays(7)) }.sumOf { it.load }.roundToInt()
        return (sum(from.minusDays(7)) to sum(from)).takeIf { it.first > 0 && it.second > 0 }
    }

    fun taperText(aim: XFactor.Aim, w: Pair<Int, Int>?): String = "${aim.taperDays} days to ${aim.name.take(40)}. " + when {
        w == null -> "Load comes down from here so you start fresh."
        w.second < w.first -> "Planned load comes down from ${w.first} to ${w.second} a week."
        else -> "Your plan doesn't come down yet: ${w.second} that week, ${w.first} the week before."
    }

    fun priceText(now: Double?, next: RaceFind.Period): String = (now?.let { "${RaceFind.usd(it)} today, " } ?: "") + "${RaceFind.usd(next.total)} from ${next.from.format(RaceInfo.DAY)}, fees included."

    fun check(ctx: Context, today: LocalDate = LocalDate.now()) {
        val s = Prefs.snapshot(ctx) ?: return
        for (r in s.races) runCatching {
            val d = LocalDate.parse(r.date)
            if (d.isBefore(today)) return@runCatching
            val key = RaceWeek.key(r)
            val aim = XFactorCard.aims(listOf(r)).firstOrNull()
            if (aim != null && aim.priority != "C" && ChronoUnit.DAYS.between(today, aim.taperFrom) in 0..2 && PlannerStore.tellX(ctx, "taper $key $d")) {
                val w = PlannerStore.data(ctx)?.takeIf { !XFactorCard.stale(it, today) }?.let { loads(it, aim.taperFrom) }
                Notifier.post(ctx, NotifyChannels.LOAD, TAPER_ID, "Taper starts ${if (aim.taperFrom == today) "today" else aim.taperFrom.format(RaceInfo.DAY)}", taperText(aim, w), TAB)
            }
            val l = RaceAdd.listing(r.notes) ?: return@runCatching
            if (signed(ctx, key)) return@runCatching
            val now = LocalDateTime.now()
            val f = RaceNet.price(ctx, l, RacePrice.maxAge(now)) ?: return@runCatching
            val next = f.next(now)?.takeIf { it.total > (f.now(now)?.total ?: 0.0) } ?: return@runCatching
            if (ChronoUnit.DAYS.between(today, next.from.toLocalDate()) in 0..PRICE_DAYS && PlannerStore.tellX(ctx, "price $key ${next.from}"))
                Notifier.post(ctx, NotifyChannels.REPORTS, PRICE_ID, "${r.name.take(40)}: price goes up ${next.from.format(RaceInfo.DAY)}", priceText(f.now(now)?.total, next), TAB)
        }.onFailure { DebugLog.error("race notice", it) }
    }
}
