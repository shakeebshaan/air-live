package app.small.airlive

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Air Live 4.1, the band itself: A20 "is the band smoothing?" (a 2-minute test of how the band's heart rate steps),
 * A16 link health (signal, dropouts, gaps, battery) and L2 the band buzz (the still alert on the wrist).
 */

// ---------------------------------------------------------------- A20: is the band smoothing?

/** A20's state: readings so far, how many different values, the biggest step between two, how often one repeats. */
data class SmoothRun(
    override val kind: String = "smooth",
    val secs: Int = 0,
    val total: Int = SmoothTest.SECS,
    val n: Int = 0,
    val distinct: Int = 0,
    val maxJump: Int = 0,
    val repeatPct: Int = 0,
    val perMin: Double = 0.0,
    val rrSeen: Boolean = false,
    val last: List<Int> = emptyList(),
    val done: Boolean = false,
) : LabRun {
    /** Sharp = a fresh value most seconds and small honest steps; smoothed = long runs of the same value. */
    val smoothed: Boolean get() = repeatPct >= 50
}

class SmoothTest(private val env: LabEnv) : LabTest {
    companion object {
        const val SECS = 120
    }

    override val kind = "smooth"
    private var t0 = 0L
    private var now = 0L
    private val vals = ArrayList<Int>()
    private var rr = false
    private var stopped = false
    private var started = false
    override val done: Boolean get() = stopped || (started && now - t0 >= SECS * 1000L)

    override fun start(t: Long) { t0 = t; now = t; started = true }
    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = t
        if (bpm in 25..240) vals += bpm
        if (rr.isNotEmpty()) this.rr = true
    }
    override fun onTick(t: Long) { now = t }
    override fun stop(t: Long) { now = t; stopped = true }

    override fun view(): SmoothRun = stats(vals, ((now - t0) / 1000).toInt().coerceIn(0, SECS), rr, done)

    fun stats(v: List<Int>, secs: Int, rrSeen: Boolean, done: Boolean): SmoothRun {
        var rep = 0
        var jump = 0
        for (i in 1 until v.size) {
            if (v[i] == v[i - 1]) rep++
            jump = maxOf(jump, abs(v[i] - v[i - 1]))
        }
        return SmoothRun(
            secs = secs, n = v.size, distinct = v.toSet().size, maxJump = jump,
            repeatPct = if (v.size < 2) 0 else (rep * 100.0 / (v.size - 1)).roundToInt(),
            perMin = if (secs <= 0) 0.0 else v.size * 60.0 / secs, rrSeen = rrSeen, last = v.takeLast(60), done = done,
        )
    }

    /** Kept only after at least a minute of readings (fewer says nothing about the band). */
    override fun results(): List<LabResult> {
        val r = view()
        if (r.secs < 60 || r.n < 30) return emptyList()
        return listOf(LabResult(env.now(), "lab.repeat", r.repeatPct.toDouble(), "${r.distinct} values; biggest step ${r.maxJump} bpm; ${r.n} readings"))
    }
}

@Composable
fun SmoothScreen(s: UiState) {
    val info = InfoText(
        what = "Shows how your band's heart rate steps from one reading to the next.",
        how = "For 2 minutes every reading the band sends is counted: how many different values, the biggest step between two " +
            "readings in a row, and how often a reading repeats the one before. Many repeats and few values mean the band " +
            "smooths its number before sending it.",
        from = "Readings: your band, live. The counts: worked out on this phone.",
        good = "Sit still for the 2 minutes. A smoothed band makes the breathing coach and the heart pattern look flatter.",
    )
    LabFrame("smooth", s, info, live = { r -> SmoothBody(r as? SmoothRun ?: SmoothRun(), live = true) }, result = { r -> SmoothBody(r as? SmoothRun ?: SmoothRun(), live = false) })
}

@Composable
private fun SmoothBody(r: SmoothRun, live: Boolean) {
    if (live) {
        ValueUnit(TrackMath.clock((r.total - r.secs).coerceAtLeast(0).toLong()), "left", AirType.numL)
        Spacer(Modifier.height(8.dp))
        ProgressBar(r.secs / r.total.toFloat())
        Spacer(Modifier.height(16.dp))
    } else {
        if (r.n < 30) {
            ToneLine("Too few readings to say (${r.n}). Keep the band linked and try again.", Tone.WATCH)
            return
        }
        ValueUnit("${r.repeatPct} %", "repeats", AirType.numL)
        ToneLine(
            if (r.smoothed) "Smoothed: the band often sends the same value again, so quick changes look flat."
            else "Sharp: the band sends a fresh value most of the time.",
            if (r.smoothed) Tone.WATCH else Tone.GOOD,
        )
        Spacer(Modifier.height(16.dp))
    }
    ValueRows(
        listOf(
            Triple("Readings", null, "${r.n}" + if (r.secs > 0) " · ${String.format(java.util.Locale.US, "%.0f", r.perMin)} a minute" else ""),
            Triple("Different values", null, "${r.distinct}"),
            Triple("Biggest step", "between two readings in a row", "${r.maxJump} bpm"),
            Triple("Repeats", "same value as the reading before", "${r.repeatPct} %"),
            Triple("Beat gaps sent", null, if (r.rrSeen) "Yes" else "No"),
        ),
    )
}

/** A20's row on Settings > Band and data > Later. */
@Composable
fun SmoothRow(s: UiState) {
    val nav = LocalNav.current
    val last = s.lab.last("lab.repeat")
    RowGroup {
        ListRow(
            "Is the band smoothing?", last?.let { "${labWhen(it.t)} · ${it.extra.replace(';', ',')}" } ?: "A 2-minute test of how the band's heart rate steps",
            Icons.Rounded.Waves, value = last?.let { labValue(it) }, chevron = true,
        ) { nav.open("test:smooth") }
    }
}

// ---------------------------------------------------------------- L2: the band buzz

/** L2's state: the switch (off by default), the last try and why it stopped by itself. */
data class BuzzUi(
    val on: Boolean = false,
    val busy: Boolean = false,
    val last: String? = null,
    val lastOk: Boolean? = null,
    val lastAt: Long = 0L,
    val refusals: Int = 0,
    /** Why it switched itself off (2 refusals, a dropped link), shown under the switch. */
    val offReason: String? = null,
    /** False when this phone cannot run the buzz (no 64-bit Arm library, Bluetooth off, no band paired). */
    val available: Boolean = true,
    val unavailable: String? = null,
)

sealed interface BuzzCmd {
    data class Switch(val on: Boolean) : BuzzCmd
    data object Test : BuzzCmd
}

/** The words that explain L2 (also the release note's line). */
object BuzzText {
    const val NOTE = "Tap the test once. Nothing breaks if the band does not buzz: the phone's buzz always carries the alert."
    val info = InfoText(
        "Your band buzzes once with the still alert, as well as the phone.",
        "Air Live asks the band for one short pulse over Bluetooth and then reads the band's vibration strength back, so it stays as you set it. " +
            "If Google Health is syncing with the band, Air Live waits up to 10 seconds and then skips the band's buzz (the phone still buzzes). " +
            "It switches itself off after 2 refusals from the band or a dropped link; switch it on again to try again.",
        "The band's own vibration, reached the way the open-source fitbit_air package found (licences under Settings > Privacy and licences).",
    )

    fun status(b: BuzzUi): Pair<String, Tone?> = when {
        b.busy -> "Asking the band…" to null
        !b.available -> (b.unavailable ?: "This phone cannot run the band buzz") to Tone.WATCH
        b.offReason != null && !b.on -> b.offReason to Tone.WATCH
        b.last != null -> b.last to if (b.lastOk == true) Tone.GOOD else Tone.WATCH
        else -> "Not tried yet" to null
    }
}

@Composable
private fun buzzWhen(t: Long): String {
    val z = java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault())
    return "${labWhen(t)}, ${Fmt.clock(z.hour * 60 + z.minute)}"
}

/** L2: Activity > Move reminder > Buzz the band too: off by default, with a test button. */
@Composable
fun BuzzSection(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val b = s.buzz
    Section("Buzz the band too", BuzzText.info) {
        RowGroup {
            SwitchRow("Buzz the band too", if (b.on) "One band buzz with each still alert" else "Off: only the phone buzzes", b.on, Icons.Rounded.Watch) {
                a.buzz(BuzzCmd.Switch(it))
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(if (b.busy) "Buzzing…" else "Buzz my band now", Icons.Rounded.Vibration, Modifier.fillMaxWidth()) {
            if (!b.busy) a.buzz(BuzzCmd.Test)
        }
        Spacer(Modifier.height(8.dp))
        val (line, tone) = BuzzText.status(b)
        ToneLine(if (b.lastAt > 0 && !b.busy && b.last == line) "$line · ${buzzWhen(b.lastAt)}" else line, tone)
        Spacer(Modifier.height(4.dp))
        Note(BuzzText.NOTE)
    }
}

// ---------------------------------------------------------------- A16: link health

/** A16's state: the link's signal, today's dropouts and gaps, the band's battery. */
data class LinkUi(
    val rssi: Int? = null,
    val rssiAt: Long = 0L,
    val dropsToday: Int = 0,
    val gapsToday: Int = 0,
    val longestGapS: Int = 0,
    val linkedMin: Int = 0,
    val far: Boolean = false,
)

/** A16's words: the signal in plain terms (Bluetooth signal strength in dBm, higher = closer). */
object LinkRules {
    const val GAP_MS = 10_000L
    const val FAR_DBM = -85

    fun words(rssi: Int?): String? = when {
        rssi == null -> null
        rssi >= -65 -> "Strong"
        rssi >= -78 -> "Fair"
        rssi > FAR_DBM -> "Weak"
        else -> "Very weak"
    }
}

/**
 * A16's counting, pure: today's dropouts (the link fell while Air Live wanted it), gaps in the beat stream (no beat for
 * over 10 s while linked), minutes linked, and the signal. "Getting far" = the last 3 signal reads all at -85 dBm or weaker.
 */
class LinkLog(zone: ZoneId? = null) {
    // critic C-5: the time zone is read at every write and read (a flight or a DST change while the app lives); tests fix it
    private val fixedZone = zone
    private val zone: ZoneId get() = fixedZone ?: ZoneId.systemDefault()
    private var day: LocalDate? = null
    private var drops = 0
    private var gaps = 0
    private var longestGapMs = 0L
    private var lastBpmAt = 0L
    private var connectedAt = 0L
    private var linkedMs = 0L
    private val recent = ArrayDeque<Int>()
    private var rssi: Int? = null
    private var rssiAt = 0L

    private fun roll(now: Long) {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (d == day) return
        if (day != null && connectedAt > 0) connectedAt = d.atStartOfDay(zone).toInstant().toEpochMilli()
        day = d
        drops = 0; gaps = 0; longestGapMs = 0; linkedMs = 0
    }

    fun onConnect(now: Long) { roll(now); if (connectedAt == 0L) connectedAt = now; lastBpmAt = 0 }

    /** [dropped] = the link fell by itself (not the wearer's Disconnect). */
    fun onDown(now: Long, dropped: Boolean) {
        roll(now)
        if (dropped) drops++
        if (connectedAt > 0) linkedMs += now - connectedAt
        connectedAt = 0; lastBpmAt = 0; rssi = null; recent.clear()
    }

    fun onBpm(now: Long) {
        roll(now)
        if (lastBpmAt > 0 && now - lastBpmAt > LinkRules.GAP_MS) { gaps++; longestGapMs = maxOf(longestGapMs, now - lastBpmAt) }
        lastBpmAt = now
    }

    fun onRssi(v: Int, now: Long) {
        roll(now)
        rssi = v; rssiAt = now
        recent.addLast(v)
        while (recent.size > 3) recent.removeFirst()
    }

    fun ui(now: Long): LinkUi {
        roll(now)
        return LinkUi(
            rssi = rssi, rssiAt = rssiAt, dropsToday = drops, gapsToday = gaps, longestGapS = (longestGapMs / 1000).toInt(),
            linkedMin = ((linkedMs + if (connectedAt > 0) now - connectedAt else 0L) / 60_000).toInt(),
            far = recent.size == 3 && recent.all { it <= LinkRules.FAR_DBM },
        )
    }
}

/** A16: the Band sheet > Link health. */
@Composable
fun LinkHealthSection(s: UiState) {
    val l = s.link
    T("Link health", AirType.titleS)
    if (l.far) ToneLine("The band is getting far: signal ${l.rssi} dBm. Keep the phone within a few metres.", Tone.WATCH)
    RowGroup {
        ListRow("Signal", if (s.connected) LinkRules.words(l.rssi) else "Not linked", Icons.Rounded.SignalCellularAlt,
            value = if (s.connected) l.rssi?.let { "$it dBm" } ?: "–" else "–")
        Divider(56.dp)
        ListRow("Dropouts today", "The link fell and Air Live linked again", Icons.Rounded.LinkOff, value = "${l.dropsToday}")
        Divider(56.dp)
        ListRow("Gaps in the beats", "No beat for over 10 s while linked", Icons.Rounded.HourglassEmpty,
            value = if (l.gapsToday == 0) "None" else "${l.gapsToday} · longest ${l.longestGapS} s")
        Divider(56.dp)
        ListRow("Linked today", null, Icons.Rounded.Link, value = Fmt.dur(l.linkedMin))
    }
    Note("Counted while Air Live is open or recording; the signal is read every 10 s while linked. The band's battery is above.")
}
