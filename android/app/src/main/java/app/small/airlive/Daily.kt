package app.small.airlive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable

/*
 * Air Live 4.5 "Morning and evening": the hub glue for its three parts on the outside hub ([Out]):
 * - [EveBand] (Eve.kt, EveAndroid.kt, ClearEve.kt): P1 tonight's sleep opportunity, P2 alarm against natural wake, P12
 *   out of bed after, P17 tonight's data check, W8 sync nudge, Y5 share-heart-rate guard.
 * - [TodayBoard] (Board.kt, BoardAndroid.kt, ClearBoard.kt): U1 today's headline, U2 guess then see, U5 fact of the day,
 *   U11 your year, U13 moments of the day, V6 pin board (the Today tab draws its cards through [TodayCards]).
 * - [DayPlans] (Plans.kt, PlansAndroid.kt, ClearPlans.kt): O5 unexplained spikes, S4 days since, S6 best hour to go
 *   out, T3 best slot today, U3 tomorrow's one promise, U4 the floor, U10 one notification a day ([OneADay] gates the
 *   app's own reminders).
 * Their screens are routed as "d45:<id>"; their alarms come back through [DailyReceiver].
 */

/** 4.5: the alarms of the three parts (each part's own actions; the app may be closed). */
class DailyReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Pwr.ran(c, PwrPart.RCV_DAILY, 0)
        try { Out.alarm(c.applicationContext ?: c, i) } catch (_: Exception) {}
    }
}

object Daily {
    /** The route prefix of every 4.5 screen. */
    const val ROUTE = "d45:"

    /** A PendingIntent-ready intent for [DailyReceiver] with [action] (each part names its own, "app.small.airlive.d45.<part>.<what>"). */
    fun intent(ctx: Context, action: String): Intent = Intent(ctx, DailyReceiver::class.java).setAction(action)
}

/** A 4.5 screen by its id (after "d45:"). */
@Composable
fun DailyRoute(id: String, s: UiState) {
    when {
        id in EVE_IDS -> EveScreen(id, s)
        id in BOARD_IDS -> BoardScreen(id, s)
        id in PLAN_IDS -> PlanScreen(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
