package dev.subt.trainingwidget

import dev.subt.trainingwidget.FoodWeeks.Weigh
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Calories by day and week, the pace and the food alerts (all numbers invented). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FoodWeeksTest {
    private val mon = LocalDate.of(2025, 5, 12)
    private val thu = mon.plusDays(3)
    private fun fig(kcal: Double, target: Double?, bal: Double? = null, week: Double? = null, trend: Double? = null, weighed: Double? = null) = JSONObject()
        .put("sentAt", "2027-01-01T00:00:00Z").put("totals", JSONObject().put("kcal", kcal)).put("met", JSONObject().put("kcal", target != null && kcal <= target))
        .put("energy", JSONObject().apply { target?.let { put("target_kcal", it) }; bal?.let { put("balance_kcal", it) }; week?.let { put("week_balance_kcal", it) } })
        .put("body", JSONObject().apply { trend?.let { put("trend_kg", it) }; weighed?.let { put("weight_kg", it) } })

    @Test fun onlyClosedDaysCount() {
        val w = FoodWeeks.week(mapOf(mon to fig(2000.0, 2100.0), mon.plusDays(2) to fig(2500.0, 2200.0), mon.minusDays(1) to fig(9000.0, 1.0)), thu, thu)
        assertEquals(4500.0, w.eaten, 0.0); assertEquals(4300.0, w.target, 0.0); assertEquals(1, w.met)
        assertEquals("Tuesday is missing; today isn't yet", listOf(mon.plusDays(1)), w.missing.map { it.date })
        val noTarget = FoodWeeks.week(mapOf(mon to fig(2000.0, null), mon.plusDays(1) to fig(2100.0, 2000.0)), thu, thu)
        assertEquals("a day without a target isn't compared", 2100.0, noTarget.eaten, 0.0); assertEquals(2, noTarget.closed.size)
    }

    @Test fun weeksUseCadencesOwnBalance() {
        val f = mapOf(mon.minusDays(7) to fig(1.0, 1.0, -300.0, -300.0), mon.minusDays(5) to fig(1.0, 1.0, -200.0, -650.0), mon to fig(1.0, 1.0, 150.0))
        val r = FoodWeeks.rows(f, Goals.weightOf(f, null), thu)
        assertEquals(2, r.size); assertEquals(-650.0, r[0].balance!!, 0.0); assertEquals(150.0, r[1].balance!!, 0.0); assertEquals(2, r[0].closed); assertNull(r[0].change)
    }

    private fun weight(vararg kg: Double) = Goals.Weight(kg.withIndex().associate { (i, v) -> mon.minusWeeks(kg.size - i.toLong()).plusDays(6) to v }, setOf(mon.minusDays(1)),
        mon.minusWeeks(kg.size.toLong()), 80.0, 76.0, mon.plusWeeks(4))
    @Test fun paceAndWhenTheGoalIsReached() {
        val p = FoodWeeks.pace(weight(79.5, 79.0, 78.5, 78.0), thu)!!
        assertEquals(-0.5, p.perWeek, 0.001); assertEquals("2 kg at half a kilo a week from Sunday: the last day before the goal's date", 0, p.weeksLate)
        assertEquals(4, FoodWeeks.pace(weight(79.75, 79.5, 79.25, 79.0), thu)!!.let { it.weeksLate!! / 2 })
        assertNull("going up", FoodWeeks.pace(weight(80.5, 81.0), thu)!!.weeksLate)
        assertNull("one week says nothing", FoodWeeks.pace(weight(79.0), thu))
    }

    @Test fun whenToWeighIn() {
        assertFalse(FoodWeeks.weighDue(Weigh.DAILY, thu, thu)); assertTrue(FoodWeeks.weighDue(Weigh.DAILY, thu, thu.minusDays(1)))
        assertTrue(FoodWeeks.weighDue(Weigh.TWICE, thu, mon)); assertFalse(FoodWeeks.weighDue(Weigh.TWICE, thu.plusDays(1), mon))
        assertFalse(FoodWeeks.weighDue(Weigh.WEEK, thu, thu.minusDays(6))); assertTrue(FoodWeeks.weighDue(Weigh.WEEK, thu, thu.minusDays(7))); assertTrue(FoodWeeks.weighDue(Weigh.WEEK, thu, null))
        assertEquals("Last one from Cadence: 7 May, 8 days ago. Until you weigh in, the weight is a best guess.", FoodWeeks.weighText(thu, thu.minusDays(8)))
    }

    @Test fun openDaysAndTheMondaySummary() {
        val sent = setOf(mon.minusDays(3), mon, mon.plusDays(1))
        assertEquals(listOf(mon.minusDays(2), mon.minusDays(1), mon.plusDays(2)), FoodWeeks.open(sent, thu))
        assertEquals("Wed is still open too.", FoodWeeks.closeText(listOf(mon.plusDays(2))))
        val w = FoodWeeks.week((0L..4L).associate { mon.plusDays(it) to fig(if (it < 4) 2000.0 else 2600.0, 2200.0) }, mon, mon.plusDays(7))
        val (t, s) = FoodWeeks.summary(w, -0.42, true)
        assertEquals("Last week: 4 of 5 closed days on target", t); assertEquals("Average 2,120 kcal, target 2,200. Weight −0.4 kg (best guess). 2 not closed.", s)
        assertEquals("Last week: no days closed", FoodWeeks.summary(FoodWeeks.week(emptyMap(), mon, thu), null, false).first)
    }
}
