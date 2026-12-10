package dev.subt.trainingwidget

import kotlin.math.exp

/**
 * The one load model of the app, the one intervals.icu uses: Fitness (CTL) is an exponential average over 42 days and Fatigue (ATL)
 * over 7, so one day moves them by 1 − exp(−1/42) and 1 − exp(−1/7) of the gap to that day's load:
 * tomorrow ctl = today + (load − today) × (1 − exp(−1/42)). Checked against intervals.icu: 57.2959 + (78.5 − 57.2959) × 0.023529 = 57.7948
 * (intervals.icu 57.794827).
 *
 * Wherever intervals.icu supplies Fitness / Fatigue / Form (wellness rows, athlete-summary, its own future projection) the app uses
 * those values; this model is only for what-if and build simulations past what intervals.icu has computed.
 */
object LoadModel {
    const val FITNESS_DAYS = 42.0
    const val FATIGUE_DAYS = 7.0

    /** Share of the gap to the day's load that Fitness closes in one day. */
    val K_FITNESS: Double = 1 - exp(-1.0 / FITNESS_DAYS)
    /** Share of the gap to the day's load that Fatigue closes in one day. */
    val K_FATIGUE: Double = 1 - exp(-1.0 / FATIGUE_DAYS)

    /** One day on: end-of-day (Fitness, Fatigue) from the previous end-of-day values and the day's Fitness-weighted and Fatigue-weighted load. */
    fun step(ctl: Double, atl: Double, fitLoad: Double, fatLoad: Double): Pair<Double, Double> =
        (ctl + (fitLoad - ctl) * K_FITNESS) to (atl + (fatLoad - atl) * K_FATIGUE)

    /** Fitness after one day. */
    fun stepFitness(ctl: Double, fitLoad: Double): Double = ctl + (fitLoad - ctl) * K_FITNESS

    /** Fatigue after one day. */
    fun stepFatigue(atl: Double, fatLoad: Double): Double = atl + (fatLoad - atl) * K_FATIGUE

    /** The share of an old value left after [days] days at [tauDays]: exp(−days/tau). */
    fun keep(days: Int, tauDays: Double): Double = exp(-days / tauDays)
}
