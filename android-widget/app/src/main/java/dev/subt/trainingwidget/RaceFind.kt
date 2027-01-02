package dev.subt.trainingwidget

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Finding a race on RunSignup's public list (no key): races with a real start near a ZIP code, with today's price and the next step. Virtual
 * races are left out, charity entries say so. The only thing sent is a ZIP code, a distance and dates. Pure: [RaceNet] does the reading.
 */
object RaceFind {
    class Dist(val label: String, val metres: Double, val fromMi: Double, val toMi: Double)
    val DISTS = listOf(Dist("5K", 5000.0, 3.0, 3.3), Dist("10K", 10000.0, 6.1, 6.4), Dist("Half", 21097.5, 13.0, 13.3), Dist("Marathon", 42195.0, 26.0, 26.5))
    val RADII = listOf(25, 50, 100)
    val PRICES = listOf(0, 50, 100, 150)
    const val PER_PAGE = 100

    /** One registration price: [fee] is what the site adds. */
    class Period(val from: LocalDateTime, val to: LocalDateTime, val price: Double, val fee: Double) { val total get() = price + fee }

    class Found(val raceId: Long, val eventId: Long, val race: String, val event: String, val date: LocalDate, val startMin: Int?, val metres: Double,
                val street: String, val city: String, val state: String, val zip: String, val url: String, val charity: Boolean, val periods: List<Period>,
                /** What the same event charged for last year's race; only after a full read ([parseAll]). */ val lastYear: List<Period> = emptyList()) {
        val town get() = listOf(city, state).filter { it.isNotBlank() }.joinToString(", ")
        val where get() = listOf(street, listOf(town, zip).filter { it.isNotBlank() }.joinToString(" ")).filter { it.isNotBlank() }.joinToString(", ")
        fun now(t: LocalDateTime): Period? = periods.filter { !it.from.isAfter(t) && !it.to.isBefore(t) }.minByOrNull { it.total }
        /** The next change of price: a later period that costs something else. */
        fun next(t: LocalDateTime): Period? = periods.filter { it.from.isAfter(t) && it.total != now(t)?.total }.minByOrNull { it.from }

        fun toJson(): String = JSONObject().put("r", raceId).put("e", eventId).put("n", race).put("en", event).put("d", date.toString()).putOpt("s", startMin).put("m", metres)
            .put("st", street).put("c", city).put("sa", state).put("z", zip).put("u", url).put("ch", charity)
            .put("p", list(periods)).apply { if (lastYear.isNotEmpty()) put("y", list(lastYear)) }.toString()
        fun withLastYear(l: List<Period>) = Found(raceId, eventId, race, event, date, startMin, metres, street, city, state, zip, url, charity, periods, l)
        private fun list(l: List<Period>) = org.json.JSONArray(l.map { org.json.JSONArray().put(it.from.toString()).put(it.to.toString()).put(it.price).put(it.fee) })
        companion object {
            fun fromJson(j: String?): Found? = runCatching {
                val o = JSONObject(j!!)
                fun list(k: String) = o.optJSONArray(k)?.let { p -> (0 until p.length()).map { val x = p.getJSONArray(it); Period(LocalDateTime.parse(x.getString(0)), LocalDateTime.parse(x.getString(1)), x.getDouble(2), x.getDouble(3)) } }
                Found(o.getLong("r"), o.getLong("e"), o.getString("n"), o.getString("en"), LocalDate.parse(o.getString("d")), if (o.has("s")) o.getInt("s") else null, o.getDouble("m"),
                    o.optString("st"), o.optString("c"), o.optString("sa"), o.optString("z"), o.optString("u"), o.optBoolean("ch"), list("p")!!, list("y").orEmpty())
            }.getOrNull()
        }
    }

    fun zipOk(z: String) = Regex("""\d{5}""").matches(z.trim())

    fun url(zip: String, miles: Int, d: Dist, from: LocalDate, to: LocalDate) = "https://runsignup.com/Rest/races?format=json&events=T&race_headings=F&sort=date+ASC&page=1&results_per_page=$PER_PAGE" +
        "&zipcode=${zip.trim()}&radius=$miles&start_date=$from&end_date=$to&min_distance=${d.fromMi}&max_distance=${d.toMi}&distance_units=M"
    fun oneUrl(raceId: Long) = "https://runsignup.com/Rest/race/$raceId?format=json&future_events_only=T&race_headings=F"

    /** Every year of a race, with each price it had: past steps and the ones already announced. */
    fun allUrl(raceId: Long) = "https://runsignup.com/Rest/race/$raceId?format=json&future_events_only=F&most_recent_events_only=F&race_headings=F"
    fun nameUrl(name: String, state: String, from: LocalDate) = "https://runsignup.com/Rest/races?format=json&events=T&race_headings=F&page=1&results_per_page=25&start_date=$from&state=$state&name=" + java.net.URLEncoder.encode(name, "UTF-8")

    private val STAMP = DateTimeFormatter.ofPattern("M/d/yyyy HH:mm", Locale.US)
    private fun stamp(t: String?): LocalDateTime? = t?.let { runCatching { LocalDateTime.parse(it.trim(), STAMP) }.getOrNull() }
    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k).trim()
    fun money(t: String): Double? = t.replace("$", "").replace(",", "").trim().toDoubleOrNull()

    /** "13.1 Miles", "10K", "50m" in metres. */
    fun metres(t: String): Double? {
        val m = Regex("""^\s*(\d+(?:\.\d+)?)\s*([a-zA-Z]+)""").find(t) ?: return null
        val v = m.groupValues[1].toDouble()
        return when (m.groupValues[2].lowercase()) { "k", "km" -> v * 1000; "mile", "miles", "mi" -> v * RaceAdd.MILE; "m" -> v; else -> null }
    }

    private val SKIP = Regex("virtual|relay|volunteer", RegexOption.IGNORE_CASE)
    /** Entries that are for someone else or come with a condition: listed only when there is no ordinary one. */
    private val SIDE = Regex("buddy|team|pacer|kids|youth|child", RegexOption.IGNORE_CASE)
    private val CHARITY = Regex("charity|fundrais", RegexOption.IGNORE_CASE)

    private fun events(r: JSONObject): List<Found> {
        if (str(r, "is_draft_race") == "T" || str(r, "is_private_race") == "T") return emptyList()
        val ad = r.optJSONObject("address") ?: JSONObject()
        val ev = r.optJSONArray("events") ?: return emptyList()
        return (0 until ev.length()).mapNotNull { i ->
            val e = ev.optJSONObject(i) ?: return@mapNotNull null
            val name = str(e, "name")
            if (str(e, "event_type") == "virtual_race" || SKIP.containsMatchIn(name) || str(e, "volunteer") == "T") return@mapNotNull null
            val start = stamp(str(e, "start_time")) ?: return@mapNotNull null
            val m = metres(str(e, "distance")) ?: return@mapNotNull null
            val ps = e.optJSONArray("registration_periods")
            val periods = if (ps == null) emptyList() else (0 until ps.length()).mapNotNull { k ->
                val p = ps.getJSONObject(k)
                Period(stamp(str(p, "registration_opens")) ?: return@mapNotNull null, stamp(str(p, "registration_closes")) ?: return@mapNotNull null, money(str(p, "race_fee")) ?: return@mapNotNull null, money(str(p, "processing_fee")) ?: 0.0)
            }.sortedBy { it.from }
            Found(r.optLong("race_id"), e.optLong("event_id"), str(r, "name"), name, start.toLocalDate(), (start.hour * 60 + start.minute).takeIf { it > 0 }, m,
                str(ad, "street"), str(ad, "city"), str(ad, "state"), str(ad, "zipcode").take(5), str(r, "url"), CHARITY.containsMatchIn(name), periods)
        }
    }

    /** One line per race and day: an ordinary entry open now before one that isn't, before a charity entry. */
    fun parse(body: String, d: Dist, from: LocalDate, to: LocalDate, now: LocalDateTime): List<Found> {
        val a = JSONObject(body).optJSONArray("races") ?: return emptyList()
        return (0 until a.length()).flatMap { i -> a.optJSONObject(i)?.optJSONObject("race")?.let { r -> runCatching { events(r) }.getOrDefault(emptyList()) } ?: emptyList() }
            .filter { it.metres / RaceAdd.MILE in d.fromMi..d.toMi && !it.date.isBefore(from) && !it.date.isAfter(to) }
            .groupBy { it.raceId to it.date }.values.map { l -> l.sortedWith(compareBy({ it.charity }, { SIDE.containsMatchIn(it.event) }, { it.now(now) == null }, { it.now(now)?.total == 0.0 }, { it.now(now)?.total ?: 0.0 })).first() }
    }

    /** The same event read again, for its price today. */
    fun parseOne(body: String, eventId: Long): Found? = JSONObject(body).optJSONObject("race")?.let { events(it) }?.firstOrNull { it.eventId == eventId }

    /** [eventId] with what last year's race of the same length charged. */
    fun parseAll(body: String, eventId: Long): Found? {
        val l = JSONObject(body).optJSONObject("race")?.let { events(it) } ?: return null
        val f = l.firstOrNull { it.eventId == eventId } ?: return null
        val y = l.filter { it.eventId != eventId && ChronoUnit.DAYS.between(it.date, f.date) in 330L..400L && Math.abs(it.metres - f.metres) < f.metres * 0.01 && it.periods.isNotEmpty() }
            .minWithOrNull(compareBy({ if (it.event.trim().equals(f.event.trim(), true)) 0 else 1 }, { it.charity }, { SIDE.containsMatchIn(it.event) }))
        return if (y == null) f else f.withLastYear(y.periods)
    }

    /** The events of the races in a search answer whose own page is [slug] ("…/Race/IL/Sampletown/SampleHalf"). */
    fun bySlug(body: String, slug: String): List<Found> {
        val a = JSONObject(body).optJSONArray("races") ?: return emptyList()
        return (0 until a.length()).flatMap { i -> a.optJSONObject(i)?.optJSONObject("race")?.let { r -> runCatching { events(r) }.getOrDefault(emptyList()) } ?: emptyList() }.filter { it.url.trimEnd('/').endsWith("/$slug", true) }
    }

    fun side(f: Found) = f.charity || SIDE.containsMatchIn(f.event)

    /** [score] orders "Best fit". */
    class Fit(val score: Int, val title: String, val text: String)

    /** How a race on [date] sits in the plan: a rule of thumb from the weeks to go, your other races and your tests. */
    fun fit(date: LocalDate, metres: Double, races: List<XFactor.Aim>, tests: List<Planner.Ev>, today: LocalDate): Fit {
        val weeks = (ChronoUnit.DAYS.between(today, date) / 7).toInt()
        fun gap(d: LocalDate) = Math.abs(ChronoUnit.DAYS.between(d, date))
        races.firstOrNull { it.date == date }?.let { return Fit(0, "Clash", "Same day as ${it.name}.") }
        races.filter { it.from != null && gap(it.date) <= 21 }.minByOrNull { gap(it.date) }?.let { return Fit(2, "As a tune-up", "${gap(it.date)} days ${if (date.isBefore(it.date)) "before" else "after"} ${it.name}, so better as a C race.") }
        tests.firstOrNull { gap(it.date) <= 3 }?.let { return Fit(1, "Clash", "Your ${it.name} is on ${Swaps.dayLabel(it.date)}.") }
        val full = if (metres > 30000) 16 else 12
        val open = maxOf(today, date.minusWeeks(XFactor.WEEKS_BEFORE)); val x = (ChronoUnit.DAYS.between(open, date.minusDays(14)) / 14).toInt().coerceAtLeast(0)
        val xs = if (x == 0) "" else ", $x faster session${if (x == 1) "" else "s"}"
        return when {
            weeks >= full -> Fit(4, "Fits well", "$weeks weeks away: room for a full build$xs and a 2-week taper.")
            weeks >= 8 -> Fit(3, "Fits", "$weeks weeks away: room for a short build$xs and a 2-week taper.")
            weeks >= 4 -> Fit(2, "Tight", "$weeks weeks away: little time to build before a 2-week taper.")
            else -> Fit(1, "Too soon to build for", "$weeks week${if (weeks == 1) "" else "s"} away. Fine as a C race.")
        }
    }

    enum class Sort(val label: String) { FIT("Best fit"), PRICE("Price"), DATE("Date") }

    class Row(val f: Found, val fit: Fit, val price: Double?)

    /** [under] 0: any price. A race with no price today only shows with any price. */
    fun shown(l: List<Row>, under: Int, day: DayOfWeek?, sort: Sort): List<Row> = l.filter { (under == 0 || (it.price != null && it.price < under)) && (day == null || it.f.date.dayOfWeek == day) }
        .sortedWith(when (sort) {
            Sort.FIT -> compareByDescending<Row> { it.fit.score }.thenBy { it.f.date }
            Sort.PRICE -> compareBy({ it.price ?: Double.MAX_VALUE }, { it.f.date })
            Sort.DATE -> compareBy { it.f.date }
        })

    fun usd(v: Double) = if (v == 0.0) "free" else String.format(Locale.US, "$%.2f", v).removeSuffix(".00")
}

/** What it is usually like on a race's date, from the same three days in the last ten years. Pure. */
object RaceWeather {
    /** One year's hours: temperature °C, humidity %, rain mm, by hour of the race's own day and the days each side. */
    class Year(val temp: Map<LocalDateTime, Double>, val hum: Map<LocalDateTime, Double>, val rain: Map<LocalDateTime, Double>)
    class Usual(val startC: Double, val startHum: Int, val endC: Double, val endHum: Int, val loC: Double, val hiC: Double, val rainYears: Int, val years: Int)

    fun archiveUrl(lat: Double, lon: Double, day: LocalDate) = String.format(Locale.US, "https://archive-api.open-meteo.com/v1/archive?latitude=%.2f&longitude=%.2f&start_date=%s&end_date=%s", lat, lon, day.minusDays(1), day.plusDays(1)) +
        "&hourly=temperature_2m,relative_humidity_2m,precipitation&timezone=auto"
    fun forecastUrl(lat: Double, lon: Double, day: LocalDate) = String.format(Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&start_date=%s&end_date=%s", lat, lon, day, day) +
        "&hourly=temperature_2m,relative_humidity_2m,precipitation&timezone=auto"

    /** The race's date in the last ten years that are over. */
    fun days(race: LocalDate, today: LocalDate): List<LocalDate> = (1..12).map { race.minusYears(it.toLong()) }.filter { it.plusDays(8).isBefore(today) }.take(10)

    fun parse(body: String): Year {
        val h = JSONObject(body).getJSONObject("hourly"); val t = h.getJSONArray("time")
        fun col(k: String): Map<LocalDateTime, Double> { val a = h.getJSONArray(k); return (0 until t.length()).filter { !a.isNull(it) }.associate { LocalDateTime.parse(t.getString(it)) to a.getDouble(it) } }
        return Year(col("temperature_2m"), col("relative_humidity_2m"), col("precipitation"))
    }

    private fun mid(l: List<Double>) = l.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    /** Null with fewer than [need] years. [startMin] and [endMin] are minutes into race day. */
    fun usual(years: List<Pair<LocalDate, Year>>, startMin: Int, endMin: Int, need: Int = 5): Usual? {
        if (years.size < need) return null
        fun at(day: LocalDate, min: Int) = day.atStartOfDay().plusHours(Math.round(min / 60.0))
        fun all(min: Int, f: (Year) -> Map<LocalDateTime, Double>) = years.flatMap { (d, y) -> (-1L..1L).mapNotNull { f(y)[at(d.plusDays(it), min)] } }
        val s = all(startMin) { it.temp }; val e = all(endMin) { it.temp }; val sh = all(startMin) { it.hum }; val eh = all(endMin) { it.hum }
        if (s.isEmpty() || e.isEmpty() || sh.isEmpty() || eh.isEmpty()) return null
        val wet = years.count { (d, y) -> (startMin / 60..endMin / 60).sumOf { h -> y.rain[d.atStartOfDay().plusHours(h.toLong())] ?: 0.0 } >= 0.5 }
        return Usual(mid(s), Math.round(mid(sh)).toInt(), mid(e), Math.round(mid(eh)).toInt(), (s + e).min(), (s + e).max(), wet, years.size)
    }

    fun temp(c: Double) = "${Math.round(c * 9 / 5 + 32)}°F (${Math.round(c)}°C)".replace("-", "−")
    fun range(a: Double, b: Double) = "${Math.round(a * 9 / 5 + 32)} to ${Math.round(b * 9 / 5 + 32)}°F (${Math.round(a)} to ${Math.round(b)}°C)".replace("-", "−")
    fun word(startC: Double, endC: Double) = when { endC >= 24 -> "Hot for racing."; endC >= 18 -> "Warm for racing."; startC <= -2 -> "Cold."; else -> "Good racing weather." }
}
