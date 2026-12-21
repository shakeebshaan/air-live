package app.small.airlive

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.mapsforge.core.model.Tile
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.labels.TileBasedLabelStore
import org.mapsforge.map.layer.renderer.DatabaseRenderer
import org.mapsforge.map.layer.renderer.RendererJob
import org.mapsforge.map.model.DisplayModel
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes
import org.mapsforge.map.rendertheme.rule.RenderThemeFuture

/*
 * 4.10 D24 Android glue: the region list and the download (HttpURLConnection, resumable with Range), the file check, the
 * pack kept in filesDir/mappack (pack.txt names it), and the renderer that draws tiles from it with Mapsforge for
 * Tiles.kt. Every request is made on a tap: the list of one folder, or the one region file.
 */
internal object MapPackWork {
    private const val META = "pack.txt"
    private const val PART = "next.part"
    private const val PART_INFO = "next.txt"

    private var app: Context? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val list = Executors.newSingleThreadExecutor { r -> Thread(r, "mappack-list").apply { isDaemon = true } }
    private val dl = Executors.newSingleThreadExecutor { r -> Thread(r, "mappack-dl").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var cancel = false
    @Volatile private var running = false
    @Volatile private var meta: PackMeta? = null
    private var renderer: PackRenderer? = null

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext ?: ctx
        list.execute {
            val m = try { File(dir() ?: return@execute, META).takeIf { it.exists() }?.readText()?.let { PackMeta.parse(it) } } catch (_: Exception) { null }
            val f = m?.let { pm -> dir()?.let { File(it, pm.file) } }
            meta = m?.takeIf { f?.exists() == true }
            val free = dir()?.usableSpace
            Out.set { it.copy(mappack = it.mappack.copy(ready = true, pack = meta, free = free)) }
            main.post { apply(Out.on(MapPack.ON)) }
        }
    }

    private fun dir(): File? = app?.let { File(it.filesDir, "mappack").apply { mkdirs() } }

    fun cmd(c: MapPackCmd) {
        when (c) {
            is MapPackCmd.Browse -> browse(c.path)
            is MapPackCmd.Pick -> Out.set { it.copy(mappack = it.mappack.copy(browse = it.mappack.browse.copy(picked = c.region), free = dir()?.usableSpace)) }
            is MapPackCmd.Download -> download(c.region)
            MapPackCmd.Cancel -> cancel = true
            MapPackCmd.Remove -> remove(deleteFiles = true)
            MapPackCmd.Cleared -> remove(deleteFiles = false)
        }
    }

    /** Draw the map from the pack while [on] and a pack is kept; otherwise the maps go back to the online map. Main thread. */
    fun apply(on: Boolean) {
        val m = meta
        val f = m?.let { pm -> dir()?.let { File(it, pm.file) } }
        val ctx = app
        if (on && m != null && f != null && f.exists() && ctx != null) {
            if (renderer?.id != m.id) {
                renderer?.close()
                renderer = PackRenderer(ctx, f, m)
            }
            OfflineTiles.pack = renderer
        } else {
            OfflineTiles.pack = null
        }
    }

    private fun browse(path: String) {
        Out.set { it.copy(mappack = it.mappack.copy(browse = PackBrowse(path, null, loading = true))) }
        list.execute {
            var items: List<PackRegion>? = null
            var why: String? = null
            for (base in listOf(MapPack.MIRROR, MapPack.ORIGIN)) {
                val r = get(base + path)
                if (r != null) { items = MapPack.parseListing(r, path); break }
                why = "the region list could not be read (no connection, or the server did not answer)"
            }
            Out.set { st ->
                // a later browse (another folder) wins
                if (st.mappack.browse.path != path) st
                else st.copy(mappack = st.mappack.copy(browse = PackBrowse(path, items, loading = false, failed = if (items == null) why else null)))
            }
        }
    }

    private fun get(url: String): String? {
        // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
        if (!NetGate.note("Offline map list", url, "GET", "User-Agent header: the app's name and its project page")) return null
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", TileStore.USER_AGENT)
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            if (c.responseCode == 200) c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } else null
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    private fun download(r: PackRegion) {
        if (running || r.folder) return
        val d = dir() ?: return
        val free = d.usableSpace
        val have = File(d, PART).takeIf { File(d, PART_INFO).takeIf { i -> i.exists() }?.readText()?.trim() == r.path }?.length() ?: 0L
        if (!MapPack.spaceOk(r.bytes?.let { it - have }, free)) {
            Out.set { it.copy(mappack = it.mappack.copy(free = free, job = PackJob(r, 0, r.bytes, failed = "not enough free space on this phone (${MapPack.size(free)} free)"))) }
            return
        }
        running = true
        cancel = false
        Out.set { it.copy(mappack = it.mappack.copy(free = free, job = PackJob(r, have, r.bytes), browse = it.mappack.browse.copy(picked = null))) }
        dl.execute {
            try { run(d, r) } finally { running = false }
        }
    }

    private fun run(d: File, r: PackRegion) {
        val part = File(d, PART)
        val info = File(d, PART_INFO)
        // a half file of another region is dropped
        if (!info.exists() || info.readText().trim() != r.path) { part.delete(); info.writeText(r.path) }
        var total: Long? = r.bytes
        var why: String? = null
        var done = false
        for (base in listOf(MapPack.MIRROR, MapPack.ORIGIN)) {
            if (cancel) break
            val res = fetch(base + r.path, part, r) { t -> total = t }
            if (res == null) { done = true; break }
            why = res
            if (res == STOPPED) break
        }
        if (cancel || why == STOPPED) {
            Out.set { it.copy(mappack = it.mappack.copy(job = null)) }
            return
        }
        if (!done) {
            Out.set { it.copy(mappack = it.mappack.copy(job = PackJob(r, part.length(), total, failed = why))) }
            return
        }
        Out.set { it.copy(mappack = it.mappack.copy(job = PackJob(r, part.length(), total, checking = true))) }
        val head = try { RandomAccessFile(part, "r").use { f -> ByteArray(minOf(256L, f.length()).toInt()).also { f.readFully(it) } } } catch (_: Exception) { ByteArray(0) }
        val h = MapPack.header(head)
        if (!MapPack.whole(h, part.length())) {
            part.delete(); info.delete()
            Out.set { it.copy(mappack = it.mappack.copy(job = PackJob(r, 0, total, failed = if (h == null) "the file is not a map file" else "the file is not whole; try again"))) }
            return
        }
        val now = System.currentTimeMillis()
        val name = MapPack.fileName(r.path)
        val m = PackMeta(name, r.path, r.name, part.length(), h!!.mapDate, now, h.box, h.version)
        // swap on the main thread: the old pack stops drawing before its file goes
        main.post {
            renderer?.close()
            renderer = null
            OfflineTiles.pack = null
            Engine.peek()?.tiles?.dropPack()
            list.execute {
                meta?.let { old -> if (old.file != name) File(d, old.file).delete() }
                val target = File(d, name)
                target.delete()
                val ok = part.renameTo(target)
                info.delete()
                if (ok) {
                    try { File(d, "$META.tmp").apply { writeText(m.lines()) }.renameTo(File(d, META)) } catch (_: Exception) {}
                    meta = m
                    Out.set { it.copy(mappack = it.mappack.copy(pack = m, job = null, free = d.usableSpace)) }
                    main.post {
                        if (!Out.on(MapPack.ON)) Out.setPref(MapPack.ON, "1")
                        apply(true)
                    }
                } else {
                    Out.set { it.copy(mappack = it.mappack.copy(job = PackJob(r, 0, total, failed = "the file could not be kept"))) }
                }
            }
        }
    }

    private const val STOPPED = "stopped"

    /** Fetches [url] into [part] (going on from its length); null = the whole file is there, else why not. */
    private fun fetch(url: String, part: File, r: PackRegion, setTotal: (Long?) -> Unit): String? {
        var c: HttpURLConnection? = null
        try {
            val from = MapPack.rangeFrom(part.length(), r.bytes?.let { it + 64 * 1024 * 1024 })
            if (from == 0L && part.length() > 0) part.delete()
            // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
            if (!NetGate.note("Offline map download", url, "GET", "User-Agent header: the app's name and its project page" + if (from > 0) "; Range header: bytes=$from-" else "")) return NetGate.OFF_WORDS
            c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", TileStore.USER_AGENT)
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            val code = c.responseCode
            val range = c.getHeaderField("Content-Range")
            val total = MapPack.totalOf(code, range, c.contentLengthLong, from)
            if (total != null) setTotal(total)
            val append = when (val rep = MapPack.reply(code, range, from)) {
                PackReply.Append -> true
                PackReply.Restart -> false
                PackReply.Complete -> return null
                is PackReply.Fail -> return rep.why
            }
            var done = if (append) from else 0L
            var last = 0L
            c.inputStream.use { inp ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel) return STOPPED
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - last > 500) {
                            last = now
                            val d0 = done
                            Out.set { it.copy(mappack = it.mappack.copy(job = PackJob(r, d0, total ?: r.bytes))) }
                        }
                    }
                }
            }
            return if (total == null || done == total) null else "the download ended early; tap Download to go on"
        } catch (_: Exception) {
            return "the connection dropped; tap Download to go on from where it stopped"
        } finally {
            c?.disconnect()
        }
    }

    /** Deletes the pack (and a half download) and its drawn tiles; [deleteFiles] = false when Delete all data already did. */
    private fun remove(deleteFiles: Boolean) {
        cancel = true
        val d = if (deleteFiles) dir() else null
        main.post {
            renderer?.close()
            renderer = null
            OfflineTiles.pack = null
            Engine.peek()?.tiles?.dropPack()
            if (Out.on(MapPack.ON)) Out.setPref(MapPack.ON, null)
            meta = null
            list.execute {
                d?.listFiles()?.forEach { it.delete() }
                Out.set { it.copy(mappack = MapPackUi(ready = true, free = dir()?.usableSpace)) }
            }
        }
    }
}

/**
 * Draws 256-pixel tiles from one region file with Mapsforge's renderer and its default theme (labels on, drawn on each tile).
 * One tile at a time; [close] stops it for good (a tile asked after that is not drawn).
 */
internal class PackRenderer(private val ctx: Context, private val file: File, meta: PackMeta) : PackTiles {
    override val id: String = meta.id
    override val box: PackBox = meta.box

    private var store: MapFile? = null
    private var renderer: DatabaseRenderer? = null
    private var theme: RenderThemeFuture? = null
    private val model by lazy { DisplayModel().apply { setFixedTileSize(TILE) } }
    private var closed = false

    @Synchronized
    override fun render(z: Int, x: Int, y: Int): ImageBitmap? {
        if (closed) return null
        return try {
            if (renderer == null) open()
            val job = RendererJob(Tile(x, y, z.toByte(), TILE), store, theme, model, 1f, false, false)
            val tb = renderer?.executeJob(job) ?: return null
            val out = AndroidGraphicFactory.getBitmap(tb).copy(Bitmap.Config.ARGB_8888, false)
            tb.decrementRefCount()
            out?.asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    private fun open() {
        synchronized(PackRenderer::class.java) {
            if (!factory) {
                AndroidGraphicFactory.createInstance(ctx.applicationContext ?: ctx)
                // text and symbols at the size of the online map's tiles (256 pixels drawn at 256 pixels), a touch larger
                DisplayModel.setDeviceScaleFactor(SCALE)
                factory = true
            }
        }
        val s = MapFile(file)
        val cache = InMemoryTileCache(2)
        store = s
        renderer = DatabaseRenderer(s, AndroidGraphicFactory.INSTANCE, cache, TileBasedLabelStore(cache.capacityFirstLevel), true, true, null)
        theme = RenderThemeFuture(AndroidGraphicFactory.INSTANCE, MapsforgeThemes.DEFAULT, model).also { it.run() }
    }

    @Synchronized
    fun close() {
        closed = true
        try { theme?.decrementRefCount() } catch (_: Throwable) {}
        try { store?.close() } catch (_: Throwable) {}
        store = null
        renderer = null
        theme = null
    }

    private companion object {
        const val TILE = 256
        const val SCALE = 1.25f
        @Volatile var factory = false
    }
}
