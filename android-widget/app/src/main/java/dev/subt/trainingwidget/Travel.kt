package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Travel mode, the pure part (no Android): the trip's stops, the itinerary line parser, and the phases around a trip
 * (build-in before it, the travel days, build-out after it). Stored on the device only ([TravelStore]); never in the repo.
 *
 * Itinerary lines (one stop per line, from an intervals.icu NOTE named "Travel itinerary" or pasted / shared into the app):
 *   `YYYY-MM-DD[..YYYY-MM-DD] [flight|road] <City, ST> [family|hotel] [depart HH:MM] [arrive HH:MM]`
 * Blank lines and lines starting with # are skipped; a line that can't be read is reported, never guessed.
 */
object Travel {
    enum class Kind(val label: String, val icon: String) { FAMILY("family", "🏡"), HOTEL("hotel", "🏨"), ROAD("road day", "🚗"), FLIGHT("flight", "✈") }

    /** One stop. [lat] / [lon] are approximate (2 decimals, about 1 km); [zone] is the IANA time zone when the lookup gave one. */
    data class Stop(
        val from: LocalDate, val to: LocalDate, val city: String, val kind: Kind,
        val depart: String? = null, val arrive: String? = null,
        val lat: Double? = null, val lon: Double? = null, val zone: String? = null,
    ) {
        fun contains(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)
        val located get() = lat != null && lon != null

        fun toJson(): JSONObject = JSONObject().put("f", from.toString()).put("t", to.toString()).put("c", city).put("k", kind.name)
            .putOpt("dp", depart).putOpt("ar", arrive).putOpt("la", lat).putOpt("lo", lon).putOpt("z", zone)

        companion object {
            fun fromJson(o: JSONObject): Stop? = runCatching {
                Stop(LocalDate.parse(o.getString("f")), LocalDate.parse(o.getString("t")), o.getString("c"),
                    Kind.entries.firstOrNull { it.name == o.optString("k") } ?: Kind.HOTEL,
                    o.optString("dp").ifBlank { null }, o.optString("ar").ifBlank { null },
                    if (o.has("la") && !o.isNull("la")) o.getDouble("la") else null,
                    if (o.has("lo") && !o.isNull("lo")) o.getDouble("lo") else null,
                    o.optString("z").ifBlank { null })
            }.getOrNull()
        }
    }

    /** A trip: its stops in date order. [source] "note" (intervals.icu) or "paste". [raw] is the text it was read from. */
    data class Trip(val stops: List<Stop>, val source: String, val raw: String) {
        val start: LocalDate get() = stops.minOf { it.from }
        val end: LocalDate get() = stops.maxOf { it.to }
        val days: Int get() = (ChronoUnit.DAYS.between(start, end) + 1).toInt()

        /** The stop that holds [d]: the one starting latest among those covering it (the stay you end the day at); on a gap day the last one before it. */
        fun stopOn(d: LocalDate): Stop? {
            if (stops.isEmpty() || d.isBefore(start)) return null
            val covering = stops.withIndex().filter { it.value.contains(d) }
            if (covering.isNotEmpty()) return covering.maxWith(compareBy<IndexedValue<Stop>> { it.value.from }.thenBy { it.index }).value
            return stops.filter { it.to.isBefore(d) }.maxByOrNull { it.to }
        }

        fun toJson(): String = JSONObject().put("src", source).put("raw", raw)
            .put("s", JSONArray().apply { stops.forEach { put(it.toJson()) } }).toString()

        companion object {
            fun fromJson(s: String?): Trip? = if (s.isNullOrBlank()) null else runCatching {
                val o = JSONObject(s)
                val a = o.getJSONArray("s")
                val stops = (0 until a.length()).mapNotNull { Stop.fromJson(a.getJSONObject(it)) }
                if (stops.isEmpty()) null else Trip(stops.sortedBy { it.from }, o.optString("src", "paste"), o.optString("raw"))
            }.getOrNull()
        }
    }

    class Parsed(val stops: List<Stop>, val errors: List<String>)

    private val LINE = Regex("^(\\d{4}-\\d{2}-\\d{2})(?:\\s*\\.\\.\\s*(\\d{4}-\\d{2}-\\d{2}))?\\s+(.+)$")
    private val KEYWORD = Regex("\\b(family|hotel|depart|departs|arrive|arrives)\\b", RegexOption.IGNORE_CASE)
    private val TIME = Regex("\\b(depart|departs|arrive|arrives)\\s+(\\d{1,2}):(\\d{2})\\b", RegexOption.IGNORE_CASE)

    /** Reads itinerary lines (see the object text). Ranges whose end is before their start, or longer than 120 days, are errors. */
    fun parse(text: String): Parsed {
        val stops = ArrayList<Stop>(); val errors = ArrayList<String>()
        for (raw in text.lines()) {
            val line = raw.trim().trimStart('-', '•', '*').trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val m = LINE.find(line)
            if (m == null) { errors += line; continue }
            val from = runCatching { LocalDate.parse(m.groupValues[1]) }.getOrNull()
            val to = if (m.groupValues[2].isBlank()) from else runCatching { LocalDate.parse(m.groupValues[2]) }.getOrNull()
            if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 120) { errors += line; continue }
            var rest = m.groupValues[3].trim()
            var kind: Kind? = null
            val first = rest.substringBefore(' ').lowercase()
            if (first == "flight" || first == "road") {
                kind = if (first == "flight") Kind.FLIGHT else Kind.ROAD
                rest = rest.substringAfter(' ', "").trim()
            }
            val kw = KEYWORD.find(rest)
            val city = (if (kw == null) rest else rest.substring(0, kw.range.first)).trim().trimEnd(',', ';', '-', '·').trim()
            if (city.isEmpty()) { errors += line; continue }
            val tail = if (kw == null) "" else rest.substring(kw.range.first)
            if (kind == null) kind = when {
                Regex("\\bfamily\\b", RegexOption.IGNORE_CASE).containsMatchIn(tail) -> Kind.FAMILY
                else -> Kind.HOTEL
            }
            var depart: String? = null; var arrive: String? = null
            for (t in TIME.findAll(tail)) {
                val h = t.groupValues[2].toInt(); val mi = t.groupValues[3].toInt()
                if (h > 23 || mi > 59) continue
                val hhmm = String.format(java.util.Locale.US, "%02d:%02d", h, mi)
                if (t.groupValues[1].lowercase().startsWith("depart")) depart = hhmm else arrive = hhmm
            }
            stops += Stop(from, to, city, kind, depart, arrive)
        }
        return Parsed(stops.sortedBy { it.from }, errors)
    }

    /** Keeps coordinates already looked up for the same city (so a re-read note doesn't geocode again). */
    fun carryLocations(new: List<Stop>, old: List<Stop>): List<Stop> = new.map { s ->
        if (s.located) s else old.firstOrNull { it.city.equals(s.city, ignoreCase = true) && it.located }
            ?.let { s.copy(lat = it.lat, lon = it.lon, zone = it.zone) } ?: s
    }

    /** "Los Angeles, CA" → "Los Angeles" (the name part for the place search) and "CA" (the region, or null). */
    fun splitCity(city: String): Pair<String, String?> {
        val parts = city.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return (parts.firstOrNull() ?: city.trim()) to parts.getOrNull(1)
    }

    /** US state codes to names, for picking the right place among the search results ("Portland, ME" vs "Portland, OR"). */
    val US_STATES = mapOf(
        "AL" to "Alabama", "AK" to "Alaska", "AZ" to "Arizona", "AR" to "Arkansas", "CA" to "California", "CO" to "Colorado", "CT" to "Connecticut",
        "DE" to "Delaware", "FL" to "Florida", "GA" to "Georgia", "HI" to "Hawaii", "ID" to "Idaho", "IL" to "Illinois", "IN" to "Indiana", "IA" to "Iowa",
        "KS" to "Kansas", "KY" to "Kentucky", "LA" to "Louisiana", "ME" to "Maine", "MD" to "Maryland", "MA" to "Massachusetts", "MI" to "Michigan",
        "MN" to "Minnesota", "MS" to "Mississippi", "MO" to "Missouri", "MT" to "Montana", "NE" to "Nebraska", "NV" to "Nevada", "NH" to "New Hampshire",
        "NJ" to "New Jersey", "NM" to "New Mexico", "NY" to "New York", "NC" to "North Carolina", "ND" to "North Dakota", "OH" to "Ohio", "OK" to "Oklahoma",
        "OR" to "Oregon", "PA" to "Pennsylvania", "RI" to "Rhode Island", "SC" to "South Carolina", "SD" to "South Dakota", "TN" to "Tennessee", "TX" to "Texas",
        "UT" to "Utah", "VT" to "Vermont", "VA" to "Virginia", "WA" to "Washington", "WV" to "West Virginia", "WI" to "Wisconsin", "WY" to "Wyoming",
        "DC" to "District of Columbia",
    )

    /** Whether a search hit's region (admin1, e.g. "California") / country code matches the wanted region ("CA", "California" or a country code). */
    fun regionMatches(want: String?, admin1: String, country: String): Boolean {
        if (want.isNullOrBlank()) return true
        val w = want.trim()
        if (admin1.equals(w, ignoreCase = true) || country.equals(w, ignoreCase = true)) return true
        return US_STATES[w.uppercase()]?.equals(admin1, ignoreCase = true) == true && country.equals("US", ignoreCase = true)
    }
}

/**
 * The phases around a trip: build-in ([buildIn] days before it), the travel days, build-out ([buildOut] days after it). Travel ends only when you
 * confirm you're home ([homeOn]); until then the days after the last stop still count as travel (it never ends silently).
 */
object TravelPhases {
    enum class Phase { NONE, BUILD_IN, TRAVEL, BUILD_OUT }

    /** [day] is 1-based within the phase, [length] the phase's days, [toTrip] days until the trip starts (build-in only). */
    data class Info(val phase: Phase, val day: Int = 0, val length: Int = 0, val toTrip: Int = 0)

    val LENGTHS = listOf(7, 14, 21)
    const val DEFAULT_LENGTH = 14

    /** The last travel day: the trip's end, or later while you haven't confirmed you're home (up to [today]); the day before [homeOn] once confirmed. */
    fun travelEnd(trip: Travel.Trip, today: LocalDate, homeOn: LocalDate?): LocalDate = when {
        homeOn != null && !homeOn.isBefore(trip.start) -> maxOf(trip.start, homeOn.minusDays(1))
        today.isAfter(trip.end) -> today
        else -> trip.end
    }

    fun on(d: LocalDate, trip: Travel.Trip?, today: LocalDate, buildIn: Int = DEFAULT_LENGTH, buildOut: Int = DEFAULT_LENGTH, homeOn: LocalDate? = null): Info {
        if (trip == null || trip.stops.isEmpty()) return Info(Phase.NONE)
        val end = travelEnd(trip, today, homeOn)
        val inStart = trip.start.minusDays(buildIn.toLong())
        val outEnd = end.plusDays(buildOut.toLong())
        return when {
            d.isBefore(inStart) -> Info(Phase.NONE)
            d.isBefore(trip.start) -> Info(Phase.BUILD_IN, (ChronoUnit.DAYS.between(inStart, d) + 1).toInt(), buildIn, ChronoUnit.DAYS.between(d, trip.start).toInt())
            !d.isAfter(end) -> Info(Phase.TRAVEL, (ChronoUnit.DAYS.between(trip.start, d) + 1).toInt(), (ChronoUnit.DAYS.between(trip.start, maxOf(end, trip.end)) + 1).toInt())
            !d.isAfter(outEnd) -> Info(Phase.BUILD_OUT, (ChronoUnit.DAYS.between(end, d)).toInt(), buildOut)
            else -> Info(Phase.NONE)
        }
    }

    /** The whole window the phases cover: build-in's first day to build-out's last. */
    fun window(trip: Travel.Trip, today: LocalDate, buildIn: Int, buildOut: Int, homeOn: LocalDate?): Pair<LocalDate, LocalDate> =
        trip.start.minusDays(buildIn.toLong()) to travelEnd(trip, today, homeOn).plusDays(buildOut.toLong())

    /** "✈ Travel in 6 days · build-in day 9 of 14" / "🏠 Back home · build-out day 2 of 14"; null outside build-in / build-out. */
    fun ticker(i: Info): String? = when (i.phase) {
        Phase.BUILD_IN -> "✈ Travel in ${i.toTrip} day${if (i.toTrip == 1) "" else "s"} · build-in day ${i.day} of ${i.length}"
        Phase.BUILD_OUT -> "🏠 Back home · build-out day ${i.day} of ${i.length}"
        else -> null
    }
}

/**
 * Streak rules in the travel phases (on top of [Streaks]' normal rules, which stay exactly as they are outside the phases):
 *  - travel days don't count and don't break a streak;
 *  - in build-in and build-out, going above the zone (more load: Form below −10) doesn't break a streak;
 *  - dropping below the zone (too little load: Form above +5, Fatigue low, Fitness under the floor) breaks it as usual.
 */
object PhaseStreaks {
    /** Day streak: in build-in / build-out, a 3-day Form below −15 with the Fitness floor kept is not a failure. */
    fun dayOk(phase: TravelPhases.Phase, floorOk: Boolean, form3: Double, normalOk: Boolean): Boolean =
        normalOk || ((phase == TravelPhases.Phase.BUILD_IN || phase == TravelPhases.Phase.BUILD_OUT) && floorOk && form3 < -15.0)

    /** Form "in the zone" for a build phase: Grey (−10…+5), or anything below it (above-the-zone load). */
    fun formOk(phase: TravelPhases.Phase, form: Double, hi: Double = 5.0): Boolean =
        form in -10.0..hi || ((phase == TravelPhases.Phase.BUILD_IN || phase == TravelPhases.Phase.BUILD_OUT) && form < -10.0)

    fun isBuild(phase: TravelPhases.Phase) = phase == TravelPhases.Phase.BUILD_IN || phase == TravelPhases.Phase.BUILD_OUT
}
