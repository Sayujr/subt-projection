package dev.subt.trainingwidget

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
import java.time.DayOfWeek
import java.time.LocalDate

/** "Plan ahead": the tools, the projection, the dip and the line without it. Every number and name is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlannerTest {
    private val today = LocalDate.of(2025, 3, 10)   // a Monday
    private val week = mapOf(DayOfWeek.MONDAY to 30.0, DayOfWeek.TUESDAY to 70.0, DayOfWeek.WEDNESDAY to 45.0, DayOfWeek.THURSDAY to 70.0,
        DayOfWeek.FRIDAY to 30.0, DayOfWeek.SATURDAY to 75.0, DayOfWeek.SUNDAY to 70.0)
    private val easySteps = "2x\n- 30m 60-65% HR press lap"
    private val factors = mapOf("Walk" to LoadFactors.F(0.8, 0.1))

    /** Ten weeks of history with a two-week dip just before today, then ten planned weeks. */
    private fun data(extra: List<Planner.Ev> = emptyList(), change: (Planner.Ev) -> Planner.Ev = { it }): Planner.Data {
        val rows = ArrayList<Planner.Row>()
        var c = 50.0; var a = 50.0
        var d = today.minusDays(70)
        while (!d.isAfter(today.plusDays(69))) {
            val dip = !d.isBefore(today.minusDays(14)) && d.isBefore(today)
            val load = if (dip) 5.0 else week[d.dayOfWeek]!!
            val st = LoadModel.step(c, a, load, load); c = st.first; a = st.second
            rows += Planner.Row(d, c, a, load, load)
            d = d.plusDays(1)
        }
        val events = ArrayList<Planner.Ev>()
        var id = 1L
        d = today
        while (!d.isAfter(today.plusDays(69))) {
            events += when (d.dayOfWeek) {
                DayOfWeek.MONDAY, DayOfWeek.FRIDAY -> Planner.Ev(id++, d, "Run", "60m Easy", 3600, 30.0, easySteps)
                DayOfWeek.WEDNESDAY -> Planner.Ev(id++, d, "Run", "Midweek steady", 4800, 45.0, "- 80m 65-72% HR")
                DayOfWeek.SUNDAY -> Planner.Ev(id++, d, "Run", "Long steady", 7200, 70.0, "- 120m 65-72% HR")
                DayOfWeek.SATURDAY -> Planner.Ev(id++, d, "Run", "Reps C", 4500, 75.0, "5x\n- 6m 85% HR\n- 1m 50% HR")
                else -> Planner.Ev(id++, d, "Run", "Reps A", 4200, 70.0, "10x\n- 3m 85% HR\n- 1m 50% HR")
            }
            d = d.plusDays(1)
        }
        val lib = listOf(
            Planner.Lib("Long A", "Run", 7200, 100.0, "- 120m 70-78% HR"), Planner.Lib("Long B", "Run", 7200, 80.0, "6x\n- 8m 80% HR\n- 8m 60% HR"),
            Planner.Lib("Mid A", "Run", 6600, 60.0, "- 110m 65-72% HR"),
            Planner.Lib("Easy Bike 20", "Ride", 1200, 6.0, "2x\n- 10m 40-60% HR"), Planner.Lib("Hard Bike", "Ride", 2400, 40.0, "- 40m 85% HR"),
            Planner.Lib("40m Walk", "Walk", 2400, 6.0, "- 40m 40-50% HR"))
        return Planner.Data(today, rows, events.map(change) + extra, lib, factors)
    }

    @Test fun theSundayRotationSkipsATestAndGoesOn() {
        val second = today.plusDays(13)
        val d = data { if (it.date == second) it.copy(name = "5K TT") else it }
        val sun = Planner.changes(d, Planner.Scenario("a", "A", setOf(Planner.Tool.SUNDAY), weeks = 4, sunday = listOf("Long A", "Long B"))).map { it as Planner.Change.Swap }
        assertEquals(listOf(today.plusDays(6), today.plusDays(20), today.plusDays(27)).take(sun.size), sun.map { it.date })
        assertEquals(listOf("Long A", "Long B", "Long A").take(sun.size), sun.map { it.to.name })
        assertTrue(sun.size >= 2)
    }

    @Test fun oneDoubleAWeekEvenInAnOlderScenario() {
        val sc = Planner.Scenario("a", "A", setOf(Planner.Tool.DOUBLE), weeks = 4, doublesPerWeek = 2)
        val all = Planner.changes(data(), sc).map { it.date }
        assertTrue(all.isNotEmpty() && all.groupBy { Doubles.monday(it) }.all { it.value.size == 1 })
        val has = Planner.Ev(900, today.plusDays(8), "Run", "Evening jog", 1800, 15.0, null)
        assertTrue("a week with a double gets no other", Planner.changes(data(listOf(has)), sc).none { Doubles.monday(it.date) == Doubles.monday(has.date) })
    }

    @Test fun theProjectionIsIntervalsOwnWhenNothingChanges() {
        val d = data()
        val s = Planner.project(d)!!
        assertEquals(today, s.dates.first())
        for (day in listOf(today, today.plusDays(20), today.plusDays(69))) assertEquals(d.byDate[day]!!.ctl, s.ctlOn(day)!!, 1e-9)
    }

    @Test fun stepsAreResizedTheWayTheyAreWritten() {
        assertEquals("2x\n- 45m 60-65% HR press lap", Planner.resizeSteps(easySteps, 60, 90))
        assertEquals("- 90m 61-65%", Planner.resizeSteps("- 60m 61-65%", 60, 90))
        // odd minutes in a repeat, or several steps: the extra goes after the block, with the first step's target
        assertEquals("2x\n- 30m 60% HR\n\n- 15m 60% HR", Planner.resizeSteps("2x\n- 30m 60% HR", 60, 75))
        assertEquals("Warmup\n- 10m 60% HR\n\n- 40m 70% HR\n\nCooldown\n- 10m 60% HR\n\n- 30m 60% HR", Planner.resizeSteps("Warmup\n- 10m 60% HR\n\n- 40m 70% HR\n\nCooldown\n- 10m 60% HR", 60, 90))
        assertNull(Planner.resizeSteps("Just run easy", 60, 90))
        assertNull(Planner.resizeSteps(null, 60, 90))
        assertEquals("90m Easy", Planner.resizedName("60m Easy", 60, 90))
        assertEquals("Easy hour", Planner.resizedName("Easy hour", 60, 90))
        assertEquals("60-65% HR press lap", Planner.stepTarget(easySteps))
    }

    @Test fun easyRunsGetLongerEveryThirdWeek() {
        val d = data()
        val ch = Planner.changes(d, Planner.Scenario("a", "A", setOf(Planner.Tool.EASY_LONG), weeks = 6, easyEvery = 3))
        // the window starts tomorrow, so this week has only its Friday; then the fourth week
        assertEquals(listOf(LocalDate.of(2025, 3, 14), LocalDate.of(2025, 3, 31), LocalDate.of(2025, 4, 4)), ch.map { it.date })
        val r = ch.first() as Planner.Change.Resize
        assertEquals("90m Easy", r.newName); assertEquals("2x\n- 45m 60-65% HR press lap", r.newDescription)
        assertEquals(15.0, r.loadDelta, 1e-9); assertEquals(30, r.minutesDelta); assertTrue(r.estimate)
    }

    @Test fun theLongRunTakesLibraryWorkoutsInTurn() {
        val d = data()
        val ch = Planner.changes(d, Planner.Scenario("a", "A", setOf(Planner.Tool.SUNDAY, Planner.Tool.MIDWEEK), weeks = 4, sunday = listOf("Long A", "Long B"), midweek = listOf("Mid A")))
        val sun = ch.filter { it.tool == Planner.Tool.SUNDAY }.map { it as Planner.Change.Swap }
        assertEquals(listOf("Long A", "Long B", "Long A", "Long B"), sun.map { it.to.name })
        assertEquals(listOf(30.0, 10.0, 30.0, 10.0), sun.map { it.loadDelta })
        assertTrue(sun.all { it.date.dayOfWeek == DayOfWeek.SUNDAY && !it.estimate })
        val mid = ch.filter { it.tool == Planner.Tool.MIDWEEK }
        assertEquals(4, mid.size); assertTrue(mid.all { it.date.dayOfWeek == DayOfWeek.WEDNESDAY && it.loadDelta == 15.0 && it.minutesDelta == 30 })
        // nothing picked: the tool does nothing
        assertTrue(Planner.changes(d, Planner.Scenario("b", "B", setOf(Planner.Tool.SUNDAY), weeks = 4)).isEmpty())
    }

    @Test fun ridesAndWalksUseYourLibraryAndSkipDaysThatHaveOne() {
        val ride = Planner.Ev(900, today.plusDays(2), "Ride", "Own ride", 1800, 9.0, "- 30m 40-60% HR")
        val d = data(extra = listOf(ride))
        assertEquals(0.3, Planner.rideRate(d).first, 1e-9)      // from the ride you planned yourself
        assertEquals(0.3, Planner.rideRate(data()).first, 1e-9) // none planned: the gentlest of the library's easy rides, not the hard one
        assertEquals("40-60% HR", Planner.rideRate(data()).second)
        val ch = Planner.changes(d, Planner.Scenario("a", "A", setOf(Planner.Tool.BIKE, Planner.Tool.BIKE_WEEKEND, Planner.Tool.WALKS), weeks = 2, bikeMin = 30, bikeWeekendMin = 10, walkMin = 20))
        val bikes = ch.filter { it.tool == Planner.Tool.BIKE }.map { it as Planner.Change.Add }
        assertFalse(bikes.any { it.date == ride.date })
        assertEquals(8, bikes.size)                              // Tue to Fri less the day with a ride, then Mon to Fri
        assertEquals("3x\n- 10m 40-60% HR", bikes.first().description); assertEquals(9.0, bikes.first().loadDelta, 1e-9); assertEquals("30m Easy Bike", bikes.first().name)
        val we = ch.filter { it.tool == Planner.Tool.BIKE_WEEKEND }.map { it as Planner.Change.Add }
        assertEquals(4, we.size); assertEquals("- 10m 40-60% HR", we.first().description)
        val walks = ch.filter { it.tool == Planner.Tool.WALKS }.map { it as Planner.Change.Add }
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), walks.map { it.date.dayOfWeek }.toSet())
        assertEquals("- 20m 40-50% HR", walks.first().description); assertEquals(3.0, walks.first().loadDelta, 1e-9)
    }

    @Test fun theToolsSharesAddUpToTheWholeChange() {
        val d = data()
        val sc = Planner.Scenario("a", "A", Planner.Tool.values().toSet(), weeks = 6, sunday = listOf("Long A", "Long B"), midweek = listOf("Mid A"))
        val base = Planner.result(d, null, null)!!; val r = Planner.result(d, sc, null)!!
        assertEquals("no faster session without a workout picked", Planner.Tool.values().toSet() - Planner.Tool.XFACTOR, r.shares.keys)
        assertEquals(r.series.ctlOn(r.horizon)!! - base.series.ctlOn(r.horizon)!!, r.shares.values.sum(), 1e-9)
        assertTrue(r.shares.values.all { it > 0 })
        // a walk counts 80% toward Fitness and 10% toward Fatigue, as intervals.icu is set
        val walk = Planner.result(d, Planner.Scenario("w", "W", setOf(Planner.Tool.WALKS), weeks = 6, walkMin = 60), null)!!
        val day = today.plusDays(30)
        val fitUp = walk.series.ctlOn(day)!! - base.series.ctlOn(day)!!
        val formDown = base.series.formOn(day)!! - walk.series.formOn(day)!!
        assertTrue(fitUp > 0); assertTrue("Form barely moves: $formDown", formDown < 0)
    }

    @Test fun theDipIsFoundAndTheLineWithoutItIsHigher() {
        val d = data()
        val dip = Planner.dip(d)!!
        assertEquals(today.minusDays(14), dip.start); assertEquals(today.minusDays(1), dip.end)
        assertEquals(d.byDate[today.minusDays(15)]!!.ctl, dip.before, 1e-9)
        val gap = dip.gapOn(today.minusDays(1), d.byDate[today.minusDays(1)]!!.ctl)!!
        assertTrue("the dip cost $gap", gap > 5)
        // the line is your four weeks before the dip, carried on: it does not move when the plan does
        val heavier = Planner.Data(today, d.rows.map { if (it.date.isAfter(today)) it.copy(fit = it.fit + 40, ctl = it.ctl + 5) else it }, d.events, d.lib)
        assertEquals(dip.line, Planner.dip(heavier)!!.line)
        assertEquals(dip.before, dip.line[dip.start]!!, 1.0)
        // never under where Fitness stood: a light spell before the dip does not pull the line down
        assertTrue(dip.line.values.min() >= dip.before - 1.0)
        val light = Planner.Data(today, d.rows.map { if (it.date.isBefore(today.minusDays(14))) it.copy(fit = 10.0) else it }, d.events, d.lib)
        val ld = Planner.dip(light)!!
        assertEquals(ld.before, ld.line[today.plusDays(60)]!!, 1.5)
        val base = Planner.result(d, null, dip)!!
        assertNull("the plan never gets level by itself", base.level)
        val big = Planner.result(d, Planner.Scenario("a", "A", setOf(Planner.Tool.BIKE, Planner.Tool.EASY_LONG, Planner.Tool.DOUBLE), weeks = 9, bikeMin = 60), dip)!!
        assertNotNull(big.level); assertNotNull(big.back); assertTrue(base.back == null || big.back!! < base.back!!)
        assertTrue(big.lowestForm!! < base.lowestForm!!)
        // a trip sets the dip's days, whatever Fitness did
        val t = Planner.dip(d, today.minusDays(10), today.minusDays(3))!!
        assertEquals(today.minusDays(10), t.start); assertEquals(today.minusDays(3), t.end)
        // no dip: steady history
        val flat = Planner.Data(today, d.rows.map { it.copy(ctl = 50.0) }, d.events, d.lib)
        assertNull(Planner.dip(flat))
    }

    @Test fun nothingIsAddedBeforeATripEnds() {
        val d = data().startingAfter(today.plusDays(4))          // away until Friday
        val sc = Planner.Scenario("a", "A", setOf(Planner.Tool.BIKE, Planner.Tool.EASY_LONG), weeks = 2)
        val ch = Planner.changes(d, sc)
        assertEquals(today.plusDays(7), ch.minOf { it.date })   // the first weekday after it
        assertEquals(today.plusDays(5), Planner.window(d, sc).first)
        assertEquals(today.plusDays(1), Planner.window(data(), sc).first)
    }

    @Test fun raceDaysAndTestsAreLeftAlone() {
        val fri = LocalDate.of(2025, 3, 21)
        val d = data(extra = listOf(Planner.Ev(901, fri.plusDays(1), "Run", "5K TT", 1500, 60.0, null)))
        val ch = Planner.changes(d, Planner.Scenario("a", "A", setOf(Planner.Tool.EASY_LONG, Planner.Tool.DOUBLE), weeks = 3))
        assertFalse(ch.any { it.date == fri })
        assertTrue(ch.any { it.date == fri.minusDays(7) })
        // done sessions are not touched either
        val done = data(change = { if (it.date == fri) it.copy(paired = true) else it })
        assertFalse(Planner.changes(done, Planner.Scenario("a", "A", setOf(Planner.Tool.EASY_LONG), weeks = 3)).any { it.date == fri })
    }

    @Test fun allowingForMissedDaysLowersTheLineAndWritesNothingExtra() {
        val d = data()
        val sc = Planner.Scenario("a", "A", setOf(Planner.Tool.EASY_LONG, Planner.Tool.BIKE), weeks = 8)
        val full = Planner.result(d, sc, null)!!; val real = Planner.result(d, sc.copy(realistic = true), null)!!
        assertTrue(real.changes.any { !it.writes })
        assertEquals(full.writes.size, real.writes.size)
        assertTrue(real.series.ctlOn(real.horizon)!! < full.series.ctlOn(full.horizon)!!)
    }

    @Test fun onceAppliedTheSameScenarioHasNothingLeftToChange() {
        val d = data()
        val sc = Planner.Scenario("a", "A", setOf(Planner.Tool.EASY_LONG, Planner.Tool.SUNDAY, Planner.Tool.DOUBLE, Planner.Tool.BIKE), weeks = 3, sunday = listOf("Long A"))
        val ch = Planner.changes(d, sc)
        assertTrue(ch.size > 10)
        val swaps = ch.filterIsInstance<Planner.Change.Swap>().associateBy { it.ev.id }; val sizes = ch.filterIsInstance<Planner.Change.Resize>().associateBy { it.ev.id }
        val added = ch.filterIsInstance<Planner.Change.Add>().mapIndexed { i, a -> Planner.Ev(2000L + i, a.date, a.type, a.name, a.minutes * 60, a.loadDelta, a.description) }
        val after = data(extra = added) { e ->
            swaps[e.id]?.let { e.copy(name = it.to.name, description = it.to.description, seconds = it.to.seconds) }
                ?: sizes[e.id]?.let { e.copy(name = it.newName, description = it.newDescription, seconds = it.toMin * 60) } ?: e
        }
        assertEquals(emptyList<Planner.Change>(), Planner.changes(after, sc))
    }

    // ------------------------------------------------------------------ weekly limits, ticks, and getting back by a date

    @Test fun weeksOverTheLimitAreMarked() {
        val d = data()
        val r = Planner.result(d, Planner.Scenario("a", "A", setOf(Planner.Tool.BIKE, Planner.Tool.EASY_LONG), weeks = 4), null)!!
        val until = today.plusDays(27)
        val w = Planner.weeks(d, r.series, r.changes, Planner.Limits(2.0, -30.0), until)
        assertEquals((0..3).map { today.plusDays(6 + 7L * it) }, w.map { it.end })
        assertEquals(r.series.ctlOn(today.plusDays(13))!! - r.series.ctlOn(today.plusDays(6))!!, w[1].gain, 1e-9)
        assertEquals("the first week counts from last Sunday's own Fitness", r.series.ctlOn(today.plusDays(6))!! - d.byDate[today.minusDays(1)]!!.ctl, w[0].gain, 1e-9)
        assertEquals(week.values.sum() + r.changes.filter { it.date <= today.plusDays(6) }.sumOf { it.loadDelta }, w[0].load, 0.01)
        assertTrue("a low limit marks them", Planner.weeks(d, r.series, r.changes, Planner.Limits(0.1, -30.0), until).all { it.overRamp })
        assertFalse("shown as +2.0 is not over +2.0", Planner.overRamp(2.04, Planner.Limits(2.0)))
        assertTrue(Planner.overRamp(2.06, Planner.Limits(2.0)))
        assertFalse(Planner.overForm(-30.4, Planner.Limits())); assertTrue(Planner.overForm(-30.6, Planner.Limits()))
    }

    @Test fun onlyTickedChangesCount() {
        val d = data(); val sc = Planner.Scenario("a", "A", setOf(Planner.Tool.BIKE, Planner.Tool.EASY_LONG), weeks = 3)
        val all = Planner.result(d, sc, null)!!
        assertEquals("each change has its own key", all.writes.size, all.writes.map { Planner.key(it) }.toSet().size)
        val off = Planner.key(all.writes.first())
        val less = Planner.result(d, sc, null) { Planner.key(it) != off }!!
        assertEquals(all.writes.size - 1, less.writes.size)
        assertTrue(less.series.ctlOn(all.horizon)!! < all.series.ctlOn(all.horizon)!!)
        val none = Planner.result(d, sc, null) { false }!!
        assertEquals(Planner.result(d, null, null)!!.series.ctlOn(all.horizon)!!, none.series.ctlOn(all.horizon)!!, 1e-9)
    }

    @Test fun theLightestMixThatReachesTheNumber() {
        val d = data(); val by = today.plusDays(34)
        val base = Planner.project(d)!!.ctlOn(by)!!
        val tools = setOf(Planner.Tool.EASY_LONG, Planner.Tool.DOUBLE, Planner.Tool.BIKE, Planner.Tool.BIKE_WEEKEND, Planner.Tool.WALKS)
        val ask = PlannerSolve.Ask(PlannerSolve.Goal.NUMBER, by, tools, number = Math.round((base + 2) * 10) / 10.0, limits = Planner.Limits(6.0, -50.0))
        val a = PlannerSolve.solve(d, null, ask)!!
        assertFalse(a.already); assertTrue(a.ways.isNotEmpty())
        assertEquals("Least extra time", a.ways[0].title)
        assertTrue(a.ways.all { it.minutes >= a.ways[0].minutes })
        assertTrue(a.ways.filter { it.title == "No extra running" }.all { w -> w.scenario.on.none { it in PlannerSolve.RUN_TOOLS } })
        // the quick sums agree with the planner's own projection
        for (w in a.ways) {
            val guard = Planner.guardDays(d)
            val r = Planner.result(d, w.scenario, null) { !(it is Planner.Change.Add && it.date in guard) }!!
            assertEquals(r.series.ctlOn(by)!!, w.ctl, 1e-6)
            assertTrue(w.ctl >= ask.number - 0.05)
            assertTrue(PlannerSolve.words(w.scenario).isNotBlank())
        }
    }

    @Test fun tooSoonNamesTheFirstDateThatWorks() {
        val d = data(); val dip = Planner.dip(d)
        val tools = setOf(Planner.Tool.EASY_LONG, Planner.Tool.BIKE, Planner.Tool.WALKS)
        val by = PlannerSolve.firstSunday(d)
        val a = PlannerSolve.solve(d, dip, PlannerSolve.Ask(PlannerSolve.Goal.BEFORE, by, tools, limits = Planner.Limits(3.0, -30.0)))!!
        assertFalse(a.already); assertTrue(a.ways.isEmpty())
        assertTrue("${a.earliest}", a.earliest == null || a.earliest!!.isAfter(by))
        val there = PlannerSolve.solve(d, dip, PlannerSolve.Ask(PlannerSolve.Goal.NUMBER, by, tools, number = 10.0))!!
        assertTrue(there.already)
        assertTrue("no tools, no ways", PlannerSolve.solve(d, dip, PlannerSolve.Ask(PlannerSolve.Goal.NUMBER, by, emptySet(), number = 200.0))!!.ways.isEmpty())
    }

    @Test fun aWeekOverTheLimitIsNeverAdded() {
        val d = data(); val by = today.plusDays(41); val lim = Planner.Limits(2.5, -30.0)
        val base = Planner.project(d)!!
        val before = Planner.weeks(d, base, emptyList(), lim, by).filter { it.over }.map { it.end }.toSet()
        val a = PlannerSolve.solve(d, null, PlannerSolve.Ask(PlannerSolve.Goal.NUMBER, by, Planner.Tool.values().toSet() - Planner.Tool.SUNDAY - Planner.Tool.MIDWEEK, number = Math.round((base.ctlOn(by)!! + 1.5) * 10) / 10.0, limits = lim))!!
        for (w in a.ways) {
            val guard = Planner.guardDays(d)
            val r = Planner.result(d, w.scenario, null) { !(it is Planner.Change.Add && it.date in guard) }!!
            assertTrue(w.title, before.containsAll(Planner.weeks(d, r.series, r.changes, lim, by).filter { it.over }.map { it.end }))
        }
    }

    @Test fun whatIsSavedReadsBackTheSame() {
        val sc = Planner.Scenario("a", "A plan", setOf(Planner.Tool.SUNDAY, Planner.Tool.WALKS), weeks = 5, sunday = listOf("Long A", "Long B"), easyTo = 75, easyEvery = 3,
            doublesPerWeek = 2, doubleMin = 30, bikeMin = 40, bikeWeekendMin = 20, walkMin = 30, realistic = true)
        assertEquals(sc, PlannerStore.scenario(JSONObject(PlannerStore.toJson(sc).toString())))
        val d = data()
        val back = PlannerStore.data(JSONObject(PlannerStore.toJson(d).toString()))
        assertEquals(d.rows, back.rows); assertEquals(d.events, back.events); assertEquals(d.lib, back.lib); assertEquals(d.today, back.today); assertEquals(d.factors, back.factors)
        val u = PlannerStore.UndoRec("2025-03-10", "A plan", listOf(PlannerStore.Old(5, "60m Easy", easySteps, 3600), PlannerStore.Old(6, "Plain", null, 0)), listOf(7L, 8L))
        val u2 = PlannerStore.UndoRec.fromJson(u.toJson())!!
        assertEquals(listOf(5L, 6L), u2.changed.map { it.id }); assertEquals(easySteps, u2.changed[0].description); assertNull(u2.changed[1].description)
        assertEquals(listOf(7L, 8L), u2.created); assertEquals("A plan", u2.label)
        // rows and events as intervals.icu sends them
        val row = PlannerFlow.row(JSONObject("""{"id":"2025-03-10","ctl":50.5,"atl":40.25,"ctlLoad":33.0,"atlLoad":30.5}"""))!!
        assertEquals(Planner.Row(today, 50.5, 40.25, 33.0, 30.5), row)
        assertNull(PlannerFlow.row(JSONObject("""{"id":"2025-03-10","ctl":null,"atl":null}""")))
        val ev = PlannerFlow.event(JSONObject("""{"id":9,"category":"WORKOUT","type":"Run","name":"60m Easy","start_date_local":"2025-03-10T00:00:00","moving_time":3600,"icu_training_load":30,"description":"- 60m","paired_activity_id":null}"""))!!
        assertEquals(Planner.Ev(9, today, "Run", "60m Easy", 3600, 30.0, "- 60m"), ev)
        assertTrue(PlannerFlow.event(JSONObject("""{"id":10,"category":"RACE_A","type":"Run","name":"Race","start_date_local":"2025-03-16T09:00:00"}"""))!!.race)
        assertNull(PlannerFlow.event(JSONObject("""{"id":11,"category":"NOTE","name":"A note","start_date_local":"2025-03-16T00:00:00"}""")))
    }
}
