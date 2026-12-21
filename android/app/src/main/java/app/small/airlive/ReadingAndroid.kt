package app.small.airlive

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import java.time.LocalDate
import java.time.ZoneId

/**
 * 4.7 fork R, the Android reads behind the reading tools (all read-only, off the main thread): every kept day line (no
 * age limit), the meal taps of Eating and fasting, and with Usage access the screen-on minutes of the last full days
 * (Android keeps its screen events for about a week; the part keeps each day's total once read).
 */
object ReadDroid {
    /** Every kept day line; null when the app's engine has not started. */
    fun days(): List<DayRec>? = try { Engine.peek()?.dayRecs() } catch (_: Exception) { null }

    /** The times of meal taps, food entries and last-bite marks (ms); null when the engine has not started. */
    fun bites(): List<Long>? = try {
        Engine.peek()?.burn?.store?.let { st ->
            (st.mealTaps() + st.food().map { it.first } + st.fasts().filter { !it.first }.map { it.t }).sorted()
        }
    } catch (_: Exception) { null }

    /** Screen-on minutes for each full day of the last 8 (null without Usage access). */
    fun screenDays(ctx: Context): Map<LocalDate, Int>? {
        if (!usageAccess(ctx)) return null
        val now = System.currentTimeMillis()
        val from = now - 8 * 86_400_000L
        val ev = ArrayList<UseEv>()
        try {
            val q = (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(from, now)
            val e = UsageEvents.Event()
            while (q.hasNextEvent()) {
                q.getNextEvent(e)
                // 15 = screen interactive, 16 = screen non-interactive
                if (e.eventType == 15 || e.eventType == 16) ev += UseEv(e.timeStamp, e.eventType, "")
            }
        } catch (_: Exception) { return null }
        if (ev.isEmpty()) return null
        val zone = ZoneId.systemDefault()
        // 4.13 V10: the spans moved back by the day's end, so the midnight split splits at the day's end (DayClock; 0 = unchanged)
        val spans = PhoneMath.screenOn(ev, now).map { DayClock.shiftMs(it.from, zone) to DayClock.shiftMs(it.to, zone) }
        // only the days after the first event Android still holds: an earlier day would read as zero minutes
        return Reading.screenByDay(spans, zone, DayClock.shiftMs(maxOf(from, ev.minOf { it.t }), zone), DayClock.dayOfMs(now, zone))
    }
}
