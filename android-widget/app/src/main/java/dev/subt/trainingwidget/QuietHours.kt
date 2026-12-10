package dev.subt.trainingwidget

import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Quiet hours: no background refresh from 23:00 until 06:00 local time. A scheduled refresh that lands in that window is skipped,
 * and the first refresh of the day is at 06:00 so mornings are fresh. Refreshes the user asks for (opening the app, tapping
 * refresh, undo and other taps) always run, and so does the 19:00 bike rule ([BikeDrop], which only ever acts from 19:00). Pure; no Android.
 */
object QuietHours {
    const val FROM_HOUR = 23
    const val TO_HOUR = 6

    /** True from 23:00 up to (not including) 06:00. */
    fun isQuiet(t: LocalTime): Boolean = t.hour >= FROM_HOUR || t.hour < TO_HOUR

    fun isQuiet(t: LocalDateTime): Boolean = isQuiet(t.toLocalTime())

    /** [t] itself when it is outside quiet hours, else the next 06:00 (this morning's after midnight, tomorrow's after 23:00). */
    fun nextAllowed(t: LocalDateTime): LocalDateTime = when {
        !isQuiet(t) -> t
        t.hour >= FROM_HOUR -> t.toLocalDate().plusDays(1).atTime(TO_HOUR, 0)
        else -> t.toLocalDate().atTime(TO_HOUR, 0)
    }

    /** A time of day for an alarm: moved to 06:00 when it falls in quiet hours. */
    fun shift(t: LocalTime): LocalTime = if (isQuiet(t)) LocalTime.of(TO_HOUR, 0) else t

    /** Should a refresh that was not asked for by the user run at [now]? */
    fun backgroundMayRun(now: LocalDateTime = LocalDateTime.now()): Boolean = !isQuiet(now)
}
