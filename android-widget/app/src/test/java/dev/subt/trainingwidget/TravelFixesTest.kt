package dev.subt.trainingwidget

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
import dev.subt.trainingwidget.TravelPlan.Sec as S
import dev.subt.trainingwidget.TravelPlan.Use as U

/**
 * Travel-mode fixes, the pure parts: home-gym logic off while travelling, each day's stop (move days), travel ending on its own, cleared
 * notes staying cleared, weather-aware plan times and reminders, gym at most 3 days a week, week maths across Sundays, the typed-time parser
 * and the notification queue. Placeholder places only (Robolectric for org.json).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TravelFixesTest {
    private fun d(s: String) = LocalDate.parse(s)

    private val text = """
        2026-01-10..2026-01-12 Springfield, IL family
        2026-01-13 road Riverton, WY hotel depart 08:30 arrive 17:15
        2026-01-14..2026-01-16 flight Lakeside, CA arrive 21:05
    """.trimIndent()
    private val trip = Travel.Trip(Travel.parse(text).stops, "paste", text)

    // ---------------------------------------------------------------- 1. travel turns the home gym's logic off

    @Test fun travelGatesTheHomeGym() {
        assertTrue(TravelPhases.travelling(d("2026-01-12"), trip, d("2026-01-12")))
        assertFalse("build-in is not travel", TravelPhases.travelling(d("2026-01-05"), trip, d("2026-01-05")))
        assertFalse("no trip: never", TravelPhases.travelling(d("2026-01-12"), null, d("2026-01-12")))
        val lines = RwText.travelFallbackLines(null, java.time.ZoneId.of("UTC"))
        assertEquals(listOf("Treadmill or hotel gym · any time"), lines)
        assertTrue(lines.none { it.contains("Gym A") }); assertFalse(RwText.TRAVEL_GYM.contains("Gym A"))
        assertEquals("Gym: hotel gym or 15 min of holds", RwText.TRAVEL_GYM)
    }

    // ---------------------------------------------------------------- 3. each day's stop, move days

    @Test fun eachDayUsesItsOwnStop() {
        assertTrue(trip.isMoveDay(d("2026-01-13"))); assertTrue(trip.isMoveDay(d("2026-01-14")))
        assertFalse(trip.isMoveDay(d("2026-01-12"))); assertFalse("a flight stop's later days aren't moves", trip.isMoveDay(d("2026-01-15")))
        // road day: Springfield until the 08:30 departure, Riverton after it
        assertEquals("Springfield, IL", trip.stopAt(d("2026-01-13"), 7 * 60)?.city)
        assertEquals("Riverton, WY", trip.stopAt(d("2026-01-13"), 9 * 60)?.city)
        // flight with only an arrival time: Riverton until 21:05
        assertEquals("Riverton, WY", trip.stopAt(d("2026-01-14"), 20 * 60)?.city)
        assertEquals("Lakeside, CA", trip.stopAt(d("2026-01-14"), 21 * 60 + 10)?.city)
        // the day's forecast: the origin on a move day, the stop otherwise
        assertEquals("Springfield, IL", trip.forecastStop(d("2026-01-13"))?.city)
        assertEquals("Riverton, WY", trip.forecastStop(d("2026-01-14"))?.city)
        assertEquals("Lakeside, CA", trip.forecastStop(d("2026-01-15"))?.city)
        assertEquals("Springfield, IL", trip.forecastStop(d("2026-01-11"))?.city)
        // the first leg starts at home: no times known, morning at home (null), afternoon at the stop
        val t2 = Travel.Trip(Travel.parse("2026-02-01..2026-02-03 flight Hilltown, OR").stops, "paste", "")
        assertNull(t2.stopAt(d("2026-02-01"), 8 * 60))
        assertEquals("Hilltown, OR", t2.stopAt(d("2026-02-01"), 13 * 60)?.city)
        assertNull("the day's forecast is home's", t2.forecastStop(d("2026-02-01")))
        assertEquals("Hilltown, OR", t2.forecastStop(d("2026-02-02"))?.city)
        assertEquals(510, Travel.minuteOf("08:30")); assertNull(Travel.minuteOf("25:00")); assertNull(Travel.minuteOf(null))
    }

    // ---------------------------------------------------------------- 11. travel ends on its own

    @Test fun travelEndsOnItsOwnTwoDaysAfterTheLastStop() {
        val end = d("2026-01-16")
        assertEquals("still travelling 2 days after", TravelPhases.Phase.TRAVEL, TravelPhases.on(d("2026-01-18"), trip, d("2026-01-18")).phase)
        assertEquals(end, TravelPhases.travelEnd(trip, d("2026-01-19"), null))
        val after = TravelPhases.on(d("2026-01-19"), trip, d("2026-01-19"))
        assertEquals(TravelPhases.Phase.BUILD_OUT, after.phase); assertEquals(3, after.day)
        assertTrue(TravelPhases.autoEnded(trip, d("2026-01-19"), null)); assertFalse(TravelPhases.autoEnded(trip, d("2026-01-18"), null))
        assertFalse(TravelPhases.autoEnded(trip, d("2026-01-19"), d("2026-01-17")))
        // streaks: days after the last date are never travel days, answered or not
        assertEquals(TravelPhases.Phase.TRAVEL, TravelPhases.on(d("2026-01-17"), trip, d("2026-01-17")).phase)
        assertEquals(TravelPhases.Phase.BUILD_OUT, TravelPhases.streakPhase(d("2026-01-17"), trip, d("2026-01-17")).phase)
        assertEquals(TravelPhases.Phase.BUILD_OUT, TravelPhases.streakPhase(d("2026-01-18"), trip, d("2026-01-22"), homeOn = d("2026-01-21")).phase)
        assertEquals(TravelPhases.Phase.TRAVEL, TravelPhases.streakPhase(d("2026-01-16"), trip, d("2026-01-22")).phase)
        assertEquals("home early is kept", TravelPhases.Phase.BUILD_OUT, TravelPhases.streakPhase(d("2026-01-15"), trip, d("2026-01-22"), homeOn = d("2026-01-15")).phase)
        // asking: from the last day, daily until answered, through build-out
        assertFalse(TravelPhases.askHome(trip, d("2026-01-15"), null)); assertTrue(TravelPhases.askHome(trip, end, null))
        assertTrue(TravelPhases.askHome(trip, d("2026-01-25"), null)); assertFalse(TravelPhases.askHome(trip, d("2026-01-31"), null))
        assertFalse(TravelPhases.askHome(trip, d("2026-01-25"), d("2026-01-17")))
        // answering after it ended on its own records home as the day after the last stop
        assertEquals(d("2026-01-18"), TravelPhases.homeDay(trip, d("2026-01-18")))
        assertEquals(d("2026-01-17"), TravelPhases.homeDay(trip, d("2026-01-21")))
    }

    // ---------------------------------------------------------------- 4. a cleared trip stays cleared

    private fun note(id: Long, txt: String, v: String, date: String = "2026-03-01") = TravelSync.Note(date, id, txt, v)

    @Test fun clearedOrFinishedNotesDontComeBack() {
        val today = d("2026-02-20")
        val future = "2026-03-01..2026-03-05 Springfield, IL family"
        val n = note(7, future, "v1")
        assertEquals(TravelSync.Act.APPLY, TravelSync.decide(listOf(n), null, 0L, emptyMap(), today, false).act)
        assertEquals("cleared: same version stays cleared", TravelSync.Act.NONE, TravelSync.decide(listOf(n), null, 0L, mapOf(7L to "v1"), today, false).act)
        assertEquals("edited later: only offered", TravelSync.Act.OFFER, TravelSync.decide(listOf(n.copy(version = "v2")), null, 0L, mapOf(7L to "v1"), today, false).act)
        assertEquals("your tap reads it", TravelSync.Act.APPLY, TravelSync.decide(listOf(n), null, 0L, mapOf(7L to "v1"), today, true).act)
        // fresh install with an old note: a trip fully in the past is never applied on its own
        val old = note(8, "2026-01-01..2026-01-05 Springfield, IL family", "v1", "2026-01-01")
        assertEquals(TravelSync.Act.NONE, TravelSync.decide(listOf(old), null, 0L, emptyMap(), today, false).act)
        // a pasted trip is left alone; the same note already in use: nothing to do
        val pasted = Travel.Trip(Travel.parse(future).stops, "paste", future)
        assertEquals(TravelSync.Act.NONE, TravelSync.decide(listOf(n), pasted, 0L, emptyMap(), today, false).act)
        val fromNote = Travel.Trip(Travel.parse(future).stops, "note", future)
        assertEquals(TravelSync.Act.NONE, TravelSync.decide(listOf(n), fromNote, 7L, emptyMap(), today, false).act)
        assertEquals(TravelSync.Act.APPLY, TravelSync.decide(listOf(n.copy(text = "$future\n2026-03-06 road Riverton, WY")), fromNote, 7L, emptyMap(), today, false).act)
        val m = mapOf(7L to "v1", 9L to "x#1")
        assertEquals(m, TravelSync.ignoredFromJson(TravelSync.ignoredToJson(m)))
    }

    // ---------------------------------------------------------------- 5. plan times by the forecast, reminders, gym at most 3 a week

    private val fri = d("2026-12-18")
    private val sat = fri.plusDays(1)

    private fun ctx(outdoor: Map<LocalDate, List<TravelPlan.Win>> = emptyMap(), sunrise: Map<LocalDate, Int> = emptyMap(), gyms: Map<LocalDate, Int> = emptyMap(),
                    planned: Map<LocalDate, List<Workout>> = emptyMap(), normal: Map<LocalDate, Double> = emptyMap()) =
        TravelPlan.Ctx(weekDone = 100.0, weekPlanned = 400.0, daysSinceLong = 2, subtDone = 60, subtPlanned = 60, easyPerMin = 1.0, subtPerMin = 1.2,
            planned = planned, gymOk = true, today = fri, outdoor = outdoor, sunrise = sunrise, gymByWeek = gyms, normal = normal)

    private fun busyExcept(date: LocalDate, vararg free: S) = TravelPlan.Day(date, S.entries.filter { it !in free }.associateWith { TravelPlan.Slot(U.BUSY) })

    @Test fun runsGoToTheBestForecastWindowNever0530() {
        // Early and Evening free; the forecast has a good evening window only
        val c = ctx(outdoor = mapOf(sat to listOf(TravelPlan.Win(17 * 60, 19 * 60 + 30, 1.0))))
        val out = TravelPlan.suggest(listOf(busyExcept(sat, S.EARLY, S.EVENING)), c).single()
        val run = out.slot(S.EVENING).pick!!
        assertEquals(TravelPlan.Kind.RUN, run.kind); assertEquals(17 * 60, run.startMin); assertFalse(run.title.contains("treadmill"))
        assertEquals("gym in Early at 06:00, not 05:30", 6 * 60, out.slot(S.EARLY).pick?.startMin)
        // only Early free, a forecast window from 06:30: the run starts then
        val early = TravelPlan.suggest(listOf(busyExcept(sat, S.EARLY)), ctx(outdoor = mapOf(sat to listOf(TravelPlan.Win(6 * 60 + 30, 9 * 60, 0.5))))).single()
        assertEquals(6 * 60 + 30, early.slot(S.EARLY).pick?.startMin)
        // a forecast with no good window: the treadmill, from 06:00
        val tm = TravelPlan.suggest(listOf(busyExcept(sat, S.EARLY)), ctx(outdoor = mapOf(sat to emptyList()))).single().slot(S.EARLY).pick!!
        assertTrue(tm.title.contains("treadmill")); assertEquals(6 * 60, tm.startMin)
        // no forecast yet: outside after sunrise
        val dawn = TravelPlan.suggest(listOf(busyExcept(sat, S.EARLY)), ctx(sunrise = mapOf(sat to 7 * 60 + 5))).single().slot(S.EARLY).pick!!
        assertEquals(7 * 60 + 15, dawn.startMin); assertEquals(40, dawn.minutes); assertFalse(dawn.title.contains("treadmill"))
        // a window before 06:00 is used only because the forecast says so
        val pre = TravelPlan.placeRun(S.EARLY, 40, sat, ctx(outdoor = mapOf(sat to listOf(TravelPlan.Win(5 * 60 + 30, 7 * 60, 0.2)))))
        assertEquals(5 * 60 + 30 to true, pre)
    }

    @Test fun planRemindersRespectQuietHours() {
        assertEquals(6 * 60 + 30, TravelPlan.reminderAt(7 * 60, chosen = false))
        assertEquals("a 06:00 start: at 06:00", 6 * 60, TravelPlan.reminderAt(6 * 60, chosen = false))
        assertNull("05:30 not set by you: quiet hours", TravelPlan.reminderAt(5 * 60 + 30, chosen = false))
        assertEquals("05:30 you set yourself: 05:00", 5 * 60, TravelPlan.reminderAt(5 * 60 + 30, chosen = true))
        assertEquals(5 * 60 + 15, TravelPlan.reminderAt(5 * 60 + 45, chosen = true))
        assertNull("never before 05:00", TravelPlan.reminderAt(4 * 60 + 30, chosen = true))
        assertEquals(21 * 60 + 30, TravelPlan.reminderAt(22 * 60, chosen = false))
    }

    @Test fun gymOnAtMostThreeDaysAWeek() {
        val mon = d("2026-12-21")
        val week = (0L..6L).map { TravelPlan.Day(mon.plusDays(it), emptyMap()) }
        val out = TravelPlan.suggest(week, ctx(gyms = mapOf(mon to 1)))
        assertEquals("one done already: two more", 2, out.count { d -> d.picks.any { it.kind == TravelPlan.Kind.GYM } })
        assertEquals(3, TravelPlan.suggest(week, ctx()).count { d -> d.picks.any { it.kind == TravelPlan.Kind.GYM } })
    }

    // ---------------------------------------------------------------- 10. week maths across Sundays

    @Test fun eachWeekHasItsOwnLoadsAndFloor() {
        val sun = fri.plusDays(2); val mon = fri.plusDays(3); val tue = fri.plusDays(4)
        val thisMon = d("2026-12-14"); val nextMon = d("2026-12-21")
        val run = { date: LocalDate, load: Int -> Workout("Easy", "Run", 3600, load, 0.0, WorkoutStatus.PLANNED, date.toString()) }
        val planned = mapOf(sat to listOf(run(sat, 120)), mon to listOf(run(mon, 50)))
        val c = ctx(planned = planned, normal = mapOf(thisMon to 500.0, nextMon to 300.0))
        assertEquals(250.0, c.floor, 0.0); assertEquals(150.0, c.floorOf(nextMon), 0.0)
        val days = listOf(sat, sun, mon, tue).map { TravelPlan.Day(it, emptyMap()) }
        val out = TravelPlan.suggest(days, c)
        // both weeks are under their floor, but a trip gets no doubles: Saturday and Monday keep their one run
        assertTrue(out.flatMap { it.picks }.none { it.kind == TravelPlan.Kind.DOUBLE })
        for (i in listOf(0, 2)) for (sec in TravelPlan.Sec.entries) assertTrue("no second run offered", TravelPlan.options(sec, out[i], out, c).all { it.kind == TravelPlan.Kind.GYM })
        val l = TravelPlan.landings(c, out)
        assertEquals(listOf(thisMon, nextMon), l.map { it.monday })
        assertEquals(100.0 + 120.0 + out.take(2).sumOf { it.addedLoad }, l[0].lands, 1e-9)
        assertEquals(50.0 + out.drop(2).sumOf { it.addedLoad }, l[1].lands, 1e-9)
        assertEquals(150.0, l[1].floor, 0.0); assertEquals(300.0, l[1].normal, 0.0)
        assertEquals("this week alone, as before", l[0].lands, TravelPlan.weekLands(c, out), 1e-9)
        // no record of the normal load: the current planned load
        val c2 = ctx(planned = planned)
        assertEquals(200.0, c2.floor, 0.0); assertEquals(25.0, c2.floorOf(nextMon), 0.0)
        val w = TravelPlan.weekLoads(listOf(run(sat, 120), run(mon, 50), run(tue, 30)))
        assertEquals(120.0, w[thisMon]!!, 0.0); assertEquals(80.0, w[nextMon]!!, 0.0)
    }

    // ---------------------------------------------------------------- 9. typed times

    private fun h(t: String) = TravelPlan.rangeHours(TravelPlan.RANGE.find(t)!!, t)

    @Test fun typedTimesReadWithTheirWords() {
        assertEquals(18 to 21, h("dinner 6 to 9"))
        assertEquals(7 to 8, h("breakfast 7 to 8"))
        assertEquals(12 to 13, h("lunch 12 to 1"))
        assertEquals(13 to 14, h("lunch 1 to 2"))
        assertEquals(9 to 17, h("9 to 5"))
        assertEquals(17 to 21, h("5pm to 9pm"))
        assertEquals(18 to 20, h("after work 6 to 8"))
        assertEquals("am / pm you typed wins", 19 to 20, h("breakfast 7pm to 8pm"))
        assertEquals(14 to 17, h("2 to 5"))
        val r = TravelPlan.parseQuick("Sun free morning, dinner 6 to 9", listOf(sat.plusDays(1)), today = fri)[sat.plusDays(1)]!!
        assertEquals(U.BUSY, r[S.EVENING]?.use); assertEquals(U.FREE, r[S.MORNING]?.use); assertNull("06–09 isn't Early", r[S.EARLY])
    }

    // ---------------------------------------------------------------- 6. notification timing

    @Test fun notificationQueueTimingAndIds() {
        assertTrue("Run, then gym goes out at once", 65 in NotifyQueue.URGENT)
        assertTrue("a plan's Up next too", TravelNotify.UPNEXT_ID in NotifyQueue.URGENT)
        assertEquals(67, GymRollRun.NOTIFY_ID); assertTrue(GymRollRun.NOTIFY_ID != 65)
        assertEquals("gym group", NotifySettings.G_GYM, Notifier.groupOf(GymRollRun.NOTIFY_ID))
        assertEquals(LocalDateTime.of(2026, 12, 17, 6, 0), NotifyQueue.heldUntil(LocalDateTime.of(2026, 12, 16, 23, 30)))
        assertEquals(LocalDateTime.of(2026, 12, 16, 6, 0), NotifyQueue.heldUntil(LocalDateTime.of(2026, 12, 16, 2, 0)))
        assertNull(NotifyQueue.heldUntil(LocalDateTime.of(2026, 12, 16, 12, 0)))
    }
}
