package dev.subt.trainingwidget

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SubtModelTest {
    @After fun reset() { SubtModel.RATIO = SubtModel.RATIO_DEFAULT; SubtModel.BASIS = null; SubtModel.ADJUSTED = false }

    @Test fun subThreeNeedsWhatTheVdotFormulaSays() {
        SubtModel.RATIO = 1.0
        val need = SubtModel.requiredSubt(3, SubtModel.SUB3); val v = Vdot.of(42195.0, SubtModel.SUB3)
        assertEquals(v, SubtModel.vdot(need), 0.05); assertEquals(Vdot.pace(v, 0.88) / 60, need, 0.01)
        assertEquals(SubtModel.SUB3, SubtModel.full(need), 2.0); assertEquals(Vdot.time(v, 5000.0), SubtModel.fiveK(need), 2.0)
    }

    @Test fun aSlowerRatioAsksForASlowerSubt() {
        SubtModel.RATIO = 1.0; val a = SubtModel.requiredSubt(3, SubtModel.SUB3); SubtModel.RATIO = 1.08; assertEquals(a * 1.08, SubtModel.requiredSubt(3, SubtModel.SUB3), 0.01)
    }

    @Test fun gainsAreSteadyFromTheFirstMonth() {
        val p = SubtModel.path(5.0, SubtModel.REAL, 6); val step = p.zipWithNext { a, b -> (a - b) * 60 }
        assertTrue("$step", step.all { it in 1.9..2.1 })
    }

    @Test fun theBestFiveKCountsUnlessItIsOldAndThereIsANewerOne() {
        val today = LocalDate.of(2030, 7, 1); val best = Pb(1200.0, "2030-03-01", "race"); val recent = Pb(1230.0, "2030-06-01", "test")
        assertSame(best, SubtModel.basis(best, recent, today)); assertSame(recent, SubtModel.basis(best.copy(date = "2029-10-01"), recent, today))
        assertNotNull("an old best is still better than nothing", SubtModel.basis(best.copy(date = "2029-10-01"), null, today))
    }
}
