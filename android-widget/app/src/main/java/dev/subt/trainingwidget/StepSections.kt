package dev.subt.trainingwidget

/**
 * Which section of an intervals.icu workout text each step sits in, and how to move one step into another section (pure, no Android).
 *
 * intervals.icu (and this app, see [PowerBars.parseDescription]) read a text line that is not a step and contains "warm" / "cool"
 * ("Warmup", "Cooldown", but also a note such as "Proper warmup first, 10-15m easy") as a section heading: the steps under it, up to the
 * next blank line or the next text line, get warmup:true / cooldown:true. A line such as "3x" or "Main set 5x" repeats the steps under it.
 *
 * [move] changes the text so that one step lands in the section asked for, and no other step changes section:
 *  - out of a warm-up / cool-down: a note line right above the step is reworded so it no longer reads as a heading ("warmup" → "easy
 *    start"); otherwise a blank line and a "Main set" line go in before the step. Steps after it that were in the warm-up keep a
 *    "Warmup" heading of their own.
 *  - into a warm-up / cool-down: a "Warmup" / "Cooldown" heading goes in before the step (after a blank line), and a blank line and
 *    the step's old heading ("Main set", "Warmup") after it when more steps follow in the same section.
 * Step lines themselves are never changed, so the length of the workout and of every step stays the same.
 */
object StepSections {
    enum class Section { WARMUP, COOLDOWN, MAIN }

    /** One line of the text. [heading]: the line index of the text line that opened this line's section (-1 when none). */
    data class Line(val index: Int, val text: String, val isStep: Boolean, val section: Section, val inRepeat: Boolean, val heading: Int)

    private val REPEAT = Regex("""(?i)(?:^|\s)(\d+)\s*x(?:\s|$)""")
    private val BARE = Regex("""(?i)^\W*(warm[\s-]?up|cool[\s-]?down|warm|cool)\W*$""")
    private val WARM_WORDS = Regex("""(?i)warm[\s-]?ups?|warming|warm""")
    private val COOL_WORDS = Regex("""(?i)cool[\s-]?downs?|cooling|cool""")

    const val WARMUP_HEADING = "Warmup"
    const val COOLDOWN_HEADING = "Cooldown"
    const val MAIN_HEADING = "Main set"

    fun isStepLine(t: String) = t.trim().startsWith("-")
    private fun headingSection(t: String): Section {
        val l = t.lowercase()
        return when { l.contains("warm") -> Section.WARMUP; l.contains("cool") -> Section.COOLDOWN; else -> Section.MAIN }
    }

    /** Every line with the section it falls in. */
    fun read(desc: String?): List<Line> {
        if (desc == null) return emptyList()
        val out = ArrayList<Line>()
        var section = Section.MAIN; var repeat = false; var heading = -1
        for ((i, raw) in desc.lines().withIndex()) {
            val t = raw.trim()
            when {
                t.isEmpty() -> { section = Section.MAIN; repeat = false; heading = -1; out += Line(i, raw, false, Section.MAIN, false, -1) }
                isStepLine(t) -> out += Line(i, raw, true, section, repeat, heading)
                REPEAT.containsMatchIn(t) -> { section = Section.MAIN; repeat = true; heading = i; out += Line(i, raw, false, Section.MAIN, false, -1) }
                else -> { section = headingSection(t); repeat = false; heading = i; out += Line(i, raw, false, Section.MAIN, false, -1) }
            }
            // a repeat ends at the first line that is not a step (as in [PowerBars.parseDescription])
        }
        return out
    }

    /** The step lines in order, with their sections. */
    fun steps(desc: String?): List<Line> = read(desc).filter { it.isStep }

    /**
     * The line index of each step in the order intervals.icu runs them (repeats expanded), with each step's seconds
     * ([PowerBars.secondsIn]; 0 for a distance step), the same expansion as [PowerBars.parseDescription].
     */
    fun runOrder(desc: String?): List<Pair<Int, Int>> {
        val lines = read(desc)
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            val t = l.text.trim()
            if (!l.isStep && t.isNotEmpty() && REPEAT.containsMatchIn(t)) {
                val reps = REPEAT.find(t)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 50) ?: 1
                val group = ArrayList<Pair<Int, Int>>()
                var j = i + 1
                while (j < lines.size && lines[j].isStep) { group += lines[j].index to PowerBars.secondsIn(lines[j].text.trim()); j++ }
                repeat(reps) { out += group }
                i = j
                continue
            }
            if (l.isStep) out += l.index to PowerBars.secondsIn(t)
            i++
        }
        return out
    }

    /**
     * The text line of planned step [planIndex] (0-based, repeats expanded, as in the planned workout); [planSeconds] are the planned
     * steps' seconds. Same count: by position; otherwise each planned step takes the next text step of the same length ([PowerBars.matchSteps]).
     * Null when it can't be told.
     */
    fun lineOfPlanStep(desc: String?, planSeconds: List<Int>, planIndex: Int): Int? {
        if (planIndex < 0 || planIndex >= planSeconds.size) return null
        val order = runOrder(desc)
        if (order.isEmpty()) return null
        if (order.size == planSeconds.size) return order[planIndex].first
        var j = 0
        for ((p, s) in planSeconds.withIndex()) {
            val k = (j until order.size).firstOrNull { order[it].second == s }
            if (k == null) { if (p == planIndex) return null; continue }
            if (p == planIndex) return order[k].first
            j = k + 1
        }
        return null
    }

    /** The section a step's kind belongs in: warm-up, cool-down, or the main part (work, test, recovery). */
    fun sectionFor(kind: WorkoutDetail.Kind): Section = when (kind) {
        WorkoutDetail.Kind.WARMUP -> Section.WARMUP
        WorkoutDetail.Kind.COOLDOWN -> Section.COOLDOWN
        else -> Section.MAIN
    }

    sealed class Result {
        /** The new text. */
        data class Changed(val text: String) : Result()
        /** The step already sits in that section; nothing to change. */
        object Already : Result()
        /** It can't be done safely; [why] says why, in plain words. */
        data class Cannot(val why: String) : Result()
    }

    private fun heading(s: Section) = when (s) { Section.WARMUP -> WARMUP_HEADING; Section.COOLDOWN -> COOLDOWN_HEADING; Section.MAIN -> MAIN_HEADING }

    /** A note line reworded so it no longer reads as a warm-up / cool-down heading, or null when it can't be. */
    fun reword(line: String): String? {
        val t = line.replace(WARM_WORDS) { m -> if (m.value.first().isUpperCase()) "Easy start" else "easy start" }
            .replace(COOL_WORDS) { m -> if (m.value.first().isUpperCase()) "Easy finish" else "easy finish" }
        return if (headingSection(t) == Section.MAIN && !REPEAT.containsMatchIn(t.trim())) t else null
    }

    /** True when [line] is only a heading ("Warmup", "Cool down:"), not a note with other words. */
    fun isBareHeading(line: String) = BARE.matches(line.trim())

    /** Moves the step on text line [lineIndex] into section [to]; see the class text. */
    fun move(desc: String, lineIndex: Int, to: Section): Result {
        val lines = read(desc)
        val step = lines.getOrNull(lineIndex)?.takeIf { it.isStep } ?: return Result.Cannot("That step isn't in the workout text")
        if (step.section == to) return Result.Already
        if (step.inRepeat) return Result.Cannot("The step is inside a repeat (\"3x\"), so it can't move on its own")
        val text = lines.map { it.text }.toMutableList()
        // steps after this one in the same section (they must keep their section)
        val after = lines.drop(lineIndex + 1).takeWhile { it.isStep }
        val inserts = HashMap<Int, List<String>>()      // before line i
        val afterStep = ArrayList<String>()
        if (to == Section.MAIN) {
            val h = step.heading
            val before = lines.filter { it.isStep && it.heading == h && it.index < lineIndex }
            val reworded = if (h >= 0 && before.isEmpty() && !isBareHeading(lines[h].text)) reword(lines[h].text) else null
            if (reworded != null) text[h] = reworded
            else inserts[lineIndex] = listOf("", MAIN_HEADING)
            if (after.isNotEmpty()) afterStep += listOf("", heading(step.section))
        } else {
            val prev = lines.getOrNull(lineIndex - 1)
            inserts[lineIndex] = (if (prev != null && prev.text.isNotBlank()) listOf("") else emptyList()) + heading(to)
            if (after.isNotEmpty()) afterStep += listOf("", heading(step.section))
        }
        val out = ArrayList<String>()
        for (i in text.indices) {
            inserts[i]?.let { out += it }
            out += text[i]
            if (i == lineIndex) out += afterStep
        }
        val result = out.joinToString("\n")
        // check: same step lines, only this step changed section, and it is now where it was asked to be
        val was = steps(desc); val now = steps(result)
        val k = was.indexOfFirst { it.index == lineIndex }
        val ok = was.size == now.size && was.indices.all { i ->
            was[i].text == now[i].text && (if (i == k) now[i].section == to else now[i].section == was[i].section)
        } && PowerBars.sameStepLengths(desc, result)
        return if (ok) Result.Changed(result) else Result.Cannot("Couldn't move it without changing other steps")
    }
}
