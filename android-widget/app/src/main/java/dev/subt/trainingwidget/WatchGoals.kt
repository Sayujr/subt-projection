package dev.subt.trainingwidget

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * This week's Goals rings on the Garmin watch (the glance and app in `garmin-goals/`). The numbers go over Bluetooth through the Garmin Connect
 * app on this phone, only when they changed; nothing goes to a server. The watch keeps the last ones and says how old they are.
 */
object WatchGoals {
    /** The id in garmin-goals/manifest.xml. */
    const val APP_ID = "890e7f34633f4459977c1ffa8e628fe7"
    /** The watch face, garmin-face/manifest.xml. */
    const val FACE_ID = "43a5e93780244983a1d36e93c16dbe83"
    const val GARMIN = "com.garmin.android.apps.connectmobile"

    // ---------------------------------------------------------------- pure

    /** Only what the watch's fonts can draw. */
    fun plain(s: String): String = s.replace("↑ ", "+").replace("↑", "+").replace("↓ ", "-").replace("↓", "-").replace("−", "-").replace("–", "-").replace("≤", "max ").replace("≥", "min ")
        .filter { it.code < 0x250 }.replace(Regex(" {2,}"), " ").trim()

    private fun mil(v: Double) = (v.coerceIn(0.0, 1.0) * 1000).roundToInt()

    fun ring(r: Goals.Ring, word: Boolean): HashMap<String, Any> {
        val m = hashMapOf<String, Any>("l" to plain(r.label), "v" to plain(if (r.dots != null && r.tag.isNotBlank()) "${r.tag}, ${r.text}" else r.text),
            // an almost closed ring must not round up to a closed one
            "f" to if (r.na) 0 else mil(r.frac).let { if (it >= 1000 && r.frac < 1 - 1e-9) 999 else it }, "a" to (r.a and 0xFFFFFF), "b" to (r.b and 0xFFFFFF))
        if (word && r.word.isNotBlank()) m["w"] = plain(r.word)
        if (r.over > 0) m["o"] = mil(r.over) else m["o"] = 0
        if (r.planned && !r.na) m["p"] = 1
        if (r.lapRed) m["x"] = 1
        r.mark?.let { m["m"] = mil(it) }
        r.dots?.let { m["d"] = mil(it) }
        return m
    }

    /** "g": the rings of this week, "t": today's, "s": the rings inside each, "m": the day's messages for [d], the day they belong to; [at] in seconds. */
    fun payload(c: Goals.Calc, today: LocalDate, at: Long, messages: List<WatchDay.Msg> = emptyList(), word: (Goals.G) -> Boolean): HashMap<String, Any> {
        // the Move ring is the phone's only: the watch shows the hours itself
        val order = c.i.order.filter { it != Goals.G.MOVE }.ifEmpty { Goals.MAIN - Goals.G.MOVE }; val w = Goals.View.WEEK
        fun rings(v: Goals.View, t: String): HashMap<String, Any> { val big = order.map { c.ring(it, v, today) }; val (n, of) = Goals.closedCount(big)
            return hashMapOf("at" to at.toInt(), "t" to t, "n" to n, "of" to of, "r" to ArrayList(big.mapIndexed { k, r -> ring(r, word(order[k])) })) }
        return hashMapOf("g" to rings(w, "This week"), "t" to rings(Goals.View.DAY, "Today"), "d" to yyyymmdd(today), "m" to wire(messages),
            "s" to ArrayList(order.map { g -> ArrayList(c.sub(g, w, today).take(5).map { ring(it, false) }) }))
    }
    fun yyyymmdd(d: LocalDate) = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth
    private fun wire(l: List<WatchDay.Msg>) = ArrayList(l.map { ArrayList<Any>(listOfNotNull(it.from, it.to, it.rank, plain(it.text), it.color, it.topic, it.glance)) })

    /** What the watch face needs for today: six rings (Load, Steps, SubT, Sleep, Food, Weight), the messages, and the hours that count or aren't judged. */
    fun face(c: Goals.Calc, today: LocalDate, messages: List<WatchDay.Msg>): HashMap<String, Any> {
        val order = Goals.MAIN - Goals.G.MOVE; val m = c.i.moves[today]
        return hashMapOf("d" to yyyymmdd(today), "s" to order.indexOf(Goals.G.STEPS), "g" to c.stepLine(today),
            "r" to ArrayList(order.map { g -> c.ring(g, Goals.View.DAY, today).let { r -> ArrayList<Any>(listOfNotNull(ring(r, false)["f"]!!, r.a and 0xFFFFFF, r.b and 0xFFFFFF, r.dots?.let { mil(it) })) } }),
            "w" to (m?.start ?: 6), "x" to ArrayList(m?.extra.orEmpty().sorted()), "n" to ArrayList(m?.free.orEmpty().sorted()), "q" to (if (m?.quiet == true) 1 else 0), "m" to wire(messages))
    }

    /** The same numbers make the same key, whenever they were sent. */
    fun key(p: Map<String, Any>): String = flat(p).hashCode().toString()
    private fun flat(o: Any?): String = when (o) {
        is Map<*, *> -> o.entries.filter { it.key != "at" }.sortedBy { it.key.toString() }.joinToString("") { "${it.key}=${flat(it.value)};" }
        is List<*> -> o.joinToString(",", "[", "]") { flat(it) }
        else -> o.toString()
    }

    // ---------------------------------------------------------------- sending

    /** Minutes to wait after the [n]th failed try in a row (0 = the first): 15, 30, 60 … 360. */
    fun retryMin(n: Int): Long = (15L shl n.coerceIn(0, 5)).coerceAtMost(360L)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("goals", Context.MODE_PRIVATE)
    fun garminHere(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(GARMIN, 0); true }.getOrDefault(false)
    fun on(ctx: Context) = sp(ctx).getBoolean("watch_on", true)
    fun setOn(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("watch_on", on).apply { for (t in listOf("watch", "face")) remove("${t}_key").remove("${t}_retry").remove("${t}_fails") }.apply()
    fun line(ctx: Context): String = when { !garminHere(ctx) -> "Needs the Garmin Connect app on this phone"; else -> sp(ctx).getString("watch_line", null)?.let { w -> w + (sp(ctx).getString("face_line", null)?.let { "\nWatch face: " + it.replaceFirstChar { c -> c.lowercase() } } ?: "") } ?: "Sent through Garmin Connect when the numbers change" }

    /** After a refresh: works the rings out and sends them. Blocking, at most about half a minute; does nothing without Garmin Connect. */
    fun sendIfChanged(ctx: Context, calc: Goals.Calc? = null) {
        if (Net.offline || !on(ctx) || !garminHere(ctx)) return
        val today = LocalDate.now(); val v = Goals.View.WEEK
        val c = calc ?: Goals.Calc(GoalsData.inputs(ctx, GoalsStore.order(ctx, GoalsData.travelling(ctx), v)))
        val msgs = runCatching { WatchDay.of(ctx, today) }.onFailure { DebugLog.error("watch messages not made", it) }.getOrDefault(emptyList())
        one(ctx, "watch", APP_ID, payload(c, today, System.currentTimeMillis() / 1000, msgs) { GoalsStore.word(ctx, it) }, today)
        one(ctx, "face", FACE_ID, face(c, today, msgs), today)
    }

    /** One of the two on the watch ([t]: "watch" the Goals app, "face" the watch face), each with its own last numbers and waiting time. */
    private fun one(ctx: Context, t: String, id: String, p: Map<String, Any>, today: LocalDate) {
        // once a day even when nothing changed, so the watch doesn't call them old
        val k = "$today " + key(p)
        if (sp(ctx).getString("${t}_key", null) == k) return
        // the watch refused (not installed, out of reach): wait longer each time, up to 6 hours; the switch in Goals starts afresh
        val ms = System.currentTimeMillis()
        if (ms < sp(ctx).getLong("${t}_retry", 0L)) return
        val now = java.time.LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }
        val e = sp(ctx).edit()
        when (val r = send(ctx, id, p)) {
            null -> e.putString("${t}_key", k).remove("${t}_retry").remove("${t}_fails").putString("${t}_line", "Sent $now")
            else -> {
                val n = sp(ctx).getInt("${t}_fails", 0)
                e.putInt("${t}_fails", n + 1).putLong("${t}_retry", ms + retryMin(n) * 60_000L).putString("${t}_line", "$r · $now · next try in ${Fmt.dur(retryMin(n).toInt())}")
                DebugLog.decision(ctx, "$t goals: $r")
            }
        }
        e.apply()
    }

    /** Null when the watch took it, else why not. */
    @Synchronized private fun send(ctx: Context, id: String, p: Map<String, Any>): String? {
        val app = ctx.applicationContext; val done = CountDownLatch(1)
        var out: String? = "No answer from Garmin Connect"
        fun end(s: String?) { out = s; done.countDown() }
        var iq: ConnectIQ? = null
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val q = ConnectIQ.getInstance(app, ConnectIQ.IQConnectType.WIRELESS); iq = q
                q.initialize(app, false, object : ConnectIQ.ConnectIQListener {
                    override fun onSdkReady() {
                        runCatching {
                            val w = q.connectedDevices.orEmpty()
                            if (w.isEmpty()) return@runCatching end("Watch not connected")
                            var left = w.size; var ok = false; var bad = ""
                            for (d in w) q.sendMessage(d, IQApp(id), p, object : ConnectIQ.IQSendMessageListener {
                                override fun onMessageStatus(device: IQDevice?, a: IQApp?, s: ConnectIQ.IQMessageStatus?) {
                                    if (s == ConnectIQ.IQMessageStatus.SUCCESS) ok = true else bad = s?.name ?: "?"
                                    if (--left == 0) end(if (ok) null else "The watch didn't take it ($bad)")
                                }
                            })
                        }.onFailure { end("Couldn't send: ${it.javaClass.simpleName}") }
                    }
                    override fun onInitializeError(e: ConnectIQ.IQSdkErrorStatus?) = end(if (e == ConnectIQ.IQSdkErrorStatus.GCM_UPGRADE_NEEDED) "Update Garmin Connect" else "Garmin Connect isn't ready")
                    override fun onSdkShutDown() {}
                })
            }.onFailure { end("Couldn't reach Garmin Connect: ${it.javaClass.simpleName}") }
        }
        done.await(25, TimeUnit.SECONDS)
        Handler(Looper.getMainLooper()).post { runCatching { iq?.shutdown(app) } }
        return out
    }
}
