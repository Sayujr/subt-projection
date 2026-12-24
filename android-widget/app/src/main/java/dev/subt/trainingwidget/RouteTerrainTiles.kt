package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.net.URL
import kotlin.math.floor

/**
 * AWS Terrain Tiles on the phone: downloaded once per tile and kept on disk (terrain doesn't change; the folder is trimmed to
 * [MAX_DISK_MB]), decoded to heights, and stitched into an [ElevGrid] for a box. Only tile numbers leave the phone (a tile at zoom 14
 * is about 2 km across). Blocking; run it off the main thread.
 */
object TerrainTiles {
    private const val MAX_DISK_MB = 80L
    private const val MEM_TILES = 24

    private val mem = object : LinkedHashMap<String, FloatArray>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > MEM_TILES
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "terrain").apply { mkdirs() }

    /** Heights of one tile (256 × 256, row 0 north), or null when it isn't cached and [allowNet] is false or the download fails. */
    fun tile(ctx: Context, z: Int, x: Int, y: Int, allowNet: Boolean): FloatArray? {
        val n = 1 shl z
        if (y < 0 || y >= n) return null
        val xx = ((x % n) + n) % n
        val key = "$z-$xx-$y"
        synchronized(mem) { mem[key] }?.let { return it }
        val f = File(dir(ctx), "$key.png")
        if (!f.isFile && allowNet) runCatching { download(Terrain.url(z, xx, y), f, z) }.onFailure { DebugLog.netError(NavLogText.tileRequest(URL(Terrain.url(z, xx, y)).host, z, null), it) }
        if (!f.isFile) return null
        val heights = runCatching {
            val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = false }
            val bm = BitmapFactory.decodeFile(f.path, o) ?: return@runCatching null
            val px = IntArray(bm.width * bm.height)
            bm.getPixels(px, 0, bm.width, 0, 0, bm.width, bm.height)
            bm.recycle()
            if (px.size != Terrain.TILE * Terrain.TILE) null else Terrain.decodeTile(px)
        }.getOrNull()
        if (heights == null) { f.delete(); return null }
        f.setLastModified(System.currentTimeMillis())
        synchronized(mem) { mem[key] = heights }
        return heights
    }

    private fun download(url: String, to: File, z: Int) {
        val conn = Net.open(URL(url))
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", RouteReq.USER_AGENT)
            val code = conn.responseCode
            // not DebugLog.net: the tile numbers would say where you are
            DebugLog.log(null, DebugLog.NET, NavLogText.tileRequest(conn.url.host, z, code))
            if (code != 200) throw java.io.IOException("terrain tile answered $code")
            val tmp = File(to.parentFile, to.name + ".tmp")
            conn.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            tmp.renameTo(to)
        } finally { conn.disconnect() }
        trim(to.parentFile)
    }

    private fun trim(d: File?) = runCatching {
        val files = d?.listFiles()?.filter { it.name.endsWith(".png") }?.sortedBy { it.lastModified() } ?: return@runCatching
        var total = files.sumOf { it.length() }
        for (f in files) { if (total <= MAX_DISK_MB * 1024 * 1024) break; total -= f.length(); f.delete() }
    }

    /**
     * Heights covering [b] at zoom [z], cells = web-map pixels. Missing tiles are NaN; null when none could be had.
     * [maxTiles] guards against a box far too big for the zoom.
     */
    fun grid(ctx: Context, b: RGeo.BBox, z: Int, allowNet: Boolean, maxTiles: Int = 36): ElevGrid? {
        val x0 = floor(Terrain.px(b.w, z)).toInt(); val x1 = floor(Terrain.px(b.e, z)).toInt()
        val y0 = floor(Terrain.py(b.n, z)).toInt(); val y1 = floor(Terrain.py(b.s, z)).toInt()
        val tx0 = x0 / Terrain.TILE; val tx1 = x1 / Terrain.TILE; val ty0 = y0 / Terrain.TILE; val ty1 = y1 / Terrain.TILE
        if ((tx1 - tx0 + 1) * (ty1 - ty0 + 1) > maxTiles) return null
        val w = x1 - x0 + 1; val h = y1 - y0 + 1
        val e = FloatArray(w * h) { Float.NaN }
        var any = false
        for (ty in ty0..ty1) for (tx in tx0..tx1) {
            val t = tile(ctx, z, tx, ty, allowNet) ?: continue
            any = true
            val ox = tx * Terrain.TILE; val oy = ty * Terrain.TILE
            for (j in 0 until Terrain.TILE) {
                val gy = oy + j - y0
                if (gy < 0 || gy >= h) continue
                for (i in 0 until Terrain.TILE) {
                    val gx = ox + i - x0
                    if (gx < 0 || gx >= w) continue
                    e[gy * w + gx] = t[j * Terrain.TILE + i]
                }
            }
        }
        return if (any) ElevGrid(z, x0, y0, w, h, e) else null
    }

    /** Heights along [pts] from zoom-[z] tiles (null where a tile is missing). */
    fun heights(ctx: Context, pts: List<LL>, z: Int, allowNet: Boolean): List<Double?> {
        if (pts.isEmpty()) return emptyList()
        val b = RGeo.BBox.of(pts.map { it.lat to it.lon }) ?: return pts.map { null }
        val g = grid(ctx, b.pad(60.0), z, allowNet) ?: return pts.map { null }
        return pts.map { g.at(it.lat, it.lon) }
    }
}
