package app.small.airlive

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.10 fork B, the Android side: reads the day's trail files (D26), your places (named, else found), the band's day lines and
 * minutes, the saved walks and runs (recordings and the trail's own), the weather kept for Places and the hours of temperature
 * read for S5, and works T1, T5 and S5 out on one background thread. Finished days and sessions are cached in filesDir/ways so
 * each is read once. T4 needs no glue: it is worked out on screen from the commutes Places already keeps.
 */
object WaysWork {
    private const val DAY_MS = 24 * 3_600_000L

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "ways-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    @Volatile private var dropped = false

    /** Start a run unless one is going (then one more run follows it). */
    fun start(s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    dropped = false
                    run(st)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    /** Delete all data ran: a run going now must not write its results back. */
    fun forget() { dropped = true }

    private fun run(s: UiState) {
        val app = Out.app() ?: return
        val eng = Engine.peek() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val dir = File(app.filesDir, "ways")
        val recs = (try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }).associateBy { it.date }
        val trailDays = try { Trails.days(app) } catch (_: Exception) { emptyList() }
        val named = Trails.places(app)
        fun pin(k: PlaceKind): Pin? = named.firstOrNull { it.kind == k }?.let { Pin(it.lat, it.lon) }
            ?: s.trail.places.firstOrNull { it.place == null && it.guess == k }?.let { Pin(it.lat, it.lon) }
        val home = pin(PlaceKind.HOME)
        val work = pin(PlaceKind.WORK)
        val kinds = try { kinds(app, eng, dir, trailDays, home, work, named, recs, zone, today, now) } catch (_: Exception) { null }
        val walk = try { walks(app, dir, trailDays, zone, today, now) } catch (_: Exception) { null }
        val heat = try { heat(app, eng, dir, s, zone, now) } catch (_: Exception) { null }
        if (dropped) return
        Out.set { it.copy(ways = it.ways.copy(at = now, kinds = kinds, walk = walk, heat = heat)) }
    }

    private fun trail(app: Context, d: LocalDate, zone: ZoneId, mins: Minutes?): DayTrail =
        TrailMath.day(d, Trails.pts(app, d), Trails.modes(app, d).sortedBy { it.t }, mins, zone)

    // ------------------------------------------------------------ T1

    private fun kinds(
        app: Context, eng: Engine, dir: File, trailDays: List<LocalDate>, home: Pin?, work: Pin?, named: List<Place>, recs: Map<LocalDate, DayRec>,
        zone: ZoneId, today: LocalDate, now: Long,
    ): DayKinds {
        // "sig2": 5.2 B4 places days with no trail from the Wi-Fi place log, so the days kept before it are worked out once more;
        // the named places' numbers are in it too (a Wi-Fi stay is at a named place). "sig3": 5.2 row 16 (critic C-41) keeps
        // a day only once its night is known (DayKindMath.final), so rows kept before, maybe with that night's minutes
        // counted as sitting, are worked out once more.
        val sig = "sig3," + (home?.key() ?: "-") + "," + (work?.key() ?: "-") + "," + named.joinToString(";") { "${it.id}${it.kind.name.first()}" }
        val text = WaysFiles.read(dir, "kinds.csv").lines()
        val cached = if (text.firstOrNull() == sig) text.drop(1).mapNotNull(KindDay::parse).associateBy { it.date } else emptyMap()
        val has = trailDays.toSet()
        val from = today.minusDays(DayKindMath.WINDOW)
        val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { it.isBefore(today) }.toList()
        val todo = dates.filter { it !in cached }
        val mins = if (todo.isEmpty()) emptyMap() else eng.minutesRange(todo.first(), todo.last())
        val visits = if (todo.any { it !in has }) WifiMath.visits(WifiLog.read(app), now) else emptyList()
        val out = dates.map { d ->
            cached[d] ?: run {
                val m = mins[d]
                val sleeps = listOfNotNull(recs[d]?.night, recs[d.plusDays(1)]?.night) + recs[d]?.naps.orEmpty()
                val t = if (d in has) trail(app, d, zone, null) else null
                val sit = m?.takeIf { it.worn() >= DayKindMath.SIT_WORN }?.let { mm ->
                    val asleep = DayMath.asleepMask(mm, zone, sleeps)
                    val s0 = d.atStartOfDay(zone).toInstant().toEpochMilli()
                    val vehicle = BooleanArray(mm.size)
                    t?.legs?.filter { it.mode == Doing.VEHICLE }?.forEach { l ->
                        for (k in ((l.start - s0) / 60_000L).toInt()..((l.end - s0) / 60_000L).toInt()) if (k in 0 until mm.size) vehicle[k] = true
                    }
                    SitMath.blocks(mm.hr, mm.steps, skip = { k -> asleep[k] || vehicle[k] }).blocks.size
                }
                if (t == null) DayKindMath.fromWifi(d, WifiMath.stays(visits, named, d, zone), home, work, zone, sit) ?: KindDay(d, null, trail = false, sitBlocks = sit)
                else DayKindMath.classify(d, DayKindMath.stays(t, zone, now), home, work, zone, sit)
            }
        }
        // C-41: only rows whose inputs are whole go in the cache; a day whose night is not synced yet is worked out again next run
        val keep = out.filter { it.date in cached || DayKindMath.final(it.date, recs[it.date.plusDays(1)]?.night != null, zone, now) }
        if (keep.map { it.date }.toSet() != cached.keys) WaysFiles.write(dir, "kinds.csv", sig + "\n" + keep.joinToString("") { it.line() + "\n" })
        return DayKindMath.compare(out, recs, DayTags.now.keys, work != null, home != null)
    }

    // ------------------------------------------------------------ T5

    private fun walks(app: Context, dir: File, trailDays: List<LocalDate>, zone: ZoneId, today: LocalDate, now: Long): WalkSpeed {
        val lines = WaysFiles.read(dir, "walks.csv").lines().mapNotNull(WalkStretch::parse)
        val done = lines.map { it.date }.toSet()
        val fresh = ArrayList<WalkStretch>()
        for (d in trailDays) {
            if (d.isBefore(today) && d in done) continue
            val st = WalkMath.stretches(trail(app, d, zone, null))
            if (d.isBefore(today)) fresh += st.ifEmpty { listOf(WalkStretch(d, 0, 0.0)) } else fresh += st
        }
        val kept = lines + fresh.filter { it.date.isBefore(today) }
        if (fresh.any { it.date.isBefore(today) }) WaysFiles.write(dir, "walks.csv", kept.joinToString("") { it.line() + "\n" })
        val live = trailDays.toSet()
        return WalkMath.months((kept + fresh.filter { !it.date.isBefore(today) }).filter { it.secs > 0 && it.date in live })
    }

    // ------------------------------------------------------------ S5

    private fun heat(app: Context, eng: Engine, dir: File, s: UiState, zone: ZoneId, now: Long): HeatCost {
        val text = WaysFiles.read(dir, "heat.csv").lines().filter { it.isNotBlank() }
        val none = text.filter { it.endsWith(",none") }.mapNotNull { it.substringBefore(',').toLongOrNull() }.toSet()
        val cached = text.mapNotNull(HeatSession::parse).associateBy { it.start }
        val sessions = s.sessions.filter { it.end < now - 10 * 60_000L }
        val autos = s.trail.autos.associateBy { it.start }
        val list = ArrayList<HeatSession>()
        val noneOut = HashSet(none)
        for (m in sessions) {
            cached[m.start]?.let { list += it; continue }
            if (m.start in none) continue
            val pts = try { File(app.filesDir, "tracks/${m.file}").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty() } catch (_: Exception) { emptyList() }
            val d0 = Instant.ofEpochMilli(m.start).atZone(zone).toLocalDate()
            val d1 = Instant.ofEpochMilli(m.end).atZone(zone).toLocalDate()
            val mins = eng.minutesRange(d0, d1)
            fun minute(t: Long): Pair<Minutes, Int>? {
                val (d, k) = WallClock.slot(t, zone) // C-50 f: minutes since midnight, not the wall clock
                val mm = mins[d] ?: return null
                return if (k < mm.size) mm to k else null
            }
            val hs = HeatMath.session(m.start, m.end, pts, { t -> minute(t)?.let { (mm, k) -> mm.hr[k].takeIf { it > 0 } } }, { t -> minute(t)?.let { (mm, k) -> mm.steps[k] } }, autos[m.start]?.mode)
            if (hs == null) noneOut += m.start else list += hs
        }
        // the hour's temperature: the weather kept for Places, then the hours read for S5
        val wx = try { File(app.filesDir, "weather.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Wx::parse).orEmpty() } catch (_: Exception) { emptyList() }
        val hours = WaysFiles.read(dir, "hours.csv").lines().mapNotNull { l -> l.split(',').takeIf { it.size >= 2 }?.let { p -> p[0].toLongOrNull()?.let { t -> p[1].toDoubleOrNull()?.let { t to it } } } }
        var readings = (wx.mapNotNull { w -> w.tempC?.let { w.t to it } } + hours).sortedBy { it.first }
        var filled = list.map { if (it.tempC != null) it else it.copy(tempC = HeatMath.tempAt(it.mid, readings)) }
        val missing = filled.filter { it.tempC == null && now - it.mid < (HeatMath.PAST_DAYS - 1) * DAY_MS }
        if (missing.isNotEmpty() && s.trail.wxOn) {
            val asked = WaysFiles.read(dir, "asked.csv").lines().mapNotNull { l -> l.split(',').takeIf { it.size >= 3 }?.let { p -> p[2].toLongOrNull()?.let { "${p[0]},${p[1]}" to it } } }.toMap().toMutableMap()
            val got = ArrayList<Pair<Long, Double>>()
            for ((lat, lon) in missing.map { it.lat to it.lon }.distinct()) {
                val key = "${Weather.round(lat)},${Weather.round(lon)}"
                if (now - (asked[key] ?: 0L) < DAY_MS) continue
                asked[key] = now
                val hrs = fetch(HeatMath.url(lat, lon)) ?: continue
                // keep only the hours next to a session that needs one
                got += hrs.filter { h -> missing.any { kotlin.math.abs(it.mid - h.first) <= HeatMath.TEMP_GAP_MS } }
            }
            WaysFiles.write(dir, "asked.csv", asked.entries.joinToString("") { "${it.key},${it.value}\n" })
            if (got.isNotEmpty()) {
                val all = (hours + got).distinctBy { it.first }.sortedBy { it.first }
                WaysFiles.write(dir, "hours.csv", all.joinToString("") { "${it.first},${it.second}\n" })
                readings = (readings + got).sortedBy { it.first }
                filled = filled.map { if (it.tempC != null) it else it.copy(tempC = HeatMath.tempAt(it.mid, readings)) }
            }
        }
        WaysFiles.write(dir, "heat.csv", filled.joinToString("") { it.line() + "\n" } + noneOut.joinToString("") { "$it,none\n" })
        return HeatMath.cost(filled)
    }

    /** One read of the free hourly service (no key, no account); null on any failure. */
    private fun fetch(u: String): List<Pair<Long, Double>>? = try {
        // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
        if (!NetGate.note("Past temperatures", u, "GET", "User-Agent header: AirLive")) null else (URL(u).openConnection() as HttpURLConnection).run {
            connectTimeout = 8_000; readTimeout = 8_000
            setRequestProperty("User-Agent", "AirLive")
            if (responseCode == 200) HeatMath.parseHourly(inputStream.bufferedReader().readText()) else null
        }
    } catch (_: Exception) {
        null
    }
}
