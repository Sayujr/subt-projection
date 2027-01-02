package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hours with a walk and minutes sat in a row. Pure. The same rules as on the watch (garmin-face/source/Moves.mc): an hour counts from 100 steps
 * in it, 12 of the 16 waking hours are the goal, and a sit ends with 100 steps in a short while. A run, a gym session or a ride counts as moving.
 */
object Moves {
    const val WALK = 100
    const val AIM = 12
    const val HOURS = 16
    /** A sit this long is a long one: when Garmin's own move alert comes. */
    const val LONG = 60
    /** The steps that end a sit are made within this many minutes. */
    const val BURST = 15

    enum class H { MISSED, WALKED, NOW, AHEAD, FREE }

    /** What the steps of a day say: steps per clock hour, the stretches (minutes of the day) in which you walked, and the minute of the last step seen. */
    data class Raw(val steps: List<Int>, val walks: List<Pair<Int, Int>>, val last: Int = 0)

    data class Sit(val from: Int, val to: Int) { val min: Int get() = to - from }

    /** [start]: first waking hour. [busy]: activities, in minutes of the day. [free]: hours that aren't judged (in the air). [quiet]: the day before a race. */
    data class Day(val raw: Raw, val start: Int, val busy: List<Pair<Int, Int>> = emptyList(), val free: Set<Int> = emptySet(), val quiet: Boolean = false) {
        /** Hours an activity fills. */
        val extra: Set<Int> = busy.flatMap { (a, b) -> (a / 60)..((b - 1).coerceAtLeast(a) / 60) }.filter { it in 0..23 }.toSet()
        private val hours = start until start + HOURS

        /** One state for each waking hour. [now]: minute of the day, or null for a day that is over. Hours after the last step seen stay open: the watch may not have synced. */
        fun states(now: Int? = null): List<H> = hours.map { h ->
            when {
                h > 23 || (now != null && h * 60 > now) -> H.AHEAD
                raw.steps[h] >= WALK || h in extra -> H.WALKED
                h in free -> H.FREE
                now != null && h == now / 60 -> H.NOW
                now != null && h * 60 > raw.last -> H.AHEAD
                else -> H.MISSED
            }
        }
        fun count(now: Int? = null): Int = states(now).count { it == H.WALKED }
        /** 12, or the same share of the hours that are left when some aren't judged. */
        val aim: Int get() = aimFor(hours.count { it in free })

        /** The sits of the waking day; today only as far as steps have been seen ([now]). Time in the air isn't counted. */
        fun sits(now: Int? = null): List<Sit> {
            val a = start * 60; val z = min((start + HOURS) * 60, if (now == null) 24 * 60 else min(now, max(raw.last, busy.filter { it.first <= now }.maxOfOrNull { it.second } ?: 0))).coerceAtMost(24 * 60)
            val up = (raw.walks + busy + free.map { it * 60 to (it + 1) * 60 }).sortedBy { it.first }
            val out = ArrayList<Sit>(); var at = a
            for ((f, t) in up) { if (min(f, z) > at) out += Sit(at, min(f, z)); at = max(at, t); if (at >= z) break }
            if (at < z) out += Sit(at, z)
            return out
        }
        fun long(now: Int? = null): Int = sits(now).count { it.min >= LONG }
    }

    fun aimFor(free: Int): Int = ((AIM * (HOURS - free.coerceIn(0, HOURS))) / HOURS.toDouble()).roundToInt().coerceAtLeast(1)

    /** From the day's timed steps. Each record's steps are spread over its minutes. */
    fun raw(t: WalkSplit.Timeline): Raw {
        val min = DoubleArray(24 * 60)
        for (p in t.pieces) {
            val len = (p.endSec - p.startSec).coerceAtLeast(1)
            var s = p.startSec
            while (s < p.endSec) { val e = min(p.endSec, (s / 60 + 1) * 60); min[(s / 60).coerceIn(0, 1439)] += p.steps * (e - s) / len; s = e }
        }
        val hours = (0..23).map { h -> (0..59).sumOf { min[h * 60 + it] }.roundToInt() }
        val walks = ArrayList<Pair<Int, Int>>()
        var sum = 0.0
        for (m in 0 until 1440) {
            sum += min[m]; if (m >= BURST) sum -= min[m - BURST]
            if (sum < WALK - 0.5) continue
            // the stretch begins with its first step inside the window
            val a = (max(0, m - BURST + 1)..m).first { min[it] > 0 }
            val last = walks.lastOrNull()
            if (last != null && a <= last.second) walks[walks.size - 1] = last.first to (if (min[m] > 0) m + 1 else last.second) else { walks += a to m + 1 }
        }
        return Raw(hours, walks, t.pieces.filter { it.steps > 0 }.maxOfOrNull { (it.endSec + 59) / 60 } ?: 0)
    }

    /** The first waking hour: when the night's sleep ended, else the first hour with a walk from 4 on; never later than 8, so 16 hours fit the day. */
    fun startOf(wakeMin: Int?, r: Raw): Int = (wakeMin?.let { it / 60 } ?: (4..8).firstOrNull { r.steps[it] >= WALK } ?: 8).coerceIn(4, 8)

    fun span(s: Sit): String = "${hm(s.from)}–${hm(s.to)}"
    fun hm(m: Int): String = "%02d:%02d".format(m / 60, m % 60)

    /** The line under the hours: what this hour still needs, or how the day went. */
    fun line(d: Day, now: Int?): String {
        if (d.quiet) return "The day before a race: rest, nothing is judged."
        val st = d.states(now); val k = st.indexOf(H.NOW)
        if (k >= 0) return "No walk seen yet in the hour from ${hm((d.start + k) * 60)}. 100 steps, about a minute, fills it."
        val off = st.count { it == H.FREE }
        return "White: 100 steps or more that hour, or a gym session or ride. Grey: no walk." + if (off > 0) " Outlined: in the air, not judged." else ""
    }

    /** Long sits of the last 7 days against the 7 before: "2.1 a day, last week 3.0". */
    fun compare(l: List<Int?>): String? {
        val now = l.takeLast(7).filterNotNull(); val before = l.dropLast(7).takeLast(7).filterNotNull()
        if (now.isEmpty()) return null
        fun f(v: List<Int>) = "%.1f".format(java.util.Locale.US, v.average())
        return "${f(now)} a day" + if (before.size >= 3) ", the 7 days before ${f(before)}" else ""
    }
}

/** What the steps said about each day, kept on this phone: Health Connect's timed steps are only read for the last week. */
object MoveStore {
    const val FILE = "goals_moves.json"
    private const val KEEP = 400L

    fun raws(ctx: Context): Map<LocalDate, Moves.Raw> = runCatching {
        val f = File(ctx.filesDir, FILE); if (!f.exists()) return emptyMap()
        val o = JSONObject(f.readText())
        o.keys().asSequence().associate { k ->
            val x = o.getJSONObject(k); val h = x.getJSONArray("h"); val w = x.getJSONArray("w")
            LocalDate.parse(k) to Moves.Raw((0..23).map { h.getInt(it) }, (0 until w.length() / 2).map { w.getInt(it * 2) to w.getInt(it * 2 + 1) }, x.optInt("l"))
        }
    }.getOrDefault(emptyMap())

    /** Adds what a read brought. A day read again replaces the old one. */
    @Synchronized fun add(ctx: Context, t: Map<LocalDate, WalkSplit.Timeline>, today: LocalDate = LocalDate.now()) {
        if (t.isEmpty()) return
        val all = raws(ctx).filterKeys { it.isAfter(today.minusDays(KEEP)) } + t.mapValues { Moves.raw(it.value) }
        val o = JSONObject()
        for ((d, r) in all) o.put(d.toString(), JSONObject().put("h", JSONArray(r.steps)).put("w", JSONArray(r.walks.flatMap { listOf(it.first, it.second) })).put("l", r.last))
        val f = File(ctx.filesDir, FILE); val tmp = File(f.path + ".tmp"); tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) { f.writeText(o.toString()); tmp.delete() }
    }

    /** Runs, rides, gym sessions and the rest of each day, in minutes of the day: from intervals.icu, and Hevy's sessions. */
    private fun busy(ctx: Context, zone: ZoneId): Map<LocalDate, List<Pair<Int, Int>>> {
        val out = HashMap<LocalDate, MutableList<Pair<Int, Int>>>()
        fun put(d: LocalDate, a: Int, sec: Int) { if (sec in 60..(20 * 3600)) out.getOrPut(d) { ArrayList() } += a to min(a + (sec + 59) / 60, 1440) }
        val hevy = runCatching { GymStore.hevyCached(ctx) }.getOrDefault(emptyList()); val lifted = hevy.mapNotNull { it.date(zone) }.toSet()
        // walks are in the steps already, and may have been added from them; Hevy has a gym session's real time
        for (x in RunStore.acts(ctx).values) runCatching { if (x.start.length >= 16 && !x.isWalk && !(GymHr.isGymType(x.type) && LocalDate.parse(x.date) in lifted)) put(LocalDate.parse(x.date), LocalTime.parse(x.start.substring(11, 16)).let { it.hour * 60 + it.minute }, x.sec) }
        for (w in hevy) {
            val s = w.start ?: continue; val e = w.end ?: continue; val z = s.atZone(zone)
            put(z.toLocalDate(), z.hour * 60 + z.minute, java.time.Duration.between(s, e).seconds.toInt())
        }
        return out
    }

    /** Hours of a flight day that aren't judged: from leaving for the airport until the flight lands (or for the rest of the day without an arrival). */
    fun flightHours(ctx: Context, d: LocalDate): Set<Int> = runCatching {
        val to = TravelStore.trip(ctx)?.moveDest(d)?.takeIf { it.kind == Travel.Kind.FLIGHT } ?: return emptySet()
        val dep = Travel.minuteOf(to.depart) ?: return emptySet()
        val leave = RunWindows.flightPre(ctx, d)?.let { FlightDay.times(dep, it).leave } ?: (dep - FlightDay.AIRPORT_MIN)
        free(leave.coerceAtLeast(0), Travel.minuteOf(to.arrive)?.takeIf { it > dep })
    }.getOrDefault(emptySet())
    fun free(leave: Int, arrive: Int?): Set<Int> = ((leave / 60)..(((arrive ?: 1440) - 1) / 60)).filter { it in 0..23 }.toSet()

    fun dayBeforeRace(ctx: Context, d: LocalDate): Boolean = runCatching { Prefs.snapshot(ctx)?.let { s -> PhaseStore.races(ctx, s).any { it.date == d.plusDays(1) } } ?: false }.getOrDefault(false)

    /** Every day whose steps were read, with its waking hours, activities and what makes it a different day. */
    fun days(ctx: Context): Map<LocalDate, Moves.Day> {
        val raws = raws(ctx); if (raws.isEmpty()) return emptyMap()
        val zone = ZoneId.systemDefault(); val b = runCatching { busy(ctx, zone) }.getOrDefault(emptyMap()); val n = SleepNights.load(ctx)
        val races = runCatching { Prefs.snapshot(ctx)?.let { s -> PhaseStore.races(ctx, s).map { it.date } } }.getOrNull().orEmpty().toSet() +
            RunStore.acts(ctx).values.filter { it.race }.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }
        val trip = runCatching { TravelStore.trip(ctx) }.getOrNull()
        return raws.mapValues { (d, r) ->
            Moves.Day(r, Moves.startOf(n[d]?.wake, r), b[d].orEmpty(), if (trip != null && d in trip.start..trip.end) flightHours(ctx, d) else emptySet(), d.plusDays(1) in races)
        }
    }
}
