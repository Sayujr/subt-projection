package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** Miles and °F first: the shared Fmt helpers and the °F stepper for the run-window temperature rules (stored in °C). Made-up numbers. */
class UnitsTest {

    @Test fun paceMilesFirst() {
        val kmPace = 4 + 49 / 60.0                       // 4:49 /km
        assertEquals("7:45 /mi (4:49 /km)", Fmt.pace(kmPace))
        assertEquals("7:45 /mi (4:49 /km)", Fmt.paceSec(289.0))
        assertEquals("7:45 /mi", Fmt.paceMi(kmPace))
        assertEquals("1:00", Fmt.clock(59.6))
        assertEquals("0:00", Fmt.clock(-3.0))
    }

    @Test fun paceGapsPerMile() {
        assertEquals("3 s/mi (2 s/km)", Fmt.perMi(2.0))
        assertEquals("sign is dropped", "3 s/mi (2 s/km)", Fmt.perMi(-2.0))
        assertEquals("3.2 s/mi (2.0 s/km)", Fmt.perMi(2.0, 1))
    }

    @Test fun distanceElevationWindSpeed() {
        assertEquals("6.2 mi (10.0 km)", Fmt.distKm(10.0))
        assertEquals("6.2 mi", Fmt.distShort(10_000.0))
        assertEquals("+610 ft (186 m)", Fmt.elev(186.0))
        assertEquals("610 ft (186 m)", Fmt.elev(186.0, plus = false))
        assertEquals("610 ft", Fmt.elevFt(186.0))
        assertEquals("12 mph (19 km/h)", Fmt.wind(19.0))
        assertEquals("19 mph", Fmt.windMph(30.0))
        assertEquals("18.6 mph (30.0 km/h)", Fmt.speed(30.0))
    }

    @Test fun temperatureFahrenheitFirst() {
        assertEquals("64°F (18°C)", Fmt.temp(18.0))
        assertEquals("same as PlanCalc", PlanCalc.temp(11.0), Fmt.temp(11.0))
        assertEquals("64°F", Fmt.tempF(18.0))
        assertEquals("48–54°F (9–12°C)", Fmt.tempRange(9.0, 12.0))
        assertEquals("one value when both ends round the same", "50°F (10°C)", Fmt.tempRange(10.0, 10.2))
    }

    @Test fun thresholdRoundTripKeepsTheStoredValue() {
        // existing settings in °C keep their meaning: shown in °F, converted back exactly
        for (c in listOf(-10.0, 0.0, 5.0, 12.0, 15.0, 16.0, 20.0, 24.0, 35.0)) assertEquals("$c °C", c, Fmt.fToC(Fmt.cToF(c)), 1e-9)
        assertEquals("68°F (20°C)", Fmt.thresholdText(Fmt.cToF(20.0)))
        assertEquals("16 °C is 60.8 °F: shown as 61", "61°F (16°C)", Fmt.thresholdText(Fmt.cToF(16.0)))
        // a whole-°F value stores back as the same °C
        assertEquals(15.0, Fmt.thresholdStoreC(Fmt.cToF(15.0)), 1e-9)
        // one step up from 20 °C (68 °F) stores 69 °F in °C; saved as a Float and read back it still shows 69 °F
        val stored = Fmt.thresholdStoreC(Fmt.cToF(20.0) + 1.0)
        assertEquals(20.5556, stored, 1e-4)
        assertEquals("69°F (21°C)", Fmt.thresholdText(Fmt.cToF(stored.toFloat().toDouble())))
        // a step from an off-grid value snaps to a whole °F
        assertEquals(Fmt.fToC(62.0), Fmt.thresholdStoreC(Fmt.cToF(16.0) + 1.0), 1e-9)
    }

    @Test fun weekDistanceInMiles() {
        assertEquals("32.5", WeekMetrics.miText(52_300.0, Locale.US))
    }
}
