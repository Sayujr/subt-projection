package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Travel feedback: the steps pace on the move-day widgets, the dry hours outside the travel run window, the stop's weather line. */
class TravelFeedbackTest {
    private val zone = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 16)
    private fun at(h: Int, m: Int = 0) = date.atStartOfDay(zone).toEpochSecond() + h * 3600L + m * 60L
    private fun hour(h: Int, rainMm: Double = 0.0, rainPct: Double = 0.0, temp: Double = 10.0, cloud: Double = 30.0) =
        Weather.Combined(at(h), temp, temp, 2.0, cloud, 0.0, rainMm, rainPct, 5.0, 8.0, null, false)

    @Test fun stepsPacePerHourTo21() {
        // 6.1k at 12:20: 13.9k left over 8h40 → ~1.6k an hour
        assertEquals(1604, PlanCalc.stepsPerHour(6_100, 20_000, 12 * 60 + 20))
        assertEquals("~1.6k steps/hour to 20k", PlanCalc.paceText(6_100, 20_000, 12 * 60 + 20))
        // before 07:00 the waking hours start at 07:00
        assertEquals(1_000, PlanCalc.stepsPerHour(6_000, 20_000, 5 * 60))
        assertNull(PlanCalc.stepsPerHour(20_500, 20_000, 12 * 60))      // met
        assertNull(PlanCalc.stepsPerHour(5_000, 20_000, 21 * 60 + 5))   // day over
        assertEquals("13.9k to go", PlanCalc.toGoText(6_100, 20_000))
        assertEquals("✓ 15k", PlanCalc.toGoText(15_200, 15_000))
        assertEquals("10k", PlanCalc.kTarget(10_000))
        assertTrue(listOf(PlanCalc.paceText(6_100, 20_000, 600), PlanCalc.toGoText(6_100, 20_000)).none { it!!.contains("behind") })
    }

    @Test fun dryHoursOutsideTheWindowAndRainMarked() {
        val hours = (5..22).map { if (it == 6 || it == 7) hour(it, rainMm = 1.2, rainPct = 80.0) else hour(it) }
        val l = TravelDry.lines(hours, date, at(12), at(17, 30), null, zone).map { it.text }
        assertEquals(listOf(
            "Also dry 17:30–23:00 — fine to run later (lit route)",
            "Dry from 08:00 — earlier run possible",
            "🌧 Rain morning 06:00–08:00 — not then outside",
        ), l)
        val dry = TravelDry.lines((5..22).map { hour(it) }, date, at(9), at(12), null, zone).map { it.text }
        assertEquals(listOf("Also dry 12:00–23:00 — fine to run later (lit route)", "Dry from 05:00 — early run possible"), dry)
        // rain at night stops the "later" line where it starts, and is marked
        val night = TravelDry.lines((5..22).map { if (it >= 20) hour(it, rainMm = 0.8, rainPct = 70.0) else hour(it) }, date, at(9), at(12), null, zone)
        assertEquals("Also dry 12:00–20:00", night[0].text)
        assertTrue(night.last().warn && night.last().text.startsWith("🌧 Rain night 20:00–23:00"))
        // what has passed today isn't offered
        val late = TravelDry.lines((5..22).map { hour(it) }, date, at(16), at(18), at(14, 10), zone).map { it.text }
        assertEquals(listOf("Also dry 18:00–23:00 — fine to run later (lit route)", "Dry from 14:00 — earlier run possible"), late)
    }

    @Test fun stopWeatherLine() {
        val hours = (0..23).map { h -> hour(h, rainPct = if (h == 16) 30.0 else 0.0, temp = 5.0 + h / 2.0, cloud = if (h in 10..14) 50.0 else 10.0) }
        val n = StopWeather.summarize(hours, date, at(12, 10), zone)!!
        assertEquals("⛅", n.icon)
        assertEquals(11.0, n.tempC!!, 1e-9)
        assertEquals(30, n.rainPct)
        assertEquals("⛅ 52°F (11°C) · H/L 62/41°F (17/5°C) · 💧 30%", StopWeather.line(n))
        // no rain chance worth saying: left out
        val dry = StopWeather.summarize((0..23).map { hour(it) }, date, at(12), zone)!!
        assertNull(dry.rainPct)
        assertNull(StopWeather.summarize(hours, date.plusDays(3), at(12), zone))
    }
}
