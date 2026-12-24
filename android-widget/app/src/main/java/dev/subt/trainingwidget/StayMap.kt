package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

/** Web-Mercator maths for the pin map (pure): world pixels at a zoom, 256-pixel tiles. */
object TileMath {
    const val TILE = 256
    const val MIN_ZOOM = 3
    const val MAX_ZOOM = 19

    fun worldSize(z: Int): Double = TILE * Math.pow(2.0, z.toDouble())

    fun x(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * worldSize(z)

    fun y(lat: Double, z: Int): Double {
        val la = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return (1.0 - ln(tan(la) + 1.0 / cos(la)) / PI) / 2.0 * worldSize(z)
    }

    fun lon(x: Double, z: Int): Double = x / worldSize(z) * 360.0 - 180.0

    fun lat(y: Double, z: Int): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / worldSize(z)))))
}

/**
 * "Drop a pin": a plain OpenStreetMap map. Drag to move it, tap to put the pin there, + / − to zoom; the pin is always the centre
 * ([center]). Tiles come from tile.openstreetmap.org with a generic app name (light use, kept in memory, never logged); the
 * attribution is drawn on the map.
 */
class PinMapView(ctx: Context, lat: Double, lon: Double, var zoom: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var cx = TileMath.x(lon, zoom)
    private var cy = TileMath.y(lat, zoom)
    private val main = Handler(Looper.getMainLooper())
    private val loading = HashSet<String>()
    private val bg = Paint().apply { color = RouteColors.MAP_BG }
    private val tileP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pinP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.BAD }
    private val pinRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.5f * d }
    private val attr = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202020.toInt(); textSize = 10.5f * d }
    private val attrBg = Paint().apply { color = 0xCCFFFFFF.toInt() }
    private val rect = RectF()

    init { contentDescription = "Map: drag or tap to put the pin on your stay" }

    /** The pin (the map's centre). */
    val center: LL get() = LL(TileMath.lat(cy, zoom), TileMath.lon(cx, zoom))

    fun zoomBy(dz: Int) {
        val c = center
        zoom = (zoom + dz).coerceIn(TileMath.MIN_ZOOM, TileMath.MAX_ZOOM)
        cx = TileMath.x(c.lon, zoom); cy = TileMath.y(c.lat, zoom)
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (340 * d).roundToInt())

    private var lastX = 0f; private var lastY = 0f; private var downX = 0f; private var downY = 0f; private var dragged = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); lastX = e.x; lastY = e.y; downX = e.x; downY = e.y; dragged = false }
            MotionEvent.ACTION_MOVE -> {
                if (Math.abs(e.x - downX) > 8 * d || Math.abs(e.y - downY) > 8 * d) dragged = true
                cx -= (e.x - lastX); cy -= (e.y - lastY); lastX = e.x; lastY = e.y
                clamp(); invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) { cx += e.x - width / 2f; cy += e.y - height / 2f; clamp(); invalidate(); performClick() }
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private fun clamp() {
        val ws = TileMath.worldSize(zoom)
        cx = ((cx % ws) + ws) % ws
        cy = cy.coerceIn(0.0, ws)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, bg)
        val n = 1 shl zoom
        val left = cx - w / 2; val top = cy - h / 2
        val tx0 = floor(left / TileMath.TILE).toInt(); val ty0 = floor(top / TileMath.TILE).toInt()
        val tx1 = floor((left + w) / TileMath.TILE).toInt(); val ty1 = floor((top + h) / TileMath.TILE).toInt()
        for (ty in ty0..ty1) {
            if (ty < 0 || ty >= n) continue
            for (tx in tx0..tx1) {
                val wx = ((tx % n) + n) % n
                val bmp = tile(zoom, wx, ty) ?: continue
                val sx = (tx * TileMath.TILE - left).toFloat(); val sy = (ty * TileMath.TILE - top).toFloat()
                rect.set(sx, sy, sx + TileMath.TILE, sy + TileMath.TILE)
                c.drawBitmap(bmp, null, rect, tileP)
            }
        }
        // the pin
        val px = w / 2; val py = h / 2
        c.drawCircle(px, py - 14 * d, 9 * d, pinP)
        c.drawCircle(px, py - 14 * d, 9 * d, pinRing)
        c.drawLine(px, py - 5 * d, px, py, Paint(pinRing).apply { color = GymColors.BAD })
        c.drawCircle(px, py, 2.5f * d, Paint(pinP).apply { color = 0xFF000000.toInt() })
        val t = "© OpenStreetMap contributors"
        val tw = attr.measureText(t)
        c.drawRect(w - tw - 10 * d, h - 16 * d, w, h, attrBg)
        c.drawText(t, w - tw - 5 * d, h - 4.5f * d, attr)
    }

    private fun tile(z: Int, x: Int, y: Int): Bitmap? {
        val key = "$z/$x/$y"
        cache.get(key)?.let { return it }
        if (Net.offline) return null
        synchronized(loading) { if (!loading.add(key)) return null }
        pool.execute {
            val bmp = runCatching {
                val conn = Net.open(URL("https://tile.openstreetmap.org/$key.png"))
                try {
                    conn.connectTimeout = 10_000; conn.readTimeout = 15_000
                    conn.setRequestProperty("User-Agent", StaySearch.USER_AGENT)
                    if (conn.responseCode in 200..299) conn.inputStream.use { BitmapFactory.decodeStream(it) } else null
                } finally { conn.disconnect() }
            }.getOrNull()
            if (bmp != null) cache.put(key, bmp)
            synchronized(loading) { loading.remove(key) }
            if (bmp != null) main.post { invalidate() }
        }
        return null
    }

    companion object {
        /** A few screens of tiles in memory for this session; nothing is written to disk. */
        private val cache = LruCache<String, Bitmap>(48)
        /** Two downloads at a time (OpenStreetMap's tile policy: light use only). */
        private val pool = Executors.newFixedThreadPool(2)
    }
}
