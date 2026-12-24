package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** Stryd CP alert and monthly mechanics report notice: pure rules, made-up numbers. */
class MechNotifyTest {
    @Test fun strydGapMustBeOverTen() {
        assertEquals(12, StrydCpAlert.gap(312.0, 300.0))
        assertNull("exactly 10 W is not over 10", StrydCpAlert.gap(310.0, 300.0))
        assertEquals(10, StrydCpAlert.gap(310.4, 300.0))
        assertNull("Stryd below yours", StrydCpAlert.gap(280.0, 300.0))
        assertNull("no Stryd value", StrydCpAlert.gap(null, 300.0))
        assertNull("no CP", StrydCpAlert.gap(312.0, null))
        assertNull("zero is no value", StrydCpAlert.gap(0.0, 300.0))
    }

    @Test fun strydOncePerValue() {
        assertEquals(15, StrydCpAlert.toAlert(315.0, 300.0, null))
        val key = StrydCpAlert.valueKey(315.0)
        assertNull("same value again: no second alert", StrydCpAlert.toAlert(315.0, 300.0, key))
        assertEquals("a new Stryd value alerts again", 18, StrydCpAlert.toAlert(318.0, 300.0, key))
        assertNull("new value under the threshold stays quiet", StrydCpAlert.toAlert(305.0, 300.0, key))
    }

    @Test fun strydLatestAndParse() {
        val rows = listOf("2026-03-01T07:00:00" to 300.0, "2026-03-05T07:00:00" to null, "2026-03-03T07:00:00" to 305.0)
        assertEquals(305.0, StrydCpAlert.latest(rows)!!, 0.001)
        assertNull(StrydCpAlert.latest(listOf("2026-03-01T07:00:00" to null)))
        assertEquals(301.5, StrydCpAlert.parse(301.5)!!, 0.001)
        assertEquals(301.0, StrydCpAlert.parse("301")!!, 0.001)
        assertEquals(290.0, StrydCpAlert.parse(290)!!, 0.001)
        assertNull(StrydCpAlert.parse(""))
        assertNull(StrydCpAlert.parse(0.0))
        assertNull(StrydCpAlert.parse(null))
    }

    @Test fun strydText() {
        assertEquals("Stryd CP is 12 W above yours", StrydCpAlert.title(12))
        assertEquals("Stryd 312 W · intervals.icu 300 W.\nYour setting is not changed.", StrydCpAlert.body(312.0, 300.0))
    }

    @Test fun monthlyOnlyOnTheFirst() {
        val at = 9 * 60 + 10
        val first = LocalDate.of(2027, 1, 1)
        assertTrue(MechMonthlyNotify.due(first, LocalTime.of(9, 10), at, null))
        assertTrue("later that day still counts", MechMonthlyNotify.due(first, LocalTime.of(15, 0), at, "2026-12"))
        assertFalse("before the set time", MechMonthlyNotify.due(first, LocalTime.of(9, 9), at, null))
        assertFalse("after the 5th", MechMonthlyNotify.due(LocalDate.of(2027, 1, 6), LocalTime.of(10, 0), at, null))
        assertFalse("already sent this month", MechMonthlyNotify.due(first, LocalTime.of(10, 0), at, "2027-01"))
        assertFalse("quiet hours (late)", MechMonthlyNotify.due(first, LocalTime.of(23, 30), at, null))
        assertFalse("quiet hours (early), even with an early set time", MechMonthlyNotify.due(first, LocalTime.of(5, 0), 60, null))
        assertTrue("an early set time waits for the end of quiet hours", MechMonthlyNotify.due(first, LocalTime.of(6, 0), 60, null))
    }

    @Test fun monthlyTitleIsLastMonth() {
        assertEquals("December mechanics report", MechMonthlyNotify.defaultTitle(LocalDate.of(2027, 1, 1)))
        assertEquals("May mechanics report", MechMonthlyNotify.defaultTitle(LocalDate.of(2027, 6, 1)))
        assertEquals("T\nB", MechMonthlyNotify.shareText("T", "B"))
    }

    @Test fun newNoticesAreInOther() {
        assertEquals(NotifySettings.G_OTHER, Notifier.groupOf(StrydCpAlert.NOTIFY_ID))
        assertEquals(NotifySettings.G_OTHER, Notifier.groupOf(MechMonthlyNotify.NOTIFY_ID))
        assertTrue(NotifySettings.cat(StrydCpAlert.CAT).defaultOn)
        assertTrue(NotifySettings.cat(MechMonthlyNotify.CAT).defaultOn)
        assertEquals(9 * 60 + 10, NotifySettings.cat(MechMonthlyNotify.CAT).defaultTime)
    }
}
