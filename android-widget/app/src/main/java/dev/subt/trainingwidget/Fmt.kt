package dev.subt.trainingwidget

import java.util.Locale

/**
 * The one place distances and durations are turned into text, so every screen reads the same.
 * Distance: miles with km in brackets, "9.6 mi (15.4 km)". Duration: "1h40" from an hour up, "45m" under it. Pure; no Android.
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
}
