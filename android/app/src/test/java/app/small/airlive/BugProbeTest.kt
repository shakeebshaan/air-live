package app.small.airlive

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.SnapshotHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/** A rendered frame's pixels (ARGB), row by row. */
internal class Px(val width: Int, val height: Int, private val a: IntArray) {
    fun getRGB(x: Int, y: Int): Int = a[y * width + x]
}

/**
 * Keeps each rendered frame for the test to read (no golden is written or compared). Paparazzi hands frames over as
 * java.awt images, which the Android unit-test compile cannot name: the handler is a proxy and reads them by reflection.
 */
internal class FrameProbe {
    var last: Px? = null
    private fun obj(m: java.lang.reflect.Method, self: Any, args: Array<out Any?>?): Any? = when (m.name) {
        "hashCode" -> System.identityHashCode(self)
        "equals" -> self === args?.getOrNull(0)
        "toString" -> "FrameProbe"
        else -> null
    }
    private fun read(img: Any): Px {
        val c = img.javaClass
        val w = c.getMethod("getWidth").invoke(img) as Int
        val h = c.getMethod("getHeight").invoke(img) as Int
        val i = Int::class.javaPrimitiveType
        val rgb = c.getMethod("getRGB", i, i, i, i, IntArray::class.java, i, i).invoke(img, 0, 0, w, h, null, 0, w) as IntArray
        return Px(w, h, rgb)
    }
    private val frames = java.lang.reflect.Proxy.newProxyInstance(
        SnapshotHandler.FrameHandler::class.java.classLoader, arrayOf(SnapshotHandler.FrameHandler::class.java),
    ) { self, m, args -> if (m.name == "handle") { last = read(args!![0]!!); null } else obj(m, self, args) }
    val handler: SnapshotHandler = java.lang.reflect.Proxy.newProxyInstance(
        SnapshotHandler::class.java.classLoader, arrayOf(SnapshotHandler::class.java),
    ) { self, m, args -> if (m.name == "newFrameHandler") frames else obj(m, self, args) } as SnapshotHandler
}

/**
 * 6.0.1 bug button, read off the rendered pixels and Compose's own layout: the picture a tap takes holds neither the
 * button nor the sheet; on the six first screens at both sizes the button is the full plate and what takes touches is
 * the 48 dp box around it (Compose's semantics bounds, the same node as its pointer input), and with the page scrolled
 * to its end nothing of the page is under that box (round 1, C-1 / P-601-2); the docked tab's strip and the back swipe;
 * the switch off leaves every page exactly as without the button; the report names the page on show; Send's intent.
 */
class BugProbeTest {
    private val probe = FrameProbe()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = BugFrames.large, snapshotHandler = probe.handler, useDeviceResolution = true)

    @After fun clean() { LookNow.look = AirLook.CLEAR; BugNow.reset() }

    private fun grab(name: String, body: @Composable () -> Unit): Px {
        probe.last = null
        try { paparazzi.snapshot(name) { body() } } finally { LookNow.look = AirLook.CLEAR }
        return probe.last!!
    }

    /** The page alone, as a tap would take it: the host's recorded layer drawn over the whole screen (no button in it). */
    private fun page(name: String, tab: Int, stack: List<String>, end: Dp? = null, sem: SemSeen? = null, rtl: Boolean = false): Px {
        var layer: GraphicsLayer? = null
        return grab(name) {
            Box(Modifier.fillMaxSize()) {
                BugFrames.App(tab, stack, onLayer = { layer = it }, pageEnd = end, rtl = rtl, after = { sem?.Probe() })
                Canvas(Modifier.fillMaxSize()) { layer?.let { drawLayer(it) } }
            }
        }
    }

    private fun rgb(p: Int) = Triple((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
    private fun yellow(p: Int) = rgb(p).let { (r, g, b) -> r > 225 && g in 180..230 && b < 60 }

    // ------------------------------------------------------------ the picture a tap takes

    private val blue = Color(0xFF1E40C0)

    /** Left: the host (button, and the sheet when [note] is given) over a plain blue page; right: what a tap takes. */
    private fun mirror(note: String?): Pair<Px, Int> {
        var layer: GraphicsLayer? = null
        var half = 0
        val img = grab(if (note == null) "mirror-button" else "mirror-sheet") {
            AirTheme(true, look = AirLook.REDLINE) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        BugHost({ "Air Live test line" }, note, onLayer = { layer = it }) { Box(Modifier.fillMaxSize().background(blue)) }
                    }
                    Canvas(Modifier.weight(1f).fillMaxHeight()) { half = size.width.toInt(); layer?.let { drawLayer(it) } }
                }
            }
        }
        return img to half
    }

    private fun assertRightIsThePage(img: Px, half: Int) {
        assertTrue("the right half was drawn", half > 0)
        val x0 = img.width - half
        var bad = 0
        var seen = 0
        for (y in 2 until img.height - 2) for (x in x0 + 2 until img.width - 2) {
            val (r, g, b) = rgb(img.getRGB(x, y))
            seen++
            if (r != 0x1E || g != 0x40 || b != 0xC0) bad++
        }
        assertTrue(seen > 100_000)
        assertEquals("pixels in the taken picture that are not the page", 0, bad)
    }

    @Test fun takenPictureHasNoButton() {
        val (img, half) = mirror(null)
        val left = (0 until img.width - half).sumOf { x -> (0 until img.height).count { y -> yellow(img.getRGB(x, y)) } }
        assertTrue("the button shows on the page ($left yellow px)", left > 200)
        assertRightIsThePage(img, half)
    }

    @Test fun takenPictureHasNoSheet() {
        val (img, half) = mirror("A note")
        // the sheet is on the page (its dark panel low on the left half) and not in the picture
        val panel = (0 until img.width - half).count { x -> rgb(img.getRGB(x, img.height - 60)).let { (r, g, b) -> r < 0x40 && g < 0x40 && b < 0x40 } }
        assertTrue("the sheet shows on the page", panel > (img.width - half) / 2)
        assertRightIsThePage(img, half)
    }

    /**
     * C-5 (a): the real capture call (GraphicsLayer.toImageBitmap, what a tap runs) where the render engine can run it.
     * Skipped, with the reason, where it cannot (Paparazzi's layoutlib has no hardware picture): then it stays under
     * "Not checked on a phone".
     */
    @Test fun theRealCaptureHasNoButton() {
        var layer: GraphicsLayer? = null
        var got: Result<androidx.compose.ui.graphics.ImageBitmap>? = null
        grab("capture") {
            BugFrames.App(0, emptyList(), onLayer = { layer = it })
            // after the page has been drawn into the layer (two frames), as a tap on the phone would be
            androidx.compose.runtime.LaunchedEffect(Unit) { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; got = runCatching { layer!!.toImageBitmap() } }
        }
        val r = got
        val why = when { r == null -> "the render engine ran no effect, so the capture call did not run here"; r.isFailure -> "toImageBitmap cannot run in this render engine: ${r.exceptionOrNull()}"; else -> null }
        println("6.0.1 r1 real capture: ${why ?: "ran"}")
        org.junit.Assume.assumeTrue(why, why == null)
        val bmp = r!!.getOrThrow().asAndroidBitmap()
        val k = BugFrames.large.density.dpiValue / 160f
        // where the plate sits on the screen: no yellow there in the picture
        val x0 = (bmp.width - 56 * k).toInt(); val y1 = (bmp.height - (BugNow.barPx.floatValue.takeIf { it > 0f } ?: (88 * k))).toInt()
        var yel = 0
        for (y in (y1 - (54 * k).toInt()).coerceAtLeast(0) until y1) for (x in x0 until bmp.width) if (yellow(bmp.getPixel(x, y))) yel++
        assertEquals("yellow plate pixels in the real capture", 0, yel)
    }

    // ------------------------------------------------------------ the plate, its touch box, and what is under it

    private data class Box4(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

    private fun diff(a: Px, b: Px): Box4? {
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
        for (y in 0 until a.height) for (x in 0 until a.width) if (a.getRGB(x, y) != b.getRGB(x, y)) {
            if (x < x0) x0 = x; if (y < y0) y0 = y; if (x > x1) x1 = x; if (y > y1) y1 = y
        }
        return if (x1 < 0) null else Box4(x0, y0, x1, y1)
    }

    private fun same(a: Px, b: Px) = a.width == b.width && a.height == b.height && diff(a, b) == null

    /** Pixels inside [r] (px, clipped to the frame) where [a] and [b] differ. */
    private fun diffIn(a: Px, b: Px, r: Rect): Int {
        var n = 0
        for (y in r.top.toInt().coerceAtLeast(0) until r.bottom.toInt().coerceAtMost(a.height))
            for (x in r.left.toInt().coerceAtLeast(0) until r.right.toInt().coerceAtMost(a.width)) if (a.getRGB(x, y) != b.getRGB(x, y)) n++
        return n
    }

    private fun spots(cfg: DeviceConfig, size: String) {
        paparazzi.unsafeUpdateConfig(cfg)
        val k = cfg.density.dpiValue / 160f
        val problems = ArrayList<String>()
        val atRest = ArrayList<String>()
        for ((name, tab, stack) in BugFrames.pages) {
            BugNow.setOn(true)
            val sem = SemSeen()
            val on = grab("$size-$name-on") { BugFrames.App(tab, stack, after = { sem.Probe() }) }
            val bar = BugNow.barPx.floatValue
            val under = page("$size-$name-under", tab, stack)
            BugNow.setOn(false)
            val off = grab("$size-$name-off") { BugFrames.App(tab, stack) }
            val plain = grab("$size-$name-plain") { BugFrames.App(tab, stack, host = false) }
            BugNow.setOn(true)
            // the switch off: the page exactly as with no button at all
            if (!same(off, plain)) problems += "$size $name: switch off differs from the page without the button: ${diff(off, plain)}"
            val b = diff(on, under)
            val t = sem.bug()
            if (b == null || t == null) { problems += "$size $name: drawn $b, touch box $t"; continue }
            val w = on.width.toFloat(); val h = on.height.toFloat()
            // the plate: 44 x 36 dp, 10 dp in from the right edge, 6 dp above the tab bar
            val bw = (b.x1 - b.x0 + 1) / k; val bh = (b.y1 - b.y0 + 1) / k
            if (bw < 42f || bh < 34f) problems += "$size $name: the button drawn is $bw x $bh dp, not the 44 x 36 dp plate"
            // what takes touches: the 48 dp box centred on the plate, exactly where BugBounds puts it
            val want = BugBounds.touch(BugScreen(w, h, 0f, bar, k), BugSpot.DEFAULT)
            if (abs(t.left - want.left) > 1f || abs(t.top - want.top) > 1f || abs(t.right - want.right) > 1f || abs(t.bottom - want.bottom) > 1f)
                problems += "$size $name: touch box $t, BugBounds says $want"
            if (abs(t.width / k - 48f) > 0.5f || abs(t.height / k - 48f) > 0.5f) problems += "$size $name: touch box ${t.width / k} x ${t.height / k} dp"
            if (b.x0 < t.left - 1 || b.x1 > t.right + 1 || b.y0 < t.top - 1 || b.y1 > t.bottom + 1) problems += "$size $name: drawn $b outside the touch box $t"
            if (abs((b.x0 + b.x1 + 1) / 2f - t.center.x) > 1.5f * k) problems += "$size $name: touch box not centred on the plate (drawn $b, touch $t)"
            if (t.bottom > h - bar + 0.5f) problems += "$size $name: the touch box ($t) is over the tab bar (from ${h - bar})"
            // at rest the plate sits over the page like any floating button (said here, not a failure)
            val rest = sem.under(t)
            if (rest.isNotEmpty()) atRest += "$size $name at rest: ${rest.size} node(s) under the box, e.g. ${rest.first().let { it.text ?: it.desc ?: "a tap target" }}"
            // scrolled to its end, nothing of the page is under the touch box: no pixel differs from the bare ground
            // (the same page with far more room under its end), and no node that takes a tap or shows text
            val semEnd = SemSeen()
            val end = page("$size-$name-end", tab, stack, end = 0.dp, sem = semEnd)
            val ground = page("$size-$name-ground", tab, stack, end = 3000.dp)
            val tEnd = semEnd.bug() ?: t
            val px = diffIn(end, ground, tEnd)
            if (px > 0) problems += "$size $name: scrolled to the end, $px px of the page under the touch box $tEnd"
            val nodes = semEnd.under(tEnd)
            if (nodes.isNotEmpty()) problems += "$size $name: scrolled to the end, under the touch box: ${nodes.map { it.text ?: it.desc ?: "tap ${it.r}" }}"
        }
        println("6.0.1 r1 $size: " + atRest.joinToString("; ").ifEmpty { "nothing under the plate at rest" })
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun plateTouchBoxAndScrollEnd360BigText() = spots(BugFrames.small, "360x1.3")
    @Test fun plateTouchBoxAndScrollEnd411() = spots(BugFrames.large, "411x1.0")

    /** The docked tab (their choice): drawn on the edge, its 24 x 56 dp strip takes touches and only that strip is kept from the back swipe. */
    @Test fun dockedTabTouchStripAndBackSwipe() {
        val k = BugFrames.large.density.dpiValue / 160f
        val problems = ArrayList<String>()
        for ((spot, rtl) in listOf(BugSpot(1f, 0.7f, 1) to false, BugSpot(0f, 0.7f, -1) to false, BugSpot(1f, 0.7f, 1) to true)) {
            BugNow.setSpot(spot)
            val sem = SemSeen()
            val on = grab("dock-${spot.dock}-$rtl") { BugFrames.App(0, emptyList(), rtl = rtl, after = { sem.Probe() }) }
            val under = page("dock-${spot.dock}-$rtl-under", 0, emptyList(), rtl = rtl)
            val what = "dock ${spot.dock}${if (rtl) " right-to-left" else ""}"
            val t = sem.bug(); val b = diff(on, under)
            if (t == null || b == null) { problems += "$what: drawn $b, touch $t"; continue }
            if (abs(t.width / k - 24f) > 0.5f || abs(t.height / k - 56f) > 0.5f) problems += "$what: touch strip ${t.width / k} x ${t.height / k} dp, not 24 x 56"
            val edge = if (spot.dock > 0) abs(t.right - on.width) else abs(t.left)
            if (edge > 1f) problems += "$what: the touch strip $t is not flush to its edge"
            val drawnEdge = if (spot.dock > 0) on.width - 1 - b.x1 else b.x0
            if (drawnEdge > 1) problems += "$what: the tab is drawn $drawnEdge px off its edge ($b)"
            if ((b.x1 - b.x0 + 1) / k > 16.5f) problems += "$what: the tab is ${(b.x1 - b.x0 + 1) / k} dp wide"
            val ex = sem.exclusion()
            if (ex.size != 1 || abs(ex[0].left - t.left) > 1f || abs(ex[0].right - t.right) > 1f || abs(ex[0].top - t.top) > 1f || abs(ex[0].bottom - t.bottom) > 1f)
                problems += "$what: back-swipe exclusion $ex, not the strip $t"
        }
        // the plate (not docked) keeps nothing from the back swipe
        BugNow.setSpot(BugSpot.DEFAULT)
        val sem = SemSeen()
        grab("plate-exclusion") { BugFrames.App(0, emptyList(), after = { sem.Probe() }) }
        if (sem.exclusion().isNotEmpty()) problems += "the plate keeps ${sem.exclusion()} from the back swipe"
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /**
     * Round 2 (C-6 / P-601-7): with an in-app sheet or a Setup step up, the button is the right-edge tab (24 x 56 dp
     * strip flush to the edge), and nothing of the sheet's or the step's buttons and words lies under what takes its
     * touches: the AI approval sheet (Send, Don't send) and the band sheet, each opened at its end, Setup's first step
     * (Allow all) and a guide step (its main button). Each named button must be on the screen.
     */
    private fun covered(cfg: DeviceConfig, size: String) {
        paparazzi.unsafeUpdateConfig(cfg)
        val k = cfg.density.dpiValue / 160f
        val problems = ArrayList<String>()
        val guideButton = BugFrames.guide.setup.guide!!.button
        // name, state, sheet, the buttons that must show, the same screen without the sheet (null: Setup, all of it is the step)
        data class Case(val name: String, val st: UiState, val sheet: String?, val must: List<String>, val bare: Pair<UiState, String?>?)
        val ai = BugFrames.aiHeld
        val cases = listOf(
            Case("ai-approve", ai, null, listOf("Send", "Don't send"), ai.copy(ai = ai.ai.copy(held = emptyList())) to null),
            Case("band", RedSample.full, "band", listOf(if (RedSample.full.connected) "Disconnect" else "Connect"), RedSample.full to null),
            Case("setup", BugFrames.setup, null, listOf("Allow all"), null),
            Case("guide", BugFrames.guide, null, listOf(guideButton), null),
        )
        for (c in cases) {
            BugNow.reset()
            val sem = SemSeen()
            val img = grab("$size-${c.name}") { BugFrames.App(0, emptyList(), st = c.st, sheet = c.sheet, pageEnd = 0.dp, after = { sem.Probe() }) }
            val w = img.width.toFloat()
            val t = sem.bug()
            if (t == null) { problems += "$size ${c.name}: no button"; continue }
            // the tab: its 24 x 56 dp strip flush to the right edge (not the plate's 48 dp box)
            if (abs(t.width / k - 24f) > 0.5f || abs(t.height / k - 56f) > 0.5f || abs(t.right - w) > 1f)
                problems += "$size ${c.name}: the button takes touches on $t (${t.width / k} x ${t.height / k} dp), not the right-edge tab's strip"
            // the named buttons: on the screen, and none of them under the strip
            for (m in c.must) {
                val hits = sem.nodes.filter { n -> n.desc != "Report a problem" && (n.text == m || (n.tap && n.label == m)) && n.r.bottom <= img.height + 1f && n.r.top >= 0f }
                if (hits.isEmpty()) problems += "$size ${c.name}: \"$m\" is not on the screen"
                for (n in hits) if (n.r.overlaps(t)) problems += "$size ${c.name}: \"$m\" (${n.r}) is under the button's touch strip $t"
            }
            // and nothing else of the sheet or the step that takes a tap or shows words (full-width backdrops aside)
            val bareNodes = c.bare?.let { (bst, bsheet) ->
                val b = SemSeen()
                grab("$size-${c.name}-bare") { BugFrames.App(0, emptyList(), st = bst, sheet = bsheet, pageEnd = 0.dp, after = { b.Probe() }) }
                b.nodes.toSet()
            } ?: emptySet()
            val under = sem.under(t).filter { n -> !(n.r.left <= 1f && n.r.right >= w - 1f) && n !in bareNodes }
            if (under.isNotEmpty()) problems += "$size ${c.name}: under the touch strip: ${under.map { it.text ?: it.label ?: it.desc ?: "tap ${it.r}" }}"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun sheetsAndSetupShowTheTab360BigText() = covered(BugFrames.small, "360x1.3")
    @Test fun sheetsAndSetupShowTheTab411() = covered(BugFrames.large, "411x1.0")

    /** The switch off on Settings and two deeper pages too: no button anywhere. */
    @Test fun switchOffMeansNoButtonOnAnyPage() {
        for ((tab, stack) in listOf(0 to listOf("settings"), 1 to listOf("zones"), 3 to listOf("debt"))) {
            BugNow.setOn(false)
            val off = grab("off-$tab-${stack.last()}") { BugFrames.App(tab, stack) }
            val plain = grab("plain-$tab-${stack.last()}") { BugFrames.App(tab, stack, host = false) }
            assertTrue("switch off still draws on ${stack.last()}: ${diff(off, plain)}", same(off, plain))
            BugNow.setOn(true)
            val on = grab("on-$tab-${stack.last()}") { BugFrames.App(tab, stack) }
            assertNotNull("the button shows on ${stack.last()} when on", diff(on, off))
        }
    }

    // ------------------------------------------------------------ the page the report names

    @Test fun reportNamesThePageOnShow() {
        val seen = HashMap<String, String>()
        for ((name, tab, stack) in BugFrames.pages + Triple("settings", 0, listOf("settings"))) {
            grab("name-$name") { BugFrames.App(tab, stack, after = { SideEffect { seen[name] = BugNow.page() } }) }
        }
        assertEquals(
            mapOf("move" to "MOVE", "heart" to "HEART", "workouts" to "WORKOUTS", "sleep" to "SLEEP", "week" to "WEEK",
                "alerts" to "HEART > Heart alerts", "settings" to "MOVE > Settings"),
            seen,
        )
    }

    // ------------------------------------------------------------ Send

    @Test fun shareIntentIsAJpegWithAReadGrantAndTheText() {
        val uri = Uri.parse("content://${AppFiles.AUTH}/bug/air-live-report-1.jpg")
        val i = BugShare.intent(BugShareSpec.of("Graph is cut off", "LINE", picture = true), uri)
        assertEquals(Intent.ACTION_SEND, i.action)
        assertEquals("image/jpeg", i.type)
        @Suppress("DEPRECATION") val stream = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals("content", stream?.scheme)
        assertEquals(uri, stream)
        assertEquals(uri, i.clipData?.getItemAt(0)?.uri)
        assertTrue("read grant", i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue("no write grant", i.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
        assertEquals("Graph is cut off\n\nLINE", i.getStringExtra(Intent.EXTRA_TEXT))
        val c = BugShare.chooser(i)
        assertEquals(Intent.ACTION_CHOOSER, c.action)
        assertEquals("Send the report", c.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())
        // C-4: the title in the app's language
        val hi = BugShare.chooser(i, Lang.words(AppLang.HI)!![BugShareSpec.TITLE])
        assertEquals("रिपोर्ट भेजें", hi.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())
    }
}
