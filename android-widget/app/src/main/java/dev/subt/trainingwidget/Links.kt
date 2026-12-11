package dev.subt.trainingwidget

/** A tappable part of a text: characters [start, end) open the workout [activityId]. */
data class Link(val start: Int, val end: Int, val activityId: String)

/** A text with the workouts it mentions as tappable ranges. Pure logic, tested in BatchRulesTest. */
data class Linked(val text: String, val links: List<Link> = emptyList()) {
    companion object {
        /** [parts] joined with [sep]; every link keeps pointing at its own characters. */
        fun join(parts: List<Linked>, sep: String = "\n"): Linked {
            val sb = StringBuilder(); val links = mutableListOf<Link>()
            parts.forEachIndexed { i, p ->
                if (i > 0) sb.append(sep)
                val off = sb.length
                sb.append(p.text)
                p.links.forEach { links += Link(it.start + off, it.end + off, it.activityId) }
            }
            return Linked(sb.toString(), links)
        }

        /**
         * The lines of a recap read back from the intervals.icu note (plain text) with the links of the app's own
         * lines that say exactly the same thing; a line the app would now word differently stays plain.
         */
        fun relink(recapLines: List<String>, own: List<Linked>): List<Linked> {
            val byText = own.filter { it.links.isNotEmpty() }.associateBy { it.text }
            return recapLines.map { byText[it] ?: Linked(it) }
        }
    }
}

/** Builds a [Linked] piece by piece. */
class LinkedBuilder {
    private val sb = StringBuilder()
    private val links = mutableListOf<Link>()
    fun add(s: String): LinkedBuilder { sb.append(s); return this }
    /** Adds [s]; tappable when [activityId] is a real id. */
    fun link(s: String, activityId: String?): LinkedBuilder {
        val st = sb.length
        sb.append(s)
        if (!activityId.isNullOrEmpty() && s.isNotEmpty()) links += Link(st, sb.length, activityId)
        return this
    }
    fun build() = Linked(sb.toString(), links.toList())
}
