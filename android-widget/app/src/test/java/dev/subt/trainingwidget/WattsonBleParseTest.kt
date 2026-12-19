package dev.subt.trainingwidget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wattson's BLE byte parsers (pure; no Android). */
class WattsonBleParseTest {
    private val p = WattsonBleParse

    @Test fun cyclingPower() {
        assertEquals(231, p.power(p.unhex("0000e700"))!!)
        assertEquals(-2, p.power(p.unhex("0000feff"))!!)
        assertNull(p.power(p.unhex("0000")))
    }

    @Test fun rscWithStrideAndDistance() {
        // flags 0x07 (stride, distance, running), speed 3.5 m/s (896/256), cadence 90, stride 123 cm, distance 12345 dm
        val r = p.rsc(p.unhex("07" + "8003" + "5a" + "7b00" + "39300000"))!!
        assertEquals(3.5, r.speed, 1e-9); assertEquals(90, r.cadenceRaw)
        assertEquals(1.23, r.strideM!!, 1e-9); assertEquals(1234.5, r.distanceM!!, 1e-9); assertTrue(r.running)
        val bare = p.rsc(p.unhex("00" + "0002" + "b4"))!!
        assertNull(bare.strideM); assertNull(bare.distanceM); assertEquals(180, bare.cadenceRaw)
    }

    @Test fun cadenceIsStepsPerMinute() {
        assertEquals(180.0, p.spm(90, 3.5), 0.0)    // per foot while running: doubled
        assertEquals(178.0, p.spm(178, 3.5), 0.0)   // already both feet
        assertEquals(100.0, p.spm(100, 1.2), 0.0)   // walking: as sent
    }

    @Test fun heartRateWithRr() {
        // flags 0x10 (8-bit HR, RR present), 150 bpm, RR 410/1024 s and 420/1024 s
        val (bpm, rr) = p.hr(p.unhex("10" + "96" + "9a01" + "a401"))!!
        assertEquals(150, bpm); assertEquals(listOf(400, 410), rr)
        val (b16, rr16) = p.hr(p.unhex("19" + "9600" + "0000" + "0004"))!!   // 16-bit HR, energy field, RR 1024 = 1000 ms
        assertEquals(150, b16); assertEquals(listOf(1000), rr16)
    }

    @Test fun pmdEcgAndAccFrames() {
        val ts = "0807060504030201"
        val ecg = p.pmd(p.unhex("00" + ts + "00" + "640000" + "9cffff"))!!
        assertEquals(0x0102030405060708L, ecg.ts)
        assertArrayEquals(intArrayOf(100, -100), ecg.samples)
        val acc = p.pmd(p.unhex("02" + ts + "01" + "e803" + "18fc" + "0a00"))!!
        assertArrayEquals(intArrayOf(1000, -1000, 10), acc.samples)
        assertTrue(p.pmd(p.unhex("02" + ts + "81" + "00"))!!.compressed)
        assertNull(p.pmd(p.unhex("0201")))
    }
}
