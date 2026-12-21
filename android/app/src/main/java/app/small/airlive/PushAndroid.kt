package app.small.airlive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * 4.14 fork B, the Android glue of Z11: the private preferences "push" (the server, the optional user name and password,
 * the secret; never in Out's switches, so never on a screen's state), and the daily job.
 */
object PushDroid {
    fun keep(a: Context): PushKeep {
        val p = a.getSharedPreferences("push", Context.MODE_PRIVATE)
        // C-25 (a): the password and the HMAC secret are sealed with a Keystore key, like the other secrets (the AI key,
        // Google's token); the rest (server, port, topic, user, the send log) stays in the private preferences
        val dir = java.io.File(a.filesDir, "pushkey") // not "push" (the send log, which Delete all clears)
        val vaults = setOf(Push.K_PASS, Push.K_SECRET).associateWith { k -> KeystoreVault(java.io.File(dir, "$k.bin"), alias = "airlive_push_$k") }
        // a secret an older build kept in plain preferences moves into its vault once
        for ((k, v) in vaults) p.getString(k, null)?.let { old -> try { v.save(old); p.edit().remove(k).apply() } catch (_: Exception) {} }
        return object : PushKeep {
            override fun get(k: String): String? = vaults[k]?.load() ?: p.getString(k, null)
            override fun put(k: String, v: String?) {
                val vault = vaults[k]
                if (vault != null) {
                    // never written in plain text: a Keystore failure leaves it unset (the screen then asks again)
                    try { if (v == null) vault.remove() else vault.save(v) } catch (_: Exception) {}
                    p.edit().remove(k).apply()
                    return
                }
                p.edit().apply { if (v == null) remove(k) else putString(k, v) }.apply()
            }
        }
    }

    /** Schedules (or cancels) the daily job; false = Android refused it (the sends then run while Air Live is open). */
    fun schedule(a: Context, on: Boolean): Boolean = PushJob.schedule(a, on)
}

/**
 * Z11: looks about every 3 hours; sends at most once a day (after 08:00, the day before), at most 4 tries a day 30 minutes
 * apart. A run with nothing due ends at once without reading any numbers. No network constraint: targeting Android 14+,
 * setRequiredNetworkType needs ACCESS_NETWORK_STATE, which the manifest does not ask for (no new permission); a run with no
 * network fails its try and the next look (3 hours on) tries again.
 * Manifest (air-dev): <service android:name=".PushJob" android:exported="false" android:permission="android.permission.BIND_JOB_SERVICE" />
 */
class PushJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val ctx = applicationContext
        Pwr.ran(ctx, PwrPart.JOB_PUSH, 0)
        Out.ensure(ctx)
        if (PushPart.dueDay(System.currentTimeMillis()) == null) return false
        val eng = Engine.get(ctx)
        Thread {
            try { PushPart.runDue({ eng.ui }, wait = true) } catch (_: Exception) {}
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        const val JOB_ID = 4411

        fun schedule(ctx: Context, on: Boolean): Boolean {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return false
            if (!on) { js.cancel(JOB_ID); return false }
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, PushJob::class.java))
                .setPeriodic(3 * 3_600_000L, 3_600_000L)
                .setPersisted(true)
                .build()
            return try { js.schedule(job) == JobScheduler.RESULT_SUCCESS } catch (_: Exception) { false }
        }
    }
}
