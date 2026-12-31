package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The pure rules of the travel-mode preview (no Context, so they are unit tested). */
object PreviewLogic {
    /** The next local midnight after [nowMs]: the preview ends there on its own. */
    fun nextMidnight(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    fun active(on: Boolean, expiryMs: Long, nowMs: Long): Boolean = on && nowMs < expiryMs

    /** Display only: travelling for the real trip, or (today only) while the preview is on. */
    fun forUi(real: Boolean, previewActive: Boolean, d: LocalDate, today: LocalDate): Boolean = real || (previewActive && d == today)

    /** The phase the display shows: the real one, or a travel day 1 of the stop's days while previewing today. */
    fun phaseForUi(real: TravelPhases.Info, previewActive: Boolean, d: LocalDate, today: LocalDate, stop: Travel.Stop?): TravelPhases.Info =
        if (previewActive && d == today && real.phase != TravelPhases.Phase.TRAVEL)
            TravelPhases.Info(TravelPhases.Phase.TRAVEL, 1, maxOf(1, stop?.let { (java.time.temporal.ChronoUnit.DAYS.between(it.from, it.to) + 1).toInt() } ?: 1))
        else real

    /** The stop a preview shows: the saved trip's stop as it is, or for Live (null [base]) a one-day stop at the approximate position. */
    fun stop(base: Travel.Stop?, liveLat: Double?, liveLon: Double?, today: LocalDate): Travel.Stop? =
        base ?: if (liveLat != null && liveLon != null) Travel.Stop(today, today, LIVE_CITY, Travel.Kind.HOTEL, lat = liveLat, lon = liveLon) else null

    const val LIVE_CITY = "Current location"
}

/**
 * "Try travel mode": a read-only preview of the travel screens and widgets at a chosen stop (or the approximate current location) until
 * the next local midnight. It never touches the saved trip, and the real travel logic (notes, streaks, notifications, writes) ignores it.
 */
object PreviewStore {
    private const val K_ON = "on"; private const val K_UNTIL = "until"; private const val K_STOP = "stop"; private const val K_LAT = "lat"; private const val K_LON = "lon"
    private fun sp(ctx: Context) = ctx.getSharedPreferences("travel_preview", Context.MODE_PRIVATE)

    fun active(ctx: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val s = sp(ctx)
        if (!s.getBoolean(K_ON, false)) return false
        if (PreviewLogic.active(true, s.getLong(K_UNTIL, 0L), nowMs)) return true
        s.edit().putBoolean(K_ON, false).apply()   // expired: off by itself
        return false
    }

    /** Starts the preview at [base] (a stop of the saved trip), or Live when null (approximate [lat] / [lon], 2 decimals). */
    fun start(ctx: Context, base: Travel.Stop?, lat: Double? = null, lon: Double? = null, nowMs: Long = System.currentTimeMillis()) {
        val e = sp(ctx).edit().putBoolean(K_ON, true).putLong(K_UNTIL, PreviewLogic.nextMidnight(nowMs))
        if (base != null) e.putString(K_STOP, base.toJson().toString()).remove(K_LAT).remove(K_LON)
        else e.remove(K_STOP).putString(K_LAT, LocRules.round2(lat ?: 0.0).toString()).putString(K_LON, LocRules.round2(lon ?: 0.0).toString())
        e.apply()
        refresh(ctx)
    }

    fun stop(ctx: Context): Travel.Stop? {
        val s = sp(ctx)
        val base = s.getString(K_STOP, null)?.let { runCatching { Travel.Stop.fromJson(org.json.JSONObject(it)) }.getOrNull() }
        return PreviewLogic.stop(base, s.getString(K_LAT, null)?.toDoubleOrNull(), s.getString(K_LON, null)?.toDoubleOrNull(), LocalDate.now())
    }

    fun isLive(ctx: Context) = sp(ctx).getString(K_STOP, null) == null

    fun label(ctx: Context): String = stop(ctx)?.city?.let { Travel.splitCity(it).first } ?: "a stop"

    fun exit(ctx: Context) { sp(ctx).edit().putBoolean(K_ON, false).apply(); refresh(ctx) }

    /** Display only: the travel widgets redraw (no reminders, no travel logic). */
    private fun refresh(ctx: Context) { runCatching { PlanWidgets.renderAll(ctx) } }

    const val ASKS_FIRST = "Preview is on: changes ask first"

    fun sub(ctx: Context) = if (active(ctx)) "On · ${label(ctx)} · until midnight" else "Off"
}

/** The picker, the banner and the entry-point buttons of the preview. */
object PreviewUi {
    /** A stop of the saved trip, or Live / current location; then [done]. Live uses a coarse fix when allowed, else the saved home place. */
    fun pick(a: Activity, done: () -> Unit) {
        val stops = TravelStore.trip(a)?.stops.orEmpty().filter { it.located }
        val names = stops.map { "${it.kind.icon} ${it.city}" } + "◎ Live / current location"
        AlertDialog.Builder(a).setTitle("Try travel mode at…").setItems(names.toTypedArray()) { _, i ->
            if (i < stops.size) { PreviewStore.start(a, stops[i]); GymUi(a).toast("Preview on until midnight. Changes ask first."); done() }
            else live(a, done)
        }.setNegativeButton("Cancel", null).show()
    }

    /** At where you are (approximate, when allowed), else at home; [failed] when neither is known. */
    fun live(a: Activity, done: () -> Unit, failed: () -> Unit = {}) {
        fun go(lat: Double?, lon: Double?) {
            if (lat == null || lon == null) { GymUi(a).toast("No location yet. Allow location or set your home place first."); failed(); return }
            PreviewStore.start(a, null, lat, lon); GymUi(a).toast("Preview on until midnight (approximate place). Changes ask first."); done()
        }
        val home = runCatching { RwStore.loadHome(a) }.getOrNull()
        if (LocPrompt.granted(a)) LocPrompt.coarseFix(a) { l -> if (l != null) go(l.latitude, l.longitude) else go(home?.lat, home?.lon) }
        else go(home?.lat, home?.lon)
    }

    /** "PREVIEW · travel mode at <stop> · Exit", on the travel screens while the preview is on. */
    fun banner(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        if (!PreviewStore.active(a)) return
        val ui = GymUi(a)
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(0xFF2A2312.toInt()); setStroke(ui.dp(1), GymColors.WARN) }
            setPadding(ui.dp(12), ui.dp(8), ui.dp(8), ui.dp(8))
        }
        r.addView(TextView(a).apply { text = "PREVIEW · travel mode at ${PreviewStore.label(a)}"; textSize = 13f; setTextColor(GymColors.WARN) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply {
            text = "Exit"; textSize = 14f; setTextColor(GymColors.LINK); setPadding(ui.dp(12), ui.dp(6), ui.dp(8), ui.dp(6))
            setOnClickListener { PreviewStore.exit(a); onChange() }
        })
        col.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(8) })
    }

    /** The entry button: "Try travel mode (preview)", or "Exit preview" while it is on. */
    fun button(a: Activity, ui: GymUi, parent: LinearLayout, onChange: () -> Unit) {
        if (PreviewStore.active(a)) ui.button(parent, "Exit preview") { PreviewStore.exit(a); onChange() }
        else ui.button(parent, "Try travel mode (preview)") { pick(a, onChange) }
    }
}
