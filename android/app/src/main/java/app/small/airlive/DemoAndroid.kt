package app.small.airlive

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/**
 * Air Live 4.14 W5, the Android glue: the sample year is made on one background thread when demo mode goes on, held in
 * memory while it is on (never in a file), remade every [Demo.FRESH_MS] so its "now" keeps up with the clock (the year
 * itself is made once a day), and dropped when it goes off. MainActivity shows [Demo.pick] of it and wraps the engine's
 * actions in [DemoActs].
 */
object DemoHold {
    /** The sample on show (null = off, or still being made). */
    var built: DemoBuilt? by mutableStateOf(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var year: DemoYear? = null

    /** Make or remake the sample when it is missing, from another day or older than [Demo.FRESH_MS]; [sdk] = the phone's Android version. */
    fun ensure(sdk: Int) {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val last = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val b = built
        if (b != null && b.today == last && now - b.nowMs < Demo.FRESH_MS) return
        if (job?.isActive == true) return
        if (b == null) Out.cmd(OutCmd.Demo(DemoCmd.Making))
        job = scope.launch {
            val y = year?.takeIf { it.last == last && it.zone == zone } ?: DemoYear(last, zone)
            val made = try { Demo.build(y, Instant.ofEpochMilli(now), sdk) } catch (_: Exception) { null } ?: return@launch
            withContext(Dispatchers.Main) {
                if (!Demo.active) return@withContext
                year = y
                built = built?.let { Demo.carry(it, made) } ?: made
                Out.cmd(OutCmd.Demo(DemoCmd.Made(y.first, y.last, made.days.size)))
                // 5.2 B9 W5: the widgets and the tile take the new sample at once (also in a process the app's screen never opened)
                Out.cmd(OutCmd.Surf(SurfCmd.Refresh))
            }
        }
    }

    /** Demo mode went off: forget the sample (the real state is back at once). */
    fun drop() {
        job?.cancel()
        job = null
        built = null
        year = null
    }

    /** A history view, a scrub or a past day on the sample. */
    fun hist(c: HistCmd) {
        val b = built ?: return
        scope.launch {
            val n = try { Demo.hist(b, c) } catch (_: Exception) { null } ?: return@launch
            withContext(Dispatchers.Main) { if (built === b) built = n }
        }
    }

    /** Show another of the sample's recordings. */
    fun pick(start: Long?) {
        val b = built ?: return
        if (start == null || b.ui.sessions.any { it.start == start }) built = b.with(b.ui.copy(shownSession = start))
    }
}

/**
 * W5: the actions while demo mode is on. Moving around, the look settings, sharing a picture of a made-up screen and the
 * switches of [Demo.KEEP] pass; the history views and the shown recording are answered by the sample; everything else
 * would write or send real data and says "Not in demo mode" instead.
 */
class DemoActs(private val real: Actions, private val ctx: Context) : Actions {
    private fun no() {
        Out.cmd(OutCmd.Demo(DemoCmd.Refused))
        try { Toast.makeText(ctx, Demo.NO, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
    }

    override fun scan() = no()
    override fun connect(f: Found) = no()
    override fun disconnect() = no()
    override fun toggleRecord() = no()
    override fun share() = no()
    override fun openMap() = no()
    override fun allowHistory() = no()
    override fun refreshHistory() = no()
    override fun toggleFeel() = no()
    override fun setZones(age: Int?, rest: Int?) = no()
    override fun recoveryTest() = no()
    override fun pickSession(start: Long?) = DemoHold.pick(start)
    override fun shareSession(start: Long) = no()
    override fun toggleMap() = no()
    override fun allowMotion() = no()
    override fun onPage(page: Int) = real.onPage(page)
    override fun setSleepNeed(min: Int) = no()
    override fun allowOlder() = no()
    override fun burn(c: BurnCmd) = no()
    override fun trail(c: TrailCmd) = no()
    override fun phone(c: PhoneCmd) = no()
    override fun uiSound(kind: UiSound) = real.uiSound(kind)
    override fun hist(c: HistCmd) = if (Demo.allows(c)) DemoHold.hist(c) else no()
    override fun goTo(page: Int) = real.goTo(page)
    override fun setup(c: SetupCmd) = no()
    override fun setting(c: SettingCmd) = real.setting(c)
    /** The heartbeat sound follows the real band's beats: never while on. */
    override fun heartNow(open: Boolean) = real.heartNow(false)
    override fun onScreen(name: String) = real.onScreen(name)
    override fun lab(c: LabCmd) = no()
    override fun buzz(c: BuzzCmd) = no()
    override fun ai(c: AiCmd) = no()
    override fun note(c: NoteCmd) = no()
    /** A picture or a table of a made-up screen: made from the sample, so it may go. */
    override fun shareFile(name: String, mime: String, bytes: ByteArray) = real.shareFile(name, mime, bytes)
    override fun out(c: OutCmd) = if (Demo.allows(c)) real.out(c) else no()
}
