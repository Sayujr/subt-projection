package dev.subt.trainingwidget

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The day's messages for the watch, sent ahead with their times, so the right one shows when the phone is away. Each shows from one minute of
 * the day to another; the lowest [Msg.rank] wins. The watch itself adds the walk that is due and hides run and gym once they are recorded.
 */
object WatchDay {
    /** [glance]: from this minute also on the glance, only just before it matters. */
    data class Msg(val from: Int, val to: Int, val rank: Int, val text: String, val color: Int, val topic: String, val glance: Int? = null)

    const val RUN = 0xFFB43A
    const val GYM = 0xFF5A52
    const val BED = 0xB060FF
    const val WEIGH = 0x5B9BFF
    const val FOOD = 0xB7FF00
    const val PLAN = 0x8A93A6
    /** The last call for a run comes this long before its window closes, or earlier for a longer run. */
    const val LAST = 90

    /** What today holds. Times are minutes of the day. */
    data class In(
        val leaveBy: Int? = null, /** Start of the next run when the watch is too low for it. */ val chargeBy: Int? = null,
        val run: String? = null, val runMin: Int = 0, val windows: List<Pair<Int, Int>> = emptyList(),
        val gym: String? = null, val closes: Int? = null, val gymLeave: Int? = null,
        /** When to be in bed, on a night that matters; 1440 and more is after midnight. */ val bed: Int? = null,
        val weighFrom: Int? = null, val closeFrom: Int? = null,
    )

    fun hm(m: Int) = Moves.hm(Math.floorMod(m, 1440))

    /** Two deadlines on the same day: the one that runs out first comes first. */
    fun list(i: In): List<Msg> {
        val out = ArrayList<Msg>()
        fun add(from: Int, to: Int, rank: Int, t: String, c: Int, topic: String, glance: Int? = null) { val a = from.coerceAtLeast(0); val b = to.coerceAtMost(1440); if (b > a) out += Msg(a, b, rank, t, c, topic, glance?.coerceIn(a, b)) }
        i.leaveBy?.let { add(it - 180, it, 1, "Leave by ${hm(it)}", RUN, "trip", it - 60) }
        i.chargeBy?.let { add(it - 180, it, 1, "Charge before your run", RUN, "battery", it - 60) }
        val due = ArrayList<Msg>()
        if (i.run != null) for ((a, b) in i.windows.sortedBy { it.first }) {
            // no longer said once the run doesn't fit before the end
            val end = b - i.runMin; val call = (b - maxOf(LAST, i.runMin + 30)).coerceAtLeast(a)
            if (end <= a) continue
            if (call > a - 60) due += Msg(a - 60, call, 2, "Run ${hm(a)}-${hm(b)}", RUN, "run")
            if (end > call) due += Msg(call, end, 2, "Run by ${hm(b)}", RUN, "run", maxOf(call, end - 60))
        }
        if (i.gym != null && i.closes != null && i.gymLeave != null) due += Msg(i.gymLeave - 180, i.gymLeave, 2, "Gym closes ${hm(i.closes)}", GYM, "gym", i.gymLeave - 60)
        for (m in due.sortedBy { it.to }) add(m.from, m.to, m.rank, m.text, m.color, m.topic, m.glance)
        i.bed?.let { add(it - 30, it + 30, 3, "Bed by ${hm(it)}", BED, "bed", it - 30) }
        i.weighFrom?.let { add(it, 12 * 60, 4, "Weigh in", WEIGH, "weigh") }
        i.closeFrom?.let { add(it, 1440, 4, "Close your food day", FOOD, "food") }
        i.run?.let { add(0, 1440, 6, "Today: $it", PLAN, "run") }
        i.gym?.let { add(0, 1440, 6, "Today: gym", PLAN, "gym") }
        return out
    }

    /** A run's name short enough for the slot: "SubT 3x10" stays, a long one is cut at a word. */
    fun short(name: String, max: Int = 14): String {
        val n = WatchGoals.plain(name.replace("′", "'")); if (n.length <= max) return n
        return n.take(max + 1).substringBeforeLast(' ', n.take(max)).trimEnd(' ', '-', ',', ':', '+')
    }

    fun of(ctx: Context, today: LocalDate = LocalDate.now()): List<Msg> = list(read(ctx, today))

    fun read(ctx: Context, today: LocalDate): In {
        val zone = ZoneId.systemDefault(); val from = today.atStartOfDay(zone).toEpochSecond()
        fun min(sec: Long) = Instant.ofEpochSecond(sec).atZone(zone).let { z -> if (z.toLocalDate().isAfter(today)) 1440 else if (sec < from) 0 else z.hour * 60 + z.minute }
        fun <T> safe(f: () -> T?): T? = runCatching(f).getOrNull()
        val away = safe { TravelStore.isTravelling(ctx) } == true
        val leave = safe {
            val to = TravelStore.trip(ctx)?.moveDest(today)?.takeIf { it.kind == Travel.Kind.FLIGHT }; val dep = to?.let { Travel.minuteOf(it.depart) }
            if (dep == null) null else RunWindows.flightPre(ctx, today)?.let { FlightDay.times(dep, it).leave }
        }
        val charge = safe { DeviceData.next(ctx)?.let { n -> Instant.ofEpochSecond(n.start).atZone(zone) }?.takeIf { it.toLocalDate() == today && DeviceData.low(ctx).any { l -> l.what == "watch" } }?.let { it.hour * 60 + it.minute } }
        val p = safe { RunWindows.plan(ctx, today) }; val run = Weather.runOf(RunWindows.weekRuns(ctx), today.toString()).takeIf { it.planned && !it.done }
        val g = safe { GymDay.state(ctx) }?.takeIf { it.gymDay && !it.done }
        val hours = if (g == null || away || safe { GymHours.Store.needsSetup(ctx) } != false) null else safe {
            val cfg = GymHours.Store.config(ctx); val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(ctx), today)
            GymHours.hoursFor(cfg, gym, today).takeIf { !it.isClosed }?.let { it.close to GymHours.leaveBy(it.close, cfg.travelMin(gym)) }
        }
        val bed = safe {
            SleepNudge.why(ctx, today.plusDays(1))?.takeIf { it.kind != "taper" || it.startMin != null }?.let { w ->
                w.startMin?.let { 1440 + it - SleepNudge.WAKE_BEFORE_MIN - SleepNudge.SLEEP_HOURS * 60 } ?: GoalsStore.bedGoal(ctx)?.let { 18 * 60 + it } }
        }
        val N = NotifySettings; val food = safe { FoodStore.ever(ctx) } == true
        val weigh = N.cat("food_weigh").takeIf { food && !away && N.isOn(ctx, it) && safe { FoodWeeks.weighDue(FoodAlerts.weigh(ctx), today, FoodAlerts.last(ctx, FoodUi.load(ctx).figures)) } == true }
        val close = N.cat("food_close").takeIf { food && N.isOn(ctx, it) && safe { FoodAlerts.closed(ctx, today) } == false }
        return In(leave, charge, run?.let { short(it.name) }, run?.minutes ?: 0, if (p == null || p.noData) emptyList() else p.windows.map { min(it.start) to min(it.end) },
            g?.let { "gym" }, hours?.first, hours?.second, bed, weigh?.let { N.time(ctx, it) }, close?.let { N.time(ctx, it) })
    }
}
