package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LtWatchTest {
    @Test fun needsFourWeeksOnOneSide() {
        assertEquals(156, LtWatch.verdict(listOf(156.0, 157.0, 156.0, 155.0), 152))
        assertNull(LtWatch.verdict(listOf(156.0, 157.0, 154.0, 156.0), 152))     // one week only 2 off
        assertNull(LtWatch.verdict(listOf(156.0, null, 156.0, 156.0), 152))      // a week without data
        assertNull(LtWatch.verdict(listOf(156.0, 156.0, 156.0), 152))            // under a month
        assertEquals(148, LtWatch.verdict(listOf(148.0, 149.0, 147.0, 148.0), 153))
    }

    @Test fun medianNeedsEnoughSamples() {
        assertNull(LtWatch.median(List(50) { 150.0 }))
        assertEquals(150.0, LtWatch.median(List(200) { 150.0 })!!, 0.01)
    }

    @Test fun steadyStretchesOnly() {
        val cp = 300.0
        // 20 min at 77% of CP with HR 150, then 10 min at 100% with HR 170
        val w = List(1200) { 231.0 } + List(600) { 300.0 }
        val h = List(1200) { 150.0 } + List(600) { 170.0 }
        val (lt1, lt2) = LtWatch.samples(w, h, cp)
        assertTrue(lt1.isNotEmpty() && lt1.all { it == 150.0 })
        assertTrue(lt2.isNotEmpty() && lt2.all { it == 170.0 })
        // jumpy power is not steady
        val jumpy = List(1800) { if (it % 2 == 0) 160.0 else 300.0 }
        assertTrue(LtWatch.samples(jumpy, h, cp).first.isEmpty())
    }
}
