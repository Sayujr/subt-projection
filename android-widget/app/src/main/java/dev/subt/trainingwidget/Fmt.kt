package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The one place distances and durations are turned into text, so every screen reads the same.
 * Distance: miles with km in brackets, "9.6 mi (15.4 km)". Duration: "1h40" from an hour up, "45m" under it.
 * Pace "7:45 /mi (4:49 /km)", elevation "+610 ft (186 m)", temperature "64°F (18°C)", wind "12 mph (19 km/h)".
 * Every distance shows both units; only map mile markers, chart axes and spoken directions give miles alone. For the rest the *Mi / *F forms give only the imperial unit where space is tight. Display only: stored values stay metric. Pure; no Android.
 */
object Fmt {
    const val M_PER_MI = 1609.344
    const val KM_PER_MI = 1.609344

    /** Miles to one decimal ("9.6"). */
    fun mi(miles: Double): String = String.format(Locale.US, "%.1f", miles)

    /** Kilometres to one decimal ("15.4"). */
    fun km(km: Double): String = String.format(Locale.US, "%.1f", km)

    /** "9.6 mi (15.4 km)" from miles. */
    fun distMi(miles: Double): String = "${mi(miles)} mi (${km(miles * KM_PER_MI)} km)"

    /** "9.6 mi (15.4 km)" from metres. */
    fun dist(meters: Double): String = distMi(meters / M_PER_MI)

    /** "1h40" from 60 minutes up, else "45m" (whole minutes, rounded). */
    fun dur(minutes: Int): String = if (minutes >= 60) String.format(Locale.US, "%dh%02d", minutes / 60, minutes % 60) else "${minutes.coerceAtLeast(0)}m"

    /** [dur] of a number of seconds, rounded to the nearest minute. */
    fun durSec(seconds: Int): String = dur((seconds + 30) / 60)

    const val FT_PER_M = 3.28084
    const val MPH_PER_KMH = 0.621371

    /** "9.6 mi (15.4 km)" from kilometres. */
    fun distKm(km: Double): String = distMi(km / KM_PER_MI)

    /** "9.6 mi" from metres (tight spaces). */
    fun distShort(meters: Double): String = "${mi(meters / M_PER_MI)} mi"

    /** "6.21 mi (9.99 km)" from metres: one workout's own distance. */
    fun dist2(meters: Double): String = String.format(Locale.US, "%.2f mi (%.2f km)", meters / M_PER_MI, meters / 1000)

    /** "350 mi (563 km)" from whole miles (limits and choices). */
    fun whole(miles: Int): String = "$miles mi (${(miles * KM_PER_MI).roundToInt()} km)"

    /** "0.4–1.1 mi (0.6–1.8 km)" from metres; [sep] goes between the two ends. */
    fun span(fromM: Double, toM: Double, sep: String = "–"): String = "${mi(fromM / M_PER_MI)}$sep${mi(toM / M_PER_MI)} mi (${km(fromM / 1000)}$sep${km(toM / 1000)} km)"

    /** "4:49" from seconds (rounded to the second). */
    fun clock(sec: Double): String { val t = sec.roundToInt().coerceAtLeast(0); return String.format(Locale.US, "%d:%02d", t / 60, t % 60) }

    /** "7:45 /mi (4:49 /km)" from minutes per km. */
    fun pace(minPerKm: Double): String = "${clock(minPerKm * KM_PER_MI * 60)} /mi (${clock(minPerKm * 60)} /km)"

    /** [pace] from seconds per km. */
    fun paceSec(secPerKm: Double): String = pace(secPerKm / 60)

    /** "7:45 /mi" from minutes per km (tight spaces). */
    fun paceMi(minPerKm: Double): String = "${clock(minPerKm * KM_PER_MI * 60)} /mi"

    /** "3 s/mi (2 s/km)" for a pace gap or trend given in seconds per km (sign dropped; [decimals] 0 or 1). */
    fun perMi(secPerKm: Double, decimals: Int = 0): String {
        val f = "%.${decimals}f"
        return "${String.format(Locale.US, f, abs(secPerKm) * KM_PER_MI)} s/mi (${String.format(Locale.US, f, abs(secPerKm))} s/km)"
    }

    /** "+610 ft (186 m)" for a climb in metres; [plus] false drops the "+". */
    fun elev(m: Double, plus: Boolean = true): String = "${if (plus) "+" else ""}${(m * FT_PER_M).roundToInt()} ft (${m.roundToInt()} m)"

    /** "610 ft" (tight spaces). */
    fun elevFt(m: Double): String = "${(m * FT_PER_M).roundToInt()} ft"

    /** "12 mph (19 km/h)" from km/h. */
    fun wind(kmh: Double): String = "${(kmh * MPH_PER_KMH).roundToInt()} mph (${kmh.roundToInt()} km/h)"

    /** "12 mph" from km/h (tight spaces). */
    fun windMph(kmh: Double): String = "${(kmh * MPH_PER_KMH).roundToInt()} mph"

    /** "7.5 mph (12.0 km/h)" for a ride speed in km/h. */
    fun speed(kmh: Double): String = String.format(Locale.US, "%.1f mph (%.1f km/h)", kmh * MPH_PER_KMH, kmh)

    /** °C to °F, unrounded. */
    fun cToF(c: Double): Double = c * 9.0 / 5.0 + 32.0

    /** °F to °C, unrounded (the inverse of [cToF]). */
    fun fToC(f: Double): Double = (f - 32.0) * 5.0 / 9.0

    /** Whole °F. */
    fun f(c: Double): Int = cToF(c).roundToInt()

    /** "64°F (18°C)". */
    fun temp(c: Double): String = "${f(c)}°F (${c.roundToInt()}°C)"

    /** "64°F" (tight spaces). */
    fun tempF(c: Double): String = "${f(c)}°F"

    /** "48–54°F (9–12°C)", or [temp] when both ends round the same. */
    fun tempRange(lo: Double, hi: Double): String {
        val fl = f(lo); val fh = f(hi); val cl = lo.roundToInt(); val ch = hi.roundToInt()
        return if (fl == fh && cl == ch) temp(lo) else "${fl}–${fh}°F (${cl}–${ch}°C)"
    }

    /** A setting stored in °C shown as whole °F for a stepper: "68°F (20°C)". */
    fun thresholdText(f: Double): String = "${f.roundToInt()}°F (${fToC(f).roundToInt()}°C)"

    /** The °C to store after a °F stepper moves to [f]: snapped to a whole °F so the screen and the rule agree. */
    fun thresholdStoreC(f: Double): Double = fToC(f.roundToInt().toDouble())
}
