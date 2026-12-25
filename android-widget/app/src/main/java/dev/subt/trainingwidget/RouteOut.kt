package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import kotlin.math.ceil

/** A route as a KML line (Google Earth, Google My Maps): the exact course and its start. */
object RouteKml {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun write(name: String, pts: List<LL>, ele: List<Double?>? = null): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>").append(esc(name)).append("</name>\n")
        append("<Style id=\"route\"><LineStyle><color>ff369bff</color><width>5</width></LineStyle></Style>\n")   // aabbggrr: the app's orange
        append("<Placemark><name>").append(esc(name)).append("</name><styleUrl>#route</styleUrl><LineString><tessellate>1</tessellate><coordinates>\n")
        for ((k, p) in pts.withIndex()) append(String.format(Locale.US, "%.6f,%.6f,%.1f\n", p.lon, p.lat, ele?.getOrNull(k) ?: 0.0))
        append("</coordinates></LineString></Placemark>\n")
        pts.firstOrNull()?.let { append(String.format(Locale.US, "<Placemark><name>Start</name><Point><coordinates>%.6f,%.6f,0</coordinates></Point></Placemark>\n", it.lon, it.lat)) }
        append("</Document></kml>\n")
    }
}

/**
 * The route as Google Maps directions. A link holds a start, up to 9 points between and an end (Google's documented limit), and Google picks
 * its own way between them; so a long route is cut into parts, each with its points where Google would otherwise stray most.
 */
object MapsParts {
    const val BETWEEN = 9
    const val PART_M = 2_400.0
    const val MAX_PARTS = 6

    class Part(val fromM: Double, val toM: Double, val pts: List<LL>)

    /** Start, end and [n] points between: where the course bends furthest from the straight lines so far, and never a long gap. */
    fun points(line: List<Pair<LL, Double>>, n: Int = BETWEEN): List<LL> {
        if (line.size <= n + 2) return line.map { it.first }
        val o = line[0].first
        val proj = RGeo.Proj(o.lat, o.lon)
        val x = DoubleArray(line.size) { proj.x(line[it].first.lon) }; val y = DoubleArray(line.size) { proj.y(line[it].first.lat) }
        val at = sortedSetOf(0, line.lastIndex)
        repeat(n) {
            var best = -1; var worst = 0.0
            for ((a, b) in at.zipWithNext()) {
                if (b - a < 2) continue
                val dx = x[b] - x[a]; val dy = y[b] - y[a]; val len2 = dx * dx + dy * dy
                var k = a + 1; var far = -1.0
                for (i in a + 1 until b) {
                    val t = if (len2 == 0.0) 0.0 else (((x[i] - x[a]) * dx + (y[i] - y[a]) * dy) / len2).coerceIn(0.0, 1.0)
                    val d = Math.hypot(x[i] - x[a] - t * dx, y[i] - y[a] - t * dy)
                    if (d > far) { far = d; k = i }
                }
                val gap = (line[b].second - line[a].second) / 8
                val v = maxOf(far, gap)
                if (v > worst) { worst = v; best = if (far >= gap) k else (a + b) / 2 }
            }
            if (best >= 0) at += best
        }
        return at.map { line[it].first }
    }

    fun parts(route: List<LL>): List<Part> {
        val line = RouteProfile.resample(route, 20.0)
        if (line.size < 2) return emptyList()
        val total = line.last().second
        val n = ceil(total / PART_M).toInt().coerceIn(1, MAX_PARTS)
        return (0 until n).map { k ->
            val a = total * k / n; val b = total * (k + 1) / n
            val seg = line.filter { it.second >= a - 1e-6 && it.second <= b + 1e-6 }.let { s -> if (k > 0) listOf(line.last { it.second <= a + 1e-6 }) + s else s }.distinctBy { it.second }
            Part(a, b, points(seg))
        }
    }

    fun url(p: List<LL>): String {
        fun c(l: LL) = String.format(Locale.US, "%.6f,%.6f", l.lat, l.lon)
        val mid = p.drop(1).dropLast(1)
        return "https://www.google.com/maps/dir/?api=1&origin=${c(p.first())}&destination=${c(p.last())}" +
            (if (mid.isEmpty()) "" else "&waypoints=" + mid.joinToString("%7C") { c(it) }) + "&travelmode=walking"
    }

    /** "Part 1 of 3 · 0.0–1.5 mi". */
    fun label(k: Int, n: Int, p: Part): String =
        (if (n == 1) "The whole route" else "Part ${k + 1} of $n") + String.format(Locale.US, " · %.1f–%.1f mi", p.fromM / RGeo.M_PER_MI, p.toM / RGeo.M_PER_MI)
}

/** "Open in…": the route in another app, each saying whether it gets the exact line. Apps you don't have are left out; the last used comes first. */
object RouteOut {
    const val MAPS = "com.google.android.apps.maps"
    private const val GPX = "application/gpx+xml"
    const val KML = "application/vnd.google-earth.kml+xml"

    enum class To(val label: String, val pkgs: List<String>, val badge: String, val exact: Boolean, val what: String) {
        MY_MAPS("Google Maps, as a layer", listOf(MAPS), "exact line · set up once", true,
            "Import the route once in Google My Maps. Then it's a line on your Google Maps, under You › Maps. No spoken turns."),
        EARTH("Google Earth", listOf("com.google.earth"), "exact line", true, "The route on Google's satellite pictures and 3D hills."),
        MAPS_DIR("Google Maps, directions", listOf(MAPS), "close, not exact", false,
            "Spoken turns, in parts of up to 11 points. Google picks the way between them and may leave the trail."),
        GARMIN("Garmin Connect", listOf("com.garmin.android.apps.connectmobile"), "exact line", true, "Saves it as a course for your watch. Same as Send to watch."),
        OSMAND("OsmAnd", listOf("net.osmand.plus", "net.osmand"), "exact line", true, "Opens the route file on its own trail map."),
        KOMOOT("komoot", listOf("de.komoot.android"), "exact line · 3 taps", true, "Saves the file, then in komoot: Profile › Saved routes › Import."),
        STRAVA("Strava", listOf("com.strava"), "exact line · website", true, "Saves the file and opens Strava's website, where you upload it."),
        OTHER("Other app…", emptyList(), "file", true, "Shares the route file with any app."),
    }

    /** The list for these installed apps, the last one used first. */
    fun list(installed: (String) -> Boolean, last: String?): List<To> =
        To.entries.filter { t -> t.pkgs.isEmpty() || t.pkgs.any(installed) }.sortedBy { if (it.name == last) 0 else 1 }

    private fun has(ctx: Context, p: String) = runCatching { ctx.packageManager.getPackageInfo(p, 0); true }.getOrDefault(false)
    private fun sp(ctx: Context) = ctx.getSharedPreferences("routemap", Context.MODE_PRIVATE)

    class Course(val name: String, val pts: List<LL>, val ele: List<Double?>, /** Only the way out when you come back the same way. */ val wayOut: List<LL>?)

    /** The sheet's cards; [pick] is told which one was tapped. */
    fun cards(ui: GymUi, col: LinearLayout, items: List<To>, startsAtStay: Boolean, pick: (To) -> Unit) {
        ui.text(col, "Open this route in", Ui.TITLE, GymColors.TEXT, bold = true)
        for (t in items) {
            val c = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.dp(8); bottomMargin = 0 } }
            val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(TextView(ui.a).apply { text = t.label; textSize = Ui.LEAD; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(ui.a).apply { text = t.badge; textSize = Ui.SMALL; setTextColor(if (t == To.OTHER) GymColors.DIM else if (t.exact) GymColors.GOOD else GymColors.WARN); setPadding(ui.dp(8), 0, 0, 0) })
            c.addView(r)
            ui.text(c, t.what, Ui.BODY_S, GymColors.DIM, top = 3)
            c.setOnClickListener { pick(t) }
        }
        ui.text(col, (if (startsAtStay) "This route starts at your stay, so the app you pick will see that place. " else "") + "Apps you don't have are hidden. The last one you used comes first.",
            Ui.SMALL, if (startsAtStay) GymColors.WARN else GymColors.FAINT, top = 10)
    }

    fun show(a: Activity, c: Course) {
        val ui = GymUi(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16)) }
        val d = AlertDialog.Builder(a).setView(ScrollView(a).apply { addView(col) }).setNegativeButton("Close", null).create()
        val stay = runCatching { Stays.forDate(a, java.time.LocalDate.now()) }.getOrNull()
        val near = stay != null && c.pts.isNotEmpty() && RGeo.dist(stay.lat, stay.lon, c.pts[0].lat, c.pts[0].lon) < 200
        cards(ui, col, list({ has(a, it) }, sp(a).getString("open_last", null)), near) { t ->
            d.dismiss()
            sp(a).edit().putString("open_last", t.name).apply()
            runCatching { open(a, t, c) }.onFailure { DebugLog.error("route: open in ${t.name}", it); ui.toast("Couldn't open it: ${ErrText.shown("RouteOut", it)}") }
        }
        d.show()
    }

    private fun gpxName(c: Course) = RouteGpx.fileName(c.name)
    private fun kmlName(c: Course) = gpxName(c).removeSuffix(".gpx") + ".kml"
    private fun gpx(c: Course) = RouteGpx.write(c.name, c.pts, c.ele)
    private fun kml(c: Course) = RouteKml.write(c.name, c.pts, c.ele)

    private fun shared(a: Activity, name: String, text: String): Uri {
        val dir = File(a.cacheDir, "shared").apply { mkdirs() }
        File(dir, name).writeText(text)
        return LogFileProvider.uriFor(a, name)
    }

    /** Hands the file straight to the first of [pkgs] that takes it. */
    private fun direct(a: Activity, pkgs: List<String>, uri: Uri, type: String, name: String): Boolean = pkgs.filter { has(a, it) }.any { p ->
        listOf(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type), Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, name))
            .any { i -> runCatching { a.startActivity(i.setPackage(p).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); true }.getOrDefault(false) }
    }

    private fun share(a: Activity, uri: Uri, type: String, name: String) =
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share the route file"))

    /** Writes the file to Downloads › TrainingToday; false when this phone doesn't allow it (then it is shared instead). */
    private fun download(a: Activity, name: String, type: String, text: String): Boolean = Build.VERSION.SDK_INT >= 29 && runCatching {
        val cr = a.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TrainingToday"); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
        runCatching { cr.openOutputStream(uri)!!.use { it.write(text.toByteArray()) } }.onFailure { cr.delete(uri, null, null); throw it }
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        true
    }.onFailure { DebugLog.error("route: file not saved to Downloads", it) }.getOrDefault(false)

    /** Saves the file, says what to do next, then opens the app or website. */
    private fun steps(a: Activity, title: String, name: String, type: String, text: String, steps: List<String>, button: String, go: () -> Unit) {
        if (!download(a, name, type, text)) { share(a, shared(a, name, text), type, name); return }
        val all = listOf("The file is saved: Downloads › TrainingToday › $name") + steps
        AlertDialog.Builder(a).setTitle(title).setMessage(all.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n\n"))
            .setPositiveButton(button) { _, _ -> runCatching(go).onFailure { GymUi(a).toast("Couldn't open it") } }.setNegativeButton("Close", null).show()
    }

    private fun launch(a: Activity, pkgs: List<String>) = a.startActivity(pkgs.firstNotNullOf { a.packageManager.getLaunchIntentForPackage(it) })

    private fun open(a: Activity, t: To, c: Course) {
        when (t) {
            To.MY_MAPS -> steps(a, "The exact route in Google Maps", kmlName(c), KML, kml(c), listOf(
                "Google My Maps opens in your browser. If you see no Import link, switch on \"Desktop site\" in the browser's menu (Google describes this for a computer).",
                "Create a new map, tap Import and pick the file.",
                "In the Google Maps app: You › Maps › your map. The line stays there until you delete the map."), "Open My Maps") {
                a.startActivity(WidgetRenderer.browserIntent(a, "https://www.google.com/maps/d/"))
            }
            To.EARTH -> if (!direct(a, t.pkgs, shared(a, kmlName(c), kml(c)), KML, c.name))
                steps(a, "The exact route in Google Earth", kmlName(c), KML, kml(c), listOf("In Google Earth: Local › New › Local KML editor, then open the file from your device."), "Open Google Earth") { launch(a, t.pkgs) }
            To.MAPS_DIR -> directions(a, c)
            To.GARMIN -> { val u = shared(a, gpxName(c), gpx(c)); if (!direct(a, t.pkgs, u, GPX, c.name)) share(a, u, GPX, c.name) }
            To.OSMAND -> { val u = shared(a, gpxName(c), gpx(c)); if (!direct(a, t.pkgs, u, GPX, c.name)) share(a, u, GPX, c.name) }
            To.KOMOOT -> steps(a, "The exact route in komoot", gpxName(c), GPX, gpx(c), listOf("In komoot: Profile › Saved routes › Import, and pick the file."), "Open komoot") { launch(a, t.pkgs) }
            To.STRAVA -> steps(a, "The exact route in Strava", gpxName(c), GPX, gpx(c), listOf("On Strava's website: Dashboard › My Routes › Create New Route, tap the upload button and pick the file.", "Save it. It is then under your saved routes in the app."),
                "Open strava.com") { a.startActivity(WidgetRenderer.browserIntent(a, "https://www.strava.com/athlete/routes")) }
            To.OTHER -> share(a, shared(a, gpxName(c), gpx(c)), GPX, c.name)
        }
    }

    private fun directions(a: Activity, c: Course) {
        val parts = MapsParts.parts(c.wayOut ?: c.pts)
        if (parts.isEmpty()) return
        fun go(p: MapsParts.Part) {
            val u = Uri.parse(MapsParts.url(p.pts))
            runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, u).setPackage(MAPS)) }.onFailure { a.startActivity(WidgetRenderer.browserIntent(a, u.toString())) }
        }
        if (parts.size == 1 && c.wayOut == null) { go(parts[0]); return }
        AlertDialog.Builder(a).setTitle(if (c.wayOut != null) "The way out (come back the same way)" else "Which part?")
            .setItems(parts.mapIndexed { k, p -> MapsParts.label(k, parts.size, p) }.toTypedArray()) { _, w -> go(parts[w]) }.setNegativeButton("Close", null).show()
    }

    /** Google Maps directions to where a route starts. */
    fun toStart(a: Activity, at: LL, drive: Boolean) {
        runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RGeo.mapsNavUri(at.lat, at.lon, drive))).setPackage(MAPS)) }.onFailure {
            runCatching { a.startActivity(WidgetRenderer.browserIntent(a, RGeo.mapsWebUrl(at.lat, at.lon, drive))) }.onFailure { GymUi(a).toast("No maps app found") }
        }
    }
}
