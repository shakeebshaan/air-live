package app.small.airlive

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper

/*
 * Air Live 4.3 "Outside the app": the one place the pieces that live outside the app's screen (widgets, wallpaper,
 * screen saver, floating heart, tile, shortcuts, status chip, lock screen rounds, voice coach, briefs, reminders, wake
 * window, sleep sounds, TV page, two hearts, automation hooks, repeater, band wake, room lights, share cards, export,
 * Health Connect write-back, NFC tags) get the band's beats, a once-a-second tick and their switches.
 *
 * Four parts ([OutPart]) do the work: [Surfaces] (OutSurf.kt), [Pings] (OutPing.kt), [NetOut] (OutNet.kt) and
 * [DataOut] (OutData.kt). Every switch and small setting is one string in [OutUi.prefs] (key "<idea>.<name>", for
 * example "h7.on" = "1"), kept in the app's private preferences (no backup, never uploaded). A part that needs the band
 * link and the 1-second tick with the screen off says so in [OutPart.holds]; the record service's notification then
 * keeps the process alive and names what holds it, with Stop.
 *
 * 4.4 adds three parts to the same hub: [Games] (Games.kt: K3 weekly challenges, K5 tilt guard), [PhoneSense]
 * (Sense.kt: C15 step metronome, C16 bed motion, C18 where the phone is, C19 indoor pace, C20 shake to mark) and
 * [CloudAccount] (Cloud.kt: I1 cloud-only readings, I4 cloud backup). The games and tests that run on their own
 * screen (K1, K2, K4, K6, C17, C21) are heart tests ([LabTest]) and run through [Lab].
 *
 * 4.5 "Morning and evening" adds three more: [EveBand] (Eve.kt: P1 tonight's sleep opportunity, P2 alarm against natural
 * wake, P12 out of bed after, P17 tonight's data check, W8 sync nudge, Y5 share-heart-rate guard), [TodayBoard]
 * (Board.kt: U1 today's headline, U2 guess then see, U5 fact of the day, U11 your year, U13 moments of the day, V6 pin
 * board) and [DayPlans] (Plans.kt: O5 unexplained spikes, S4 days since, S6 best hour to go out, T3 best slot, U3
 * tomorrow's one promise, U4 the floor, U10 one notification a day). Their alarms come through [DailyReceiver] and
 * [OutPart.alarm].
 *
 * 4.6 adds [LiveGuard], [Reliable], [DayTagsPart] and [TrustPart]; 4.7 "Experiments" adds [ExpPart] (Experiments.kt: N1-N5,
 * P8, U11's experiments), [ReadPart] (Reading.kt: N6, N7, V1, V2) and [AfterPart] (Aftermath.kt: N8, N9, N10, O13); their
 * screens are routed as "x47:<id>" (X47.kt).
 *
 * 4.8 "Fat loss and food 2" adds [ScalePart] (Scale.kt: R1-R4, R9, R10), [FoodPart] (Food.kt: R5-R7, R12) and [PricePart]
 * (Price.kt: R8, R11, T6-T8, U6, U7); their screens are routed as "x48:<id>" (X48.kt).
 *
 * 4.9 "Sleep 2" adds [CyclesPart] (Cycles.kt: P3, P4, P6, P10, P13, P14), [HabitsPart] (Habits.kt: P5, P7, P9, P11, T11,
 * T15) and [BedsidePart] (Bedside.kt: P15, P16, P18); their screens are routed as "x49:<id>" (X49.kt).
 *
 * 4.10 "Your day in context" adds [PulsePart] (Pulse.kt: O2-O4, O15, T2, T13), [WaysPart] (Ways.kt: T1, T4, T5, S5),
 * [GaugesPart] (Gauges.kt: T9, T10, T12, T14) and [MapPackPart] (MapPack.kt: D24); their screens are routed as "x410:<id>"
 * (X410.kt).
 *
 * 4.11 "Heart checks" adds [ChecksPart] (Checks.kt: O1, O6, O8, O9, U8), [EffortPart] (Effort.kt: O10, O17, S10, Y7),
 * [RecordsPart] (Records.kt: O11, O12, O16) and [StrapPart] (Strap.kt: I3, O7); their screens are routed as "x411:<id>"
 * (X411.kt) and their tests as "test:<id>" through [Lab].
 *
 * 4.12 "Strength and the training plan" adds [StrengthPart] (Strength.kt: Q1, Q2, Q3, Q5, Q8), [TrainingPart] (Training.kt:
 * Q4, S1, S2, S3, S9, S11), [MeasurePart] (Measure.kt, MeasureAndroid.kt: Q6, Q7, S7) and [OutingPart] (Outing.kt: S8, S12, S13); their
 * screens are routed as "x412:<id>" (X412.kt) and their tests as "test:<id>" through [Lab]. New hook: [OutPart.onFix].
 *
 * 4.14b "Games, catching up and the dashboard" adds [DayGamesPart] (DayGames.kt: X1, X2, X9, X10 and the Games place),
 * [CatchPart] (Catch.kt, Usual8.kt: X11-X16), [PatternsPart] (Patterns.kt: X17-X21), [CapturePart] (Capture.kt: X8) and
 * [DashPart] (Dash.kt: X22, X23); their screens are routed as "x414b:<id>" (X414b.kt). The session games X3-X7 (Arcade.kt)
 * are heart tests and run through [Lab].
 */

/** One part of 4.3. Every call comes on the main thread. */
interface OutPart {
    /** Once per process, as soon as anything starts it (the app, a widget, the tile, Android's companion service). */
    fun init(app: Context) {}

    /** Each heart rate packet from the band (bpm and the beat gaps it carried). */
    fun onBpm(now: Long, bpm: Int, rrMs: List<Int>) {}

    /** 4.4: each step from the phone's step detector (while the engine listens: on screen, recording or held). */
    fun onStep(now: Long) {}

    /** 4.12: each GPS fix kept while a route records (the same point the track keeps, with the band's live bpm then). */
    fun onFix(p: Pt) {}

    /** 4.4: a hardware key while the app is on screen ([down] = pressed, [repeat] = auto-repeat count); true = used
     *  (the key does nothing else then). */
    fun onKey(code: Int, down: Boolean, repeat: Int): Boolean = false

    /** Once a second while the app ticks: on screen, recording, a heart test, or held by a part's [holds]. */
    fun onSecond(now: Long, s: UiState) {}

    /** The words for the record service's notification while this part needs the band link with the screen off
     *  ("TV screen on", "Sleep sounds"); null = it does not. */
    fun holds(s: UiState): String? = null

    /** A 4.3 command (each part acts on its own and ignores the rest). */
    fun cmd(c: OutCmd) {}

    /** The app was opened by an outside action (a shortcut, the tile, an NFC tag, a notification); true = handled. */
    fun open(app: Context, action: String?, data: Uri?): Boolean = false

    /** Stop everything this part holds (the notification's Stop with nothing else running). */
    fun stopHolds() {}

    /** 4.5: an alarm or broadcast for [DailyReceiver] (the app may be closed; [init] has run); true = this part's. */
    fun alarm(app: Context, i: android.content.Intent): Boolean = false
}

/** What the 4.3 screens draw: every switch, plus each part's own live state. */
data class OutUi(
    /** Every 4.3 switch and small setting ("h7.on" = "1"); missing = the default (every switch off). */
    val prefs: Map<String, String> = emptyMap(),
    val surf: SurfUi = SurfUi(),
    val ping: PingUi = PingUi(),
    val net: NetUi = NetUi(),
    val data: DataOutUi = DataOutUi(),
    // 4.4: the game parts (K3 weekly challenges, K5 tilt guard), the phone's own sensing (C15, C16, C18, C19, C20)
    // and the Google account (I1 cloud-only readings, I4 cloud backup)
    val games: GameUi = GameUi(),
    val sense: SenseUi = SenseUi(),
    val cloud: CloudUi = CloudUi(),
    // 4.5: the evening and the band (P1, P2, P12, P17, W8, Y5), the Today board (U1, U2, U5, U11, U13, V6) and the
    // day's plans (O5, S4, S6, T3, U3, U4, U10)
    val eve: EveUi = EveUi(),
    val board: BoardUi = BoardUi(),
    val plans: PlansUi = PlansUi(),
    // 4.6 Numbers you can trust: the live link checks (LiveGuard.kt), the recorder and its checks (Reliable.kt), day tags
    // (Usual.kt), methods and sums (Explain.kt)
    val guard: GuardUi = GuardUi(),
    val rely: RelyUi = RelyUi(),
    val tags: TagUi = TagUi(),
    val trust: TrustUi = TrustUi(),
    // 4.7 Experiments: self-experiments and the worst night (Experiments.kt), reading tools (Reading.kt), after effects,
    // log-button curves, the decision log and illness look-backs (Aftermath.kt)
    val exp: ExpUi = ExpUi(),
    val read: ReadUi = ReadUi(),
    val after: AfterUi = AfterUi(),
    // 4.8 Fat loss and food 2: the scale and the real burn (Scale.kt), food, cravings and medicines (Food.kt), the calorie
    // price list, steps and goals (Price.kt)
    val scale: ScaleUi = ScaleUi(),
    val food: FoodUi = FoodUi(),
    val price: PriceUi = PriceUi(),
    // 4.9 Sleep 2: the night read closely (Cycles.kt), sleep habits (Habits.kt), at the bedside (Bedside.kt)
    val cycles: CyclesUi = CyclesUi(),
    val habits: HabitsUi = HabitsUi(),
    val bedside: BedsideUi = BedsideUi(),
    // 4.10 Your day in context: the heart in the day (Pulse.kt), places and moving (Ways.kt), the phone's gauges (Gauges.kt),
    // the offline map pack (MapPack.kt)
    val pulse: PulseUi = PulseUi(),
    val ways: WaysUi = WaysUi(),
    val gauges: GaugesUi = GaugesUi(),
    val mappack: MapPackUi = MapPackUi(),
    // 4.11 Heart checks: the breathing and morning checks and the check-up day (Checks.kt), threshold, best efforts,
    // stand-ups and sessions added afterwards (Effort.kt), blood pressure, blood tests and the doctor sheet (Records.kt),
    // an external heart strap (Strap.kt)
    val checks: ChecksUi = ChecksUi(),
    val effort: EffortUi = EffortUi(),
    val records: RecordsUi = RecordsUi(),
    val strap: StrapUi = StrapUi(),
    // 4.12 Strength and the training plan: rep speed, balance, benchmarks, circuit time, best hour (Strength.kt), effort
    // ratings, 80/20, sameness, fresh for a date, sweat rate, the week sketch (Training.kt), angles, stair power, the
    // walk-to-run plan (Measure.kt), pacing, auto-pause, photo pins (Outing.kt)
    val strength: StrengthUi = StrengthUi(),
    val training: TrainingUi = TrainingUi(),
    val measure: MeasureUi = MeasureUi(),
    val outing: OutingUi = OutingUi(),
    // 4.13 Tools for reading: one day on every lane (Lanes.kt), saved chart views and your own numbers (Views.kt), where
    // today ranks, what moved this month, next milestones, four questions (Ranks.kt), notes on every chart and the day's
    // end (DayNotes.kt, DayClock.kt), other languages and sunlight mode (Look.kt)
    val lanes: LanesUi = LanesUi(),
    val views: ViewsUi = ViewsUi(),
    val ranks: RanksUi = RanksUi(),
    val dayNotes: NotesUi = NotesUi(),
    val look: LookUi = LookUi(),
    // 4.14 Privacy, export and other apps: history encrypted and the backup file (Safe.kt), the request ledger, the
    // zero-network build and verify-your-download (NetLedger.kt), push to your own server (Push.kt), open-format export,
    // the masked digest and never-send switches (Formats.kt), doors for other apps and the buzz inbox (Doors.kt), the best
    // time to charge (Charge.kt), app lock and hidden previews (Lock.kt), demo mode (Demo.kt)
    val safe: SafeUi = SafeUi(),
    val ledger: LedgerUi = LedgerUi(),
    val push: PushUi = PushUi(),
    val formats: FormatsUi = FormatsUi(),
    val doors: DoorsUi = DoorsUi(),
    val charge: ChargeUi = ChargeUi(),
    val lock: LockUi = LockUi(),
    val demo: DemoUi = DemoUi(),
    // 4.14b Games, catching up and the dashboard: the day games and the Games place (DayGames.kt), catching up with your usual
    // (Catch.kt), patterns (Patterns.kt), the zone capture map (Capture.kt), the everything dashboard (Dash.kt)
    val dayGames: DayGamesUi = DayGamesUi(),
    val catchUp: CatchUi = CatchUi(),
    val patterns: PatternsUi = PatternsUi(),
    val capture: CaptureUi = CaptureUi(),
    val dash: DashUi = DashUi(),
    // 4.15.2 Record by itself (AutoRec.kt): walks, runs and rides recorded as routes without a tap
    val autoRec: AutoRecUi = AutoRecUi(),
    // 5.1.2 part 2 Battery use (Power.kt): where Air Live's power went, measured on this phone
    val power: PwrUi = PwrUi(),
    /** 5.1.3: Android's thermal status, the budget's step-down and the last hour checked (HeatPart). */
    val heat: HeatUi = HeatUi(),
) {
    fun on(key: String): Boolean = prefs[key] == "1"
    fun pref(key: String): String? = prefs[key]
    fun int(key: String, def: Int): Int = prefs[key]?.toIntOrNull() ?: def
}

sealed interface OutCmd {
    /** Set a switch or setting (null removes it, back to its default). */
    data class Pref(val key: String, val value: String?) : OutCmd
    /** Switch helper: [Pref] with "1" or null. */
    data class Switch(val key: String, val on: Boolean) : OutCmd
    data class Surf(val c: SurfCmd) : OutCmd
    data class Ping(val c: PingCmd) : OutCmd
    data class Net(val c: NetCmd) : OutCmd
    data class Data(val c: DataOutCmd) : OutCmd
    // 4.4
    data class Game(val c: GameCmd) : OutCmd
    data class Sense(val c: SenseCmd) : OutCmd
    data class Cloud(val c: CloudCmd) : OutCmd
    // 4.5
    data class Eve(val c: EveCmd) : OutCmd
    data class Board(val c: BoardCmd) : OutCmd
    data class Plans(val c: PlanCmd) : OutCmd
    data class Guard(val c: GuardCmd) : OutCmd
    data class Rely(val c: RelyCmd) : OutCmd
    data class Tags(val c: TagCmd) : OutCmd
    data class Trust(val c: TrustCmd) : OutCmd
    // 4.7
    data class Exp(val c: ExpCmd) : OutCmd
    data class Read(val c: ReadCmd) : OutCmd
    data class After(val c: AfterCmd) : OutCmd
    // 4.8
    data class Scale(val c: ScaleCmd) : OutCmd
    data class Food(val c: FoodCmd) : OutCmd
    data class Price(val c: PriceCmd) : OutCmd
    // 4.9
    data class Cycles(val c: CyclesCmd) : OutCmd
    data class Habits(val c: HabitsCmd) : OutCmd
    data class Bedside(val c: BedsideCmd) : OutCmd
    // 4.10
    data class Pulse(val c: PulseCmd) : OutCmd
    data class Ways(val c: WaysCmd) : OutCmd
    data class Gauges(val c: GaugesCmd) : OutCmd
    data class MapPack(val c: MapPackCmd) : OutCmd
    // 4.11
    data class Checks(val c: ChecksCmd) : OutCmd
    data class Effort(val c: EffortCmd) : OutCmd
    data class Records(val c: RecordsCmd) : OutCmd
    data class Strap(val c: StrapCmd) : OutCmd
    // 4.12
    data class Strength(val c: StrengthCmd) : OutCmd
    data class Training(val c: TrainingCmd) : OutCmd
    data class Measure(val c: MeasureCmd) : OutCmd
    data class Outing(val c: OutingCmd) : OutCmd
    /** 5.1.2 C: open the system page that fixes [f] (location, battery saver, the maker's auto-start). */
    data class RecFixOpen(val f: RecFix) : OutCmd
    /** 5.1.2 part 2 Battery use: the figure Android shows for Air Live, typed in (null clears it); Share; read the log again. */
    data class PowerAndroid(val mah: Int?) : OutCmd
    data object PowerShare : OutCmd
    data object PowerRefresh : OutCmd
    // 4.13
    data class Lanes(val c: LanesCmd) : OutCmd
    data class Views(val c: ViewsCmd) : OutCmd
    data class Ranks(val c: RanksCmd) : OutCmd
    data class Notes(val c: NotesCmd) : OutCmd
    data class Look(val c: LookCmd) : OutCmd
    // 4.14
    data class Safe(val c: SafeCmd) : OutCmd
    data class Ledger(val c: LedgerCmd) : OutCmd
    data class Push(val c: PushCmd) : OutCmd
    data class Formats(val c: FormatsCmd) : OutCmd
    data class Doors(val c: DoorsCmd) : OutCmd
    data class Charge(val c: ChargeCmd) : OutCmd
    data class Lock(val c: LockCmd) : OutCmd
    data class Demo(val c: DemoCmd) : OutCmd
    // 4.14b
    data class DayGames(val c: DayGamesCmd) : OutCmd
    data class Catch(val c: CatchCmd) : OutCmd
    data class Patterns(val c: PatternsCmd) : OutCmd
    data class Capture(val c: CaptureCmd) : OutCmd
    data class Dash(val c: DashCmd) : OutCmd
    /** The record service's Stop while only 4.3 parts hold it. */
    data object StopHolds : OutCmd
}

/** The outside actions that open the app (launcher shortcuts, the tile, NFC tags, notifications). */
object OutActions {
    const val RECORD = "app.small.airlive.action.RECORD"
    const val SESSION = "app.small.airlive.action.SESSION"
    const val BREATHE = "app.small.airlive.action.BREATHE"
    const val MARK = "app.small.airlive.action.MARK"
    const val CONNECT = "app.small.airlive.action.CONNECT"
    const val BEDTIME = "app.small.airlive.action.BEDTIME"
    const val FOCUS = "app.small.airlive.action.FOCUS"
    const val WORKOUT = "app.small.airlive.action.WORKOUT"
    /** Open a screen by its id (extra [EXTRA_SCREEN]). */
    const val SCREEN = "app.small.airlive.action.SCREEN"
    const val EXTRA_SCREEN = "screen"
    /** NFC tags carry airlive://do/<what> (I5). */
    const val SCHEME = "airlive"
}

/**
 * The 4.3 hub. [ensure] loads the switches (any part may call it, with or without the app's engine); the engine calls
 * [attach] so the parts can read and change the app's state, then feeds [onBpm] and [onSecond].
 */
object Out {
    /** Every part, in the order they are called (4.14 SafePart first: a W4 restore moves the other parts' files in before they read them). */
    val parts: List<OutPart> get() = listOf(SafePart, Surfaces, Pings, NetOut, DataOut, Games, PhoneSense, CloudAccount, EveBand, TodayBoard, DayPlans, LiveGuard, Reliable, DayTagsPart, TrustPart, ExpPart, ReadPart, AfterPart, ScalePart, FoodPart, PricePart, CyclesPart, HabitsPart, BedsidePart, PulsePart, WaysPart, GaugesPart, MapPackPart, ChecksPart, EffortPart, RecordsPart, StrapPart, StrengthPart, TrainingPart, MeasurePart, OutingPart, LanesPart, ViewsPart, RanksPart, NotesPart, LookPart, LedgerPart, PushPart, FormatsPart, DoorsPart, ChargePart, LockPart, DemoPart, DayGamesPart, CatchPart, PatternsPart, CapturePart, DashPart, AutoRec, PowerPart, HeatPart)

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    private var prefs: SharedPreferences? = null
    private var ui0: () -> UiState = { UiState() }
    private var put: (OutUi) -> Unit = {}
    private var hold: (Boolean) -> Unit = {}
    private var held = false

    /** The 4.3 state now (also readable by a widget or the tile when the app's screen never opened). */
    @Volatile var state: OutUi = OutUi()
        private set

    /** 4.6: asks the app to work its insights out again (set by the Engine; a day tag changes the usual ranges). */
    @Volatile var again: () -> Unit = {}

    /** The app's state now (made-up in tests; the engine's once attached). */
    fun ui(): UiState = ui0()

    /** The application context once anything started 4.3 (null in plain JVM tests). */
    fun app(): Context? = app

    /** Load the switches and start every part once per process. Safe to call from any component, many times. */
    fun ensure(ctx: Context) {
        if (app != null) return
        val a = ctx.applicationContext ?: ctx
        app = a
        prefs = a.getSharedPreferences("outside", Context.MODE_PRIVATE)
        val p = prefs?.all?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }?.toMap().orEmpty()
        state = state.copy(prefs = p)
        for (part in parts) try { part.init(a) } catch (_: Exception) {}
    }

    /** The engine: the parts read [ui] and the screens get every change through [put]; [hold] starts or stops the
     *  record service's notification (the band link and the tick with the screen off). */
    fun attach(ctx: Context, ui: () -> UiState, put: (OutUi) -> Unit, hold: (Boolean) -> Unit) {
        ui0 = ui
        this.put = put
        this.hold = hold
        ensure(ctx)
        put(state)
    }

    /** Change the 4.3 state (any thread; the screens see it on the main thread). */
    fun set(f: (OutUi) -> OutUi) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { set(f) }; return }
        state = f(state)
        put(state)
    }

    fun pref(key: String): String? = state.prefs[key]
    fun on(key: String): Boolean = state.on(key)

    fun setPref(key: String, value: String?) {
        prefs?.edit()?.apply { if (value == null) remove(key) else putString(key, value) }?.apply()
        set { it.copy(prefs = if (value == null) it.prefs - key else it.prefs + (key to value)) }
    }

    /** Called by the engine on every heart rate packet. */
    fun onBpm(now: Long, bpm: Int, rrMs: List<Int>) {
        for (p in parts) try { p.onBpm(now, bpm, rrMs) } catch (_: Exception) {}
    }

    /** 4.4: called by the engine on each phone step. */
    fun onStep(now: Long) {
        for (p in parts) try { p.onStep(now) } catch (_: Exception) {}
    }

    /** 4.12: called by the engine on each GPS fix it keeps while recording a route. */
    fun onFix(pt: Pt) {
        for (p in parts) try { p.onFix(pt) } catch (_: Exception) {}
    }

    /** 4.4: a hardware key while the app is on screen; true = a part used it. */
    fun onKey(code: Int, down: Boolean, repeat: Int): Boolean =
        parts.any { p -> try { p.onKey(code, down, repeat) } catch (_: Exception) { false } }

    /** Called by the engine's 1-second tick. */
    fun onSecond(now: Long, s: UiState) {
        for (p in parts) try { p.onSecond(now, s) } catch (_: Exception) {}
        recheck()
    }

    fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Pref -> setPref(c.key, c.value)
            is OutCmd.Switch -> setPref(c.key, if (c.on) "1" else null)
            OutCmd.StopHolds -> for (p in parts) try { p.stopHolds() } catch (_: Exception) {}
            else -> {}
        }
        for (p in parts) try { p.cmd(c) } catch (_: Exception) {}
        recheck()
    }

    /** An outside action opened the app: the first part that knows it handles it. */
    fun open(ctx: Context, action: String?, data: Uri?): Boolean {
        ensure(ctx)
        if (Demo.active) return false // C-24: demo mode runs nothing from outside against the real data
        val done = parts.any { p -> try { p.open(ctx, action, data) } catch (_: Exception) { false } }
        recheck()
        return done
    }

    /** 4.5: an alarm or broadcast for [DailyReceiver]: the first part that knows it handles it. */
    fun alarm(ctx: Context, i: android.content.Intent): Boolean {
        ensure(ctx)
        val done = parts.any { p -> try { p.alarm(ctx.applicationContext ?: ctx, i) } catch (_: Exception) { false } }
        recheck()
        return done
    }

    /** True while any part needs the band link and the tick with the screen off. */
    val keepAlive: Boolean get() = holdWords(ui()) != null

    /** What holds the record service now, joined ("TV screen on · Sleep sounds"); null = nothing. */
    fun holdWords(s: UiState): String? =
        parts.mapNotNull { p -> try { p.holds(s) } catch (_: Exception) { null } }.takeIf { it.isNotEmpty() }?.joinToString(" · ")

    /** A part's hold changed (started by a tap, a tag, an alarm or the band appearing): start or stop the service. */
    fun recheck() {
        val now = keepAlive
        if (now != held) {
            held = now
            try { hold(now) } catch (_: Exception) {}
        }
    }
}
