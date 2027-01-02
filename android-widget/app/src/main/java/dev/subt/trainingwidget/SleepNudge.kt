package dev.subt.trainingwidget

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Bedtime reminders the night before an early run: 21:00, 22:00, 23:00, 00:00 and 01:00, when tomorrow's best (or any suitable) run window
 * starts before 10:00, tomorrow is a time trial / CP test / race, tomorrow is a double day (the first run has to be in the morning), or a
 * race is within the next 5 days (taper). They stop for the night when the phone's Sleep / Bedtime mode turns on Do not disturb, or on
 * "In bed ✓" / "Not tonight". Times: wake = run start − 45 min, lights out = wake − 8 h.
 */
object SleepNudge {
    private const val CHANNEL = "sleep_nudge"
    private const val NOTE_ID = 150
    private const val REQ = 4150
    const val ACTION_FIRE = "dev.subt.trainingwidget.sleep.FIRE"
    const val ACTION_BED = "dev.subt.trainingwidget.sleep.BED"
    val SLOTS = listOf(LocalTime.of(21, 0), LocalTime.of(22, 0), LocalTime.of(23, 0), LocalTime.of(0, 0), LocalTime.of(1, 0))
    const val WAKE_BEFORE_MIN = 45
    const val SLEEP_HOURS = 8

    /** Why tomorrow needs an early night, and the planned start (minutes after midnight) if a morning window is known. */
    data class Why(val lines: List<String>, val runName: String, val startMin: Int?, val kind: String, /** A race ahead and no run tomorrow: "Example Half is in 3 days". */ val race: String? = null)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("sleep_nudge", Context.MODE_PRIVATE)

    /** The night a reminder at [t] belongs to: 21:00–23:59 is that day's night, 00:00–01:59 the previous day's. */
    fun nightOf(t: LocalDateTime): LocalDate = if (t.hour < 3) t.toLocalDate().minusDays(1) else t.toLocalDate()

    fun why(ctx: Context, tomorrow: LocalDate): Why? {
        val s = Prefs.snapshot(ctx) ?: return null
        val runs = s.week.filter { it.date == tomorrow.toString() && it.type.contains("Run", true) && it.status != WorkoutStatus.DONE }
        val races = runCatching { PhaseStore.races(ctx, s) }.getOrDefault(emptyList())
        val raceSoon = races.firstOrNull { !it.date.isBefore(tomorrow) && !it.date.isAfter(tomorrow.plusDays(4)) }
        if (runs.isEmpty() && raceSoon == null) return null
        // sleep trending low: last 7 nights' average under 7 h, or 30 min+ under the 30-night average
        val nights = s.days.mapNotNull { it.sleepSecs?.takeIf { v -> v > 3600 } }
        val avg7 = nights.takeLast(7).takeIf { it.size >= 4 }?.average()
        val avg30 = nights.takeLast(30).takeIf { it.size >= 14 }?.average()
        val sleepLow = avg7 != null && (avg7 < 7 * 3600 || (avg30 != null && avg30 - avg7 >= 30 * 60))
        val main = runs.maxByOrNull { it.plannedLoad.takeIf { l -> l > 0 } ?: it.load }
        val zone = ZoneId.systemDefault()
        val win = runCatching { RunWindows.plan(ctx, tomorrow) }.getOrNull()
        val start = (win?.best ?: win?.window)?.start
        val startMin = start?.let { Instant.ofEpochSecond(it).atZone(zone).toLocalTime() }?.let { it.hour * 60 + it.minute }?.takeIf { it < 10 * 60 && runs.isNotEmpty() }
        val raceIn = raceSoon?.let { java.time.temporal.ChronoUnit.DAYS.between(tomorrow.minusDays(1), it.date).toInt() }   // from tonight, also after midnight
        val tt = main != null && (main.status == WorkoutStatus.RACE || Streaks.isTtName(main.name) || Regex("""\bcpt?\b|cp ?test|time trial""", RegexOption.IGNORE_CASE).containsMatchIn(main.name))
        val double = runs.size >= 2
        val lines = ArrayList<String>()
        if (startMin != null) lines += "the best window is early"
        if (tt) lines += "it's a time trial"
        if (double) lines += "it's a double day"
        if (sleepLow && runs.isNotEmpty()) lines += "your sleep has been short this week"
        if (raceSoon != null) lines += if (raceIn == 1) "race tomorrow" else "race in $raceIn days"
        if (lines.isEmpty()) return null
        val kind = when { raceSoon != null && raceSoon.date == tomorrow -> "race"; tt -> "tt"; double -> "double"; raceSoon != null -> "taper"; startMin == null && sleepLow -> "sleep"; else -> "early" }
        return Why(lines, main?.name ?: raceSoon?.name ?: "your run", startMin, kind,
            raceSoon?.takeIf { runs.isEmpty() }?.let { "${it.name} is " + if (raceIn == 1) "tomorrow" else "in $raceIn days" })
    }

    private fun hm(min: Int): String { val m = ((min % 1440) + 1440) % 1440; return "%02d:%02d".format(m / 60, m % 60) }
    private fun hours(min: Int): String { val m = min.coerceAtLeast(0); return "${m / 60} h" + if (m % 60 >= 5) " ${m % 60}" else "" }

    /** Title and text for the reminder at [slot] (0..4), given [w] and the time now. */
    fun text(w: Why, slot: Int, now: LocalTime): Pair<String, String> {
        val run = w.runName
        val lead = when (w.kind) {
            "race" -> "Race tomorrow"
            "tt" -> "Time trial tomorrow"
            "double" -> "Double day tomorrow"
            "taper" -> "Taper: sleep is training"
            "sleep" -> "Sleep has been short this week"
            else -> "Early run tomorrow"
        }
        // no run tomorrow: only the race and its real day, never "tomorrow" for a race later in the week
        w.race?.let { r -> return when (slot) {
            0 -> lead to "$r. Start winding down now."
            1 -> "Bed soon" to "$r. An early night helps now."
            2 -> "Still up?" to "$r. Bed now."
            3 -> "Midnight" to "$r. Sleep now, it still counts."
            else -> "Last call" to "Phone down. $r."
        } }
        val st = w.startMin ?: return when (slot) {
            0 -> lead to "$run. Get the run in early: start winding down now." + if (w.kind == "double") " The first run has to be in the morning." else ""
            1 -> "Bed soon" to "An early night gets $run done in the morning."
            2 -> "Still up?" to "$run tomorrow. Bed now."
            3 -> "Midnight" to "Sleep now and the morning run still happens."
            else -> "Last call" to "Phone down. $run in the morning."
        }
        val wake = st - WAKE_BEFORE_MIN
        val bed = wake - SLEEP_HOURS * 60
        val nowMin = now.hour * 60 + now.minute
        val left = ((wake - nowMin) % 1440 + 1440) % 1440
        return when (slot) {
            0 -> lead to "$run at ${hm(st)} (best window). Lights out by ${hm(bed)} for $SLEEP_HOURS h. Start winding down." + if (w.kind == "double") " The first run has to be in the morning." else ""
            1 -> "Bed soon" to "Bed now gets you ${hours(left)} before tomorrow's ${hm(st)} run."
            2 -> "Still up?" to "${hm(st)} run tomorrow. Bed now for ${hours(left)}."
            3 -> "Midnight" to "Sleep now and you still get ${hours(left)} before the run."
            else -> "Last call" to "${hours(left)} left before your ${hm(st)} run. Phone down."
        }
    }

    /** Do not disturb is on (the phone's Sleep / Bedtime mode turns it on): no more reminders tonight. */
    private fun sleeping(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter?.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
    }.getOrNull() == true

    private fun stoppedFor(ctx: Context, night: LocalDate) = sp(ctx).getBoolean("stop_$night", false)
    fun stopTonight(ctx: Context) {
        val night = nightOf(LocalDateTime.now())
        sp(ctx).edit().putBoolean("stop_$night", true).apply()
        runCatching { NoticeState.answered(ctx, "bedtime"); ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID); NoticeOrder.fold(ctx) }
        schedule(ctx)
    }

    /** The next reminder time from [now] (the five slots of tonight / the coming night). */
    fun nextSlot(now: LocalDateTime): Pair<LocalDateTime, Int> {
        val night = if (now.hour < 3) now.toLocalDate().minusDays(1) else now.toLocalDate()
        for (n in listOf(night, night.plusDays(1))) for ((i, t) in SLOTS.withIndex()) {
            val at = if (t.hour < 3) n.plusDays(1).atTime(t) else n.atTime(t)
            if (at.isAfter(now)) return at to i
        }
        return night.plusDays(1).atTime(SLOTS[0]) to 0
    }

    private fun pi(ctx: Context, action: String, req: Int) = PendingIntent.getBroadcast(ctx, req,
        Intent(ctx, SleepNudgeReceiver::class.java).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Sets the alarm for the next slot (idempotent; called from the app, the run-window worker and after each reminder). */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val (at, _) = nextSlot(LocalDateTime.now())
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val p = pi(ctx, ACTION_FIRE, REQ)
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p) }.onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p) }
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p)
    }

    /** An alarm went off: post the reminder for this slot if tomorrow needs an early night and you're not asleep yet. */
    fun fire(ctx: Context) {
        val now = LocalDateTime.now()
        val slot = SLOTS.indexOfFirst { kotlin.math.abs(java.time.Duration.between(now.toLocalTime(), it).toMinutes()) <= 20 ||
            kotlin.math.abs(java.time.Duration.between(now.toLocalTime(), it).toMinutes()) >= 1420 }
        val night = nightOf(now)
        try {
            if (slot < 0 || stoppedFor(ctx, night) || sleeping(ctx)) return
            val w = why(ctx, night.plusDays(1)) ?: return
            val (title, text) = text(w, slot, now.toLocalTime())
            post(ctx, title, text)
            DebugLog.decision(ctx, "sleep nudge $slot for $night: ${w.lines.joinToString()}")
        } finally { schedule(ctx) }
    }

    private fun post(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        runCatching { Notifier.ensureChannels(ctx) }   // the 15 categories (this one keeps its id)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bedtime before an early run", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, REQ + 3, Intent(ctx, MainActivity::class.java).putExtra(NoticeOrder.EXTRA, NOTE_ID).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(ctx))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "In bed ✓", pi(ctx, ACTION_BED, REQ + 1)).build())
            .addAction(Notification.Action.Builder(null, "Not tonight", pi(ctx, ACTION_BED, REQ + 2)).build())
        runCatching { if (!NoticeOrder.send(ctx, NOTE_ID, b)) return }.onSuccess { NotifyLog.add(ctx, NOTE_ID, title, text, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")) }
    }
}

class SleepNudgeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.action) {
            SleepNudge.ACTION_BED -> runCatching { SleepNudge.stopTonight(ctx) }
            else -> runCatching { SleepNudge.fire(ctx) }
        }
    }
}
