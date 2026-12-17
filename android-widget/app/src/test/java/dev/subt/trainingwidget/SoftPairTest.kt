package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Test

class SoftPairTest {
    private val d = "2026-12-16"
    private val main = SoftPair.Ev(1, d, "Run", "60m Easy", "", "${d}T00:00:00", "WORKOUT")
    private val gym = SoftPair.Ev(2, d, "WeightTraining", "Gym", "", "${d}T00:00:00", "WORKOUT")
    private val dbl = SoftPair.Ev(3, d, "Run", "Easy run (double)", "- 40m", "${d}T17:30:00", "WORKOUT")
    private fun run(id: String, t: String) = SoftPair.Act(id, d, "Run", "${d}T$t")

    @Test fun oneRunTakesTheMainRunAndTheDoubleStays() {
        assertEquals(mapOf(1L to "a"), SoftPair.pairs(listOf(main, gym, dbl), listOf(run("a", "19:54:52")), emptySet(), emptySet()))
    }

    @Test fun twoRunsTakeBoth() {
        assertEquals(mapOf(1L to "a", 3L to "b"),
            SoftPair.pairs(listOf(main, gym, dbl), listOf(run("a", "07:00:00"), run("b", "18:00:00")), emptySet(), emptySet()))
    }

    @Test fun linkedOnesAreLeftAlone() {
        assertEquals(mapOf(3L to "b"),
            SoftPair.pairs(listOf(main, dbl), listOf(run("a", "07:00:00"), run("b", "18:00:00")), setOf(1L), setOf("a")))
    }

    @Test fun otherDayOrSportDoesNotCount() {
        val ride = SoftPair.Act("r", d, "Ride", "${d}T10:00:00")
        val yesterday = SoftPair.Act("y", "2026-12-15", "Run", "2026-12-15T10:00:00")
        assertEquals(emptyMap<Long, String>(), SoftPair.pairs(listOf(main, gym), listOf(ride, yesterday), emptySet(), emptySet()))
    }
}
