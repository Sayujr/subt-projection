package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * Busy times from the phone's own calendar: every timed event counts as busy by itself; all-day events, ones you declined and ones marked
 * "free" don't, nor do your planned workouts when a calendar shows them too. Off until you switch it on. Only read (READ_CALENDAR), and
 * nothing leaves the phone.
 */
object CalBusy {
    private const val REQ = 0x4342
    private const val K_ON = "cal_on"
    private const val K_IGNORED = "cal_ignored"

    /** One event as the calendar has it, times in ms. */
    data class Event(val id: Long, val title: String, val start: Long, val end: Long, val allDay: Boolean, val free: Boolean = false, val declined: Boolean = false)
    /** An event on one day; [ignored] by you. */
    data class Shown(val key: String, val block: BusyBlock, val ignored: Boolean)

    /** The events that count on [d], cut to that day; [workouts]: names of your planned sessions. Pure. */
    fun day(l: List<Event>, d: LocalDate, zone: ZoneId, ignored: Set<String>, workouts: Set<String> = emptySet()): List<Shown> {
        val names = workouts.map { it.trim().lowercase() }.toSet()
        return l.filter { !it.allDay && !it.free && !it.declined && it.title.trim().lowercase() !in names }.mapNotNull { e ->
            val a = Instant.ofEpochMilli(e.start).atZone(zone); val b = Instant.ofEpochMilli(e.end).atZone(zone)
            val from = if (a.toLocalDate() < d) 0 else if (a.toLocalDate() > d) return@mapNotNull null else a.hour * 60 + a.minute
            val to = if (b.toLocalDate() > d) 24 * 60 else if (b.toLocalDate() < d) return@mapNotNull null else b.hour * 60 + b.minute
            // a whole day long, or no time at all, says nothing about when you can run
            if (to <= from || to - from >= 24 * 60) null else Shown(e.id.toString(), BusyBlock(from, to, e.title.trim().take(40).ifEmpty { "Busy" }), e.id.toString() in ignored)
        }.distinctBy { Triple(it.block.startMin, it.block.endMin, it.block.name) }.sortedBy { it.block.startMin }
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("busy_times", Context.MODE_PRIVATE)
    private fun allowed(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    fun on(ctx: Context): Boolean = sp(ctx).getBoolean(K_ON, false) && allowed(ctx)
    private fun ignored(ctx: Context): Set<String> = sp(ctx).getStringSet(K_IGNORED, null).orEmpty()
    fun setIgnored(ctx: Context, key: String, yes: Boolean) = sp(ctx).edit().putStringSet(K_IGNORED, ignored(ctx).let { if (yes) it + key else it - key }.toSet()).apply()

    /** Read at most once a minute per day: the run windows ask often. */
    private val memo = ConcurrentHashMap<LocalDate, Pair<Long, List<Event>>>()

    private fun read(ctx: Context, d: LocalDate): List<Event> {
        val now = System.currentTimeMillis()
        memo[d]?.let { if (now - it.first in 0 until 60_000) return it.second }
        val zone = ZoneId.systemDefault()
        val from = d.atStartOfDay(zone).toInstant().toEpochMilli(); val to = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        val I = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("$from").appendPath("$to").build()
        val out = ArrayList<Event>()
        ctx.contentResolver.query(I, arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.AVAILABILITY, CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS), "visible = 1", null, null)?.use { c ->
            while (c.moveToNext()) out += Event(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getLong(3), c.getInt(4) == 1,
                c.getInt(5) == CalendarContract.Events.AVAILABILITY_FREE,
                c.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED || (!c.isNull(7) && c.getInt(7) == CalendarContract.Events.STATUS_CANCELED))
        }
        if (memo.size > 40) memo.clear()
        memo[d] = now to out
        return out
    }

    fun onDay(ctx: Context, d: LocalDate): List<Shown> = if (!on(ctx)) emptyList() else runCatching {
        val names = RunWindows.weekRuns(ctx).filter { it.date == d.toString() }.map { it.name }.toSet()
        day(read(ctx, d), d, ZoneId.systemDefault(), ignored(ctx), names)
    }.onFailure { DebugLog.error("phone calendar not read", it) }.getOrDefault(emptyList())

    fun blocksOn(ctx: Context, d: LocalDate): List<BusyBlock> = onDay(ctx, d).filter { !it.ignored }.map { it.block }

    fun switchOn(a: Activity, then: () -> Unit) {
        sp(a).edit().putBoolean(K_ON, true).apply(); memo.clear()
        if (allowed(a)) { BusyStore.changed(a); then() } else a.requestPermissions(arrayOf(android.Manifest.permission.READ_CALENDAR), REQ)
    }
    fun switchOff(ctx: Context) { sp(ctx).edit().putBoolean(K_ON, false).apply(); memo.clear() }

    /** The answer to Android's question about calendar access. */
    fun answered(a: Activity, req: Int, res: IntArray, then: () -> Unit) {
        if (req != REQ) return
        memo.clear()
        if (res.any { it == PackageManager.PERMISSION_GRANTED }) BusyStore.changed(a)
        else { switchOff(a); GymUi(a).toast("No calendar access. You can allow it in Android's settings: Apps › Training Today › Permissions") }
        then()
    }
}
