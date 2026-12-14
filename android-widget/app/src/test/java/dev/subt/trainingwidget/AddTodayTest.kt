package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Plain JUnit: the pure rules behind the Today tab's add actions and the gym card's opening time. */
class AddTodayTest {
    @Test fun bikeOptionsAndText() {
        assertEquals(listOf(10, 15, 20, 25, 30, 40, 50, 60), SessionRules.ADD_BIKE_MINUTES)
        assertEquals("6x\n- 5m 38-65% HR\n\nnote", SessionRules.bikeDoc(30, "note"))
        assertEquals("4x\n- 10m 38-65% HR\n\nnote", SessionRules.bikeDoc(40, "note"))
        assertEquals("2x\n- 5m 38-65% HR\n\nnote", SessionRules.bikeDoc(10, "note"))
        assertEquals("10'x6 Easy Bike @74-125BPM", SessionRules.bikeName(60))
        assertEquals("5'x4 Easy Bike @74-125BPM", SessionRules.bikeName(20))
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
