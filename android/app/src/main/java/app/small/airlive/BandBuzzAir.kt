package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.fitbit.goldengate.bindings.GoldenGate
import com.fitbit.goldengate.bindings.coap.CoapEndpoint
import com.fitbit.goldengate.bindings.coap.data.Method
import com.fitbit.goldengate.bindings.coap.data.OutgoingRequestBuilder
import com.fitbit.goldengate.bindings.dtls.DtlsProtocolStatus.TlsProtocolState.TLS_STATE_ERROR
import com.fitbit.goldengate.bindings.dtls.DtlsProtocolStatus.TlsProtocolState.TLS_STATE_SESSION
import com.fitbit.goldengate.bindings.dtls.TlsKeyResolver
import com.fitbit.goldengate.bindings.io.RxSource
import com.fitbit.goldengate.bindings.io.TxSink
import com.fitbit.goldengate.bindings.node.BluetoothAddressNodeKey
import com.fitbit.goldengate.bindings.node.NodeKey
import com.fitbit.goldengate.bindings.stack.DtlsSocketNetifGattlink
import com.fitbit.goldengate.bindings.stack.Stack
import com.fitbit.goldengate.bindings.stack.StackEvent
import io.reactivex.Single
import io.reactivex.disposables.CompositeDisposable
import kotlinx.coroutines.delay
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit

/*
 * L2: the still alert on the wrist too. The Air has no public way to vibrate; the open-source fitbit_air package
 * (MIT; its Android plugin's tap(), ported here) found one over the band's own tracker channel: Bluetooth -> Gattlink
 * -> a DTLS session with Golden Gate's public bootstrap key -> CoAP /settings. The transport is Golden Gate
 * (Apache-2.0: the Kotlin bindings in com/fitbit/goldengate/bindings and libgg.so + libxp.so, built from its public
 * source). Nothing comes from Google's app: no key, no token, no code.
 *
 * The rules this follows (all binding):
 * - Buzz only: one read of the vibration strength, one tap, one read back. No event or capture reads, no pairing,
 *   no device reset, no firmware call.
 * - The strength is never left changed: tap() sends [the other strength, the wearer's strength] in one message, so the
 *   band plays one pulse and keeps the wearer's strength; it is read back, and written back if it differs. The
 *   strength read before the tap is saved first; if the app was stopped mid-tap, the next start restores it.
 * - Google Health's sync comes first: while the band's channel is busy the buzz waits up to 10 s, then skips (the
 *   phone's buzz carries the alert). At most one band buzz per still alert; a buzz never retries the tap.
 * - Off by default, with a test button. It switches itself off after 2 refusals from the band or a dropped link.
 * - After each tap the channel goes back to Google Health at once (a handshake no key can answer, so the band resets
 *   the channel and Google Health reconnects alone) instead of leaving it stuck for a minute.
 */

/** How one try ended: the words shown under the switch; [refusal] and [dropped] count towards switching off. */
enum class BuzzOutcome(val words: String, val ok: Boolean = false, val refusal: Boolean = false, val dropped: Boolean = false) {
    DONE("Buzzed", ok = true),
    RESTORED("Vibration strength restored after an interrupted buzz", ok = true),
    BUSY("Skipped: the band was busy syncing with Google Health; the phone buzzed"),
    REFUSED("The band refused the buzz", refusal = true),
    NOT_VERIFIED("The band's vibration strength did not read back as before; written back", refusal = true),
    NO_SESSION("The band did not open a session (Google Health may be using it)"),
    NO_REPLY("The band did not answer"),
    DROPPED("The Bluetooth link dropped", dropped = true),
    NO_BAND("No Fitbit Air is paired with this phone"),
    UNREACHABLE("Could not reach the band (out of range, or Bluetooth busy)"),
    NO_LIBRARY("This phone cannot run the band buzz (no 64-bit or 32-bit Arm library for it)"),
    NO_PERMISSION("Needs Nearby devices for Air Live"),
    BLUETOOTH_OFF("Bluetooth is off"),
    TIMEOUT("Took too long; stopped"),
}

/** L2's decisions, kept pure so they are tested off the phone. */
object BuzzRules {
    const val MAX_REFUSALS = 2
    val TRACKER_SERVICE: UUID = UUID.fromString("abbaff00-e56a-484c-b832-8b17cf6cbfe8")
    val TRACKER_TX: UUID = UUID.fromString("abbaff01-e56a-484c-b832-8b17cf6cbfe8")
    val TRACKER_RX: UUID = UUID.fromString("abbaff02-e56a-484c-b832-8b17cf6cbfe8")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** The read of the vibration strength (a PUT on /settings asking for the haptics entry). */
    val PROBE: ByteArray = byteArrayOf(0x0a, 0x01, 0x01)

    /** Strengths: 2 = low, 3 = high. Only these two answers are accepted. */
    fun parseStrength(responseClass: Int, body: ByteArray): Int? {
        if (responseClass != 2 || body.size != 6) return null
        val head = byteArrayOf(10, 4, 10, 2, 8)
        if (!body.copyOfRange(0, 5).contentEquals(head)) return null
        return body[5].toInt().takeIf { it == 2 || it == 3 }
    }

    fun other(strength: Int): Int {
        require(strength == 2 || strength == 3) { "Unsupported strength" }
        return if (strength == 2) 3 else 2
    }

    /** One message, two entries: the band plays one pulse and keeps [original]. */
    fun tap(original: Int): ByteArray = entries(other(original), original)
    fun write(strength: Int): ByteArray = entries(strength)

    private fun entries(vararg s: Int): ByteArray = s.flatMap { v ->
        require(v == 2 || v == 3) { "Unsupported strength" }
        listOf<Byte>(10, 4, 10, 2, 8, v.toByte())
    }.toByteArray()

    /** The switch after one try: a test or an alert both count; 2 refusals or a dropped link switch it off. */
    fun after(s: BuzzUi, o: BuzzOutcome, now: Long): BuzzUi {
        val refusals = s.refusals + if (o.refusal) 1 else 0
        val off = when {
            o.dropped -> "Switched itself off: the Bluetooth link dropped during a buzz."
            refusals >= MAX_REFUSALS -> "Switched itself off after $refusals refusals from the band."
            else -> null
        }
        return s.copy(
            busy = false, last = o.words, lastOk = o.ok, lastAt = now, refusals = refusals,
            on = s.on && off == null, offReason = off ?: s.offReason,
            available = o != BuzzOutcome.NO_LIBRARY && s.available,
            unavailable = if (o == BuzzOutcome.NO_LIBRARY) o.words else s.unavailable,
        )
    }

    /** How a write went: success, another answer (a refusal), or no answer. */
    enum class Write { OK, REFUSED, SILENT }

    /** The tap's result once the strength is known to be the wearer's again ([wroteBack] = it had to be written back). */
    fun tapOutcome(w: Write, wroteBack: Boolean): BuzzOutcome = when (w) {
        Write.OK -> if (wroteBack) BuzzOutcome.NOT_VERIFIED else BuzzOutcome.DONE
        Write.REFUSED -> BuzzOutcome.REFUSED
        Write.SILENT -> BuzzOutcome.NO_REPLY
    }

    /** The phone's own Bluetooth link to the band dropped [sinceTryEndMs] after a band buzz: within 15 s it counts against the buzz. */
    fun linkDropped(s: BuzzUi, sinceTryEndMs: Long): BuzzUi =
        if (s.on && sinceTryEndMs in 0..15_000) s.copy(on = false, offReason = "Switched itself off: the band's link to this phone dropped right after a buzz.") else s

    /** Switching on starts a fresh count; switching off keeps the last words. */
    fun switched(s: BuzzUi, on: Boolean): BuzzUi = if (on) s.copy(on = true, refusals = 0, offReason = null) else s.copy(on = false)
}

/**
 * Watches the band's shared channel before a session (ported from the package's channel hold). Google Health's
 * foreground polling is about 100 bytes a second; a sync is thousands. A buzz starts once the channel is quiet; if it
 * is still busy after [maxHoldMs] the buzz is skipped (never forced into a sync). Only timing and sizes are seen;
 * the payloads are encrypted.
 */
class ChannelHold(
    private val observeMs: Long = 700,
    private val quietWindowMs: Long = 1_200,
    private val busyBytes: Int = 400,
    private val maxHoldMs: Long = 10_000,
    private val quietStartMs: Long = 300,
) {
    enum class Decision { WAIT, START, SKIP }

    private val packets = ArrayDeque<Pair<Long, Int>>()
    private var startedAt = -1L
    var seen = 0
        private set

    fun begin(now: Long) { startedAt = now; packets.clear(); seen = 0 }

    fun record(now: Long, size: Int) {
        seen++
        packets.addLast(now to size)
        trim(now)
    }

    fun busy(now: Long): Boolean { trim(now); return packets.sumOf { it.second } >= busyBytes }

    fun decide(now: Long): Decision {
        check(startedAt >= 0) { "begin() first" }
        val t = now - startedAt
        val busy = busy(now)
        if (t >= maxHoldMs) return if (busy) Decision.SKIP else Decision.START
        if (seen == 0 && t >= minOf(quietStartMs, observeMs)) return Decision.START
        if (busy) return Decision.WAIT
        return if (t < observeMs) Decision.WAIT else Decision.START
    }

    private fun trim(now: Long) {
        while (packets.isNotEmpty() && now - packets.first().first > quietWindowMs) packets.removeFirst()
    }
}

/** L2 on the phone: the switch and its last words (kept in preferences), one try at a time. */
object BandBuzzer : BandBuzz {
    // made on first use: Nudges names this object at class load, and its own tests run without a main looper
    private val main by lazy { Handler(Looper.getMainLooper()) }
    // C-50 (c) (critic round 2): read and set from the IO thread (the still alert) and the main thread (Buzz my band now)
    @Volatile private var op: BuzzOp? = null
    @Volatile private var lastTryAt = -1L
    @Volatile private var lastEndAt = -1L
    /** Engine shows the state (set when it starts). */
    var onState: (BuzzUi) -> Unit = {}

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("buzz", Context.MODE_PRIVATE)

    fun state(ctx: Context): BuzzUi {
        val p = prefs(ctx)
        return BuzzUi(
            on = p.getBoolean("on", false), busy = op != null, last = p.getString("last", null),
            lastOk = if (p.contains("lastOk")) p.getBoolean("lastOk", false) else null, lastAt = p.getLong("lastAt", 0L),
            refusals = p.getInt("refusals", 0), offReason = p.getString("offReason", null),
            available = p.getBoolean("available", true), unavailable = p.getString("unavailable", null),
        )
    }

    private fun save(ctx: Context, s: BuzzUi) {
        prefs(ctx).edit().putBoolean("on", s.on).putString("last", s.last).putLong("lastAt", s.lastAt).putInt("refusals", s.refusals)
            .putString("offReason", s.offReason).putBoolean("available", s.available).putString("unavailable", s.unavailable)
            .apply { if (s.lastOk == null) remove("lastOk") else putBoolean("lastOk", s.lastOk) }.apply()
        onState(s)
    }

    fun switch(ctx: Context, on: Boolean) = save(ctx, BuzzRules.switched(state(ctx), on))

    /** The still alert (only when switched on). True = a try started. */
    override fun buzz(ctx: Context): Boolean = state(ctx).on && start(ctx.applicationContext, BuzzOp.Mode.TAP, alert = true)

    /** "Buzz my band now": a try even while switched off. */
    fun test(ctx: Context): Boolean = start(ctx.applicationContext, BuzzOp.Mode.TAP)

    /** At start: if a tap was cut off after the strength was saved, put the strength back. */
    fun restoreIfCut(ctx: Context) {
        val app = ctx.applicationContext
        if (prefs(app).contains("pending")) main.postDelayed({ start(app, BuzzOp.Mode.RESTORE) }, 5_000)
    }

    /** Engine: the phone's live link to the band dropped (counts against the buzz within 15 s of one). */
    fun linkDropped(ctx: Context) {
        if (lastEndAt < 0 && op == null) return
        val since = if (op != null) 0L else SystemClock.elapsedRealtime() - lastEndAt
        val s = state(ctx)
        val n = BuzzRules.linkDropped(s, since)
        if (n != s) save(ctx, n)
    }

    /** True while a try runs (the alarm's receiver waits for it, within its own time limit). */
    val busy: Boolean get() = op != null

    suspend fun awaitIdle(maxMs: Long) {
        val end = SystemClock.elapsedRealtime() + maxMs
        while (op != null && SystemClock.elapsedRealtime() < end) delay(250)
    }

    /**
     * One try at a time. C-50 (c) (critic round 2): synchronized: the check and the set of [op] ran unlocked, so a still
     * alert on the IO thread and a buzz from the screen could both start, two sessions on the band's one channel.
     */
    @Synchronized
    private fun start(app: Context, mode: BuzzOp.Mode, alert: Boolean = false): Boolean {
        if (op != null) return false
        val now = SystemClock.elapsedRealtime()
        if (alert && lastTryAt >= 0 && now - lastTryAt < 20_000) return false // one band buzz per alert, never a burst
        if (alert) lastTryAt = now
        val o = BuzzOp(app, mode, { prefs(app).getInt("pending", 0).takeIf { it == 2 || it == 3 } }, { v ->
            prefs(app).edit().apply { if (v == null) remove("pending") else putInt("pending", v) }.apply()
        }) { outcome ->
            op = null
            lastEndAt = SystemClock.elapsedRealtime()
            save(app, BuzzRules.after(state(app), outcome, System.currentTimeMillis()))
        }
        op = o
        onState(state(app).copy(busy = true))
        main.post { o.run() }
        return true
    }
}

/**
 * One try (ported from the package's FitbitAirPlugin: connect, subscribe, hold while busy, Golden Gate session,
 * the tap or the restore, the channel handed back, everything closed). All on the main thread; 45 s at most.
 */
@SuppressLint("MissingPermission")
class BuzzOp(
    private val ctx: Context,
    private val mode: Mode,
    private val pending: () -> Int?,
    private val setPending: (Int?) -> Unit,
    private val done: (BuzzOutcome) -> Unit,
) {
    enum class Mode { TAP, RESTORE }

    private val main = Handler(Looper.getMainLooper())
    private val disposables = CompositeDisposable()
    private val txQueue = ArrayDeque<ByteArray>()
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var sink: TxSink? = null
    private var source: RxSource? = null
    private var stack: Stack? = null
    private var coap: CoapEndpoint? = null
    private var writing = false
    private var hold: ChannelHold? = null
    private var session = false
    private var attempts = 0
    private var finished = false
    private var handingOff = false
    private var connected = false
    @Volatile private var muted = false

    private val deadline = Runnable { finish(BuzzOutcome.TIMEOUT) }

    fun run() {
        main.postDelayed(deadline, 45_000)
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            close(); done(BuzzOutcome.NO_PERMISSION); return
        }
        if (adapter == null || adapter.state != BluetoothAdapter.STATE_ON) { close(); done(BuzzOutcome.BLUETOOTH_OFF); return }
        val device = try { adapter.bondedDevices?.firstOrNull { it.name?.contains("Fitbit Air", ignoreCase = true) == true } } catch (_: SecurityException) { null }
        if (device == null) { close(); done(BuzzOutcome.NO_BAND); return }
        try {
            BuzzNative.load()
        } catch (_: Throwable) {
            close(); done(BuzzOutcome.NO_LIBRARY); return
        }
        gatt = try { device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE) } catch (_: Exception) { null }
        if (gatt == null) finish(BuzzOutcome.UNREACHABLE, handOff = false)
    }

    private fun onMain(g: BluetoothGatt, action: () -> Unit) { main.post { if (g === gatt && !finished) action() } }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = onMain(g) {
            when {
                status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED ->
                    if (handingOff) endHandoff() else finish(if (connected) BuzzOutcome.DROPPED else BuzzOutcome.UNREACHABLE, handOff = false)
                newState == BluetoothProfile.STATE_CONNECTED -> { connected = true; g.discoverServices() }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = onMain(g) {
            val rx = g.getService(BuzzRules.TRACKER_SERVICE)?.getCharacteristic(BuzzRules.TRACKER_RX)
            val cccd = rx?.getDescriptor(BuzzRules.CCCD)
            if (status != BluetoothGatt.GATT_SUCCESS || rx == null || cccd == null || !g.setCharacteristicNotification(rx, true)) {
                finish(BuzzOutcome.NO_SESSION, handOff = false); return@onMain
            }
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            else { @Suppress("DEPRECATION") run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) } }
            if (!ok) finish(BuzzOutcome.NO_SESSION, handOff = false)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = onMain(g) {
            if (d.uuid != BuzzRules.CCCD) return@onMain
            if (status != BluetoothGatt.GATT_SUCCESS) finish(BuzzOutcome.NO_SESSION, handOff = false) else holdWhileBusy(g)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = onMain(g) { rx(c, value) }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION") val v = c.value?.copyOf() ?: return
            onMain(g) { rx(c, v) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = onMain(g) {
            writing = false
            if (status != BluetoothGatt.GATT_SUCCESS) finish(BuzzOutcome.NO_REPLY) else writeNext()
        }
    }

    private fun rx(c: BluetoothGattCharacteristic, value: ByteArray) {
        if (c.uuid != BuzzRules.TRACKER_RX) return
        hold?.record(SystemClock.elapsedRealtime(), value.size)
        source?.receiveData(value)?.subscribe({}, { main.post { finish(BuzzOutcome.NO_REPLY) } })?.let { disposables.add(it) }
    }

    /** Google Health's sync comes first: wait while the channel is busy, at most 10 s, then skip. */
    private fun holdWhileBusy(g: BluetoothGatt) {
        val h = ChannelHold().also { it.begin(SystemClock.elapsedRealtime()) }
        hold = h
        val tick = object : Runnable {
            override fun run() {
                if (g !== gatt || finished) return
                when (h.decide(SystemClock.elapsedRealtime())) {
                    ChannelHold.Decision.WAIT -> main.postDelayed(this, 100)
                    ChannelHold.Decision.SKIP -> finish(BuzzOutcome.BUSY, handOff = false)
                    ChannelHold.Decision.START -> { hold = null; startSession(g) }
                }
            }
        }
        main.postDelayed(tick, 100)
    }

    private fun startSession(g: BluetoothGatt) {
        try {
            val service = g.getService(BuzzRules.TRACKER_SERVICE)
            tx = service?.getCharacteristic(BuzzRules.TRACKER_TX) ?: run { finish(BuzzOutcome.NO_SESSION, handOff = false); return }
            val s = TxSink().also { sink = it }
            val r = RxSource().also { source = it }
            disposables.add(s.dataObservable.subscribe({ data -> main.post { if (sink === s && !finished) { txQueue.addLast(data); writeNext() } } },
                { main.post { finish(BuzzOutcome.NO_REPLY) } }))
            val st = Stack(BluetoothAddressNodeKey(g.device.address), s.thisPointer, r.thisPointer, DtlsSocketNetifGattlink(), false)
            stack = st
            val c = CoapEndpoint().also { coap = it }
            c.attach(st)
            disposables.add(st.dtlsEventObservable.subscribe({ state ->
                main.post {
                    if (coap !== c || finished) return@post
                    if (state.state == TLS_STATE_ERROR && state.lastError == -1) {
                        // Google Health answered the same handshake; try once more soon (no command was sent yet)
                        main.removeCallbacks(handshakeRetry)
                        main.postDelayed(handshakeRetry, 1_500)
                    }
                    if (state.state == TLS_STATE_SESSION && !session) {
                        session = true
                        main.removeCallbacks(handshakeRetry)
                        command(c)
                    }
                }
            }, { main.post { finish(BuzzOutcome.NO_SESSION) } }))
            attempts++
            main.postDelayed(handshakeRetry, 6_000)
            st.start()
        } catch (_: UnsatisfiedLinkError) {
            finish(BuzzOutcome.NO_LIBRARY, handOff = false)
        } catch (_: Throwable) {
            finish(BuzzOutcome.NO_SESSION, handOff = false)
        }
    }

    private val handshakeRetry = Runnable {
        val g = gatt ?: return@Runnable
        if (session || finished) return@Runnable
        if (attempts >= 2) { finish(BuzzOutcome.NO_SESSION); return@Runnable }
        dispose()
        startSession(g)
    }

    private fun request(body: ByteArray, method: Method) = OutgoingRequestBuilder("/settings", method)
        .expectSuccess(false).forceNonBlockwise(true).apply { if (method == Method.POST) maxResendCount(0) }.body(body).build()

    /** The band's vibration strength, or an error ("answered" = it replied with something unexpected). */
    private fun readStrength(c: CoapEndpoint): Single<Int> = c.responseFor(request(BuzzRules.PROBE, Method.PUT)).timeout(3, TimeUnit.SECONDS)
        .flatMap { resp -> resp.body.asData().map { body -> BuzzRules.parseStrength(resp.responseCode.responseClass.toInt(), body) ?: throw Answered() } }

    /** A write: OK, an answer other than success, or no answer within 3 s. */
    private fun post(c: CoapEndpoint, body: ByteArray): Single<BuzzRules.Write> = c.responseFor(request(body, Method.POST)).timeout(3, TimeUnit.SECONDS)
        .map { resp -> if (resp.responseCode.responseClass.toInt() == 2) BuzzRules.Write.OK else BuzzRules.Write.REFUSED }
        .onErrorReturnItem(BuzzRules.Write.SILENT)

    private class Answered : IllegalStateException("answered")

    /** Reads the strength back; if it is not [original], writes [original] (up to 3 tries) and reads again. True = it had to write back. */
    private fun keep(c: CoapEndpoint, original: Int): Single<Boolean> = readStrength(c).flatMap { now ->
        if (now == original) Single.just(false)
        else post(c, BuzzRules.write(original)).flatMap { w -> if (w == BuzzRules.Write.OK) readStrength(c) else Single.error(Answered()) }
            .retry(2).map { back -> if (back == original) true else throw Answered() }
    }

    private fun command(c: CoapEndpoint) {
        val before = pending()
        when (mode) {
            Mode.TAP -> {
                var sent = false
                disposables.add(readStrength(c).flatMap { now ->
                    // the wearer's strength: one saved by a cut-off tap wins over what the band says now
                    val original = before ?: now
                    setPending(original) // saved before anything is written
                    sent = true
                    post(c, BuzzRules.tap(original)).flatMap { w -> keep(c, original).map { wroteBack -> BuzzRules.tapOutcome(w, wroteBack) } }
                }.subscribe({ o ->
                    main.post { setPending(null); finish(o) }
                }, { e ->
                    main.post {
                        // nothing written yet: nothing to restore. After the tap the saved strength stays for the next try or start.
                        if (!sent) setPending(before)
                        finish(if (e is Answered) BuzzOutcome.REFUSED else BuzzOutcome.NO_REPLY)
                    }
                }))
            }
            Mode.RESTORE -> {
                val want = before ?: run { finish(BuzzOutcome.RESTORED, handOff = true); return }
                disposables.add(keep(c, want).subscribe({
                    main.post { setPending(null); finish(BuzzOutcome.RESTORED) }
                }, { main.post { finish(BuzzOutcome.NO_REPLY) } }))
            }
        }
    }

    private fun writeNext() {
        val g = gatt ?: return
        val c = tx ?: return
        if (writing) return
        val packet = txQueue.pollFirst() ?: return
        writing = true
        val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, packet, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
        else @Suppress("DEPRECATION") run { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; c.value = packet; g.writeCharacteristic(c) }
        if (!ok) { writing = false; txQueue.addFirst(packet) }
    }

    private var outcome: BuzzOutcome? = null

    /** Ends the try: the channel goes back to Google Health first when our session touched it, then everything closes. */
    private fun finish(o: BuzzOutcome, handOff: Boolean = true) {
        if (finished || handingOff) return
        outcome = o
        if (handOff && stack != null && gatt != null && tx != null) { handOffChannel(); return }
        finished = true
        close()
        done(o)
    }

    /**
     * A short session whose key lookup answers nothing: the band's next handshake fails, it resets the channel for every
     * client, we go silent at that reset and Google Health completes its own handshake alone (10 s at most).
     */
    private fun handOffChannel() {
        val g = gatt ?: return
        handingOff = true
        main.removeCallbacks(deadline)
        main.postDelayed({ endHandoff() }, 10_000)
        try {
            dispose()
            val s = TxSink().also { sink = it }
            val r = RxSource().also { source = it }
            disposables.add(s.dataObservable.subscribe({ data ->
                if (muted) return@subscribe
                main.post { if (!muted && sink === s) { txQueue.addLast(data); writeNext() } }
            }, { main.post { endHandoff() } }))
            val kick = Stack(BluetoothAddressNodeKey(g.device.address), s.thisPointer, r.thisPointer, DtlsSocketNetifGattlink(), false, RefuseAll)
            stack = kick
            disposables.add(kick.stackEventObservable.subscribe({ e ->
                if (e is StackEvent.GattlinkSessionResent) { muted = true; main.post { endHandoff() } }
            }, { }))
            kick.start()
        } catch (_: Throwable) {
            endHandoff()
        }
    }

    private fun endHandoff() {
        if (finished) return
        muted = true
        finished = true
        close()
        done(outcome ?: BuzzOutcome.TIMEOUT)
    }

    private object RefuseAll : TlsKeyResolver() {
        override fun resolveKey(nodeKey: NodeKey<*>, keyId: ByteArray): ByteArray? = null
    }

    private fun dispose() {
        disposables.clear()
        try { coap?.close() } catch (_: Throwable) {}
        coap = null
        try { stack?.close() } catch (_: Throwable) {}
        stack = null
        try { source?.close() } catch (_: Throwable) {}
        source = null
        try { sink?.close() } catch (_: Throwable) {}
        sink = null
        txQueue.clear()
        writing = false
    }

    private fun close() {
        main.removeCallbacksAndMessages(null)
        dispose()
        tx = null
        val g = gatt
        gatt = null
        try { g?.disconnect() } catch (_: Exception) {}
        try { g?.close() } catch (_: Exception) {}
    }
}

/** Loads Golden Gate's core (libgg.so) and its JNI bridge (libxp.so) once. */
object BuzzNative {
    @Volatile private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return
        System.loadLibrary("gg")
        GoldenGate.init(loggingEnabled = false)
        loaded = true
    }
}
