package app.small.airlive

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 6.0.1 bug button: the auto line, the page names, where the button may sit, what is kept, what Send hands over. */
class BugTest {
    @After fun clean() = BugNow.reset()

    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ZonedDateTime.of(2026, 12, 20, 4, 30, 0, 0, zone)
    private val v = "Air Live ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    @Test fun lineNamesVersionPageTimeAndBand() {
        val synced = now.minusMinutes(18).toInstant()
        assertEquals("$v · MOVE · Sun 20 Dec 04:30 phone time · band linked, synced 04:12",
            BugLine.line(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, "MOVE", now, true, synced, false))
        assertEquals("$v · HEART > Heart alerts · Sun 20 Dec 04:30 phone time · band not linked, synced 04:12",
            BugLine.line(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, "HEART > Heart alerts", now, false, synced, false))
    }

    @Test fun syncOnAnotherDayNamesTheDayAndNoSyncSaysSo() {
        val yesterday = now.minusHours(7).toInstant() // Sat 19 Dec 21:30
        assertTrue(BugLine.line("6.0.1", 41, "MOVE", now, true, yesterday, false).endsWith("band linked, synced Sat 19 Dec 21:30"))
        assertTrue(BugLine.line("6.0.1", 41, "MOVE", now, false, null, false).endsWith("band not linked, not synced yet"))
        assertTrue(BugLine.line("6.0.1", 41, "MOVE", now, false, null, true).endsWith("not synced yet · sample data on"))
    }

    @Test fun pageNamesForTheFiveTabsAndHeartAlerts() {
        assertEquals(listOf("MOVE", "HEART", "WORKOUTS", "SLEEP", "WEEK"), (0..4).map { BugLine.page(it, null, null) })
        assertEquals("HEART > Heart alerts", BugLine.page(1, "alerts", "Heart alerts"))
        // a page with no title bar: its id in words; outside the tabs: Setup
        assertEquals("HEART > Heart now", BugLine.page(1, "heart-now", null))
        assertEquals("Setup", BugLine.page(null, null, null))
    }

    @Test fun pageFollowsTheTabsAndTheNewestTitleBar() {
        BugNow.at(1, "alerts")
        val k = BugNow.pushTitle("Heart alerts")
        assertEquals("HEART > Heart alerts", BugNow.page())
        // a page leaving under a transition drops out when it goes
        val k2 = BugNow.pushTitle("Zones")
        BugNow.dropTitle(k2)
        assertEquals("HEART > Heart alerts", BugNow.page())
        BugNow.dropTitle(k)
        BugNow.at(0, null)
        assertEquals("MOVE", BugNow.page())
    }

    @Test fun lineHasNoHealthNumbers() {
        val st = RedSample.full
        val line = BugLine.of(st, "MOVE", now.toInstant().toEpochMilli(), zone, false)
        // take out the version, the phone time and the sync time: no other digit may be left (no bpm, steps, sleep...)
        val rest = line.replace("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", "")
            .replace(Regex("""[A-Z][a-z]{2} \d{1,2} [A-Z][a-z]{2} \d\d:\d\d"""), "").replace(Regex("""synced \d\d:\d\d"""), "synced")
        assertFalse("a number in the auto line: $line", rest.any { it.isDigit() })
        assertTrue(line.contains(if (st.connected) "band linked" else "band not linked"))
    }

    @Test fun shareTextIsNoteThenLine() {
        assertEquals("Graph is cut off\n\nL", BugLine.text("  Graph is cut off \n", "L"))
        assertEquals("L", BugLine.text("   ", "L"))
    }

    @Test fun sendIsAJpegWithAReadGrantAndTheText() {
        val s = BugShareSpec.of("Graph is cut off", "L", picture = true)
        assertEquals("android.intent.action.SEND", s.action)
        assertEquals("image/jpeg", s.type)
        assertTrue(s.readGrant && s.hasPicture)
        assertEquals("Graph is cut off\n\nL", s.text)
        // the capture failed: the text goes alone, nothing to grant
        val t = BugShareSpec.of("", "L", picture = false)
        assertEquals("text/plain", t.type)
        assertFalse(t.readGrant || t.hasPicture)
    }

    // ------------------------------------------------------------ where the button sits and what takes touches

    /** A 411 x 914 dp phone at 2.75 px/dp: status bar 24 dp, tab bar 87 dp with the navigation bar under it. */
    private val k = 2.75f
    private val sc = BugScreen(411 * k, 914 * k, 24 * k, 87 * k, k)
    private fun dp(px: Float) = px / k

    @Test fun firstSpotIsThePlateBottomRight10dpInAnd6dpAboveTheTabBar() {
        assertEquals(0, BugSpot.DEFAULT.dock)
        val p = BugBounds.drawn(sc, BugSpot.DEFAULT)
        assertEquals(44f, dp(p.width), 0.01f); assertEquals(36f, dp(p.height), 0.01f)
        assertEquals(10f, dp(sc.w - p.right), 0.01f)
        assertEquals(6f, dp(sc.h - sc.bottom - p.bottom), 0.01f)
    }

    @Test fun thePlateTakesTouchesOnA48dpBoxCentredOnItNoMore() {
        for (s in listOf(BugSpot.DEFAULT, BugSpot(0f, 0f), BugSpot(0.4f, 0.3f))) {
            val p = BugBounds.drawn(sc, s); val t = BugBounds.touch(sc, s)
            assertEquals(48f, dp(t.width), 0.01f); assertEquals(48f, dp(t.height), 0.01f)
            assertEquals((p.left + p.right) / 2f, (t.left + t.right) / 2f, 0.01f)
            assertEquals((p.top + p.bottom) / 2f, (t.top + t.bottom) / 2f, 0.01f)
            // on the screen, under the status bar and never over the tab bar
            assertTrue(t.left >= 0f && t.right <= sc.w && t.top >= sc.top && t.bottom <= sc.h - sc.bottom + 0.01f)
        }
        // the first spot's box: 8 dp in from the right edge, its bottom on the tab bar's top
        val t = BugBounds.touch(sc, BugSpot.DEFAULT)
        assertEquals(8f, dp(sc.w - t.right), 0.01f)
        assertEquals(sc.h - sc.bottom, t.bottom, 0.01f)
    }

    @Test fun theDockedTabTakesTouchesOnA24x56dpStripFlushToItsEdge() {
        for (side in listOf(1, -1)) {
            val s = BugSpot(if (side > 0) 1f else 0f, 0.6f, side)
            val d = BugBounds.drawn(sc, s); val t = BugBounds.touch(sc, s)
            assertEquals(16f, dp(d.width), 0.01f); assertEquals(44f, dp(d.height), 0.01f)
            assertEquals(24f, dp(t.width), 0.01f); assertEquals(56f, dp(t.height), 0.01f)
            if (side > 0) { assertEquals(sc.w, d.right, 0.01f); assertEquals(sc.w, t.right, 0.01f) }
            else { assertEquals(0f, d.left, 0.01f); assertEquals(0f, t.left, 0.01f) }
            assertEquals((d.top + d.bottom) / 2f, (t.top + t.bottom) / 2f, 0.01f)
            assertTrue(t.top >= sc.top && t.bottom <= sc.h - sc.bottom + 0.01f)
        }
    }

    /** Round 2 (P-601-6): it docks only when pushed flat against an edge (1 dp or less), never at 2 to 9 dp of drift. */
    @Test fun itDocksOnlyWhenPushedFlatAgainstAnEdge() {
        val y = 900f
        fun dropAt(gapRightDp: Float) = BugBounds.drop(sc, sc.w - 44 * k - gapRightDp * k, y)
        fun dropLeft(gapDp: Float) = BugBounds.drop(sc, gapDp * k, y)
        // the first spot itself (10 dp in) stays a plate; so does anything down to 1.1 dp from the edge (kept 10 dp in)
        for (g in listOf(10f, 9f, 8.1f, 7.9f, 7f, 5f, 2f, 1.1f)) assertEquals("let go $g dp from the right edge", 0, dropAt(g).dock)
        // flat against it (1 dp or less, or pushed past it): docked
        for (g in listOf(1f, 0.5f, 0f, -300f)) assertEquals("let go $g dp from the right edge", 1, dropAt(g).dock)
        for (g in listOf(7.9f, 2f, 1.1f)) assertEquals(0, dropLeft(g).dock)
        for (g in listOf(1f, 0f, -300f)) assertEquals(-1, dropLeft(g).dock)
        // a plate let go between 1 and 10 dp from the edge is kept 10 dp in
        for (g in listOf(9f, 7.9f, 3f, 1.1f)) assertEquals(10f, dp(sc.w - BugBounds.drawn(sc, dropAt(g)).right), 0.01f)
        // let go mid-screen: it stays exactly there
        val mid = BugBounds.drop(sc, 500f, 900f)
        assertEquals(0, mid.dock)
        val p = BugBounds.drawn(sc, mid)
        assertEquals(500f, p.left, 0.5f); assertEquals(900f, p.top, 0.5f)
        // docked, the tab sits at the plate's height
        val docked = BugBounds.drawn(sc, BugBounds.drop(sc, sc.w - 44 * k, 900f))
        assertEquals(900f + 18 * k, (docked.top + docked.bottom) / 2f, 0.5f)
    }

    @Test fun anyDropLandsOnTheScreenUnderTheStatusBarAndOffTheTabBar() {
        val xs = listOf(-5000f, -1f, 0f, 3f, 200f, 565f, sc.w - 44 * k, sc.w, sc.w + 900f, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)
        val ys = listOf(-5000f, 0f, sc.top - 1f, sc.top + 10f, 1200f, sc.h - sc.bottom - 30f, sc.h - sc.bottom, sc.h - 10f, sc.h + 400f, Float.NaN, Float.POSITIVE_INFINITY)
        for (dx in xs) for (dy in ys) {
            val s = BugBounds.drop(sc, dx, dy)
            val t = BugBounds.touch(sc, s); val d = BugBounds.drawn(sc, s)
            assertTrue("x ${t.left}..${t.right} for $dx", t.left >= 0f && t.right <= sc.w + 0.01f)
            assertTrue("under the status bar: ${t.top} for $dy", t.top >= sc.top - 0.01f)
            assertTrue("off the tab bar: ${t.bottom} for $dy", t.bottom <= sc.h - sc.bottom + 0.01f)
            assertTrue("drawn 6 dp clear: $d for $dy", d.top >= sc.top + 6 * k - 0.01f && d.bottom <= sc.h - sc.bottom - 6 * k + 0.01f)
            assertTrue(s.fx in 0f..1f && s.fy in 0f..1f && s.dock in -1..1)
        }
    }

    @Test fun aScreenTooSmallStillKeepsTheButtonOnIt() {
        val tiny = BugScreen(100f, 150f, 66f, 240f, 2.75f)
        for (s in listOf(BugSpot.DEFAULT, BugBounds.drop(tiny, 9999f, 9999f), BugSpot(1f, 0.5f, 1), BugSpot(0f, 0.5f, -1))) {
            val d = BugBounds.drawn(tiny, s)
            assertTrue("$s -> $d", d.left >= 0f && d.top >= 0f)
        }
    }

    // ------------------------------------------------------------ a touch on it: tap, a swipe, a hold-drag (C-5 c)

    private val slop = 8f * k

    @Test fun upWithinTheSlopBeforeTheHoldIsATap() {
        assertEquals(null, BugTouch.early(present = true, pressed = true, moved = 0f, slop = slop))
        assertEquals(null, BugTouch.early(true, true, slop - 1f, slop))
        assertEquals(BugTouch.TAP, BugTouch.early(true, false, 0f, slop))
        assertEquals(BugTouch.TAP, BugTouch.early(true, false, slop, slop))
    }

    @Test fun movedPastTheSlopFirstIsNothingAScrollThatBeganOnIt() {
        assertEquals(BugTouch.NONE, BugTouch.early(true, true, slop + 1f, slop))
        // let go after moving: still nothing, not a tap
        assertEquals(BugTouch.NONE, BugTouch.early(true, false, slop + 1f, slop))
        // the pointer taken away (cancelled)
        assertEquals(BugTouch.NONE, BugTouch.early(false, false, 0f, slop))
    }

    /**
     * A gesture as the button reads it: samples before the hold time, then (held) moves of the finger, then let go
     * (null = the hold moved nothing). The drag has the real touch slop, as BugButton gives it (N-8).
     */
    private fun play(early: List<Triple<Boolean, Float, Float>>, held: Boolean, moves: List<Pair<Float, Float>>, from: BugSpot = BugNow.spot): Pair<BugTouch, BugSpot?> {
        var first: BugTouch? = null
        for ((pressed, mx, my) in early) { first = BugTouch.early(true, pressed, kotlin.math.hypot(mx, my), slop); if (first != null) break }
        val kind = first ?: if (held) BugTouch.HOLD else return BugTouch.NONE to null
        if (kind != BugTouch.HOLD) return kind to null
        val g = BugDrag(sc, from, slop)
        for ((dx, dy) in moves) g.move(dx, dy)
        return kind to g.drop()
    }

    @Test fun aHoldThenDragMovesItAndLetGoDocksOrKeepsIt() {
        // a tap, a scroll that began on it, then holds
        assertEquals(BugTouch.TAP to null, play(listOf(Triple(true, 2f, 1f), Triple(false, 3f, 1f)), held = false, moves = emptyList()))
        assertEquals(BugTouch.NONE to null, play(listOf(Triple(true, 4f, 40f)), held = false, moves = emptyList()))
        // held, dragged 200 dp left and 300 dp up: a plate there
        val (k1, mid) = play(listOf(Triple(true, 1f, 1f)), held = true, moves = List(20) { -10 * k to -15 * k })
        assertEquals(BugTouch.HOLD, k1)
        val p0 = BugBounds.drawn(sc, BugSpot.DEFAULT); val p1 = BugBounds.drawn(sc, mid!!)
        assertEquals(0, mid.dock)
        assertEquals(p0.left - 200 * k, p1.left, 1f); assertEquals(p0.top - 300 * k, p1.top, 1f)
        // held, dragged right past the edge: docks to the right
        val (_, right) = play(emptyList(), held = true, moves = listOf(30 * k to 0f))
        assertEquals(1, right!!.dock)
        // dragged from the docked tab back in 60 dp: a plate again
        val (_, back) = play(emptyList(), held = true, moves = listOf(-60 * k to 0f), from = right)
        assertEquals(0, back!!.dock)
        // all the way to the left edge: docks left
        val (_, left) = play(emptyList(), held = true, moves = listOf(-5000f to 0f))
        assertEquals(-1, left!!.dock)
    }

    /** Round 2 (P-601-6): moving it up off a card with a thumb that drifts 3 dp right leaves it a plate, 10 dp in. */
    @Test fun aMoveUpWithRightDriftStaysAPlate() {
        val (_, up) = play(listOf(Triple(true, 1f, 0f)), held = true, moves = List(20) { 0.15f * k to -10 * k })
        val p0 = BugBounds.drawn(sc, BugSpot.DEFAULT); val p1 = BugBounds.drawn(sc, up!!)
        assertEquals("a plate after a move up with 3 dp right drift", 0, up.dock)
        assertEquals(10f, dp(sc.w - p1.right), 0.01f)
        assertEquals(p0.top - 200 * k, p1.top, 1f)
        // drift of up to 9 dp right on the way never docks it either
        for (drift in listOf(2f, 5f, 8f, 8.9f)) {
            val (_, s) = play(emptyList(), held = true, moves = listOf(drift * k to -200 * k))
            assertEquals("$drift dp of right drift", 0, s!!.dock)
        }
    }

    /** Round 2 (P-601-6): a slow tap (a press past the hold time, 3 dp of drift as the finger lifts) keeps the plate where it was. */
    @Test fun aSlowTapWithDriftKeepsThePlateWhereItWas() {
        val (kind, s) = play(listOf(Triple(true, 0.5f, 0.5f)), held = true, moves = listOf(3 * k to 0f))
        assertEquals(BugTouch.HOLD, kind)
        // N-8: the slow-tap rule itself (the finger never left the touch slop, so the hold moved nothing and nothing is
        // let go), not the 10 dp keep-in clamp that a 3 dp drift to the right would also meet
        assertNull("a slow tap with 3 dp of drift lets go of nothing", s)
        // up and to the left, where no clamp would hold it in place: the same
        assertNull(play(listOf(Triple(true, 0.5f, 0.5f)), held = true, moves = listOf(-3 * k to -3 * k)).second)
    }

    /** Round 2 (P-601-6): pushed flat against the edge (9 dp past its home) it docks; 8.5 dp is not enough. */
    @Test fun aPushFlatAgainstTheEdgeDocksIt() {
        assertEquals(1, play(emptyList(), held = true, moves = listOf(9 * k to 0f)).second!!.dock)
        assertEquals(1, play(emptyList(), held = true, moves = listOf(4 * k to -100 * k, 6 * k to 0f)).second!!.dock)
        assertEquals(0, play(emptyList(), held = true, moves = listOf(8.5f * k to 0f)).second!!.dock)
        // and the tab is undocked by holding it and dragging it in
        val tab = play(emptyList(), held = true, moves = listOf(30 * k to 0f)).second!!
        assertEquals(1, tab.dock)
        assertEquals(0, play(emptyList(), held = true, moves = listOf(-20 * k to 0f), from = tab).second!!.dock)
    }

    @Test fun aDragPastAnEdgeDoesNotStickTheFingerBackMovesItAtOnce() {
        // N-3: 300 dp past the top, then 20 dp back down: the plate comes 20 dp down at once (it was not left 300 dp behind)
        val g = BugDrag(sc, BugSpot(0.5f, 0.5f))
        g.move(0f, -5000f)
        val top = g.y
        assertEquals(sc.top + 6 * k, top, 0.01f)
        g.move(0f, 20 * k)
        assertEquals(top + 20 * k, g.y, 0.01f)
        // and sideways the same at the right edge
        g.move(5000f, 0f)
        val right = g.x
        g.move(-15 * k, 0f)
        assertEquals(right - 15 * k, g.x, 0.01f)
    }

    // ------------------------------------------------------------ kept across a restart (BugPrefs, C-5 c)

    /** A SharedPreferences kept in a map: what BugPrefs writes is what the next start's BugPrefs reads. */
    private class MapPrefs : android.content.SharedPreferences {
        val m = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(m)
        override fun getString(key: String?, defValue: String?) = m[key] as String? ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = m[key] as Int? ?: defValue
        override fun getLong(key: String?, defValue: Long) = m[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float) = m[key] as Float? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = m[key] as Boolean? ?: defValue
        override fun contains(key: String?) = m.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
            val put = HashMap<String, Any?>()
            override fun putString(key: String, value: String?) = apply { put[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { put[key] = values }
            override fun putInt(key: String, value: Int) = apply { put[key] = value }
            override fun putLong(key: String, value: Long) = apply { put[key] = value }
            override fun putFloat(key: String, value: Float) = apply { put[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { put[key] = value }
            override fun remove(key: String) = apply { put[key] = null }
            override fun clear() = apply { m.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { m.putAll(put) }
        }
    }

    @Test fun spotAndSwitchSurviveARestartThroughBugPrefs() {
        val disk = MapPrefs()
        BugNow.load(BugPrefs(disk))
        assertTrue(BugNow.on); assertEquals(BugSpot.DEFAULT, BugNow.spot)
        // a hold-drag to the left edge (docked) and the switch off
        val g = BugDrag(sc, BugNow.spot)
        g.move(-5000f, -200 * k)
        BugNow.setSpot(g.drop()!!)
        BugNow.setOn(false)
        val kept = BugNow.spot
        assertEquals(-1, kept.dock)
        BugNow.reset() // the process goes
        assertTrue(BugNow.on); assertEquals(BugSpot.DEFAULT, BugNow.spot)
        BugNow.load(BugPrefs(disk)) // the next start
        assertEquals(kept, BugNow.spot)
        assertFalse(BugNow.on)
        assertEquals(0f, BugBounds.drawn(sc, BugNow.spot).left, 0.01f)
        // a free plate too
        BugNow.setSpot(BugBounds.drop(sc, 300f, 700f))
        BugNow.reset(); BugNow.load(BugPrefs(disk))
        val p = BugBounds.drawn(sc, BugNow.spot)
        assertEquals(0, BugNow.spot.dock); assertEquals(300f, p.left, 0.5f); assertEquals(700f, p.top, 0.5f)
    }

    // ------------------------------------------------------------ the note not sent yet (P-601-3)

    @Test fun anUnsentNoteComesBackWithin10MinutesUntilSentOrCancelled() {
        val t0 = 1_000_000L
        assertEquals("", BugNow.draft(t0))
        // Send handed it to the share sheet; the user backed out of it: the next tap within 10 min starts with it
        BugNow.keepDraft("Graph is cut off", t0)
        assertEquals("Graph is cut off", BugNow.draft(t0 + 60_000L))
        assertEquals("Graph is cut off", BugNow.draft(t0 + BugNow.DRAFT_KEEP_MS))
        assertEquals("", BugNow.draft(t0 + BugNow.DRAFT_KEEP_MS + 1))
        // an app was picked in the share sheet (BugPicked) or Cancel was tapped: gone
        BugNow.keepDraft("Graph is cut off", t0)
        BugNow.clearDraft()
        assertEquals("", BugNow.draft(t0 + 1))
        // a blank note keeps nothing
        BugNow.keepDraft("   ", t0)
        assertEquals("", BugNow.draft(t0 + 1))
    }

    // ------------------------------------------------------------ the one cache JPEG (C-3) and the FileProvider path (C-5 b)

    @Test fun appStartDeletesOnlyPicturesOlderThanTheShareKeepTime() {
        val dir = java.nio.file.Files.createTempDirectory("bug").toFile()
        try {
            val now = 10_000_000_000L
            val fresh = java.io.File(dir, "air-live-report-1.jpg").apply { writeText("x"); setLastModified(now - 5 * 60_000L) }
            val old = java.io.File(dir, "air-live-report-0.jpg").apply { writeText("x"); setLastModified(now - AppFiles.SHARE_KEEP_MS - 60_000L) }
            BugShare.prune(dir, now)
            assertTrue("a picture an app may still read stays", fresh.exists())
            assertFalse("one older than ${AppFiles.SHARE_KEEP_MS / 60_000} min goes", old.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun fileProviderCachePathIsTheBugFolder() {
        val f = java.io.File("src/main/res/xml/file_paths.xml")
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
        val paths = doc.getElementsByTagName("cache-path")
        val bug = (0 until paths.length).map { paths.item(it) as org.w3c.dom.Element }.filter { it.getAttribute("name") == "bug" }
        assertEquals("one cache-path named bug", 1, bug.size)
        assertEquals("${BugShare.DIR}/", bug[0].getAttribute("path"))
        // the manifest's provider uses this file and the authority the share uri is built with
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:authorities=\"${AppFiles.AUTH}\""))
        assertTrue(manifest.contains("@xml/file_paths"))
    }
}
