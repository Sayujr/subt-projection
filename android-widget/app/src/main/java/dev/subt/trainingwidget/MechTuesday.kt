package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** Which Tuesday "Add to Tuesday" on the Mechanics page writes to. Pure (no Android). */
object MechTuesday {
    /** On a Tuesday with no way to tell whether the gym session is done, it counts as past from this hour. */
    const val CUTOFF_HOUR = 14

    /**
     * The coming Tuesday, or [today] when it is a Tuesday and today's gym session is still ahead. [doneToday]: a strength session is
     * already in intervals.icu for today (true), none is (false), or it can't be told (null, then [CUTOFF_HOUR] decides).
     */
    fun target(today: LocalDate, now: LocalTime, doneToday: Boolean?): LocalDate {
        val tue = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.TUESDAY))
        if (tue != today) return tue
        val past = doneToday ?: (now.hour >= CUTOFF_HOUR)
        return if (past) today.plusWeeks(1) else today
    }
}
