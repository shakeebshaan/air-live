package app.small.airlive

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * 6.0.1: the floating bug button. One button over every Air Live page, hosted once around the app (BugHost in BugUi.kt),
 * so scrolling never takes it away. Tap = a picture of Air Live's own window without the button, a note sheet and one
 * auto line; Send = Android's share sheet (BugAndroid.kt). This file is the plain logic: where the button sits and what
 * of it takes touches, how a touch on it is read, the auto line, the share text, the kept note and the two settings.
 */

/**
 * Where the button sits. [dock] 0 = the floating plate, its top-left at fractions [fx] across and [fy] down of the room it
 * may take (1, 1 = bottom right, the first spot); 1 / -1 = docked to the right / left edge as a thin tab, at height [fy].
 */
data class BugSpot(val fx: Float, val fy: Float, val dock: Int = 0) {
    companion object {
        /** The plate bottom right: 10 dp in from the right edge, 6 dp above the tab bar. */
        val DEFAULT = BugSpot(1f, 1f, 0)
    }
}

/** A box in px. */
data class BugRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun grow(dx: Float, dy: Float) = BugRect(left - dx, top - dy, right + dx, bottom + dy)
}

/**
 * The screen the button lives on, in px: [w] x [h], the status bar's height ([top]) and what is pinned at the bottom
 * ([bottom]: the tab bar with the navigation bar under it, as last measured), with [dp] px to a dp.
 */
data class BugScreen(val w: Float, val h: Float, val top: Float, val bottom: Float, val dp: Float)

object BugBounds {
    /** The plate (the button as it floats): 44 x 36 dp, its touch box 48 x 48 dp centred on it. */
    const val PLATE_W_DP = 44f
    const val PLATE_H_DP = 36f
    const val TOUCH_DP = 48f
    /** A floating plate keeps this far in from a side edge (its first spot: bottom right, this far from the right edge). */
    const val EDGE_DP = 10f
    /** What the button draws keeps this far under the status bar and above the tab bar (its touch box reaches both). */
    const val GAP_DP = 6f
    /**
     * P-601-6: the plate docks as the tab only when it is pushed flat against a side edge: let go with it this close (its
     * home is [EDGE_DP] in, so that takes a deliberate push of 9 dp or more past it). Drift never docks it.
     */
    const val DOCK_DP = 1f
    /** The docked tab: 16 x 44 dp drawn on the edge; it takes touches on a 24 x 56 dp strip flush to the edge. */
    const val TAB_W_DP = 16f
    const val TAB_H_DP = 44f
    const val TAB_TOUCH_W_DP = 24f
    const val TAB_TOUCH_H_DP = 56f
    /** Extra room under the end of every page, so whatever sits under the plate can be scrolled clear of it. */
    const val ROOM_DP = 56f
    /** The tab bar's height until it has been measured (a page opened from a notification): 6.0's bar is about 87 dp. */
    const val BAR_FALLBACK_DP = 88f

    /** The band what the button draws may take, top to bottom: [GAP_DP] under the status bar, [GAP_DP] above the bar. */
    private fun band(s: BugScreen): Pair<Float, Float> {
        val t = s.top + GAP_DP * s.dp
        return t to (s.h - s.bottom - GAP_DP * s.dp).coerceAtLeast(t)
    }

    /** [lo] + ([hi] - [lo]) x [f], or their middle (never under 0) when the screen is too small for the range. */
    private fun at(lo: Float, hi: Float, f: Float): Float =
        if (hi < lo) ((lo + hi) / 2f).coerceAtLeast(0f) else lo + (hi - lo) * (if (f.isNaN()) 1f else f.coerceIn(0f, 1f))

    private fun frac(v: Float, lo: Float, hi: Float): Float = when {
        v.isNaN() || hi <= lo -> 1f
        else -> ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
    }

    /** The plate drawn at [s] (its dock ignored). */
    fun plate(sc: BugScreen, s: BugSpot): BugRect {
        val pw = PLATE_W_DP * sc.dp; val ph = PLATE_H_DP * sc.dp; val e = EDGE_DP * sc.dp
        val (t, b) = band(sc)
        val x = at(e, sc.w - e - pw, s.fx)
        val y = at(t, b - ph, s.fy)
        return BugRect(x, y, x + pw, y + ph)
    }

    /** The tab drawn on the edge [s] is docked to (the right edge for a free spot). */
    fun tab(sc: BugScreen, s: BugSpot): BugRect {
        val tw = TAB_W_DP * sc.dp; val th = TAB_H_DP * sc.dp
        val (t, b) = band(sc)
        val y = at(t, b - th, s.fy)
        val x = if (s.dock < 0) 0f else sc.w - tw
        return BugRect(x, y, x + tw, y + th)
    }

    /** What the button draws at [s]: the plate, or the tab when docked. */
    fun drawn(sc: BugScreen, s: BugSpot): BugRect = if (s.dock == 0) plate(sc, s) else tab(sc, s)

    /** What takes touches at [s]: the plate's 48 dp box centred on it, or the tab's 24 x 56 dp strip flush to its edge. */
    fun touch(sc: BugScreen, s: BugSpot): BugRect =
        if (s.dock == 0) plateTouch(sc, plate(sc, s))
        else {
            val t = tab(sc, s); val w = TAB_TOUCH_W_DP * sc.dp; val gy = (TAB_TOUCH_H_DP - TAB_H_DP) / 2f * sc.dp
            if (s.dock < 0) BugRect(0f, t.top - gy, w, t.bottom + gy) else BugRect(sc.w - w, t.top - gy, sc.w, t.bottom + gy)
        }

    /** The touch box of a plate drawn at [p]. */
    fun plateTouch(sc: BugScreen, p: BugRect): BugRect =
        p.grow((TOUCH_DP - PLATE_W_DP) / 2f * sc.dp, (TOUCH_DP - PLATE_H_DP) / 2f * sc.dp)

    /** A plate dragged with its top-left at ([x], [y]), kept whole on the screen and inside the band, at every move. */
    fun hold(sc: BugScreen, x: Float, y: Float): Pair<Float, Float> {
        val pw = PLATE_W_DP * sc.dp; val ph = PLATE_H_DP * sc.dp
        val (t, b) = band(sc)
        val maxX = (sc.w - pw).coerceAtLeast(0f); val maxY = (b - ph).coerceAtLeast(t)
        return (if (x.isNaN()) maxX else x.coerceIn(0f, maxX)) to (if (y.isNaN()) maxY else y.coerceIn(t, maxY))
    }

    /** The plate's top-left where a drag of the button at [s] starts: the plate itself, or for the tab the plate on its edge. */
    fun lift(sc: BugScreen, s: BugSpot): Pair<Float, Float> {
        if (s.dock == 0) return plate(sc, s).let { it.left to it.top }
        val ph = PLATE_H_DP * sc.dp
        val t = tab(sc, s)
        val x = if (s.dock < 0) 0f else sc.w - PLATE_W_DP * sc.dp
        return hold(sc, x, (t.top + t.bottom) / 2f - ph / 2f)
    }

    /**
     * Let go with the plate's top-left at ([x], [y]) (anywhere, even off the screen): pushed flat against a side edge
     * (within [DOCK_DP]) it docks there as the tab (at the plate's height); anywhere else it stays a floating plate,
     * [EDGE_DP] in at least.
     */
    fun drop(sc: BugScreen, x: Float, y: Float): BugSpot {
        val pw = PLATE_W_DP * sc.dp; val ph = PLATE_H_DP * sc.dp; val e = EDGE_DP * sc.dp; val near = DOCK_DP * sc.dp + 0.001f
        val (hx, hy) = hold(sc, x, y)
        val (t, b) = band(sc)
        val leftGap = hx; val rightGap = sc.w - (hx + pw)
        val dock = when {
            x.isNaN() -> 0
            rightGap <= near && rightGap <= leftGap -> 1
            leftGap <= near -> -1
            else -> 0
        }
        if (dock == 0) return BugSpot(frac(hx, e, sc.w - e - pw), frac(hy, t, b - ph), 0)
        val th = TAB_H_DP * sc.dp
        return BugSpot(if (dock > 0) 1f else 0f, frac(hy + ph / 2f - th / 2f, t, b - th), dock)
    }

    /**
     * C-6 / P-601-7: their spot as the button shows it: while an in-app sheet or a Setup step is up ([covered]) a plate
     * shows as the right-edge tab at its height (inside those screens' 24 dp side padding, so it covers none of their
     * buttons); a docked spot stays on its own edge. Never saved: when they close it is their plate again.
     */
    fun shown(s: BugSpot, covered: Boolean): BugSpot = if (covered && s.dock == 0) s.copy(dock = 1) else s

    /**
     * What the button is now: dragged with the plate's top-left at [drag], what a let-go there makes (P-601-6: pushed
     * flat against an edge = the tab, drawn under the finger before the user lets go; else the plate right there); not
     * dragged, their spot as [shown]. P-601-8 / N-7: [moved] = the finger has left the touch slop ([BugDrag.moved]);
     * until it has, a let-go changes nothing, so the preview is their spot as it is (the tab stays the tab).
     */
    fun now(sc: BugScreen, spot: BugSpot, drag: Pair<Float, Float>?, covered: Boolean, moved: Boolean = true): BugShape {
        if (drag != null && moved) {
            val d = drop(sc, drag.first, drag.second)
            if (d.dock != 0) return BugShape(d.dock, tab(sc, d), touch(sc, d))
            val (x, y) = hold(sc, drag.first, drag.second)
            val p = BugRect(x, y, x + PLATE_W_DP * sc.dp, y + PLATE_H_DP * sc.dp)
            return BugShape(0, p, plateTouch(sc, p))
        }
        val s = shown(spot, covered)
        return BugShape(s.dock, drawn(sc, s), touch(sc, s))
    }
}

/** The button as drawn now: [dock] 0 = the plate, 1 / -1 = the tab on the right / left edge; [drawn] and its [touch] box, px. */
data class BugShape(val dock: Int, val drawn: BugRect, val touch: BugRect)

/**
 * The first read of a touch on the button, before the hold time is up: let go without moving past the touch slop = a tap;
 * moved past it first (a scroll or a swipe that began on the button) or the pointer gone = nothing; the hold time
 * passing with the finger still down and still = [HOLD] (the drag that moves it).
 */
enum class BugTouch {
    TAP, NONE, HOLD;

    companion object {
        /** One pointer sample before the hold time; null = not decided yet (keep waiting). */
        fun early(present: Boolean, pressed: Boolean, moved: Float, slop: Float): BugTouch? = when {
            !present -> NONE
            moved > slop -> NONE
            !pressed -> TAP
            else -> null
        }
    }
}

/**
 * A hold-drag of the button: the plate follows the finger, kept on the screen at each move; let go = where it stays.
 * [slop]: a finger that never got further than this from where the hold began did not move it (a slow tap).
 */
class BugDrag(private val sc: BugScreen, from: BugSpot, private val slop: Float = 0f) {
    var x: Float; private set
    var y: Float; private set
    init { val (a, b) = BugBounds.lift(sc, from); x = a; y = b }
    private var fx = 0f
    private var fy = 0f
    private var far = 0f

    /** The finger has gone further than [slop] from where the hold began. */
    val moved: Boolean get() = far > slop

    /** The finger moved by ([dx], [dy]) px: the plate's top-left now (clamped each move, so it never sticks past an edge). */
    fun move(dx: Float, dy: Float): Pair<Float, Float> {
        fx += dx; fy += dy
        far = maxOf(far, kotlin.math.hypot(fx, fy))
        val (a, b) = BugBounds.hold(sc, x + dx, y + dy)
        x = a; y = b
        return a to b
    }

    /** Let go: where it stays; null = it was not moved (a slow tap, its drift included): the spot stays exactly as it is. */
    fun drop(): BugSpot? = if (moved) BugBounds.drop(sc, x, y) else null
}

/** Where the switch and the spot are kept (Android: BugPrefs in BugAndroid.kt; tests: a map). */
interface BugStore {
    fun on(): Boolean
    fun spot(): BugSpot
    fun saveOn(on: Boolean)
    fun saveSpot(s: BugSpot)
}

/**
 * The button's state for the whole app: the Settings switch, the spot (both kept in [BugStore]), the note not sent yet,
 * and what the report names: the page on show (set by the tabs and each page's title bar) and the tab bar's height.
 */
object BugNow {
    private var store: BugStore? = null
    private val onState = mutableStateOf(true)
    private val spotState = mutableStateOf(BugSpot.DEFAULT)

    /** Settings > Bug button (on by default). */
    val on: Boolean get() = onState.value
    val spot: BugSpot get() = spotState.value

    /** The activity's start: the kept switch and spot. */
    fun load(s: BugStore) {
        store = s
        onState.value = s.on()
        spotState.value = s.spot()
    }

    fun setOn(v: Boolean) { onState.value = v; store?.saveOn(v) }
    fun setSpot(v: BugSpot) { spotState.value = v; store?.saveSpot(v) }

    /**
     * C-6 / P-601-7: how many in-app sheets and Setup steps are up now (each counts itself while it is composed:
     * BugCover in BugUi.kt). While any is, a plate shows as the right-edge tab ([BugBounds.shown]); nothing is saved.
     */
    private val covers = mutableIntStateOf(0)
    val covered: Boolean get() = covers.intValue > 0
    fun cover() { covers.intValue += 1 }
    fun uncover() { covers.intValue = (covers.intValue - 1).coerceAtLeast(0) }

    /**
     * A hold on the button (past the hold time): the drag of their spot, with the touch slop ([BugDrag]); null = the hold
     * moves nothing. P-601-9 / C-7: while a sheet or a Setup step is up and their spot is a plate, the tab drawn there
     * only stands in for it, so it is tap-only: a hold or a drag neither moves it nor saves anything. A spot the user docked
     * by hand shows as itself there and drags as anywhere.
     */
    fun holdDrag(sc: BugScreen, slop: Float): BugDrag? = if (covered && spot.dock == 0) null else BugDrag(sc, spot, slop)

    /** Let go of a hold: the spot it made is saved; a slow tap or a stand-in hold ([holdDrag] null) saves nothing. */
    fun letGo(g: BugDrag?) { g?.drop()?.let { setSpot(it) } }

    /** Back to the defaults with nothing kept (a fresh process before [load]; tests). */
    fun reset() {
        store = null; onState.value = true; spotState.value = BugSpot.DEFAULT; tab = null; route = null
        synchronized(titles) { titles.clear() }; barPx.floatValue = 0f; draft = null; covers.intValue = 0
    }

    /** A note not sent yet comes back into the next report for this long. */
    const val DRAFT_KEEP_MS = 10 * 60_000L
    @Volatile private var draft: Pair<String, Long>? = null

    /** The note left at [nowMs]: handed to the share sheet (no app picked yet) or the sheet closed with Back. */
    fun keepDraft(note: String, nowMs: Long) { draft = if (note.isBlank()) null else note to nowMs }
    /** The note a tap at [nowMs] starts with: the one left within [DRAFT_KEEP_MS], else empty. */
    fun draft(nowMs: Long): String = draft?.takeIf { nowMs - it.second in 0..DRAFT_KEEP_MS }?.first ?: ""
    /** The share completed (an app was picked) or Cancel was tapped: the note goes. */
    fun clearDraft() { draft = null }

    /** The tab and the screen on top of its stack (null = the tab's own page); both null outside the tabs (Setup). */
    @Volatile var tab: Int? = null
    @Volatile var route: String? = null
    fun at(t: Int?, r: String?) { tab = t; route = r }

    /** The titles of the pages composed now, newest last (a page leaving under a transition drops out when it goes). */
    private val titles = ArrayList<Pair<Long, String>>()
    private var next = 0L
    fun pushTitle(t: String): Long = synchronized(titles) { val k = next++; titles += k to t; k }
    fun dropTitle(k: Long) { synchronized(titles) { titles.removeAll { it.first == k } } }
    fun title(): String? = synchronized(titles) { titles.lastOrNull()?.second }

    /** The tab bar's height in px, the navigation bar included (0 = not measured yet); kept on pages without the bar. */
    val barPx = mutableFloatStateOf(0f)
    fun bar(px: Float) { if (px > 0f && px != barPx.floatValue) barPx.floatValue = px }

    /** What the report names as the page: "MOVE", or "HEART > Heart alerts" for a page under a tab. */
    fun page(): String = BugLine.page(tab, route, title())
}

object BugLine {
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /** The tab's name as the tab bar shows it ("MOVE"), then the page's own title: "HEART > Heart alerts". */
    fun page(tab: Int?, route: String?, title: String?): String {
        val t = tab?.let { RL_TABS.getOrNull(it) }?.uppercase(Locale.ENGLISH) ?: return "Setup"
        if (route == null) return t
        val name = title?.takeIf { it.isNotBlank() } ?: route.substringAfterLast('/').substringAfterLast(':').replace('-', ' ').replaceFirstChar { it.uppercase() }
        return "$t > $name"
    }

    /**
     * The one auto line under the note: "Air Live 6.0.1 (41) · MOVE · Sun 20 Dec 04:30 phone time · band linked, synced
     * 04:12". The band's state and the last sync only, never a health number (the picture already shows the page).
     */
    fun line(version: String, code: Int, page: String, now: ZonedDateTime, linked: Boolean, synced: Instant?, sample: Boolean): String {
        val sync = synced?.atZone(now.zone)?.let { s -> if (s.toLocalDate() == now.toLocalDate()) "synced " + CLOCK.format(s) else "synced " + DAY.format(s) } ?: "not synced yet"
        return "Air Live $version ($code) · $page · ${DAY.format(now)} phone time · band ${if (linked) "linked" else "not linked"}, $sync" +
            if (sample) " · sample data on" else ""
    }

    /** The line for the app's state now. */
    fun of(s: UiState, page: String, nowMs: Long, zone: ZoneId, sample: Boolean): String =
        line(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, page, Instant.ofEpochMilli(nowMs).atZone(zone), s.connected, s.history?.newest, sample)

    /** The shared text: the note (if any), then the auto line. */
    fun text(note: String, line: String): String = note.trim().let { if (it.isEmpty()) line else "$it\n\n$line" }
}

/** What Send hands Android's share sheet (BugShare.intent builds exactly this). */
data class BugSend(val action: String, val type: String, val text: String, val readGrant: Boolean, val hasPicture: Boolean)

object BugShareSpec {
    const val ACTION = "android.intent.action.SEND"
    const val JPEG = "image/jpeg"
    const val TEXT = "text/plain"
    /** The share sheet's title, in the app's language (Lang.words). */
    const val TITLE = "Send the report"

    /** A picture goes as a JPEG with a read grant; without one (the capture failed) only the text goes. */
    fun of(note: String, line: String, picture: Boolean): BugSend =
        BugSend(ACTION, if (picture) JPEG else TEXT, BugLine.text(note, line), readGrant = picture, hasPicture = picture)
}
