package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Plain JUnit: the pure rules behind the Today tab's add actions and the gym card's opening time. */
class AddTodayTest {
    @Test fun bikeOptionsAndText() {
        assertEquals(listOf(30, 45, 60), SessionRules.ADD_BIKE_MINUTES)
        assertEquals("- 45m 55-65%\n\nnote", SessionRules.bikeDoc(45, "note"))
        assertEquals("1h00", Fmt.dur(60))
        assertEquals("45m", Fmt.dur(45))
    }

    @Test fun opensTextOnlyBeforeOpening() {
        assertEquals("Opens 06:00", SessionRules.opensText(5 * 60 + 30, 6 * 60, false))
        assertNull(SessionRules.opensText(6 * 60, 6 * 60, false))
        assertNull(SessionRules.opensText(9 * 60, 6 * 60, false))
        assertNull(SessionRules.opensText(5 * 60, 6 * 60, true))
    }
}
