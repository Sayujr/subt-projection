package dev.subt.trainingwidget

import kotlin.math.roundToInt

/**
 * The heart-rate scale for Test steps (time trials, races, CP tests), used instead of the SubT 155–172 band, and with no "too hard"
 * warning (pure, no Android):
 *   under 165 red (really bad) · 165–172 amber (bad) · 172–177 green (good) · 177–185 purple · 185–190 purplish gold · 190–200 gold ·
 *   200+ reddish gold.
 * A value on an edge belongs to the band above it (172 is green). The summary is the share of the step at 172 or more: "61% at 172+".
 */
object TestHr {
    /** Band edges in bpm; band k is EDGES[k-1] ≤ HR < EDGES[k]. */
    val EDGES = listOf(165.0, 172.0, 177.0, 185.0, 190.0, 200.0)

    const val RED = 0xFFE05050.toInt()
    const val AMBER = 0xFFFFB02E.toInt()
    const val GREEN = 0xFF34C77B.toInt()
    const val PURPLE = 0xFFA66BFF.toInt()
    /** Halfway between the purple and the gold. */
    const val PURPLE_GOLD = 0xFFD29E9F.toInt()
    const val GOLD = 0xFFFFD23F.toInt()
    /** Halfway between the gold and a red. */
    const val RED_GOLD = 0xFFEF9147.toInt()

    /** One colour per band, lowest first (7 bands). */
    val COLORS = listOf(RED, AMBER, GREEN, PURPLE, PURPLE_GOLD, GOLD, RED_GOLD)

    /** The line the summary counts from. */
    const val LINE = 172.0

    /** The dashed lines drawn on a Test step's heart-rate strip. */
    val LINES = listOf(165.0, 172.0, 177.0)

    /** The band (0–6) of one heart-rate value. */
    fun band(h: Double): Int = EDGES.count { h >= it }

    fun color(h: Double): Int = COLORS[band(h)]

    /** "under 165", "165–172", …, "200+": the band's range in words. */
    fun rangeText(band: Int): String = when {
        band <= 0 -> "under ${EDGES.first().roundToInt()}"
        band >= EDGES.size -> "${EDGES.last().roundToInt()}+"
        else -> "${EDGES[band - 1].roundToInt()}–${EDGES[band].roundToInt()}"
    }

    /** Seconds (samples) in each of the 7 bands over [from]..[to] of a 1-second HR stream; null when there are no HR samples there. */
    fun bandSeconds(heart: List<Double?>, from: Int, to: Int): List<Double>? {
        if (heart.isEmpty() || from < 0 || to < from) return null
        val out = DoubleArray(EDGES.size + 1)
        var n = 0
        for (i in from..minOf(to, heart.lastIndex)) {
            val h = heart[i] ?: continue
            out[band(h)] += 1.0
            n++
        }
        return if (n == 0) null else out.toList()
    }

    /** Share (0–1) of the samples at [LINE] or more, from [bandSeconds]; null without samples. */
    fun shareAtLine(sec: List<Double>?): Double? {
        if (sec == null) return null
        val tot = sec.sum()
        if (tot <= 0) return null
        val from = band(LINE)
        return sec.drop(from).sum() / tot
    }

    /** "61% at 172+". */
    fun summary(share: Double): String = "${(share * 100).roundToInt()}% at ${LINE.roundToInt()}+"

    /**
     * A time trial, race or CP test by its name (the activity's or the planned workout's), the same words the streaks use
     * ([Streaks.TT]): its main work steps count as Test steps without a long-press.
     */
    fun isAutoTestName(activityName: String?, eventName: String?): Boolean =
        listOfNotNull(activityName, eventName).any { it.isNotBlank() && Streaks.isTtName(it) }
}
