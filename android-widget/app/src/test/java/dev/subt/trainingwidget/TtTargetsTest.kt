package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The "Targets: 19:59, 370 W" line in made-up workout notes, and the power target in race mode. */
class TtTargetsTest {
    private val tt = """
        5K TT setting new baseline
        Proper warm-up first.

        - 15m 60-70%

        - 5km 100-104%

        - 10m 60%
    """.trimIndent()

    @Test fun parsesBothParts() {
        assertEquals(TtTargets.Targets(1199, 370), TtTargets.parse("Targets: 19:59, 370 W\n\n$tt"))
        assertEquals(TtTargets.Targets(1199, 370), TtTargets.parse("$tt\ntargets: 370w; 19:59"))
        assertEquals(TtTargets.Targets(5310, null), TtTargets.parse("Targets: 1:28:30"))
        assertEquals(TtTargets.Targets(null, 365), TtTargets.parse("Target: 365 W"))
    }

    @Test fun nothingToRead() {
        assertNull(TtTargets.parse(null))
        assertNull(TtTargets.parse(tt))
        assertNull(TtTargets.parse("Targets: soon"))
        // a step line is never a Targets line
        assertNull(TtTargets.parse("- Targets: 20m 370 W"))
    }

    @Test fun timesAndPower() {
        assertEquals(1199, TtTargets.parseTime("19:59"))
        assertEquals(5310, TtTargets.parseTime(" 1:28:30 "))
        assertNull(TtTargets.parseTime("19:75"))
        assertNull(TtTargets.parseTime("1975"))
        assertNull(TtTargets.parseTime(""))
        assertEquals(370, TtTargets.parsePower("370 W"))
        assertEquals(370, TtTargets.parsePower("370"))
        assertNull(TtTargets.parsePower("37000"))
        assertEquals("19:59", TtTargets.clock(1199))
        assertEquals("1:28:30", TtTargets.clock(5310))
        assertEquals("0:59", TtTargets.clock(59))
    }

    @Test fun lineText() {
        assertEquals("Targets: 19:59, 370 W", TtTargets.line(TtTargets.Targets(1199, 370)))
        assertEquals("Targets: 19:59", TtTargets.line(TtTargets.Targets(1199, null)))
        assertEquals("Targets: 370 W", TtTargets.line(TtTargets.Targets(null, 370)))
        assertNull(TtTargets.line(TtTargets.Targets(null, null)))
    }

    @Test fun writeAddsAtTopWithBlankLine() {
        val out = TtTargets.write(tt, TtTargets.Targets(1199, 370))
        assertEquals("Targets: 19:59, 370 W\n\n$tt", out)
        assertEquals(TtTargets.Targets(1199, 370), TtTargets.parse(out))
        // steps and their sections are untouched
        assertTrue(PowerBars.sameStepLengths(tt, out))
        assertEquals(StepSections.steps(tt).map { it.section }, StepSections.steps(out).map { it.section })
    }

    @Test fun writeReplacesInPlace() {
        val d = "Targets: 20:10, 360 W\n\n$tt"
        assertEquals("Targets: 19:59, 370 W\n\n$tt", TtTargets.write(d, TtTargets.Targets(1199, 370)))
        val mid = "$tt\nTargets: 20:10"
        assertEquals("$tt\nTargets: 370 W", TtTargets.write(mid, TtTargets.Targets(null, 370)))
    }

    @Test fun writeEmptyRemovesTheLine() {
        assertEquals(tt, TtTargets.write("Targets: 19:59, 370 W\n\n$tt", TtTargets.Targets(null, null)))
        assertEquals(tt, TtTargets.write(tt, TtTargets.Targets(null, null)))
        assertEquals("", TtTargets.write(null, TtTargets.Targets(null, null)))
        assertEquals("Targets: 19:59", TtTargets.write(null, TtTargets.Targets(1199, null)))
    }

    @Test fun fieldsToTargets() {
        assertEquals(TtTargets.Targets(1199, 370), TtTargets.fromFields("19:59", "370"))
        assertEquals(TtTargets.Targets(null, 370), TtTargets.fromFields("", "370 W"))
        assertTrue(TtTargets.fromFields("x", "").isEmpty)
        assertFalse(TtTargets.fromFields("19:59", "").isEmpty)
    }

    // ---------------------------------------------------------------- race mode speaks the power target

    private fun race(r: WattsonRace, secPerKm: Double, watts: Double): List<String> {
        val said = ArrayList<String>()
        var dist = 1000.0
        for (e in 0 until 60) said += r.tick(e, dist + e * 2.5, inRace = false).say
        dist += 150.0
        val speed = 1000.0 / secPerKm
        var e = 60; var raced = 0.0
        while (raced < r.raceDistM + 50) { said += r.tick(e, dist + raced, inRace = true, powerW = watts, hr = 175, loW = 300.0, hiW = 400.0).say; raced += speed; e++ }
        return said
    }

    private val negative = Regex("(?i)too (hard|slow|easy)|behind|slow down|bad|miss|losing|off the pace|fail")

    @Test fun splitSaysRightOnIt() {
        val said = race(WattsonRace(5000.0, 1199, null, powerTarget = 370), 239.0, 371.0)
        val km1 = said.first { it.startsWith("Kilometre one") }
        assertTrue(km1, km1.contains("Three seventy-one watts, right on it."))
        assertTrue(said.none { negative.containsMatchIn(it) })
    }

    @Test fun underTargetSaysSettleInto() {
        val said = race(WattsonRace(5000.0, 1199, null, powerTarget = 370), 245.0, 350.0)
        assertTrue(said.filter { it.startsWith("Kilometre") }.all { it.contains("Settle into three seventy.") })
        assertTrue(said.none { negative.containsMatchIn(it) })
    }

    @Test fun overTargetIsStrong() {
        assertEquals("Three ninety watts, strong.", WattsonRace.powerLine(370, 390.0))
        assertEquals("Three sixty-five watts, right on it.", WattsonRace.powerLine(370, 365.0))
        assertEquals("Settle into three seventy.", WattsonRace.powerLine(370, 340.0))
        assertNull(WattsonRace.powerLine(null, 340.0))
        assertNull(WattsonRace.powerLine(370, null))
    }

    @Test fun noTargetNoPowerWords() {
        val said = race(WattsonRace(5000.0, 1199, null), 239.0, 371.0)
        assertTrue(said.none { it.contains("watts") || it.contains("Settle into three") })
    }

}

/** The power target goes from the pre-run screen to the Wattson process in [WattsonStart] (org.json needs Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TtTargetsStartTest {
    @Test fun startCarriesThePowerTarget() {
        val st = WattsonStart(null, "run", emptyMap(), null, null, false, "book", null, null, 135, 135, 172, raceDistM = 5000.0, targetASec = 1199, powerTargetW = 370)
        assertEquals(370, WattsonStart.fromJson(st.toJson()).powerTargetW)
        assertNull(WattsonStart.fromJson(st.copy(powerTargetW = null).toJson()).powerTargetW)
    }
}
