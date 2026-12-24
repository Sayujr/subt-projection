package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Warm-up sets on the phone, after a crash, and exactly what goes to Hevy. Invented weights. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WarmupStoreTest {
    private lateinit var ctx: Context
    private fun kg(lb: Double) = GymLogCalc.kg(lb)
    private val day: LocalDate = LocalDate.now().plusDays(1)
    private val sq = WarmEx("t-sq", "Squat (Barbell)", 0, listOf(WarmSet(kg(45.0), 10), WarmSet(kg(135.0), null)))
    private val plan = listOf(PEx("r0", "t-sq", "Squat (Barbell)", 120, "", List(2) { PSet("normal", kg(225.0), 5, null) }))

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("gym_warmup", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun savedForADayAndRead() {
        val e = WarmupStore.saveExercise(ctx, null, day, 42L, "R1", sq)
        WarmupStore.saveExercise(ctx, e, day, 42L, "R1", WarmEx("t-bp", "Bench Press (Barbell)", 0, emptyList()))
        val l = WarmupStore.all(ctx)
        assertEquals(1, l.size)
        assertEquals(listOf("t-sq", "t-bp"), l[0].exs.map { it.templateId })
        assertEquals(kg(45.0), l[0].exs[0].sets[0].kg!!, 1e-9); assertEquals(10, l[0].exs[0].sets[0].reps); assertNull(l[0].exs[0].sets[1].reps)
        // changed on another day after a move: only one entry stays
        WarmupStore.saveExercise(ctx, l[0], day.plusDays(1), 42L, "R1", sq)
        assertEquals(listOf(day.plusDays(1)), WarmupStore.all(ctx).map { it.date })
    }

    @Test fun oldDaysAreDropped() {
        WarmupStore.saveExercise(ctx, null, LocalDate.now().minusDays(200), 1L, "R1", sq)
        WarmupStore.saveExercise(ctx, null, day, 2L, "R1", sq)
        assertEquals(listOf<Long?>(2L), WarmupStore.all(ctx).map { it.eventId })
    }

    @Test fun gymSettings() {
        assertEquals(45.0, WarmupStore.bar(ctx, GymHours.GYM_1), 0.0); assertEquals(Plates.DEFAULT, WarmupStore.plates(ctx, GymHours.GYM_1))
        WarmupStore.setBar(ctx, GymHours.GYM_1, 35.0); WarmupStore.setPlates(ctx, GymHours.GYM_1, listOf(10.0, 45.0)); WarmupStore.setRoundLb(ctx, 2.5)
        WarmupStore.setSteps(ctx, listOf(WarmStep(70, 3), WarmStep(null, 8)))
        assertEquals(35.0, WarmupStore.bar(ctx, GymHours.GYM_1), 0.0); assertEquals("the other gym keeps its own", 45.0, WarmupStore.bar(ctx, GymHours.GYM_2), 0.0)
        assertEquals(listOf(45.0, 10.0), WarmupStore.plates(ctx, GymHours.GYM_1)); assertEquals(2.5, WarmupStore.roundLb(ctx), 0.0)
        assertEquals(listOf("Bar × 8", "70% × 3"), WarmupStore.steps(ctx).map { it.text })
        WarmupStore.setSteps(ctx, null); assertEquals(4, WarmupStore.steps(ctx).size)
    }

    @Test fun backedUp() {
        val s = BackupStores.store("gym_warmup")!!
        assertEquals(BackupStores.Keep.ADD, s.keep("w_${day}_42"))
        for (k in listOf("steps", "round", "bar_gym1", "plates_gym2")) assertEquals(k, BackupStores.Keep.SET, s.keep(k))
    }

    @Test fun theAppsMoveAndItsUndo() {
        val to = day.plusDays(3)
        WarmupStore.saveExercise(ctx, null, day, 42L, "R1", sq)
        WarmupStore.follow(ctx, listOf(GymFlow.Change.Rename(42L, day, Gym.Lift.SQUAT.eventName, Gym.ISO_NAME, "", 20), GymFlow.Change.Create(to, 720, Gym.Lift.SQUAT.eventName, "", 30)))
        assertEquals(listOf(to), WarmupStore.all(ctx).map { it.date }); assertNull(WarmupStore.all(ctx)[0].eventId)
        WarmupStore.unfollow(ctx, setOf(42L))
        assertEquals(day, WarmupStore.all(ctx)[0].date); assertEquals(42L, WarmupStore.all(ctx)[0].eventId)
    }

    private fun started(): LState {
        val st = GymLogCalc.start("R1", "Lower A", 42L, false, 1_000_000L, plan)
        WarmupPlan.applyTo(st, WarmEntry(day, 42L, "R1", listOf(WarmEx("t-sq", "Squat (Barbell)", 0, listOf(WarmSet(kg(45.0), 10), WarmSet(kg(135.0), 5))))))
        return st
    }

    @Test fun aWorkoutWithWarmupsSurvivesACrash() {
        val st = started()
        GymLogCalc.tick(st, "r0", 0, true, 1_050_000L)
        val back = GymLogStore.fromJson(JSONObject(GymLogStore.toJson(st).toString()))
        assertEquals(listOf("warmup", "warmup", "normal", "normal"), back.exercises[0].sets.map { it.type })
        assertTrue(back.exercises[0].sets[0].done); assertFalse(back.exercises[0].sets[1].done)
        assertEquals(kg(135.0), back.exercises[0].sets[1].kg!!, 1e-6)
        assertEquals("still asked at Finish", listOf(GymLogCalc.Kind.WARMUP), GymLogCalc.changes(back).filter { it.tickable }.map { it.kind }.distinct())
    }

    @Test fun hevyGetsThemAsWarmupSets() {
        val st = started()
        for (i in listOf(0, 2, 3)) GymLogCalc.tick(st, "r0", i, true, 1_050_000L)   // the second warm-up set is left unticked
        val w = GymLogSend.workoutBody(st, 2_000_000L).getJSONArray("exercises").getJSONObject(0).getJSONArray("sets")
        assertEquals(listOf("warmup", "normal", "normal"), (0 until w.length()).map { w.getJSONObject(it).getString("type") })
        assertEquals(20.41, w.getJSONObject(0).getDouble("weight_kg"), 0.001); assertEquals(10, w.getJSONObject(0).getInt("reps"))
        // just today: the routine body is what it was
        val ch = GymLogCalc.changes(st)
        assertEquals(GymLogSend.routineBody("Lower A", "", plan).toString(), GymLogSend.routineBody("Lower A", "", GymLogCalc.apply(st, ch)).toString())
        // Keep: the routine gets them in front, work sets untouched
        ch.forEach { it.ticked = true }
        val r = GymLogSend.routineBody("Lower A", "", GymLogCalc.apply(st, ch)).getJSONArray("exercises").getJSONObject(0).getJSONArray("sets")
        assertEquals(listOf("warmup", "warmup", "normal", "normal"), (0 until r.length()).map { r.getJSONObject(it).getString("type") })
        assertEquals(61.23, r.getJSONObject(1).getDouble("weight_kg"), 0.001); assertTrue(r.getJSONObject(1).isNull("duration_seconds"))
    }

    @Test fun withoutWarmupsHevyGetsExactlyWhatItDidBefore() {
        val st = GymLogCalc.start("R1", "Lower A", 42L, false, 1_000_000L, plan)
        WarmupPlan.applyTo(st, WarmupStore.find(ctx, day, 42L, "R1"))
        for (i in 0..1) GymLogCalc.tick(st, "r0", i, true, 1_050_000L)
        assertTrue(GymLogCalc.changes(st).isEmpty())
        val w = GymLogSend.workoutBody(st, 2_000_000L).getJSONArray("exercises").getJSONObject(0).getJSONArray("sets")
        assertEquals(listOf("normal", "normal"), (0 until w.length()).map { w.getJSONObject(it).getString("type") })
    }
}
