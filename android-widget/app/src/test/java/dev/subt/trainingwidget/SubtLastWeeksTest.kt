package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The SubT analysis page says "last 5 weeks": only those days may count, whatever the saved list holds. */
class SubtLastWeeksTest {
    private val today = LocalDate.of(2026, 3, 10)
    private fun rep(daysAgo: Long) = SubtRep("i$daysAgo", today.minusDays(daysAgo).toString(), "Reps", 1, 360, 4.0, 160.0, 168.0, 300.0)

    @Test fun keepsExactlyThirtyFiveDays() {
        val all = listOf(500L, 36L, 35L, 34L, 7L, 0L).map { rep(it) }
        assertEquals(listOf("i34", "i7", "i0"), SubtRep.lastWeeks(all, today, 5).map { it.activityId })
    }

    @Test fun emptyWhenEverythingIsOlder() = assertTrue(SubtRep.lastWeeks(listOf(rep(60), rep(400)), today, 5).isEmpty())
}
