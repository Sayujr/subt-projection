package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import dev.subt.trainingwidget.TravelPlan.Sec as S
import dev.subt.trainingwidget.TravelPlan.Use as U

/** Plan ahead: the typed-summary parser and the suggestion order (long run, SubT, any run, gym). Plain JUnit. */
class TravelPlanTest {
    private val fri = LocalDate.of(2026, 12, 18)
    private val sat = fri.plusDays(1)
    private val sun = fri.plusDays(2)
    private val mon = fri.plusDays(3)

    @Test fun readsATypedSummary() {
        val r = TravelPlan.parseQuick("Sat theme park 9 to 5, lots of walking. Sun beach after lunch, free morning", listOf(sat, sun), today = fri)
        val a = r[sat]!!
        assertEquals(U.WALK, a[S.MORNING]?.use); assertEquals(90, a[S.MORNING]?.walkMin)
        assertEquals(U.WALK, a[S.MIDDAY]?.use); assertEquals(60, a[S.MIDDAY]?.walkMin)
        assertEquals(U.WALK, a[S.AFTERNOON]?.use)
        assertNull("before 9 stays free", a[S.EARLY]); assertNull(a[S.EVENING])
        val b = r[sun]!!
        assertEquals(U.WALK, b[S.AFTERNOON]?.use)
        assertEquals(U.FREE, b[S.MORNING]?.use)
        assertNull("an hour of midday isn't the section", b[S.MIDDAY])
    }

    @Test fun readsBusyRunAndGymAndDayWords() {
        val r = TravelPlan.parseQuick("Tomorrow dinner with friends 5pm to 9pm. Monday run 6am to 8am, gym 9pm to 11pm", listOf(sat, sun, mon), today = fri)
        assertEquals(U.BUSY, r[sat]?.get(S.EVENING)?.use)
        assertEquals("\"friends\" isn't Friday", null, r[sun])
        assertEquals(U.RUN, r[mon]?.get(S.EARLY)?.use)
        assertEquals(U.GYM, r[mon]?.get(S.NIGHT)?.use)
        assertTrue(TravelPlan.mentionsGym("hotel gym downstairs"))
        assertEquals(30, TravelPlan.subtMinutes("3'x10 SubT @15KW")); assertEquals(40, TravelPlan.subtMinutes("10'x4 SubT @30KW")); assertEquals(0, TravelPlan.subtMinutes("Easy 60"))
    }

    private fun ctx(sinceLong: Int?, subtDone: Int, planned: Map<LocalDate, List<Workout>> = emptyMap()) =
        TravelPlan.Ctx(weekDone = 100.0, weekPlanned = 400.0, daysSinceLong = sinceLong, subtDone = subtDone, subtPlanned = 60,
            easyPerMin = 1.0, subtPerMin = 1.2, planned = planned, gymOk = true, today = fri)

    private fun empty(vararg d: LocalDate) = d.map { TravelPlan.Day(it, emptyMap()) }

    @Test fun suggestsLongRunThenSubtThenAnyRunThenGym() {
        val out = TravelPlan.suggest(empty(sat, sun, mon), ctx(sinceLong = 8, subtDone = 0))
        val k = out.map { d -> d.picks.map { it.kind } }
        assertEquals(TravelPlan.Kind.LONG, out[0].slot(S.EARLY).pick?.kind)
        assertEquals("90 min, written as an easy run", 90, out[0].slot(S.EARLY).pick?.minutes)
        assertTrue(out[0].slot(S.EARLY).pick!!.write)
        assertEquals("then SubT minutes", TravelPlan.Kind.SUBT, out[1].picks.first().kind)
        assertEquals("SubT is a reminder, never written", false, out[1].picks.first().write)
        assertEquals("the long run only once", 1, k.flatten().count { it == TravelPlan.Kind.LONG })
        assertTrue("gym in the evening", out.all { it.slot(S.EVENING).pick?.kind == TravelPlan.Kind.GYM })
        // a long run done lately and SubT done: any run
        val easy = TravelPlan.suggest(empty(sat), ctx(sinceLong = 2, subtDone = 60))
        assertEquals(TravelPlan.Kind.RUN, easy[0].picks.first().kind)
        assertEquals(40, easy[0].picks.first().minutes)
        assertTrue(easy[0].picks.first().load <= 40.0)
    }

    @Test fun keepsPlannedSessionsAndYourSections() {
        val planned = mapOf(sat to listOf(Workout("Long 2h", "Run", 7200, 120, 0.0, WorkoutStatus.PLANNED, sat.toString())))
        val days = listOf(TravelPlan.Day(sat, mapOf(S.EARLY to TravelPlan.Slot(U.BUSY, "flight"))), TravelPlan.Day(sun, emptyMap()))
        val out = TravelPlan.suggest(days, ctx(sinceLong = 8, subtDone = 60, planned = planned))
        assertEquals("your busy section stays", U.BUSY, out[0].slot(S.EARLY).use)
        assertEquals(null, out[0].slot(S.EARLY).pick)
        val p = out[0].picks.first()
        assertEquals(TravelPlan.Kind.PLANNED, p.kind); assertEquals(false, p.write)
        assertTrue("a planned long run means no new one", out.flatMap { it.picks }.none { it.kind == TravelPlan.Kind.LONG })
        assertEquals("planned load isn't added again", 0.0, out[0].addedLoad - out[0].picks.filter { it.kind != TravelPlan.Kind.PLANNED }.sumOf { it.load }, 0.0)
        assertTrue(TravelPlan.weekLands(ctx(8, 60, planned), out) >= 100.0 + 120.0)
    }

    @Test fun optionsAreRankedAndCapped() {
        val d = TravelPlan.Day(sat, emptyMap())
        val o = TravelPlan.options(S.EARLY, d, listOf(d), ctx(8, 0))
        assertTrue(o.zipWithNext().all { (a, b) -> a.load >= b.load })
        assertTrue("never past 2h20", o.all { it.kind != TravelPlan.Kind.LONG || it.minutes <= TravelPlan.LONG_CAP })
        assertTrue("Early starts at 06:00 at the soonest: no room for 2h20 there", o.none { it.kind == TravelPlan.Kind.LONG && it.minutes == 140 })
        assertTrue("never before 06:00 without a forecast window", o.all { it.startMin >= 6 * 60 })
        assertTrue("a 4h morning has room for 2h20", TravelPlan.options(S.MORNING, d, listOf(d), ctx(8, 0)).any { it.kind == TravelPlan.Kind.LONG && it.minutes == 140 })
    }
}
