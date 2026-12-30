package dev.subt.trainingwidget

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The evening "steps to 20k" notice on travel days, pure. The count comes from the watch by way of intervals.icu, so it can be hours old:
 * then the notice says so and gives no number to go. More than [MAX_WALK_MIN] minutes of walking to go, or too little of the evening left for it: no notice.
 */
object StepsNudge {
    /** A count older than this is not used for "steps to go". */
    const val OLD_MIN = 120L
    /** More walking than this to reach the line: no notice. */
    const val MAX_WALK_MIN = 90

    /** [sync]: it asks for a sync instead of giving a number (the number may still follow once the count is new). */
    data class Note(val title: String, val text: String, val sync: Boolean)

    /** [countAt]: when the count last changed (null = not known, the count is used); [untilMin]: minutes left before quiet hours or midnight. */
    fun of(steps: Int, nonRun: Boolean, countAt: LocalDateTime?, now: LocalDateTime, untilMin: Int): Note? {
        val togo = Steps.TRAVEL_LINE - steps
        if (togo <= 0) return null
        if (countAt != null && java.time.Duration.between(countAt, now).toMinutes() > OLD_MIN) {
            val at = countAt.format(DateTimeFormatter.ofPattern("HH:mm"))
            return Note("Steps last updated $at", "Too old to say how far you are from 20k. Sync your watch in Garmin Connect, then refresh Today.", true)
        }
        val walk = togo / ProxyWalk.STEPS_PER_MIN
        if (walk > minOf(untilMin, MAX_WALK_MIN)) return null
        return Note("${Steps.fmt(togo)} steps to 20k", "${Steps.fmt(steps)}${if (nonRun) " non-running steps" else ""} so far today. About ${Fmt.dur(walk)} of walking.", false)
    }

    /** Minutes from [nowMin] to the start of quiet hours ([quietFrom], null = none) or midnight, whichever is first. */
    fun until(nowMin: Int, quietFrom: Int?): Int = (quietFrom?.takeIf { it > nowMin } ?: 1440) - nowMin
}
