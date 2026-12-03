package dev.subt.trainingwidget

/**
 * Easy and E-Steady runs: which of the two the watch follows, as text in the step lines (pure, no Android). Only the description changes:
 * the step count and the length of every step stay as they are (checked with [PowerBars.sameStepLengths]).
 *
 * HR mode (default):   "- 30m 59-64.5% HR (61-65%FMP) press lap"   the watch follows HR; the power sits in the note.
 * Power mode:          "- 30m 61-65% (59-64.5%HRn) press lap"      the watch follows power; the HR sits in a note whose label comes right
 *                      after the % so intervals.icu does not read it as a target.
 * The two forms convert into each other exactly. Numbers are carried as written; only a missing range is filled in by the step's role.
 */
object RunTargets {
    enum class Mode(val label: String) { HR("HR (power as note)"), POWER("Power (HR as note)") }
    enum class Role(val key: String, val label: String) {
        EASY("easy", "Easy steps"), WARMUP("wu", "Warm-up"), BLOCK1("b1", "Block 1"), BLOCK2("b2", "Block 2"), COOLDOWN("cd", "Cool-down")
    }

    /** Ranges ("59-64.5") by role: the HR range used when a step is power-only, the power range used when it has none. */
    class Ranges(val hr: Map<Role, String>, val power: Map<Role, String>)

    val DEFAULT_HR = mapOf(Role.EASY to "59-64.5", Role.WARMUP to "59-64", Role.BLOCK1 to "60-70", Role.BLOCK2 to "67-73", Role.COOLDOWN to "59-66")
    val DEFAULT_POWER = mapOf(Role.EASY to "61-65", Role.WARMUP to "61-65", Role.BLOCK1 to "64-67", Role.BLOCK2 to "67-70", Role.COOLDOWN to "61-65")
    val DEFAULTS = Ranges(DEFAULT_HR, DEFAULT_POWER)

    private val EASY_NAME = Regex("""(?i)\bE-?Steady\b|\bEasy\b""")
    private val ESTEADY_NAME = Regex("""(?i)\bE-?Steady\b""")

    /** Only runs named Easy or E-Steady; app-created runs ("(double)", "Added by Training Today") and everything else are left alone. */
    fun eligible(name: String, description: String?): Boolean =
        EASY_NAME.containsMatchIn(name) && !name.contains("(double)", ignoreCase = true) &&
            description?.contains("Added by Training Today") != true && !description.isNullOrBlank()

    /** Cheap name check before the description is read. */
    fun nameMatches(name: String) = EASY_NAME.containsMatchIn(name) && !name.contains("(double)", ignoreCase = true)

    private const val NUM = """\d+(?:\.\d+)?"""
    private val HR_FORM = Regex("""^(-\s*\S+)\s+($NUM-$NUM)%\s*HR\s*(?:\(($NUM-$NUM)%FMP\))?\s*(.*)$""")
    private val POWER_FORM = Regex("""^(-\s*\S+)\s+($NUM-$NUM)%(?!\s*HR)(?![A-Za-z0-9.])\s*(?:\(($NUM-$NUM)%HRn\))?\s*(.*)$""")

    private fun tail(t: String) = if (t.isEmpty()) "" else " $t"

    private fun rewrite(line: String, mode: Mode, role: Role, r: Ranges): String {
        HR_FORM.find(line)?.let { m ->
            val (prefix, hr, pw, rest) = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            val power = pw.ifEmpty { r.power.getValue(role) }
            return if (mode == Mode.HR) "$prefix $hr% HR ($power%FMP)${tail(rest)}" else "$prefix $power% ($hr%HRn)${tail(rest)}"
        }
        POWER_FORM.find(line)?.let { m ->
            val (prefix, pw, hr, rest) = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            val heart = hr.ifEmpty { r.hr.getValue(role) }
            return if (mode == Mode.HR) "$prefix $heart% HR ($pw%FMP)${tail(rest)}" else "$prefix $pw% ($heart%HRn)${tail(rest)}"
        }
        return line
    }

    /**
     * The description with every step line in [mode]. Roles: steps under a "Warmup" / "Cooldown" header (up to the blank line) are warm-up /
     * cool-down; in an E-Steady run the other steps are block 1, block 2 (then block 2); in an Easy run they are easy steps. Everything that is
     * not a step line (headers, "2x", notes) is kept as it is. Returns [description] unchanged when it has no step it understands.
     */
    fun convert(name: String, description: String, mode: Mode, ranges: Ranges = DEFAULTS): String {
        val eSteady = ESTEADY_NAME.containsMatchIn(name)
        var section: Role? = null
        var blocks = 0
        val out = description.lines().map { raw ->
            val t = raw.trim()
            when {
                t.isEmpty() -> { section = null; raw }
                t.startsWith("-") -> {
                    val role = section ?: if (eSteady) { blocks++; if (blocks == 1) Role.BLOCK1 else Role.BLOCK2 } else Role.EASY
                    val lead = raw.takeWhile { it == ' ' || it == '\t' }
                    lead + rewrite(t, mode, role, ranges)
                }
                t.equals("warmup", true) || t.equals("warm-up", true) || t.equals("warm up", true) -> { section = Role.WARMUP; raw }
                t.equals("cooldown", true) || t.equals("cool-down", true) || t.equals("cool down", true) -> { section = Role.COOLDOWN; raw }
                else -> raw
            }
        }
        val result = out.joinToString("\n")
        // never change the length of a scheduled workout or its steps
        return if (PowerBars.sameStepLengths(description, result)) result else description
    }

    /** The mode a description is in: HR when its steps carry "% HR", Power when they carry a "HRn" note or a bare power range; null when mixed or unknown. */
    fun modeOf(description: String): Mode? {
        val steps = description.lines().map { it.trim() }.filter { it.startsWith("-") }
        val hr = steps.count { HR_FORM.containsMatchIn(it) && it.contains("%FMP") }
        val pw = steps.count { POWER_FORM.containsMatchIn(it) && it.contains("%HRn") }
        return when { hr > 0 && pw == 0 -> Mode.HR; pw > 0 && hr == 0 -> Mode.POWER; else -> null }
    }

    /** The new description for an eligible run, or null when nothing would change (already in [mode], not eligible, or no step understood). */
    fun rewritten(name: String, description: String?, mode: Mode, ranges: Ranges = DEFAULTS): String? {
        if (!eligible(name, description)) return null
        val out = convert(name, description!!, mode, ranges)
        return out.takeIf { it != description }
    }
}
