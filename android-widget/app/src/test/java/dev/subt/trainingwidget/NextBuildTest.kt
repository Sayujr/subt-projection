package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Quiet hours you set, 24-hour bedtime reminders, runs past midnight, the update messages, past notices, the icon menu, calendar and tomorrow. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NextBuildTest {
    @After fun back() { QuietHours.set(23 * 60, 6 * 60) }

    @Test fun quietHoursAreYours() {
        QuietHours.set(22 * 60 + 30, 7 * 60)
        assertEquals("22:30 to 07:00", QuietHours.text())
        assertTrue(QuietHours.isQuiet(LocalTime.of(22, 30)) && QuietHours.isQuiet(LocalTime.of(6, 59)))
        assertFalse(QuietHours.isQuiet(LocalTime.of(7, 0)) || QuietHours.isQuiet(LocalTime.of(22, 29)))
        assertEquals(LocalDateTime.of(2030, 1, 3, 7, 0), QuietHours.nextAllowed(LocalDateTime.of(2030, 1, 2, 23, 0)))
        // not over midnight
        QuietHours.set(60, 5 * 60)
        assertTrue(QuietHours.isQuiet(LocalTime.of(3, 0))); assertFalse(QuietHours.isQuiet(LocalTime.of(23, 30)))
        // the same start and end: none
        QuietHours.set(0, 0)
        assertFalse(QuietHours.isQuiet(LocalTime.MIDNIGHT) || QuietHours.isQuiet(LocalTime.NOON))
    }

    @Test fun bedtimeRemindersUse24Hours() {
        val w = SleepNudge.Why(emptyList(), "Easy run", 6 * 60, "early")
        for (s in 0..4) { val (t, x) = SleepNudge.text(w, s, LocalTime.of(22, 0)); assertFalse("$t $x", Regex("""\d ?(am|pm)\b""", RegexOption.IGNORE_CASE).containsMatchIn("$t $x")) }
    }

    @Test fun aRunPastMidnightIsShared() {
        fun run(start: String, sec: Int) = JSONObject().put("type", "Run").put("start_date_local", start).put("moving_time", sec).put("elapsed_time", sec).put("average_cadence", 85.0).put("RunSteps", 9000.0)
        assertEquals(listOf("2030-01-02" to NonRunSteps.Run(3000, false), "2030-01-03" to NonRunSteps.Run(6000, false)), NonRunSteps.daysOf(run("2030-01-02T23:40:00", 3600)))
        assertEquals(listOf("2030-01-02" to NonRunSteps.Run(9000, false)), NonRunSteps.daysOf(run("2030-01-02T23:00:00", 3600)))
        assertTrue(NonRunSteps.daysOf(JSONObject().put("type", "Walk").put("start_date_local", "2030-01-02T23:40:00").put("moving_time", 3600)).isEmpty())
    }

    @Test fun travelStepsShowBothAverages() {
        assertEquals("avg 12.2k · 8.3k without runs", FocusRings.steps(6_100, 8_300, allAvg = 12_200).sub)
        assertEquals("week avg 8.3k", FocusRings.steps(6_100, 8_300, allAvg = 8_300).sub)
    }

    @Test fun wordsAreSaidOnce() {
        assertEquals("walk 8 min", FocusText.rest("From the door", "from the door", "walk 8 min"))
        assertEquals("", FocusText.rest("From the door", "From the door", null))
    }

    @Test fun theRunWindowNamesItsPlace() {
        assertEquals("Home", RwText.placeName("")); assertEquals("Town A", RwText.placeName("Town A (travel)")); assertEquals("Town B", RwText.placeName("Town B"))
    }

    @Test fun whyAnUpdateFailed() {
        assertEquals("offline", TodayRefresh.kind(java.net.UnknownHostException("x"))); assertEquals("update failed", TodayRefresh.kind(java.io.IOException("intervals.icu HTTP 500")))
        assertEquals("update failed", TodayRefresh.kind(IllegalStateException("x")))
        assertEquals("No connection", TodayRefresh.why("offline", "09:12").first); assertTrue(TodayRefresh.why("offline", "09:12").second.contains("from 09:12"))
        assertEquals("Key rejected", TodayRefresh.why("check API key", null).first)
        assertEquals("Pull to update", PullScroll.words(10f, false)); assertEquals("Let go to update", PullScroll.words(200f, false)); assertEquals("Updating…", PullScroll.words(200f, true))
    }

    @Test fun pastNoticesKeepThirty() {
        var l = emptyList<NotifyLog.Note>()
        for (i in 1..40) l = NotifyLog.put(l, NotifyLog.Note(i * 7_200_000L, i, "Notice $i", "text", null))
        assertEquals(30, l.size); assertEquals("Notice 40", l.first().title)
        // the same one again within the hour only moves its time
        val again = NotifyLog.put(l, l.first().copy(at = l.first().at + 600_000L))
        assertEquals(30, again.size); assertEquals(l.first().at + 600_000L, again.first().at); assertEquals("Notice 39", again[1].title)
        assertEquals(l, NotifyLog.fromJson(NotifyLog.toJson(l))); assertTrue(NotifyLog.fromJson("no").isEmpty())
    }

    @Test fun iconMenuHoldsFour() {
        assertEquals(IconMenu.DEFAULT, IconMenu.parse(null)); assertTrue(IconMenu.parse("").isEmpty())
        assertNull(IconMenu.toggle(IconMenu.DEFAULT, IconMenu.Item.HIKES))
        assertEquals(listOf(IconMenu.Item.WORKOUT, IconMenu.Item.CALENDAR, IconMenu.Item.WEEK, IconMenu.Item.HIKES), IconMenu.toggle(IconMenu.toggle(IconMenu.DEFAULT, IconMenu.Item.GYM)!!, IconMenu.Item.HIKES))
    }

    @Test fun phoneCalendarEventsFillBusyTimes() {
        val z = ZoneId.of("America/Denver"); val d = LocalDate.of(2030, 1, 2)
        fun ms(day: LocalDate, h: Int, m: Int = 0) = day.atTime(h, m).atZone(z).toInstant().toEpochMilli()
        val l = listOf(CalBusy.Event(1, "Meeting", ms(d, 9), ms(d, 10, 30), false), CalBusy.Event(2, "Holiday", ms(d, 0), ms(d.plusDays(1), 0), true), CalBusy.Event(3, "Maybe", ms(d, 11), ms(d, 12), false, free = true),
            CalBusy.Event(4, "Declined", ms(d, 13), ms(d, 14), false, declined = true), CalBusy.Event(5, "Easy run", ms(d, 7), ms(d, 8), false), CalBusy.Event(6, "Late show", ms(d, 22), ms(d.plusDays(1), 1), false), CalBusy.Event(7, "Lunch", ms(d, 12), ms(d, 13), false))
        val s = CalBusy.day(l, d, z, setOf("7"), setOf("easy run"))
        assertEquals(listOf("Meeting", "Lunch", "Late show"), s.map { it.block.name })
        assertEquals(listOf(false, true, false), s.map { it.ignored })
        assertEquals(9 * 60 to 10 * 60 + 30, s[0].block.startMin to s[0].block.endMin); assertEquals(24 * 60, s[2].block.endMin)
        assertEquals(0 to 60, CalBusy.day(l, d.plusDays(1), z, emptySet()).single().block.let { it.startMin to it.endMin })
    }

    @Test fun tomorrowOnlyLateAndAtHome() {
        assertTrue(TomorrowLine.due(LocalTime.of(22, 0), false)); assertFalse(TomorrowLine.due(LocalTime.of(21, 59), false)); assertFalse(TomorrowLine.due(LocalTime.of(23, 0), true)); assertFalse(TomorrowLine.due(LocalTime.of(1, 0), false))
        assertEquals("40 min easy · best 07:00–09:00 · gym: Squat", TomorrowLine.text(listOf("40 min easy"), "07:00–09:00", listOf("Squat")))
        assertEquals("No run", TomorrowLine.text(emptyList(), null, emptyList()))
    }

    @Test fun calendarFourWeeksAhead() {
        val t = LocalDate.of(2030, 1, 2) // a Wednesday
        assertEquals(LocalDate.of(2030, 1, 28), CalendarActivity.newestWeek(t, null))
        assertEquals(LocalDate.of(2029, 6, 11), CalendarActivity.newestWeek(t, LocalDate.of(2029, 6, 6)))
        assertTrue(CalendarActivity.firstCount(null) > CalendarActivity.AHEAD)
    }
}
