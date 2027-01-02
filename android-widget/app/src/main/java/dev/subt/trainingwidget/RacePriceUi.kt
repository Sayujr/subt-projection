package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** A race's price as steps: green what it charged so far, amber and dashed what is already announced, a dot for today. */
internal class PriceChart(ctx: Context, private val l: List<RacePrice.Seen>, private val today: LocalDate, private val end: LocalDate, private val small: Boolean = false) : RepChart(ctx) {
    private val a = l.first().date; private val n = (end.toEpochDay() - a.toEpochDay()).coerceAtLeast(1)
    private val min = l.minOf { it.total }; private val max = l.maxOf { it.total }; private val lo = min - (max - min).coerceAtLeast(10.0) * .15; private val hi = max + (max - min).coerceAtLeast(10.0) * .2
    private val left get() = if (small) 4 * d else 38 * d
    private val now get() = l.last { !it.ahead }
    private fun x(t: LocalDate) = left + (t.toEpochDay() - a.toEpochDay()).coerceIn(0, n).toFloat() / n * (width - left - 6 * d)
    private fun y(v: Double) = ((if (small) 6 else 16) * d + (hi - v) / (hi - lo) * (height - (if (small) 12 else 40) * d)).toFloat()
    private fun at(px: Float): Int { val t = a.plusDays(((px - left) / (width - left - 6 * d) * n).roundToInt().toLong().coerceIn(0, n)); return l.indexOfLast { !it.date.isAfter(t) }.coerceAtLeast(0) }
    init { contentDescription = "Price: " + l.joinToString { "${RaceFind.usd(it.total)} from ${it.date.format(DAY)}" }
        Scrubber.attach(this, hold = small) { px, _ -> val i = at(px); val s = l[i]; val to = l.getOrNull(i + 1)?.date?.minusDays(1)
            Scrubber.Info(px.coerceIn(left, width - 6 * d), listOf(Scrubber.Dot(y(s.total), if (s.ahead) GymColors.WARN else GymColors.GOOD)),
                listOf(Scrubber.Line(RaceFind.usd(s.total)), Scrubber.Line((if (s.before) "some day before ${s.date.format(DAY)}" else "from ${s.date.format(DAY)}" + (to?.let { " to ${it.format(DAY)}" } ?: "")), if (s.ahead) GymColors.WARN else GymColors.GOOD))) } }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), ((if (small) 46 else 170) * d).roundToInt())
    override fun onDraw(c: Canvas) {
        if (!small) {
            val step = listOf(5, 10, 20, 50, 100).first { (hi - lo) / it <= 5 || it == 100 }; var v = (lo / step).toInt() * step + step
            while (v < hi) { c.drawLine(left, y(v.toDouble()), width.toFloat(), y(v.toDouble()), line(0xFF343A48.toInt(), 1f)); c.drawText("$$v", 0f, y(v.toDouble()) + 4 * d, txt()); v += step }
            val k = 4; for (i in 0 until k) { val t = a.plusDays(n * i / (k - 1)); c.drawText(t.format(MONTH), x(t), height - 4 * d, txt(a = if (i == 0) Paint.Align.LEFT else if (i == k - 1) Paint.Align.RIGHT else Paint.Align.CENTER)) }
        }
        fun draw(future: Boolean) {
            val p = Path(); var on = false
            l.forEachIndexed { i, s ->
                val from = if (future) maxOf(s.date, today) else s.date; val to = (l.getOrNull(i + 1)?.date ?: end).let { if (future) it else minOf(it, today) }
                if (!to.isBefore(from) && (future || !s.ahead)) { if (!on) { p.moveTo(x(from), y(s.total)); on = true } else p.lineTo(x(from), y(s.total)); p.lineTo(x(to), y(s.total)) }
            }
            c.drawPath(p, line(if (future) GymColors.WARN else GymColors.GOOD, 2.2f, dash = future))
        }
        if (l.any { it.ahead }) draw(true)
        draw(false)
        c.drawCircle(x(today), y(now.total), 6f * d, fill(0xFF232733.toInt())); c.drawCircle(x(today), y(now.total), 4.5f * d, fill(GymColors.GOOD))
        if (!small) { val r = x(today) > width * .7f; c.drawText("today ${RaceFind.usd(now.total)}", x(today), y(now.total) + 18 * d, txt(GymColors.TEXT, 12f, if (r) Paint.Align.RIGHT else if (x(today) < width * .2f) Paint.Align.LEFT else Paint.Align.CENTER)) }
    }
    private companion object { val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH); val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH) }
}

/** Race prices on screen: the history on a race's Cost card, and on Races the price watch and races near you about to cost more. */
object RacePriceUi {
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val open = HashSet<String>()
    private var nearBusy = false; private var nearTried = 0L

    /** Under the prices on the Cost card. */
    fun history(ui: GymUi, c: LinearLayout, f: RaceFind.Found, now: LocalDateTime = LocalDateTime.now()) {
        val l = RacePrice.steps(f, now); val past = l.filter { !it.ahead }
        if (past.isEmpty()) return
        if (l.size > 1) {
            ui.label(c, "Price since sign-up opened"); ui.addView(c, PriceChart(ui.a, l, now.toLocalDate(), f.date), top = 4)
            ui.text(c, "Green: charged so far. Amber: already announced.", 12.5f, GymColors.DIM, top = 4)
            if (past.size > 1) ui.row(c, "Went up since sign-up opened", RacePrice.change(past.first().total, past.last().total), sub = "${RaceFind.usd(past.first().total)} until ${past[1].date.minusDays(1).format(SHORT)}")
        }
        RacePrice.lastYear(f, now)?.let { y -> ui.row(c, "Same day last year", RaceFind.usd(y), sub = RacePrice.lastYearNext(f, now)?.let { "last year it went ${if (it.total > y) "up" else "down"} on ${it.from.format(SHORT)}" }) }
    }

    /** "Watch the price" for a race found on RunSignup or a race of yours with a sign-up page. */
    fun button(a: Activity, f: RaceFind.Found?, link: String?, redraw: () -> Unit): Triple<String, Boolean, () -> Unit>? {
        val on = PriceWatch.all(a).firstOrNull { w -> if (f != null) w.eventId == f.eventId else link != null && w.url == link }
        return when {
            on != null -> Triple("Watching the price ✓", false) { stop(a, on, redraw) }
            f != null -> Triple("Watch the price", false) { PriceWatch.add(a, RacePrice.of(f, System.currentTimeMillis())); GymUi(a).toast("On your price watch (Races page)"); redraw() }
            link != null -> Triple("Watch the price", false) { look(a, link, redraw) }
            else -> null
        }
    }

    private fun stop(a: Activity, w: RacePrice.Watch, redraw: () -> Unit) {
        AlertDialog.Builder(a).setTitle("Stop watching?").setMessage(w.name + if (w.listed) "" else "\nThe prices seen so far on its page go too.")
            .setPositiveButton("Stop") { _, _ -> PriceWatch.remove(a, w.key); redraw() }.setNegativeButton("Keep", null).show()
    }

    // ---------------------------------------------------------------- price watch

    fun watch(a: Activity, ui: GymUi, col: LinearLayout, redraw: () -> Unit, now: LocalDateTime = LocalDateTime.now()) {
        val l = RacePrice.sorted(PriceWatch.all(a).filter { it.date?.isBefore(now.toLocalDate()) != true }, now); val c = ui.card(col)
        ui.label(c, if (l.any { it.next(now) != null }) "Price watch · next rise first" else "Price watch", "Checked once a week and on the 1st of each month. RunSignup races show every step, past and announced, and you hear ${RaceNotify.PRICE_DAYS} days before a rise. " +
            "Other sign-up pages only show today's price: the app keeps each one it sees and tells you after a change, up or down. The list stays on this phone and in your backups.")
        if (l.isEmpty()) ui.text(c, "Nothing here yet. Add a sign-up page, or tap + Watch on a race below.", 13.5f, GymColors.DIM, top = 4)
        l.forEachIndexed { i, w -> Rep.rule(ui, c, if (i == 0) 6 else 8); entry(a, ui, c, w, i == 0, now, redraw) }
        ui.button(c, "+ Add a sign-up page") { paste(a, redraw) }
    }

    private fun entry(a: Activity, ui: GymUi, c: LinearLayout, w: RacePrice.Watch, first: Boolean, now: LocalDateTime, redraw: () -> Unit) {
        val p = w.now(now); val next = w.next(now); val was = w.was(now); val steps = RacePrice.steps(w, now)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }; c.addView(box)
        ui.row(box, w.name, p?.let { RaceFind.usd(it) } ?: if (w.listed && next != null) "not open" else if (w.listed) "closed" else "–", GymColors.TEXT)
        val right = when { next != null && p != null && next.total != p -> "${RaceFind.usd(next.total)} from ${next.from.format(SHORT)}" to if (next.total > p) GymColors.WARN else GymColors.GOOD
            next != null && p == null -> "opens ${next.from.format(SHORT)}" to GymColors.DIM
            was != null && p != null -> (if (p > was) "up" else "down") + " from ${RaceFind.usd(was)}" to if (p > was) GymColors.WARN else GymColors.GOOD
            else -> "no change seen" to GymColors.DIM }
        Rep.cols(ui, box, listOf((w.date?.format(DAY) ?: "no date") to GymColors.DIM, right.first to right.second), listOf(1f, 1.3f), rule = false)
        val wide = first || w.key in open
        if (wide && steps.size > 1 && steps.any { !it.ahead }) ui.addView(box, PriceChart(a, steps, now.toLocalDate(), w.date ?: now.toLocalDate().plusMonths(3), small = w.key !in open), top = 2)
        if (w.key in open) {
            ui.text(box, PriceWatch.checked(w) + if (w.listed) "" else " · \"${w.label.take(50)}\"", 12.5f, GymColors.DIM, top = 4)
            if (!w.listed) ui.text(box, steps.joinToString(" · ") { "${RaceFind.usd(it.total)} ${if (it.before) "before" else "from"} ${it.date.format(SHORT)}" }, 12.5f, GymColors.DIM, top = 2)
            ui.smallButtons(box, listOfNotNull(if (w.url.startsWith("http")) Triple("Page ↗", false) { RaceInfoUi.web(a, w.url) } else null, Triple("Check now", false) { check(a, w, redraw) }, Triple("Stop", false) { stop(a, w, redraw) }))
            if (!w.listed) ui.smallButtons(box, listOf(Triple("I know an earlier price", false) { earlier(a, w, redraw) }))
        }
        box.setOnClickListener { if (!open.remove(w.key)) open += w.key; redraw() }
    }

    private fun check(a: Activity, w: RacePrice.Watch, redraw: () -> Unit) {
        val ui = GymUi(a); ui.toast("Checking…"); val app = a.applicationContext
        Thread { val n = PriceWatch.read(app, w); a.runOnUiThread { if (!a.isFinishing) { if (n.readAt != n.triedAt) ui.toast("Couldn't read the page now"); redraw() } } }.start()
    }

    private fun field(a: Activity, hint: String, type: Int, text: String = "") = EditText(a).apply { this.hint = hint; inputType = type; setText(text); setSingleLine() }

    /** A price you saw before the app did, without its day. */
    private fun earlier(a: Activity, w: RacePrice.Watch, redraw: () -> Unit) {
        val f = field(a, "Price, like 89.50", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        AlertDialog.Builder(a).setTitle("An earlier price").setMessage("With fees, as the page showed it. It is kept as \"some day before\" the first price the app saw.").setView(f)
            .setPositiveButton("Add") { _, _ -> f.text.toString().toDoubleOrNull()?.takeIf { it in 5.0..2000.0 }?.let { v ->
                PriceWatch.change(a, w.key) { x -> x.copy(seen = RacePrice.put(x.seen.filter { !it.before }, RacePrice.Seen(x.seen.firstOrNull { !it.before }?.date ?: LocalDate.now(), v, before = true))) }; redraw() } ?: GymUi(a).toast("That isn't a price") }
            .setNegativeButton("Cancel", null).show()
    }

    /** The link you copied in the browser is already filled in. */
    private fun paste(a: Activity, redraw: () -> Unit) {
        val clip = runCatching { a.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text?.toString()?.trim() }.getOrNull()?.takeIf { it.startsWith("http") && !it.contains(' ') }.orEmpty()
        val f = field(a, "https://…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, clip)
        AlertDialog.Builder(a).setTitle("Sign-up page").setMessage(if (clip.isEmpty()) "Copy the address of the race's sign-up page in your browser, then come back here." else "Filled in from what you copied.").setView(f)
            .setPositiveButton("Look") { _, _ -> RaceAdd.url(f.text.toString())?.let { look(a, it, redraw) } ?: GymUi(a).toast("That isn't a web address") }.setNegativeButton("Cancel", null).show()
    }

    private fun look(a: Activity, url: String, redraw: () -> Unit) {
        val ui = GymUi(a); ui.toast("Reading the page…"); val today = LocalDate.now()
        Thread {
            val listed = runCatching { PriceWatch.listed(url, today) }.getOrDefault(emptyList()).filter { it.date.isAfter(today) }
            val page = if (listed.isNotEmpty()) null else runCatching { PricePage.parse(PriceWatch.page(url), today) }.onFailure { DebugLog.error("sign-up page", it) }.getOrNull()
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                fun done(w: RacePrice.Watch) { PriceWatch.add(a, w); open += w.key; ui.toast("Watching ${w.name}"); redraw() }
                if (listed.isNotEmpty()) pick(a, listed.map { f -> "${f.event} · ${f.now(LocalDateTime.now())?.total?.let { RaceFind.usd(it) } ?: "not open"}" }) { done(RacePrice.of(listed[it], System.currentTimeMillis())) }
                else if (page == null) ui.toast("Couldn't read that page")
                else if (page.items.isEmpty()) ui.toast("No price in the text of that page. Try the page where you pick your distance.")
                else pick(a, page.items.map { "${it.label.take(70)} · ${RaceFind.usd(it.price)}" }) { n ->
                    val i = page.items[n]; val ms = System.currentTimeMillis()
                    done(RacePrice.Watch("pg${(url + i.label).hashCode()}", PricePage.name(page, i), PricePage.date(i.label, today) ?: page.date, url, label = i.label, seen = listOf(RacePrice.Seen(today, i.price)), readAt = ms, triedAt = ms))
                }
            }
        }.start()
    }
    private fun pick(a: Activity, l: List<String>, got: (Int) -> Unit) = AlertDialog.Builder(a).setTitle("Which price is yours?").setItems(l.toTypedArray()) { _, i -> got(i) }.setNegativeButton("Cancel", null).show()

    // ---------------------------------------------------------------- near you

    fun near(a: Activity, ui: GymUi, col: LinearLayout, redraw: () -> Unit, now: LocalDateTime = LocalDateTime.now()) {
        val c = ui.card(col); val zip = PriceWatch.zip(a); val all = PriceWatch.near(a); val on = PriceWatch.all(a).map { it.eventId }.toSet()
        ui.label(c, "Nearby, price goes up", "Half marathons on RunSignup within ${PriceWatch.NEAR_MI} miles of the ZIP code you last searched, the next rise first. The drive is from your start point below.")
        val l = all.orEmpty().filter { it.eventId !in on && !it.date.isBefore(now.toLocalDate()) && (it.next(now)?.total ?: 0.0) > (it.now(now)?.total ?: 1e9) }.take(5)
        if (zip == null) ui.text(c, "Search once in Find a race with your ZIP code, and halves near you show here.", 13.5f, GymColors.DIM, top = 4)
        else if (l.isEmpty()) ui.text(c, if (nearBusy) "Looking…" else if (all == null) "Couldn't look now." else "None with a rise announced.", 13.5f, GymColors.DIM, top = 4)
        for (f in l) {
            val p = f.now(now)!!; val n = f.next(now)!!; Rep.rule(ui, c, 6)
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(4)); setOnClickListener { RaceInfoActivity.open(a, f) } }
            val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            ui.text(t, f.race, 15f); ui.text(t, listOfNotNull(f.date.format(DAY), drive(a, f)?.let { "${Fmt.dur((it.sec / 60.0).roundToInt())} · ${Fmt.dist(it.m)}" } ?: f.town).joinToString(" · "), 12.5f, GymColors.DIM, top = 1)
            ui.text(t, "${RaceFind.usd(p.total)} → ${RaceFind.usd(n.total)} from ${n.from.format(DAY)}", 12.5f, GymColors.WARN, top = 1)
            r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(ui.chip("+ Watch", false) { PriceWatch.add(a, RacePrice.of(f, System.currentTimeMillis())); redraw() }.apply { setTextColor(GymColors.LINK) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(8) })
            c.addView(r)
        }
        ui.text(c, "More races ›", 14f, GymColors.LINK, top = 10).setOnClickListener { RaceFindActivity.open(a) }
        if (zip != null) load(a, l, redraw)
    }

    private val drives = java.util.concurrent.ConcurrentHashMap<String, RaceInfo.Drive>()
    private val driveTried: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private fun key(a: Context, f: RaceFind.Found) = RaceInfo.start(a)?.let { "${it.at.lat},${it.at.lon}>${f.eventId}" }
    private fun drive(a: Context, f: RaceFind.Found) = key(a, f)?.let { drives[it] }

    private fun load(a: Activity, l: List<RaceFind.Found>, redraw: () -> Unit) {
        val app = a.applicationContext; val due = PriceWatch.nearDue(app) && System.currentTimeMillis() - nearTried > 3600_000L; val st = RaceInfo.start(app)
        val want = if (st == null) emptyList() else l.filter { f -> key(app, f)!! !in driveTried }
        if (nearBusy || Net.offline || (!due && want.isEmpty())) return
        nearBusy = true
        Thread {
            if (due) { nearTried = System.currentTimeMillis(); runCatching { PriceWatch.readNear(app) }.onFailure { DebugLog.error("races near you", it) } }
            else for (f in want) { val k = key(app, f) ?: continue; driveTried += k; runCatching { RaceNet.place(app, f.where)?.let { p -> RaceNet.drive(app, st!!.at, p.first)?.let { drives[k] = it } } } }
            nearBusy = false
            a.runOnUiThread { if (!a.isFinishing) redraw() }
        }.start()
    }
}
