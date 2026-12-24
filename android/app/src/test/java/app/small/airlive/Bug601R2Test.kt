package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 6.0.1 round 2, on the parts that are new in round 2: a slow tap moves nothing (P-601-6), the tab
 * shows under the finger before the user lets go and the plate again when the user draws it back out (P-601-6), and while an
 * in-app sheet or a Setup step is up the plate shows as the right-edge tab, never saved (C-6 / P-601-7). BugTest has
 * the dock rule itself; BugProbeTest the sheets and Setup rendered with the tab.
 */
class Bug601R2Test {
    @After fun clean() { BugNow.reset() }

    /** A 411 x 914 dp phone at 2.75 px/dp: status bar 24 dp, tab bar 87 dp with the navigation bar under it. */
    private val k = 2.75f
    private val sc = BugScreen(411 * k, 914 * k, 24 * k, 87 * k, k)
    private val slop = 8f * k

    @Test fun aSlowTapWithinTheSlopMovesNothingInAnyDirection() {
        for ((dx, dy) in listOf(3 * k to 0f, -3 * k to 2 * k, 0f to -5 * k, 5 * k to 5 * k)) {
            val g = BugDrag(sc, BugSpot.DEFAULT, slop)
            g.move(dx, dy)
            assertFalse(g.moved)
            assertNull("a slow tap with ($dx, $dy) px of drift keeps the spot", g.drop())
        }
        // drifting out and back within the slop is still a slow tap; out past it and back is a move
        val g = BugDrag(sc, BugSpot.DEFAULT, slop)
        g.move(-6 * k, 0f); g.move(6 * k, 0f)
        assertNull(g.drop())
        val h = BugDrag(sc, BugSpot.DEFAULT, slop)
        h.move(0f, -20 * k); h.move(0f, 20 * k)
        assertTrue(h.moved)
        val back = h.drop()!!
        assertEquals(0, back.dock); assertEquals(1f, back.fx, 1e-4f); assertEquals(1f, back.fy, 1e-4f)
        // a slow tap on the docked tab leaves it docked where it was
        val tab = BugSpot(1f, 0.6f, 1)
        val t = BugDrag(sc, tab, slop)
        t.move(-4 * k, 1 * k)
        assertNull(t.drop())
    }

    @Test fun pushedFlatTheTabShowsUnderTheFingerBeforeHeLetsGo() {
        val y = BugBounds.plate(sc, BugSpot(1f, 0.55f)).top
        val pw = BugBounds.PLATE_W_DP * k
        // 5 dp from the edge: the plate, drawn right where the finger holds it (no snap while dragged)
        val near = BugBounds.now(sc, BugSpot.DEFAULT, (sc.w - pw - 5 * k) to y, covered = false)
        assertEquals(0, near.dock)
        assertEquals(sc.w - pw - 5 * k, near.drawn.left, 0.01f)
        assertEquals(48f, near.touch.width / k, 0.01f)
        // flat against the edge: the tab, on the edge at the plate's height, with its 24 x 56 dp strip
        val flat = BugBounds.now(sc, BugSpot.DEFAULT, (sc.w - pw) to y, covered = false)
        assertEquals(1, flat.dock)
        assertEquals(sc.w, flat.drawn.right, 0.01f)
        assertEquals(16f, flat.drawn.width / k, 0.01f)
        assertEquals(y + 18 * k, (flat.drawn.top + flat.drawn.bottom) / 2f, 0.5f)
        assertEquals(24f, flat.touch.width / k, 0.01f); assertEquals(56f, flat.touch.height / k, 0.01f)
        // drawn back out 2 dp: the plate again
        assertEquals(0, BugBounds.now(sc, BugSpot.DEFAULT, (sc.w - pw - 2 * k) to y, covered = false).dock)
        // the left edge too
        assertEquals(-1, BugBounds.now(sc, BugSpot.DEFAULT, 0f to y, covered = false).dock)
        // what the user sees mid-drag is what a let-go there makes, everywhere across the screen
        var x = -50f
        while (x < sc.w + 50f) {
            assertEquals("at x $x", BugBounds.drop(sc, x, y).dock, BugBounds.now(sc, BugSpot.DEFAULT, x to y, covered = false).dock)
            x += 0.5f * k
        }
    }

    @Test fun pushedThroughABugDragThePreviewFollowsTheFinger() {
        val g = BugDrag(sc, BugSpot.DEFAULT, slop)
        g.move(0f, -100 * k)
        assertEquals(0, BugBounds.now(sc, BugSpot.DEFAULT, g.x to g.y, false).dock)
        g.move(10 * k, 0f)
        assertEquals(1, BugBounds.now(sc, BugSpot.DEFAULT, g.x to g.y, false).dock)
        g.move(-3 * k, 0f)
        assertEquals(0, BugBounds.now(sc, BugSpot.DEFAULT, g.x to g.y, false).dock)
        assertEquals(0, g.drop()!!.dock)
    }

    /** What is saved: counted, so the test sees that a sheet never writes the spot. */
    private class Store : BugStore {
        var saves = 0
        var kept = BugSpot.DEFAULT
        override fun on() = true
        override fun spot() = kept
        override fun saveOn(on: Boolean) {}
        override fun saveSpot(s: BugSpot) { saves++; kept = s }
    }

    @Test fun whileASheetOrSetupIsUpThePlateIsTheRightTabNeverSaved() {
        val store = Store()
        BugNow.load(store)
        assertFalse(BugNow.covered)
        assertEquals(0, BugBounds.now(sc, BugNow.spot, null, BugNow.covered).dock)
        // a sheet opens: the right-edge tab at the plate's height, its strip flush to the edge
        BugNow.cover()
        val s = BugBounds.now(sc, BugNow.spot, null, BugNow.covered)
        assertEquals(1, s.dock)
        assertEquals(sc.w, s.touch.right, 0.01f)
        assertEquals(24f, s.touch.width / k, 0.01f)
        assertTrue("inside the sheet's 24 dp side padding", s.touch.left >= sc.w - 24 * k - 0.01f)
        // a second one over it (a Setup guide's step while it animates), then both close: the plate again
        BugNow.cover(); BugNow.uncover()
        assertTrue(BugNow.covered)
        BugNow.uncover()
        assertFalse(BugNow.covered)
        assertEquals(BugBounds.drawn(sc, BugSpot.DEFAULT), BugBounds.now(sc, BugNow.spot, null, BugNow.covered).drawn)
        BugNow.uncover()
        assertFalse("never below none", BugNow.covered)
        assertEquals("nothing saved", 0, store.saves)
        assertEquals(BugSpot.DEFAULT, BugNow.spot)
        // a spot docked to the left stays left while a sheet is up
        BugNow.setSpot(BugSpot(0f, 0.4f, -1))
        BugNow.cover()
        assertEquals(-1, BugBounds.now(sc, BugNow.spot, null, BugNow.covered).dock)
        assertEquals(BugSpot(0f, 0.4f, -1), BugBounds.shown(BugNow.spot, BugNow.covered))
        BugNow.uncover()
        // a slow tap on the sheet's tab saves nothing: the plate comes back where it was
        BugNow.setSpot(BugSpot(0.3f, 0.5f)); store.saves = 0
        BugNow.cover()
        val g = BugDrag(sc, BugBounds.shown(BugNow.spot, BugNow.covered), slop)
        g.move(-2 * k, 0f)
        g.drop()?.let { BugNow.setSpot(it) }
        BugNow.uncover()
        assertEquals(0, store.saves)
        assertEquals(BugSpot(0.3f, 0.5f), BugNow.spot)
    }

    /**
     * Round 3 (P-601-9 = C-7): while a sheet or a Setup step is up, the tab that stands in for their plate is tap-only: a
     * hold or a drag, along the edge or inward, moves nothing and writes nothing, and the plate is back at their spot when
     * it closes. A spot the user docked by hand is not a stand-in: it drags as anywhere.
     */
    @Test fun theStandInTabOnASheetOrSetupIsTapOnly() {
        val store = Store()
        BugNow.load(store)
        val placed = BugSpot(0.3f, 0.5f)
        BugNow.setSpot(placed); store.saves = 0
        val drags = listOf(
            "up along the edge" to listOf(0f to -120 * k),
            "down along the edge" to listOf(0f to 60 * k, 0f to 40 * k),
            "inward to mid-screen" to listOf(-150 * k to -40 * k),
            "in, then pushed back flat" to listOf(-40 * k to 0f, 60 * k to -30 * k),
        )
        for ((name, moves) in drags) {
            BugNow.cover()
            // the hold-drag as BugButton runs it
            val g = BugNow.holdDrag(sc, slop)
            g?.let { for ((dx, dy) in moves) it.move(dx, dy) }
            BugNow.letGo(g)
            assertEquals("$name: still the stand-in tab at their plate's height while the sheet is up", BugBounds.now(sc, placed, null, true), BugBounds.now(sc, BugNow.spot, null, BugNow.covered))
            BugNow.uncover()
            assertEquals("$name: their plate where it was once the sheet closes", placed, BugNow.spot)
        }
        assertEquals("nothing written to BugPrefs", 0, store.saves)
        BugNow.cover()
        assertNull("a hold on the stand-in tab does not lift it", BugNow.holdDrag(sc, slop))
        BugNow.uncover()
        assertEquals(BugBounds.drawn(sc, placed), BugBounds.now(sc, BugNow.spot, null, BugNow.covered).drawn)
        // a spot the user docked to the left by hand shows as itself on a sheet, so it drags as anywhere (dragged in = a plate)
        BugNow.setSpot(BugSpot(0f, 0.4f, -1)); store.saves = 0
        BugNow.cover()
        val left = BugNow.holdDrag(sc, slop)!!
        left.move(120 * k, 0f)
        BugNow.letGo(left)
        BugNow.uncover()
        assertEquals(1, store.saves)
        assertEquals(0, BugNow.spot.dock)
        // and with no sheet up the plate drags as always
        val free = BugNow.holdDrag(sc, slop)!!
        free.move(0f, -100 * k)
        BugNow.letGo(free)
        assertEquals(2, store.saves)
    }

    /**
     * Round 3 (P-601-8 = N-7): while the finger is still inside the touch slop the preview is the spot as it is, so what
     * the user sees under the finger always equals what a let-go makes, a slow tap on the tab included.
     */
    @Test fun insideTheSlopThePreviewIsTheSpotAsItIs() {
        // hold the docked tab and drift 4 dp inward: the preview is still the tab, and the let-go keeps the tab
        val tab = BugSpot(1f, 0.6f, 1)
        val t = BugDrag(sc, tab, slop)
        t.move(-4 * k, 0f)
        val seen = BugBounds.now(sc, tab, t.x to t.y, covered = false, moved = t.moved)
        assertEquals("the preview 4 dp in", 1, seen.dock)
        assertEquals(BugBounds.drawn(sc, tab), seen.drawn)
        assertNull("the let-go keeps the tab", t.drop())
        // the rule everywhere: from the right tab, the left tab, the plate at home and mid-screen, drifts of 0 to 12 dp in
        // 16 directions: the preview's shape is the let-go's, and inside the slop it is drawn exactly where it was
        for (from in listOf(tab, BugSpot(0f, 0.3f, -1), BugSpot.DEFAULT, BugSpot(0.5f, 0.5f))) {
            for (len in listOf(0f, 1f, 2f, 4f, 6f, 7.9f, 8.1f, 10f, 12f)) for (a in 0 until 16) {
                val ang = a * Math.PI / 8
                val g = BugDrag(sc, from, slop)
                g.move(len * k * kotlin.math.cos(ang).toFloat(), len * k * kotlin.math.sin(ang).toFloat())
                val now = BugBounds.now(sc, from, g.x to g.y, covered = false, moved = g.moved)
                val after = g.drop() ?: from
                assertEquals("from $from, $len dp at ${a * 22.5} deg", BugBounds.now(sc, after, null, false).dock, now.dock)
                if (!g.moved) assertEquals("from $from, $len dp at ${a * 22.5} deg", BugBounds.drawn(sc, from), now.drawn)
            }
        }
    }
}

/** Round 2 (P-601-6): the drag-to-dock preview at 411 dp: held 5 dp from the edge (still the plate), then pushed flat (the tab). */
class BugDragShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = BugFrames.large, useDeviceResolution = true)

    @After fun clean() { LookNow.look = AirLook.CLEAR; BugNow.reset() }

    private fun held(name: String, gapDp: Float) {
        try {
            paparazzi.snapshot(name) {
                CompositionLocalProvider(LocalBugDrag provides { s -> Offset(s.w - (BugBounds.PLATE_W_DP + gapDp) * s.dp, BugBounds.plate(s, BugSpot(1f, 0.55f)).top) }) {
                    BugFrames.App(0, emptyList())
                }
            }
        } finally { LookNow.look = AirLook.CLEAR }
    }

    @Test fun dragNearTheEdge411() = held("drag-near-edge", 5f)
    @Test fun dragPushedFlat411() = held("drag-pushed-flat", 0f)
}
