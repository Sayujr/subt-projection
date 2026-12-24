package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Plates, the warm-up suggestion, and what warm-up sets do (and don't do) to a workout. Pure; every weight is made up. */
class WarmupPlanTest {
    private fun kg(lb: Double) = GymLogCalc.kg(lb)
    private fun lbs(l: List<WarmSet>) = l.map { Plates.shownLb(it.kg!!) to it.reps }
    private val rig = WarmRig("Gym A", 45.0, Plates.DEFAULT, WarmupPlan.DEFAULT_STEPS, 5.0)
    private val BAR = WarmupPlan.Gear.BAR
    private val OTHER = WarmupPlan.Gear.OTHER
    private fun side(lb: Double, plates: List<Double> = Plates.DEFAULT, bar: Double = 45.0) = Plates.load(lb, bar, plates)

    // ---------------------------------------------------------------- plates

    @Test fun platesForEachSide() {
        assertEquals("45 + 45", Plates.text(side(225.0)))
        assertEquals("45 + 10 + 10 + 2.5", Plates.text(side(180.0)))
        assertEquals("10 + 10 + 2.5", Plates.text(side(90.0)))
        assertEquals("bar only", Plates.text(side(45.0)))
        assertEquals("45", Plates.text(side(135.0)))
    }

    @Test fun weightsThatCantBeLoadedNameTheClosest() {
        val l = side(181.0)
        assertFalse(l.exact); assertEquals(180.0, l.total, 0.0); assertEquals(181.0, l.target, 0.0)
        // 182.5 lies between 180 and 185: the lighter one
        assertEquals("closest 180 lb: 45 + 10 + 10 + 2.5", Plates.text(side(182.5)))
        // with 1.25 plates it can be made
        assertEquals("45 + 10 + 10 + 2.5 + 1.25", Plates.text(side(182.5, Plates.DEFAULT + 1.25)))
        assertEquals("closest 182.5 lb: 45 + 10 + 10 + 2.5 + 1.25", Plates.text(side(183.0, Plates.DEFAULT + 1.25)))
        assertEquals("under the bar", "closest 45 lb: bar only", Plates.text(side(30.0)))
        assertEquals("no plates at all", "closest 45 lb: bar only", Plates.text(side(135.0, emptyList())))
    }

    @Test fun oddPlateSets() {
        // taking the biggest plate first would leave 45 + nothing here
        assertEquals("35 + 35", Plates.text(side(185.0, listOf(45.0, 35.0))))
        assertEquals("25 + 25", Plates.text(side(145.0, listOf(45.0, 25.0))))
        assertEquals("closest 135 lb: 45", Plates.text(side(150.0, listOf(45.0))))
        assertEquals("a lighter bar", "45 + 5", Plates.text(side(135.0, bar = 35.0)))
    }

    @Test fun kilosWorkTheSame() {
        val kilo = listOf(20.0, 15.0, 10.0, 5.0, 2.5, 1.25)
        assertEquals("20 + 20", Plates.text(side(100.0, kilo, 20.0)))
        assertEquals("20 + 1.25", Plates.text(side(62.5, kilo, 20.0)))
        // a weight Hevy stored in kilos, rounded to a tenth, still reads as the pounds it was
        assertEquals("45 + 45", Plates.text(Plates.forKg(102.1, 45.0, Plates.DEFAULT)!!))
        assertEquals("bar only", Plates.text(Plates.forKg(20.4, 45.0, Plates.DEFAULT)!!))
        assertNull(Plates.forKg(null, 45.0, Plates.DEFAULT)); assertNull(Plates.forKg(0.0, 45.0, Plates.DEFAULT))
    }

    @Test fun plateListsAreStoredAsText() {
        assertEquals("45,25,2.5,1.25", Plates.format(listOf(2.5, 45.0, 1.25, 25.0, 45.0)))
        assertEquals(listOf(45.0, 2.5), Plates.parse("2.5, 45,x,-3,900"))
        assertEquals(emptyList<Double>(), Plates.parse(""))
    }

    // ---------------------------------------------------------------- suggestion

    @Test fun suggestionForABarbell() {
        assertEquals(listOf(45.0 to 10, 90.0 to 5, 135.0 to 5, 180.0 to 3), lbs(WarmupPlan.suggest(kg(225.0), BAR, "Squat (Barbell)", rig)))
        // only what the gym's plates can make
        val bigOnly = WarmRig("Gym A", 45.0, listOf(45.0, 25.0), WarmupPlan.DEFAULT_STEPS, 5.0)
        assertEquals(listOf(45.0 to 10, 95.0 to 5, 135.0 to 5, 185.0 to 3), lbs(WarmupPlan.suggest(kg(225.0), BAR, "Squat (Barbell)", bigOnly)))
    }

    @Test fun smallWorkWeightsDropSteps() {
        // 40% and 60% of 65 are under the bar; 80% is 52 lb: 50
        assertEquals(listOf(45.0 to 10, 50.0 to 3), lbs(WarmupPlan.suggest(kg(65.0), BAR, "Bench Press (Barbell)", rig)))
        assertEquals(listOf(45.0 to 10), lbs(WarmupPlan.suggest(kg(50.0), BAR, "Bench Press (Barbell)", rig)))
        assertTrue("work at the bar", WarmupPlan.suggest(kg(45.0), BAR, "Bench Press (Barbell)", rig).isEmpty())
        // 45 and 45 the same after rounding to one big plate: once, and never the work weight itself
        val one = WarmRig("Gym A", 45.0, listOf(45.0), listOf(WarmStep(60, 5), WarmStep(70, 4), WarmStep(95, 1)), 5.0)
        assertEquals(listOf(135.0 to 5), lbs(WarmupPlan.suggest(kg(225.0), BAR, "Squat (Barbell)", one)))
    }

    @Test fun dumbbellsAndMachinesRoundToFivePounds() {
        assertEquals(listOf(20.0 to 5, 30.0 to 5, 40.0 to 3), lbs(WarmupPlan.suggest(kg(50.0), OTHER, "Bench Press (Dumbbell)", rig)))
        assertEquals("small ones: doubles and the work weight dropped", listOf(5.0 to 5), lbs(WarmupPlan.suggest(kg(10.0), OTHER, "Lateral Raise (Dumbbell)", rig)))
        val ten = WarmRig("Gym A", 45.0, Plates.DEFAULT, WarmupPlan.DEFAULT_STEPS, 10.0)
        assertEquals(listOf(50.0 to 5, 70.0 to 5, 100.0 to 3), lbs(WarmupPlan.suggest(kg(120.0), OTHER, "Leg Press (Machine)", ten)))
    }

    @Test fun noSuggestionWithoutAWorkWeightOrForBodyweight() {
        assertTrue(WarmupPlan.suggest(null, BAR, "Squat (Barbell)", rig).isEmpty())
        assertTrue(WarmupPlan.suggest(0.0, OTHER, "Leg Press (Machine)", rig).isEmpty())
        assertTrue(WarmupPlan.suggest(kg(50.0), WarmupPlan.Gear.NONE, "Plank", rig).isEmpty())
        assertTrue(WarmupPlan.suggest(kg(50.0), OTHER, "Pull Up (Weighted)", rig).isEmpty())
        assertNull("warm-ups aren't a work weight", WarmupPlan.topKg(PEx("r0", "t", "Squat (Barbell)", 90, "", listOf(PSet("warmup", 40.0, 5, null), PSet("normal", null, 5, null)))))
    }

    @Test fun barbellsAreFoundByName() {
        fun g(t: String, timed: Boolean = false, w: Boolean = true) = WarmupPlan.gear(t, timed, w)
        for (t in listOf("Squat (Barbell)", "Romanian Deadlift (Barbell)", "Bent Over Row (Barbell)", "Back squat", "Deadlift", "Front Squat", "Hang Clean (Barbell)", "Squat Barbell")) assertEquals(t, BAR, g(t))
        for (t in listOf("Bench Press (Dumbbell)", "Squat (Smith Machine)", "Deadlift (Trap Bar)", "EZ Bar Biceps Curl", "T Bar Row", "Seated Cable Row - Bar Grip", "Leg Extension (Machine)")) assertEquals(t, OTHER, g(t))
        for (t in listOf("Plank", "Wall Sit", "Pull Up (Assisted)", "Isometric Squat")) assertEquals(t, WarmupPlan.Gear.NONE, g(t))
        assertEquals("a timed hold", WarmupPlan.Gear.NONE, g("Squat (Barbell)", timed = true))
        assertEquals("bodyweight", WarmupPlan.Gear.NONE, g("Push Up", w = false))
        assertEquals("a machine with no weight planned yet", OTHER, g("Leg Extension (Machine)", w = false))
    }

    @Test fun stepsAreStoredAsText() {
        assertEquals("bar:10,40:5,60:5,80:3", WarmupPlan.formatSteps(WarmupPlan.DEFAULT_STEPS))
        assertEquals(listOf("Bar × 10", "50% × 4"), WarmupPlan.parseSteps("bar:10,50:4,120:3,x,60:0")!!.map { it.text })
        assertNull("nothing stored: the default", WarmupPlan.parseSteps(null))
        assertEquals("all removed stays empty", 0, WarmupPlan.parseSteps("")!!.size)
    }

    // ---------------------------------------------------------------- in a workout

    private fun work(n: Int, lb: Double, reps: Int) = List(n) { PSet("normal", kg(lb), reps, null) }
    private val plan = listOf(
        PEx("r0", "t-sq", "Squat (Barbell)", 120, "", work(3, 225.0, 5)),
        PEx("r1", "t-bp", "Bench Press (Barbell)", 120, "", listOf(PSet("warmup", kg(45.0), 10, null, "{\"type\":\"warmup\"}"), PSet("warmup", kg(95.0), 5, null)) + work(3, 135.0, 5)),
        PEx("r2", "t-cu", "Bicep Curl (Dumbbell)", 60, "", work(2, 25.0, 12)),
    )
    private val day = LocalDate.of(2030, 3, 5)
    private fun fresh() = GymLogCalc.start("R1", "Lower A", 42L, false, 1_000_000L, plan)
    private fun entry(vararg x: WarmEx, date: LocalDate = day, ev: Long? = 42L, routine: String? = "R1") = WarmEntry(date, ev, routine, x.toList())
    private fun ws(lb: Double, reps: Int) = WarmSet(kg(lb), reps)
    private fun doAll(st: LState) { for (e in st.exercises) for (i in e.sets.indices) GymLogCalc.tick(st, e.key, i, true, 1_100_000L + i) }
    private fun shape(sets: List<LSet>) = sets.map { it.type + " " + GymLogCalc.lbNum(it.kg!!) + "×" + it.reps }
    private fun pshape(sets: List<PSet>) = sets.map { it.type + " " + GymLogCalc.lbNum(it.kg!!) + "×" + it.reps }

    @Test fun nothingChangesWithoutSavedWarmups() {
        val st = fresh()
        assertEquals(0, WarmupPlan.applyTo(st, null))
        assertEquals(plan.map { pshape(it.sets) }, st.exercises.map { shape(it.sets) })
        doAll(st)
        assertTrue("the routine's own warm-ups aren't asked about", GymLogCalc.changes(st).isEmpty())
        assertEquals(plan.map { pshape(it.sets) }, GymLogCalc.apply(st, emptyList()).map { pshape(it.sets) })
    }

    @Test fun savedOnesGoBeforeTheWorkSetsAndNotTwice() {
        val st = fresh()
        val n = WarmupPlan.applyTo(st, entry(
            WarmEx("t-sq", "Squat (Barbell)", 0, listOf(ws(45.0, 10), ws(135.0, 5))),
            WarmEx("t-bp", "Bench Press (Barbell)", 0, listOf(ws(45.0, 10), ws(95.0, 5), ws(115.0, 3))),   // the routine's two were the starting point
            WarmEx("t-gone", "Old exercise", 0, listOf(ws(20.0, 10)))))
        assertEquals(2, n)
        assertEquals(listOf("warmup 45×10", "warmup 135×5", "normal 225×5", "normal 225×5", "normal 225×5"), shape(st.ex("r0")!!.sets))
        assertEquals(listOf("warmup 45×10", "warmup 95×5", "warmup 115×3"), shape(st.ex("r1")!!.sets.filter { it.warmup }))
        assertEquals("the plan is still Hevy's", 2, st.plan[1].sets.count { it.warmup })
        assertTrue(st.exercises.none { it.title == "Old exercise" })
        // saved as none: the routine's are left out today
        val none = fresh(); WarmupPlan.applyTo(none, entry(WarmEx("t-bp", "Bench Press (Barbell)", 0, emptyList())))
        assertEquals(0, none.ex("r1")!!.sets.count { it.warmup })
    }

    @Test fun theSameExerciseTwiceKeepsItsOwnWarmups() {
        val twice = listOf(PEx("r0", "t-sq", "Squat (Barbell)", 90, "", work(1, 225.0, 5)), PEx("r1", "t-sq", "Squat (Barbell)", 90, "", work(1, 185.0, 8)))
        val st = GymLogCalc.start("R1", "Lower A", null, false, 0L, twice)
        assertEquals(listOf(0, 1), WarmupPlan.nths(twice.map { it.templateId }))
        WarmupPlan.applyTo(st, entry(WarmEx("t-sq", "Squat (Barbell)", 1, listOf(ws(95.0, 5)))))
        assertEquals(1, st.exercises[0].sets.size); assertEquals(2, st.exercises[1].sets.size)
    }

    @Test fun suggestionAtTheGymKeepsTheRunningRestOnItsSet() {
        val st = fresh(); val e = st.ex("r0")!!
        assertTrue(WarmupPlan.canSuggest(e))
        assertFalse("has some already", WarmupPlan.canSuggest(st.ex("r1")!!))
        GymLogCalc.tick(st, "r0", 0, true, 1_010_000L)
        assertFalse("work has started", WarmupPlan.canSuggest(e))
        WarmupPlan.insert(st, e, listOf(ws(45.0, 10), ws(135.0, 5)))
        assertEquals(2, st.restSet); assertTrue(e.sets[2].done)
    }

    @Test fun keepIsAskedOnceAndOffAtFirst() {
        val st = fresh()
        WarmupPlan.applyTo(st, entry(WarmEx("t-sq", "Squat (Barbell)", 0, listOf(ws(45.0, 10), ws(135.0, 5))), WarmEx("t-bp", "Bench Press (Barbell)", 0, listOf(ws(45.0, 10), ws(95.0, 5)))))
        doAll(st)
        val ch = GymLogCalc.changes(st)
        assertEquals("bench has the same ones as the routine", listOf(GymLogCalc.Kind.WARMUP), ch.map { it.kind })
        assertEquals("Squat (Barbell), warm-up sets: 45 × 10, 135 × 5 lb", ch[0].text)
        assertFalse("just today unless you choose Keep", ch[0].ticked)
        assertEquals(plan.map { pshape(it.sets) }, GymLogCalc.apply(st, ch).map { pshape(it.sets) })
        ch[0].ticked = true
        val out = GymLogCalc.apply(st, ch)
        assertEquals(listOf("warmup 45×10", "warmup 135×5", "normal 225×5", "normal 225×5", "normal 225×5"), pshape(out[0].sets))
        assertEquals(pshape(plan[1].sets), pshape(out[1].sets))
    }

    @Test fun keepAddsToTheRoutinesOwnAndNotUntickedOnes() {
        val st = fresh()
        WarmupPlan.applyTo(st, entry(WarmEx("t-bp", "Bench Press (Barbell)", 0, listOf(ws(45.0, 10), ws(95.0, 5), ws(115.0, 3)))))
        val e = st.ex("r1")!!
        for (i in 3 until e.sets.size) GymLogCalc.tick(st, "r1", i, true, 1_100_000L)
        assertTrue("no warm-up set was done: not asked", GymLogCalc.changes(st).none { it.kind == GymLogCalc.Kind.WARMUP })
        GymLogCalc.tick(st, "r1", 2, true, 1_100_000L)
        val ch = GymLogCalc.changes(st); ch.first { it.kind == GymLogCalc.Kind.WARMUP }.ticked = true
        val kept = GymLogCalc.apply(st, ch)[1].sets
        assertEquals(listOf("warmup 45×10", "warmup 95×5", "warmup 115×3"), pshape(kept.filter { it.warmup }))
        assertNotNull("the routine's own set keeps Hevy's fields", kept[0].raw)
    }

    @Test fun addedExerciseTakesItsWarmupsOnlyWithKeep() {
        val st = fresh()
        val x = GymLogCalc.added(st, "t-row", "Bent Over Row (Barbell)", false, work(2, 95.0, 8))
        st.exercises.add(x); WarmupPlan.insert(st, x, listOf(ws(45.0, 10)))
        for (i in x.sets.indices) GymLogCalc.tick(st, x.key, i, true, 1_100_000L)
        val ch = GymLogCalc.changes(st)
        assertEquals(listOf("normal 95×8", "normal 95×8"), pshape(GymLogCalc.apply(st, ch).first { it.templateId == "t-row" }.sets))
        ch.first { it.kind == GymLogCalc.Kind.WARMUP }.ticked = true
        assertEquals(1, GymLogCalc.apply(st, ch).first { it.templateId == "t-row" }.sets.count { it.warmup })
    }

    // ---------------------------------------------------------------- they never count as work

    @Test fun warmupsDontCountAsWork() {
        val with = fresh()
        WarmupPlan.applyTo(with, entry(WarmEx("t-sq", "Squat (Barbell)", 0, listOf(ws(45.0, 10), ws(135.0, 5), ws(180.0, 3)))))
        doAll(with)
        assertTrue("plan against done", GymLogCalc.changes(with).none { it.kind != GymLogCalc.Kind.WARMUP })
        // load and time estimates of a routine that keeps them
        val kept = GymLogCalc.apply(with, GymLogCalc.changes(with).onEach { it.ticked = true })
        assertEquals(GymLogCalc.planLoad(plan), GymLogCalc.planLoad(kept)); assertEquals(GymLogCalc.formulaSeconds(plan), GymLogCalc.formulaSeconds(kept))
        // volume, counts, verdict, records and the training max from Hevy's copy of the workout
        val w = listOf(Gym.SetLog("normal", 225.0, 5, 8.0), Gym.SetLog("normal", 225.0, 5, 8.0))
        val warm = listOf(Gym.SetLog("warmup", 45.0, 10, null), Gym.SetLog("warmup", 135.0, 5, null), Gym.SetLog("warmup", 180.0, 3, null))
        assertEquals(GymOverload.volume(w, true), GymOverload.volume(warm + w, true), 0.0)
        assertEquals(2, GymOverload.counts(warm + w, true).work)
        val before = listOf(listOf(Gym.SetLog("normal", 215.0, 5, 8.0)))
        assertEquals(GymOverload.prs(w, before, true), GymOverload.prs(warm + w, before, true))
        val a = GymOverload.assess("Squat (Barbell)", w, before); val b = GymOverload.assess("Squat (Barbell)", warm + w, before)
        assertEquals(a.text, b.text); assertEquals(a.overloaded, b.overloaded); assertEquals(a.lastTop, b.lastTop)
        val tm = Gym.TmState(200.0, "2030-01-01", 220.0, 3)
        assertEquals(Gym.advance(tm, "2030-03-05", w).first.tm, Gym.advance(tm, "2030-03-05", warm + w).first.tm, 0.0)
        assertEquals("a warm-up heavier than the work sets is no e1RM either", Gym.advance(tm, "2030-03-05", w).first.best,
            Gym.advance(tm, "2030-03-05", listOf(Gym.SetLog("warmup", 400.0, 5, 8.0)) + w).first.best, 0.0)
    }

    @Test fun muscleGroupWorkSetsLeaveThemOut() {
        val start = day.atTime(12, 0).atZone(java.time.ZoneOffset.UTC).toInstant()
        val sets = listOf(HevySet("warmup", 20.0, 10, null, null), HevySet("warmup", 40.0, 5, null, null), HevySet("normal", 100.0, 5, 8.0, null))
        val t = GymOverload.tally(listOf(HevyWorkout("w1", "Lower A", start, start.plusSeconds(1800), listOf(HevyExercise("Bicep Curl (Dumbbell)", "t", sets)))), day, day, emptyMap(), java.time.ZoneOffset.UTC)
        assertEquals(1, t.work[GymOverload.Group.BICEPS]); assertEquals(2, t.warm[GymOverload.Group.BICEPS])
    }

    // ---------------------------------------------------------------- which day

    private val sq = WarmEx("t-sq", "Squat (Barbell)", 0, listOf(WarmSet(20.0, 10)))
    private val iso = WarmEx("t-le", "Leg Extension (Machine)", 0, listOf(WarmSet(30.0, 10)))

    @Test fun savedSetsFollowTheirEvent() {
        val l = listOf(entry(sq))
        assertNotNull("moved to another day, same event", WarmupPlan.find(l, day.plusDays(2), 42L, "R1"))
        assertNull(WarmupPlan.find(l, day.plusDays(2), 43L, "R1"))
        // another session of the old day doesn't get them once the app has seen the event elsewhere
        assertNull(WarmupPlan.find(l, day, 43L, "R1") { day.plusDays(2) })
        assertNotNull("removed and put back under a new id", WarmupPlan.find(l, day, 99L, "R1"))
        assertNull(WarmupPlan.find(l, day, 99L, "R2"))
        assertNotNull("saved before there was an event", WarmupPlan.find(listOf(entry(sq, ev = null)), day, 42L, "R2"))
    }

    @Test fun theAppsOwnMoveOfALiftTakesThemAlong() {
        val to = day.plusDays(3)
        val shifts = listOf(WarmupPlan.Shift(day, 42L, Gym.Lift.SQUAT, null), WarmupPlan.Shift(to, 50L, null, Gym.Lift.SQUAT))
        val moved = WarmupPlan.follow(listOf(entry(sq), entry(iso, date = to, ev = 50L)), shifts)
        assertEquals(1, moved.size); assertEquals(to, moved[0].date); assertEquals(50L, moved[0].eventId)
        assertEquals(listOf("t-sq", "t-le"), moved[0].exs.map { it.templateId })
        val back = WarmupPlan.unfollow(moved, setOf(42L, 50L))
        assertEquals(day, back[0].date); assertEquals(42L, back[0].eventId)
        // a change of the same day only (technique, another lift) moves nothing
        val same = WarmupPlan.follow(listOf(entry(sq)), listOf(WarmupPlan.Shift(day, 42L, Gym.Lift.SQUAT, Gym.Lift.BENCH)))
        assertEquals(day, same[0].date)
        // two days swap lifts: each goes to the other
        val swap = WarmupPlan.follow(listOf(entry(sq), entry(iso, date = to, ev = 50L)),
            listOf(WarmupPlan.Shift(day, 42L, Gym.Lift.SQUAT, Gym.Lift.BENCH), WarmupPlan.Shift(to, 50L, Gym.Lift.BENCH, Gym.Lift.SQUAT)))
        assertEquals(setOf(50L to "t-sq", 42L to "t-le"), swap.map { it.eventId to it.exs.single().templateId }.toSet())
    }
}
