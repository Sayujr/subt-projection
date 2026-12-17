package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/** "Add a widget" reminders: the travel one (first at once, then daily from 10:00, cap 3 a trip, stops once placed), the one-off normal one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetNudgeTest {
    private val day1 = LocalDate.of(2026, 12, 17)
    private val trip = "2026-12-17"
    private fun at(h: Int, m: Int = 0) = LocalTime.of(h, m)
    private fun travel(s: WidgetNudge.TravelState, d: LocalDate, t: LocalTime, placed: Boolean = false, on: Boolean = true, raceDay: Boolean = false,
                       travelling: Boolean = true, key: String = trip) =
        WidgetNudge.travelDue(travelling, placed, on, raceDay, s, key, d, t)

    @Test fun travelFirstAtOnceThenDailyFrom10() {
        var s = WidgetNudge.TravelState()
        // travel mode just turned on at 08:00: the first one goes out now
        assertTrue(travel(s, day1, at(8)))
        s = WidgetNudge.afterTravelSend(s, trip, day1)
        assertEquals(1, s.sent)
        // not twice the same day
        assertFalse(travel(s, day1, at(11)))
        // next day: not before 10:00, then once
        assertFalse(travel(s, day1.plusDays(1), at(9, 59)))
        assertTrue(travel(s, day1.plusDays(1), at(10, 0)))
    }

    @Test fun travelCappedAtThreePerTrip() {
        var s = WidgetNudge.TravelState()
        var sent = 0
        for (i in 0 until 10) {
            val d = day1.plusDays(i.toLong())
            if (travel(s, d, at(10, 30))) { s = WidgetNudge.afterTravelSend(s, trip, d); sent++ }
        }
        assertEquals(WidgetNudge.MAX_PER_TRIP, sent)
        assertEquals(3, sent)
        // a new trip starts counting again
        assertTrue(travel(s, day1.plusDays(30), at(10, 30), key = "2027-01-16"))
        assertEquals(1, WidgetNudge.afterTravelSend(s, "2027-01-16", day1.plusDays(30)).sent)
    }

    @Test fun travelStopsOncePlacedOrOff() {
        val s = WidgetNudge.TravelState(trip, 1, day1.toString())
        assertFalse("a travel widget is on the home screen", travel(s, day1.plusDays(1), at(11), placed = true))
        assertFalse("switch off", travel(s, day1.plusDays(1), at(11), on = false))
        assertFalse("not travelling", travel(WidgetNudge.TravelState(), day1, at(11), travelling = false))
    }

    @Test fun quietHoursHoldIt() {
        // the rule never sends in quiet hours (a queued notice from an earlier day is dropped, so it would be lost) ...
        assertFalse(travel(WidgetNudge.TravelState(), day1, at(23, 30)))
        assertFalse(travel(WidgetNudge.TravelState(), day1, at(5, 59)))
        assertTrue(travel(WidgetNudge.TravelState(), day1, at(6, 0)))
        // ... and it goes through the queue: not urgent, so quiet hours hold it there too
        assertFalse(NotifyQueue.urgent(WidgetNudge.TRAVEL_ID, hasAction = false))
        assertFalse(NotifyQueue.urgent(WidgetNudge.NORMAL_ID, hasAction = false))
        assertNotNull(NotifyQueue.heldUntil(day1.atTime(23, 30)))
        assertEquals(NotifySettings.G_OTHER, Notifier.groupOf(WidgetNudge.TRAVEL_ID))
    }

    @Test fun noneOnRaceDay() {
        assertFalse(travel(WidgetNudge.TravelState(), day1, at(11), raceDay = true))
        val n = WidgetNudge.NormalState(day1.toString(), false)
        assertFalse(WidgetNudge.normalDue(false, false, true, true, n, day1.plusDays(1), at(11)))
        // neutral notice: allowed in the taper and (marked positive) in the last days before a race
        assertTrue(PhaseNotify.allowed(WidgetNudge.TRAVEL_ID, PhaseNotify.Profile.TAPER))
        assertTrue(PhaseNotify.allowed(WidgetNudge.TRAVEL_ID, PhaseNotify.Profile.PRE_RACE, positive = true))
    }

    @Test fun normalOnceTheDayAfter() {
        val n = WidgetNudge.NormalState(day1.toString(), false)
        assertFalse("not on the update day", WidgetNudge.normalDue(false, false, true, false, n, day1, at(12)))
        assertFalse("not before 10:00", WidgetNudge.normalDue(false, false, true, false, n, day1.plusDays(1), at(9)))
        assertTrue(WidgetNudge.normalDue(false, false, true, false, n, day1.plusDays(1), at(10, 5)))
        assertTrue("a later day still counts", WidgetNudge.normalDue(false, false, true, false, n, day1.plusDays(4), at(15)))
        assertFalse("never repeats", WidgetNudge.normalDue(false, false, true, false, n.copy(done = true), day1.plusDays(2), at(11)))
        assertFalse("plan widget placed", WidgetNudge.normalDue(false, true, true, false, n, day1.plusDays(1), at(11)))
        assertFalse("travelling", WidgetNudge.normalDue(true, false, true, false, n, day1.plusDays(1), at(11)))
        assertFalse("switch off", WidgetNudge.normalDue(false, false, false, false, n, day1.plusDays(1), at(11)))
        assertFalse("first day unknown", WidgetNudge.normalDue(false, false, true, false, WidgetNudge.NormalState(), day1.plusDays(1), at(11)))
        assertFalse("quiet hours", WidgetNudge.normalDue(false, false, true, false, n, day1.plusDays(1), at(23, 10)))
    }

    @Test fun notNowIsForToday() {
        assertTrue(WidgetNudge.snoozed(day1.toString(), day1))
        assertFalse(WidgetNudge.snoozed(day1.toString(), day1.plusDays(1)))
        assertFalse(WidgetNudge.snoozed(null, day1))
    }

    @Test fun settingOnByDefault() {
        val c = NotifySettings.cat(WidgetNudge.CAT)
        assertTrue(c.defaultOn)
        assertEquals(WidgetNudge.FROM_DEFAULT, c.defaultTime)
    }

    @Test fun galleryListsEveryWidget() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).firstOrNull { it.exists() } ?: return
        val receivers = Regex("""android:name="\.(\w+WidgetProvider)"""").findAll(manifest.readText()).map { it.groupValues[1] }.toSet()
        val listed = WidgetCatalog.ENTRIES.map { it.cls.simpleName }.toSet()
        assertEquals(receivers, listed)
        assertEquals(WidgetCatalog.ENTRIES.size, WidgetCatalog.ENTRIES.map { it.key }.toSet().size)
        assertEquals(listOf("TravelFocusWidgetProvider", "TravelMoveWidgetProvider", "TravelSmallWidgetProvider", "TravelStepsWidgetProvider",
            "TravelTripWidgetProvider", "PlanAutoWidgetProvider"),
            WidgetCatalog.TRAVEL.map { it.cls.simpleName })
        assertEquals("A · Countdown", WidgetCatalog.shortName("Training Today · A · Countdown"))
    }
}
