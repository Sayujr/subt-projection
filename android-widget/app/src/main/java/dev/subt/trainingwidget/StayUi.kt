package dev.subt.trainingwidget

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate

/**
 * One location fix on your tap, then location stops: precise (GPS) when allowed, else approximate. Never in the background. The Activity
 * forwards its permission answer to [onResult].
 */
object StayFix {
    const val REQ = 0x5A71
    private var pending: ((LL?) -> Unit)? = null

    fun get(a: Activity, cb: (LL?) -> Unit) {
        val fine = a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = a.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            pending = cb
            a.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ)
            return
        }
        if (fine) gps(a, cb) else LocPrompt.coarseFix(a) { l -> cb(l?.let { LL(it.latitude, it.longitude) }) }
    }

    /** True when [requestCode] was ours (handled). */
    fun onResult(a: Activity, requestCode: Int, grantResults: IntArray): Boolean {
        if (requestCode != REQ) return false
        val cb = pending ?: return true
        pending = null
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) get(a, cb) else cb(null)
        return true
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun gps(a: Activity, cb: (LL?) -> Unit) {
        val lm = a.getSystemService(LocationManager::class.java) ?: run { cb(null); return }
        val recent = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 2 * 60_000L && it.accuracy < 60 }.minByOrNull { it.accuracy }
        if (recent != null) { cb(LL(recent.latitude, recent.longitude)); return }
        val handler = Handler(Looper.getMainLooper())
        var done = false
        val coarse = { LocPrompt.coarseFix(a) { l -> cb(l?.let { LL(it.latitude, it.longitude) }) } }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (done) return
                done = true; handler.removeCallbacksAndMessages(null); runCatching { lm.removeUpdates(this) }
                cb(LL(location.latitude, location.longitude))
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        val provider = if (runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
        if (runCatching { lm.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }.isFailure) { coarse(); return }
        handler.postDelayed({ if (!done) { done = true; runCatching { lm.removeUpdates(listener) }; coarse() } }, 20_000L)
    }
}

/**
 * The Travel page's "Trip stops" card: each stop with its exact stay ("Set exact stay ›", "Exact: your stay (pin)", or "Same as 3–5 Mar ✓
 * (reused)"), and the "Set exact stay" panel: Search address (phone, then OpenStreetMap), Where I am now (one fix), Drop a pin. Plus
 * "Use live location now". Stays are kept on this phone only.
 */
object StayUi {
    /** The stop whose "Set exact stay" panel is open (its key), this session. */
    private var open: String? = null

    const val NOTE = "Set your exact stay here, or end the stop's line in the trip note with \"@ street, city\". It is never logged, and one you set here stays on this phone only. Run windows and the weather use it (rounded to about 1 km); " +
        "routes and the Routes page start from it. A later stop in the same city reuses it. Without one, the city centre is used."

    fun stopsCard(a: Activity, col: LinearLayout, trip: Travel.Trip, onChange: () -> Unit) {
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.label(c, "Trip stops", NOTE)
        ui.text(c, "Exact stay per stop · set here or in the trip note", 12.5f, GymColors.DIM, top = 2)
        val today = LocalDate.now()
        val last = trip.stops.maxByOrNull { it.from }
        var openStop: Travel.Stop? = null
        for (s in trip.stops) {
            val key = RouteStore.stopKey(s)
            val homeLeg = s === last && s.kind == Travel.Kind.FLIGHT && s.from == s.to
            val stay = runCatching { Stays.saved(a, s) }.getOrNull()
            val times = listOfNotNull(s.depart?.let { "depart $it" }, s.arrive?.let { "arrive $it" }).joinToString(" · ")
            val (line, color) = when {
                homeLeg -> times.ifBlank { s.kind.label } to GymColors.DIM
                !s.located -> "Looking up the place…" to GymColors.DIM
                stay == null -> Stays.statusLine(null) to GymColors.WARN
                else -> Stays.statusLine(stay) to GymColors.GOOD
            }
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
                setBackgroundResource(if (open == key) R.drawable.chip_on else R.drawable.input_bg)
            }
            row.addView(TextView(a).apply {
                text = Stays.rangeLabel(s.from, s.to); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (s.contains(today)) GymColors.GOOD else GymColors.DIM)
            }, LinearLayout.LayoutParams(ui.dp(84), ViewGroup.LayoutParams.WRAP_CONTENT))
            val right = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            right.addView(TextView(a).apply {
                text = (if (s.kind == Travel.Kind.FLIGHT) "✈ " else "") + Travel.splitCity(s.city).first
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            right.addView(TextView(a).apply { text = line; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(color); setPadding(0, ui.dp(3), 0, 0) })
            row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (!homeLeg && s.located) row.setOnClickListener { open = if (open == key) null else key; onChange() }
            c.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
            if (open == key) openStop = s
        }
        openStop?.let { panel(a, ui, c, it, onChange) }
        liveButton(a, ui, c, onChange)
    }

    /** "Set exact stay · City": the three ways, what uses it, and "Use city centre" when one is set or reused. */
    private fun panel(a: Activity, ui: GymUi, c: LinearLayout, s: Travel.Stop, onChange: () -> Unit) {
        val city = Travel.splitCity(s.city).first
        ui.text(c, "Set exact stay · $city", 15f, GymColors.TEXT, bold = true, top = 14)
        ui.chipRow(c, listOf(
            ui.chip("Search address", false) { search(a, s, onChange) },
            ui.chip("Where I am now", false) { here(a, s, onChange) },
            ui.chip("Drop a pin", false) { pin(a, s, onChange) },
        ))
        ui.text(c, "Used by: run windows · weather · routes · gym", 12.5f, GymColors.DIM, top = 8)
        ui.text(c, "Address search: 2nd lookup if the first misses", 12f, GymColors.FAINT, top = 2)
        // its own stay, or an earlier one in the same city reused for it: either can go back to the city centre
        val cur = runCatching { Stays.saved(a, s) }.getOrNull()
        if (cur != null) ui.button(c, if (cur.source == Stay.Source.REUSED) "Use city centre (don't reuse)" else "Use city centre") {
            Stays.clear(a, s); ui.toast("$city: city centre"); onChange()
        }
    }

    private fun saved(a: Activity, s: Travel.Stop, ll: LL, how: String, onChange: () -> Unit) {
        Stays.save(a, s, ll, "your stay ($how)")
        open = null
        GymUi(a).toast("Exact stay saved for ${Travel.splitCity(s.city).first} (this phone only)")
        onChange()
    }

    private fun here(a: Activity, s: Travel.Stop, onChange: () -> Unit) {
        GymUi(a).toast("Getting your location…")
        StayFix.get(a) { ll ->
            if (a.isFinishing) return@get
            if (ll == null) GymUi(a).toast("No location fix. Try Search address or Drop a pin.") else saved(a, s, ll, "location", onChange)
        }
    }

    // ---------------------------------------------------------------- search

    private fun search(a: Activity, s: Travel.Stop, onChange: () -> Unit) {
        val ui = GymUi(a)
        val et = EditText(a).apply {
            hint = "Hotel or address"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); isSingleLine = true
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et) }
        box.addView(TextView(a).apply { text = "Kept on this phone only. Searched on the phone first, then on OpenStreetMap if it isn't found."; textSize = 12f; setTextColor(GymColors.DIM); setPadding(0, ui.dp(8), 0, 0) })
        AlertDialog.Builder(a).setTitle("Your stay in ${Travel.splitCity(s.city).first}").setView(box)
            .setPositiveButton("Search") { _, _ -> runSearch(a, s, StaySearch.query(et.text.toString(), s.city), osm = false, onChange = onChange) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runSearch(a: Activity, s: Travel.Stop, q: String, osm: Boolean, onChange: () -> Unit) {
        if (q.isBlank()) return
        GymUi(a).toast(if (osm) "Searching OpenStreetMap…" else "Searching…")
        Thread {
            val phone = if (osm) emptyList() else runCatching { StaySearch.phone(a, q) }.getOrDefault(emptyList())
            // the second lookup: on request, or at once when the phone found nothing
            val second = osm || phone.isEmpty()
            val found = StaySearch.dedupe(phone + if (second) StaySearch.osm(q) else emptyList())
            a.runOnUiThread { if (!a.isFinishing) results(a, s, q, found, second, onChange) }
        }.start()
    }

    private fun results(a: Activity, s: Travel.Stop, q: String, found: List<LocPrompt.Place>, osmDone: Boolean, onChange: () -> Unit) {
        val items = found.map { it.label } + listOfNotNull(if (!osmDone) "Not there? Search OpenStreetMap too" else null, "Drop a pin instead")
        AlertDialog.Builder(a).setTitle(if (found.isEmpty()) "Nothing found: drop a pin?" else "Pick your stay")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i < found.size -> saved(a, s, LL(found[i].lat, found[i].lon), "address", onChange)
                    items[i].startsWith("Not there") -> runSearch(a, s, q, osm = true, onChange = onChange)
                    else -> pin(a, s, onChange)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- pin

    private fun pin(a: Activity, s: Travel.Stop, onChange: () -> Unit) {
        val ui = GymUi(a)
        val cur = runCatching { Stays.saved(a, s) }.getOrNull()
        val la = cur?.lat ?: s.lat ?: 39.5; val lo = cur?.lon ?: s.lon ?: -98.35
        val map = PinMapView(a, la, lo, if (cur != null) 17 else if (s.located) 14 else 4)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(8), ui.dp(16), 0) }
        box.addView(TextView(a).apply { text = "Drag the map or tap to put the pin on your stay."; textSize = 12.5f; setTextColor(GymColors.DIM); setPadding(0, 0, 0, ui.dp(8)) })
        box.addView(map, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val zr = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(0, ui.dp(8), 0, 0) }
        for ((t, dz) in listOf("−" to -1, "+" to 1)) zr.addView(TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); setTextColor(GymColors.LINK); gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.chip_off); contentDescription = if (dz > 0) "Zoom in" else "Zoom out"
            setOnClickListener { map.zoomBy(dz) }
        }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(40)).apply { marginStart = ui.dp(8) })
        box.addView(zr)
        AlertDialog.Builder(a).setTitle("Drop a pin · ${Travel.splitCity(s.city).first}").setView(box)
            .setPositiveButton("Use this spot") { _, _ -> saved(a, s, map.center, "pin", onChange) }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- live location

    private fun liveButton(a: Activity, ui: GymUi, c: LinearLayout, onChange: () -> Unit) {
        val live = runCatching { Stays.live(a) }.getOrNull()
        if (live != null) ui.text(c, LiveLocUi.status(a, live), 12.5f, GymColors.GOOD, top = 10)
        ui.button(c, if (live == null) "Use live location now" else "Switch off live location") { LiveLocUi.toggle(a) { onChange() } }
    }
}

/** "Use live location now" (Settings › Run windows and the Travel page): a temporary override, see [Stays.Live]. */
object LiveLocUi {
    /** "Live location on · until Town B starts (6 Mar)". */
    fun status(a: Activity, live: Stays.Live): String {
        val trip = runCatching { TravelStore.trip(a) }.getOrNull()
        return "Live location on · " + Stays.liveUntil(live, trip)
    }

    fun toggle(a: Activity, after: () -> Unit) {
        if (runCatching { Stays.live(a) }.getOrNull() != null) {
            Stays.clearLive(a); GymUi(a).toast("Live location off"); after(); return
        }
        GymUi(a).toast("Getting your location…")
        StayFix.get(a) { ll ->
            if (a.isFinishing) return@get
            if (ll == null) { GymUi(a).toast("No location fix: turn location on and try again"); return@get }
            Stays.setLive(a, ll)
            GymUi(a).toast("Run windows and weather now use where you are")
            after()
        }
    }

    /** Settings › Run windows: the status line and the button (rebuilt in place after a change). */
    fun views(a: Activity): List<View> {
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            box.removeAllViews()
            val live = runCatching { Stays.live(a) }.getOrNull()
            ui.text(box, "LIVE LOCATION", 11f, GymColors.DIM, top = 16).letterSpacing = 0.08f
            ui.text(box, if (live != null) status(a, live) else "Off: run windows use your saved location, or the trip stop while travelling.", 13f,
                if (live != null) GymColors.GOOD else GymColors.DIM, top = 6)
            ui.button(box, if (live == null) "Use live location now" else "Switch off live location") { toggle(a) { fill() } }
            ui.text(box, "One location fix on your tap, then location stops. While travelling it lasts until the next stop starts; at home until you switch it off. Kept on this phone; the weather gets it rounded to about 1 km.",
                12f, GymColors.FAINT, top = 6)
        }
        fill()
        return listOf(box)
    }
}
