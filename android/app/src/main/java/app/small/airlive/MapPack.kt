package app.small.airlive

import android.content.Context
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/*
 * Air Live 4.10 "Your day in context", fork M (MapPack): D24 the offline map pack. One region's map file, downloaded once on
 * a tap and kept on the phone. While it is on, the map under a recorded route and under the day's trail is drawn on the
 * phone from it (Tiles.kt asks the pack, never a map server, wherever the pack covers the view; outside it the plain grid).
 * Only the region list (fetched on a tap) and the one download are requests.
 *
 * The route, checked 11 Dec 2026:
 * - Library: Mapsforge 0.25.0 (github.com/mapsforge/mapsforge; GNU LGPL 3, COPYING.LESSER in its repository, the POM's
 *   licence "GNU Lesser GPL"), with the SVG reader it uses, androidsvg 1.4 (Apache 2.0). It reads the region file and draws
 *   256-pixel tiles with its own default theme; Air Live draws those tiles in its own map (ClearMap.kt).
 * - Region files: the Mapsforge project's download server, download.mapsforge.org (its page, read 11 Dec 2026): prebuilt
 *   maps by continent, country and region, "All map data © OpenStreetMap contributors ... licensed under the Open Data
 *   Commons Open Database License (ODbL)". The page marks the project's own server "not suitable for mass downloads" and
 *   lists a fast mirror at the Esslingen University of Applied Sciences: Air Live asks the mirror first and the project's
 *   server only if the mirror fails, one list per browse and one file per tap, never tiles in bulk. OpenStreetMap's own
 *   tile server is never used for this (its tile policy forbids offline downloads and prefetching).
 * Logic here is plain Kotlin (JVM-tested in MapPackTest); the downloads and the drawing are in MapPackAndroid.kt.
 */

/**
 * One entry of the region list: a folder (a continent or a country) or a region file. [path] is relative to the maps
 * folder ("asia/" or "asia/example-zone.map"); [bytes] is the size the server lists (rounded by the server), null for a
 * folder.
 */
data class PackRegion(val path: String, val name: String, val bytes: Long?, val folder: Boolean)

/** A pack's area, in degrees. */
data class PackBox(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double) {
    /** True when the web-map tile (z, x, y) overlaps the box at all (its edges included). */
    fun touchesTile(z: Int, x: Int, y: Int): Boolean {
        val n = 1 shl z
        if (y !in 0 until n) return false
        val xx = ((x % n) + n) % n
        val west = Mercator.lon(xx * Mercator.TILE, z.toDouble())
        val east = Mercator.lon((xx + 1) * Mercator.TILE, z.toDouble())
        val north = Mercator.lat(y * Mercator.TILE, z.toDouble())
        val south = Mercator.lat((y + 1) * Mercator.TILE, z.toDouble())
        return touches(south, west, north, east)
    }

    /** True when the area from ([south], [west]) to ([north], [east]) overlaps the box. */
    fun touches(south: Double, west: Double, north: Double, east: Double): Boolean =
        south <= maxLat && north >= minLat && west <= maxLon && east >= minLon

    /** "8.1° N to 20.4° N, 72.6° E to 80.4° E". */
    fun words(): String = "${deg(minLat, "N", "S")} to ${deg(maxLat, "N", "S")}, ${deg(minLon, "E", "W")} to ${deg(maxLon, "E", "W")}"

    private fun deg(v: Double, pos: String, neg: String): String =
        String.format(Locale.US, "%.1f° %s", kotlin.math.abs(v), if (v >= 0) pos else neg)
}

/** A region file's header (the Mapsforge binary map format, versions 3 to 5): enough to check the file and know its area. */
data class PackHeader(val version: Int, val fileBytes: Long, val mapDate: Long, val box: PackBox, val tileSize: Int)

/** The pack kept on the phone: its file in filesDir/mappack, where it came from and the area it covers. */
data class PackMeta(
    val file: String, val path: String, val name: String, val bytes: Long, val mapDate: Long, val gotAt: Long, val box: PackBox,
    val version: Int,
) {
    /** Names this pack in the drawn-tile cache (a new download of any region gets a new id). */
    val id: String get() = "${file.substringBefore('.')}-$gotAt"

    fun lines(): String = buildString {
        append("file=").append(file).append('\n')
        append("path=").append(path).append('\n')
        append("name=").append(name).append('\n')
        append("bytes=").append(bytes).append('\n')
        append("mapDate=").append(mapDate).append('\n')
        append("gotAt=").append(gotAt).append('\n')
        append("box=").append(listOf(box.minLat, box.minLon, box.maxLat, box.maxLon).joinToString(",")).append('\n')
        append("version=").append(version).append('\n')
    }

    companion object {
        fun parse(text: String): PackMeta? {
            val m = text.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
            return try {
                val b = m.getValue("box").split(',').map { it.toDouble() }
                if (b.size != 4) return null
                PackMeta(
                    m.getValue("file"), m.getValue("path"), m.getValue("name"), m.getValue("bytes").toLong(), m.getValue("mapDate").toLong(),
                    m.getValue("gotAt").toLong(), PackBox(b[0], b[1], b[2], b[3]), m["version"]?.toIntOrNull() ?: 5,
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** A download running, being checked, or stopped with the reason in [failed]. */
data class PackJob(val region: PackRegion, val done: Long, val total: Long?, val failed: String? = null, val checking: Boolean = false)

/** The region list as browsed now: the folder [path] ("" = the continents), its entries once read, a region picked. */
data class PackBrowse(
    val path: String = "", val items: List<PackRegion>? = null, val loading: Boolean = false, val failed: String? = null,
    val picked: PackRegion? = null,
)

data class MapPackUi(
    val ready: Boolean = false,
    /** The pack kept on the phone, or null. */
    val pack: PackMeta? = null,
    /** A download running or stopped (the old pack keeps working until a new one is complete and checked). */
    val job: PackJob? = null,
    val browse: PackBrowse = PackBrowse(),
    /** Free space on the phone when last checked (bytes; null = not checked). */
    val free: Long? = null,
)

sealed interface MapPackCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/mappack: drop this part's live state. */
    data object Cleared : MapPackCmd
    /** Read the list of one folder ("" = the continents) from the server (only on this tap). */
    data class Browse(val path: String) : MapPackCmd
    /** A region picked (its size and the Download button show), or null to put it back. */
    data class Pick(val region: PackRegion?) : MapPackCmd
    data class Download(val region: PackRegion) : MapPackCmd
    /** Stop the download; what came so far is kept so it can go on later. */
    data object Cancel : MapPackCmd
    /** Delete the pack, a half download and the drawn tiles. */
    data object Remove : MapPackCmd
}

/** Where a map tile comes from. */
enum class TileSrc { ONLINE, PACK, GRID }

/** What to do with the server's reply to a download that asked from byte `from`. */
sealed interface PackReply {
    /** 206 from the byte asked: add to what is there. */
    data object Append : PackReply
    /** 200 (the whole file): start again from byte 0. */
    data object Restart : PackReply
    /** 416 with the half file already the whole size: nothing left to fetch. */
    data object Complete : PackReply
    data class Fail(val why: String) : PackReply
}

object MapPack {
    private const val MB = 1024L * 1024
    /** The switch: draw the map from the pack (on by itself when a pack is downloaded). */
    const val ON = "d24.on"
    /** The Esslingen mirror the download page names as fast. */
    const val MIRROR = "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/v5/"
    /** The project's own server (used only when the mirror fails). */
    const val ORIGIN = "https://download.mapsforge.org/maps/v5/"
    /** Above this size the download asks twice (a large file on mobile data). */
    const val BIG = 200L * MB
    /** The first bytes of every Mapsforge map file. */
    const val MAGIC = "mapsforge binary OSM"
    /** Room left free on the phone beyond the file itself. */
    const val SPARE = 100L * MB
    const val ATTRIBUTION = "Map data © OpenStreetMap contributors (ODbL), prebuilt by the Mapsforge project."

    /**
     * The entries of one folder's listing page (an Apache index, as a table or as plain lines): folders and ".map" files,
     * each with the size the page shows. [folder] is the listing's own path ("" or "asia/"), added in front of each entry.
     * Links up, sort links and other files are left out.
     */
    fun parseListing(html: String, folder: String): List<PackRegion> {
        val out = ArrayList<PackRegion>()
        val seen = HashSet<String>()
        val link = Regex("""<a\s+href="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        val all = link.findAll(html).toList()
        for ((i, m) in all.withIndex()) {
            val href = m.groupValues[1]
            if (href.startsWith("?") || href.startsWith("/") || href.startsWith("#") || href.contains("://") || href.startsWith("..")) continue
            val name = href.removePrefix("./")
            val isFolder = name.endsWith("/")
            if (!isFolder && !name.endsWith(".map")) continue
            if (name.count { it == '/' } > (if (isFolder) 1 else 0)) continue
            if (!seen.add(name)) continue
            // the text after this link up to the next link: the date and the size
            val end = if (i + 1 < all.size) all[i + 1].range.first else html.length
            val tail = html.substring(m.range.last + 1, end).replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ")
            val size = tail.trim().split(Regex("\\s+")).lastOrNull { it.matches(Regex("[0-9.]+[KMGT]?|-")) }
            out += PackRegion(folder + name, pretty(name), if (isFolder) null else size?.let { parseSize(it) }, isFolder)
        }
        return out.sortedWith(compareBy({ !it.folder }, { it.name }))
    }

    /** An Apache listing size ("136M", "1.5G", "512K", "870") in bytes; null for "-" or anything else. */
    fun parseSize(s: String): Long? {
        val t = s.trim()
        if (t.isEmpty() || t == "-") return null
        val unit = t.last()
        val mult = when (unit) { 'K' -> 1024.0; 'M' -> 1024.0 * 1024; 'G' -> 1024.0 * 1024 * 1024; 'T' -> 1024.0 * 1024 * 1024 * 1024; else -> 1.0 }
        val num = (if (unit.isLetter()) t.dropLast(1) else t).toDoubleOrNull() ?: return null
        return (num * mult).roundToLong()
    }

    /** "example-zone.map" -> "Example zone"; "north-america/" -> "North america"; two-letter names in capitals ("US"). */
    fun pretty(name: String): String {
        val base = name.removeSuffix("/").removeSuffix(".map").replace('-', ' ').replace('_', ' ').trim()
        if (base.length <= 2) return base.uppercase(Locale.UK)
        return base.replaceFirstChar { it.titlecase(Locale.UK) }
    }

    /** The folders from the top to [path] ("asia/example-land/" -> ["" to "All regions", "asia/" to "Asia", "asia/example-land/" to "Example land"]). */
    fun crumbs(path: String): List<Pair<String, String>> {
        val out = arrayListOf("" to "All regions")
        var acc = ""
        for (p in path.split('/').filter { it.isNotEmpty() }) { acc += "$p/"; out += acc to pretty(p) }
        return out
    }

    /** The folder above [path] ("asia/example-land/" -> "asia/"; "asia/" -> ""). */
    fun up(path: String): String = path.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    /** The header at the start of a region file, or null when it is not a Mapsforge map (or is cut short). */
    fun header(b: ByteArray): PackHeader? {
        if (b.size < 62) return null
        if (String(b, 0, 20, Charsets.US_ASCII) != MAGIC) return null
        val version = int(b, 24)
        if (version !in 3..5) return null
        val size = long(b, 28)
        val date = long(b, 36)
        val box = PackBox(int(b, 44) / 1e6, int(b, 48) / 1e6, int(b, 52) / 1e6, int(b, 56) / 1e6)
        val tile = ((b[60].toInt() and 0xFF) shl 8) or (b[61].toInt() and 0xFF)
        if (size <= 0 || tile <= 0) return null
        if (box.minLat < -90 || box.maxLat > 90 || box.minLon < -180 || box.maxLon > 180 || box.minLat >= box.maxLat || box.minLon >= box.maxLon) return null
        return PackHeader(version, size, date, box, tile)
    }

    /** The checked file is whole: its header is good and its length is the length the header gives. */
    fun whole(h: PackHeader?, length: Long): Boolean = h != null && h.fileBytes == length

    /** The byte a download asks from: what the half file holds, or 0 when it holds more than the whole file. */
    fun rangeFrom(partLen: Long, total: Long?): Long = if (total != null && partLen > total) 0L else partLen

    /** What to do with the reply ([code], its Content-Range header) to a download that asked from byte [from]. */
    fun reply(code: Int, contentRange: String?, from: Long): PackReply = when (code) {
        206 -> {
            val start = contentRange?.let { Regex("""bytes\s+(\d+)-""").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            if (start == null || start != from) PackReply.Fail("the server sent a different part of the file") else PackReply.Append
        }
        200 -> PackReply.Restart
        416 -> {
            val total = contentRange?.let { Regex("""\*/(\d+)""").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            if (total != null && total == from) PackReply.Complete else PackReply.Restart
        }
        404, 410 -> PackReply.Fail("the region file is no longer on the server")
        else -> PackReply.Fail("the server answered $code")
    }

    /** The whole file's length from a reply: the "/total" of a 206 Content-Range, else the Content-Length of a 200. */
    fun totalOf(code: Int, contentRange: String?, contentLength: Long, from: Long): Long? = when (code) {
        206 -> contentRange?.let { Regex("""/(\d+)""").find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: contentLength.takeIf { it >= 0 }?.let { it + from }
        200 -> contentLength.takeIf { it >= 0 }
        else -> null
    }

    /** Room for a file of [need] bytes with [SPARE] left over, on a phone with [free] bytes free. */
    fun spaceOk(need: Long?, free: Long): Boolean = free - (need ?: 0L) >= SPARE

    /**
     * Where the map takes tile (z, x, y): the plain grid when the Street map switch is off, the online map when no pack is on,
     * the pack where it covers the tile, and the plain grid outside it (never the online map while a pack is on).
     */
    fun source(streetMap: Boolean, pack: PackBox?, z: Int, x: Int, y: Int): TileSrc = when {
        !streetMap -> TileSrc.GRID
        pack == null -> TileSrc.ONLINE
        pack.touchesTile(z, x, y) -> TileSrc.PACK
        else -> TileSrc.GRID
    }

    /** "316 MB", "1.5 GB", "4.2 MB", "870 KB". */
    fun size(bytes: Long): String {
        val mb = bytes / MB.toDouble()
        return when {
            bytes < MB -> "${max(1L, (bytes / 1024.0).roundToLong())} KB"
            mb < 10 -> String.format(Locale.US, "%.1f MB", mb)
            mb < 1024 -> "${mb.roundToLong()} MB"
            else -> String.format(Locale.US, "%.1f GB", mb / 1024)
        }
    }

    /** "120 MB of 316 MB" (or "120 MB" when the whole size is not known). */
    fun progress(done: Long, total: Long?): String = if (total != null && total > 0) "${size(done)} of ${size(total)}" else size(done)

    /** The share done, 0 to 1 (0 when the whole size is not known). */
    fun fraction(done: Long, total: Long?): Float = if (total != null && total > 0) (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat() else 0f

    /** The line under "Offline map" in Record a route. */
    fun rowWords(ui: MapPackUi, on: Boolean): String {
        val job = ui.job
        val p = ui.pack
        return when {
            job != null && job.failed == null -> if (job.checking) "Checking the downloaded file" else "Downloading ${job.region.name} · " +
                (if (job.total != null) "${(fraction(job.done, job.total) * 100).toInt()} %" else size(job.done))
            p != null && on -> "On · ${p.name} · drawn on this phone, no map server asked"
            p != null -> "Off · ${p.name} kept on this phone (${size(p.bytes)})"
            job?.failed != null -> "Download stopped: ${job.failed}"
            else -> "Download one region so the map works with no signal"
        }
    }

    /** The local file name of a region file ([path] "asia/example-zone.map" -> "example-zone.map"). */
    fun fileName(path: String): String = path.substringAfterLast('/').ifEmpty { "pack.map" }

    private fun int(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun long(b: ByteArray, at: Int): Long = (int(b, at).toLong() shl 32) or (int(b, at + 4).toLong() and 0xFFFFFFFFL)
}

object MapPackText {
    const val PRIVACY = "Offline map (4.10): the region map file you choose is downloaded once, on your tap, from the Mapsforge " +
        "project's download mirror (the server sees the file asked for and your connection's address, nothing else; the region " +
        "list is read the same way, only when you open it), and kept on this phone in Air Live's own folder until you remove it " +
        "or use Delete all history. While the offline map is on, the map under your routes and the day's trail is drawn on this phone " +
        "from that file and no map server is asked for tiles; drawn tiles are kept in the phone's cache. Map data © " +
        "OpenStreetMap contributors (ODbL)."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "The offline map pack" to "a map tool",
    )
    val NUMS: List<Num> = emptyList()
}

object MapPackPart : OutPart {
    override fun init(app: Context) {
        MapPackWork.init(app)
    }

    override fun cmd(c: OutCmd) {
        when {
            c is OutCmd.MapPack -> MapPackWork.cmd(c.c)
            // the switch is stored by Out before the parts hear it
            c is OutCmd.Switch && c.key == MapPack.ON -> MapPackWork.apply(c.on)
        }
    }
}
