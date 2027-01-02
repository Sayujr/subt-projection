package dev.subt.trainingwidget

import dev.subt.trainingwidget.Goals.G
import dev.subt.trainingwidget.Goals.View
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The numbers on the Goals page (all invented). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalsTest {
    private val thu = LocalDate.of(2025, 5, 15)
    private val mon = LocalDate.of(2025, 5, 12)
    private fun calc(i: Goals.Inputs) = Goals.Calc(i)
    private fun day(done: Int, plan: Int, subtPlan: Int = 0, runs: List<Goals.RunInfo> = emptyList(), rest: Int = 0) = Goals.DayInfo(done, plan, subtPlan, runs = runs, runPlanSec = rest)

    @Test fun loadOnTrackBehindClosedAndOver() {
        val days = mapOf(mon to day(50, 50), mon.plusDays(1) to day(70, 60), mon.plusDays(5) to day(0, 90))
        val r = calc(Goals.Inputs(thu, days = days, floor = 100.0)).load(View.WEEK, thu)
        assertEquals("120 / 200", r.text); assertEquals("on track", r.tag); assertEquals(0.5, r.mark!!, 1e-9)
        assertEquals("floor 100", r.markWord); assertEquals("full 200", r.fullWord); assertTrue(r.planned); assertFalse(r.closed)
        val behind = calc(Goals.Inputs(thu, days = days + (mon to day(20, 50)))).load(View.WEEK, thu)
        assertEquals("20 behind", behind.tag); assertEquals(Goals.Tone.WARN, behind.tone); assertNull(behind.mark)
        val over = calc(Goals.Inputs(thu, days = days, weekLoad = mapOf(mon to 254))).load(View.WEEK, thu)
        assertTrue(over.closed); assertEquals("+54", over.tag); assertEquals(0.27, over.over, 1e-9)
        val just = calc(Goals.Inputs(thu, days = days, weekLoad = mapOf(mon to 206))).load(View.WEEK, thu)
        assertEquals("✓", just.tag); assertEquals("a hair over isn't a second lap", 0.0, just.over, 0.0)
        // a rest day doesn't count as open; a finished week that fell short says so
        assertTrue(calc(Goals.Inputs(thu, days = days + (thu to day(0, 0)))).load(View.DAY, thu).na)
        assertEquals("80 short", calc(Goals.Inputs(thu.plusWeeks(1), days = days)).load(View.WEEK, thu).tag)
    }

    @Test fun whatWasRunCountsNotThePlansName() {
        val w = Workout("6'x3 SubT", "Run", 3000, 50, 9000.0, WorkoutStatus.DONE, "2025-05-13", activityId = "i1", eventId = 1L, doneName = "6'x6 repeats")
        assertEquals(36.0, Goals.subtRun(w, emptyMap()), 0.0)
        assertEquals("measured minutes win", 30.0, Goals.subtRun(w, mapOf("i1" to Goals.Zone("2025-05-13", 30.0, 20.0, 5.0, 60.0))), 0.0)
        assertEquals(18.0, Goals.subtRun(w.copy(doneName = "Morning Run"), emptyMap()), 0.0)
        val d = Goals.dayOf(listOf(w))
        assertEquals("the plan stays the plan", 18, d.subtPlan); assertEquals("6'x6 repeats", d.runs[0].name)
        val c = calc(Goals.Inputs(thu, days = mapOf(mon.plusDays(1) to d, mon.plusDays(5) to day(0, 60, 30))))
        assertEquals("36 / 48 min", c.subt(View.WEEK, thu).text)
        // the name is kept with the week
        val s = Snapshot(1L, "2025-05-15", emptyList(), emptyList(), listOf(w), 0)
        assertEquals("6'x6 repeats", Snapshot.fromJson(s.toJson())!!.week[0].doneName)
    }

    @Test fun zonesOfARun() {
        val t = JSONArray(); val h = JSONArray()
        for (i in 0 until 1800) { t.put(i); h.put(if (i < 600) 130 else if (i < 960) 165 else if (i < 1200) 150 else 160) }
        val st = JSONArray().put(JSONObject().put("type", "time").put("data", t)).put(JSONObject().put("type", "heartrate").put("data", h))
        fun iv(watts: Int) = JSONObject().put("icu_intervals", JSONArray().put(JSONObject().put("type", "WORK").put("start_index", 0).put("end_index", 1800).put("moving_time", 1800).put("average_watts", 250))
            .put(JSONObject().put("type", "WORK").put("start_index", 600).put("end_index", 960).put("moving_time", 360).put("average_watts", watts)))
        val z = Goals.zone("2025-05-13", "6'x1 repeats", st, iv(290), 1800, 153.0, 300.0)
        assertEquals("the whole run marked as work isn't a rep", 6.0, z.subt, 0.01); assertEquals(10.0, z.easy, 0.01); assertEquals(4.0, z.lt1, 0.01)
        assertEquals("a slow stretch isn't a rep", 0.0, Goals.zone("2025-05-13", "6'x1 repeats", st, iv(200), 1800, 153.0, 300.0).subt, 0.0)
        assertEquals(0.0, Goals.zone("2025-05-13", "Easy run", st, null, 1800, 153.0, 300.0).subt, 0.0)
    }

    @Test fun bestFiveWeeksSkipRaceWeeks() {
        val loads = (1L..30L).associate { mon.minusWeeks(it) to (if (it in 10..14) 400 else if (it in 2..6) 380 else 200) }
        assertEquals(mon.minusWeeks(14), Goals.bestWeeks(loads, emptySet(), thu)!!.first())
        assertEquals("a race among them: the next best", mon.minusWeeks(6), Goals.bestWeeks(loads, setOf(mon.minusWeeks(12)), thu)!!.first())
        assertNull(Goals.bestWeeks(mapOf(mon to 900), emptySet(), thu))
        val w = Goals.bestWeeks(loads, emptySet(), thu)!!
        val p = Goals.peakOf(w, w.map { Goals.Zone(it.toString(), 50.0, 50.0, 300.0 - 0, 400.0).copy(easy = 300.0, lt1 = 50.0) } + Goals.Zone(mon.toString(), 999.0, 999.0, 999.0, 999.0))!!
        assertEquals(300.0, p.easy, 0.01)
        val c = calc(Goals.Inputs(thu, days = mapOf(mon to day(50, 50, runs = listOf(Goals.RunInfo("a", "Easy run", 6000))), mon.plusDays(6) to day(0, 60, rest = 6000)),
            zones = mapOf("a" to Goals.Zone(mon.toString(), 0.0, 90.0, 10.0, 100.0)), peak = p))
        val m = c.mix(View.WEEK, thu)
        assertEquals("the best weeks' share of all running, done and planned", 150.0, m.goalEasy!!, 0.01); assertEquals(25.0, m.goalLt1!!, 0.01)
        val sub = c.subtSub(View.WEEK, thu)
        assertEquals(listOf("SubT", "Easy", "LT1"), sub.map { it.label }); assertEquals("90 min / 2h30", sub[1].text)
    }

    private fun food(vararg met: Pair<String, Boolean>) = Goals.FoodDay(met.toMap(), mapOf("kcal" to 2100.0, "protein_g" to 120.0), mapOf("kcal" to 2000.0, "protein_g" to 110.0))

    @Test fun foodSaysWhenNoDayIsClosed() {
        val none = calc(Goals.Inputs(thu)).food(View.WEEK, thu)
        assertEquals("Food: no days closed", none.word); assertEquals(0.0, none.frac, 0.0); assertFalse(none.closed)
        val c = calc(Goals.Inputs(thu, food = mapOf(mon to food("kcal" to true, "protein_g" to true), mon.plusDays(1) to food("kcal" to false, "protein_g" to true))))
        assertEquals("1 of 7 days", c.food(View.WEEK, thu).text); assertEquals("Food 1 of 7 days", c.food(View.WEEK, thu).word)
        val s = c.foodSub(View.DAY, mon.plusDays(1))
        assertTrue("over a limit is a red lap, not closed", s[0].lapRed && !s[0].closed); assertEquals("100 over", s[0].tag)
        assertTrue(s[3].closed); assertTrue("no number", s[1].na)
    }

    private fun weight(vararg t: Pair<LocalDate, Double>, last: LocalDate? = mon) = Goals.Weight(t.toMap(), setOfNotNull(last), LocalDate.of(2025, 4, 26), 80.0, 75.0, LocalDate.of(2025, 7, 5))

    @Test fun weightUpIsDotsAndDownIsARing() {
        val up = calc(Goals.Inputs(thu, weight = weight(mon.minusDays(1) to 79.0, thu to 79.25))).weight(View.WEEK, thu)
        assertEquals(0.5, up.dots!!, 1e-6); assertEquals("↑ 250 g", up.tag); assertEquals("goal ↓ 500 g", up.text); assertEquals("", up.word); assertFalse(up.closed)
        assertEquals("best guess", up.note)
        val down = calc(Goals.Inputs(thu, weight = weight(mon.minusDays(1) to 79.0, thu to 78.65))).weight(View.WEEK, thu)
        assertNull(down.dots); assertEquals(0.7, down.frac, 1e-6); assertEquals("↓ 350 g", down.word)
        assertTrue(calc(Goals.Inputs(thu, weight = weight(mon.minusDays(1) to 79.0, thu to 78.5))).weight(View.WEEK, thu).closed)
        val d = calc(Goals.Inputs(thu, weight = weight(thu.minusDays(1) to 79.0, thu to 78.95))).weight(View.DAY, thu)
        assertEquals("goal ↓ 71 g", d.text); assertEquals("↓ 50 g", d.word)
        val old = calc(Goals.Inputs(thu, weight = weight(mon.minusDays(9) to 79.0))).weight(View.WEEK, thu)
        assertTrue(old.na); assertEquals("79.0 kg · 3 May", old.text)
    }

    @Test fun wholeGoalAndProgressGivenBack() {
        val back = calc(Goals.Inputs(thu, weight = weight(LocalDate.of(2025, 4, 30) to 78.0, thu to 78.5))).weight(View.MONTH, thu)
        assertEquals("Whole goal", back.label); assertEquals(0.3, back.frac, 1e-6); assertEquals(0.1, back.back, 1e-6); assertTrue(back.note, back.note.startsWith("+0.5 kg this month"))
        val above = calc(Goals.Inputs(thu, weight = weight(thu to 81.0))).weight(View.MONTH, thu)
        assertEquals(0.2, above.dots!!, 1e-6); assertEquals("1.0 kg above the start", above.tag); assertEquals(0.0, above.back, 0.0)
    }

    @Test fun weightBarsAddUpFromTheStart() {
        val c = calc(Goals.Inputs(thu, weight = weight(LocalDate.of(2025, 4, 27) to 80.2, LocalDate.of(2025, 5, 4) to 79.8, LocalDate.of(2025, 5, 11) to 79.1, thu to 79.4)))
        val b = c.bars()
        assertEquals(4, b.size); assertEquals(LocalDate.of(2025, 4, 26), b[0].from); assertEquals(80.0, b[0].a, 0.0)
        assertEquals(79.4 - 80.0, b.sumOf { it.b - it.a }, 1e-9); assertTrue(b.last().guess); assertFalse(b[2].guess)
        assertEquals(27, c.timeGone())
    }

    @Test fun oldEstimatesAreLeftOut() {
        fun fig(kg: Double?, t: Double, sent: String) = JSONObject().put("sentAt", sent).put("body", JSONObject().put("trend_kg", t).apply { if (kg != null) put("weight_kg", kg) })
        val w = Goals.weightOf(mapOf(mon to fig(79.0, 79.1, "2026-12-01T00:00:00Z"), mon.plusDays(1) to fig(null, 70.0, "2026-12-01T00:00:00Z"), mon.plusDays(2) to fig(null, 79.3, "2026-12-25T00:00:00Z")), null)
        assertEquals(setOf(mon, mon.plusDays(2)), w.trend.keys); assertEquals(mon, w.lastWeighIn)
    }

    @Test fun stepsAverageDoesNotDropInTheMorning() {
        val s = mapOf(mon to 12000, mon.plusDays(1) to 10000, mon.plusDays(2) to 11000, thu to 400)
        assertEquals("avg 11.0k / 10k", calc(Goals.Inputs(thu, steps = s)).steps(View.WEEK, thu).text)
        assertEquals("avg 11.0k / 20k", calc(Goals.Inputs(thu, travel = { true }, steps = s)).steps(View.WEEK, thu).text)
    }

    @Test fun orderDropAndSwap() {
        assertEquals(Goals.MAIN, Goals.parse(null)); assertEquals(Goals.MAIN, Goals.parse("nonsense"))
        assertEquals(listOf(G.FOOD, G.LOAD), Goals.parse("FOOD,LOAD,FOOD"))
        assertEquals("a set saved before Move gets it after Steps", Goals.MAIN, Goals.withMove(Goals.MAIN - G.MOVE)); assertEquals(listOf(G.LOAD, G.MOVE), Goals.withMove(listOf(G.LOAD)))
        val six = Goals.MAIN - G.MOVE; val seven = Goals.drop(six, G.GYM, G.LOAD); assertEquals(six + G.GYM, seven)
        val eight = Goals.drop(seven, G.LONG, null)
        assertEquals("full: takes the place of the ring under the finger", G.RACE, Goals.drop(eight, G.RACE, G.STEPS)[1])
        assertEquals(8, Goals.drop(eight, G.RACE, null).size); assertEquals(eight, Goals.drop(eight, G.GYM, G.LOAD))
        assertEquals(listOf(G.LOAD), Goals.remove(listOf(G.LOAD), G.LOAD))
    }

    @Test fun restDaysDontHoldTheOthersBack() {
        val done = Goals.ring(G.LOAD, 1.0, ""); val rest = Goals.ring(G.SUBT, 0.0, "", na = true); val open = Goals.ring(G.STEPS, 0.99, "")
        assertTrue(Goals.allClosed(listOf(done, rest))); assertFalse(Goals.allClosed(listOf(done, open))); assertFalse(Goals.allClosed(listOf(rest)))
        assertEquals("21:30", Goals.bedText(210)); assertEquals("00:15", Goals.bedText(375))
        assertNotNull(Goals.title(View.WEEK, thu, thu)); assertEquals("This week, 12–18 May", Goals.title(View.WEEK, thu, thu))
    }
}
