package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import kotlin.math.pow

/**
 * Power-based race model. Race power as a share of CP (Stryd-style): 5K 104 %, 10K 100 %, half 94 %,
 * marathon user-set (default 88 %). Speed = running effectiveness × W/kg.
 */
object PowerModel {
    data class Now(
        val cp: Double, val cpSource: String, val kg: Double?, val re: Double?, val powerHr: Double?,
        val cp6wAgo: Double?, val cp3moAgo: Double?, val slopePerMonth: Double?,
        /** intervals.icu's rolling eFTP estimate (latest), shown alongside the set FTP. */
        val eftp: Double? = null,
    ) {
        val wkg: Double? get() = kg?.let { cp / it }
    }

    val SHARES = listOf(5000.0 to 1.04, 10000.0 to 1.00, 21097.5 to 0.94)

    fun now(ctx: Context): Now? {
        val s = Prefs.snapshot(ctx) ?: return null
        val kg = Prefs.weightOverride(ctx) ?: s.weight
        val withCp = s.runs.filter { it.cp != null }
        // eFTP is intervals.icu's own Run eFTP for the day (wellness sportInfo), the number it shows; per-run values only without wellness
        val eftpDays = s.days.filter { it.runEftp != null }
        val eftp = eftpDays.lastOrNull()?.runEftp ?: withCp.lastOrNull()?.cp
        // Your set FTP is CP; eFTP is the estimate beside it; the 3/12-min curve only if neither exists
        val (cp, src) = when {
            Prefs.cpOverride(ctx) != null -> Prefs.cpOverride(ctx)!! to "the CP you entered in Settings"
            s.runFtp != null -> s.runFtp to "your FTP set in intervals.icu"
            eftp != null -> eftp to "intervals.icu eFTP (no FTP set)"
            s.curveCp != null -> s.curveCp to "90-day power curve estimate (no FTP set)"
            else -> return null
        }
        val today = LocalDate.now()
        fun cpAround(daysAgo: Long) = eftpDays.lastOrNull { it.date <= today.minusDays(daysAgo).toString() }?.runEftp
            ?: withCp.lastOrNull { it.date <= today.minusDays(daysAgo).toString() }?.cp
        val pts = if (eftpDays.size >= 5) eftpDays.mapNotNull { d -> runCatching { LocalDate.parse(d.date).toEpochDay().toDouble() }.getOrNull()?.let { it to d.runEftp!! } }
            else withCp.mapNotNull { r -> runCatching { LocalDate.parse(r.date).toEpochDay().toDouble() }.getOrNull()?.let { it to r.cp!! } }
        val slope = if (pts.size >= 5) {
            val mx = pts.map { it.first }.average(); val my = pts.map { it.second }.average()
            val den = pts.sumOf { (it.first - mx).pow(2) }
            if (den > 0) pts.sumOf { (it.first - mx) * (it.second - my) } / den * 30 else null
        } else null
        val recent = s.runs.takeLast(10)
        val re = recent.mapNotNull { it.re(kg) }.takeIf { it.size >= 3 }?.average()
        val phr = recent.mapNotNull { r -> r.watts?.let { w -> r.avgHr?.let { h -> w / h } } }.takeIf { it.size >= 3 }?.average()
        return Now(cp, src, kg, re, phr, cpAround(42), cpAround(90), slope, eftp)
    }

    /** Race time (s) for a distance at a share of CP, given RE and weight. */
    fun time(distance: Double, cp: Double, share: Double, re: Double, kg: Double): Double = distance / (re * (cp * share / kg))

    /** Race power as a share of CP; null for a distance without one. */
    fun share(ctx: Context, d: RaceDistance): Double? = when (d) { RaceDistance.K5 -> 1.04; RaceDistance.K10 -> 1.00; RaceDistance.HALF -> 0.94; RaceDistance.FULL -> fmShare(ctx); else -> null }

    fun fmShare(ctx: Context) = Prefs.fmPct(ctx) / 100.0

    /** CP needed for a target marathon time. */
    fun cpFor(targetSec: Double, share: Double, re: Double, kg: Double): Double = (42195.0 / targetSec) / re * kg / share
}
