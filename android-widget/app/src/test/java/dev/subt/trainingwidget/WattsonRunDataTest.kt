package dev.subt.trainingwidget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run file and upload helpers, and the notification words (pure; no Android). */
class WattsonRunDataTest {
    @Test fun matchesTheActivityWithinTwoMinutes() {
        val start = 1_000_000_000L
        val acts = listOf("a" to start - 300_000, "b" to start + 90_000, "c" to start - 30_000)
        assertEquals("c", WattsonRunData.match(start, acts))
        assertNull(WattsonRunData.match(start, listOf("a" to start + 121_000)))
    }

    @Test fun alignsToActivityRecordsAcrossPauses() {
        // the watch started 3 s before Wattson and paused for 2 s after its record at t=4
        val time = listOf(0, 1, 2, 3, 4, 7, 8)
        val v = listOf(10.0, 11.0, 12.0, 13.0, 14.0, 15.0, null)
        assertEquals(listOf(null, null, null, 10.0, 11.0, 14.0, 15.0), WattsonRunData.align(time, 3, v))
        // Wattson started first: its early seconds are dropped
        assertEquals(listOf(12.0, 13.0), WattsonRunData.align(listOf(0, 1), -2, v))
    }

    @Test fun packedSamplesRoundTrip() {
        val v = intArrayOf(0, 5, -5, 1000, -32768, 32767, 8_000_000, -8_000_000, 3)
        assertArrayEquals(v, WattsonRunData.unpackInts(WattsonRunData.packInts(v)))
        val big = IntArray(13000) { (Math.sin(it / 10.0) * 800).toInt() }
        val packed = WattsonRunData.packInts(big)
        assertTrue(packed.size < big.size * 2)
        assertArrayEquals(big, WattsonRunData.unpackInts(WattsonRunData.unb64(WattsonRunData.b64(packed))))
    }

    @Test fun noteSummaryListsOnlyMeasuredStreams() {
        val s = WattsonRunData.summary("4x5", "2026-01-01 07:00", mapOf("dfaA1" to listOf(0.8, null, 1.0)), "no activity found")
        assertTrue(s.contains("DFA a1 (Wattson): avg 0.90"))
        assertTrue(!s.contains("Breathing"))
    }

    @Test fun notificationWords() {
        val st = listOf(WStep(0, WStepKind.WARMUP, 600, null, 150.0, 200.0), WStep(1, WStepKind.WORK, 300, null, 250.0, 270.0),
            WStep(2, WStepKind.REST, 120, null, null, 180.0), WStep(3, WStepKind.WORK, 300, null, 250.0, 270.0), WStep(4, WStepKind.COOLDOWN, 600, null, null, null))
        val p = WPlan(null, "T", "2026-01-01", WRunType.SUBT, st, null)
        assertEquals("Warm-up", WattsonText.title(p, 0))
        assertEquals("Rep 2 of 2 · work", WattsonText.title(p, 3))
        assertEquals("Rep 1 of 2 · rest · paused", WattsonText.title(p, 2, paused = true))
        assertEquals("rep 1 started?", WattsonText.prompt(p, 1))
        assertEquals("rest 1 started?", WattsonText.prompt(p, 2))
        val s = WSample(0, 0, 231.4, 178.0, null, null, null, 161)
        assertEquals("231 W · in band · 161 bpm · 178 spm", WattsonText.live(s, 0))
    }
}
