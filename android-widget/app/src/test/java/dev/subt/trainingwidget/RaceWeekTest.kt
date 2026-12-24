package dev.subt.trainingwidget

import dev.subt.trainingwidget.RaceWeek.Card
import dev.subt.trainingwidget.RaceWeek.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Race week's rules, with an invented race on Sunday 14 March 2027 and made-up numbers. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class RaceWeekTest {
    private val race = LocalDate.of(2027, 3, 14)
    private fun at(daysBefore: Long, h: Int = 12, m: Int = 0): LocalDateTime = race.minusDays(daysBefore).atTime(h, m)
    private fun show(cat: String, now: LocalDateTime, opened: Boolean = false) = RaceWeek.show(race, cat, now, opened)

    @Test fun aAndBRacesShowFromSevenDaysBefore() {
        for (cat in listOf("RACE_A", "RACE_B")) {
            assertEquals(Show.NONE, show(cat, at(8, 23, 59)))
            assertEquals(Show.WEEK, show(cat, at(7, 0, 0)))
            assertEquals(Show.WEEK, show(cat, at(1, 16, 59)))
            assertEquals(Show.RACE, show(cat, at(1, 17, 0)))
            assertEquals(Show.RACE, show(cat, at(0, 0, 0)))
            assertEquals(Show.RACE, show(cat, at(0, 23, 59)))
            assertEquals("after race day they go by themselves", Show.NONE, show(cat, at(-1, 0, 0)))
        }
    }

    @Test fun aCRaceShowsOneLinkUntilOpened() {
        assertEquals(Show.NONE, show("RACE_C", at(8)))
        assertEquals(Show.LINK, show("RACE_C", at(4)))
        assertEquals(Show.LINK, show("RACE_C", at(0)))
        assertEquals(Show.WEEK, show("RACE_C", at(4), opened = true))
        assertEquals(Show.RACE, show("RACE_C", at(0), opened = true))
        assertEquals(Show.NONE, show("RACE_C", at(-1), opened = true))
        assertEquals(emptyList<Card>(), RaceWeek.cards(Show.LINK))
    }

    @Test fun cardOrder() {
        // the start, plan and timeline are open all week, below the week's own cards
        assertEquals(listOf(Card.WEEK, Card.MORNING, Card.CARBS, Card.CHECKLIST, Card.WEATHER, Card.PLAN, Card.TIMELINE), RaceWeek.cards(Show.WEEK))
        assertEquals(listOf(Card.WEATHER, Card.PLAN, Card.TIMELINE, Card.BUTTONS, Card.CHECKLIST), RaceWeek.cards(Show.RACE))
    }

    @Test fun thePlanIsOpenAllWeek() {
        fun plan(cat: String, now: LocalDateTime, opened: Boolean = false) = Card.PLAN in RaceWeek.cards(show(cat, now, opened))
        for (cat in listOf("RACE_A", "RACE_B")) {
            assertFalse(plan(cat, at(8, 23, 59)))
            for (d in 0L..7L) for (h in listOf(0, 16, 17, 23)) assertTrue("$cat $d days before at $h", plan(cat, at(d, h)))
            assertFalse(plan(cat, at(-1, 0)))
        }
        assertFalse(plan("RACE_C", at(7))); assertTrue(plan("RACE_C", at(7), opened = true))
        assertFalse("Wattson's button keeps its time", Card.BUTTONS in RaceWeek.cards(show("RACE_A", at(1, 16, 59))))
        assertTrue(Card.BUTTONS in RaceWeek.cards(show("RACE_A", at(1, 17))))
    }

    @Test fun oldEntriesLoadAndEmptyPartsAreKept() {
        val old = RaceWeek.State.fromJson("{\"plan\":[{\"f\":0,\"t\":3,\"l\":285,\"h\":290,\"hr\":160},{\"f\":3,\"t\":26.2,\"l\":290,\"h\":290,\"n\":\"steady\"}],\"course\":{\"t\":\"Example course\",\"f\":\"race_week/e22.gpx\"}}")
        assertEquals(listOf(RaceWeek.Segment(0.0, 3.0, 285, 290, 160), RaceWeek.Segment(3.0, 26.2, 290, 290, null, "steady")), old.plan)
        assertEquals(RaceWeek.Course("Example course", "race_week/e22.gpx"), old.course)
        val new = old.copy(plan = RaceCourse.split(old.plan, RaceCourse.Climb(8046.72, 9656.064, 50.0))!!, course = old.course!!.copy(climbM = 274.0))
        assertEquals(1, new.plan.count { !it.filled })
        assertEquals(new, RaceWeek.State.fromJson(new.toJson()))
    }

    @Test fun racesCloseTogetherAreKeptApart() {
        val first = Race("2027-03-11", "Example 5K", "Run", "RACE_C", eventId = 21L)
        val second = Race("2027-03-14", "Spring Marathon", "Run", "RACE_A", eventId = 22L)
        assertNotEquals(RaceWeek.key(first), RaceWeek.key(second))
        val now = at(3, 9)
        assertEquals("race day of the C race", Show.LINK, RaceWeek.show(LocalDate.parse(first.date), first.category, now, false))
        assertEquals(Show.WEEK, RaceWeek.show(LocalDate.parse(second.date), second.category, now, false))
        assertEquals("the entries follow the event when its date moves", RaceWeek.key(second), RaceWeek.key(second.copy(date = "2027-03-21")))
        // no event id: by date and name, so two races on one day differ
        assertNotEquals(RaceWeek.key(first.copy(eventId = null)), RaceWeek.key(first.copy(eventId = null, name = "Example 10K")))
        // the earlier race is a session of the later one's week
        val w = Workout("Example 5K", "Run", 1500, 40, 5000.0, WorkoutStatus.RACE, "2027-03-11", eventId = 21L)
        val rows = RaceWeek.weekRows(race, now.toLocalDate(), now.toLocalDate(), listOf(w))
        assertEquals("Example 5K", rows.first { it.date == LocalDate.of(2027, 3, 11) }.text)
    }

    @Test fun daysUpToTheRace() {
        assertEquals(6, RaceWeek.days(race, race.minusDays(4)).size)
        assertEquals(race.minusDays(6), RaceWeek.days(race, race.minusDays(4)).first())
        assertEquals("a week away, today is listed too", race.minusDays(7), RaceWeek.days(race, race.minusDays(7)).first())
        assertEquals(race.minusDays(1), RaceWeek.days(race, race.minusDays(7)).last())
    }

    private fun w(name: String, date: String, st: WorkoutStatus, id: Long? = 1L, type: String = "Run", sec: Int = 2700) =
        Workout(name, type, sec, 30, 0.0, st, date, eventId = id, activityId = if (st == WorkoutStatus.DONE) "i1" else null)

    @Test fun weekRowsShowSessionsRestAndDone() {
        val today = LocalDate.of(2027, 3, 10)
        val rows = RaceWeek.weekRows(race, today, today, listOf(
            w("Easy", "2027-03-08", WorkoutStatus.DONE), w("SubT 5 × 3 min", "2027-03-09", WorkoutStatus.DONE), w("Gym", "2027-03-09", WorkoutStatus.PLANNED, 2L),
            w("Morning walk", "2027-03-10", WorkoutStatus.DONE, null, "Walk"), w("Easy", "2027-03-11", WorkoutStatus.PLANNED),
            w("Unplanned jog", "2027-03-12", WorkoutStatus.DONE, null), w("Spring Marathon", "2027-03-14", WorkoutStatus.RACE)))
        assertEquals(listOf("Easy 45m", "SubT 5 × 3 min + Gym 45m", "Rest", "Easy 45m", "Unplanned jog 45m", "Rest"), rows.map { it.text })
        assertEquals(listOf("✓ done", "✓ 1 of 2", "", "", "✓ done", ""), rows.map { it.right })
        assertEquals(listOf(true, true, false, false, false, false), rows.map { it.past })
    }

    @Test fun daysBeforeTheAppsDataAreLeftOutNotShownAsRest() {
        val wed = LocalDate.of(2027, 3, 17)          // a Wednesday race; the data starts on Monday 15
        val rows = RaceWeek.weekRows(wed, LocalDate.of(2027, 3, 15), LocalDate.of(2027, 3, 15), emptyList())
        assertEquals(listOf(LocalDate.of(2027, 3, 15), LocalDate.of(2027, 3, 16)), rows.map { it.date })
    }

    @Test fun lengthIsAddedOnlyWhenTheNameHasNone() {
        fun t(n: String, sec: Int = 3600) = RaceWeek.sessionText(w(n, "2027-03-08", WorkoutStatus.PLANNED, sec = sec))
        assertEquals("Easy 1h00", t("Easy"))
        for (n in listOf("60m Easy", "6'x4 repeats", "5K TT", "Easy 1h10", "Long 12 mi")) assertEquals(n, t(n))
        assertEquals("Openers", t("Openers", 0))
    }

    @Test fun carbBarsAndTheDaysTheTargetCovers() {
        val days = listOf(Day("2027-03-08", 50.0, 50.0, carbs = 380.0), Day("2027-03-09", 50.0, 50.0, carbs = 410.0), Day("2027-03-10", 50.0, 50.0))
        val today = LocalDate.of(2027, 3, 10)
        val none = RaceWeek.bars(race, today, days, null)
        assertTrue("no target: none is ever suggested", none.all { it.target == null })
        assertEquals(listOf(380.0, 410.0, null, null, null, null), none.map { it.grams })
        assertEquals(410.0, RaceWeek.barTop(none, null), 0.0)
        val t = RaceWeek.Carbs(600, RaceWeek.DEFAULT_CARB_DAYS)
        assertEquals(listOf(null, null, null, null, 600, 600), RaceWeek.bars(race, today, days, t).map { it.target })
        assertEquals(600.0, RaceWeek.barTop(RaceWeek.bars(race, today, days, t), t), 0.0)
        assertEquals(listOf(null, null, null, 500, null, 500), RaceWeek.bars(race, today, days, RaceWeek.Carbs(500, setOf(3, 1))).map { it.target })
        assertEquals(1.0, RaceWeek.barTop(emptyList(), null), 0.0)
        assertEquals(550, RaceWeek.parseCarbs(" 550 "))
        for (s in listOf("", "0", "-5", "2001", "lots")) assertNull(RaceWeek.parseCarbs(s))
    }

    @Test fun carbsSurviveTheSnapshotCache() {
        val s = Snapshot(1L, "2027-03-10", listOf(Day("2027-03-09", 50.0, 51.0, carbs = 410.0), Day("2027-03-10", 50.0, 51.0)), emptyList())
        assertEquals(listOf(410.0, null), Snapshot.fromJson(s.toJson())!!.days.map { it.carbs })
    }

    @Test fun checklistEdits() {
        val l = RaceWeek.startList()
        assertEquals(listOf("Bib and pickup time", "Shoes", "Gels", "Stryd and H10 charged", "Course on the watch", "Alarm and ride"), l.map { it.text })
        assertTrue(RaceWeek.tick(l, 3).first { it.id == 3 }.done)
        assertFalse(RaceWeek.tick(RaceWeek.tick(l, 3), 3).first { it.id == 3 }.done)
        assertEquals(listOf(1, 3, 2, 4, 5, 6), RaceWeek.move(l, 3, -1).map { it.id })
        assertEquals(l, RaceWeek.move(l, 1, -1))
        assertEquals(l, RaceWeek.move(l, 6, 1))
        assertEquals(l, RaceWeek.move(l, 99, 1))
        val a = RaceWeek.add(RaceWeek.remove(l, 2), " Sunglasses ")
        assertEquals("Sunglasses" to 7, a.last().let { it.text to it.id })
        assertEquals(l, RaceWeek.add(l, "  "))
        assertEquals("Shoes: Race Pair A", l[1].copy(gearName = "Race Pair A").shown)
        assertEquals("Gels: 6", RaceWeek.rename(l, 3, "Gels: 6")[2].text)
        assertEquals("38 mi (61 km)", RaceWeek.shoeMiles(61.0))
    }

    @Test fun storageRoundTrip() {
        assertEquals(RaceWeek.State(), RaceWeek.State.fromJson(null))
        assertEquals(RaceWeek.State(), RaceWeek.State.fromJson("not json"))
        assertEquals(RaceWeek.State(), RaceWeek.State.fromJson(RaceWeek.State().toJson()))
        assertEquals(6, RaceWeek.State().list.size)
        val s = RaceWeek.State(
            items = RaceWeek.tick(RaceWeek.startList(), 1).map { if (it.kind == RaceWeek.Kind.SHOES) it.copy(gearId = "g1", gearName = "Race Pair A") else it },
            carbs = RaceWeek.Carbs(600, setOf(1, 2)), startMin = 450,
            plan = listOf(RaceWeek.Segment(0.0, 3.0, 285, 290, 160), RaceWeek.Segment(20.0, 26.2, 290, 290, null, "then all in")),
            times = listOf(RaceWeek.TimeRow(1, 285, "Up"), RaceWeek.TimeRow(2, 375, "Leave")),
            course = RaceWeek.Course("Example course", "race_week/e22.gpx"), open = true)
        assertEquals(s, RaceWeek.State.fromJson(s.toJson()))
        // an emptied checklist stays empty, it doesn't grow the start list again
        assertEquals(emptyList<RaceWeek.Item>(), RaceWeek.State.fromJson(RaceWeek.State(items = emptyList()).toJson()).list)
    }

    @Test fun eventStartTime() {
        assertEquals(450, RaceWeek.eventStart("2027-03-14T07:30:00"))
        assertNull("midnight means no time", RaceWeek.eventStart("2027-03-14T00:00:00"))
        assertNull(RaceWeek.eventStart(null)); assertNull(RaceWeek.eventStart("2027-03-14"))
    }

    private fun hour(t: Long, temp: Double?) = Weather.Combined(t = t, temp = temp, feels = temp, dew = 2.0, cloud = 50.0, uv = 0.0, rainMm = 0.0, rainPct = 5.0,
        wind = 10.0, gust = 15.0, aqi = null, frozen = false)

    @Test fun weatherAtTheStartAndLater() {
        val zone = ZoneId.of("America/New_York")     // 14 March 2027: the clocks go forward that morning
        fun t(h: Int) = race.atTime(h, 0).atZone(zone).toEpochSecond()
        val at = RaceWeek.weather((5..12).map { hour(t(it), it.toDouble()) }, race, 450, zone)
        assertEquals(listOf("07:30", "09:00", "10:30"), at.map { it.label })
        assertEquals(listOf(7.0, 9.0, 10.0), at.map { it.hour?.temp })
        val short = RaceWeek.weather((5..9).map { hour(t(it), it.toDouble()) }, race, 450, zone)
        assertNotNull(short[1].hour); assertNull("past the forecast's end", short[2].hour)
        assertTrue(RaceWeek.weather(emptyList(), race, 450, zone).all { it.hour == null })
        assertNull("an hour without a temperature doesn't count", RaceWeek.weather(listOf(hour(t(7), null)), race, 450, zone)[0].hour)
    }

    @Test fun powerPlanValidation() {
        fun c(f: String, t: String, lo: String, hi: String = "", hr: String = "", n: String = "", o: List<RaceWeek.Segment> = emptyList()) = RaceWeek.check(f, t, lo, hi, hr, n, o)
        val a = c("0", "3", "285", "290", "160").segment!!
        assertEquals(RaceWeek.Segment(0.0, 3.0, 285, 290, 160), a)
        assertEquals("Mile 0–3" to "285–290 W", a.miles to a.watts)
        assertEquals("(0–4.8 km)", a.km)
        val b = c("20", "26,2", "290", n = " then all in ").segment!!
        assertEquals("Mile 20–26.2" to "290 W", b.miles to b.watts)
        assertEquals("then all in", b.note)
        assertNotNull("parts may touch", c("3", "20", "290", "295", o = listOf(a, b)).segment)
        assertEquals("It overlaps mile 0–3", c("2.5", "20", "290", o = listOf(a, b)).error)
        assertEquals("It overlaps mile 20–26.2", c("3", "21", "290", o = listOf(a, b)).error)
        for (bad in listOf(c("", "3", "285"), c("0", "x", "285"), c("3", "3", "285"), c("5", "3", "285"), c("-1", "3", "285"), c("0", "201", "285"),
            c("0", "3", ""), c("0", "3", "20"), c("0", "3", "290", "285"), c("0", "3", "285", "x"), c("0", "3", "285", "290", "20"), c("0", "3", "285", "290", "high"))) {
            assertNull(bad.segment); assertNotNull(bad.error)
        }
    }

    @Test fun timelineStartsWithOnlyTheStart() {
        assertEquals(listOf("Start" to 450), RaceWeek.timeline(emptyList(), 450).map { it.text to it.min })
        val rows = RaceWeek.putTime(RaceWeek.putTime(emptyList(), null, 500, "Meet at the finish"), null, 285, " Up ")
        assertEquals(listOf("Up", "Start", "Meet at the finish"), RaceWeek.timeline(rows, 450).map { it.text })
        assertEquals("no start time yet: last, without a time", RaceWeek.START_ID, RaceWeek.timeline(rows, null).last().id)
        assertEquals(listOf(1, 2), rows.map { it.id })
        assertEquals(300, RaceWeek.putTime(rows, 2, 300, "Up")[1].min)
        assertEquals("07:05", RaceWeek.hhmm(425))
    }
}
