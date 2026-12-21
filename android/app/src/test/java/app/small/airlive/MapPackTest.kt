package app.small.airlive

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.10 fork M (D24 the offline map pack): the region list parser, sizes and names, the map file's header check, the download
 * replies (resume, restart, complete, fail), free space, the area a pack covers, where each map tile comes from, and the
 * words under "Offline map". Every listing, header and area is made up (open sea or a made-up grid).
 */
class MapPackTest {
    /** A made-up folder listing in the table form the mirror serves. */
    private val table = """
        <html><body><h1>Index of /maps/v5/westland</h1><table>
        <tr><th><a href="?C=N;O=D">Name</a></th><th><a href="?C=M;O=A">Last modified</a></th><th><a href="?C=S;O=A">Size</a></th></tr>
        <tr><td><a href="/maps/v5/">Parent Directory</a></td><td>&nbsp;</td><td align="right">  - </td></tr>
        <tr><td><a href="north-sample.map">north-sample.map</a></td><td align="right">2026-09-25 17:35  </td><td align="right">136M</td></tr>
        <tr><td><a href="isles.map">isles.map</a></td><td align="right">2026-09-25 18:28  </td><td align="right"> 45M</td></tr>
        <tr><td><a href="eastmark/">eastmark/</a></td><td align="right">2026-11-18 13:27  </td><td align="right">  - </td></tr>
        <tr><td><a href="big-plain.map">big-plain.map</a></td><td align="right">2026-09-28 20:13  </td><td align="right">1.5G</td></tr>
        <tr><td><a href="big-plain.poly">big-plain.poly</a></td><td align="right">2026-09-28 20:13  </td><td align="right">4.0K</td></tr>
        <tr><td><a href="https://example.org/elsewhere.map">elsewhere</a></td><td align="right">2026-09-28 20:13  </td><td align="right">1M</td></tr>
        </table></body></html>
    """.trimIndent()

    /** The same kind of folder in the plain-lines form some mirrors serve. */
    private val pre = """
        <pre><a href="?C=N;O=D">Name</a>  <a href="?C=M;O=A">Last modified</a>  <a href="?C=S;O=A">Size</a>
        <a href="../">Parent Directory</a>                         -
        <a href="us/">us/</a>                  2026-11-18 13:27    -
        <a href="tiny.map">tiny.map</a>            2026-07-19 02:20  870
        <a href="south-zone.map">south-zone.map</a>      2026-07-19 03:38  520M
        </pre>
    """.trimIndent()

    @Test fun listingTableKeepsFoldersAndMapFilesWithTheirSizes() {
        val r = MapPack.parseListing(table, "westland/")
        assertEquals(listOf("westland/eastmark/", "westland/big-plain.map", "westland/isles.map", "westland/north-sample.map"), r.map { it.path })
        val folder = r.first()
        assertTrue(folder.folder)
        assertNull(folder.bytes)
        assertEquals("Eastmark", folder.name)
        val north = r.single { it.path.endsWith("north-sample.map") }
        assertEquals("North sample", north.name)
        assertEquals(136L * 1024 * 1024, north.bytes)
        assertEquals((1.5 * 1024 * 1024 * 1024).toLong(), r.single { it.name == "Big plain" }.bytes)
        assertEquals(45L * 1024 * 1024, r.single { it.name == "Isles" }.bytes)
    }

    @Test fun listingInPlainLinesWorksToo() {
        val r = MapPack.parseListing(pre, "")
        assertEquals(listOf("us/", "south-zone.map", "tiny.map"), r.map { it.path })
        assertEquals("US", r[0].name)
        assertEquals(520L * 1024 * 1024, r[1].bytes)
        assertEquals(870L, r[2].bytes)
    }

    @Test fun listingWithNothingUsableIsEmpty() {
        assertTrue(MapPack.parseListing("<html><body>Not found</body></html>", "").isEmpty())
        assertTrue(MapPack.parseListing("<a href=\"../\">up</a><a href=\"a/b/\">deep</a><a href=\"notes.txt\">notes</a>", "").isEmpty())
    }

    @Test fun sizesFromTheListing() {
        assertEquals(136L * 1024 * 1024, MapPack.parseSize("136M"))
        assertEquals(512L * 1024, MapPack.parseSize("512K"))
        assertEquals(870L, MapPack.parseSize("870"))
        assertEquals(2L * 1024 * 1024 * 1024 * 1024, MapPack.parseSize("2T"))
        assertNull(MapPack.parseSize("-"))
        assertNull(MapPack.parseSize(""))
        assertNull(MapPack.parseSize("big"))
    }

    @Test fun namesAndTheWayBack() {
        assertEquals("North america", MapPack.pretty("north-america/"))
        assertEquals("Example zone", MapPack.pretty("example-zone.map"))
        assertEquals("UK", MapPack.pretty("uk/"))
        assertEquals(listOf("" to "All regions", "westland/" to "Westland", "westland/eastmark/" to "Eastmark"), MapPack.crumbs("westland/eastmark/"))
        assertEquals(listOf("" to "All regions"), MapPack.crumbs(""))
        assertEquals("westland/", MapPack.up("westland/eastmark/"))
        assertEquals("", MapPack.up("westland/"))
        assertEquals("", MapPack.up(""))
        assertEquals("isles.map", MapPack.fileName("westland/isles.map"))
        assertEquals("pack.map", MapPack.fileName(""))
    }

    /** A made-up map file header: the magic, sizes, a date and an area in open sea. */
    private fun header(
        magic: String = MapPack.MAGIC, version: Int = 5, size: Long = 47_000_000L, date: Long = 1_790_000_000_000L,
        box: IntArray = intArrayOf(-10_500_000, -30_250_000, -2_000_000, -20_000_000), tile: Int = 256, len: Int = 128,
    ): ByteArray {
        val b = ByteBuffer.allocate(len.coerceAtLeast(64))
        b.put(magic.toByteArray(Charsets.US_ASCII).copyOf(20))
        b.putInt(6_000)
        b.putInt(version)
        b.putLong(size)
        b.putLong(date)
        for (v in box) b.putInt(v)
        b.putShort(tile.toShort())
        return b.array().copyOf(len)
    }

    @Test fun aGoodHeaderGivesTheFileAndItsArea() {
        val h = MapPack.header(header())
        assertNotNull(h)
        h!!
        assertEquals(5, h.version)
        assertEquals(47_000_000L, h.fileBytes)
        assertEquals(1_790_000_000_000L, h.mapDate)
        assertEquals(256, h.tileSize)
        assertEquals(-10.5, h.box.minLat, 1e-9)
        assertEquals(-30.25, h.box.minLon, 1e-9)
        assertEquals(-2.0, h.box.maxLat, 1e-9)
        assertEquals(-20.0, h.box.maxLon, 1e-9)
        assertTrue(MapPack.whole(h, 47_000_000L))
        assertFalse(MapPack.whole(h, 46_999_999L))
        assertFalse(MapPack.whole(null, 47_000_000L))
    }

    @Test fun badHeadersAreRefused() {
        assertNull(MapPack.header(header(len = 40)))
        assertNull(MapPack.header(header(magic = "something else here!")))
        assertNull(MapPack.header(header(version = 2)))
        assertNull(MapPack.header(header(version = 9)))
        assertNull(MapPack.header(header(size = 0)))
        assertNull(MapPack.header(header(tile = 0)))
        assertNull(MapPack.header(header(box = intArrayOf(-2_000_000, -30_000_000, -10_000_000, -20_000_000))))
        assertNull(MapPack.header(header(box = intArrayOf(-95_000_000, -30_000_000, -10_000_000, -20_000_000))))
        assertNull(MapPack.header(ByteArray(0)))
    }

    @Test fun downloadRepliesResumeRestartCompleteOrFail() {
        assertEquals(PackReply.Append, MapPack.reply(206, "bytes 1000-9999/10000", 1000))
        assertEquals(PackReply.Fail("the server sent a different part of the file"), MapPack.reply(206, "bytes 0-9999/10000", 1000))
        assertTrue(MapPack.reply(206, null, 1000) is PackReply.Fail)
        assertEquals(PackReply.Restart, MapPack.reply(200, null, 1000))
        assertEquals(PackReply.Complete, MapPack.reply(416, "bytes */10000", 10000))
        assertEquals(PackReply.Restart, MapPack.reply(416, "bytes */10000", 12000))
        assertEquals(PackReply.Restart, MapPack.reply(416, null, 500))
        assertEquals(PackReply.Fail("the region file is no longer on the server"), MapPack.reply(404, null, 0))
        assertEquals(PackReply.Fail("the server answered 503"), MapPack.reply(503, null, 0))
    }

    @Test fun theWholeSizeComesFromTheReply() {
        assertEquals(10_000L, MapPack.totalOf(206, "bytes 1000-9999/10000", 9000, 1000))
        assertEquals(10_000L, MapPack.totalOf(206, null, 9000, 1000))
        assertEquals(8_000L, MapPack.totalOf(200, null, 8000, 0))
        assertNull(MapPack.totalOf(200, null, -1, 0))
        assertNull(MapPack.totalOf(404, null, 100, 0))
    }

    @Test fun resumeStartsFromWhatIsKept() {
        assertEquals(0L, MapPack.rangeFrom(0, 10_000))
        assertEquals(4_000L, MapPack.rangeFrom(4_000, 10_000))
        assertEquals(4_000L, MapPack.rangeFrom(4_000, null))
        // more than the whole file: something is wrong, start again
        assertEquals(0L, MapPack.rangeFrom(12_000, 10_000))
    }

    @Test fun freeSpaceLeavesRoomOver() {
        val mb = 1024L * 1024
        assertTrue(MapPack.spaceOk(300 * mb, 400 * mb))
        assertFalse(MapPack.spaceOk(300 * mb, 399 * mb))
        assertTrue(MapPack.spaceOk(null, 100 * mb))
        assertFalse(MapPack.spaceOk(null, 99 * mb))
    }

    private val sea = PackBox(-10.5, -30.25, -2.0, -20.0)

    @Test fun tilesInsideTouchingOrOutsideThePack() {
        // zoom 0: the one tile holds everything
        assertTrue(sea.touchesTile(0, 0, 0))
        // zoom 10: the tile holding (-6, -25) touches; one far away does not
        val x = (Mercator.x(-25.0, 10.0) / Mercator.TILE).toInt()
        val y = (Mercator.y(-6.0, 10.0) / Mercator.TILE).toInt()
        assertTrue(sea.touchesTile(10, x, y))
        val fx = (Mercator.x(60.0, 10.0) / Mercator.TILE).toInt()
        val fy = (Mercator.y(40.0, 10.0) / Mercator.TILE).toInt()
        assertFalse(sea.touchesTile(10, fx, fy))
        // x wraps round the world: the same tile one world further east
        assertTrue(sea.touchesTile(10, x + 1024, y))
        // rows off the map
        assertFalse(sea.touchesTile(10, x, -1))
        assertFalse(sea.touchesTile(10, x, 1024))
        // an area sharing only the box's edge still touches it
        assertTrue(sea.touches(-2.0, -20.0, 1.0, -15.0))
        assertFalse(sea.touches(-1.9, -19.9, 1.0, -15.0))
    }

    @Test fun whereEachTileComesFrom() {
        val x = (Mercator.x(-25.0, 10.0) / Mercator.TILE).toInt()
        val y = (Mercator.y(-6.0, 10.0) / Mercator.TILE).toInt()
        val fx = (Mercator.x(60.0, 10.0) / Mercator.TILE).toInt()
        val fy = (Mercator.y(40.0, 10.0) / Mercator.TILE).toInt()
        // Street map off: the plain grid, pack or not
        assertEquals(TileSrc.GRID, MapPack.source(false, null, 10, x, y))
        assertEquals(TileSrc.GRID, MapPack.source(false, sea, 10, x, y))
        // no pack: the online map
        assertEquals(TileSrc.ONLINE, MapPack.source(true, null, 10, fx, fy))
        // a pack on: the pack where it covers, the grid outside, never the online map
        assertEquals(TileSrc.PACK, MapPack.source(true, sea, 10, x, y))
        assertEquals(TileSrc.GRID, MapPack.source(true, sea, 10, fx, fy))
        for (z in 0..18) for (dx in -2..2) {
            val tx = (Mercator.x(-25.0, z.toDouble()) / Mercator.TILE).toInt() + dx * 7
            assertTrue(MapPack.source(true, sea, z, tx, (Mercator.y(-6.0, z.toDouble()) / Mercator.TILE).toInt()) != TileSrc.ONLINE)
        }
    }

    @Test fun areaWords() {
        assertEquals("10.5° S to 2.0° S, 30.3° W to 20.0° W", sea.words())
        assertEquals("1.0° N to 2.0° N, 3.0° E to 4.0° E", PackBox(1.0, 3.0, 2.0, 4.0).words())
    }

    @Test fun sizeAndProgressWords() {
        val mb = 1024L * 1024
        assertEquals("316 MB", MapPack.size(316 * mb))
        assertEquals("1.5 GB", MapPack.size(1536 * mb))
        assertEquals("4.2 MB", MapPack.size((4.2 * mb).toLong()))
        assertEquals("870 KB", MapPack.size(870 * 1024))
        assertEquals("1 KB", MapPack.size(12))
        assertEquals("120 MB of 316 MB", MapPack.progress(120 * mb, 316 * mb))
        assertEquals("120 MB", MapPack.progress(120 * mb, null))
        assertEquals(0.5f, MapPack.fraction(50, 100), 1e-6f)
        assertEquals(0f, MapPack.fraction(50, null), 1e-6f)
        assertEquals(1f, MapPack.fraction(150, 100), 1e-6f)
    }

    private val meta = PackMeta("isles.map", "westland/isles.map", "Isles", 45L * 1024 * 1024, 1_790_000_000_000L, 1_791_000_000_000L, sea, 5)
    private val region = PackRegion("westland/north-sample.map", "North sample", 316L * 1024 * 1024, false)

    @Test fun theRowSaysWhatThePackIsDoing() {
        assertEquals("Download one region so the map works with no signal", MapPack.rowWords(MapPackUi(true), false))
        assertEquals("On · Isles · drawn on this phone, no map server asked", MapPack.rowWords(MapPackUi(true, meta), true))
        assertEquals("Off · Isles kept on this phone (45 MB)", MapPack.rowWords(MapPackUi(true, meta), false))
        val run = MapPackUi(true, job = PackJob(region, region.bytes!! / 4, region.bytes))
        assertEquals("Downloading North sample · 25 %", MapPack.rowWords(run, false))
        assertEquals("Checking the downloaded file", MapPack.rowWords(MapPackUi(true, job = PackJob(region, 1, 1, checking = true)), false))
        assertEquals("Download stopped: the server answered 503", MapPack.rowWords(MapPackUi(true, job = PackJob(region, 0, null, failed = "the server answered 503")), false))
        // a pack kept while a new download failed: the pack is still what the row is about
        assertEquals("On · Isles · drawn on this phone, no map server asked", MapPack.rowWords(MapPackUi(true, meta, PackJob(region, 0, null, failed = "x")), true))
    }

    @Test fun thePackRecordRoundTrips() {
        val back = PackMeta.parse(meta.lines())
        assertEquals(meta, back)
        assertEquals("isles-1791000000000", meta.id)
        assertNull(PackMeta.parse("file=a.map\npath=a.map"))
        assertNull(PackMeta.parse("file=a.map\npath=a.map\nname=A\nbytes=1\nmapDate=1\ngotAt=1\nbox=1,2,3\n"))
        assertNull(PackMeta.parse(""))
        // an older record without the version reads as version 5
        assertEquals(5, PackMeta.parse(meta.lines().lines().filterNot { it.startsWith("version=") }.joinToString("\n"))?.version)
    }

    @Test fun theTrustLayerKnowsTheMapSheet() {
        assertTrue(Explain.FEATURES.keys.any { "The offline map pack: one region's map".startsWith(it) })
        assertTrue(MapPackText.PRIVACY.contains("download"))
        assertTrue(MapPackText.PRIVACY.contains("OpenStreetMap contributors"))
    }
}
