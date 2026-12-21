package app.small.airlive

import android.Manifest
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.LocalDate
import java.time.ZoneId

/**
 * 4.13 fork A, the Android reads behind One day, every lane (all read-only, on the part's background thread, only while a
 * screen shows the day): the band's merged minutes and the heart graph's lanes of each local day the day touches (the
 * engine's own, as the heart graph reads them), your circuits, quick-log taps and graph notes from the app's state, the
 * screen turning on and off from Usage access when it is already allowed (never which apps), and the calendar's busy
 * times when the calendar is already allowed (start and end only: titles are not read, the same rule as 4.10's meeting
 * load). Nothing is asked for here and nothing leaves the phone.
 */
object LaneDroid {
    private const val H = 3_600_000L

    /** One day's lanes; null when the app's engine has not started. */
    fun load(date: LocalDate): LaneDay? {
        val eng = Engine.peek() ?: return null
        val app = Out.app() ?: return null
        val s = Out.ui()
        val zone = ZoneId.systemDefault()
        val endMin = DayClock.endMin.coerceIn(0, 23 * 60 + 59)
        val now = System.currentTimeMillis()
        val (s0, s1) = LaneMath.window(date, zone, endMin)
        if (s0 > now) return null
        val days = LaneMath.localDays(s0, s1, zone).filter { !it.isAfter(LocalDate.now(zone)) }
        val src = eng.heartDays
        val hearts = days.mapNotNull { d -> try { src.day(d) } catch (_: Exception) { null } }
        val lanes = days.mapNotNull { d -> try { src.lanes(d) } catch (_: Exception) { null } }
        val notes = try { src.notes() } catch (_: Exception) { emptyList() }
        val screen = if (usageAccess(app)) screen(app, s0 - 12 * H, minOf(s1, now), now) else null
        val calOk = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val meet = if (calOk) meetings(app, s0 - 8 * H, s1) else null
        return LaneMath.build(
            LaneIn(
                date, zone, endMin, now, hearts, lanes, s.burn.runs,
                screen = screen?.first ?: if (usageAccess(app)) emptyList() else null, screenFrom = screen?.second,
                meetings = meet, taps = s.phone.habits, notes = notes,
                // 4.13 V7: a day note ticks when it was written, or at the day's start when written on another day
                dayNotes = s.out.dayNotes.notes.filter { it.date == date }.map { (if (it.at in s0 until s1) it.at else s0) to it.text },
            ),
        )
    }

    /** Screen-on spans between [from] and [to], and the oldest screen event Android still held (null = none). */
    private fun screen(ctx: Context, from: Long, to: Long, now: Long): Pair<List<Pair<Long, Long>>, Long?>? {
        val ev = ArrayList<UseEv>()
        try {
            val q = (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(from, to)
            val e = UsageEvents.Event()
            while (q.hasNextEvent()) {
                q.getNextEvent(e)
                // 15 = screen interactive, 16 = screen non-interactive
                if (e.eventType == 15 || e.eventType == 16) ev += UseEv(e.timeStamp, e.eventType, "")
            }
        } catch (_: Exception) { return null }
        if (ev.isEmpty()) return emptyList<Pair<Long, Long>>() to null
        val spans = PhoneMath.screenOn(ev, minOf(to, now)).map { it.from to it.to }
        return spans to ev.minOf { it.t }
    }

    /** Busy calendar times between [from] and [to]: not all day, not free, not declined, 5 minutes to 8 hours. No titles. */
    private fun meetings(ctx: Context, from: Long, to: Long): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, from); ContentUris.appendId(it, to) }.build()
            val cols = arrayOf(
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.AVAILABILITY, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            )
            ctx.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(2) == 1) continue
                    if (c.getInt(3) == CalendarContract.Events.AVAILABILITY_FREE) continue
                    if (c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val b = c.getLong(0)
                    val e = c.getLong(1)
                    if (e - b in 5 * LaneMath.MIN..8 * H) out += b to e
                }
            }
        } catch (_: Exception) {}
        return out
    }
}
