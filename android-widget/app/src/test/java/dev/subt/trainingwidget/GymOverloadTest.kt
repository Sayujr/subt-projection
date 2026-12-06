package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The progressive-overload gym page (backlog 5 Dec): verdicts, volume, counts, trends, muscle groups and the watch heart-rate pick. Pure, no Android. */
class GymOverloadTest {
    private fun s(w: Double, r: Int, rpe: Double?, type: String = "normal") = Gym.SetLog(type, w, r, rpe)
    private val utc = ZoneId.of("UTC")

    // ---------------------------------------------------------------- overload verdict (the three mockup examples)

    @Test fun calfRaise90To105WithNoRpeIsGreen() {
        val hist = listOf(listOf(s(90.0, 10, 7.0), s(90.0, 10, 7.0), s(90.0, 10, 7.0)))
        val today = listOf(s(60.0, 10, null), s(90.0, 10, null), s(100.0, 10, null), s(105.0, 10, null))
        val r = GymOverload.assess("Seated Calf Raise (Machine)", today, hist)
        assertEquals(GymOverload.Dot.GREEN, r.dot)
        assertTrue(r.overloaded)
        assertEquals(90.0, r.rangeLo!!, 0.01); assertEquals(100.0, r.rangeHi!!, 0.01)
        assertEquals(1, r.counts.warm); assertEquals(3, r.counts.work)
        assertTrue(r.text, r.text.startsWith("↑ +15 lb · overload ✓"))
    }

    @Test fun legExtension175HeldAtRpe85IsGreyAndNotOverloaded() {
        val hist = listOf(listOf(s(175.0, 8, 7.0)))
        val today = listOf(s(115.0, 8, null), s(175.0, 8, 8.5)) + List(6) { s(125.0, 1, null) }
        val r = GymOverload.assess("Leg Extension (Machine)", today, hist)
        assertEquals(GymOverload.Dot.GREY, r.dot)
        assertFalse(r.overloaded)
        assertEquals(175.0, r.rangeLo!!, 0.01); assertEquals(180.0, r.rangeHi!!, 0.01)
        assertEquals(1, r.counts.warm); assertEquals(1, r.counts.work); assertEquals(6, r.counts.holds)
        assertTrue(r.text, r.text.startsWith("= held · 6 holds"))
    }

    @Test fun latPulldown100To120AtRpe9IsAmberAndNotCounted() {
        val hist = listOf(listOf(s(100.0, 12, 7.0), s(100.0, 12, 7.0)))
        val today = listOf(s(100.0, 12, 8.0), s(120.0, 12, 9.0))
        val r = GymOverload.assess("Lat Pulldown (Cable)", today, hist)
        assertEquals(GymOverload.Dot.AMBER, r.dot)
        assertFalse("heavier but over the RPE cap does not count as overloaded", r.overloaded)
        assertTrue(r.text, r.text.contains("keep 120"))
        val calf = GymOverload.assess("Seated Calf Raise (Machine)", listOf(s(105.0, 10, null)), listOf(listOf(s(90.0, 10, 7.0), s(90.0, 10, 7.0))))
        assertEquals(1 to 2, GymOverload.overloadedCount(listOf(calf, r)))
    }

    @Test fun moreRepsAtTheSameWeightCountsButHoldsHaveNoRangeAndFirstTimeIsNotCompared() {
        val more = GymOverload.assess("Chest Press (Machine)", listOf(s(85.0, 12, null), s(85.0, 12, null)), listOf(listOf(s(85.0, 10, null), s(85.0, 10, null))))
        assertTrue(more.overloaded); assertEquals(GymOverload.Dot.GREY, more.dot)
        val holds = GymOverload.assess("Leg Extension (Machine)", List(3) { s(125.0, 1, null) }, listOf(listOf(s(175.0, 8, 8.0))))
        assertNull(holds.rangeLo); assertNull(holds.rangeHi); assertEquals(3, holds.counts.holds); assertFalse(holds.overloaded)
        val first = GymOverload.assess("Hip Abduction (Machine)", listOf(s(100.0, 12, null)), emptyList())
        assertFalse(first.compared); assertEquals(0, GymOverload.overloadedCount(listOf(first)).second)
    }

    @Test fun lighterThanLastTimeIsGreyNotBad() {
        val r = GymOverload.assess("Seated Cable Row - Bar Grip", listOf(s(100.0, 12, 8.0), s(100.0, 12, 8.0)), listOf(listOf(s(120.0, 12, 8.0), s(120.0, 12, 8.0))))
        assertEquals(GymOverload.Dot.GREY, r.dot); assertFalse(r.overloaded)
        assertTrue(r.text, r.text.startsWith("↓ lighter than last time (120)"))
    }

    @Test fun compoundUsesThePlannedWeightAsTheTopOfTheRange() {
        val hist = listOf(listOf(s(145.0, 5, 8.0), s(145.0, 5, 8.0), s(145.0, 5, 8.5)))
        val today = listOf(s(95.0, 5, null), s(150.0, 5, 8.0), s(150.0, 5, 8.0), s(150.0, 5, 8.5), s(165.0, 2, 9.5))
        val r = GymOverload.assess("Squat (Barbell)", today, hist, planned = 150.0)
        assertEquals(GymOverload.Dot.GREEN, r.dot)
        assertEquals("the top double is not the line weight", 150.0, r.top!!.weightLb, 0.01)
    }

    // ---------------------------------------------------------------- volume and counts

    @Test fun volumeIsWorkSetsOnly() {
        val sets = listOf(s(60.0, 10, null), s(100.0, 10, 8.0), s(100.0, 10, 8.0), s(125.0, 1, null))
        assertEquals(2000.0, GymOverload.volume(sets, false), 0.001)
        val c = GymOverload.counts(sets, false)
        assertEquals(1, c.warm); assertEquals(2, c.work); assertEquals(1, c.holds)
    }

    // ---------------------------------------------------------------- weekly / monthly

    private fun workout(id: String, day: LocalDate, sets: List<HevySet>) =
        HevyWorkout(id, "W", day.atTime(12, 0).atZone(utc).toInstant(), day.atTime(12, 30).atZone(utc).toInstant(), listOf(HevyExercise("Chest Press (Machine)", "t-cp", sets)))

    private fun hs(lb: Double, reps: Int, rpe: Double? = 8.0, type: String = "normal") = HevySet(type, Gym.lbToKg(lb), reps, rpe, null)

    @Test fun weeklyAndMonthlyAggregation() {
        val today = LocalDate.of(2026, 12, 5)
        val all = listOf(
            workout("a", LocalDate.of(2026, 12, 3), listOf(hs(50.0, 10, null, "warmup"), hs(100.0, 10), hs(100.0, 10), hs(125.0, 1, null))),
            workout("b", LocalDate.of(2026, 12, 1), listOf(hs(100.0, 5), hs(125.0, 1, null))),
            workout("c", LocalDate.of(2026, 11, 24), listOf(hs(80.0, 10), hs(80.0, 10))),
        )
        val st = GymOverload.stats(all, utc)
        assertEquals(3, st.size)
        val wk = GymOverload.weekly(st, today, GymOverload.Metric.VOLUME)
        assertEquals(6, wk.size); assertEquals("W49", wk.last().label); assertEquals("W48", wk[4].label)
        assertEquals(2500.0, wk.last().value, 0.001); assertEquals(1600.0, wk[4].value, 0.001); assertEquals(0.0, wk[0].value, 0.001)
        val wsets = GymOverload.weekly(st, today, GymOverload.Metric.WORK)
        assertEquals(3.0, wsets.last().value, 0.001)
        val holds = GymOverload.weekly(st, today, GymOverload.Metric.HOLDS)
        assertEquals(2.0, holds.last().value, 0.001)
        val mo = GymOverload.monthly(st, today, GymOverload.Metric.VOLUME)
        assertEquals(6, mo.size); assertEquals("Dec", mo.last().label); assertEquals("Nov", mo[4].label)
        assertEquals(2500.0, mo.last().value, 0.001); assertEquals(1600.0, mo[4].value, 0.001)
    }

    // ---------------------------------------------------------------- muscle groups

    @Test fun muscleTableCoversTheUsersExercises() {
        val cases = mapOf(
            "Leg Extension (Machine)" to GymOverload.Group.QUADS, "Leg Press (Machine)" to GymOverload.Group.QUADS, "Squat (Barbell)" to GymOverload.Group.QUADS,
            "Hip Adduction (Machine)" to GymOverload.Group.QUADS, "Seated Leg Curl (Machine)" to GymOverload.Group.HAMSTRINGS, "Lying Leg Curl (Machine)" to GymOverload.Group.HAMSTRINGS,
            "Glute Drive" to GymOverload.Group.GLUTES, "Hip Abduction (Machine)" to GymOverload.Group.GLUTES,
            "Seated Calf Raise (Machine)" to GymOverload.Group.CALVES, "Standing Calf Raise (Machine)" to GymOverload.Group.CALVES,
            "Seated Cable Row - Bar Grip" to GymOverload.Group.BACK, "Lat Pulldown (Cable)" to GymOverload.Group.BACK, "Deadlift (Barbell)" to GymOverload.Group.BACK,
            "Chest Press (Machine)" to GymOverload.Group.CHEST, "Bench Press (Barbell)" to GymOverload.Group.CHEST,
            "Seated Shoulder Press (Machine)" to GymOverload.Group.SHOULDERS, "Seated Overhead Press (Barbell)" to GymOverload.Group.SHOULDERS,
            "Crunch (Machine)" to GymOverload.Group.CORE, "Ab Machine" to GymOverload.Group.CORE, "Pallof Press" to GymOverload.Group.CORE,
        )
        for ((t, g) in cases) assertEquals(t, g, GymOverload.groupOf(t))
        assertEquals(GymOverload.Group.BICEPS, GymOverload.groupOf("Bicep Curl (Dumbbell)")); assertEquals(GymOverload.Group.TRICEPS, GymOverload.groupOf("Triceps Extension (Cable)"))
        assertNull(GymOverload.groupOf("Wrist Curl (Dumbbell)"))
    }

    @Test fun hevyPrimaryMuscleWinsAndUnknownFallsBackToTheTable() {
        assertEquals(GymOverload.Group.CHEST, GymOverload.groupOf("Mystery Machine", "chest"))
        assertEquals(GymOverload.Group.GLUTES, GymOverload.groupOf("Deadlift (Barbell)", "glutes"))
        assertEquals(GymOverload.Group.QUADS, GymOverload.groupOf("Leg Extension (Machine)", "other"))
        assertEquals(GymOverload.Group.BICEPS, GymOverload.groupOf("Mystery Curl", "biceps")); assertNull(GymOverload.groupOf("Mystery Curl", "forearms"))
        assertEquals(GymOverload.Group.BACK, GymOverload.groupOf("X", "upper_back"))
    }

    @Test fun muscleSetsPerWeekAndLaggingGroup() {
        val p = GymOverload.period(LocalDate.of(2026, 12, 3))
        assertEquals("November", p.label); assertEquals(LocalDate.of(2026, 11, 1), p.from); assertEquals(LocalDate.of(2026, 11, 30), p.to)
        assertEquals("December", GymOverload.period(LocalDate.of(2026, 12, 20)).label)
        // 13 sessions in November, one mystery chest exercise (mapped through Hevy's template muscle), 13 work sets
        val all = (0 until 13).map { i ->
            HevyWorkout("w$i", "W", LocalDate.of(2026, 11, 1 + i * 2).atTime(12, 0).atZone(utc).toInstant(), null,
                listOf(HevyExercise("Mystery Machine", "tx", listOf(hs(80.0, 10)))))
        }
        val t = GymOverload.tally(all, p.from, p.to, mapOf("tx" to "chest"), utc)
        assertEquals(13, t.sets[GymOverload.Group.CHEST]); assertEquals(13, t.sessions)
        val rows = GymOverload.muscleRows(t, p, GymOverload.Group.entries.associateWith { it.aim })
        val chest = rows.first { it.group == GymOverload.Group.CHEST }
        assertEquals(13 / (30 / 7.0), chest.perWeek, 0.001); assertEquals(3, chest.shown)
        assertEquals(GymOverload.Level.RED, chest.level)
        assertEquals(GymOverload.Level.RED, rows.first { it.group == GymOverload.Group.QUADS }.level)
        val lag = GymOverload.lagging(rows, t, p)
        assertNotNull(lag)
        // all groups are at 0 except chest: the lowest ratio is one of the zero groups, so build the mockup rows directly
        val mock = listOf(
            GymOverload.MuscleRow(GymOverload.Group.QUADS, 12.0, 14), GymOverload.MuscleRow(GymOverload.Group.HAMSTRINGS, 8.0, 12), GymOverload.MuscleRow(GymOverload.Group.GLUTES, 6.0, 8),
            GymOverload.MuscleRow(GymOverload.Group.CALVES, 9.0, 8), GymOverload.MuscleRow(GymOverload.Group.BACK, 6.0, 10), GymOverload.MuscleRow(GymOverload.Group.CHEST, 3.0, 8),
            GymOverload.MuscleRow(GymOverload.Group.SHOULDERS, 5.0, 6), GymOverload.MuscleRow(GymOverload.Group.CORE, 4.0, 6),
        )
        assertEquals(listOf("GOOD", "LOW", "GOOD", "GOOD", "LOW", "RED", "GOOD", "LOW"), mock.map { it.level.name })
        val chestOnly = GymOverload.Tally(mapOf(GymOverload.Group.CHEST to 13), mapOf(GymOverload.Group.CHEST to "Chest Press (Machine)"), 13)
        val l = GymOverload.lagging(mock, chestOnly, p)!!
        assertEquals(GymOverload.Group.CHEST, l.row.group); assertEquals("chest press", l.exercise); assertEquals(1, l.addPerSession); assertEquals(6, l.resultPerWeek)
        assertNull(GymOverload.lagging(mock.filter { it.level == GymOverload.Level.GOOD }, chestOnly, p))
    }

    // ---------------------------------------------------------------- heart rate source (backlog 5 Dec item 5)

    private fun act(name: String, type: String, start: String, secs: Int) =
        Workout(name, type, secs, 20, 0.0, WorkoutStatus.DONE, start.take(10), activityId = "id-$name", startLocal = start)

    private val gs = LocalDateTime.of(2026, 12, 3, 19, 47)
    private val ge = LocalDateTime.of(2026, 12, 3, 20, 11)

    @Test fun aWalkAfterTheGymIsNeverUsedForHeartRate() {
        val walk = act("Philadelphia Walking", "Walk", "2026-12-03T20:22:00", 6 * 60)
        assertTrue(GymHr.watchCandidates(listOf(walk), gs, ge).isEmpty())
        // even a walk that overlaps the whole session is rejected: only strength / gym types
        assertTrue(GymHr.watchCandidates(listOf(act("Walk", "Walk", "2026-12-03T19:47:00", 24 * 60), act("Run", "Run", "2026-12-03T19:47:00", 24 * 60)), gs, ge).isEmpty())
    }

    @Test fun aStrengthActivityCoveringHalfTheSessionIsAccepted() {
        val full = act("Strength", "WeightTraining", "2026-12-03T19:45:00", 28 * 60)
        val half = act("Gym", "Workout strength", "2026-12-03T19:59:00", 30 * 60)   // covers 12 of 24 minutes
        val little = act("Short", "WeightTraining", "2026-12-03T20:05:00", 20 * 60) // covers 6 of 24 minutes
        val unknownStart = Workout("No time", "WeightTraining", 1500, 20, 0.0, WorkoutStatus.DONE, "2026-12-03", activityId = "x")
        val planned = act("Planned", "WeightTraining", "2026-12-03T19:47:00", 24 * 60).copy(status = WorkoutStatus.PLANNED)
        val got = GymHr.watchCandidates(listOf(little, half, full, unknownStart, planned), gs, ge).map { it.name }
        assertEquals(listOf("Strength", "Gym"), got)
        assertEquals(1.0, GymHr.overlapShare(full, gs, ge), 0.001)
        assertEquals(0.5, GymHr.overlapShare(half, gs, ge), 0.001)
    }
}
