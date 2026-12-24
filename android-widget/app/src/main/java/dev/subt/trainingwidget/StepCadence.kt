package dev.subt.trainingwidget

/**
 * A step's cadence worked out from the cadence stream, running only (pure, no Android): samples under [Cadence.WALK] steps a minute
 * (walking, stops) are left out, the same rule as the Cadence page. intervals.icu keeps run cadence per foot, so a sample counts when
 * twice its value is [Cadence.WALK] or more. The result is per foot too, like intervals.icu's lap average_cadence, which it replaces on
 * the step rows; null when the stream has no running samples in the step (the lap average is used then).
 */
object StepCadence {
    /** Average per-foot cadence of the running samples in [from]..[to] (inclusive), or null. */
    fun perFoot(cadence: List<Double?>, from: Int, to: Int): Double? {
        if (cadence.isEmpty() || from < 0 || to < from) return null
        var sum = 0.0; var n = 0
        for (i in from..minOf(to, cadence.lastIndex)) {
            val c = cadence[i] ?: continue
            if (c * 2 < Cadence.WALK) continue
            sum += c; n++
        }
        return if (n == 0) null else sum / n
    }

    /** The step's cadence: [perFoot] from the stream when it has running samples, else the lap's own average (null when neither). */
    fun forStep(cadence: List<Double?>, from: Int, to: Int, lapAverage: Double?): Double? =
        perFoot(cadence, from, to) ?: lapAverage?.takeIf { it > 0 }
}
