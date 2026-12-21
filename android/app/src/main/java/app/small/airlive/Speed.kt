package app.small.airlive

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.metrics.performance.JankStats
import androidx.metrics.performance.PerformanceMetricsState
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Air Live 3.4 "speed" (M7, M9): the screen runs at its top refresh rate while something moves and drops back when the
 * app is still; a frame meter (off until switched on, on DATA) records every frame's time per page on the phone.
 */

/** One page's frames: count, late frames, and the frame time at the middle, 95th and 99th percentile (ms). */
data class PageFrames(val page: String, val frames: Int, val slow: Int, val p50: Float, val p95: Float, val p99: Float, val recomp: Float? = null) {
    val slowPct: Float get() = if (frames == 0) 0f else slow * 100f / frames
}

data class MeterUi(val on: Boolean = false, val pages: List<PageFrames> = emptyList(), val hz: Float? = null, val topHz: Float? = null)

/**
 * The frame meter's numbers: per page, a histogram of frame times in quarter milliseconds up to 100 ms (pure, so it is
 * tested off the phone). Kept in the app's files; "copy report" puts the readout on the clipboard.
 */
class FrameMeter(private val file: File?) {
    companion object {
        const val BUCKETS = 400 // 0.25 ms each: 0 .. 100 ms, the last one holds everything slower
        /** The last frames' times (ms) for the strip under the page name, read in the draw phase only. */
        val recent = FloatArray(120)
        @Volatile var recentAt = 0
    }

    @Volatile var on = false
    @Volatile var hz: Float = 60f
    @Volatile var topHz: Float = 60f
    private val hist = HashMap<String, IntArray>()
    private val slow = HashMap<String, Int>()
    private val recomp = HashMap<String, Pair<Long, Long>>() // recompositions, over nanoseconds

    @Synchronized
    fun frame(page: String, ms: Float, late: Boolean) {
        if (!on) return
        val h = hist.getOrPut(page) { IntArray(BUCKETS) }
        h[(ms * 4).toInt().coerceIn(0, BUCKETS - 1)]++
        if (late) slow[page] = (slow[page] ?: 0) + 1
        recent[recentAt % recent.size] = ms
        recentAt++
    }

    @Synchronized
    fun recompositions(page: String, n: Long, nanos: Long) {
        if (!on) return
        val (a, b) = recomp[page] ?: (0L to 0L)
        recomp[page] = (a + n) to (b + nanos)
    }

    /** The frame time below which [p] of the frames fall (ms, from the histogram's bucket edges). */
    fun pct(h: IntArray, p: Double): Float {
        val total = h.sum()
        if (total == 0) return 0f
        val want = (total * p).let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) }
        var acc = 0
        for (i in h.indices) {
            acc += h[i]
            if (acc >= want) return (i + 1) / 4f
        }
        return BUCKETS / 4f
    }

    @Synchronized
    fun pages(): List<PageFrames> = hist.map { (p, h) ->
        val r = recomp[p]?.takeIf { it.second > 0 }?.let { it.first * 1e9f / it.second }
        PageFrames(p, h.sum(), slow[p] ?: 0, pct(h, 0.5), pct(h, 0.95), pct(h, 0.99), r)
    }.sortedByDescending { it.frames }

    fun ui() = MeterUi(on, pages(), hz, topHz)

    fun report(): String = buildString {
        append("Air Live frame meter, refresh ${hz.roundToInt()} Hz (top ${topHz.roundToInt()} Hz)\n")
        append("page: frames, late %, p50 / p95 / p99 ms, recompositions a second\n")
        for (p in pages()) append(String.format(Locale.US, "%s: %d, %.1f %%, %.2f / %.2f / %.2f, %s\n", p.page, p.frames, p.slowPct, p.p50, p.p95, p.p99, p.recomp?.let { String.format(Locale.US, "%.1f", it) } ?: "-"))
    }

    @Synchronized
    fun load() {
        try {
            val l = file?.takeIf { it.exists() }?.zLines() ?: return
            on = l.firstOrNull() == "on"
            for (row in l.drop(1)) {
                val p = row.split('|')
                if (p.size != 3) continue
                hist[p[0]] = p[2].split(',').map { it.toInt() }.toIntArray().takeIf { it.size == BUCKETS } ?: continue
                slow[p[0]] = p[1].toInt()
            }
        } catch (_: Exception) {}
    }

    @Synchronized
    fun save() {
        try {
            file?.zWrite((if (on) "on" else "off") + "\n" + hist.entries.joinToString("") { (p, h) -> "$p|${slow[p] ?: 0}|${h.joinToString(",")}\n" })
        } catch (_: Exception) {}
    }

    @Synchronized
    fun clear() { hist.clear(); slow.clear(); recomp.clear() }
}

/**
 * M7: asks for the display's top refresh rate while anything moves ([poke]: touch, a page turn, a live beat, a history
 * animation) and drops back 2 s after the last movement. Android 15+: the view's frame-rate category; older: the
 * window's preferred display mode with the highest rate at the current resolution.
 */
object Hz {
    @Volatile var lastMove = 0L
    @Volatile var lite = false
    /** 4.2: the display's refresh rate now (the slow-phone watch's frame budget). */
    @Volatile var now = 60f
    private var high: Boolean? = null

    fun poke() { lastMove = android.os.SystemClock.uptimeMillis() }

    /** Called every half second by the screen. */
    fun apply(a: Activity, still: Boolean) {
        val want = !still && !lite && android.os.SystemClock.uptimeMillis() - lastMove < 2_000
        if (want == high) return
        high = want
        try {
            if (Build.VERSION.SDK_INT >= 35) {
                val v = (a.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)) ?: a.window.decorView
                v.requestedFrameRate = if (want) View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
            } else {
                val d = a.window.decorView.display ?: return
                val cur = d.mode
                val best = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }.maxByOrNull { it.refreshRate }
                val lp = a.window.attributes
                lp.preferredDisplayModeId = if (want && best != null) best.modeId else 0
                a.window.attributes = lp
            }
        } catch (_: Exception) {}
    }

    fun rates(a: Activity): Pair<Float, Float>? = try {
        val d = a.window.decorView.display
        d?.let { it.refreshRate to (it.supportedModes.maxOfOrNull { m -> m.refreshRate } ?: it.refreshRate) }
    } catch (_: Exception) { null }
}

/**
 * M9: how often each page's root recomposes. A page should recompose only when its data changes (the engine's state
 * once a second, a new reading); its motion is read in the draw phase. The frame meter shows the rate a second.
 */
object Recomp {
    private val n = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    fun hit(page: String) { n.getOrPut(page) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet() }
    /** The count since the last take (and starts again). */
    fun take(page: String): Long = n[page]?.getAndSet(0) ?: 0L
    fun clear() = n.clear()
}

/** Counts each recomposition of the scope it sits in under [page]. */
@Composable
internal fun Probe(page: String) {
    SideEffect { Recomp.hit(page) }
}

/** M9: JankStats on the screen's window, feeding [FrameMeter] with the page each frame belonged to. */
class MeterHook(private val a: Activity, private val meter: FrameMeter) {
    private var stats: JankStats? = null
    @Volatile private var current = "LIVE"
    private var since = System.nanoTime()

    fun page(name: String) {
        current = name
        Recomp.clear()
        since = System.nanoTime()
        try { PerformanceMetricsState.getHolderForHierarchy(a.window.decorView).state?.putState("page", name) } catch (_: Exception) {}
    }

    /** Files the shown page's recompositions since the last call (twice a second while the meter is on). */
    fun sample() {
        val now = System.nanoTime()
        if (meter.on) meter.recompositions(current, Recomp.take(current), now - since)
        since = now
    }

    fun set(on: Boolean) {
        if (on && stats == null) {
            stats = try {
                JankStats.createAndTrack(a.window) { f ->
                    val page = f.states.firstOrNull { it.key == "page" }?.value ?: "?"
                    meter.frame(page, f.frameDurationUiNanos / 1_000_000f, f.isJank)
                }
            } catch (_: Exception) { null }
        }
        stats?.isTrackingEnabled = on
    }
}
