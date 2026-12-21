package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import java.io.File

/**
 * 3.0 C3: Google Play services' Activity Recognition (the free Transition API) tells Air Live when the wearer starts being
 * still, walking, running, cycling or in a vehicle, even while the app is closed. Each change is kept in the app's
 * private storage (3 days) for the day's timeline; nothing leaves the phone.
 */
class DoingReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Pwr.ran(c, PwrPart.RCV_DOING, 0)
        if (!ActivityTransitionResult.hasResult(i)) return
        val r = ActivityTransitionResult.extractResult(i) ?: return
        val now = System.currentTimeMillis()
        val el = SystemClock.elapsedRealtimeNanos()
        val marks = r.transitionEvents.filter { it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER }.mapNotNull { e ->
            val w = Doings.doing(e.activityType) ?: return@mapNotNull null
            DoingMark(now - (el - e.elapsedRealTimeNanos) / 1_000_000, w, 'g')
        }
        if (marks.isEmpty()) return
        // 5.1.2 C: the recording health log notes each change Play services sent (no place)
        RecLogFile.add(c.applicationContext ?: c, RecEv.DOING, marks.sortedBy { it.t }.joinToString(";") { it.what.name })
        Doings.append(c, marks)
        Engine.peek()?.onDoing(marks)
        // 4.15.2: a walk, run or ride starts a recording by itself (with the day trail on or off). Round 5 C-103: first,
        // so the day trail below sees the recording and lets its GPS draw the trail (one walk, one GPS service)
        try { AutoRec.onMarks(c.applicationContext, marks) } catch (_: Exception) {} // round 6 C-148: a throw never skips the trail
        // 3.2: L1 moves the still alert's time; D26 starts or stops the day's trail
        Nudges.onDoing(c.applicationContext, marks)
        Trails.onDoing(c.applicationContext, marks)
    }
}

object Doings {
    private val types = listOf(DetectedActivity.STILL, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.IN_VEHICLE)

    fun doing(type: Int): Doing? = when (type) {
        DetectedActivity.STILL -> Doing.STILL
        DetectedActivity.WALKING, DetectedActivity.ON_FOOT -> Doing.WALK
        DetectedActivity.RUNNING -> Doing.RUN
        DetectedActivity.ON_BICYCLE -> Doing.BIKE
        DetectedActivity.IN_VEHICLE -> Doing.VEHICLE
        else -> null
    }

    fun file(c: Context) = File(c.filesDir, "doing.csv")

    @Synchronized
    fun append(c: Context, marks: List<DoingMark>) {
        try { file(c).zAppend(marks.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
    }

    /** The last 3 days of changes (older lines are dropped from the file). */
    @Synchronized
    fun load(c: Context): List<DoingMark> {
        val f = file(c)
        if (!f.exists()) return emptyList()
        val keep = System.currentTimeMillis() - 3 * 24 * 3600_000L
        val all = try { f.zLines().mapNotNull(DoingMark::parse) } catch (_: Exception) { emptyList() }
        val out = all.filter { it.t >= keep }.sortedBy { it.t }
        if (out.size < all.size) try { f.zWrite(out.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
        return out
    }

    fun playServices(c: Context): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS
    } catch (_: Exception) {
        false
    }

    fun allowed(c: Context): Boolean = Build.VERSION.SDK_INT < 29 ||
        c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    /** Asks Play services for the five transitions; [done] gets null on success or the reason it failed. */
    @SuppressLint("MissingPermission") // checked by allowed() first
    fun start(c: Context, done: (String?) -> Unit) {
        if (!allowed(c)) return done("Physical activity is not allowed")
        val req = ActivityTransitionRequest(types.map { ActivityTransition.Builder().setActivityType(it).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build() })
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(c, 7, Intent(c, DoingReceiver::class.java), flags)
        try {
            ActivityRecognition.getClient(c).requestActivityTransitionUpdates(req, pi)
                .addOnSuccessListener { done(null) }
                .addOnFailureListener { done(it.javaClass.simpleName) }
        } catch (e: Exception) {
            done(e.javaClass.simpleName)
        }
    }
}
