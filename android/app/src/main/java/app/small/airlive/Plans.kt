package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.5, fork P (the day's plans): O5 unexplained spikes inbox, S4 days since, S6 best hour to go out, T3 best
 * slot today, U3 tomorrow's one promise, U4 the floor, U10 one notification a day. This file is the pure part: every
 * rule here is tested off the phone (PlansTest); the Android side is PlansAndroid.kt ([DayPlans], [OneADay]) and the
 * screens are ClearPlans.kt.
 *
 * Heart values are the band's own; steps are the band's unless a line says "counted by the phone"; what is worked out
 * (a spike, a count of days, a window, a kept rate) says how on its screen. The forecast is Open-Meteo's own.
 */

// ---------------------------------------------------------------- the part's state and commands

/** Fork P's live state ([OutUi.plans]). */
data class PlansUi(
    /** The part has started on this phone (the cards draw nothing before, so a screen without it keeps its look). */
    val ready: Boolean = false,
    /** O5: the spikes of the last 30 days, oldest first. */
    val spikes: List<Spike> = emptyList(),
    /** S4: the five counters and how many days were looked at. */
    val since: List<SinceItem> = emptyList(),
    val sinceLooked: Int = 0,
    /** S6: today's hourly forecast (null = none yet), a read in progress, the last error in plain words. */
    val wx: WxDay? = null,
    val wxBusy: Boolean = false,
    val wxError: String? = null,
    /** S6 / T3: a place is known (a fix now or the last one kept, rounded); the calendar may be read. */
    val place: Boolean = false,
    val calendar: Boolean = false,
    /** T3: today's best slot, or why there is none; the reminder's time once set. */
    val slot: Slot? = null,
    val slotNone: String? = null,
    val remindAt: Long? = null,
    /** U3: the promises kept on this phone, oldest first; why today's is not checked yet ("Waiting for the band's steps to sync"). */
    val promises: List<Promise> = emptyList(),
    val promiseWhy: String? = null,
    /** U4: the last 62 days against the floor, oldest first (today last). */
    val floor: List<FloorDay> = emptyList(),
    /** U10: the last one-a-day notification ("08:00 · Today's promise: walk at 07:30"). */
    val sent: String? = null,
)

sealed interface PlanCmd {
    data object Refresh : PlanCmd
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : PlanCmd
    /** O5: the cause tapped for a spike (null = clear it). */
    data class Cause(val t: Long, val cause: String?) : PlanCmd
    /** S6 / T3: ask for the place (coarse location) or the calendar in context. */
    data object AskPlace : PlanCmd
    data object AskCalendar : PlanCmd
    /** T3: a reminder 10 minutes before today's best slot; and off again. */
    data object RemindSlot : PlanCmd
    data object CancelSlot : PlanCmd
    /** U3: tomorrow's one promise ([min] = minute of the day); drop = remove the one not yet checked. */
    data class MakePromise(val kind: PromiseKind, val min: Int) : PlanCmd
    data object DropPromise : PlanCmd
}

/** Every switch and small setting of fork P (kept in the outside hub's private preferences). */
object PlanKeys {
    const val S6_ON = "s6.on"
    const val S6_FEELS = "s6.feels"
    const val S6_UV = "s6.uv"
    const val S6_AQI = "s6.aqi"
    const val S6_RAIN = "s6.rain"
    /** The last place the forecast used, rounded to 2 decimals ("12.34,56.78", made up here); kept on the phone only. */
    const val S6_PLACE = "s6.place"
    const val T3_ON = "t3.on"
    const val U4_STEPS = "u4.steps"
    const val U4_CIRCUITS = "u4.circuits"
    const val U4_BED = "u4.bed"
    const val U10_ON = "u10.on"
    const val U10_AT = "u10.at"
    const val U10_DEFAULT = 8 * 60

    fun limits(p: OutUi): OutLimits = OutLimits(p.int(S6_FEELS, 30), p.int(S6_UV, 6), p.int(S6_AQI, 100), p.int(S6_RAIN, 30))
    fun floor(p: OutUi): FloorCfg = FloorCfg(p.int(U4_STEPS, 4000), p.int(U4_CIRCUITS, 0), p.int(U4_BED, 360))
    fun sinceLimit(p: OutUi, k: SinceKind): Int = p.int("s4." + k.key, k.def)
}

object PlansText {
    const val WX_ERROR = "The forecast could not be read (no connection?). Air Live tries again in 30 minutes."
    const val PRIVACY = "The day's plans (4.5): unexplained heart-rate spikes and the causes you tap, the days-since counters, " +
        "tomorrow's promise, your floor and the one-a-day choice are worked out from the band's data and kept in private storage " +
        "on this phone. Best hour to go out and Best slot today, each off until you switch it on: Air Live asks Open-Meteo " +
        "(api.open-meteo.com and air-quality-api.open-meteo.com, free, no account) for today's hourly forecast and air " +
        "quality at your place rounded to about 1 km, at most once every 3 hours; the rounded place is kept on the phone so " +
        "the forecast works without a fresh fix. Best slot reads your calendar's event times on this phone only (asked when " +
        "you switch it on); nothing from the calendar is sent anywhere."
}

// ---------------------------------------------------------------- O5 unexplained spikes

/**
 * One spike: the band's heart rate rose from [from] to [to] bpm within a minute, at [t]. [src] 'L' = found in the
 * live seconds, 'M' = between two synced minutes. [phone] = what the phone saw at the time ("Walking · band steps"),
 * [mine] = the cause tapped.
 */
data class Spike(val t: Long, val from: Int, val to: Int, val src: Char, val phone: String? = null, val mine: String? = null) {
    val rise: Int get() = to - from
    /** Still waiting for a tap: nothing seen by the phone and nothing tapped. */
    val open: Boolean get() = phone == null && mine == null

    fun line(): String = listOf(t, from, to, src, clean(phone), clean(mine)).joinToString(",")

    companion object {
        private fun clean(s: String?) = s?.replace(',', ';')?.replace('\n', ' ') ?: ""

        fun parse(l: String): Spike? {
            val p = l.trim().split(',')
            if (p.size < 6) return null
            return try {
                Spike(p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].firstOrNull() ?: 'M', p[4].ifEmpty { null }, p[5].ifEmpty { null })
            } catch (_: NumberFormatException) { null }
        }
    }
}

/** What the phone knows around a spike (epoch ms; per-minute arrays from [dayStart]). */
class SpikeCtx(
    val dayStart: Long = 0L,
    /** The band's steps and floors per minute (null = none synced). */
    val steps: IntArray? = null,
    val floors: IntArray? = null,
    /** The day's activity lane: band workouts, the app's recordings, the phone's walking / running / cycling / vehicle. */
    val acts: List<ActSeg> = emptyList(),
    val circuits: List<Pair<Long, Long>> = emptyList(),
    /** Heart tests seen running by the app today. */
    val tests: List<Pair<Long, Long>> = emptyList(),
    val calls: List<Pair<Long, Long>> = emptyList(),
    val events: List<Pair<Long, Long>> = emptyList(),
    /** Arrivals at a place (the day's trail). */
    val arrivals: List<Long> = emptyList(),
    /** The app in front, by its name (usage access). */
    val apps: List<Triple<Long, Long, String>> = emptyList(),
    /** 5.2 B5 (O5): the climbs up stairs the phone's pressure sensor saw (T14 Lift or stairs): start and top, epoch ms. */
    val climbs: List<Pair<Long, Long>> = emptyList(),
)

object Spikes {
    /** A rise of this many bpm or more ... */
    const val RISE = 25
    /** ... within this many seconds. */
    const val WINDOW_S = 60
    /** One spike per 5 minutes. */
    const val GAP_MS = 5 * 60_000L
    /** Kept this many days. */
    const val KEEP_DAYS = 30
    /** The evening inbox opens at this minute of the day. */
    const val EVENING = 18 * 60

    val CAUSES = listOf("Stress", "Caffeine", "Startle", "Talk or argument", "Excited", "Exercise", "Other", "Don't know")

    const val HOW = "A spike is a rise of $RISE bpm or more in your band's heart rate within a minute: from its live " +
        "readings a second at a time while linked (the rise held for at least 3 of the next 5 readings), or between " +
        "two of its synced minutes. One spike counts per 5 minutes. The phone labels it first: a workout, recording, " +
        "circuit or heart test running, a climb up stairs the phone's pressure sensor saw (Lift or stairs, from a minute " +
        "before it to 2 minutes after its top), the band's steps (40 or more in that minute or the 2 before), the phone's " +
        "own activity, the band's floors, a call, a calendar event, arriving somewhere or the app in front. Only spikes " +
        "left unlabelled are asked about."

    /**
     * Spikes in the live seconds [secs] (bpm a second from [startMs], 0 = none) up to second [upTo]: at second i the
     * reading is 25+ over the lowest reading of the 60 seconds before it and the rise holds (3 of the next 5
     * readings at least 20 over that low). The peak of the next minute is the spike's top.
     */
    fun fromSeconds(startMs: Long, secs: IntArray, upTo: Int = secs.size): List<Spike> {
        val n = min(upTo, secs.size)
        val out = ArrayList<Spike>()
        // a deque of indices with rising values: the window's lowest reading at its head
        val dq = ArrayDeque<Int>()
        var nextAllowed = 0L
        for (i in 0 until n) {
            while (dq.isNotEmpty() && dq.first() < i - WINDOW_S) dq.removeFirst()
            val v = secs[i]
            if (v > 0) {
                val t = startMs + i * 1000L
                val low = dq.firstOrNull()?.let { secs[it] }
                if (low != null && v - low >= RISE && t >= nextAllowed && holds(secs, i, n, low)) {
                    var top = v
                    for (j in i until min(n, i + WINDOW_S)) if (secs[j] > top) top = secs[j]
                    out += Spike(t, low, top, 'L')
                    nextAllowed = t + GAP_MS
                }
                while (dq.isNotEmpty() && secs[dq.last()] >= v) dq.removeLast()
                dq.addLast(i)
            }
        }
        return out
    }

    private fun holds(secs: IntArray, i: Int, n: Int, low: Int): Boolean {
        var seen = 0
        var high = 0
        var j = i
        while (j < n && seen < 5) {
            if (secs[j] > 0) { seen++; if (secs[j] - low >= RISE - 5) high++ }
            j++
        }
        return high >= 3 || (seen < 5 && high == seen && seen >= 1 && j >= n)
    }

    /** Spikes between two synced minutes ([bpm] per minute from [startMs], 0 = none): minute m is 25+ over minute m - 1. */
    fun fromMinutes(startMs: Long, bpm: IntArray, upTo: Int = bpm.size): List<Spike> {
        val n = min(upTo, bpm.size)
        val out = ArrayList<Spike>()
        var nextAllowed = 0L
        for (m in 1 until n) {
            val a = bpm[m - 1]
            val b = bpm[m]
            val t = startMs + m * 60_000L
            if (a > 0 && b > 0 && b - a >= RISE && t >= nextAllowed) {
                out += Spike(t, a, b, 'M')
                nextAllowed = t + GAP_MS
            }
        }
        return out
    }

    /**
     * Today's spikes found now ([found]) against the ones kept ([kept], any day): a kept spike within 2 minutes of a
     * found one keeps its labels; a minute spike within 5 minutes of a live one is the same rise (the live one stays);
     * kept spikes of other days stay as they are; older than [KEEP_DAYS] days before [today] go.
     */
    fun merge(kept: List<Spike>, found: List<Spike>, today: LocalDate, zone: ZoneId, end: Int = DayClock.endMin): List<Spike> {
        // 5.2 V10 (B11): today = the day you lived (the merged heart day the scan reads starts at the day's end)
        val dayStart = DayClock.startMs(today, zone, end)
        val cut = today.minusDays(KEEP_DAYS.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
        val others = kept.filter { it.t < dayStart && it.t >= cut }
        val keptToday = kept.filter { it.t >= dayStart }
        val live = found.filter { it.src == 'L' }
        val mins = found.filter { it.src == 'M' && live.none { l -> abs(l.t - it.t) < GAP_MS } }
        val all = (live + mins).sortedBy { it.t }
        // one per 5 minutes after merging both sources
        val one = ArrayList<Spike>()
        for (s in all) if (one.isEmpty() || s.t - one.last().t >= GAP_MS) one += s
        val merged = one.map { s ->
            val old = keptToday.minByOrNull { abs(it.t - s.t) }?.takeIf { abs(it.t - s.t) <= 2 * 60_000L }
            if (old == null) s else s.copy(phone = old.phone, mine = old.mine)
        }
        // a kept spike today that the new scan no longer finds (the live seconds were trimmed) stays if it has a tap
        val lost = keptToday.filter { k -> merged.none { abs(it.t - k.t) <= 2 * 60_000L } && (k.mine != null || k.phone != null) }
        return (others + merged + lost).sortedBy { it.t }
    }

    /** What the phone saw at the spike, or null (left for a tap). */
    fun label(sp: Spike, c: SpikeCtx): String? {
        val t = sp.t
        fun covers(a: Long, b: Long, before: Long = 60_000L, after: Long = 0L) = t >= a - before && t <= b + after
        c.acts.firstOrNull { it.src == ActSrc.SESSION && covers(it.fromMs, it.toMs) }?.let { return "Workout · ${it.name}" }
        c.acts.firstOrNull { it.src == ActSrc.RECORDED && covers(it.fromMs, it.toMs) }?.let { return "Recording" }
        if (c.circuits.any { covers(it.first, it.second, after = 120_000L) }) return "Circuit"
        if (c.tests.any { covers(it.first, it.second) }) return "Heart test"
        if (c.climbs.any { covers(it.first, it.second, after = 120_000L) }) return "Stairs · phone pressure"
        val m = ((t - c.dayStart) / 60_000L).toInt()
        c.steps?.let { st -> if ((max(0, m - 2)..m).any { it in st.indices && st[it] >= 40 }) return "Walking · band steps" }
        c.acts.firstOrNull { it.src == ActSrc.PHONE && covers(it.fromMs, it.toMs) }?.let {
            return when (it.name) {
                "Run" -> "Running · phone"; "Cycle" -> "Cycling · phone"; "Vehicle" -> "In a vehicle · phone"; else -> "Walking · phone"
            }
        }
        c.floors?.let { fl -> if ((max(0, m - 2)..m).any { it in fl.indices && fl[it] >= 1 }) return "Stairs · band floors" }
        if (c.calls.any { covers(it.first, it.second, before = 30_000L) }) return "Call"
        if (c.events.any { covers(it.first, it.second, before = 0L) }) return "Calendar event"
        if (c.arrivals.any { it in (t - 5 * 60_000L)..t }) return "Arrived somewhere"
        c.apps.firstOrNull { covers(it.first, it.second, before = 0L) }?.let { return "App · ${it.third}" }
        return null
    }

    /** The group a label counts under ("Walking · band steps" -> "Walking"). */
    fun group(label: String): String = label.substringBefore(" · ")

    /** Today's spikes still waiting for a tap. */
    fun inbox(all: List<Spike>, today: LocalDate, zone: ZoneId): List<Spike> =
        all.filter { it.open && Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == today }

    /** Spikes a day for the [days] days up to [today] (oldest first). */
    fun perDay(all: List<Spike>, today: LocalDate, zone: ZoneId, days: Int = 14): List<Pair<LocalDate, Int>> {
        val by = all.groupingBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.eachCount()
        return (days - 1 downTo 0).map { today.minusDays(it.toLong()) }.map { it to (by[it] ?: 0) }
    }

    /** What caused them: your taps first where given, else the phone's label group; most first. */
    fun causes(all: List<Spike>): List<Pair<String, Int>> =
        all.mapNotNull { it.mine ?: it.phone?.let(::group) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }
}

// ---------------------------------------------------------------- S4 days since

/** One day as S4 needs it. [hardMin] / [z2Min] null = no zones or too few heart readings; [worn] = minutes with a reading. */
data class SinceDay(
    val date: LocalDate, val hardMin: Int? = null, val z2Min: Int? = null, val worn: Int = 0,
    val workouts: List<SinceWork> = emptyList(), val circuits: Int = 0, val asleep: Int? = null,
)

/** A workout of the day: its name as the activity lane gives it, minutes, the zone of its average band heart rate. */
data class SinceWork(val name: String, val minutes: Int, val avgZone: Int?, val phone: Boolean = false)

enum class SinceKind(val key: String, val title: String, val def: Int, val how: String) {
    HARD("hard", "A hard effort", 7, "a day with 10 or more of your band's minutes in zone 4 or 5, or a band workout whose average heart rate was in zone 3 or higher"),
    WALK("walk", "A walk over 60 minutes", 7, "a band walking or hiking workout of 60 minutes or more, or 60 minutes of walking in a row counted by the phone"),
    REST("rest", "A rest day", 7, "a full day with the band on for 8 hours or more, no workout, no circuit and under 10 minutes in zone 2 or higher"),
    STRENGTH("strength", "A strength day", 7, "a band strength or weights workout, or a circuit done in Air Live"),
    NIGHT("night", "A night over 7 h 30 m", 3, "a night with 7 h 30 m or more asleep, by your band"),
}

/** A counter: the last day it happened (null = not in the days looked at), days since, the limit, past it or not. */
data class SinceItem(val kind: SinceKind, val last: LocalDate?, val days: Int?, val limit: Int, val over: Boolean, val looked: Int)

object DaysSince {
    const val LOOK_DAYS = 60

    private fun strength(n: String) = n.contains("strength", true) || n.contains("weight", true) || n.contains("circuit", true)
    private fun walking(n: String) = n.equals("Walk", true) || n.equals("Hike", true) || n.contains("walk", true)

    fun isHard(d: SinceDay): Boolean = (d.hardMin ?: 0) >= 10 || d.workouts.any { !it.phone && (it.avgZone ?: 0) >= 3 }
    fun isWalk(d: SinceDay): Boolean = d.workouts.any { walking(it.name) && it.minutes >= 60 }
    fun isStrength(d: SinceDay): Boolean = d.circuits > 0 || d.workouts.any { !it.phone && strength(it.name) }
    fun isNight(d: SinceDay): Boolean = (d.asleep ?: 0) >= 450

    /** A rest day needs a full day, the band on 8 hours, the zones known: no workout, no circuit, under 10 zone 2+ minutes. */
    fun isRest(d: SinceDay, today: LocalDate): Boolean =
        d.date.isBefore(today) && d.worn >= 480 && d.z2Min != null && d.z2Min < 10 && d.circuits == 0 && d.workouts.none { !it.phone }

    fun happened(k: SinceKind, d: SinceDay, today: LocalDate): Boolean = when (k) {
        SinceKind.HARD -> isHard(d)
        SinceKind.WALK -> isWalk(d)
        SinceKind.REST -> isRest(d, today)
        SinceKind.STRENGTH -> isStrength(d)
        SinceKind.NIGHT -> isNight(d)
    }

    /**
     * Each counter over [days] (any order; days with no data may be missing). Past its limit = Watch, but only when the
     * days looked at cover the limit (a counter that has not happened in 2 kept days is not yet past a 7-day limit).
     */
    fun compute(days: List<SinceDay>, today: LocalDate, limits: Map<SinceKind, Int>): List<SinceItem> {
        val looked = days.filter { !it.date.isAfter(today) }
        val first = looked.minOfOrNull { it.date }
        val span = first?.let { ChronoUnit.DAYS.between(it, today).toInt() + 1 } ?: 0
        return SinceKind.entries.map { k ->
            val lim = limits[k] ?: k.def
            val last = looked.filter { happened(k, it, today) }.maxOfOrNull { it.date }
            val n = last?.let { ChronoUnit.DAYS.between(it, today).toInt() }
            val over = if (n != null) n > lim else span > lim
            SinceItem(k, last, n, lim, over, span)
        }
    }
}

// ---------------------------------------------------------------- S6 best hour to go out

/** One forecast hour (its start, epoch ms; the local hour); any value may be missing. */
data class WxHour(
    val t: Long, val hour: Int, val tempC: Double? = null, val feelsC: Double? = null, val humidity: Double? = null,
    val uv: Double? = null, val rainPct: Double? = null, val aqi: Double? = null, val dark: Boolean = false,
)

/** Today's forecast: when it was read, for which rounded place, its hours, sunrise and sunset (epoch ms). */
data class WxDay(val at: Long, val lat: Double, val lon: Double, val hours: List<WxHour>, val sunrise: Long?, val sunset: Long?) {
    /** The cache file's text (one line of the day, one per hour). */
    fun text(): String = buildString {
        append("$at,$lat,$lon,${sunrise ?: ""},${sunset ?: ""}\n")
        for (h in hours) append(listOf(h.t, h.hour, h.tempC ?: "", h.feelsC ?: "", h.humidity ?: "", h.uv ?: "", h.rainPct ?: "", h.aqi ?: "", if (h.dark) 1 else 0).joinToString(",")).append('\n')
    }

    companion object {
        fun read(text: String): WxDay? = try {
            val ls = text.lines().filter { it.isNotBlank() }
            val h = ls.first().split(',')
            val hours = ls.drop(1).map { l ->
                val p = l.split(',')
                WxHour(p[0].toLong(), p[1].toInt(), p[2].toDoubleOrNull(), p[3].toDoubleOrNull(), p[4].toDoubleOrNull(), p[5].toDoubleOrNull(), p[6].toDoubleOrNull(), p[7].toDoubleOrNull(), p[8] == "1")
            }
            WxDay(h[0].toLong(), h[1].toDouble(), h[2].toDouble(), hours, h[3].toLongOrNull(), h[4].toLongOrNull()).takeIf { hours.isNotEmpty() }
        } catch (_: Exception) { null }
    }
}

/** Your limits for going out: feels-like °C, UV index, US AQI, chance of rain %. */
data class OutLimits(val feels: Int = 30, val uv: Int = 6, val aqi: Int = 100, val rain: Int = 30)

/** A window: from, to (epoch ms), its hours, all inside your limits or the least bad hour, the reason in words. */
data class OutWindow(val from: Long, val to: Long, val hours: List<WxHour>, val inside: Boolean, val reason: String)

object BestHour {
    /** The latest hour a window may start (21:00 ends the day's going out). */
    const val LAST = 21
    /** Read at most this often. */
    const val EVERY_MS = 3 * 3_600_000L

    fun round(v: Double): String = String.format(Locale.US, "%.2f", v)

    fun url(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=${round(lat)}&longitude=${round(lon)}" +
            "&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,uv_index,precipitation_probability" +
            "&daily=sunrise,sunset&forecast_days=1&timezone=auto"

    fun airUrl(lat: Double, lon: Double): String =
        "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${round(lat)}&longitude=${round(lon)}&hourly=us_aqi&forecast_days=1&timezone=auto"

    private fun nums(o: J.Obj?, key: String): List<Double?> = (o?.arr(key)?.l ?: emptyList()).map { (it as? J.Num)?.v }

    private fun strs(o: J.Obj?, key: String): List<String?> = (o?.arr(key)?.l ?: emptyList()).map { (it as? J.Str)?.v }

    private fun epoch(local: String?, off: Int): Long? = try {
        local?.let { LocalDateTime.parse(it).toEpochSecond(ZoneOffset.ofTotalSeconds(off)) * 1000L }
    } catch (_: Exception) { null }

    /** Open-Meteo's two replies as one day (null = the forecast reply is missing or not as expected). */
    fun parse(forecast: String?, air: String?, at: Long, lat: Double, lon: Double): WxDay? {
        val f = try { forecast?.let { Json.parse(it) as? J.Obj } } catch (_: Exception) { null } ?: return null
        val off = f.num("utc_offset_seconds")?.toInt() ?: 0
        val h = f.obj("hourly") ?: return null
        val times = strs(h, "time")
        if (times.isEmpty()) return null
        val temp = nums(h, "temperature_2m"); val feels = nums(h, "apparent_temperature"); val hum = nums(h, "relative_humidity_2m")
        val uv = nums(h, "uv_index"); val rain = nums(h, "precipitation_probability")
        val a = try { air?.let { Json.parse(it) as? J.Obj } } catch (_: Exception) { null }
        val aTimes = strs(a?.obj("hourly"), "time")
        val aqi = nums(a?.obj("hourly"), "us_aqi")
        val aqiAt = aTimes.mapIndexedNotNull { i, s -> s?.let { it to aqi.getOrNull(i) } }.toMap()
        val d = f.obj("daily")
        val rise = epoch(strs(d, "sunrise").firstOrNull(), off)
        val set = epoch(strs(d, "sunset").firstOrNull(), off)
        val hours = times.mapIndexedNotNull { i, s ->
            val t = epoch(s, off) ?: return@mapIndexedNotNull null
            val hour = s!!.substringAfter('T').take(2).toIntOrNull() ?: return@mapIndexedNotNull null
            val dark = (rise != null && t + 3_600_000L <= rise) || (set != null && t >= set)
            WxHour(t, hour, temp.getOrNull(i), feels.getOrNull(i), hum.getOrNull(i), uv.getOrNull(i), rain.getOrNull(i), aqiAt[s], dark)
        }
        if (hours.isEmpty()) return null
        return WxDay(at, lat, lon, hours, rise, set)
    }

    /** Which of your limits an hour breaks (empty = inside every one; a missing value breaks nothing). */
    fun breaks(h: WxHour, lim: OutLimits): List<String> = listOfNotNull(
        h.feelsC?.takeIf { it > lim.feels }?.let { "feels ${it.roundToInt()} °C" },
        h.uv?.takeIf { it > lim.uv }?.let { "UV ${it.roundToInt()}" },
        h.aqi?.takeIf { it > lim.aqi }?.let { "air ${airWord(it)}" },
        h.rainPct?.takeIf { it > lim.rain }?.let { "rain ${it.roundToInt()} %" },
    )

    fun inside(h: WxHour, lim: OutLimits): Boolean = breaks(h, lim).isEmpty()

    /** Lower = nicer: the feels-like distance from 20 °C, air over 50, UV, rain, and a small cost for the dark. */
    fun comfort(h: WxHour): Double =
        abs((h.feelsC ?: h.tempC ?: 20.0) - 20.0) + max(0.0, (h.aqi ?: 50.0) - 50.0) / 10.0 + (h.uv ?: 0.0) * 0.5 + (h.rainPct ?: 0.0) / 20.0 + if (h.dark) 3.0 else 0.0

    /** The US AQI in words (good up to 50, moderate to 100, poor to 150, very poor above). */
    fun airWord(aqi: Double): String = when {
        aqi <= 50 -> "good"; aqi <= 100 -> "moderate"; aqi <= 150 -> "poor"; else -> "very poor"
    }

    /** "23 °C, air good, UV 2" for one or more hours (the warmest feels-like, the worst air and UV of them). */
    fun reason(hs: List<WxHour>): String {
        val feels = hs.mapNotNull { it.feelsC ?: it.tempC }.maxOrNull()
        val aqi = hs.mapNotNull { it.aqi }.maxOrNull()
        val uv = hs.mapNotNull { it.uv }.maxOrNull()
        val rain = hs.mapNotNull { it.rainPct }.maxOrNull()
        return listOfNotNull(
            feels?.let { "${it.roundToInt()} °C" }, aqi?.let { "air ${airWord(it)}" }, uv?.takeIf { it >= 1 }?.let { "UV ${it.roundToInt()}" },
            rain?.takeIf { it >= 20 }?.let { "rain ${it.roundToInt()} %" }, if (hs.all { it.dark }) "dark" else null,
        ).joinToString(", ")
    }

    /** The hours still ahead today (from the one now running) that may start a window. */
    fun ahead(day: WxDay, now: Long): List<WxHour> = day.hours.filter { it.t + 3_600_000L > now + 15 * 60_000L && it.hour < LAST }

    /**
     * The best one or two windows: runs of hours inside every limit; a run longer than 2 hours gives its nicest 2 hours.
     * Ranked by comfort; none inside = the least bad hour, marked not inside.
     */
    fun windows(day: WxDay, now: Long, lim: OutLimits): List<OutWindow> {
        val hs = ahead(day, now)
        if (hs.isEmpty()) return emptyList()
        val runs = ArrayList<List<WxHour>>()
        var cur = ArrayList<WxHour>()
        for (h in hs) {
            if (inside(h, lim) && (cur.isEmpty() || h.t - cur.last().t == 3_600_000L)) cur += h
            else { if (cur.isNotEmpty()) runs += cur; cur = if (inside(h, lim)) arrayListOf(h) else ArrayList() }
        }
        if (cur.isNotEmpty()) runs += cur
        if (runs.isEmpty()) {
            val h = hs.minBy { comfort(it) }
            return listOf(OutWindow(max(h.t, now), h.t + 3_600_000L, listOf(h), false, reason(listOf(h))))
        }
        val best = runs.map { r ->
            if (r.size <= 2) r else (0..r.size - 2).map { r.subList(it, it + 2) }.minBy { w -> w.sumOf { comfort(it) } }
        }
        return best.sortedBy { w -> w.sumOf { comfort(it) } / w.size }.take(2).map { w ->
            OutWindow(max(w.first().t, now), w.last().t + 3_600_000L, w, true, reason(w))
        }
    }

    /** The whole run of hours inside your limits that holds the best window (for "inside your limits 06:00 to 18:00"). */
    fun runOf(day: WxDay, now: Long, lim: OutLimits, w: OutWindow): Pair<Long, Long>? {
        if (!w.inside) return null
        val hs = ahead(day, now)
        var a = hs.indexOfFirst { it.t == w.hours.first().t }
        var b = hs.indexOfFirst { it.t == w.hours.last().t }
        if (a < 0 || b < 0) return null
        while (a > 0 && inside(hs[a - 1], lim) && hs[a].t - hs[a - 1].t == 3_600_000L) a--
        while (b < hs.size - 1 && inside(hs[b + 1], lim) && hs[b + 1].t - hs[b].t == 3_600_000L) b++
        return max(hs[a].t, now) to hs[b].t + 3_600_000L
    }
}

// ---------------------------------------------------------------- T3 best slot today

/** A slot: from, to (epoch ms), the forecast hour it starts in (null = no forecast), the reason in words. */
data class Slot(val from: Long, val to: Long, val hour: WxHour?, val reason: String)

object BestSlot {
    const val MIN_MIN = 30
    const val MAX_MIN = 45
    private const val Q = 15 * 60_000L

    /** Free gaps of [minMin]+ minutes between [from] and [to] outside [events] (start, end). */
    fun gaps(events: List<Pair<Long, Long>>, from: Long, to: Long, minMin: Int = MIN_MIN): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        var cur = from
        for ((a, b) in events.sortedBy { it.first }) {
            if (b <= cur) continue
            if (a >= to) break
            if (a - cur >= minMin * 60_000L) out += cur to min(a, to)
            cur = max(cur, b)
        }
        if (to - cur >= minMin * 60_000L) out += cur to to
        return out
    }

    /**
     * The best slot today: every quarter-hour start inside a gap that leaves 30 minutes, in daylight ([rise]..[set]; a
     * missing one = no daylight check), inside your limits when there is a forecast ([day] not null). The nicest by the
     * forecast's comfort (the earliest on a tie); without a forecast, the earliest start of the longest gap.
     */
    fun pick(gaps: List<Pair<Long, Long>>, day: WxDay?, lim: OutLimits, rise: Long?, set: Long?): Slot? {
        data class C(val from: Long, val to: Long, val h: WxHour?, val cost: Double, val gap: Long)
        val cs = ArrayList<C>()
        for ((a, b) in gaps) {
            var s = (a + Q - 1) / Q * Q
            while (s + MIN_MIN * 60_000L <= b) {
                val e = min(s + MAX_MIN * 60_000L, b)
                val day0 = rise == null || s >= rise
                val day1 = set == null || e <= set
                if (day0 && day1) {
                    val h = day?.hours?.firstOrNull { s >= it.t && s < it.t + 3_600_000L }
                    val ok = day == null || (h != null && BestHour.inside(h, lim))
                    if (ok) cs += C(s, e, h, h?.let { BestHour.comfort(it) } ?: 0.0, b - a)
                }
                s += Q
            }
        }
        if (cs.isEmpty()) return null
        val best = if (day != null) cs.minWith(compareBy<C> { it.cost }.thenBy { it.from }) else cs.minWith(compareBy<C> { -it.gap }.thenBy { it.from })
        val reason = listOf("free") + (best.h?.let { listOf(BestHour.reason(listOf(it))) } ?: listOf("no forecast"))
        return Slot(best.from, best.to, best.h, reason.joinToString(", "))
    }

    /** "Walk 17:30 to 18:15: free, 27 °C, air good." */
    fun words(s: Slot, zone: ZoneId): String = "Walk ${clock(s.from, zone)} to ${clock(s.to, zone)}: ${s.reason}."

    fun clock(t: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime())
}

// ---------------------------------------------------------------- U3 tomorrow's one promise

enum class PromiseKind(val code: String, val words: String) {
    WALK("walk", "Walk at"), CIRCUIT("circuit", "Circuit at"), BED("bed", "In bed by");

    companion object { fun of(c: String) = entries.firstOrNull { it.code == c } }
}

/** A promise for [date] at minute [min] of the day; [kept] null = not checked yet; [detail] = what the sensors saw. */
data class Promise(val date: LocalDate, val kind: PromiseKind, val min: Int, val made: Long, val kept: Boolean? = null, val detail: String? = null) {
    /** "walk at 07:30", "in bed by 23:00". */
    val words: String get() = "${kind.words.lowercase()} ${Fmt.clock(min)}"

    fun line(): String = listOf(date, kind.code, min, made, kept?.let { if (it) 1 else 0 } ?: "", detail?.replace(',', ';') ?: "").joinToString(",")

    companion object {
        fun parse(l: String): Promise? {
            val p = l.trim().split(',', limit = 6)
            if (p.size < 4) return null
            return try {
                Promise(LocalDate.parse(p[0]), PromiseKind.of(p[1]) ?: return null, p[2].toInt(), p[3].toLong(),
                    p.getOrNull(4)?.toIntOrNull()?.let { it == 1 }, p.getOrNull(5)?.ifEmpty { null })
            } catch (_: Exception) { null }
        }
    }
}

/** A check's outcome: kept or not with what was seen, or still waiting (the window has not ended, or data not in). */
sealed interface PromiseCheck {
    data class Done(val kept: Boolean, val detail: String) : PromiseCheck
    data class Wait(val why: String) : PromiseCheck
}

object Promises {
    const val WALK_STEPS = 1000
    const val KEEP = 30
    /** The card asks for tomorrow's promise from this minute of the day. */
    const val ASK_FROM = 17 * 60
    /** A check that never gets its data gives up after this long. */
    const val GIVE_UP_MS = 48 * 3_600_000L

    /** When the promise's moment is (epoch ms): [Promise.date] at its minute; a bedtime before noon is after midnight. */
    fun at(p: Promise, zone: ZoneId): Long {
        val d = if (p.kind == PromiseKind.BED && p.min < 12 * 60) p.date.plusDays(1) else p.date
        return d.atStartOfDay(zone).plusMinutes(p.min.toLong()).toInstant().toEpochMilli()
    }

    /** When it can be checked: a walk 45 min after its time, a circuit 60 min after, a bedtime the next noon. */
    fun checkFrom(p: Promise, zone: ZoneId): Long = when (p.kind) {
        PromiseKind.WALK -> at(p, zone) + 45 * 60_000L
        PromiseKind.CIRCUIT -> at(p, zone) + 60 * 60_000L
        PromiseKind.BED -> p.date.plusDays(1).atStartOfDay(zone).plusHours(12).toInstant().toEpochMilli()
    }

    /** Walk: 1,000+ band steps in the 60 minutes from 15 minutes before the time ([steps] per minute from [dayStart]). */
    fun checkWalk(p: Promise, steps: IntArray?, stepsTo: Long?, dayStart: Long, now: Long, zone: ZoneId): PromiseCheck {
        val a = at(p, zone) - 15 * 60_000L
        val b = a + 60 * 60_000L
        if (now < checkFrom(p, zone)) return PromiseCheck.Wait("Checked after ${Fmt.clock(Instant.ofEpochMilli(b).atZone(zone).toLocalTime())}")
        if (steps == null || stepsTo == null || stepsTo < b) {
            return if (now - b > GIVE_UP_MS) PromiseCheck.Done(false, "no band steps for that hour") else PromiseCheck.Wait("Waiting for the band's steps to sync")
        }
        val i0 = ((a - dayStart) / 60_000L).toInt().coerceAtLeast(0)
        val i1 = ((b - dayStart) / 60_000L).toInt().coerceAtMost(steps.size)
        val n = (i0 until i1).sumOf { steps[it] }
        return PromiseCheck.Done(n >= WALK_STEPS, "${Fmt.count(n)} band steps from ${Fmt.clock((i0 % 1440))} to ${Fmt.clock(i1 % 1440)}")
    }

    /** Circuit: a circuit started within 60 minutes of the time. */
    fun checkCircuit(p: Promise, starts: List<Long>, now: Long, zone: ZoneId): PromiseCheck {
        val t = at(p, zone)
        val hit = starts.filter { abs(it - t) <= 60 * 60_000L }.minByOrNull { abs(it - t) }
        if (hit != null) return PromiseCheck.Done(true, "circuit started ${BestSlot.clock(hit, zone)}")
        if (now < checkFrom(p, zone)) return PromiseCheck.Wait("Checked after ${BestSlot.clock(checkFrom(p, zone), zone)}")
        return PromiseCheck.Done(false, "no circuit within an hour of ${Fmt.clock(p.min)}")
    }

    /** Bed: the band's night that ended the next morning started no later than the time + 15 minutes. */
    fun checkBed(p: Promise, night: Sleep?, now: Long, zone: ZoneId): PromiseCheck {
        if (now < checkFrom(p, zone)) return PromiseCheck.Wait("Checked tomorrow morning")
        if (night == null) {
            return if (now - checkFrom(p, zone) > GIVE_UP_MS) PromiseCheck.Done(false, "no night from the band") else PromiseCheck.Wait("Waiting for the band's night to sync")
        }
        val ok = night.start.toEpochMilli() <= at(p, zone) + 15 * 60_000L
        return PromiseCheck.Done(ok, "in bed ${BestSlot.clock(night.start.toEpochMilli(), zone)} by your band")
    }

    /** A new promise for [date]: replaces one not yet checked for the same day; never more than one a day. */
    fun make(all: List<Promise>, p: Promise): List<Promise> = (all.filterNot { it.date == p.date && it.kept == null } + p)
        .distinctBy { it.date }.sortedBy { it.date }.takeLast(KEEP * 2)

    /** Kept of checked over the last [KEEP] promises checked. */
    fun rate(all: List<Promise>): Pair<Int, Int> {
        val checked = all.filter { it.kept != null }.takeLast(KEEP)
        return checked.count { it.kept == true } to checked.size
    }

    /** Time choices for a kind: every 30 minutes around a middle (the usual bedtime for BED, else fixed hours). */
    fun choices(kind: PromiseKind, usualBed: Int?): List<Int> = when (kind) {
        PromiseKind.WALK -> listOf(7 * 60, 7 * 60 + 30, 12 * 60 + 30, 17 * 60 + 30, 18 * 60 + 30)
        PromiseKind.CIRCUIT -> listOf(7 * 60, 11 * 60, 14 * 60, 16 * 60, 19 * 60)
        PromiseKind.BED -> {
            val mid = usualBed?.let { (it / 30) * 30 } ?: (23 * 60)
            (-2..2).map { Math.floorMod(mid + it * 30, 1440) }
        }
    }
}

// ---------------------------------------------------------------- U4 the floor

/** Your minimum day: steps, circuits (0 = not part of it), minutes in bed. */
data class FloorCfg(val steps: Int = 4000, val circuits: Int = 0, val bedMin: Int = 360)

/**
 * A day against the floor: its band steps, circuits, minutes in bed in the night that ended that day; [met] true / false
 * / null (no data for a part, or today still running); [short] = the parts missed ("3,120 of 4,000 steps").
 */
data class FloorDay(val date: LocalDate, val steps: Int?, val circuits: Int, val bedMin: Int?, val met: Boolean?, val short: List<String>)

object Floor {
    fun day(date: LocalDate, today: LocalDate, steps: Int?, circuits: Int, bedMin: Int?, cfg: FloorCfg): FloorDay {
        val short = ArrayList<String>()
        var unknown = false
        if (cfg.steps > 0) { if (steps == null) unknown = true else if (steps < cfg.steps) short += "${Fmt.count(steps)} of ${Fmt.count(cfg.steps)} steps" }
        if (cfg.circuits > 0 && circuits < cfg.circuits) short += "$circuits of ${cfg.circuits} circuit" + if (cfg.circuits == 1) "" else "s"
        if (cfg.bedMin > 0) { if (bedMin == null) unknown = true else if (bedMin < cfg.bedMin) short += "${Fmt.dur(bedMin)} of ${Fmt.dur(cfg.bedMin)} in bed" }
        val met = when {
            short.isEmpty() && !unknown -> true
            date == today -> null // today can still reach it
            unknown && short.isEmpty() -> null
            else -> false
        }
        return FloorDay(date, steps, circuits, bedMin, met, short)
    }

    /** Yesterday missed the floor and today has not met it yet: Today leads with "never miss twice". 4.6 W2: a tagged day pauses it. */
    fun leads(days: List<FloorDay>, today: LocalDate, skip: Set<LocalDate> = DayTags.now.keys): Boolean {
        if (today in skip || today.minusDays(1) in skip) return false
        val y = days.firstOrNull { it.date == today.minusDays(1) } ?: return false
        val t = days.firstOrNull { it.date == today }
        return y.met == false && t?.met != true
    }

    /**
     * Floor days in a row up to today (today counts once met; an unknown day ends the run). 4.6 W2: a tagged day freezes
     * the run (neither breaks nor extends it).
     */
    fun run(days: List<FloorDay>, today: LocalDate, skip: Set<LocalDate> = DayTags.now.keys): Int {
        val by = days.associateBy { it.date }
        var d = if (today !in skip && by[today]?.met == true) today else today.minusDays(1)
        var n = 0
        val oldest = days.minOfOrNull { it.date } ?: return 0
        while (!d.isBefore(oldest)) {
            if (d in skip) { d = d.minusDays(1); continue }
            if (by[d]?.met != true) break
            n++; d = d.minusDays(1)
        }
        return n
    }

    /** "4,000 steps, 6 h in bed" (the parts set). */
    fun words(cfg: FloorCfg): String = listOfNotNull(
        cfg.steps.takeIf { it > 0 }?.let { "${Fmt.count(it)} steps" },
        cfg.circuits.takeIf { it > 0 }?.let { "$it circuit" + if (it == 1) "" else "s" },
        cfg.bedMin.takeIf { it > 0 }?.let { "${Fmt.dur(it)} in bed" },
    ).joinToString(", ").ifEmpty { "nothing set" }
}

/** U4: true when yesterday missed the floor (Today leads with "never miss twice"). */
fun floorLeads(s: UiState): Boolean {
    val p = s.out.plans
    if (!p.ready || p.floor.isEmpty() || s.past) return false
    return Floor.leads(p.floor, p.floor.last().date)
}

// ---------------------------------------------------------------- U10 one notification a day

object OneADayRules {
    /** Never held: heart alerts, the wake alarm, a slot reminder you set, the one-a-day notification itself, Safety (6.0.2). */
    val EXEMPT: Set<String> = setOf("heart", "wake", "slot", "oneaday", "safety")

    /** True = hold a notification on [channel] (the mode is on and the channel counts). */
    fun held(on: Boolean, channel: String?): Boolean = on && channel != null && channel !in EXEMPT

    /**
     * The one notification: a fix for the band or tonight's data first, then today's promise, then the headline.
     * Null = nothing worth a notification today.
     */
    fun pick(alert: String?, promise: String?, headline: String?): Pair<String, String>? = when {
        !alert.isNullOrBlank() -> "Fix this for your data" to alert
        !promise.isNullOrBlank() -> "Today's promise" to promise
        !headline.isNullOrBlank() -> "Today" to headline
        else -> null
    }

    /** The next time the one-a-day notification goes (epoch ms) at [atMin] after [now]. */
    fun nextAt(now: Long, atMin: Int, zone: ZoneId): Long {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val today = d.atStartOfDay(zone).plusMinutes(Math.floorMod(atMin, 1440).toLong()).toInstant().toEpochMilli()
        return if (today > now) today else d.plusDays(1).atStartOfDay(zone).plusMinutes(Math.floorMod(atMin, 1440).toLong()).toInstant().toEpochMilli()
    }
}
