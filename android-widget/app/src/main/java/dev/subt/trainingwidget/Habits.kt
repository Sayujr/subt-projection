package dev.subt.trainingwidget

import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Daily habits (Settings › Daily habits, off by default): a few yes / no answers about yesterday, kept on this phone, and the average
 * sleep, HRV and resting HR after yes days against no days. Pure rules and text (tested); [HabitsStore] keeps the answers, [HabitsUi] draws.
 *
 * Dates: a habit answered for day D goes with the night after it. intervals.icu files a night's sleep and HRV under the day you wake up,
 * and resting HR under that same day, so D is compared with the values of D + 1.
 */
object Habits {
    /** The most habits asked at once. */
    const val MAX = 5
    const val MAX_NAME = 30
    /** Days the Habits page looks back. */
    const val DAYS = 90L
    /** Past days that can be filled in or corrected. */
    const val EDIT_DAYS = 7
    /** Yes days and No days with a value needed before anything is compared. */
    const val MIN_DAYS = 5
    /** The card goes at this hour. */
    const val UNTIL_HOUR = 12
    /** Nights longer than this are tracking errors, left out as on the Recovery page. */
    const val MAX_SLEEP_H = 14

    /** [active] false: taken off the list, its old answers kept. */
    data class Habit(val id: String, val name: String, val active: Boolean = true)

    /** [days]: a day → habit id → yes / no. A habit without an answer is simply missing, never No. */
    data class State(val on: Boolean = false, val habits: List<Habit> = emptyList(), val days: Map<LocalDate, Map<String, Boolean>> = emptyMap())

    /** The result of a change: the new state, or why it wasn't made. */
    class Change(val state: State?, val error: String? = null)

    val PRESETS = listOf(
        Habit("caffeine", "Caffeine after 14:00", false),
        Habit("alcohol", "Alcohol", false),
        Habit("late", "Late meal", false),
        Habit("screens", "Screens in bed", false),
    )

    const val FULL = "Up to $MAX. Remove one first."

    // ---------------------------------------------------------------- the list

    /** Everything Settings offers: the ready-made ones first (with your name for them), then your own. */
    fun choices(s: State): List<Habit> =
        PRESETS.map { p -> s.habits.firstOrNull { it.id == p.id } ?: p } + s.habits.filter { h -> PRESETS.none { it.id == h.id } }

    /** The habits asked about, in the order of [choices]. */
    fun active(s: State): List<Habit> = choices(s).filter { it.active }

    /** One line, no double spaces, at most [MAX_NAME] characters. */
    fun cleanName(t: String): String = t.replace(Regex("\\s+"), " ").trim().take(MAX_NAME).trim()

    /** Puts the habit [id] of [choices] on the list (its old answers count again). */
    fun pick(s: State, id: String): Change {
        val h = choices(s).firstOrNull { it.id == id } ?: return Change(null, "Not found")
        if (h.active) return Change(s)
        if (active(s).size >= MAX) return Change(null, FULL)
        val on = h.copy(active = true)
        return Change(s.copy(habits = if (s.habits.any { it.id == id }) s.habits.map { if (it.id == id) on else it } else s.habits + on))
    }

    /** Your own habit. A name that is already there puts that one on the list instead of making a second. */
    fun add(s: State, name: String, nowMs: Long): Change {
        val n = cleanName(name)
        if (n.isEmpty()) return Change(null, "Type a name")
        choices(s).firstOrNull { it.name.equals(n, ignoreCase = true) }?.let { return if (it.active) Change(null, "$n is already on the list") else pick(s, it.id) }
        if (active(s).size >= MAX) return Change(null, FULL)
        return Change(s.copy(habits = s.habits + Habit("c$nowMs", n)))
    }

    /** A new name; the answers stay with the habit. */
    fun rename(s: State, id: String, name: String): Change {
        val n = cleanName(name)
        if (n.isEmpty()) return Change(null, "Type a name")
        if (choices(s).any { it.id != id && it.name.equals(n, ignoreCase = true) }) return Change(null, "$n is already on the list")
        return Change(s.copy(habits = s.habits.map { if (it.id == id) it.copy(name = n) else it }))
    }

    fun hasAnswers(s: State, id: String): Boolean = s.days.values.any { id in it }

    /** Off the list. Old answers stay (and with them the name) unless [deleteAnswers]. */
    fun remove(s: State, id: String, deleteAnswers: Boolean): State {
        if (!deleteAnswers && hasAnswers(s, id)) return s.copy(habits = s.habits.map { if (it.id == id) it.copy(active = false) else it })
        return s.copy(habits = s.habits.filter { it.id != id }, days = s.days.mapValues { it.value - id }.filterValues { it.isNotEmpty() })
    }

    /** Puts [id] back as it was in [before], with any answers deleted since; everything else in [now] stays. */
    fun undoRemove(now: State, before: State, id: String): State {
        val h = before.habits.firstOrNull { it.id == id } ?: return now
        if (active(now).none { it.id == id } && active(now).size >= MAX) return now
        val habits = now.habits.filter { it.id != id }.toMutableList().apply { add(before.habits.indexOf(h).coerceAtMost(size), h) }
        val days = now.days.toMutableMap()
        for ((d, m) in before.days) m[id]?.let { v -> val cur = days[d].orEmpty(); if (id !in cur) days[d] = cur + (id to v) }
        return now.copy(habits = habits, days = days)
    }

    // ---------------------------------------------------------------- answers

    /** Sets a day's answers for the habits on the list. One missing from [picks] is left unanswered; answers of removed habits stay. */
    fun setDay(s: State, d: LocalDate, picks: Map<String, Boolean>): State {
        val ids = active(s).map { it.id }.toSet()
        val m = s.days[d].orEmpty().filterKeys { it !in ids } + picks.filterKeys { it in ids }
        return s.copy(days = if (m.isEmpty()) s.days - d else s.days + (d to m))
    }

    /** "None of these": No for every habit on the list. */
    fun none(active: List<Habit>): Map<String, Boolean> = active.associate { it.id to false }

    /** The day's answers for the habits on the list. */
    fun answers(s: State, d: LocalDate): Map<String, Boolean> {
        val ids = active(s).map { it.id }.toSet()
        return s.days[d].orEmpty().filterKeys { it in ids }
    }

    /** The days that can still be filled in: yesterday first. */
    fun editable(today: LocalDate): List<LocalDate> = (1L..EDIT_DAYS).map { today.minusDays(it) }

    /** From the end of quiet hours (06:00, [QuietHours]) until noon. */
    fun isMorning(now: LocalDateTime): Boolean = !QuietHours.isQuiet(now) && now.hour < UNTIL_HOUR

    /** The card on Today: on, a list, morning, and yesterday not answered yet ([marked]: answered from the card). */
    fun cardShows(s: State, now: LocalDateTime, marked: Boolean): Boolean =
        s.on && active(s).isNotEmpty() && isMorning(now) && !marked && answers(s, now.toLocalDate().minusDays(1)).isEmpty()

    /** "Caffeine after 14:00, Late meal", "None of these" or "Not answered", and how many were left out. */
    fun dayText(active: List<Habit>, answers: Map<String, Boolean>): String {
        val known = active.filter { it.id in answers }
        if (known.isEmpty()) return "Not answered"
        val yes = known.filter { answers[it.id] == true }
        val out = active.size - known.size
        val head = if (yes.isNotEmpty()) yes.joinToString(", ") { it.name } else if (out == 0) "None of these" else "No to ${known.size}"
        return head + if (out > 0) " · $out left out" else ""
    }

    // ---------------------------------------------------------------- yes days against no days

    /** intervals.icu's values stored under one date. */
    data class Night(val sleepSecs: Double? = null, val hrv: Double? = null, val rhr: Double? = null)

    enum class Measure(val label: String, val higherIsBetter: Boolean) {
        SLEEP("Sleep", true), HRV("HRV", true), RHR("Resting HR", false);

        fun of(n: Night): Double? = when (this) {
            SLEEP -> n.sleepSecs?.takeIf { it > 0 && it <= MAX_SLEEP_H * 3600.0 }
            HRV -> n.hrv?.takeIf { it > 0 }
            RHR -> n.rhr?.takeIf { it > 0 }
        }

        /** "6h40" for sleep, a whole number for the others. */
        fun text(v: Double): String = if (this != SLEEP) v.roundToInt().toString()
            else (v / 60).roundToInt().let { "${it / 60}h" + String.format(Locale.US, "%02d", it % 60) }
    }

    enum class Tone { NEUTRAL, BETTER, WORSE, MUCH_WORSE }

    /** One line: the averages (null: fewer than [MIN_DAYS] values on either side). */
    data class Row(val measure: Measure, val yes: Double?, val no: Double?, val tone: Tone)

    /** [yes], [no]: days answered. [yesData], [noData]: those with any value the next day. */
    data class Result(val habit: Habit, val yes: Int, val no: Int, val yesData: Int, val noData: Int, val rows: List<Row>) {
        val enough: Boolean get() = yesData >= MIN_DAYS && noData >= MIN_DAYS
    }

    /** intervals.icu's values that belong to the day [d]: those of the next day, after the night. */
    fun nightAfter(nights: Map<LocalDate, Night>, d: LocalDate): Night? = nights[d.plusDays(1)]

    fun compare(h: Habit, s: State, nights: Map<LocalDate, Night>, today: LocalDate): Result {
        val from = today.minusDays(DAYS)
        val days = s.days.filterKeys { !it.isBefore(from) && it.isBefore(today) }.mapNotNull { (d, m) -> m[h.id]?.let { d to it } }
        fun side(v: Boolean) = days.filter { it.second == v }.map { nightAfter(nights, it.first) }
        val yes = side(true); val no = side(false)
        val rows = Measure.entries.map { m -> row(m, yes.mapNotNull { n -> n?.let { m.of(it) } }, no.mapNotNull { n -> n?.let { m.of(it) } }) }
        fun withData(l: List<Night?>) = l.count { n -> n != null && Measure.entries.any { it.of(n) != null } }
        return Result(h, yes.size, no.size, withData(yes), withData(no), rows)
    }

    fun row(m: Measure, yes: List<Double>, no: List<Double>): Row =
        if (yes.size < MIN_DAYS || no.size < MIN_DAYS) Row(m, null, null, Tone.NEUTRAL)
        else Row(m, yes.average(), no.average(), tone(m, yes, no))

    /** Sample variance ÷ count: the square of an average's standard error. */
    private fun se2(v: List<Double>): Double { val a = v.average(); return v.sumOf { (it - a) * (it - a) } / (v.size - 1) / v.size }

    /**
     * A colour only when the averages differ by more than 2 × the standard error of their difference (3 × for much worse), and the
     * difference shows in the numbers on screen.
     */
    fun tone(m: Measure, yes: List<Double>, no: List<Double>): Tone {
        if (yes.size < 2 || no.size < 2) return Tone.NEUTRAL
        val diff = yes.average() - no.average()
        val se = sqrt(se2(yes) + se2(no))
        if (abs(diff) <= 2 * se || m.text(yes.average()) == m.text(no.average())) return Tone.NEUTRAL
        return if ((diff > 0) == m.higherIsBetter) Tone.BETTER else if (abs(diff) > 3 * se) Tone.MUCH_WORSE else Tone.WORSE
    }

    /** "18 yes · 52 no". */
    fun countText(r: Result): String = "${r.yes} yes · ${r.no} no"

    /** "Too few yes days yet (needs 5)"; null when there are enough. */
    fun tooFew(r: Result): String? {
        if (r.enough) return null
        val y = r.yesData < MIN_DAYS; val n = r.noData < MIN_DAYS
        if (y && n) return "Too few yes and no days yet (needs $MIN_DAYS of each)"
        // enough answers, but intervals.icu has no values for some of those nights
        val data = if ((if (y) r.yes else r.no) >= MIN_DAYS) " with data" else ""
        return "Too few ${if (y) "yes" else "no"} days$data yet (needs $MIN_DAYS)"
    }

    const val INFO = "The last $DAYS days. A habit goes with the night after it, so each day is matched with the next day's sleep, HRV and resting HR in " +
        "intervals.icu. The numbers are plain averages.\n\nThe yes value is coloured only when the gap is more than twice what normal ups and downs " +
        "from day to day would give. Yellow: worse. Red: much worse (more than three times). Green: better. White: no clear difference.\n\n" +
        "Skipped days are left out. So are nights over ${MAX_SLEEP_H}h, which are tracking errors. A dash means fewer than $MIN_DAYS yes or no days with that value."

    // ---------------------------------------------------------------- storage text

    /** One habit per line: id|1 or 0|name (URL-encoded). */
    fun encodeList(l: List<Habit>): String = l.joinToString("\n") { "${it.id}|${if (it.active) 1 else 0}|${URLEncoder.encode(it.name, "UTF-8")}" }

    /** Unreadable lines are dropped; more than [MAX] on the list are taken off it. */
    fun decodeList(t: String?): List<Habit> {
        var n = 0
        return t.orEmpty().split("\n").mapNotNull { line ->
            val p = line.split("|")
            if (p.size != 3 || !ID.matches(p[0])) return@mapNotNull null
            val name = runCatching { cleanName(URLDecoder.decode(p[2], "UTF-8")) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Habit(p[0], name, p[1] == "1" && n++ < MAX)
        }.distinctBy { it.id }
    }

    /** "caffeine=1;late=0". */
    fun encodeDay(m: Map<String, Boolean>): String = m.entries.joinToString(";") { "${it.key}=${if (it.value) 1 else 0}" }

    fun decodeDay(t: String?): Map<String, Boolean> = t.orEmpty().split(";").mapNotNull { e ->
        val p = e.split("=")
        if (p.size != 2 || !ID.matches(p[0]) || p[1] !in listOf("0", "1")) null else p[0] to (p[1] == "1")
    }.toMap()

    private val ID = Regex("[a-z0-9]{1,30}")
}
