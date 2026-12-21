package app.small.airlive

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/*
 * Air Live 4.12 fork M, the phone glue: the walk-to-run plan's file (filesDir/measure/walkrun.json, private, no backup,
 * written whole through a temporary file and a rename on one background thread) and S7's spoken call-outs, which go only
 * through the 4.3 H9 voice coach's speak path ([PingDroid.say], the phone's own text-to-speech) while that switch is on.
 */

/** S7's spoken call-outs: the voice coach's voice, only with its switch on (and, in Do Not Disturb, only with its DND switch). */
object MeasureVoice {
    fun say(line: String) {
        val ctx = Out.app() ?: return
        val p = Out.state.prefs
        if (!PingKeys.flag(p, PingKeys.H9, false)) return
        if (!PingKeys.flag(p, PingKeys.H9_DND, false) && PingDroid.dnd(ctx)) return
        PingDroid.say(ctx, line)
        val now = System.currentTimeMillis()
        Out.set { it.copy(ping = it.ping.copy(lastCall = line, lastCallAt = now)) }
    }
}

/**
 * Round 7 C-162: the recording a walk-to-run session starts and stops ([WalkRec]), through the engine's own Record (the
 * same start and stop as its buttons). Called on the main thread from the session's start and end.
 */
object MeasureRec {
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** Starts a recording now (none runs, as [WalkRec.starts] checked); its start, or null when none started. */
    fun start(): Long? {
        val e = Engine.peek() ?: return null
        if (!e.ui.recording) e.toggleRecord()
        return e.ui.takeIf { it.recording }?.trackStart
    }

    /** Stops the recording that started at [at] if it is still the one running, after Lab has filed the session. */
    fun stop(at: Long) {
        main.post {
            val e = Engine.peek() ?: return@post
            if (WalkRec.stops(at, e.ui.recording, e.ui.trackStart)) e.stopRecord()
        }
    }
}

/** The Measure part on the outside hub: loads the walk-to-run plan, moves it on after each session, forgets it on Delete all data. */
object MeasurePart : OutPart {
    private const val FILE = "walkrun.json"
    @Volatile private var dir: File? = null
    /** Bumped by Delete all data: a write queued before it is dropped. */
    @Volatile private var gen = 0
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "air-measure").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }

    override fun init(app: Context) {
        val d = File(app.filesDir, "measure")
        dir = d
        val g = gen
        io.execute {
            val plan = try { File(d, FILE).takeIf { it.exists() }?.zText()?.let(WalkToRun::parse) } catch (_: Exception) { null } ?: WalkPlan()
            Out.set { if (gen != g) it else it.copy(measure = it.measure.copy(ready = true, walk = plan)) }
        }
    }

    /** S7: a session ended (from [WalkRunTest], on the main thread): the plan moves on by the fixed rule and the file follows. */
    fun sessionDone(s: WalkSession) {
        val next = WalkToRun.record(Out.state.measure.walk, s)
        Out.set { it.copy(measure = it.measure.copy(walk = next)) }
        save(next)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Measure) return
        when (c.c) {
            MeasureCmd.Cleared -> { gen++; Out.set { it.copy(measure = MeasureUi(ready = true)) } }
        }
    }

    private fun save(p: WalkPlan) {
        val d = dir ?: return
        val g = gen
        val text = WalkToRun.toJson(p)
        io.execute {
            if (g != gen) return@execute
            try {
                d.mkdirs()
                val tmp = File(d, "$FILE.tmp")
                SafeIo.writeAtomic(File(d, FILE), text.toByteArray(), tmp)
            } catch (_: Exception) {}
        }
    }
}
