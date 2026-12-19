package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gym logger's rules: changes offered at the end, applying the ticked ones, the load estimate and the heart-rate file. Pure, no Android. */
class GymLogTest {
    private fun kg(lb: Double) = GymLogCalc.kg(lb)
    private fun work(n: Int, lb: Double?, reps: Int) = List(n) { PSet("normal", lb?.let { kg(it) }, reps, null) }

    private val plan = listOf(
        PEx("r0", "t-bench", "Bench Press (Barbell)", 120, "", work(4, 135.0, 8)),
        PEx("r1", "t-ohp", "Overhead Press (Barbell)", 120, "", work(4, 85.0, 6)),
        PEx("r2", "t-row", "Seated Cable Row", 90, "", work(3, 110.0, 10)),
        PEx("r3", "t-curl", "Bicep Curl (Dumbbell)", 60, "", work(3, 25.0, 12)),
    )

    private fun fresh() = GymLogCalc.start("R1", "Upper A", 42L, false, 1_000_000L, plan)

    private fun doAll(st: LState, key: String, n: Int = Int.MAX_VALUE, t0: Long = 1_000_000L) {
        val e = st.ex(key)!!
        for (i in 0 until minOf(n, e.sets.size)) GymLogCalc.tick(st, key, i, true, t0 + i * 1000L)
    }

    @Test fun nothingChangedWhenDoneAsPlannedInOrder() {
        val st = fresh()
        for (k in listOf("r0", "r1", "r2", "r3")) doAll(st, k)
        assertTrue(GymLogCalc.changes(st).isEmpty())
        assertFalse(GymLogCalc.orderChanged(st))
    }

    @Test fun changesInPlainWords() {
        val st = fresh()
        // bench: 10 reps instead of 8
        st.ex("r0")!!.sets.forEach { it.reps = 10 }
        doAll(st, "r0")
        // row before press, heavier
        st.ex("r2")!!.sets.forEach { it.kg = kg(120.0) }
        doAll(st, "r2")
        // press: one set less
        doAll(st, "r1", 3)
        // curls skipped; face pulls added
        val fp = GymLogCalc.added(st, "t-fp", "Face Pull", false, List(3) { PSet("normal", kg(30.0), 15, null) })
        st.exercises.add(fp)
        doAll(st, fp.key)
        val ch = GymLogCalc.changes(st)
        val texts = ch.map { it.text }
        assertEquals(GymLogCalc.Kind.ORDER, ch.first().kind)
        assertTrue(texts.toString(), texts.contains("Bench Press (Barbell), more reps: 4 × 8 became 4 × 10 @ 135 lb (61 kg)"))
        assertTrue(texts.toString(), texts.any { it.startsWith("Overhead Press (Barbell), one less set") })
        assertTrue(texts.toString(), texts.contains("Seated Cable Row, heavier: 110 lb (50 kg) became 120 lb (54 kg)"))
        assertTrue(texts.toString(), texts.contains("Skipped: Bicep Curl (Dumbbell) · kept in the routine"))
        assertTrue(texts.toString(), texts.contains("Added exercise: Face Pull · 3 × 15 @ 30 lb (14 kg)"))
        assertFalse(ch.first { it.kind == GymLogCalc.Kind.SKIPPED }.tickable)
    }

    @Test fun applyOnlyTheTickedChanges() {
        val st = fresh()
        st.ex("r0")!!.sets.forEach { it.reps = 10 }
        doAll(st, "r0")
        doAll(st, "r2")
        doAll(st, "r1", 3)
        doAll(st, "r3")
        val ch = GymLogCalc.changes(st)
        // keep the reps change and the new order, not the dropped set
        ch.first { it.kind == GymLogCalc.Kind.SETS }.ticked = false
        val out = GymLogCalc.apply(st, ch)
        assertEquals(listOf("r0", "r2", "r1", "r3"), out.map { it.key })
        assertEquals(List(4) { 10 }, out[0].sets.map { it.reps })
        assertEquals(4, out.first { it.key == "r1" }.sets.size)
        // with the set change ticked as well
        ch.first { it.kind == GymLogCalc.Kind.SETS }.ticked = true
        assertEquals(3, GymLogCalc.apply(st, ch).first { it.key == "r1" }.sets.size)
    }

    @Test fun skippedKeepTheirPlaceAndAddedGoAfterTheExerciseBefore() {
        val st = fresh()
        doAll(st, "r2")
        val fp = GymLogCalc.added(st, "t-fp", "Face Pull", false, emptyList())
        fp.sets.forEach { it.reps = 15; it.kg = kg(30.0) }
        st.exercises.add(fp)
        doAll(st, fp.key)
        doAll(st, "r0")
        val out = GymLogCalc.apply(st, GymLogCalc.changes(st))
        // done order r2, r0; r1 and r3 skipped keep their routine places (1 and 3); face pulls right after the row
        assertEquals(listOf("r2", "Face Pull", "r1", "r0", "r3"), out.map { if (it.templateId == "t-fp") it.title else it.key })
        assertEquals("t-fp", out[1].templateId)
    }

    @Test fun restRecordsTheHeartRateDrop() {
        val st = fresh()
        for (s in 0..40) st.addHr(1_000_000L + s * 1000L, 150 + (s % 5))
        GymLogCalc.tick(st, "r0", 0, true, 1_000_000L + 40_000L)
        assertEquals(154, st.ex("r0")!!.sets[0].hrPeak)
        for (s in 41..130) st.addHr(1_000_000L + s * 1000L, 118)
        GymLogCalc.endRest(st, 1_000_000L + 130_000L)
        val s0 = st.ex("r0")!!.sets[0]
        assertEquals(118, s0.hrAfterRest)
        assertEquals(90, s0.restTakenSec)
        assertNull(st.restKey)
        assertEquals(listOf("r0"), st.order)
    }

    @Test fun estimates() {
        assertEquals(22, GymLogCalc.median(listOf(30, 22, 18, 25, 20)))
        assertEquals(21, GymLogCalc.median(listOf(20, 22)))
        assertNull(GymLogCalc.median(emptyList()))
        // 4 sets bench (compound ×1.3) + 3 curls at RPE 9 (0.7 each) + 3 plank holds (×0.7)
        val est = GymLogCalc.formulaLoad(listOf(
            Triple("Bench Press (Barbell)", false, List(4) { null }),
            Triple("Bicep Curl (Dumbbell)", false, List(3) { 9.0 }),
            Triple("Plank", true, List(3) { null }),
        ))
        assertEquals(Math.round(4 * 0.5 * 1.3 + 3 * 0.7 + 3 * 0.5 * 0.7).toInt(), est)
    }

    @Test fun rpeSnapsToHevysValues() {
        assertEquals(7.5, GymLogCalc.snapRpe(7.4)!!, 0.0)
        assertEquals(6.0, GymLogCalc.snapRpe(6.2)!!, 0.0)
        assertNull(GymLogCalc.snapRpe(3.0))
        assertNull(GymLogCalc.snapRpe(null))
    }

    @Test fun routineTagAndNameMatching() {
        val d = GymLogCalc.eventDescription(plan, "abc-123")
        assertTrue(d.endsWith("hevy-routine:abc-123"))
        assertTrue(d.startsWith("Bench Press (Barbell): 4 × 8 @ 135 lb (61 kg)"))
        assertEquals("abc-123", GymLogCalc.routineIdIn(d))
        val rs = listOf("1" to "Upper A", "2" to "Upper", "3" to "Lower B")
        assertEquals("1", GymLogCalc.matchRoutine("Gym · Upper A", rs))
        assertEquals("3", GymLogCalc.matchRoutine("Gym · Lower B (short)", rs))
        assertNull(GymLogCalc.matchRoutine("Gym · Isometric", rs))
    }

    @Test fun tcxHasEveryHeartRateSecondAndTheFullDuration() {
        val hr = MutableList(11) { if (it == 3) 0 else 100 + it }
        val x = GymTcx.build(1_700_000_000_000L, 10, hr, "Bench & rows")
        assertTrue(x.contains("<TotalTimeSeconds>10</TotalTimeSeconds>"))
        assertEquals(10, Regex("<HeartRateBpm>").findAll(x).count())   // one per second with a heart rate (second 3 has none)
        assertTrue(x.contains("<Time>2023-11-14T22:13:30Z</Time>"))
        assertTrue(x.contains("Bench &amp; rows"))
        assertTrue(x.contains("<MaximumHeartRateBpm><Value>110</Value></MaximumHeartRateBpm>"))
    }

    @Test fun weightsShowAsPoundsWithKilos() {
        assertEquals("135 lb (61 kg)", GymLogCalc.lbKg(kg(135.0)))
        assertEquals("62.5", GymLogCalc.lbNum(kg(62.4)))
        assertEquals("4 × 8 @ 135 lb (61 kg) + 1 warm-up", GymLogCalc.setsText(listOf(PSet("warmup", kg(95.0), 5, null)) + work(4, 135.0, 8), false))
        assertEquals("3 × 30 s", GymLogCalc.setsText(List(3) { PSet("normal", null, null, 30) }, true))
    }
}
