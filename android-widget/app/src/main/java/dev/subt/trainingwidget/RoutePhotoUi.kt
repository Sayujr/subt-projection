package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** The photo row on a route card, "What you'll see" on the route page. Nothing is drawn when there are no photos. */
object RoutePhotoUi {
    private fun photo(ui: GymUi, b: Bitmap, tag: String, desc: String, onClick: () -> Unit): FrameLayout = FrameLayout(ui.a).apply {
        background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(GymColors.TRACK) }
        clipToOutline = true
        addView(ImageView(ui.a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(b) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(TextView(ui.a).apply {
            text = tag; textSize = Ui.LABEL; setTextColor(GymColors.TEXT); maxLines = 1
            background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setColor(0xE60B0E13.toInt()) }
            setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(3))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(ui.dp(6), 0, 0, ui.dp(6)) })
        contentDescription = "Photo: $desc, $tag"
        setOnClickListener { onClick() }
    }

    /** One large photo and up to three small ones. */
    fun strip(ui: GymUi, box: LinearLayout, l: List<Pair<RoutePhoto, Bitmap>>, topM: Double?, onTap: (Int) -> Unit) {
        box.removeAllViews()
        if (l.isEmpty()) return
        fun one(i: Int) = photo(ui, l[i].second, PhotoRules.where(l[i].first, topM), l[i].first.caption) { onTap(i) }
        box.addView(one(0), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(150)).apply { topMargin = ui.dp(10) })
        if (l.size > 1) {
            val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 1 until minOf(4, l.size)) r.addView(one(i), LinearLayout.LayoutParams(0, ui.dp(78), 1f).apply { if (i > 1) marginStart = ui.dp(6) })
            box.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
        }
    }

    /** "What you'll see": two in a row, numbered as the pins on the map. */
    fun grid(ui: GymUi, box: LinearLayout, l: List<Pair<RoutePhoto, Bitmap>>, topM: Double?, onTap: (Int) -> Unit) {
        box.removeAllViews()
        box.visibility = if (l.isEmpty()) View.GONE else View.VISIBLE
        if (l.isEmpty()) return
        val h = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        h.addView(TextView(ui.a).apply { text = "What you'll see"; textSize = Ui.LEAD; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        h.addView(TextView(ui.a).apply { text = if (l.size == 1) "1 photo" else "${l.size} photos"; textSize = Ui.SMALL; setTextColor(GymColors.DIM) })
        box.addView(h)
        for (pair in l.indices.chunked(2)) {
            val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in pair) {
                val c = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }
                val p = l[i].first
                c.addView(photo(ui, l[i].second, "${i + 1}", p.caption) { onTap(i) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(100)))
                ui.text(c, PhotoRules.where(p, topM), Ui.SMALL, GymColors.TEXT, bold = true, top = 4)
                ui.text(c, p.caption, Ui.LABEL, GymColors.DIM).maxLines = 2
                r.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i != pair.first()) marginStart = ui.dp(8) })
            }
            if (pair.size == 1) r.addView(View(ui.a), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = ui.dp(8) })
            box.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
        }
    }
}

/** One photo, large: where on the route, who took it and when; Show on map, Street View, Hide. */
class RoutePhotoActivity : Activity() {
    companion object {
        private const val EXTRA_LIST = "photos"
        private const val EXTRA_AT = "at"
        private const val EXTRA_ELE = "ele"
        /** The route page to open on "Show on map" (from a route card); without it the page underneath gets [RESULT_ALONG]. */
        private const val EXTRA_MAP = "map"
        const val RESULT_ALONG = "along"

        /** [ele]: heights at each photo where known. */
        fun intent(ctx: Context, l: List<RoutePhoto>, i: Int, ele: List<Double?> = emptyList(), map: Intent? = null): Intent =
            Intent(ctx, RoutePhotoActivity::class.java).putExtra(EXTRA_LIST, RoutePhotos.toJson(l)).putExtra(EXTRA_AT, i)
                .putExtra(EXTRA_ELE, DoubleArray(l.size) { ele.getOrNull(it) ?: Double.NaN }).apply { if (map != null) putExtra(EXTRA_MAP, map) }
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var list: List<RoutePhoto> = emptyList()
    private var ele = DoubleArray(0)
    private var at = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        list = RoutePhotos.fromJson(intent.getStringExtra(EXTRA_LIST))
        ele = intent.getDoubleArrayExtra(EXTRA_ELE) ?: DoubleArray(0)
        at = savedInstanceState?.getInt(EXTRA_AT) ?: intent.getIntExtra(EXTRA_AT, 0)
        if (list.isEmpty()) { finish(); return }
        at = at.coerceIn(0, list.lastIndex)
        val s = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        s.addView(col); setContentView(s)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt(EXTRA_AT, at) }

    private fun render() {
        col.removeAllViews()
        val p = list[at]; val shown = at
        ui.header(col, "${at + 1} of ${list.size}", "")
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true; contentDescription = "Photo: ${p.caption}" }
        col.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        RoutePhotos.loadImage(this, p.thumb) { b ->
            if (isDestroyed || at != shown) return@loadImage
            if (b != null) img.setImageBitmap(b)
            RoutePhotos.loadImage(this, p.full) { f -> if (f != null && !isDestroyed && at == shown) img.setImageBitmap(f) }
        }
        ui.text(col, if (p.alongM < 160) "At the start" else "${RouteProfile.mi(p.alongM)} from the start", Ui.TITLE, GymColors.TEXT, bold = true, top = 12)
        val e = ele.getOrNull(at)?.takeIf { !it.isNaN() }
        ui.text(col, p.caption + (e?.let { " · " + RouteProfile.ftM(it) } ?: ""), Ui.BODY, GymColors.TEXT, top = 4)
        ui.text(col, PhotoRules.distanceLine(p), Ui.BODY_S, GymColors.DIM, top = 4)
        ui.text(col, PhotoRules.creditLine(p), Ui.SMALL, GymColors.FAINT, top = 4)
        if (list.size > 1) ui.smallButtons(col, listOfNotNull(
            if (at > 0) Triple("‹ Previous", false) { at--; render() } else null,
            if (at < list.lastIndex) Triple("Next ›", false) { at++; render() } else null))
        ui.smallButtons(col, listOf(
            Triple("Show on map", true) { showOnMap(p) },
            Triple("Street View ›", false) { streetView(p) },
            Triple("Hide", false) { hide(p) }))
        val c = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(16) }
        ui.text(c, "Where the photos come from", Ui.LEAD, GymColors.TEXT, bold = true)
        ui.text(c, "Wikimedia Commons: free, no account. Only photos taken within 500 ft (150 m) of the route are shown. Small towns may have few or none. " +
            "Your stay is never sent: the app asks for rough areas about 0.6 mi (1 km) wide.", Ui.BODY_S, GymColors.DIM, top = 6)
    }

    @Suppress("DEPRECATION")
    private fun showOnMap(p: RoutePhoto) {
        val m = intent.getParcelableExtra<Intent>(EXTRA_MAP)
        if (m != null) startActivity(m.putExtra(RouteMapActivity.EXTRA_ALONG, p.alongM)) else setResult(RESULT_OK, Intent().putExtra(RESULT_ALONG, p.alongM))
        finish()
    }

    private fun streetView(p: RoutePhoto) {
        val sv = Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "google.streetview:cbll=%.6f,%.6f", p.on.lat, p.on.lon))).setPackage(RouteOut.MAPS)
        runCatching { startActivity(sv) }.onFailure {
            val web = String.format(Locale.US, "https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=%.6f,%.6f", p.on.lat, p.on.lon)
            runCatching { startActivity(WidgetRenderer.browserIntent(this, web)) }.onFailure { ui.toast("No maps app found") }
        }
    }

    private fun hide(p: RoutePhoto) {
        RoutePhotos.hide(this, p.id)
        setResult(RESULT_OK, Intent())
        val i = at
        list = list - p
        ele = ele.filterIndexed { k, _ -> k != i }.toDoubleArray()
        ui.toast("Hidden on every route")
        if (list.isEmpty()) finish() else { at = at.coerceAtMost(list.lastIndex); render() }
    }
}
