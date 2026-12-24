package dev.subt.trainingwidget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Today gym card must not refresh and redraw in a loop while refreshes keep failing. */
class GymAutoRefreshTest {
    private val now = 1_000_000_000L

    @Test fun waitsAfterAFailedTry() {
        assertTrue(GymSync.autoDue(true, 0L, now))
        assertFalse(GymSync.autoDue(true, now, now))
        assertFalse(GymSync.autoDue(true, now - 119_000, now))
        assertTrue(GymSync.autoDue(true, now - 120_000, now))
    }

    @Test fun freshDataNeverRefreshesAndAClockSetBackDoesNotBlock() {
        assertFalse(GymSync.autoDue(false, 0L, now))
        assertTrue(GymSync.autoDue(true, now + 3_600_000, now))
    }
}
