package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Race prices over time. RunSignup gives every step of a race, past and announced, so its history needs no keeping. Any other sign-up page
 * only says what it charges today: the app reads it once a week and on the 1st of the month, and keeps each price it saw. Pure.
 */
object RacePrice {
    /** A price on a day. [before]: it was charged some time before that day; the day itself isn't known. [ahead]: announced, not charged yet. */
    class Seen(val date: LocalDate, val total: Double, val before: Boolean = false, val ahead: Boolean = false)

    /** A race whose price you follow. With [eventId] it is on RunSignup; else [label] is the line on the page [url] its price stands by. */
    class Watch(val key: String, val name: String, val date: LocalDate?, val url: String, val raceId: Long = 0, val eventId: Long = 0, val label: String = "",
                val seen: List<Seen> = emptyList(), val found: RaceFind.Found? = null, /** Last good read, and last try (ms). */ val readAt: Long = 0, val triedAt: Long = 0) {
        val listed get() = eventId != 0L
        fun copy(name: String = this.name, seen: List<Seen> = this.seen, found: RaceFind.Found? = this.found, readAt: Long = this.readAt, triedAt: Long = this.triedAt) =
            Watch(key, name, date, url, raceId, eventId, label, seen, found, readAt, triedAt)
        fun now(t: LocalDateTime): Double? = if (listed) found?.now(t)?.total else seen.lastOrNull()?.total
        fun next(t: LocalDateTime): RaceFind.Period? = found?.takeIf { listed }?.next(t)
        /** The price before this one. */
        fun was(t: LocalDateTime): Double? = steps(this, t).filter { !it.ahead }.let { l -> l.lastOrNull()?.let { n -> l.lastOrNull { it.total != n.total }?.total } }
    }

    // ---------------------------------------------------------------- when to look

    private const val WEEK = 7 * 24 * 3600_000L
    /** How old a read may be: a week, and never from before the 1st of this month (many races change their price on the 1st). */
    fun maxAge(now: LocalDateTime): Long = minOf(WEEK, ChronoUnit.MILLIS.between(now.toLocalDate().withDayOfMonth(1).atStartOfDay(), now).coerceAtLeast(60_000L))
    /** A page that couldn't be read is tried again the next day. */
    fun due(readAt: Long, triedAt: Long, now: LocalDateTime, ms: Long): Boolean = ms - readAt >= maxAge(now) && ms - triedAt >= 20 * 3600_000L

    // ---------------------------------------------------------------- history

    fun steps(f: RaceFind.Found, now: LocalDateTime): List<Seen> = merge(f.periods.sortedBy { it.from }.map { Seen(it.from.toLocalDate(), it.total, ahead = it.from.isAfter(now)) })
    fun steps(w: Watch, now: LocalDateTime): List<Seen> = if (w.listed) w.found?.let { steps(it, now) }.orEmpty() else merge(w.seen)
    /** The same price twice in a row is one step. */
    private fun merge(l: List<Seen>) = l.filterIndexed { i, s -> i == 0 || l[i - 1].total != s.total }

    /** [l] with a price read on [date]: kept only when it differs from the last one. */
    fun put(l: List<Seen>, s: Seen): List<Seen> {
        val all = (l + s).sortedWith(compareBy<Seen> { it.date }.thenBy { if (it.before) 0 else 1 })
        return merge(all)
    }

    /** What last year's race charged on this day of the year. */
    fun lastYear(f: RaceFind.Found, now: LocalDateTime): Double? = now.minusYears(1).let { t -> f.lastYear.filter { !it.from.isAfter(t) && !it.to.isBefore(t) }.minByOrNull { it.total }?.total }
    /** The next step last year, seen from this day of the year. */
    fun lastYearNext(f: RaceFind.Found, now: LocalDateTime): RaceFind.Period? = lastYear(f, now)?.let { p -> f.lastYear.filter { it.from.isAfter(now.minusYears(1)) && it.total != p }.minByOrNull { it.from } }

    fun change(from: Double, to: Double) = (if (to >= from) "+" else "−") + RaceFind.usd(Math.abs(to - from))

    /** The list as shown: the next rise first, then the rest by race date. */
    fun sorted(l: List<Watch>, now: LocalDateTime): List<Watch> = l.sortedWith(compareBy({ it.next(now)?.from ?: LocalDateTime.MAX }, { it.date ?: LocalDate.MAX }, { it.name }))

    /** Races near you that will cost more later, the next rise first. */
    fun rising(l: List<RaceFind.Found>, now: LocalDateTime): List<RaceFind.Found> = l.filter { f -> !RaceFind.side(f) && f.date.isAfter(now.toLocalDate()) && (f.next(now)?.total ?: 0.0) > (f.now(now)?.total ?: Double.MAX_VALUE) }
        .groupBy { it.raceId to it.metres.toInt() }.values.map { g -> g.first() }.sortedWith(compareBy({ it.next(now)!!.from }, { it.date }))

    // ---------------------------------------------------------------- notices

    /** One line about [new] when something is worth telling, or null. [old]: as it was before this read. */
    fun tell(old: Watch, new: Watch, now: LocalDateTime): Pair<String, String>? {
        val was = if (old.listed) old.found?.now(now)?.total else old.now(now); val p = new.now(now)
        if (was != null && p != null && Math.abs(was - p) > 0.005)
            return "${new.name.take(40)}: price ${if (p > was) "went up" else "went down"}" to "${RaceFind.usd(p)} now, ${RaceFind.usd(was)} before, fees included."
        val n = new.next(now) ?: return null
        if (p == null || n.total == p || ChronoUnit.DAYS.between(now.toLocalDate(), n.from.toLocalDate()) !in 0..RaceNotify.PRICE_DAYS) return null
        return "${new.name.take(40)}: price goes ${if (n.total > p) "up" else "down"} ${n.from.format(RaceInfo.DAY)}" to RaceNotify.priceText(p, n)
    }

    // ---------------------------------------------------------------- keeping

    fun toJson(l: List<Watch>): String = JSONArray(l.map { w -> JSONObject().put("k", w.key).put("n", w.name).putOpt("d", w.date?.toString()).put("u", w.url).put("r", w.raceId).put("e", w.eventId).put("l", w.label)
        .put("s", JSONArray(w.seen.map { JSONArray().put(it.date.toString()).put(it.total).put(it.before) })).putOpt("f", w.found?.toJson()).put("a", w.readAt).put("t", w.triedAt) }).toString()
    fun fromJson(t: String?): List<Watch> = runCatching {
        val a = JSONArray(t ?: return emptyList())
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            val s = o.getJSONArray("s")
            Watch(o.getString("k"), o.getString("n"), o.optString("d").takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }, o.getString("u"), o.getLong("r"), o.getLong("e"), o.optString("l"),
                (0 until s.length()).map { s.getJSONArray(it) }.map { Seen(LocalDate.parse(it.getString(0)), it.getDouble(1), it.optBoolean(2)) }, RaceFind.Found.fromJson(o.optString("f").takeIf { it.isNotEmpty() }), o.optLong("a"), o.optLong("t"))
        }
    }.getOrDefault(emptyList())

    fun of(f: RaceFind.Found, ms: Long) = Watch("rs${f.eventId}", f.race.trim().take(60), f.date, f.url, f.raceId, f.eventId, found = f, readAt = ms, triedAt = ms)
}

/** Prices on any sign-up page: every "$…" with the words it stands by. You pick the right one once; later reads look for the same words. Pure. */
object PricePage {
    class Item(val label: String, val price: Double)
    class Page(val title: String, val items: List<Item>, val date: LocalDate?)

    private val PRICE = Regex("""\$\s?(\d{1,3}(?:,\d{3})+|\d{1,4})(\.\d{2})?(?!\d)""")
    private val SKIP = Regex("""^(total|processing fee|service fee|sign-?up fee|your donation|available credit:?|price includes( fees)?|donation|\+|-+>?)$""", RegexOption.IGNORE_CASE)
    private val LETTERS = Regex("""[A-Za-z]{2,}|\d+\s?[kK]\b""")

    /** What a reader sees, line by line. */
    fun lines(html: String): List<String> {
        val b = StringBuilder(); var i = 0
        while (i < html.length) {
            val lt = html.indexOf('<', i); if (lt < 0) { b.append(html, i, html.length); break }
            b.append(html, i, lt)
            val cut = listOf("script", "style", "noscript").firstOrNull { html.startsWith("<$it", lt, true) }
            val end = if (cut != null) html.indexOf("</$cut", lt, true).let { if (it < 0) html.length else html.indexOf('>', it) } else if (html.startsWith("<!--", lt)) html.indexOf("-->", lt).let { if (it < 0) -1 else it + 2 } else html.indexOf('>', lt)
            b.append('\n'); i = if (end < 0) html.length else end + 1
        }
        val raw = unescape(b.toString()).split('\n').map { it.replace(Regex("[\\s\u00a0\u200b]+"), " ").trim() }.filter { it.isNotEmpty() }
        // a "$" in an element of its own belongs to the number after it
        val out = ArrayList<String>(); var k = 0
        while (k < raw.size) { if (raw[k] == "$" && raw.getOrNull(k + 1)?.firstOrNull()?.isDigit() == true) { out += "$" + raw[k + 1]; k += 2 } else out += raw[k++] }
        return out
    }

    private fun unescape(t: String) = t.replace("&nbsp;", " ").replace("&#36;", "$").replace("&dollar;", "$").replace("&#39;", "'").replace("&rsquo;", "’").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    fun items(l: List<String>): List<Item> {
        val out = LinkedHashMap<String, Item>()
        for ((i, t) in l.withIndex()) {
            val m = PRICE.find(t) ?: continue
            val v = (m.groupValues[1].replace(",", "") + m.groupValues[2]).toDoubleOrNull()?.takeIf { it in 5.0..2000.0 } ?: continue
            val own = t.replace(PRICE, " ").replace(Regex("\\s+"), " ").trim(' ', ':', '-', '·', '|')
            val label = if (LETTERS.containsMatchIn(own)) own else l.getOrNull(i - 1)?.takeIf { !PRICE.containsMatchIn(it) && LETTERS.containsMatchIn(it) } ?: continue
            if (SKIP.matches(label) || label.length > 120) continue
            out.getOrPut(norm(label)) { Item(label, v) }
        }
        return out.values.toList()
    }

    private fun norm(t: String) = t.lowercase().replace(Regex("[^a-z0-9.]+"), " ").trim()
    /** The price that stands by [label] now; null when those words are no longer there. */
    fun find(l: List<Item>, label: String): Double? = l.firstOrNull { norm(it.label) == norm(label) }?.price

    private val DATE = Regex("""\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.? (\d{1,2})(?:st|nd|rd|th)?,? (20\d\d)\b""", RegexOption.IGNORE_CASE)
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    /** The first day after [today] named in [t] ("Nov 20, 2027"). */
    fun date(t: String, today: LocalDate): LocalDate? = DATE.findAll(t).mapNotNull { m -> runCatching { LocalDate.of(m.groupValues[3].toInt(), MONTHS.indexOf(m.groupValues[1].lowercase().take(3)) + 1, m.groupValues[2].toInt()) }.getOrNull() }.firstOrNull { it.isAfter(today) }

    fun parse(html: String, today: LocalDate): Page {
        val l = lines(html); val a = html.indexOf("<title", 0, true); val b = if (a < 0) -1 else html.indexOf('>', a); val c = if (b < 0) -1 else html.indexOf("</title", b, true)
        val title = (if (c < 0) "" else unescape(html.substring(b + 1, c))).replace(Regex("\\s+"), " ").trim().replace(Regex("""\s*[-|–·]\s*(register|registration|sign ?up|home)\s*$|\s+registration$""", RegexOption.IGNORE_CASE), "")
        return Page(title, items(l), l.firstNotNullOfOrNull { date(it, today) })
    }

    /** A name for the list: the words by the price when they say which race it is, else the page's title with them. */
    fun name(p: Page, i: Item): String {
        val own = i.label.replace(Regex("""\s*\([^)]*\)\s*$"""), "").trim()
        return (if (p.title.isBlank() || own.length >= 20) own else "${p.title.take(40)} · $own").take(60)
    }

    /** State, and the race's own word in a RunSignup address; null for any other page. */
    fun runSignup(url: String): Pair<String, String>? = Regex("""^https?://(?:www\.)?runsignup\.com/Race/(?:[A-Za-z]+/)?([A-Z]{2})/[^/]+/([^/?#]+)""", RegexOption.IGNORE_CASE).find(url)?.let { it.groupValues[1].uppercase() to it.groupValues[2] }
    /** "SampleCityHalf" as words to search for. */
    fun words(slug: String) = slug.replace(Regex("([a-z])([A-Z0-9])"), "$1 $2").replace(Regex("[-_]+"), " ").trim()
}

/** Reads and keeps the watched prices; the list is on this phone and in your own backups only. */
object PriceWatch {
    const val ID = 199
    const val NEAR_MI = 65
    private val LOCK = Any()
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("race_prices", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<RacePrice.Watch> = RacePrice.fromJson(sp(ctx).getString("watch", null))
    private fun save(ctx: Context, l: List<RacePrice.Watch>) = sp(ctx).edit().putString("watch", RacePrice.toJson(l)).apply()
    fun add(ctx: Context, w: RacePrice.Watch) = synchronized(LOCK) { save(ctx, all(ctx).filter { it.key != w.key } + w) }
    fun remove(ctx: Context, key: String): RacePrice.Watch? = synchronized(LOCK) { val l = all(ctx); save(ctx, l.filter { it.key != key }); l.firstOrNull { it.key == key } }
    fun change(ctx: Context, key: String, f: (RacePrice.Watch) -> RacePrice.Watch) = synchronized(LOCK) { save(ctx, all(ctx).map { if (it.key == key) f(it) else it }) }

    /** A sign-up page as a browser would get it: cookies and up to 8 redirects, https only. */
    fun page(url: String): String {
        val jar = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER); var at = url.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        repeat(9) {
            val u = URL(at); if (u.protocol != "https") throw java.io.IOException("Not a secure address")
            val c = Net.open(u)
            try {
                c.instanceFollowRedirects = false; c.connectTimeout = 12_000; c.readTimeout = 25_000
                c.setRequestProperty("User-Agent", "TrainingToday-Android/1.0"); c.setRequestProperty("Accept", "text/html,*/*")
                jar.get(u.toURI(), emptyMap())["Cookie"]?.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Cookie", it.joinToString("; ")) }
                val code = c.responseCode
                runCatching { jar.put(u.toURI(), c.headerFields.filterKeys { it != null }) }
                if (code in 300..399) { at = URI(at).resolve(c.getHeaderField("Location") ?: throw java.io.IOException("HTTP $code")).toString(); return@repeat }
                if (code !in 200..299) throw java.io.IOException("HTTP $code")
                return c.inputStream.use { s -> val o = java.io.ByteArrayOutputStream(); val b = ByteArray(16_384); while (o.size() < 6_000_000) { val n = s.read(b); if (n < 0) break; o.write(b, 0, n) }; o.toString("UTF-8") }
            } finally { c.disconnect() }
        }
        throw java.io.IOException("Too many redirects")
    }

    /** The races behind a RunSignup link; empty when it isn't one or can't be found. */
    fun listed(url: String, today: LocalDate): List<RaceFind.Found> = PricePage.runSignup(url)?.let { (st, slug) -> RaceFind.bySlug(RaceNet.get(RaceFind.nameUrl(PricePage.words(slug), st, today)), slug) }.orEmpty()

    /** Reads one price again; blocking. What changed is kept either way. */
    fun read(ctx: Context, w: RacePrice.Watch): RacePrice.Watch {
        val ms = System.currentTimeMillis(); val today = LocalDate.now()
        val n = runCatching {
            if (w.listed) (RaceFind.parseAll(RaceNet.get(RaceFind.allUrl(w.raceId)), w.eventId) ?: throw java.io.IOException("not listed any more")).let { f -> w.copy(found = f, readAt = ms, triedAt = ms) }
            else (PricePage.find(PricePage.parse(page(w.url), today).items, w.label) ?: throw java.io.IOException("price not found on the page")).let { v -> w.copy(seen = RacePrice.put(w.seen, RacePrice.Seen(today, v)), readAt = ms, triedAt = ms) }
        }.onFailure { DebugLog.error("race price watch", it) }.getOrElse { w.copy(triedAt = ms) }
        change(ctx, w.key) { it.copy(seen = if (n.readAt == ms && !w.listed) RacePrice.put(it.seen, RacePrice.Seen(today, n.seen.last().total)) else it.seen, found = n.found, readAt = n.readAt, triedAt = ms) }
        return n
    }

    /** In the background, with the hourly refresh: reads what is due and tells you once about each change. */
    fun run(ctx: Context) {
        val now = LocalDateTime.now(); val lines = ArrayList<Pair<String, String>>()
        val cal = Prefs.snapshot(ctx)?.races.orEmpty().mapNotNull { RaceAdd.listing(it.notes)?.second }.toSet()
        for (w in all(ctx)) {
            if (w.date?.isBefore(now.toLocalDate()) == true) continue
            val n = if (RacePrice.due(w.readAt, w.triedAt, now, System.currentTimeMillis())) read(ctx, w) else w
            val t = RacePrice.tell(w, n, now) ?: continue
            if (w.listed && w.eventId in cal) continue   // [RaceNotify] tells you about a race on your calendar
            if (PlannerStore.tellX(ctx, "watch ${w.key} ${t.first.substringAfterLast(": ")} ${n.now(now)}")) lines += t
        }
        if (lines.isEmpty()) return
        if (lines.size == 1) Notifier.post(ctx, NotifyChannels.REPORTS, ID, lines[0].first, lines[0].second, RaceNotify.TAB)
        else Notifier.post(ctx, NotifyChannels.REPORTS, ID, "${lines.size} race prices changed or about to", lines.joinToString("\n") { "${it.first}. ${it.second}" }, RaceNotify.TAB)
    }

    // ---------------------------------------------------------------- near you

    fun zip(ctx: Context) = PlannerStore.text(ctx, "findZip")?.takeIf { RaceFind.zipOk(it) }
    /** Halves near your ZIP code, as last read. Null before the first read for this ZIP. */
    fun near(ctx: Context): List<RaceFind.Found>? = sp(ctx).getString("near", null)?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("z") == zip(ctx) }
        ?.getJSONArray("l")?.let { a -> (0 until a.length()).mapNotNull { RaceFind.Found.fromJson(a.getString(it)) } }
    fun nearDue(ctx: Context, now: LocalDateTime = LocalDateTime.now()): Boolean = zip(ctx) != null && (near(ctx) == null ||
        System.currentTimeMillis() - JSONObject(sp(ctx).getString("near", "{}")!!).optLong("t") >= RacePrice.maxAge(now))
    /** Blocking; only the ZIP code, distance and dates are sent. */
    fun readNear(ctx: Context) {
        val z = zip(ctx) ?: return; val today = LocalDate.now()
        val l = RacePrice.rising(RaceNet.search(z, NEAR_MI, RaceFind.DISTS[2], today, today.plusYears(1)), LocalDateTime.now())
        keepNear(ctx, z, l)
    }
    internal fun keepNear(ctx: Context, z: String, l: List<RaceFind.Found>) = sp(ctx).edit().putString("near", JSONObject().put("z", z).put("t", System.currentTimeMillis()).put("l", JSONArray(l.take(30).map { it.toJson() })).toString()).apply()

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    /** "Checked 2 Jan", or that it couldn't be read since. */
    fun checked(w: RacePrice.Watch): String {
        fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().format(DAY)
        return if (w.readAt == 0L) "Not read yet" else if (w.triedAt > w.readAt) "Not checked since ${day(w.readAt)}: the page couldn't be read" else "Checked ${day(w.readAt)}"
    }
}
