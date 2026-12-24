package app.small.airlive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/**
 * 6.0.1 critic round 1 (red first: this class also builds on the code before the fix, and fails there). P-601-1: the button the user first sees
 * is the full plate, bottom right, 10 dp in from the edge and 6 dp above the tab bar. C-1 / P-601-2: what takes touches
 * is what is drawn (the plate's 48 dp box centred on it, no unseen strip over the page). C-2 / P-601-5: Cancel and Send
 * sit right under the sheet's title.
 */
class Bug601R1Test {
    private val probe = FrameProbe()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = BugFrames.large, snapshotHandler = probe.handler, useDeviceResolution = true)

    @After fun clean() { LookNow.look = AirLook.CLEAR; BugNow.reset() }

    private fun grab(name: String, body: @Composable () -> Unit): Px {
        probe.last = null
        try { paparazzi.snapshot(name) { body() } } finally { LookNow.look = AirLook.CLEAR }
        return probe.last!!
    }

    private data class Box4(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val w get() = x1 - x0 + 1
        val h get() = y1 - y0 + 1
    }

    private fun diff(a: Px, b: Px): Box4? {
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
        for (y in 0 until a.height) for (x in 0 until a.width) if (a.getRGB(x, y) != b.getRGB(x, y)) {
            if (x < x0) x0 = x; if (y < y0) y0 = y; if (x > x1) x1 = x; if (y > y1) y1 = y
        }
        return if (x1 < 0) null else Box4(x0, y0, x1, y1)
    }

    private val sizes: List<Pair<String, DeviceConfig>> = listOf("411x1.0" to BugFrames.large, "360x1.3" to BugFrames.small)

    /** The drawn button on MOVE (on vs off), the tab bar's height and what Compose laid out, at [cfg]. */
    private fun moveButton(cfg: DeviceConfig, size: String): Triple<Box4?, Float, SemSeen> {
        paparazzi.unsafeUpdateConfig(cfg)
        val sem = SemSeen()
        BugNow.setOn(true)
        val on = grab("r1-$size-on") { BugFrames.App(0, emptyList(), after = { sem.Probe() }) }
        val bar = BugNow.barPx.floatValue
        BugNow.setOn(false)
        val off = grab("r1-$size-off") { BugFrames.App(0, emptyList()) }
        BugNow.setOn(true)
        return Triple(diff(on, off), bar, sem)
    }

    @Test fun theFirstButtonIsTheFullPlate() {
        val problems = ArrayList<String>()
        for ((size, cfg) in sizes) {
            val k = cfg.density.dpiValue / 160f
            val w = cfg.screenWidth; val h = cfg.screenHeight
            val (b, bar, _) = moveButton(cfg, size)
            if (b == null) { problems += "$size: no button drawn"; continue }
            if (b.w < 40 * k || b.h < 32 * k) problems += "$size: the button drawn is ${b.w / k} x ${b.h / k} dp, not the 44 x 36 dp plate"
            val fromRight = (w - 1 - b.x1) / k
            if (abs(fromRight - 10f) > 2f) problems += "$size: the button is $fromRight dp in from the right edge, not 10"
            val aboveBar = (h - bar - 1 - b.y1) / k
            if (abs(aboveBar - 6f) > 2f) problems += "$size: the button is $aboveBar dp above the tab bar, not 6"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun theTouchBoxIsWhatIsDrawn() {
        val problems = ArrayList<String>()
        for ((size, cfg) in sizes) {
            val k = cfg.density.dpiValue / 160f
            val (b, bar, sem) = moveButton(cfg, size)
            val t = sem.bug()
            if (b == null || t == null) { problems += "$size: drawn $b, touch box $t"; continue }
            if (abs(t.width / k - 48f) > 1f || abs(t.height / k - 48f) > 1f) problems += "$size: the touch box is ${t.width / k} x ${t.height / k} dp, not 48 x 48"
            // centred on what is drawn: no strip that takes touches beyond the plate on one side only
            val cx = (b.x0 + b.x1 + 1) / 2f; val cy = (b.y0 + b.y1 + 1) / 2f
            if (abs(t.center.x - cx) > 1.5f * k || abs(t.center.y - cy) > 1.5f * k) problems += "$size: the touch box's centre (${t.center}) is off the drawn button's ($cx, $cy)"
            // every side of the touch box within 3 dp of the drawn button (48 x 48 around 44 x 36: 2 and 6 dp)
            val dl = (b.x0 - t.left) / k; val dr = (t.right - b.x1 - 1) / k
            if (dl > 3f || dr > 3f) problems += "$size: the touch box reaches $dl dp left / $dr dp right beyond what is drawn"
            if (t.bottom > cfg.screenHeight - bar + 0.5f) problems += "$size: the touch box (${t.bottom}) reaches over the tab bar (${cfg.screenHeight - bar})"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun cancelAndSendSitUnderTheTitle() {
        for ((size, cfg) in sizes) {
            paparazzi.unsafeUpdateConfig(cfg)
            val got = ArrayList<String>()
            grab("r1-$size-sheet") { CompositionLocalProvider(LocalShown provides got) { BugFrames.App(0, emptyList(), open = "", page = "MOVE") } }
            fun at(s: String) = got.indexOfLast { it.equals(s, ignoreCase = true) }
            val title = at("Report a problem"); val cancel = at("Cancel"); val send = at("Send")
            val hint = at("What went wrong? (optional)"); val line = got.indexOfLast { it.startsWith("Air Live ") }
            assertTrue("$size: the sheet's words in order: ${got.takeLast(8)}", title >= 0 && cancel > title && send > cancel && hint > send && line > send)
            // right under the title: nothing drawn between the title and the two buttons
            assertTrue("$size: something between the title and Cancel: ${got.subList(title + 1, cancel)}", cancel == title + 1)
        }
    }
}
