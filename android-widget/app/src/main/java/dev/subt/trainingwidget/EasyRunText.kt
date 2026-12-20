package dev.subt.trainingwidget

/**
 * Workout text of an easy run the app adds (today's run, a double, a swap, a travel pick, a Build double): always 2 equal work steps of
 * half the time each, in the plan's own step format (the one E-Steady runs use, see [RunTargets]). No warm-up or cool-down is added.
 *
 *   HR mode, with the heart-rate range:   "- 17m30s 59-64.5% HR (61-65%FMP)" twice
 *   Power mode, with the heart-rate range: "- 17m30s 61-65% (59-64.5%HRn)" twice
 *   No heart-rate range:                   "- 17m30s 61-65%" twice
 *
 * Pure (no Android), unit tested.
 */
object EasyRunText {
    /** "30m", or "17m30s" when the half isn't whole minutes. */
    fun stepTime(seconds: Int): String {
        val m = seconds / 60; val s = seconds % 60
        return if (s == 0) "${m}m" else "${m}m${s}s"
    }

    /** The two halves of [minutes], in seconds (equal; an odd minute splits into 30 s). */
    fun halves(minutes: Int): Pair<Int, Int> {
        val total = minutes.coerceAtLeast(1) * 60
        return total / 2 to total - total / 2
    }

    /**
     * [pct] is the power range as the app writes it ("61-65%"); [hr] the heart-rate range of an easy step ("59-64.5", % of threshold HR, as in
     * Settings › Training targets), or null to write power only. [note] follows after a blank line.
     */
    fun build(minutes: Int, pct: String, note: String, hr: String? = null, mode: RunTargets.Mode = RunTargets.Mode.HR): String {
        val power = pct.trim().removeSuffix("%").trim()
        val heart = hr?.trim()?.removeSuffix("%")?.trim()?.takeIf { it.isNotEmpty() }
        val target = when {
            heart == null -> "$power%"
            mode == RunTargets.Mode.HR -> "$heart% HR ($power%FMP)"
            else -> "$power% ($heart%HRn)"
        }
        val (a, b) = halves(minutes)
        return "- ${stepTime(a)} $target\n- ${stepTime(b)} $target\n\n$note"
    }
}
