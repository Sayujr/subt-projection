package dev.subt.trainingwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.ZoneId

/**
 * A move day switches the whole app to the next town when you leave: the header, the weather, run times and routes follow where you are
 * ([TravelStore.town]). The time is the note's departure, else its arrival, else 12:00, on the clock where you leave from. "See Town B
 * now" and "Still in Town A?" correct it for the day. An alarm moves the forecasts and widgets when the app is closed.
 */
object TownSwitch {
    private const val REQ = 0x5457

    /** Minutes after midnight of [day] in [zone] at [nowMs]; under 0 or over 1439 when it's another day there. */
    fun minuteAt(nowMs: Long, day: LocalDate, zone: ZoneId): Int =
        Math.floorDiv(nowMs - day.atStartOfDay(zone).toInstant().toEpochMilli(), 60_000L).toInt()

    /** The panel's line and its link: ("Leaving at 12:00 for Town B", "See Town B now ›"), or after it ("You left Town A at 12:00", "Still in Town A? ›"). */
    fun words(t: Travel.Town, staying: Boolean): Pair<String, String?>? {
        val leg = t.leg ?: return null
        val to = Travel.splitCity(leg.to.city).first
        val from = MoveSplit.nameOf(leg.from)
        val at = RGeo.hhmm(leg.at)
        // only an arrival time in the note: the switch is when you get there
        val byArrival = leg.to.depart == null && leg.to.arrive != null
        val home = leg.from == null
        return when {
            t.left -> (if (byArrival) "You reached $to at $at" else if (home) "You left home at $at" else "You left $from at $at") to
                (if (!t.last) null else if (home) "Still at home? ›" else "Still in $from? ›")
            staying -> (if (home) "Still at home, on your way to $to later" else "Still in $from, on your way to $to later") to "See $to now ›"
            else -> (if (byArrival) "Arriving in $to at $at" else "Leaving at $at for $to") to (if (t.last) "See $to now ›" else null)
        }
    }

    /** When the app next switches town today (epoch ms), or null. */
    fun next(ctx: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        val t = TravelStore.trip(ctx) ?: return null
        val home = TravelStore.homeZone(ctx)
        val today = LocalDate.now()
        return (0L..1L).flatMap { i ->
            val d = today.plusDays(i)
            val legs = t.legsOn(d)
            if (legs.isEmpty() || !TravelStore.isTravelDay(ctx, d)) return@flatMap emptyList<Long>()
            val z = MoveSplit.zoneOf(legs.last().from, home)
            legs.filter { it.at < Travel.STAY }.map { Weather.atMinutes(d, it.at, z) * 1000 }
        }.filter { it > nowMs }.minOrNull()
    }

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, TownSwitchReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** One alarm at the next switch (it may come a few minutes late while the phone sleeps; an open screen switches on time). */
    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val at = next(ctx)
        if (at == null) runCatching { am.cancel(pi(ctx)) }
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 5_000L, pi(ctx))
    }

    /** The town changed: forecasts, run windows and widgets follow it. */
    fun apply(ctx: Context) {
        runCatching { TravelStore.syncLocation(ctx) }.onFailure { DebugLog.error("travel: town switch", it) }
        TravelStore.widgets(ctx)
        runCatching { arm(ctx) }.onFailure { DebugLog.error("travel: town switch not set", it) }
    }
}

class TownSwitchReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        TownSwitch.apply(ctx)
        // the full refresh runs as its own job, so it finishes even after this receiver has ended
        if (Prefs.credentials(ctx) != null) runCatching { Refresh.now(ctx, replace = false, background = true) }.onFailure { DebugLog.error("travel: refresh after the town switch", it) }
    }
}
