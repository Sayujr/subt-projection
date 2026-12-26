package dev.subt.trainingwidget

import android.content.Context
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** One busy stretch: [startMin]–[endMin] minutes after midnight (local time), with an optional [name] ("Evening", "Meeting"). */
data class BusyBlock(val startMin: Int, val endMin: Int, val name: String = "") {
    /** "17:35–19:00 Evening". */
    val label: String get() = BusyTimes.range(startMin, endMin) + if (name.isBlank()) "" else " ${name.trim()}"
}

/**
 * Busy times: stretches you can't run (a meeting, an evening obligation), kept on this phone only (never written to intervals.icu).
 * A run may not overlap one: it must END [BusyTimes.Buffers.before] minutes before a busy stretch starts (time to get ready for it) and
 * can START only [BusyTimes.Buffers.after] minutes after it ends. The pure rules live here (tested); [BusyStore] keeps them.
 */
object BusyTimes {
    const val DEFAULT_BEFORE = 20
    const val DEFAULT_AFTER = 15
    /** One-off days older than this (and skipped dates of weekly ones) are dropped. */
    const val KEEP_DAYS = 30L
    const val HISTORY_MAX = 30

    data class Buffers(val before: Int = DEFAULT_BEFORE, val after: Int = DEFAULT_AFTER)

    /**
     * A block on one [date], or a weekly one ([weekday] set) from [from] on, minus the [skips] (removed for that day only).
     */
    data class Entry(
        val id: Long,
        val block: BusyBlock,
        val date: LocalDate? = null,
        val weekday: DayOfWeek? = null,
        val from: LocalDate? = null,
        val skips: Set<LocalDate> = emptySet(),
    ) {
        val repeats: Boolean get() = weekday != null
        fun appliesTo(d: LocalDate): Boolean =
            if (weekday != null) d.dayOfWeek == weekday && (from == null || !d.isBefore(from)) && d !in skips
            else d == date
    }

    /** A time you've added before: how often, and when last (epoch ms). */
    data class Used(val block: BusyBlock, val uses: Int, val last: Long)

    data class State(val entries: List<Entry> = emptyList(), val history: List<Used> = emptyList())

    // ---------------------------------------------------------------- text

    fun hhmm(min: Int): String { val m = Math.floorMod(min, 24 * 60); return String.format(Locale.US, "%02d:%02d", m / 60, m % 60) }
    fun range(a: Int, b: Int): String = "${hhmm(a)}–${if (b >= 24 * 60) "24:00" else hhmm(b)}"

    // ---------------------------------------------------------------- minutes arithmetic

    /** Each free window minus every busy span (half-open [start, end)); pieces in time order, empty pieces dropped. */
    fun subtractL(windows: List<Pair<Long, Long>>, busy: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        if (busy.isEmpty()) return windows
        val cuts = busy.filter { it.second > it.first }.sortedBy { it.first }
        val out = ArrayList<Pair<Long, Long>>()
        for (w in windows) {
            var pieces = listOf(w)
            for (c in cuts) {
                pieces = pieces.flatMap { p ->
                    if (c.second <= p.first || c.first >= p.second) listOf(p)
                    else listOfNotNull(
                        (p.first to c.first).takeIf { c.first > p.first },
                        (c.second to p.second).takeIf { c.second < p.second },
                    )
                }
            }
            out += pieces.filter { it.second > it.first }
        }
        return out
    }

    /** [subtractL] in minutes. */
    fun subtract(windows: List<Pair<Int, Int>>, busy: List<Pair<Int, Int>>): List<Pair<Int, Int>> =
        subtractL(windows.map { it.first.toLong() to it.second.toLong() }, busy.map { it.first.toLong() to it.second.toLong() })
            .map { it.first.toInt() to it.second.toInt() }

    /** Removes each block with its buffers, [start − before, end + after), from every free window (minutes). */
    fun subtract(windows: List<Pair<Int, Int>>, blocks: List<BusyBlock>, beforeMin: Int, afterMin: Int): List<Pair<Int, Int>> =
        subtract(windows, spans(blocks, beforeMin, afterMin))

    /** The blocks with their buffers, [start − before, end + after), merged where they touch, in time order. */
    fun spans(blocks: List<BusyBlock>, beforeMin: Int, afterMin: Int): List<Pair<Int, Int>> =
        merge(blocks.filter { it.endMin > it.startMin }.map { (it.startMin - beforeMin.coerceAtLeast(0)) to (it.endMin + afterMin.coerceAtLeast(0)) })

    fun merge(sp: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (s in sp.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && s.first <= last.second) out[out.size - 1] = last.first to maxOf(last.second, s.second) else out += s
        }
        return out
    }

    /** Busy minutes (the blocks themselves, no buffers) between [from] and [to]. */
    fun busyMinutes(blocks: List<BusyBlock>, from: Int, to: Int): Int {
        if (to <= from) return 0
        return merge(blocks.map { it.startMin to it.endMin }).sumOf { (a, b) -> (minOf(b, to) - maxOf(a, from)).coerceAtLeast(0) }
    }

    // ---------------------------------------------------------------- start by (the plan widgets)

    /**
     * Start-by with busy times. [startBy]: the latest time to start; [endBy]: when the run must be over (18:00, or the busy block's start
     * minus the get-ready buffer); [note]: "or after 19:15" (a free gap later in the day that also fits), or "not before 10:15" (busy now).
     */
    data class Start(val startBy: Int, val endBy: Int, val note: String?)

    /**
     * The start-by time around busy times. [spans] are the busy blocks WITH their buffers ([spans]); [bufferMin] is the plan widgets'
     * ready / warm-up buffer before the run, as without busy times.
     *
     * No double counting: a busy block cuts the free day at (block start − before). That buffer is the time you need to get ready for
     * the obligation after the run, so the run must END there; the usual ready buffer ([bufferMin]) is the time before the run and is
     * taken off as always: start by = (block start − before) − run − ready buffer.
     *
     * Picks the last free gap before [deadline] (18:00) that the run plus buffer fits in (clipped to the deadline); while that start-by
     * is still ahead it is the answer, with "or after HH:MM" when a later gap (up to [late], 21:00) fits too. Once it has passed (or none
     * fits) the next gap from now that still fits is used, ending by [late]. Null when nothing is busy (the caller keeps the plain rule).
     */
    fun startPlan(runMin: Int, bufferMin: Int, spans: List<Pair<Int, Int>>, nowMin: Int,
                  deadline: Int = PlanCalc.DEADLINE_MIN, late: Int = PlanCalc.LATE_MIN): Start? {
        if (spans.isEmpty()) return null
        val need = runMin.coerceAtLeast(0) + bufferMin.coerceAtLeast(0)
        val gaps = subtract(listOf(0 to late), spans)
        val busyNow = spans.firstOrNull { nowMin >= it.first && nowMin < it.second }
        val notBefore = busyNow?.let { "not before ${hhmm(it.second)}" }
        val pre = gaps.filter { it.first < deadline }.map { it.first to minOf(it.second, deadline) }.filter { it.second - it.first >= need }.lastOrNull()
        // a later gap (after the one used) that also fits: "or after 19:15"
        val after = gaps.firstOrNull { g -> (pre == null || g.first > pre.second) && g.second - g.first >= need }
        if (pre != null && pre.second - need >= nowMin) {
            val note = notBefore ?: after?.let { "or after ${hhmm(it.first)}" }
            return Start(pre.second - need, pre.second, note)
        }
        // the gap before 18:00 is gone (or there never was one): the next gap from now that still fits, to be over by 21:00
        val next = gaps.firstOrNull { g -> g.second > nowMin && g.second - maxOf(g.first, nowMin) >= need }
        if (next != null) {
            val note = if (next.first > nowMin) "not before ${hhmm(next.first)}" else notBefore
            return Start(next.second - need, next.second, note)
        }
        return Start((pre ?: (0 to deadline)).second - need, (pre ?: (0 to deadline)).second, null)
    }

    /** "17:35–19:00 Evening · run ends by 17:15 or starts after 19:15"; more blocks: their labels, then "free until …, A–B, after …". */
    fun todayLine(blocks: List<BusyBlock>, b: Buffers): String? {
        val bl = blocks.sortedBy { it.startMin }
        if (bl.isEmpty()) return null
        val labels = bl.joinToString(", ") { it.label }
        if (bl.size == 1) {
            val x = bl[0]
            val end = x.startMin - b.before
            val start = x.endMin + b.after
            val parts = ArrayList<String>()
            if (end > 0) parts += "run ends by ${hhmm(end)}"
            if (start < 24 * 60) parts += (if (parts.isEmpty()) "run " else "") + "starts after ${hhmm(start)}"
            return labels + if (parts.isEmpty()) "" else " · " + parts.joinToString(" or ")
        }
        val gaps = subtract(listOf(0 to 24 * 60), spans(bl, b.before, b.after))
        if (gaps.isEmpty()) return "$labels · no time to run"
        val free = gaps.joinToString(", ") { (a, e) ->
            when {
                a <= 0 -> "until ${hhmm(e)}"
                e >= 24 * 60 -> "after ${hhmm(a)}"
                else -> range(a, e)
            }
        }
        return "$labels · free $free"
    }

    /** "Busy 17:35–19:00" (and more, comma separated) for the morning notification; null when nothing is busy. */
    fun notifLine(blocks: List<BusyBlock>): String? =
        blocks.sortedBy { it.startMin }.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Busy ") { range(it.startMin, it.endMin) }

    // ---------------------------------------------------------------- the state (pure changes)

    fun blocksOn(s: State, d: LocalDate): List<BusyBlock> =
        s.entries.filter { it.appliesTo(d) }.map { it.block }.distinct().sortedBy { it.startMin }

    fun entriesOn(s: State, d: LocalDate): List<Entry> = s.entries.filter { it.appliesTo(d) }.sortedBy { it.block.startMin }

    private fun key(b: BusyBlock) = Triple(b.startMin, b.endMin, b.name.trim().lowercase(Locale.US))

    /** Adds [block] on [date] ([repeat]: every week on that weekday from [date]) and counts it in the history. */
    fun add(s: State, block: BusyBlock, date: LocalDate, repeat: Boolean, nowMs: Long, id: Long = nowMs): State {
        val b = block.copy(name = block.name.trim())
        val e = if (repeat) Entry(id, b, weekday = date.dayOfWeek, from = date) else Entry(id, b, date = date)
        // the same one-off on the same day twice is once
        val entries = if (!repeat && s.entries.any { !it.repeats && it.date == date && key(it.block) == key(b) }) s.entries else s.entries + e
        return State(entries, bump(s.history, b, nowMs))
    }

    fun bump(h: List<Used>, b: BusyBlock, nowMs: Long): List<Used> {
        val old = h.firstOrNull { key(it.block) == key(b) }
        val rest = h.filter { key(it.block) != key(b) }
        return sortHistory(rest + Used(old?.block ?: b, (old?.uses ?: 0) + 1, nowMs)).take(HISTORY_MAX)
    }

    /** Most used first; a tie: the most recent first. */
    fun sortHistory(h: List<Used>): List<Used> = h.sortedWith(compareByDescending<Used> { it.uses }.thenByDescending { it.last })

    /** Removes [entry] for [date]: a one-off is gone, a weekly one skips that day only. */
    fun removeOn(s: State, entry: Entry, date: LocalDate): State = s.copy(entries = s.entries.mapNotNull { e ->
        when {
            e.id != entry.id -> e
            e.repeats -> e.copy(skips = e.skips + date)
            else -> null
        }
    })

    /** Stops a weekly one altogether. */
    fun stopRepeat(s: State, entry: Entry): State = s.copy(entries = s.entries.filter { it.id != entry.id })

    fun renameHistory(s: State, b: BusyBlock, name: String): State {
        val nb = b.copy(name = name.trim())
        val h = s.history.map { if (key(it.block) == key(b)) it.copy(block = nb) else it }
        // renaming onto another entry merges the two
        val merged = h.groupBy { key(it.block) }.values.map { g -> Used(g.first().block, g.sumOf { it.uses }, g.maxOf { it.last }) }
        return s.copy(history = sortHistory(merged))
    }

    fun removeHistory(s: State, b: BusyBlock): State = s.copy(history = s.history.filter { key(it.block) != key(b) })

    /** Drops one-off days older than [KEEP_DAYS] and old skipped dates of weekly ones. */
    fun prune(s: State, today: LocalDate): State {
        val cut = today.minusDays(KEEP_DAYS)
        return s.copy(entries = s.entries.mapNotNull { e ->
            when {
                e.repeats -> e.copy(skips = e.skips.filter { !it.isBefore(cut) }.toSet())
                e.date != null && e.date.isBefore(cut) -> null
                else -> e
            }
        })
    }

    // ---------------------------------------------------------------- encoding (one line per entry / history item)

    private fun enc(t: String) = URLEncoder.encode(t, "UTF-8")
    private fun dec(t: String) = runCatching { URLDecoder.decode(t, "UTF-8") }.getOrDefault(t)

    fun encode(s: State): String {
        val lines = ArrayList<String>()
        for (e in s.entries) lines += listOf("E", e.id, e.block.startMin, e.block.endMin, e.date ?: "-", e.weekday?.value ?: "-", e.from ?: "-",
            e.skips.sorted().joinToString(",").ifEmpty { "-" }, enc(e.block.name)).joinToString("|")
        for (h in s.history) lines += listOf("H", h.block.startMin, h.block.endMin, h.uses, h.last, enc(h.block.name)).joinToString("|")
        return lines.joinToString("\n")
    }

    fun decode(t: String?): State {
        if (t.isNullOrBlank()) return State()
        val entries = ArrayList<Entry>()
        val hist = ArrayList<Used>()
        for (line in t.split("\n")) runCatching {
            val p = line.split("|")
            when (p[0]) {
                "E" -> {
                    val date = p[4].takeIf { it != "-" }?.let { LocalDate.parse(it) }
                    val wd = p[5].takeIf { it != "-" }?.toIntOrNull()?.let { DayOfWeek.of(it) }
                    val from = p[6].takeIf { it != "-" }?.let { LocalDate.parse(it) }
                    val skips = p[7].takeIf { it != "-" }?.split(",")?.mapNotNull { d -> runCatching { LocalDate.parse(d) }.getOrNull() }?.toSet().orEmpty()
                    if (date != null || wd != null) entries += Entry(p[1].toLong(), BusyBlock(p[2].toInt(), p[3].toInt(), dec(p.getOrElse(8) { "" })), date, wd, from, skips)
                }
                "H" -> hist += Used(BusyBlock(p[1].toInt(), p[2].toInt(), dec(p.getOrElse(5) { "" })), p[3].toInt(), p[4].toLong())
                else -> Unit
            }
        }
        return State(entries, sortHistory(hist))
    }

    // ---------------------------------------------------------------- run windows: trimming a day plan

    /**
     * [p] with its windows cut around [blocks] (each with its buffers): every piece must still hold the run plus buffer ([Weather.DayPlan.needSec]);
     * the shown window, the best stretch, the split and the double's window follow. With no blocks the plan is returned as it is.
     *
     * A window cut by a busy block now ends at (block start − before): the run must be OVER by then, the before-buffer being the time to get
     * ready for the obligation. The heads-up's start-by then takes your ready time (Notifications › Ready time, the time before the run)
     * off that end as it always does: start by = cut end − run − ready. Two different stretches, so nothing is counted twice.
     */
    fun trimPlan(p: Weather.DayPlan, blocks: List<BusyBlock>, b: Buffers, zone: ZoneId, nowSec: Long?): Weather.DayPlan {
        if (blocks.isEmpty() || p.noData) return p
        val cut = spans(blocks, b.before, b.after).map { Weather.atMinutes(p.date, it.first, zone) to Weather.atMinutes(p.date, it.second, zone) }
        fun hits(w: Weather.Window) = cut.any { w.start < it.second && w.end > it.first }
        fun cutWins(ws: List<Weather.Window>): List<Weather.Window> = ws.flatMap { w ->
            if (!hits(w)) listOf(w)
            else subtractL(listOf(w.start to w.end), cut).filter { it.second - it.first >= p.needSec }
                .map { (a, e) -> w.copy(start = a, end = e, narrow = w.narrow || e - a < p.needSec + 3600L) }
        }
        val wins = cutWins(p.windows)
        val night = cutWins(p.night)
        val changed = wins != p.windows || night != p.night || listOfNotNull(p.window, p.best, p.secondWindow, p.split?.first, p.split?.second).any { hits(it) }
        if (!changed) return p
        val usable = Weather.ahead(wins, nowSec, p.needSec, Weather.fitSec(p.needSec, p.run.minutes))
        val window = if (wins.isNotEmpty()) usable.firstOrNull() ?: wins.maxByOrNull { it.end - it.start } else p.window?.takeIf { !hits(it) }
        val passed = if (wins.isNotEmpty()) nowSec != null && usable.isEmpty() else if (p.windows.isNotEmpty()) false else p.passed
        val best = p.best?.let { bw ->
            if (!hits(bw)) bw
            else subtractL(listOf(bw.start to bw.end), cut).maxByOrNull { it.second - it.first }
                ?.takeIf { it.second - it.first >= p.run.minutes * 60L }?.let { (a, e) -> bw.copy(start = a, end = e) }
        }
        val split = p.split?.takeIf { !hits(it.first) && !hits(it.second) }
        val secondW = p.secondWindow?.takeIf { !hits(it) }
        val sec = p.second
        // the double's window is gone: offer the indoor ride instead, as when it had none
        val bike = if (p.secondWindow != null && secondW == null && sec != null) runCatching { Weather.bikeSwapFor(sec) }.getOrNull() else p.bikeSwap
        val sm = p.summary.copy(
            pick = if (wins.isNotEmpty()) RwText.pickLine(wins, best, p.run, p.hours, passed, zone)
                else if (p.windows.isNotEmpty()) "No window fits around your busy times." else p.summary.pick,
            suggestion = when {
                window == null -> "Busy through the run windows: the treadmill fits any time."
                wins.isEmpty() -> p.summary.suggestion
                passed -> "Today's window has passed."
                window.narrow -> "Go at ${Weather.hhmm(window.start, zone)} sharp: the window is short."
                else -> "Run any time ${Weather.range(window, zone)}."
            },
        )
        return p.copy(window = window, passed = passed, windows = wins, best = best, split = split, secondWindow = secondW, bikeSwap = bike, night = night, summary = sm)
    }
}

/** Busy times on this phone (SharedPreferences "busy_times"); never sent anywhere. */
object BusyStore {
    private const val PREFS = "busy_times"
    private const val K_STATE = "state"
    private const val K_BEFORE = "before_min"
    private const val K_AFTER = "after_min"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): BusyTimes.State = runCatching { BusyTimes.decode(sp(ctx).getString(K_STATE, null)) }.getOrDefault(BusyTimes.State())

    fun save(ctx: Context, s: BusyTimes.State) {
        val pruned = BusyTimes.prune(s, LocalDate.now())
        sp(ctx).edit().putString(K_STATE, BusyTimes.encode(pruned)).apply()
    }

    fun buffers(ctx: Context): BusyTimes.Buffers =
        BusyTimes.Buffers(sp(ctx).getInt(K_BEFORE, BusyTimes.DEFAULT_BEFORE), sp(ctx).getInt(K_AFTER, BusyTimes.DEFAULT_AFTER))

    fun setBefore(ctx: Context, v: Int) = sp(ctx).edit().putInt(K_BEFORE, v.coerceIn(0, 60)).apply()
    fun setAfter(ctx: Context, v: Int) = sp(ctx).edit().putInt(K_AFTER, v.coerceIn(0, 60)).apply()

    /** The times you added and, when switched on, the events of the phone's calendar ([CalBusy]). */
    fun blocksOn(ctx: Context, d: LocalDate): List<BusyBlock> {
        val cal = CalBusy.blocksOn(ctx, d)
        val own = BusyTimes.blocksOn(load(ctx), d)
        return if (cal.isEmpty()) own else (own + cal).distinctBy { it.startMin to it.endMin }.sortedBy { it.startMin }
    }

    /** [p] trimmed around that day's busy times (unchanged when there are none, or anything goes wrong). */
    fun apply(ctx: Context, p: Weather.DayPlan, nowSec: Long?): Weather.DayPlan = runCatching {
        val bl = blocksOn(ctx, p.date)
        if (bl.isEmpty()) p else BusyTimes.trimPlan(p, bl, buffers(ctx), ZoneId.systemDefault(), nowSec)
    }.getOrDefault(p)

    /** "Thu 17 Dec". */
    fun dayLabel(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " " + d.dayOfMonth + " " +
        d.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())

    /**
     * After any change: the windows seen for today and tomorrow are re-stored (so your own busy time doesn't come back as a "window
     * changed" notice), then every widget redraws. Off the main thread.
     */
    fun changed(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            runCatching {
                if (RunWindows.hasLocation(app)) for (p in RunWindows.plans(app, LocalDate.now(), 2)) {
                    if (!p.noData) RwStore.putStr(app, "rw_wins_${p.date}", RwText.encode(RwText.spans(p.windows)))
                }
            }.onFailure { DebugLog.error("busy times: re-store windows", it) }
            runCatching { WidgetRenderer.renderAll(app) }.onFailure { DebugLog.error("busy times: widgets", it) }
        }.start()
    }
}
