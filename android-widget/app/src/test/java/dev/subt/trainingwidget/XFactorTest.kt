package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When a faster session is worth adding, and where a plan puts it. Made-up runs and races. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class XFactorTest {
    private val today = LocalDate.of(2025, 3, 12)   // a Wednesday
    private val mon = LocalDate.of(2025, 3, 10)

    /** Two SubT runs a week for twelve weeks; [ratio] and [rpe] by weeks back (1 = last week). */
    private fun runs(ratio: (Int) -> Double = { 1.7 }, rpe: (Int) -> Int? = { 5 }) = (12 downTo 1).flatMap { w ->
        listOf(1L, 3L).map { XFactor.Run(mon.minusWeeks(w.toLong()).plusDays(it), "3'x10", ratio(w), rpe(w)) } + XFactor.Run(mon.minusWeeks(w.toLong()), "60m Easy", 1.2, 9)
    }
    private fun form(f: (Long) -> Double) = (-30L..40L).associate { today.plusDays(it) to f(it) }
    private val level = form { -9.0 }

    @Test fun controlledNeedsHeartRateAndRatingToAgree() {
        assertTrue(XFactor.controlled(XFactor.weeks(runs(), today)).ok)
        // heart rate fine, rated hard: no, and it says the two disagree
        val hard = XFactor.controlled(XFactor.weeks(runs(rpe = { if (it == 1) 8 else 5 }), today))
        assertFalse(hard.ok); assertNotNull(hard.note)
        // up 5% in heart rate for the same power last week
        assertFalse(XFactor.controlled(XFactor.weeks(runs(ratio = { if (it == 1) 1.6 else 1.7 }), today)).ok)
        // one bad week further back is allowed, two are not
        assertTrue(XFactor.controlled(XFactor.weeks(runs(rpe = { if (it == 3) 8 else 5 }), today)).ok)
        assertFalse(XFactor.controlled(XFactor.weeks(runs(rpe = { if (it == 3 || it == 2) 8 else 5 }), today)).ok)
        // no rating is not a yes
        assertFalse(XFactor.controlled(XFactor.weeks(runs(rpe = { null }), today)).ok)
        assertFalse(XFactor.controlled(XFactor.weeks(emptyList(), today)).ok)
    }

    @Test fun formHasToBeLevelNowAndInThePlan() {
        assertTrue(XFactor.form(level, today, "%").ok)
        assertFalse(XFactor.form(form { if (it < -7) -4.0 else -10.0 }, today, "%").ok)
        assertFalse(XFactor.form(form { if (it < 4) -4.0 else -14.0 }, today, "%").ok)
        assertTrue("rising is fine", XFactor.form(form { -12.0 + it * 0.1 }, today, "%").ok)
        assertFalse(XFactor.form(emptyMap(), today, "%").ok)
    }

    @Test fun theWeeksRunFromEightBeforeTheRaceToItsTaper() {
        val a = XFactor.Aim(today.plusDays(50), "Spring 10K", "A")
        assertEquals(today.plusDays(50).minusWeeks(8), a.from); assertEquals(today.plusDays(35), a.to)
        assertNull("a C race is a tune-up", XFactor.aim(listOf(XFactor.Aim(today.plusDays(50), "Fun run", "C")), today))
        assertNull("its taper has started", XFactor.aim(listOf(XFactor.Aim(today.plusDays(10), "Soon", "A")), today))
        assertTrue(XFactor.state(runs(), level, listOf(a), today, "%").good)
        val far = XFactor.state(runs(), level, listOf(XFactor.Aim(today.plusDays(200), "Autumn half", "A")), today, "%")
        assertTrue(far.signs.all { it.ok }); assertFalse("too early", far.good); assertTrue(XFactor.line(far).contains("open on"))
        assertFalse(XFactor.state(runs(), level, emptyList(), today, "%").good)
    }

    private fun plan(extra: List<Planner.Ev> = emptyList()): Planner.Data {
        val f = PlannerFixture.data(mon)
        return Planner.Data(f.today, f.rows, f.events.map { if (it.date.dayOfWeek == DayOfWeek.THURSDAY) it.copy(name = "6'x6") else it } + extra,
            f.lib + listOf(Planner.Lib("Hill reps", "Run", 2700, 40.0, "8x\n- 1m 90% HR\n- 2m 50% HR"), Planner.Lib("Library SubT 6'x6", "Run", 4200, 70.0, "x")), f.factors)
    }
    private fun swaps(d: Planner.Data, start: String, every: Int = 2) = Planner.changes(d, Planner.Scenario("x", "X", setOf(Planner.Tool.XFACTOR), weeks = 12, xWork = listOf("Hill reps"), xEvery = every, xStart = start))

    @Test fun thePlanPutsOneInPlaceOfThursdaysSubtEverySecondWeek() {
        val d = plan()
        val ch = swaps(d, mon.toString())
        assertTrue(ch.size >= 4); assertTrue(ch.all { it is Planner.Change.Swap && it.date.dayOfWeek == DayOfWeek.THURSDAY && it.loadDelta == -30.0 })
        ch.zipWithNext { a, b -> assertEquals(14L, java.time.temporal.ChronoUnit.DAYS.between(a.date, b.date)) }
        assertTrue("never every week", swaps(d, mon.toString(), every = 1).size == ch.size)
        assertEquals(listOf("Hill reps"), XFactor.choices(d.lib).map { it.name }); assertEquals("Hill reps", XFactor.usual(d.lib))
    }

    @Test fun testsRacesAndTheTaperAreLeftAlone() {
        val race = mon.plusDays(62)
        val d = plan(listOf(Planner.Ev(1, mon.plusDays(26), "Run", "5K TT", 1800, 40.0, null), Planner.Ev(2, race, "Run", "Spring 10K", 3600, 80.0, null, race = true, priority = "A")))
        val ch = swaps(d, XFactor.START_RACE)
        assertTrue(ch.isNotEmpty())
        for (c in ch) {
            assertTrue(!c.date.isBefore(race.minusWeeks(8))); assertTrue(c.date.isBefore(race.minusDays(14)))
            assertTrue(Math.abs(java.time.temporal.ChronoUnit.WEEKS.between(Doubles.monday(c.date), Doubles.monday(mon.plusDays(26)))) >= 2)
        }
        assertTrue("no race, nothing to aim at", swaps(plan(), XFactor.START_RACE).isEmpty())
    }

    @Test fun theSettingsAreKept() {
        val s = Planner.Scenario("x", "X", setOf(Planner.Tool.XFACTOR), xWork = listOf("Hill reps"), xEvery = 3, xStart = "2025-04-07")
        assertEquals(s, PlannerStore.scenario(PlannerStore.toJson(s)))
        val d = plan(listOf(Planner.Ev(2, mon.plusDays(62), "Run", "Spring 10K", 3600, 80.0, null, race = true, priority = "A")))
        assertEquals("A", PlannerStore.data(PlannerStore.toJson(d)).events.last().priority)
    }

    @Test fun aRaceIsOneEventWithItsPriceAndLink() {
        val d = RaceAdd.Draft(" Spring 10K ", mon.plusDays(62), 8 * 60 + 5, 10000.0, "B", "\$45", "example.org/spring")
        val b = RaceAdd.body(d)
        assertEquals("RACE_B", b.getString("category")); assertEquals("Spring 10K", b.getString("name")); assertEquals("Run", b.getString("type"))
        assertEquals("${mon.plusDays(62)}T08:05:00", b.getString("start_date_local")); assertEquals(10000.0, b.getDouble("distance"), 0.0)
        assertEquals("Entry: \$45\nSign-up: https://example.org/spring", b.getString("description"))
        assertEquals("\$45", RaceAdd.entry(b.getString("description"))); assertEquals("https://example.org/spring", RaceAdd.link(b.getString("description")))
        assertNull(RaceAdd.problem(d, mon))
        assertNotNull(RaceAdd.problem(RaceAdd.Draft("", mon, 480, 5000.0, "A"), mon)); assertNotNull(RaceAdd.problem(RaceAdd.Draft("X", mon.minusDays(1), 480, 5000.0, "A"), mon))
        assertNotNull(RaceAdd.problem(RaceAdd.Draft("X", mon, 480, null, "A"), mon)); assertNotNull(RaceAdd.problem(RaceAdd.Draft("X", mon, 480, 5000.0, "A", link = "javascript:x"), mon))
        assertFalse(RaceAdd.body(RaceAdd.Draft("X", mon, 480, 5000.0, "A")).has("description"))
    }
}
