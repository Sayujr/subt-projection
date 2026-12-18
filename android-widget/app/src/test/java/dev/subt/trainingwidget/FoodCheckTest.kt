package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FoodCheckTest {
    private val d = LocalDate.of(2026, 3, 5)
    private val K = FoodCheck.F.KCAL

    @Test fun offWhenIcuDiffersFromCadenceOrHealthConnect() {
        assertFalse(FoodCheck.Day(d, mapOf(K to 2500.0), mapOf(K to 2520.0), mapOf(K to 2480.0)).off)
        assertTrue(FoodCheck.Day(d, mapOf(K to 2000.0), emptyMap(), mapOf(K to 2600.0)).off)
        assertTrue("empty in intervals.icu while Cadence has food", FoodCheck.Day(d, emptyMap(), emptyMap(), mapOf(K to 2600.0)).off)
        assertFalse("small gaps don't count", FoodCheck.differs(2500.0, 2560.0, K))
    }

    @Test fun doubledWhenHealthConnectIsAboutTwiceCadence() {
        assertTrue(FoodCheck.Day(d, emptyMap(), mapOf(K to 4700.0), mapOf(K to 2600.0)).doubled)
        assertFalse(FoodCheck.Day(d, emptyMap(), mapOf(K to 2700.0), mapOf(K to 2600.0)).doubled)
        assertFalse("no Cadence, no call", FoodCheck.Day(d, emptyMap(), mapOf(K to 4700.0), emptyMap()).doubled)
    }

    @Test fun anyNumberEitherWayAndUndoKeepsTheOldFields() {
        val b = FoodCheck.body(mapOf(K to 2610.4, FoodCheck.F.CARBS to 305.26))
        assertEquals(2610, b.getInt("kcalConsumed")); assertEquals(305.3, b.getDouble("carbohydrates"), 1e-9)
        val before = FoodCheck.before(mapOf(K to 2140.0), setOf(K, FoodCheck.F.CARBS))
        assertEquals(2140, before.getInt("kcalConsumed")); assertTrue(before.isNull("carbohydrates"))
        assertTrue(FoodCheck.ok(K, 5000.0)); assertTrue(FoodCheck.ok(K, 900.0)); assertFalse(FoodCheck.ok(K, -1.0))
    }
}
