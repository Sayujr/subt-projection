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
 *   `YYYY-MM-DD[..YYYY-MM-DD] [flight|road] <City, ST> [family|hotel] [depart HH:MM] [arrive HH:MM] [from XXX] [@ exact address]`
 *   ("from XXX": a flight's airport code)
 * Blank lines and lines starting with # are skipped; a line that can't be read is reported, never guessed.
 */
object Travel {
    enum class Kind(val label: String, val icon: String) { FAMILY("family", "🏡"), HOTEL("hotel", "🏨"), ROAD("road day", "🚗"), FLIGHT("flight", "✈") }

    /** One stop. [lat] / [lon] are approximate (2 decimals, about 1 km); [zone] is the IANA time zone when the lookup gave one. */
    data class Stop(
        val from: LocalDate, val to: LocalDate, val city: String, val kind: Kind,
        val depart: String? = null, val arrive: String? = null,
        val lat: Double? = null, val lon: Double? = null, val zone: String? = null,
        /** The stay's street address, when the line ends with "@ …" ([NoteStay]). Never logged. */
        val address: String? = null,
        /** A flight's airport, the line's "from XXX" (three capital letters); for the drive to it ([FlightDay]). */
        val airport: String? = null,
    ) {
        fun contains(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)
        val located get() = lat != null && lon != null

        fun toJson(): JSONObject = JSONObject().put("f", from.toString()).put("t", to.toString()).put("c", city).put("k", kind.name)
            .putOpt("dp", depart).putOpt("ar", arrive).putOpt("la", lat).putOpt("lo", lon).putOpt("z", zone).putOpt("ad", address).putOpt("ap", airport)

        companion object {
            fun fromJson(o: JSONObject): Stop? = runCatching {
                Stop(LocalDate.parse(o.getString("f")), LocalDate.parse(o.getString("t")), o.getString("c"),
                    Kind.entries.firstOrNull { it.name == o.optString("k") } ?: Kind.HOTEL,
                    o.optString("dp").ifBlank { null }, o.optString("ar").ifBlank { null },
                    if (o.has("la") && !o.isNull("la")) o.getDouble("la") else null,
                    if (o.has("lo") && !o.isNull("lo")) o.getDouble("lo") else null,
                    o.optString("z").ifBlank { null }, o.optString("ad").ifBlank { null }, o.optString("ap").ifBlank { null })
            }.getOrNull()
        }
    }

    /** Your own word for one day: you left at [minute] ("See Town B now"), or haven't left yet ([STAY]: "Still in Town A?"). */
    data class Left(val date: LocalDate, val minute: Int) {
        override fun toString() = "$date|$minute"
        companion object {
            fun of(s: String?): Left? = runCatching { val (a, b) = s!!.split('|'); Left(LocalDate.parse(a), b.toInt()) }.getOrNull()
        }
    }

    /** "Not left yet": the last minute of the day. */
    const val STAY = 23 * 60 + 59

    /** One move: [from] (null = home) to [to] (its kind road or flight, with the leg's times); the app switches at minute [at]. */
    data class Leg(val from: Stop?, val to: Stop, val at: Int)

    /** Where you are now ([stop], null = home); [leg] the move just made ([left]) or the next one, null on a normal day; [last] the day's last. */
    data class Town(val stop: Stop?, val leg: Leg?, val left: Boolean, val last: Boolean)

    fun sameTown(a: Stop, b: Stop) = a.city.trim().equals(b.city.trim(), ignoreCase = true)

    private fun hhmm(min: Int) = String.format(java.util.Locale.US, "%02d:%02d", min / 60, min % 60)

    /** A trip: its stops in date order. [source] "note" (intervals.icu) or "paste". [raw] is the text it was read from. [left] is your own word for today, kept apart from the trip. */
    data class Trip(val stops: List<Stop>, val source: String, val raw: String, val left: Left? = null) {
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

        /**
         * The towns you reach on [d], in the note's order, each with where you leave from and when the app switches to it. A town is reached by
         * a "road" or "flight" line that day (also when a stay in the same town starts the same day, as in "road X" + "X hotel"), or when a stay
         * starts while the one before still covers the day. The switch: the departure time, else the arrival time, else 12:00. A town you only
         * pass through in the morning ("road A", then "road B depart 12:00") counts from midnight; without any time or stay it is left out.
         * Your own word for the day ([left]) replaces the last leg's time.
         */
        fun legsOn(d: LocalDate): List<Leg> {
            val end = stopOn(d) ?: return emptyList()
            if (end.from != d) return emptyList()
            val groups = ArrayList<MutableList<Stop>>()
            for (s in stops) if (s.from == d) {
                val g = groups.lastOrNull()
                if (g != null && sameTown(g.last(), s)) g += s else groups += mutableListOf(s)
            }
            class Raw(var from: Stop?, val to: Stop, val road: Stop?, val stay: Boolean)
            val raw = ArrayList<Raw>()
            var prev = stops.filter { it.from.isBefore(d) }.maxWithOrNull(compareBy<Stop>({ it.to }, { it.from }))
            for (g in groups) {
                val road = g.firstOrNull { it.kind == Kind.ROAD || it.kind == Kind.FLIGHT }
                val p = prev
                if (road != null || (p != null && p.contains(d) && !sameTown(p, g.last())))
                    raw += Raw(p, g.last(), road, g.any { it.kind == Kind.HOTEL || it.kind == Kind.FAMILY })
                prev = g.last()
            }
            fun timed(r: Raw) = minuteOf(r.road?.depart ?: r.to.depart) ?: minuteOf(r.road?.arrive ?: r.to.arrive)
            // a town driven through, with no stay and no time on either side, isn't a place you were
            var i = 0
            while (i < raw.size - 1) {
                val r = raw[i]
                if (r.stay || timed(r) != null || timed(raw[i + 1]) != null) { i++; continue }
                raw[i + 1].from = r.from; raw.removeAt(i)
            }
            val mine = left?.takeIf { it.date == d }?.minute
            var at = 0
            return raw.mapIndexed { k, r ->
                val last = k == raw.lastIndex
                val t = if (last && mine != null) mine else maxOf(at, timed(r) ?: if (last) 12 * 60 else 0)
                at = t
                var dep = r.road?.depart ?: r.to.depart; var arr = r.road?.arrive ?: r.to.arrive
                if (last && mine != null) { dep = hhmm(t); if ((minuteOf(arr) ?: 0) <= t) arr = null }
                Leg(r.from, r.to.copy(kind = r.road?.kind ?: Kind.ROAD, depart = dep, arrive = arr, airport = r.road?.airport ?: r.to.airport), t)
            }
        }

        /** A move day: you reach another town on [d] ([legsOn]). */
        fun isMoveDay(d: LocalDate): Boolean = legsOn(d).isNotEmpty()

        /** On a move day, the town you end it at, with that leg's departure, arrival and kind (road or flight); null on any other day. */
        fun moveDest(d: LocalDate): Stop? = legsOn(d).lastOrNull()?.to

        /** On a move day, where you start from: the previous stop (or the morning's town), or null = home (the trip's first leg). */
        fun originOn(d: LocalDate): Stop? = legsOn(d).lastOrNull()?.from

        /** Where you are on [d] at [minute] (minutes after midnight, where you leave from), and the leg that matters now. */
        fun townAt(d: LocalDate, minute: Int): Town {
            val legs = legsOn(d)
            if (legs.isEmpty()) return Town(stopOn(d), null, false, false)
            val i = legs.indexOfLast { minute >= it.at }
            return if (i == legs.lastIndex) Town(legs[i].to, legs[i], true, true)
            else Town(if (i < 0) legs[0].from else legs[i].to, legs[i + 1], false, i + 1 == legs.lastIndex)
        }

        /**
         * Where you are on [d] at [minute]: on a move day the origin until the switch ([legsOn]), the destination after it. A null result on a
         * move day means home (the trip's first leg starts there). Any other day: [stopOn].
         */
        fun stopAt(d: LocalDate, minute: Int): Stop? = townAt(d, minute).stop

        /** You said you haven't left yet on [d] ("Still in …?"). */
        fun staying(d: LocalDate): Boolean = left?.let { it.date == d && it.minute >= STAY } == true

        /**
         * The stop whose forecast another day's run windows use. The window engine plans a whole day at one place, so on a move day it uses the
         * origin (where you are before you leave: the morning, when most runs happen); null on a move day means home. Every other day:
         * [stopOn]. Today follows the clock instead ([townAt]).
         */
        fun forecastStop(d: LocalDate): Stop? = if (isMoveDay(d)) originOn(d) else stopOn(d)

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

    /** "08:30" → 510; null when missing or unreadable. */
    fun minuteOf(hhmm: String?): Int? {
        val p = hhmm?.split(':') ?: return null
        val h = p.getOrNull(0)?.toIntOrNull() ?: return null
        val m = p.getOrNull(1)?.toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h * 60 + m else null
    }

    private val LINE = Regex("^(\\d{4}-\\d{2}-\\d{2})(?:\\s*\\.\\.\\s*(\\d{4}-\\d{2}-\\d{2}))?\\s+(.+)$")
    private val KEYWORD = Regex("\\b(family|hotel|depart|departs|arrive|arrives)\\b", RegexOption.IGNORE_CASE)
    private val AIRPORT = Regex("\\bfrom\\s+([A-Z]{3})\\b")
    private val TIME = Regex("\\b(depart|departs|arrive|arrives)\\s+(\\d{1,2}):(\\d{2})\\b", RegexOption.IGNORE_CASE)

    /** Reads itinerary lines (see the object text). Ranges whose end is before their start, or longer than 120 days, are errors. */
    fun parse(text: String): Parsed {
        val stops = ArrayList<Stop>(); val errors = ArrayList<String>()
        for (raw in text.lines()) {
            val whole = raw.trim().trimStart('-', '•', '*').trim()
            val line = whole.substringBefore(" @ ").trim()
            val address = whole.substringAfter(" @ ", "").trim().take(160).ifBlank { null }
            if (line.isEmpty() || line.startsWith("#")) continue
            val m = LINE.find(line)
            if (m == null) { errors += whole; continue }
            val from = runCatching { LocalDate.parse(m.groupValues[1]) }.getOrNull()
            val to = if (m.groupValues[2].isBlank()) from else runCatching { LocalDate.parse(m.groupValues[2]) }.getOrNull()
            if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 120) { errors += whole; continue }
            var rest = m.groupValues[3].trim()
            var kind: Kind? = null
            val first = rest.substringBefore(' ').lowercase()
            if (first == "flight" || first == "road") {
                kind = if (first == "flight") Kind.FLIGHT else Kind.ROAD
                rest = rest.substringAfter(' ', "").trim()
            }
            val airport = AIRPORT.find(rest)?.groupValues?.get(1)
            if (airport != null) rest = AIRPORT.replace(rest, " ").replace(Regex("\\s{2,}"), " ").trim()
            val kw = KEYWORD.find(rest)
            val city = (if (kw == null) rest else rest.substring(0, kw.range.first)).trim().trimEnd(',', ';', '-', '·').trim()
            if (city.isEmpty()) { errors += whole; continue }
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
            stops += Stop(from, to, city, kind, depart, arrive, address = address, airport = airport)
        }
        return Parsed(stops.sortedBy { it.from }, errors)
    }

    /** Keeps coordinates already looked up for the same city (so a re-read note doesn't geocode again). */
    fun carryLocations(new: List<Stop>, old: List<Stop>): List<Stop> = new.map { s ->
        if (s.located) s else old.firstOrNull { it.city.equals(s.city, ignoreCase = true) && it.located }
            ?.let { s.copy(lat = it.lat, lon = it.lon, zone = it.zone) } ?: s
    }

    /** "Town A, CA" → "Town A" (the name part for the place search) and "CA" (the region, or null). */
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

    /** Days past the trip's last date that travel mode waits for "Home again?" before it ends on its own. */
    const val AUTO_END_DAYS = 2L

    /**
     * The last travel day: the day before [homeOn] once you confirmed you're home; otherwise the trip's end, or later (up to [today]) while
     * you haven't answered "Home again?", for at most [AUTO_END_DAYS] days. After that travel ends on its own at the trip's last date.
     */
    fun travelEnd(trip: Travel.Trip, today: LocalDate, homeOn: LocalDate?): LocalDate = when {
        homeOn != null && !homeOn.isBefore(trip.start) -> maxOf(trip.start, homeOn.minusDays(1))
        today.isAfter(trip.end) && ChronoUnit.DAYS.between(trip.end, today) <= AUTO_END_DAYS -> today
        else -> trip.end
    }

    /** Travel ended on its own: more than [AUTO_END_DAYS] past the last stop and "Home again?" not answered. */
    fun autoEnded(trip: Travel.Trip, today: LocalDate, homeOn: LocalDate?): Boolean =
        (homeOn == null || homeOn.isBefore(trip.start)) && ChronoUnit.DAYS.between(trip.end, today) > AUTO_END_DAYS

    /**
     * The phase the streak rules use: like [on], but days after the trip's last date are never travel days (exempt), whether or not
     * "Home again?" was answered (they fall in build-out instead).
     */
    fun streakPhase(d: LocalDate, trip: Travel.Trip?, today: LocalDate, buildIn: Int = DEFAULT_LENGTH, buildOut: Int = DEFAULT_LENGTH, homeOn: LocalDate? = null): Info {
        if (trip == null || trip.stops.isEmpty()) return Info(Phase.NONE)
        val cap = trip.end.plusDays(1)
        val h = if (homeOn != null && !homeOn.isBefore(trip.start) && homeOn.isBefore(cap)) homeOn else cap
        return on(d, trip, today, buildIn, buildOut, h)
    }

    /** "Home again?" is due: on the trip's last day and after it, until answered, through the build-out window. */
    fun askHome(trip: Travel.Trip?, today: LocalDate, homeOn: LocalDate?, buildOut: Int = DEFAULT_LENGTH): Boolean {
        if (trip == null || trip.stops.isEmpty()) return false
        if (homeOn != null && !homeOn.isBefore(trip.start)) return false
        return !today.isBefore(trip.end) && !today.isAfter(trip.end.plusDays(buildOut.toLong()))
    }

    /** The day recorded as "home" when you answer: today, or the day after the last stop once travel already ended on its own. */
    fun homeDay(trip: Travel.Trip, today: LocalDate): LocalDate =
        if (ChronoUnit.DAYS.between(trip.end, today) > AUTO_END_DAYS) trip.end.plusDays(1) else today

    /** Is [d] a travel day (the rules that turn off home-gym logic). */
    fun travelling(d: LocalDate, trip: Travel.Trip?, today: LocalDate, buildIn: Int = DEFAULT_LENGTH, buildOut: Int = DEFAULT_LENGTH, homeOn: LocalDate? = null): Boolean =
        on(d, trip, today, buildIn, buildOut, homeOn).phase == Phase.TRAVEL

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

/**
 * Which "Travel itinerary" note (if any) to use on a refresh, pure. A trip you cleared or finished is remembered by note id and version
 * ([ignored]: id → version), so the same note never comes back on its own; an edited note (new version) is only offered ("New itinerary
 * found — use it?"), never applied silently. A note whose trip is fully in the past is never applied on its own (also on a fresh install).
 * Reading the note from the Trip screen ([takeNote]) is your own tap and always applies it.
 */
object TravelSync {
    enum class Act { NONE, APPLY, OFFER }

    /** One note: its date, event id, text and version (intervals.icu's updated time plus a hash of the text). */
    data class Note(val date: String, val id: Long, val text: String, val version: String)

    data class Decision(val act: Act, val note: Note? = null)

    /** The note whose trip is current or next: the last one dated on or before 30 days from now, else the first upcoming. */
    fun pick(notes: List<Note>, today: LocalDate): Note? =
        notes.lastOrNull { it.date <= today.plusDays(30).toString() } ?: notes.firstOrNull()

    fun decide(notes: List<Note>, cur: Travel.Trip?, curNoteId: Long, ignored: Map<Long, String>, today: LocalDate, takeNote: Boolean): Decision {
        val p = pick(notes, today) ?: return Decision(Act.NONE)
        if (p.text.isBlank()) return Decision(Act.NONE)
        if (takeNote) return Decision(Act.APPLY, p)
        val stops = Travel.parse(p.text).stops
        if (stops.isEmpty()) return Decision(Act.NONE)
        // a trip that is already over is never picked up on its own
        if (stops.maxOf { it.to }.isBefore(today)) return Decision(Act.NONE)
        ignored[p.id]?.let { v -> return if (v == p.version) Decision(Act.NONE) else Decision(Act.OFFER, p) }
        if (cur != null && cur.source != "note") return Decision(Act.NONE)
        return if (cur?.raw != p.text || curNoteId != p.id) Decision(Act.APPLY, p) else Decision(Act.NONE)
    }

    fun ignoredToJson(m: Map<Long, String>): String = JSONObject().apply { for ((k, v) in m) put(k.toString(), v) }.toString()

    fun ignoredFromJson(s: String?): Map<Long, String> = runCatching {
        val o = JSONObject(s ?: return emptyMap())
        o.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to o.getString(k) } }.toMap()
    }.getOrDefault(emptyMap())
}
