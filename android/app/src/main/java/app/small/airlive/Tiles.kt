package app.small.airlive

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.ImageBitmap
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

/** Loads, caches and hands out OSM tiles. [version] goes up when a tile arrives, so only the map redraws. */
class TileStore(ctx: Context) {
    val version = mutableIntStateOf(0)
    private val mem = LruCache<String, ImageBitmap>(64)
    private val dir = File(ctx.cacheDir, "tiles")
    private val pending = HashSet<String>()
    private val failed = HashMap<String, Long>()
    private val net = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    init {
        // tiles not looked at for 30 days are dropped; recently viewed ones stay for at least 7 days (the policy)
        net.execute {
            val old = System.currentTimeMillis() - 30L * 24 * 3600_000
            dir.walkBottomUp().forEach { if (it.isFile && it.lastModified() < old) it.delete() }
        }
    }

    /** The tile if it is ready, otherwise null (and it is fetched once, from the cache or the server). Main thread only. */
    fun get(z: Int, x: Int, y: Int): ImageBitmap? {
        val n = 1 shl z
        if (y !in 0 until n) return null
        val xx = ((x % n) + n) % n
        val key = "$z/$xx/$y"
        mem.get(key)?.let { return it }
        if (key in pending) return null
        failed[key]?.let { if (System.currentTimeMillis() - it < 60_000) return null }
        pending += key
        net.execute { load(key) }
        return null
    }

    private fun load(key: String) {
        val f = File(dir, "$key.png")
        val now = System.currentTimeMillis()
        var bytes: ByteArray? = null
        if (f.exists() && now - f.lastModified() < KEEP_MS) bytes = try { f.readBytes() } catch (_: Exception) { null }
        if (bytes == null) {
            bytes = fetch(key)
            if (bytes != null) {
                try {
                    f.parentFile?.mkdirs()
                    val tmp = File(f.path + ".tmp")
                    tmp.writeBytes(bytes)
                    tmp.renameTo(f)
                } catch (_: Exception) {}
            } else if (f.exists()) {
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
