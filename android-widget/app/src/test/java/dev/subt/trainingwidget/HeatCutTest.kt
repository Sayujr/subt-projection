package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Heat and run windows: no heat cut-off November to February nor on a trip; elsewhere the card says what holds the window back. */
class HeatCutTest {
    private val zone = ZoneId.of("UTC")
    private val s = RwSettings(hotWinter = 15.0, hotSummer = 20.0, auto = false, summerFrom = 300, summerTo = 1380, winterFrom = 300, winterTo = 1380)
    private val subt = Weather.PlannedRun("SubT", 60, Weather.RunType.SUBT, planned = true)
    private fun t(d: LocalDate, h: Int, m: Int = 0) = d.atStartOfDay(zone).toEpochSecond() + h * 3600L + m * 60L

    /** Hot until 18:00, then cool; UV as given until 16:00. */
    private fun day(d: LocalDate, uv: Double = 0.0) = (0..23).map { h ->
        val c = if (h < 18) 24.0 else 12.0
        Weather.Combined(t(d, h), c, c, 2.0, 10.0, if (h in 8..15) uv else 0.0, 0.0, 0.0, 5.0, 8.0, null, false)
    }
    private fun plan(d: LocalDate, s: RwSettings, uv: Double = 0.0) =
        Weather.plan(d, day(d, uv), emptyList(), listOf(Weather.Sun(d, t(d, 6), t(d, 17, 20))), subt, s, null, zone)

    @Test fun noCutNovemberToFebruaryOrOnATrip() {
        for (m in listOf(11, 12, 1, 2)) assertNull("month $m", Weather.heatCut(s, m))
        assertEquals(15.0, Weather.heatCut(s, 3)!!, 1e-9)
        assertEquals(20.0, Weather.heatCut(s, 7)!!, 1e-9)
        for (m in 1..12) assertNull("trip, month $m", Weather.heatCut(s.copy(heatBlocks = false), m))
        assertFalse(TravelStore.overlayStop(s, Travel.Stop(LocalDate.of(2030, 7, 1), LocalDate.of(2030, 7, 3), "Town A", Travel.Kind.HOTEL, lat = 1.0, lon = 2.0)).heatBlocks)
    }

    @Test fun theWindowOpensBeforeTheAirCools() {
        val june = LocalDate.of(2030, 6, 12); val dec = LocalDate.of(2030, 12, 11)
        assertEquals(t(june, 18), plan(june, s).windows.first().start)
        assertTrue(plan(june, s.copy(heatBlocks = false)).windows.first().start < t(june, 12))
        assertTrue(plan(dec, s).windows.first().start < t(dec, 12))
    }

    @Test fun theCardSaysWhatHoldsTheWindowBack() {
        val june = LocalDate.of(2030, 6, 12); val dec = LocalDate.of(2030, 12, 11)
        assertEquals("Before 18:00: ${Fmt.temp(24.0)}, over your ${Fmt.temp(20.0)} limit · sunset 17:20 is close",
            RwText.beforeLine(plan(june, s), s, zone, null))
        val sun = RwText.beforeLine(plan(dec, s, uv = 5.0), s, zone, t(dec, 13))
        assertTrue(sun, sun!!.startsWith("Before 16:00: UV 5"))
        // nothing holds it back, or it has already started
        assertNull(RwText.beforeLine(plan(dec, s), s, zone, null))
        assertNull(RwText.beforeLine(plan(dec, s, uv = 5.0), s, zone, t(dec, 16, 30)))
    }

    @Test fun noEarlierRunOfferedThroughBlockedHours() {
        val june = LocalDate.of(2030, 6, 12)
        val p = plan(june, s)
        fun lines(why: Map<Long, String>) = TravelDry.lines(p.hours, june, t(june, 18), t(june, 23), t(june, 13), zone, why).map { it.text }
        assertEquals(listOf("Dry from 13:00 — earlier run possible"), lines(emptyMap()))
        assertTrue(lines(p.why).none { "earlier" in it })
    }
}
