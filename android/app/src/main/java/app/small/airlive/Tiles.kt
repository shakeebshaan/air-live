package app.small.airlive

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/*
 * Air Live 3.0 D1: the map under the heart trail. Raster tiles from OpenStreetMap's own tile server (no key, no
 * account), drawn by Air Live itself, so no map library is added to the app. Its tile policy
 * (operations.osmfoundation.org/policies/tiles, read 7 Dec 2026) asks for: a distinct User-Agent naming the app,
 * attribution shown on the map, tiles cached at least 7 days, and no fetching of tiles the user is not looking at
 * (no prefetch, no offline download). This file does exactly that. The tile server sees only the map area viewed;
 * no heart rate, track or account goes with it. The no-map mode draws only the trail and needs no network.
 * 4.10 D24: an offline map pack ([OfflineTiles], MapPack.kt) replaces the tile server while it is on: its tiles are drawn on
 * the phone from one region file, and nothing is fetched for any part of the map.
 */

/** Web Mercator, the tile grid every web map uses: lon/lat to pixels at a (fractional) zoom. */
object Mercator {
    const val TILE = 256.0

    fun x(lon: Double, z: Double): Double = (lon + 180.0) / 360.0 * TILE * 2.0.pow(z)

    fun y(lat: Double, z: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * TILE * 2.0.pow(z)
    }

    fun lon(x: Double, z: Double): Double = x / (TILE * 2.0.pow(z)) * 360.0 - 180.0

    fun lat(y: Double, z: Double): Double {
        val n = PI - 2.0 * PI * y / (TILE * 2.0.pow(z))
        return Math.toDegrees(atan(0.5 * (exp(n) - exp(-n))))
    }

    /** The zoom (between [minZ] and [maxZ]) at which the box fits in w x h pixels, leaving [pad] pixels each side. */
    fun fit(minLat: Double, maxLat: Double, minLon: Double, maxLon: Double, w: Double, h: Double, pad: Double, minZ: Double = 3.0, maxZ: Double = 18.0): Double {
        val dx = x(maxLon, 0.0) - x(minLon, 0.0)
        val dy = y(minLat, 0.0) - y(maxLat, 0.0)
        val zx = if (dx > 1e-9) log2((w - 2 * pad).coerceAtLeast(1.0) / dx) else maxZ
        val zy = if (dy > 1e-9) log2((h - 2 * pad).coerceAtLeast(1.0) / dy) else maxZ
        return min(zx, zy).coerceIn(minZ, maxZ)
    }

    /** Metres per pixel at this latitude and zoom (for the scale bar). */
    fun metresPerPixel(lat: Double, z: Double): Double = 156_543.03392 * cos(Math.toRadians(lat)) / 2.0.pow(z)
}

/**
 * 4.10 D24: an offline map pack that draws its own tiles on the phone (MapPackAndroid's Mapsforge renderer; made-up tiles in
 * a render test). [render] runs on a worker thread; [instant] = cheap enough to draw on the calling thread (tests only).
 */
interface PackTiles {
    /** Names this pack in the drawn-tile cache (a new download gets a new id). */
    val id: String
    /** The pack's area: tiles outside it are never drawn from it, nor fetched from a map server. */
    val box: PackBox
    val instant: Boolean get() = false

    /** One 256-pixel tile, or null when it cannot be drawn. */
    fun render(z: Int, x: Int, y: Int): ImageBitmap?
}

/** 4.10 D24: the offline map pack the maps draw from now, or null (the online map, when Street map is on). Main thread. */
object OfflineTiles {
    var pack: PackTiles? by mutableStateOf(null)
}

/**
 * Loads, caches and hands out the map's tiles: OSM tiles, or (4.10 D24) while an offline map pack is on, the pack's own
 * tiles drawn on the phone and never a map server. [version] goes up when a tile arrives, so only the map redraws. [dir]
 * = the OSM tile cache (null = no disk cache, as in a render test); [packDir] = the cache of tiles drawn from a pack.
 */
class TileStore(private val dir: File?, private val packDir: File? = null) {
    constructor(ctx: Context) : this(File(ctx.cacheDir, "tiles"), File(ctx.cacheDir, "packtiles"))

    val version = mutableIntStateOf(0)
    private val mem = LruCache<String, ImageBitmap>(64)
    private val pending = HashSet<String>()
    private val failed = HashMap<String, Long>()
    private val net by lazy { Executors.newFixedThreadPool(2) { r -> Thread(r, "tiles").apply { isDaemon = true } } }
    // a pack's tiles are drawn one at a time, at low priority (each takes a fraction of a second of CPU)
    private val draw by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "packtiles").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val main = Handler(Looper.getMainLooper())

    init {
        // tiles not looked at for 30 days are dropped; recently viewed ones stay for at least 7 days (the policy)
        if (dir != null) net.execute {
            val old = System.currentTimeMillis() - 30L * 24 * 3600_000
            dir.walkBottomUp().forEach { if (it.isFile && it.lastModified() < old) it.delete() }
        }
    }

    /** The tile if it is ready, otherwise null (and it is fetched once, from the cache or the server). Main thread only.
     *  While an offline map pack is on, only the pack is asked: a tile outside its area stays empty. */
    fun get(z: Int, x: Int, y: Int): ImageBitmap? {
        val n = 1 shl z
        if (y !in 0 until n) return null
        val xx = ((x % n) + n) % n
        val p = OfflineTiles.pack
        if (p != null) return packTile(p, z, xx, y)
        val key = "$z/$xx/$y"
        mem.get(key)?.let { return it }
        if (key in pending) return null
        failed[key]?.let { if (System.currentTimeMillis() - it < 60_000) return null }
        pending += key
        net.execute { load(key) }
        return null
    }

    private fun packTile(p: PackTiles, z: Int, x: Int, y: Int): ImageBitmap? {
        // the pack where it covers the tile; outside it nothing (the plain grid), never a map server
        if (MapPack.source(true, p.box, z, x, y) != TileSrc.PACK) return null
        val key = "pack:${p.id}/$z/$x/$y"
        mem.get(key)?.let { return it }
        if (p.instant) return p.render(z, x, y)?.also { mem.put(key, it) }
        if (key in pending) return null
        failed[key]?.let { if (System.currentTimeMillis() - it < 60_000) return null }
        pending += key
        draw.execute { drawPack(p, key, z, x, y) }
        return null
    }

    private fun drawPack(p: PackTiles, key: String, z: Int, x: Int, y: Int) {
        val f = packDir?.let { File(it, "${p.id}/$z/$x/$y.png") }
        val kept = if (f != null && f.exists()) try { BitmapFactory.decodeFile(f.path)?.asImageBitmap() } catch (_: Exception) { null } else null
        val img: ImageBitmap? = kept ?: (try { p.render(z, x, y) } catch (_: Exception) { null })?.also { drawn ->
            if (f != null) try {
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                tmp.outputStream().use { o -> drawn.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o) }
                tmp.renameTo(f)
            } catch (_: Exception) {}
        }
        main.post {
            pending -= key
            if (img != null) {
                mem.put(key, img)
                failed -= key
                version.intValue++
            } else {
                failed[key] = System.currentTimeMillis()
            }
        }
    }

    /** Drops every tile drawn from a pack (the pack was removed or replaced): memory now, the disk cache off the main thread. */
    fun dropPack() {
        mem.snapshot().keys.filter { it.startsWith("pack:") }.forEach { mem.remove(it) }
        failed.keys.removeAll { it.startsWith("pack:") }
        packDir?.let { d -> net.execute { try { d.deleteRecursively() } catch (_: Exception) {} } }
        version.intValue++
    }

    private fun load(key: String) {
        val f = dir?.let { File(it, "$key.png") }
        val now = System.currentTimeMillis()
        var bytes: ByteArray? = null
        if (f != null && f.exists() && now - f.lastModified() < KEEP_MS) bytes = try { f.readBytes() } catch (_: Exception) { null }
        if (bytes == null) {
            bytes = fetch(key)
            if (bytes != null) {
                if (f != null) try {
                    f.parentFile?.mkdirs()
                    val tmp = File(f.path + ".tmp")
                    tmp.writeBytes(bytes)
                    tmp.renameTo(f)
                } catch (_: Exception) {}
            } else if (f != null && f.exists()) {
                bytes = try { f.readBytes() } catch (_: Exception) { null } // offline: an old tile is better than none
            }
        }
        val bmp = bytes?.let { try { BitmapFactory.decodeByteArray(it, 0, it.size) } catch (_: Exception) { null } }
        main.post {
            pending -= key
            if (bmp != null) {
                mem.put(key, bmp.asImageBitmap())
                failed -= key
                version.intValue++
            } else {
                failed[key] = System.currentTimeMillis()
            }
        }
    }

    private fun fetch(key: String): ByteArray? {
        // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
        if (!NetGate.note("Map tile", "https://tile.openstreetmap.org/$key.png", "GET", "User-Agent header: the app's name and its project page")) return null
        var c: HttpURLConnection? = null
        return try {
            c = URL("https://tile.openstreetmap.org/$key.png").openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    companion object {
        const val USER_AGENT = "AirLive/3.0 (Android; open-source heart-rate app; +https://github.com/shakeebshaan/air-live)"
        const val ATTRIBUTION = "© OpenStreetMap contributors"
        private const val KEEP_MS = 7L * 24 * 3600_000

        /** Whole tiles (z, x, y) covering a view w x h pixels whose top-left is at world pixel (left, top) at zoom [z]. */
        fun cover(z: Int, left: Double, top: Double, w: Double, h: Double): List<Triple<Int, Int, Int>> {
            val n = 1 shl z
            val x0 = kotlin.math.floor(left / TILE).toInt()
            val y0 = max(0, kotlin.math.floor(top / TILE).toInt())
            val x1 = kotlin.math.floor((left + w - 0.001) / TILE).toInt()
            val y1 = min(n - 1, kotlin.math.floor((top + h - 0.001) / TILE).toInt())
            val out = ArrayList<Triple<Int, Int, Int>>()
            for (ty in y0..y1) for (tx in x0..x1) out += Triple(z, tx, ty)
            return out
        }

        private const val TILE = Mercator.TILE
    }
}
