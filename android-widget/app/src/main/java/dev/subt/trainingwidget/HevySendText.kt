package dev.subt.trainingwidget

import java.util.Locale

/**
 * Reading a strength workout's intervals.icu text into exercises for a Hevy routine (pure, no Android).
 *
 * Understands the usual ways a circuit is written:
 *  - a header line ("Circuit A · 2 rounds", "3 rounds:", "Superset B x3", "Warm up", "Cool down") starts a group that runs to the
 *    next blank line or header; each exercise in it gets one set per round,
 *  - exercise lines with or without a bullet: "Plank 30s", "Good Morning 8 reps", "Split Squat 3x10", "Push-up 3 sets of 12",
 *    "Wall sit 1:30", "Dead bug x10", "Bird dog 10 (5 each side)"; text in brackets and after a comma becomes the exercise's note,
 *  - "Rest 60s" lines set the rest after the group (or after the exercise above, outside a group).
 */
object HevySendText {
    /** One exercise as written: [sets] already counts the rounds; [seconds] set means a timed hold; [group] numbers circuits of 2+ exercises. */
    data class Ex(
        val name: String, val sets: Int, val reps: Int?, val seconds: Int?, val notes: String,
        val group: Int?, val rest: Int,
    ) {
        /** "2 × 30s", "2 × 10", "1 set". */
        val setsText: String get() = "$sets × " + when {
            seconds != null -> secText(seconds)
            reps != null -> "$reps"
            else -> "—"
        }
    }

    const val REST_DEFAULT = 60

    /** "Sent 1 routine to Hevy › Home workouts". */
    fun resultText(sent: Int, folder: String): String = "Sent $sent routine${if (sent == 1) "" else "s"} to Hevy › $folder"

    /** "1 new, 2 updated" (empty when nothing was sent). */
    fun detailText(created: Int, updated: Int): String =
        listOfNotNull(created.takeIf { it > 0 }?.let { "$it new" }, updated.takeIf { it > 0 }?.let { "$it updated" }).joinToString(", ")

    /** A plain message for a failed Hevy call: no network, a key Hevy refused, or what Hevy said. */
    fun errorText(e: Throwable): String {
        var c: Throwable? = e
        while (c != null) {
            if (c is java.net.UnknownHostException || c is java.net.ConnectException || c is java.net.SocketTimeoutException ||
                c is java.net.NoRouteToHostException || c.message?.contains("offline", true) == true) return "No network. Try again when you're online."
            c = c.cause
        }
        val m = e.message.orEmpty()
        return when {
            m.contains("rejected the API key") -> "Hevy didn't accept your API key. Check it in Settings."
            e is IllegalStateException && m.isNotBlank() -> m
            m.contains("returned HTTP") -> "Hevy said no (${m.substringAfter("returned ").trim()}). Try again later."
            else -> "Couldn't reach Hevy (${m.ifBlank { e.javaClass.simpleName }}). Try again later."
        }
    }

    fun secText(s: Int): String = when {
        s < 60 -> "${s}s"
        s % 60 == 0 -> "${s / 60} min"
        else -> "${s / 60}:${"%02d".format(s % 60)}"
    }

    private val BULLET = Regex("""^\s*(?:[•·▪◦‣*\-–—]+|\d{1,2}[.)])\s*""")
    private val HEADER_WORD = Regex("""^(circuit|superset|giant set|tri-?set|round|rounds|block|warm[\s-]?up|cool[\s-]?down|finisher|part|section|stretch(?:es|ing)?|mobility|core|main set)\b""", RegexOption.IGNORE_CASE)
    private val ROUNDS = Regex("""(\d+)\s*(?:rounds?|times|laps|circuits?)\b|(?:^|\s)[x×]\s*(\d+)\b|\b(\d+)\s*[x×](?!\s*\d)""", RegexOption.IGNORE_CASE)
    private val PARENS = Regex("""\(([^)]*)\)""")
    private const val UNIT_S = """(?:s|sec|secs|second|seconds|")"""
    private const val UNIT_M = """(?:min|mins|minute|minutes|')"""
    private val SETS_X = Regex("""(\d+)\s*[x×]\s*(\d+)\s*($UNIT_S|$UNIT_M|reps?)?(?![\w])""", RegexOption.IGNORE_CASE)
    private val SETS_OF = Regex("""(\d+)\s*sets?\s*(?:of|x|×)?\s*(\d+)\s*($UNIT_S|$UNIT_M|reps?)?(?![\w])""", RegexOption.IGNORE_CASE)
    private val REPS = Regex("""(\d+)\s*(?:reps?|repetitions|rep)\b""", RegexOption.IGNORE_CASE)
    private val SECS = Regex("""(\d+)\s*$UNIT_S(?![\w])""", RegexOption.IGNORE_CASE)
    private val MINS = Regex("""(\d+(?:\.\d+)?)\s*$UNIT_M(?![\w])""", RegexOption.IGNORE_CASE)
    private val CLOCK = Regex("""\b(\d{1,2}):(\d{2})\b""")
    private val X_REPS = Regex("""[x×]\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
    private val BARE = Regex("""\s(\d+)\s*$""")
    private val REST = Regex("""^rest\b""", RegexOption.IGNORE_CASE)

    private class Q(val start: Int, val end: Int, val sets: Int, val reps: Int?, val secs: Int?)

    private fun unitSecs(v: Int, unit: String?): Int? {
        val u = unit?.lowercase(Locale.US) ?: return null
        return when {
            u.startsWith("rep") -> null
            u == "'" || u.startsWith("m") -> v * 60
            else -> v
        }
    }

    /** The first quantity in [t] (without the bracketed parts), or null. */
    private fun quantity(t: String): Q? {
        SETS_OF.find(t)?.let { m ->
            val n = m.groupValues[1].toInt(); val v = m.groupValues[2].toInt(); val s = unitSecs(v, m.groupValues[3].ifBlank { null })
            return Q(m.range.first, m.range.last + 1, n, if (s == null) v else null, s)
        }
        SETS_X.find(t)?.let { m ->
            val n = m.groupValues[1].toInt(); val v = m.groupValues[2].toInt(); val s = unitSecs(v, m.groupValues[3].ifBlank { null })
            return Q(m.range.first, m.range.last + 1, n, if (s == null) v else null, s)
        }
        val cands = ArrayList<Q>()
        REPS.find(t)?.let { cands += Q(it.range.first, it.range.last + 1, 1, it.groupValues[1].toInt(), null) }
        SECS.find(t)?.let { cands += Q(it.range.first, it.range.last + 1, 1, null, it.groupValues[1].toInt()) }
        MINS.find(t)?.let { cands += Q(it.range.first, it.range.last + 1, 1, null, (it.groupValues[1].toDouble() * 60).toInt()) }
        CLOCK.find(t)?.let { cands += Q(it.range.first, it.range.last + 1, 1, null, it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt()) }
        X_REPS.find(t)?.let { cands += Q(it.range.first, it.range.last + 1, 1, it.groupValues[1].toInt(), null) }
        cands.minByOrNull { it.start }?.let { return it }
        BARE.find(t)?.let { return Q(it.range.first, it.range.last + 1, 1, it.groupValues[1].toInt(), null) }
        return null
    }

    private fun clean(s: String) = s.trim().trim(',', '-', '–', '—', ':', '·', ';', '.', ' ').trim()

    /** A header line: its rounds, or null when it isn't one. */
    fun headerRounds(line: String): Int? {
        val t = BULLET.replace(line, "").trim()
        if (t.isEmpty()) return null
        val noParens = PARENS.replace(t, " ").trim()
        val isHeader = HEADER_WORD.containsMatchIn(noParens) && REPS.find(noParens) == null && SECS.find(noParens) == null && MINS.find(noParens) == null ||
            noParens.endsWith(":") ||
            Regex("""^\d+\s*(?:rounds?|times)\b""", RegexOption.IGNORE_CASE).containsMatchIn(noParens)
        if (!isHeader) return null
        val m = ROUNDS.find(noParens) ?: return 1
        val n = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toIntOrNull() ?: 1
        return n.coerceIn(1, 20)
    }

    /** Seconds in a "Rest 60s" / "Rest 1 min" line, or null when the line isn't a rest line. */
    fun restSeconds(line: String): Int? {
        val t = BULLET.replace(line, "").trim()
        if (!REST.containsMatchIn(t)) return null
        val q = quantity(PARENS.replace(t, " ")) ?: return 0
        return q.secs ?: q.reps ?: 0
    }

    /** One exercise line (without round counting), or null when it isn't one. */
    fun exercise(line: String): Ex? {
        val bulleted = BULLET.find(line) != null
        val t = BULLET.replace(line, "").trim()
        if (t.isEmpty() || t.none { it.isLetter() }) return null
        val notes = ArrayList<String>()
        PARENS.findAll(t).forEach { m -> m.groupValues[1].trim().takeIf { it.isNotEmpty() }?.let { notes += it } }
        val plain = PARENS.replace(t, " ").replace(Regex("\\s+"), " ").trim()
        val q = quantity(plain)
        var name: String
        if (q != null) {
            name = plain.substring(0, q.start)
            clean(plain.substring(q.end)).takeIf { it.isNotEmpty() }?.let { notes.add(0, it) }
        } else {
            // prose, not an exercise: long lines without a number or bullet
            if (!bulleted && plain.split(' ').size > 6) return null
            name = plain
        }
        val cut = name.indexOfFirst { it == ',' || it == ';' }.takeIf { it > 0 } ?: name.indexOf(" - ").takeIf { it > 0 } ?: -1
        if (cut > 0) { clean(name.substring(cut + 1)).takeIf { it.isNotEmpty() }?.let { notes.add(0, it) }; name = name.substring(0, cut) }
        name = clean(name)
        if (name.isEmpty() || name.none { it.isLetter() }) return null
        return Ex(name, q?.sets?.coerceIn(1, 20) ?: 1, q?.reps, q?.secs, notes.joinToString("; "), null, REST_DEFAULT)
    }

    /** Every exercise in [text], in order, with rounds turned into sets and circuits numbered. */
    fun parse(text: String?): List<Ex> {
        if (text.isNullOrBlank()) return emptyList()
        val out = ArrayList<Ex>()
        var rounds = 1
        var inGroup = false
        var groupStart = 0
        var groupNoRest = false
        var groupRest: Int? = null
        var nextGroup = 0
        fun closeGroup() {
            if (!inGroup) return
            val n = out.size - groupStart
            if (n >= 2) {
                val gid = nextGroup++
                for (i in groupStart until out.size) {
                    val last = i == out.size - 1
                    out[i] = out[i].copy(group = gid, rest = if (!last) 0 else groupRest ?: if (groupNoRest) 0 else REST_DEFAULT)
                }
            } else if (n == 1 && groupRest != null) out[out.size - 1] = out[out.size - 1].copy(rest = groupRest!!)
            inGroup = false; rounds = 1; groupRest = null; groupNoRest = false
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) { closeGroup(); continue }
            val rs = restSeconds(line)
            if (rs != null) {
                if (inGroup) groupRest = rs else if (out.isNotEmpty()) out[out.size - 1] = out[out.size - 1].copy(rest = rs)
                continue
            }
            val h = headerRounds(line)
            if (h != null) {
                closeGroup()
                inGroup = true; rounds = h; groupStart = out.size
                groupNoRest = line.contains("no rest", true)
                Regex("""rest\s+(\d+)\s*$UNIT_S""", RegexOption.IGNORE_CASE).find(line)?.let { groupRest = it.groupValues[1].toInt() }
                continue
            }
            val e = exercise(line) ?: continue
            out += if (inGroup) e.copy(sets = (e.sets * rounds).coerceIn(1, 40)) else e
        }
        closeGroup()
        return out
    }
}

/** Matching an exercise name to Hevy's exercise templates (id to title) by a fuzzy score (pure, no Android). */
object HevyMatch {
    data class Match(val id: String?, val title: String?, val score: Double, val confident: Boolean, val remembered: Boolean = false)

    /** A score at or over this, with a clear lead over the next template, is used without asking. */
    const val SURE = 0.85
    const val LEAD = 0.04

    private val STOP = setOf("with", "the", "a", "an", "of", "and", "on", "to", "from", "for", "in", "each")
    private val SYN = mapOf("db" to "dumbbell", "dumbbells" to "dumbbell", "bb" to "barbell", "kb" to "kettlebell", "bw" to "bodyweight",
        "ups" to "up",
        "bicep" to "biceps", "tricep" to "triceps", "resistance" to "band", "glutes" to "glute")

    private fun stem(w: String): String {
        var s = SYN[w] ?: w
        if (s.length > 5 && s.endsWith("ed")) s = s.dropLast(2)
        if (s.length > 5 && (s.endsWith("ches") || s.endsWith("shes") || s.endsWith("sses"))) s = s.dropLast(2)
        if (s.length > 3 && s.endsWith("s") && !s.endsWith("ss")) s = s.dropLast(1)
        return SYN[s] ?: s
    }

    /** Lower case words, equipment in brackets included, plurals and "banded"/"band" folded together. */
    fun words(s: String): List<String> {
        val raw = s.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), " ").trim().split(' ').filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (w in raw) {
            // "sit-up" and "push-up" read as "sit up": the "up" alone carries nothing
            val st = stem(w)
            if (st in STOP) continue
            if (w == "situp" || w == "situps") { out += "sit"; out += "up"; continue }
            if (w == "pushup" || w == "pushups") { out += "push"; out += "up"; continue }
            if (w == "pullup" || w == "pullups") { out += "pull"; out += "up"; continue }
            out += st
        }
        return out
    }

    /** The memory key for a name (so "Banded clam shells" and "banded Clam Shell" share a choice). */
    fun key(name: String): String = words(name).sorted().joinToString(" ")

    private fun bigrams(s: String): List<String> = if (s.length < 2) listOf(s) else (0 until s.length - 1).map { s.substring(it, it + 2) }

    private fun dice(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val pool = b.groupingBy { it }.eachCount().toMutableMap()
        var hit = 0
        for (x in a) { val c = pool[x] ?: 0; if (c > 0) { hit++; pool[x] = c - 1 } }
        return 2.0 * hit / (a.size + b.size)
    }

    /** 0..1: 1 when the words are the same (any order); otherwise a mix of shared words and shared letter pairs. */
    fun score(name: String, title: String): Double {
        val a = words(name); val b = words(title)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a.toSet() == b.toSet()) return 1.0
        val tok = dice(a.distinct(), b.distinct())
        val chr = dice(bigrams(a.joinToString("")), bigrams(b.joinToString("")))
        return minOf(0.99, 0.6 * tok + 0.4 * chr)
    }

    /** Templates ranked for [name], best first. */
    fun ranked(name: String, templates: List<Pair<String, String>>, limit: Int = 40): List<Pair<Pair<String, String>, Double>> =
        templates.map { it to score(name, it.second) }.filter { it.second > 0.0 }
            .sortedWith(compareByDescending<Pair<Pair<String, String>, Double>> { it.second }.thenBy { it.first.second.length }).take(limit)

    /**
     * The picker's list for what you typed: titles containing every typed word first (shortest first), then the fuzzy ranking.
     * An empty search lists the best guesses for [fallback] (the exercise's own name).
     */
    fun search(q: String, fallback: String, templates: List<Pair<String, String>>, limit: Int = 50): List<Pair<String, String>> {
        val t = q.trim()
        if (t.isEmpty()) return ranked(fallback, templates, limit).map { it.first }
        val parts = t.lowercase(Locale.US).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val direct = templates.filter { tp -> val l = tp.second.lowercase(Locale.US); parts.all { l.contains(it) } }.sortedBy { it.second.length }
        val fuzzy = ranked(t, templates, limit).map { it.first }.filter { it !in direct }
        return (direct + fuzzy).take(limit)
    }

    /**
     * The template for [name]: a remembered choice first ([memory]: [key] to template id, only when that template still exists), else the best
     * fuzzy match, confident when it scores [SURE] or more and leads the next by [LEAD].
     */
    fun best(name: String, templates: List<Pair<String, String>>, memory: Map<String, String> = emptyMap()): Match {
        memory[key(name)]?.let { id -> templates.firstOrNull { it.first == id }?.let { return Match(it.first, it.second, 1.0, true, remembered = true) } }
        val r = ranked(name, templates, 2)
        val top = r.firstOrNull() ?: return Match(null, null, 0.0, false)
        val second = r.getOrNull(1)?.second ?: 0.0
        val sure = top.second >= 1.0 || (top.second >= SURE && top.second - second >= LEAD)
        return Match(top.first.first, top.first.second, top.second, sure)
    }
}
