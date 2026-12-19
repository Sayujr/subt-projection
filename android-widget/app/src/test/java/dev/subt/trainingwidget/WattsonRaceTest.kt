package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WattsonRaceTest {
    /** Runs a race at a steady [secPerKm] (warm-up of 60 s before it) and returns every state. */
    private fun run(r: WattsonRace, secPerKm: Double, raceDistM: Double = 5000.0): List<WRaceState> {
        val out = ArrayList<WRaceState>()
        var dist = 1000.0   // Stryd's total includes the warm-up
        for (e in 0 until 60) out += r.tick(e, dist + e * 2.5, inRace = false)
        dist += 150.0
        val speed = 1000.0 / secPerKm
        var e = 60
        var raced = 0.0
        while (raced < raceDistM + 50) { out += r.tick(e, dist + raced, inRace = true); raced += speed; e++ }
        return out
    }

    @Test fun splitsEveryKmAndFinish() {
        val r = WattsonRace(5000.0, 1185, 1200)
        val states = run(r, 236.0)
        val said = states.flatMap { it.say }
        assertEquals(4, said.count { it.startsWith("Kilometre") })
        assertTrue(said.any { it.startsWith("Halfway") })
        assertTrue(said.last().contains("A target"))
        assertNotNull(states.last().finishedSec)
    }

    @Test fun pushesInTheLast600OnlyWhenInReach() {
        val onPace = run(WattsonRace(5000.0, 1185, 1200), 238.0).flatMap { it.say }
        assertTrue(onPace.any { it.startsWith("Six hundred") })
        assertTrue(onPace.any { it.startsWith("Two hundred") })
        val slow = run(WattsonRace(5000.0, 1185, 1200), 260.0).flatMap { it.say }
        assertTrue(slow.none { it.startsWith("Six hundred") || it.startsWith("Four hundred") || it.startsWith("Two hundred") || it.startsWith("Sprint") })
        assertTrue(slow.count { it.startsWith("Kilometre") } == 4)
    }

    @Test fun projectionAndSpokenTimes() {
        val r = WattsonRace(5000.0, null, 1200)
        assertEquals(1200, r.projected(600, 2500.0))
        assertEquals("nineteen forty-six", WattsonRace.spoken(1186))
        assertEquals("four oh five", WattsonRace.spoken(245))
        assertEquals("19:46", WattsonRace.clock(1186))
    }
}
