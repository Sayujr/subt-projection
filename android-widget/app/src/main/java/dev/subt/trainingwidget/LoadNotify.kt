package dev.subt.trainingwidget

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The pure rules of the running-load notifications (tested): Wednesday pace, the Friday gap, the fitness trend. */
object LoadRules {
    class Pace(val title: String, val body: String)

    /** Load done so far this week against the plan for the same days; null when the plan so far is too small to judge. */
    fun pace(done: Int, planned: Int): Pace? {
        if (planned < 30) return null
        val pct = (done * 100.0 / planned).roundToInt()
        val body = when {
            pct >= 115 -> "Ahead of plan: keep the easy days easy."
            pct >= 95 -> "On track: the rest of the week is as planned."
            pct >= 80 -> "A little behind: the rest of the week can absorb it."
            else -> "Behind plan: if it is still short on Friday you'll get a one-tap easy run to add."
        }
        return Pace("Load pace: $done of $planned planned so far ($pct%)", body)
    }

    /** What the week will fall short of its plan by, if everything left is done: planned − (done + still planned from today). */
    fun gap(weekPlanned: Int, doneTotal: Int, remainingPlanned: Int): Int = (weekPlanned - (doneTotal + remainingPlanned)).coerceAtLeast(0)

    /** A gap of 20 or 10% of the week, whichever is larger, is worth a notice. */
    fun gapMatters(gap: Int, weekPlanned: Int) = gap >= maxOf(20, (weekPlanned * 0.10).roundToInt())

    /** Minutes of easy running that cover [gap] at [perMin] load per minute, in 5s, 20 to 60. */
    fun easyMinutes(gap: Int, perMin: Double): Int = (ceil(gap / perMin.coerceAtLeast(0.2) / 5.0).toInt() * 5).coerceIn(20, 60)

    /**
     * The most recent A / B / C race whose taper or recovery (the same windows the streaks use) falls inside [from]..[to]; null when none.
     * [taper] / [recovery] say which of the two the window covers.
     */
    class RaceWindow(val race: Streaks.RaceRef, val taper: Boolean, val recovery: Boolean)

    fun raceWindow(races: List<Streaks.RaceRef>, from: LocalDate, to: LocalDate): RaceWindow? =
        races.filter { it.category.startsWith("RACE") }.sortedByDescending { it.date }.firstNotNullOfOrNull { r ->
            val taper = Streaks.taperDays(r.category)
            val recov = Streaks.recoveryDays(r.category).toLong()
            val taperOverlap = taper > 0 && !r.date.minusDays(taper).isAfter(to) && !r.date.minusDays(1).isBefore(from)
            val recoveryOverlap = !r.date.isAfter(to) && !r.date.plusDays(recov).isBefore(from)
            if (taperOverlap || recoveryOverlap) RaceWindow(r, taperOverlap, recoveryOverlap) else null
        }

    /** The healthy build is +2 to +4 Fitness per 28 days. A window with a race's taper or recovery says so instead of judging the change. */
    fun trend(delta: Double, since: LocalDate? = null, window: RaceWindow? = null): String {
        val d = String.format(java.util.Locale.US, "%+.1f", delta).replace("-", "−")
        if (window != null) {
            val part = when { window.taper && window.recovery -> "taper and recovery"; window.taper -> "taper"; else -> "recovery" }
            val from = since?.let { " since " + it.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)) } ?: " in 28 days"
            val verdict = if (delta < 0) "expected" else "no cause for concern"
            return "Fitness $d$from, through the ${window.race.name.take(30)} $part: $verdict"
        }
        return when {
            delta < 0 -> "Fitness $d in 28 days: it is slipping. A little more easy volume, steadily, turns it round."
            delta < 2.0 -> "Fitness $d in 28 days: below the +2…+4 build range. Room for a little more easy volume."
            delta <= 4.0 -> "Fitness $d in 28 days: right in the +2…+4 range."
            else -> "Fitness $d in 28 days: faster than +4. Watch the fatigue and keep the easy days easy."
        }
    }
}

/** Running-load notifications: Wednesday pace, the load gap on Friday (with a one-tap easy add), the fitness trend and the week outlook. */
object LoadNotify {
    private fun weekPlanned(s: Snapshot) = LoadFactors.sum(s.week) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }

    fun check(ctx: Context) {
        val N = NotifySettings
        if (!N.groupOn(ctx, N.G_LOAD)) return
        val s = Prefs.snapshot(ctx) ?: return
        val now = LocalTime.now()
        if (Weather.quiet(now.hour)) return
        val todayD = LocalDate.now()
        val today = todayD.toString()
        if (s.today != today) return
        val paused = N.pauseNearRace(ctx) && N.pausingRace(todayD, s.races) != null
        if (s.week.any { it.status == WorkoutStatus.RACE }) return   // race weeks follow their own rules

        // Wednesday: load so far against the plan up to yesterday
        val wed = N.cat("load_wed")
        if (N.isOn(ctx, wed) && todayD.dayOfWeek == DayOfWeek.WEDNESDAY && N.inWindow(now, N.time(ctx, wed), 8)) {
            val before = s.week.filter { it.date < today }
            val planned = LoadFactors.sum(before) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }
            val done = LoadFactors.sum(before.filter { it.status == WorkoutStatus.DONE })
            LoadRules.pace(done, planned)?.let { p -> Notifier.once(ctx, "load_wed", today) { Notifier.post(ctx, Notifier.DAILY, 70, p.title, p.body, "WEEK") } }
        }

        // Friday: a gap to plan, with an easy run to add in one tap
        val gapCat = N.cat("load_gap")
        if (N.isOn(ctx, gapCat) && !paused && todayD.dayOfWeek == DayOfWeek.FRIDAY && N.inWindow(now, N.time(ctx, gapCat), 8)) {
            val doneTotal = LoadFactors.sum(s.week.filter { it.status == WorkoutStatus.DONE })
            val remaining = LoadFactors.sum(s.week.filter { it.status != WorkoutStatus.DONE && it.date >= today })
            val planned = weekPlanned(s)
            val gap = LoadRules.gap(planned, doneTotal, remaining)
            if (LoadRules.gapMatters(gap, planned)) {
                val easy = s.week.filter { it.status == WorkoutStatus.DONE && it.type.contains("Run", true) && it.name.contains("easy", true) && it.seconds > 0 }
                val perMin = easy.takeIf { it.isNotEmpty() }?.let { e -> e.sumOf { it.load }.toDouble() / (e.sumOf { it.seconds } / 60.0) } ?: 0.75
                val minutes = LoadRules.easyMinutes(gap, perMin)
                val sun = todayD.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
                // the day for it: tomorrow, else Sunday; never on a long-run day, and never a second run on a trip or in a week that has its double
                val day = listOf(todayD.plusDays(1), sun).firstOrNull { d ->
                    !d.isAfter(sun) && s.week.none { it.date == d.toString() && it.status != WorkoutStatus.DONE && it.type.contains("Run", true) && it.seconds >= 75 * 60 } &&
                        (s.week.none { it.date == d.toString() && it.type.contains("Run", true) } || Doubles.blocked(ctx, d) == null)
                }
                val label = day?.dayOfWeek?.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH).orEmpty()
                val action = if (day != null && Prefs.credentials(ctx) != null) addAction(ctx, day, minutes, label) else null
                // Agree with the Week card: say when the streak is still safe despite the gap
                val safe = WeekOutlook.streakSafe(runCatching { Streaks.compute(ctx)?.let { WeekOutlook.compute(ctx, it) } }.getOrNull())
                Notifier.once(ctx, "load_gap", Gym.weekStart(todayD).toString()) {
                    Notifier.post(ctx, Notifier.DAILY, 71, "Week is $gap load short of plan" + if (safe) " · streak still safe" else "", if (day == null) "No day left for an extra run without a second double. It is fine to leave it." else "An easy $minutes min on $label would close it. Tap Add to put it in intervals.icu (you can undo it).", "WEEK", action)
                }
            }
        }

        // Mondays: fitness trend over 28 days
        val tr = N.cat("load_trend")
        if (N.isOn(ctx, tr) && !paused && todayD.dayOfWeek == DayOfWeek.MONDAY && N.inWindow(now, N.time(ctx, tr), 8)) {
            val byDate = s.days.associateBy { it.date }
            val a = byDate[today] ?: s.days.lastOrNull()
            val b = byDate[todayD.minusDays(28).toString()]
            if (a != null && b != null) {
                // The same race rules as the streaks: a window with a race's taper or recovery is not "slipping"
                val since = todayD.minusDays(28)
                val races = (Prefs.raceHistory(ctx)?.second.orEmpty().mapNotNull { r -> runCatching { Streaks.RaceRef(LocalDate.parse(r.date), r.category, r.name) }.getOrNull() } +
                    s.races.mapNotNull { r -> runCatching { Streaks.RaceRef(LocalDate.parse(r.date), r.category, r.name) }.getOrNull() }).distinctBy { it.date }
                val window = LoadRules.raceWindow(races, since, todayD)
                Notifier.once(ctx, "load_trend", today) { Notifier.post(ctx, Notifier.DAILY, 72, "Fitness trend", LoadRules.trend(a.ctl - b.ctl, since, window), "WEEK") }
            }
        }

        // Tuesday to Saturday evening: the week is at risk of failing the load rules
        val ol = N.cat("load_outlook")
        if (N.isOn(ctx, ol) && todayD.dayOfWeek.value in 2..6 && N.inWindow(now, N.time(ctx, ol), 4)) {
            val st = Streaks.compute(ctx)
            val res = st?.let { WeekOutlook.compute(ctx, it) }
            // Re-checked right now, the same call the Week card makes: never fires when the card says On track / Recovery
            if (WeekOutlook.shouldNotify(res) && res != null) {
                val fix = res.fix?.text
                Notifier.once(ctx, "load_outlook", Gym.weekStart(todayD).toString() + "|" + (fix ?: "")) {
                    Notifier.post(ctx, Notifier.DAILY, 73, "Week at risk" + (res.why?.let { ": $it" } ?: ""), fix ?: "Open the week to see options.", "STREAKS")
                }
            }
        }
    }

    private fun addAction(ctx: Context, day: LocalDate, minutes: Int, label: String): Notification.Action {
        val pi = PendingIntent.getBroadcast(
            ctx, 700 + day.dayOfWeek.value, Intent(ctx, LoadAddReceiver::class.java).putExtra("date", day.toString()).putExtra("min", minutes),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, "Add easy $minutes min $label", pi).build()
    }
}

/** One-tap "Add easy run" from the load-gap notification: the existing swap flow's AddEasy change, written to intervals.icu. */
class LoadAddReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val date = runCatching { LocalDate.parse(intent.getStringExtra("date")) }.getOrNull() ?: return
        val min = intent.getIntExtra("min", 30)
        // the notice goes away on the first tap, so a second tap can't add a second run
        ctx.getSystemService(android.app.NotificationManager::class.java).cancel(71)
        val pending = goAsync()
        Thread {
            var undo: String? = null
            val app = ctx.applicationContext
            val msg = runCatching { IcuWriteLock.hold {
                PreviewAsk.cannotAsk()
                // the day as it is in intervals.icu now
                val day = IcuApi(Prefs.credentials(app) ?: throw IllegalStateException("Connect intervals.icu first")).fetchEventsRaw(date, date)
                refuse(day)?.let { throw IllegalStateException(it) }
                if (day.any { it.optString("category") == "WORKOUT" && it.optString("type").contains("Run", true) }) Doubles.check(app, IcuApi(Prefs.credentials(app)!!), date)
                val opt = Swaps.Option("load-gap", "Easy $min min", emptyList(), listOf(Swaps.Change.AddEasy(date, min)), emptyList(), 0, 0.0)
                SwapFlow.apply(app, opt, "this week's load gap", null)
                undo = SwapFlow.undoRec(app)?.set?.let { "swap:$it" }
                "Added an easy $min min on ${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}"
            } }.getOrElse { "Couldn't add it: ${ErrText.shown("LoadNotify", it)}" }
            Notifier.post(ctx.applicationContext, Notifier.DAILY, PhaseNotify.LOAD_ADD_RESULT_ID, "Easy run", msg, "WEEK", undo = undo)
            pending.finish()
        }.start()
    }

    companion object {
        private val NAME = Swaps.Change.AddEasy(LocalDate.MIN, 0).name

        /** Why the easy run can't go on this day any more, from its events now; null when it can. Pure. */
        fun refuse(day: List<org.json.JSONObject>): String? = when {
            day.any { it.optString("category").startsWith("RACE") } -> "there is a race on that day"
            day.any { it.optString("name") == NAME && it.optString("description").contains("Added by Training Today") } -> "that day already has the easy run"
            else -> null
        }
    }
}
