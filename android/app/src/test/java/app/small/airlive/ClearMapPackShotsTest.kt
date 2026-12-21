package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test

/*
 * 4.10 fork M renders (D24 the offline map pack): the screen with no pack, the region list with a large region picked, a
 * download running beside a kept pack, a stopped download, a pack ready and on; the "Offline map" row in its states; the
 * route map drawn from a pack (made-up tiles: plain blocks and lines, no real place) and a view outside the pack's area.
 * Regions, sizes, dates and coordinates are made up (the area is open sea).
 */
internal object PackSamples {
    private const val MB = 1024L * 1024
    val sea = PackBox(-10.5, -30.25, -2.0, -20.0)
    val pack = PackMeta("isles.map", "westland/isles.map", "Isles", 45 * MB, Sample.now.toEpochMilli() - 60L * 86_400_000, Sample.now.toEpochMilli() - 2L * 86_400_000, sea, 5)
    val big = PackRegion("westland/north-sample.map", "North sample", 316 * MB, false)
    val list = listOf(
        PackRegion("westland/eastmark/", "Eastmark", null, true),
        PackRegion("westland/southmark/", "Southmark", null, true),
        PackRegion("westland/big-plain.map", "Big plain", 1536 * MB, false),
        PackRegion("westland/isles.map", "Isles", 45 * MB, false),
        big,
    )

    fun st(u: MapPackUi, on: Boolean = false): UiState =
        CS.ui.copy(out = OutUi(prefs = if (on) mapOf(MapPack.ON to "1") else emptyMap(), mappack = u))

    val none = st(MapPackUi(true))
    val browsing = st(MapPackUi(true, browse = PackBrowse("westland/", list, picked = big), free = 2_400 * MB))
    val downloading = st(MapPackUi(true, pack, PackJob(big, 120 * MB, 316 * MB), PackBrowse("westland/", list)), on = true)
    val stopped = st(MapPackUi(true, job = PackJob(big, 88 * MB, 316 * MB, failed = "the connection dropped; tap Download to go on from where it stopped")))
    val ready = st(MapPackUi(true, pack), on = true)
    val readyOff = st(MapPackUi(true, pack))

    /** A made-up map tile: a pale land block, a band of water and a few road lines, the same pattern on every tile. */
    fun tile(): ImageBitmap {
        val img = ImageBitmap(256, 256)
        val c = Canvas(img)
        val p = Paint()
        p.color = Color(0xFFF2EFE9); c.drawRect(0f, 0f, 256f, 256f, p)
        p.color = Color(0xFFAAD3DF); c.drawRect(0f, 180f, 256f, 220f, p)
        p.color = Color(0xFFC8FACC); c.drawRect(30f, 30f, 110f, 120f, p)
        p.color = Color.White; p.strokeWidth = 6f
        c.drawLine(Offset(0f, 140f), Offset(256f, 140f), p)
        c.drawLine(Offset(160f, 0f), Offset(160f, 256f), p)
        p.color = Color(0xFFF9B29C); p.strokeWidth = 8f
        c.drawLine(Offset(0f, 60f), Offset(256f, 100f), p)
        return img
    }

    /** A pack over [box] that draws [tile] at once (the real one draws on a worker thread). */
    class FakePack(override val box: PackBox, private val img: ImageBitmap) : PackTiles {
        override val id = "sample"
        override val instant = true
        override fun render(z: Int, x: Int, y: Int): ImageBitmap = img
    }

    /** A made-up walk in the open sea area (inside [sea]), a point every 20 s. */
    val walk: List<Pt> = (0 until 90).map { i ->
        val a = i / 89.0
        Pt(Sample.now.toEpochMilli() - (90 - i) * 20_000L, -6.0 + 0.004 * a + 0.0008 * kotlin.math.sin(a * 9), -25.0 + 0.006 * a, bpm = 100 + i % 30)
    }
}

/** The route map with the offline pack the test has put on (made-up tiles), as Record a route draws it. */
@Composable
private fun PackMap() {
    val store = remember { TileStore(null) }
    CompositionLocalProvider(LocalTiles provides store) {
        Column {
            val inks = routeHeartInks(null)
            ClearRouteMap(PackSamples.walk, { 3 }, inks, "Map of the route.", height = 280.dp)
            Spacer(Modifier.height(8.dp))
            ClearMapLegend(inks.values, listOf("Start" to false, "End" to true))
        }
    }
}

class ClearMapPackShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val screen = listOf(X410.ROUTE + "mappack")

    @Test fun noPackYet() = paparazzi.both(PackSamples.none, tab = 2, stack = screen)
    @Test fun regionListWithALargeRegionPicked() = paparazzi.both(PackSamples.browsing, tab = 2, stack = screen)
    @Test fun downloadingBesideAKeptPack() = paparazzi.both(PackSamples.downloading, tab = 2, stack = screen)
    @Test fun downloadStopped() = paparazzi.both(PackSamples.stopped, tab = 2, stack = screen)
    @Test fun packReadyAndOn() = paparazzi.both(PackSamples.ready, tab = 2, stack = screen)

    @Test fun offlineMapRows() = paparazzi.afterAlone(PackSamples.none, "Record a route") {
        MapPackRow(PackSamples.none)
        MapPackRow(PackSamples.downloading)
        MapPackRow(PackSamples.ready)
        MapPackRow(PackSamples.readyOff)
        MapPackRow(PackSamples.stopped)
    }

    @Test fun mapDrawnFromThePack() {
        OfflineTiles.pack = PackSamples.FakePack(PackSamples.sea, PackSamples.tile())
        try {
            paparazzi.afterAlone(PackSamples.ready, "Record a route") { PackMap() }
        } finally {
            OfflineTiles.pack = null
        }
    }

    @Test fun mapOutsideThePack() {
        OfflineTiles.pack = PackSamples.FakePack(PackBox(10.0, 10.0, 12.0, 12.0), PackSamples.tile())
        try {
            paparazzi.afterAlone(PackSamples.ready, "Record a route") { PackMap() }
        } finally {
            OfflineTiles.pack = null
        }
    }
}
