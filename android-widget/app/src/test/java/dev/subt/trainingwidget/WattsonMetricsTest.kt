package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Wattson's own metrics: DFA alpha 1, breathing and chest estimates (pure; no Android). */
class WattsonMetricsTest {
    private fun white(n: Int, seed: Long = 7): List<Int> { val r = java.util.Random(seed); return List(n) { (600 + r.nextGaussian() * 15).roundToInt() } }

    @Test fun whiteNoiseGivesAboutHalf() {
        val a = WattsonMetrics.dfaAlpha1(white(200))!!
        assertEquals(0.5, a, 0.15)
    }

    @Test fun correlatedBeatsGiveMoreThanOne() {
        val r = java.util.Random(3); var x = 0.0
        val rr = List(200) { x = 0.97 * x + r.nextGaussian() * 4; (700 + x).roundToInt() }
        val a = WattsonMetrics.dfaAlpha1(rr)!!
        assertTrue("alpha $a", a > 1.1)
    }

    @Test fun artifactsAreDroppedBeforeDfa() {
        val rr = white(200).toMutableList()
        rr[20] = 2500; rr[60] = 250; rr[100] = 1200; rr[140] = 300 + 0; rr[180] = 1300
        val clean = WattsonMetrics.cleanRr(rr)
        assertTrue(clean.none { it > 800 || it < 400 })
        assertEquals(0.5, WattsonMetrics.dfaAlpha1(rr)!!, 0.15)
    }

    @Test fun tooFewBeatsGiveNothing() {
        assertNull(WattsonMetrics.dfaAlpha1(white(50)))
        assertNull(WattsonMetrics.dfaAlpha1(emptyList()))
    }

    @Test fun windowKeepsTheLastTwoMinutes() {
        val w = WattsonMetrics.lastWindow(List(400) { 500 }, 120_000)
        assertEquals(240, w.size)
    }

    @Test fun breathingFromSinusArrhythmia() {
        var t = 0.0
        val rr = List(200) { val v = 400 + 20 * sin(2 * PI * 0.5 * t); t += v / 1000.0; v.roundToInt() }
        val b = WattsonMetrics.breathRateExperimental(rr)
        assertNotNull(b)
        assertEquals(30.0, b!!, 2.0)
    }

    @Test fun chestEstimatesFromASteadyBounce() {
        val fs = 100.0; val n = 1000
        val w = 2 * PI * 3.0   // 180 steps / min
        val amp = 0.04         // 4 cm up and down: 8 cm peak to peak
        val x = ShortArray(n) { 20 }; val z = ShortArray(n) { -30 }
        val y = ShortArray(n) { i -> val a = -amp * w * w * sin(w * i / fs); (1000 + a / 9.80665 * 1000).roundToInt().toShort() }
        val c = WattsonMetrics.chestExperimental(x, y, z, fs, 3.333)!!
        assertEquals(180.0, c.cadenceSpm, 4.0)
        assertEquals(8.0, c.voCm, 1.0)
        assertEquals(167.0, c.gctMs, 25.0)
        assertEquals(7.2, c.bounce!!, 1.0)
    }

    @Test fun chestNeedsSteppingAndGravity() {
        val n = 1000
        assertNull(WattsonMetrics.chestExperimental(ShortArray(n), ShortArray(n), ShortArray(n), 100.0, null))
        assertNull(WattsonMetrics.chestExperimental(ShortArray(n) { 1000 }, ShortArray(n), ShortArray(n), 100.0, null))
    }
}
