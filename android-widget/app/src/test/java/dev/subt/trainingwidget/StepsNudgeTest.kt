package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class StepsNudgeTest {
    private val now = LocalDateTime.of(2025, 3, 4, 19, 30)

    @Test fun oldCountAsksForASync() {
        val n = StepsNudge.of(120, true, now.minusMinutes(200), now, 210)!!
        assertTrue(n.sync)
        assertEquals("Steps last updated 16:10", n.title)
        assertFalse(n.text.contains("120"))
    }

    @Test fun freshCountGivesTheNumber() {
        val n = StepsNudge.of(14_500, true, now.minusMinutes(20), now, 210)!!
        assertFalse(n.sync)
        assertEquals("5,500 steps to 20k", n.title)
        assertTrue(n.text.startsWith("14,500 non-running steps so far today."))
    }

    @Test fun quietWhenTheEveningIsTooShortOrDone() {
        assertNull(StepsNudge.of(9_000, false, now.minusMinutes(5), now, 60))     // 100 min of walking, 60 left
        assertNull(StepsNudge.of(20_000, false, now.minusMinutes(500), now, 210))
        assertEquals("1,100 steps to 20k", StepsNudge.of(18_900, false, null, now, 10)!!.title)
    }

    @Test fun quietWhenItIsMoreThanOneLongWalk() {
        assertNull(StepsNudge.of(9_000, false, now.minusMinutes(5), now, 210))      // 100 min
        assertEquals("9,900 steps to 20k", StepsNudge.of(10_100, false, now.minusMinutes(5), now, 210)!!.title)   // 90 min
    }

    @Test fun timeLeft() {
        assertEquals(210, StepsNudge.until(19 * 60 + 30, 23 * 60))
        assertEquals(270, StepsNudge.until(19 * 60 + 30, null))
        assertEquals(270, StepsNudge.until(19 * 60 + 30, 60))   // quiet hours after midnight
    }
}
