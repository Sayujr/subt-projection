package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime

/** One double a week and none on a trip, the bedtime reminder's race day, and unsaved scenarios. Every name and number is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DoublesTest {
    private val mon = LocalDate.of(2025, 3, 10)
    private fun ev(day: Long, name: String = "Easy", min: Int = 45, id: Long = day, done: Boolean = false, type: String = "Run") = JSONObject().put("id", id).put("category", "WORKOUT").put("type", type)
        .put("name", name).put("moving_time", min * 60).put("start_date_local", "${mon.plusDays(day)}T07:00:00").apply { if (done) put("paired_activity_id", "i1") else put("paired_activity_id", JSONObject.NULL) }

    @Test fun theWholeWeekCounts() {
        val two = listOf(ev(0, done = true), ev(0, "Evening", id = 50, done = true), ev(3))
        assertTrue("Monday's double takes the week", Doubles.taken(two, mon.plusDays(4), mon.plusDays(2)))
        assertFalse("not the next one", Doubles.taken(two, mon.plusDays(8), mon.plusDays(2)))
        assertTrue("a name is enough", Doubles.taken(listOf(ev(1, "Easy run (double)")), mon, mon))
        assertTrue(Doubles.taken(listOf(ev(1, "30m Easy (2nd)")), mon, mon))
        assertFalse("one run and a ride", Doubles.taken(listOf(ev(1), ev(1, id = 51, type = "Ride")), mon, mon))
        assertFalse("a 10 min jog before a test", Doubles.taken(listOf(ev(1), ev(1, min = 10, id = 51)), mon, mon))
    }

    @Test fun aMissedDoubleAndTheSameDayDoNotCount() {
        val missed = listOf(ev(0), ev(0, "Easy run (double)", id = 50))
        assertFalse("never run, and the day has passed", Doubles.taken(missed, mon.plusDays(4), mon.plusDays(2)))
        assertTrue("still to come", Doubles.taken(missed, mon.plusDays(4), mon))
        assertFalse("the session being replaced", Doubles.taken(missed, mon.plusDays(4), mon, without = 50))
        assertFalse(Doubles.taken(missed, mon, mon, except = mon))
    }

    @Test fun aRaceLaterInTheWeekIsNeverTomorrow() {
        val w = SleepNudge.Why(emptyList(), "Example Half", null, "taper", "Example Half is in 3 days")
        for (s in 0..4) { val (t, x) = SleepNudge.text(w, s, LocalTime.of(22, 0)); assertFalse("$t $x", "$t $x".contains("tomorrow", true) || x.contains("morning")); assertTrue(x.contains("in 3 days")) }
        val run = SleepNudge.text(SleepNudge.Why(emptyList(), "Easy run", null, "taper"), 2, LocalTime.of(23, 0)).second
        assertTrue("a run tomorrow still says so", run.contains("Easy run tomorrow"))
    }

    @Test fun editsWaitUntilSavedOrDiscarded() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val a = Planner.Scenario("a", "A", setOf(Planner.Tool.WALKS)); val b = Planner.Scenario("b", "B", setOf(Planner.Tool.BIKE))
        PlannerStore.saveDraft(ctx, a); PlannerStore.saveDraft(ctx, b); PlannerStore.saveDraft(ctx, a.copy(walkMin = 40))
        assertEquals(listOf("b", "a"), PlannerStore.drafts(ctx).map { it.id }); assertEquals(40, PlannerStore.drafts(ctx).last().walkMin)
        PlannerStore.dropDraft(ctx, "b"); assertEquals(listOf("a"), PlannerStore.drafts(ctx).map { it.id })
        PlannerStore.dropDraft(ctx, "a")
    }
}
