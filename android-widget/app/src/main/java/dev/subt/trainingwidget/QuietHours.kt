package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Quiet hours: no background refresh and no notices of the app's own accord, 23:00 to 06:00 local time unless you set other times
 * (Settings › Notifications & refresh). A scheduled refresh that lands in that window is skipped, and the first refresh of the day is
 * when they end, so mornings are fresh. Refreshes the user asks for (opening the app, tapping refresh, undo and other taps) always run,
 * and so does the 19:00 bike rule ([BikeDrop], which only ever acts from 19:00). Bedtime reminders and race morning have their own times.
 */
object QuietHours {
    const val FROM_HOUR = 23
    const val TO_HOUR = 6

    /** When they start and end, minutes of the day; the same time twice means none. */
    @Volatile var from = FROM_HOUR * 60; private set
    @Volatile var to = TO_HOUR * 60; private set
    val none: Boolean get() = from == to
    /** True when they run past midnight, as 23:00 to 06:00 does. */
    val overnight: Boolean get() = from > to

    fun set(fromMin: Int, toMin: Int) { from = fromMin.coerceIn(0, 1439); to = toMin.coerceIn(0, 1439) }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    /** Takes your times from this phone's settings; called when the app or one of its jobs starts. */
    fun load(ctx: Context) = sp(ctx).let { set(it.getInt("quiet_from", FROM_HOUR * 60), it.getInt("quiet_to", TO_HOUR * 60)) }
    fun save(ctx: Context, fromMin: Int, toMin: Int) {
        set(fromMin, toMin)
        sp(ctx).edit().putInt("quiet_from", from).putInt("quiet_to", to).apply()
    }

    private fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)
    /** "23:00 to 06:00", or "none". */
    fun text(): String = if (none) "none" else "${hm(from)} to ${hm(to)}"

    fun isQuiet(min: Int): Boolean = when { none -> false; overnight -> min >= from || min < to; else -> min in from until to }

    /** True from the start up to (not including) the end. */
    fun isQuiet(t: LocalTime): Boolean = isQuiet(t.hour * 60 + t.minute)

    fun isQuiet(t: LocalDateTime): Boolean = isQuiet(t.toLocalTime())

    /** [t] itself when it is outside quiet hours, else when they next end (06:00: this morning's after midnight, tomorrow's after 23:00). */
    fun nextAllowed(t: LocalDateTime): LocalDateTime {
        if (!isQuiet(t)) return t
        val end = t.toLocalDate().atTime(to / 60, to % 60)
        return if (end.isAfter(t)) end else end.plusDays(1)
    }

    /** A time of day for an alarm: moved to the end of quiet hours when it falls in them. */
    fun shift(t: LocalTime): LocalTime = if (isQuiet(t)) LocalTime.of(to / 60, to % 60) else t

    /** The first refresh of the day: when quiet hours end (06:00 without any). */
    fun firstRefresh(): LocalTime = if (none) LocalTime.of(TO_HOUR, 0) else LocalTime.of(to / 60, to % 60)

    /** Should a refresh that was not asked for by the user run at [now]? */
    fun backgroundMayRun(now: LocalDateTime = LocalDateTime.now()): Boolean = !isQuiet(now)
}
