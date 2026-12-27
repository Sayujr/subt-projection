package dev.subt.trainingwidget

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/** The parts of a hike's page: photos, facts in two columns, the map of the start with the way you pick on it, and Share. */
object HikeInfoUi {
    fun near(p: RoutePhoto): String = if (p.alongM < 80) "at the start" else RouteProfile.mi(p.alongM) + " from start"

    /** "Parking    Free lot at Oak Rd". */
    fun fact(ui: GymUi, box: LinearLayout, k: String, v: String, color: Int = GymColors.TEXT) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(TextView(ui.a).apply { text = k; textSize = 13.5f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(ui.dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(TextView(ui.a).apply { text = v; textSize = 13.5f; setTextColor(color); setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ui.addView(box, r, top = 6)
    }

    /** The map, and under it the picked way's climb. [onAt]: where the finger is on it. */
    fun map(a: Activity, ui: GymUi, c: LinearLayout, g: HikeGround, way: HikeGround.To?, m: RouteMapModel?, at: Int?, h: Hike, onAt: (Int) -> Unit, choose: (HikeGround.To?) -> Unit) {
        val v = HikeMapView(a, g, false).apply { this.way = way?.pts; onPick = { choose(g.to(it)) } }
        ui.addView(c, v, ui.dp(200), top = 8)
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(TextView(a).apply { text = if (g.stairs > 0) "┅ stairs · green: paths" else "Green: paths"; textSize = 12f; setTextColor(if (g.stairs > 0) HikeMapView.STAIRS else GymColors.FAINT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply { text = "Full screen ›"; textSize = 14f; setTextColor(GymColors.LINK); setPadding(ui.dp(12), ui.dp(4), 0, ui.dp(8)); setOnClickListener { full(a, g, way, h, choose) } })
        ui.addView(c, r, top = 4)
        if (way == null) { ui.text(c, "Tap a spot on the map to see the way there and its climb.", 13f, GymColors.DIM, top = 2); link(ui, c, h); return }
        ui.text(c, "To " + (way.name ?: "that spot") + ": " + RouteProfile.miKm(way.meters) + if (way.stairs) ", with stairs" else "", 14f, bold = true, top = 4)
        if (m == null) ui.text(c, "Reading the heights…", 13f, GymColors.DIM, top = 4)
        else if (m.pts.count { it.ele != null } < 2) ui.text(c, "The heights couldn't be read, so no climb to show.", 13f, GymColors.DIM, top = 4)
        else {
            val say = TextView(a).apply { textSize = 13f; setTextColor(GymColors.TEXT) }
            fun show(i: Int) { say.text = HikeGround.scrub(m, i); v.cursor = m.pts[i.coerceIn(0, m.pts.lastIndex)].let { LL(it.lat, it.lon) } }
            val p = RouteProfileView(a).apply { heightDp = 130; model = m; cursor = at; onCursor = { onAt(it); show(it) } }
            ui.addView(c, p, top = 4)
            ui.addView(c, say, top = 4)
            if (at != null) show(at) else say.text = "Climb on the way: ${RouteProfile.upFtM(RouteProfile.climbDrop(m.pts.map { it.ele }).first)}. Slide along the graph."
        }
        ui.text(c, "Open this way on the route map ›", 14f, GymColors.LINK, top = 6).setOnClickListener {
            runCatching { a.startActivity(RouteMapActivity.intent(a, RouteMapActivity.writeRouteFile(a, h.name, way.pts).path, h.name)) }.onFailure { DebugLog.error("hike: way not opened", it); ui.toast("Couldn't open the map") }
        }
        link(ui, c, h)
    }

    private fun link(ui: GymUi, c: LinearLayout, h: Hike) =
        ui.text(c, "This is the shortest way from the start to that spot, not the hike's own line" + (if (h.link?.contains("alltrails", true) == true) ": AllTrails doesn't share that, so follow it there." else ".") + " Map © OpenStreetMap.", 12f, GymColors.FAINT, top = 6)

    /** The same map on the whole screen: move it, zoom, tap a spot. */
    private fun full(a: Activity, g: HikeGround, way: HikeGround.To?, h: Hike, choose: (HikeGround.To?) -> Unit) {
        val ui = GymUi(a)
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0F1218.toInt()); setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16)) }
        ui.header(box, h.name, "Tap a spot to see the way there", onBack = { d.dismiss() })
        val say = TextView(a).apply { textSize = 14f; setTextColor(GymColors.TEXT); setPadding(0, ui.dp(10), 0, 0) }
        fun tell(t: HikeGround.To?) { say.text = if (t == null) "Two fingers zoom." else "To ${t.name ?: "that spot"}: ${RouteProfile.miKm(t.meters)}" + (if (t.stairs) ", with stairs" else "") + ". Its climb is on the hike's page." }
        val v = HikeMapView(a, g, true).apply { this.way = way?.pts; onPick = { p -> val t = g.to(p); if (t != null) { this.way = t.pts; tell(t) }; choose(t) } }
        tell(way)
        box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = ui.dp(10) })
        box.addView(say)
        d.setContentView(box); d.show()
    }

    /** The share sheet with the hike's text, and its first photo (named with its maker) when there is one. */
    fun share(a: Activity, h: Hike, i: HikeInfo, at: LL?, photo: Pair<RoutePhoto, Bitmap>?) {
        val uri = photo?.let { p ->
            runCatching {
                val f = File(File(a.cacheDir, "shared").apply { mkdirs() }, "hike.jpg")
                f.outputStream().use { p.second.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                LogFileProvider.uriFor(a, f.name)
            }.onFailure { DebugLog.error("hike: photo not shared", it) }.getOrNull()
        }
        val s = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_SUBJECT, h.name)
            .putExtra(Intent.EXTRA_TEXT, HikeInfo.shareText(h, i, at, if (uri != null) "Photo near the start: ${photo.first.by}, ${photo.first.license}, Wikimedia Commons" else null))
        if (uri == null) s.type = "text/plain"
        else { s.setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); s.clipData = ClipData.newRawUri(h.name, uri) }
        runCatching { a.startActivity(Intent.createChooser(s, "Share this hike")) }.onFailure { GymUi(a).toast("Nothing to share with") }
    }
}
