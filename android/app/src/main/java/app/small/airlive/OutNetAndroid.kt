package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/*
 * Air Live 4.3, fork DEVICES: the Android side of OutNet.kt. [NetOut] is the 4.3 part (Outside.kt): it runs the TV page
 * server (H7), the second heart's Bluetooth client (H14), the broadcasts (H18), the repeater's Bluetooth server (H20),
 * the companion pairing (H22, with [BandPresence]) and the bulbs' local network commands (I6). Sockets and Bluetooth
 * calls run off the main thread or in Android's own callbacks; the state goes to the screens through Out.set.
 */

object NetOut : OutPart {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    private val io: ExecutorService by lazy { Executors.newSingleThreadExecutor() }
    private val hooks = HookDetector()
    private val planner = LightPlanner()
    private var mine: IntArray? = null
    private var theirs: IntArray? = null
    private var tv: TvServer? = null
    private var strap: HrStrap? = null
    private var rep: HrRepeater? = null
    private var rrSince = ArrayList<Int>()
    private var tick = 0L

    private fun net(f: (NetUi) -> NetUi) = Out.set { it.copy(net = f(it.net)) }

    override fun init(app: Context) {
        this.app = app
        // the page, the repeater and the lights end with the process: none starts again by itself
        for (k in NetKeys.SESSION) if (Out.on(k)) Out.setPref(k, null)
        net { it.copy(lights = it.lights.copy(bulbs = Bulb.list(Out.pref(NetKeys.LIGHTS_BULBS)))) }
        main.post { BandWake.check(app) }
    }

    override fun onBpm(now: Long, bpm: Int, rrMs: List<Int>) {
        rrSince.addAll(rrMs)
        if (rrSince.size > 40) rrSince = ArrayList(rrSince.takeLast(20))
        // H18 runs on every packet, so it works whenever the band is linked (also with the screen off and no tick)
        if (Out.on(NetKeys.HOOKS)) hook(now, bpm, Out.ui())
    }

    override fun onSecond(now: Long, s: UiState) {
        tick++
        val b = freshBpm(s)
        mine = line600(mine, b)
        if (Out.on(NetKeys.HOOKS)) hook(now, b.takeIf { it > 0 }, s)
        tv?.let { t ->
            t.snap = TvSnap.of(s, mine, now)
            val w = t.watching(now)
            if (w != Out.state.net.tv.watching) net { it.copy(tv = it.tv.copy(watching = w)) }
        }
        // a switch left on that could not start (no Wi-Fi yet, a permission just granted): try again now and then
        if (tick % 5 == 0L) {
            if (Out.on(NetKeys.TV) && tv == null) startTv()
            if (Out.on(NetKeys.REP) && rep == null) startRep()
        }
        rep?.let { r ->
            if (b > 0) r.notify(b, rrSince.toList(), s.contact)
            rrSince.clear()
        }
        twoSecond(now, s, b)
        if (Out.on(NetKeys.LIGHTS)) lightSecond(now, s, b)
    }

    override fun holds(s: UiState): String? = listOfNotNull(
        if (Out.on(NetKeys.TV)) (if (tv != null) "TV screen on" else "TV screen waiting for Wi-Fi") else null,
        if (Out.on(NetKeys.LIGHTS)) (if (mode() == LightMode.NIGHT) "Lights dim as you settle" else "Lights follow your zone") else null,
        if (Out.on(NetKeys.REP)) "Repeater on" else null,
        if (strap != null) "Two hearts" else null,
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ")

    override fun stopHolds() {
        if (Out.on(NetKeys.TV)) Out.setPref(NetKeys.TV, null)
        if (Out.on(NetKeys.REP)) Out.setPref(NetKeys.REP, null)
        if (Out.on(NetKeys.LIGHTS)) Out.setPref(NetKeys.LIGHTS, null)
        stopTv(); stopRep(); unlink()
    }

    override fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Switch -> when (c.key) {
                NetKeys.TV -> if (c.on) startTv() else stopTv()
                NetKeys.REP -> if (c.on) startRep() else stopRep()
                NetKeys.LIGHTS -> {
                    planner.reset()
                    net { it.copy(lights = it.lights.copy(why = if (c.on && it.lights.bulbs.isEmpty()) "Add a bulb first: Find bulbs, or type its address." else null)) }
                }
            }
            is OutCmd.Pref -> when (c.key) {
                NetKeys.REP_NAME -> if (rep != null) { stopRep(); startRep() }
                NetKeys.LIGHTS_MODE -> planner.reset()
            }
            is OutCmd.Net -> net(c.c)
            else -> {}
        }
    }

    private fun net(c: NetCmd) {
        val a = app ?: return
        when (c) {
            NetCmd.TvNewPin -> if (tv != null) { stopTv(); startTv() }
            NetCmd.TwoScan -> scanTwo(a)
            is NetCmd.TwoLink -> link(a, c.f)
            NetCmd.TwoUnlink -> unlink()
            NetCmd.LightsFind -> findBulbs()
            is NetCmd.LightsAdd -> setBulbs(Lights.merge(Out.state.net.lights.bulbs, listOf(c.b)))
            is NetCmd.LightsRemove -> setBulbs(Out.state.net.lights.bulbs.filter { it.ip != c.ip })
            NetCmd.LightsTest -> { planner.reset(); sendLights(Lights.zoneTarget(3), "test") }
            NetCmd.WakeUnpair -> BandWake.unpair(a)
            NetCmd.WakeCheck -> BandWake.check(a)
        }
    }

    // ---------------------------------------------------------------- H18

    private fun hook(now: Long, bpm: Int?, s: UiState) {
        val a = app ?: return
        val above = Out.state.int(NetKeys.HOOK_ABOVE, HookDetector.DEFAULT_ABOVE)
        val ev = hooks.feed(now, bpm, s.zones, s.recording, above)
        if (ev.isEmpty()) return
        for (e in ev) try {
            a.sendBroadcast(Intent(e.action).putExtra("bpm", e.bpm ?: -1).putExtra("zone", e.zone ?: -1).putExtra("at", e.at))
        } catch (_: Exception) {}
        val last = ev.last()
        net { it.copy(hooks = HookUi(it.hooks.sent + ev.size, HookDetector.short(last.action), last.at)) }
    }

    // ---------------------------------------------------------------- H7

    private fun startTv() {
        val a = app ?: return
        if (tv != null) return
        val t = TvServer(a)
        val why = t.start()
        if (why != null) {
            net { it.copy(tv = TvUi(on = true, why = why)) }
            return
        }
        t.snap = TvSnap.of(Out.ui(), mine, System.currentTimeMillis())
        tv = t
        net { it.copy(tv = TvUi(on = true, url = t.url, pin = t.pin)) }
        Out.recheck()
    }

    private fun stopTv() {
        tv?.stop()
        tv = null
        net { it.copy(tv = TvUi()) }
        Out.recheck()
    }

    // ---------------------------------------------------------------- H20

    private fun startRep() {
        val a = app ?: return
        if (rep != null) return
        val need = HrRepeater.missing(a)
        if (need.isNotEmpty()) {
            Engine.peek()?.hostAskPerms(need.toTypedArray())
            net { it.copy(rep = RepUi(on = true, why = "Allow Nearby devices so Air Live can show itself as a heart rate sensor.")) }
            return
        }
        val r = HrRepeater(a, Out.on(NetKeys.REP_NAME)) { u -> net { it.copy(rep = u) } }
        val why = r.start()
        if (why != null) { net { it.copy(rep = RepUi(on = true, why = why)) }; return }
        rep = r
        Out.recheck()
    }

    private fun stopRep() {
        rep?.stop()
        rep = null
        net { it.copy(rep = RepUi()) }
        Out.recheck()
    }

    // ---------------------------------------------------------------- H14

    private fun scanTwo(a: Context) {
        val need = HrStrap.missing(a)
        if (need.isNotEmpty()) {
            Engine.peek()?.hostAskPerms(need.toTypedArray())
            net { it.copy(two = it.two.copy(why = "Allow Nearby devices, then tap Find again.")) }
            return
        }
        HrStrap.scan(a, bandAddress(a)) { st, found, why -> net { it.copy(two = it.two.copy(state = if (strap != null) it.two.state else st, found = found, why = why)) } }
    }

    private fun link(a: Context, f: StrapFound) {
        unlink()
        Out.setPref(NetKeys.TWO_ADDR, f.address)
        theirs = null
        val s = HrStrap(a, f.address, f.name, { st, why -> net { it.copy(two = it.two.copy(state = st, why = why)) } }) { _ -> }
        strap = s
        net { it.copy(two = TwoUi(state = StrapState.CONNECTING, name = f.name, since = System.currentTimeMillis())) }
        s.connect()
        Out.recheck()
    }

    private fun unlink() {
        strap?.close()
        strap = null
        theirs = null
        net { it.copy(two = TwoUi(found = it.two.found)) }
        Out.recheck()
    }

    private fun twoSecond(now: Long, s: UiState, b: Int) {
        val st = strap ?: return
        val t = st.fresh(now)
        theirs = line600(theirs, t ?: 0)
        val cur = Out.state.net.two
        // Every 60-second window since linking passes through the 10-minute line, so the running lowest is "so far".
        val low = listOfNotNull(cur.low, Duel.lowestMinute(theirs)).minOrNull()
        val z2 = Duel.zones(Out.state.int(NetKeys.TWO_AGE, 0).takeIf { it > 0 }, low)
        net {
            it.copy(two = cur.copy(
                bpm = t, mine = mine, theirs = theirs, low = low,
                z2Mine = cur.z2Mine + if (b > 0 && (s.zones?.zoneOf(b) ?: 0) >= 2) 1 else 0,
                z2Theirs = cur.z2Theirs + if (t != null && (z2?.zoneOf(t) ?: 0) >= 2) 1 else 0,
            ))
        }
    }

    // ---------------------------------------------------------------- I6

    private fun mode(): LightMode = LightMode.entries.firstOrNull { it.name == Out.pref(NetKeys.LIGHTS_MODE) } ?: LightMode.ZONE

    private fun lightSecond(now: Long, s: UiState, b: Int) {
        if (Out.state.net.lights.bulbs.isEmpty()) return
        val rest = s.zones?.rest ?: s.history?.restingHr ?: s.restLatest?.first ?: s.restTyped
        val t = planner.next(now, mode(), b.takeIf { it > 0 }, s.zones, rest) ?: return
        sendLights(t, null)
    }

    private fun sendLights(t: LightTarget, tag: String?) {
        val bulbs = Out.state.net.lights.bulbs
        if (bulbs.isEmpty()) return
        io.execute {
            val failed = bulbs.filter { b -> !LightIo.send(b, t) }
            net {
                it.copy(lights = it.lights.copy(
                    last = (if (tag != null) "Test: " else "") + t.words(), lastAt = System.currentTimeMillis(),
                    why = if (failed.isEmpty()) null else "No answer from " + failed.joinToString { f -> f.name } + ". Is it on this Wi-Fi with local control on?",
                ))
            }
        }
    }

    private fun setBulbs(l: List<Bulb>) {
        Out.setPref(NetKeys.LIGHTS_BULBS, Bulb.line(l).ifEmpty { null })
        net { it.copy(lights = it.lights.copy(bulbs = l, why = null)) }
    }

    private fun findBulbs() {
        if (Out.state.net.lights.finding) return
        net { it.copy(lights = it.lights.copy(finding = true, found = null)) }
        Thread {
            val found = try { LightIo.discover() } catch (_: Exception) { emptyList() }
            main.post {
                val merged = Lights.merge(Out.state.net.lights.bulbs, found)
                setBulbs(merged)
                net { it.copy(lights = it.lights.copy(finding = false, found = found.size)) }
            }
        }.apply { isDaemon = true }.start()
    }

    /** The band's address Air Live links to (kept since 2.0): left out of the second-heart scan. */
    fun bandAddress(ctx: Context): String? = ctx.getSharedPreferences("airlive", Context.MODE_PRIVATE).getString("band", null)
    fun bandName(ctx: Context): String? = ctx.getSharedPreferences("airlive", Context.MODE_PRIVATE).getString("bandName", null)
}

// ================================================================ H7 the page server

/** A tiny HTTP server on the phone's Wi-Fi address only: the PIN form, the live page, its JSON and the Inter fonts. */
class TvServer(private val app: Context) {
    private val rnd = SecureRandom()
    val pin: String = TvHttp.pin(rnd)
    private val token = TvHttp.token(rnd)
    private val guard = TvGuard()
    private val watchers = TvWatchers()
    private var sock: ServerSocket? = null
    private var pool: ExecutorService? = null
    @Volatile var snap: TvSnap = TvSnap(null, null, null, null, null, null, 0, false)
    var url: String? = null
        private set
    private val fonts = HashMap<String, ByteArray>()

    /** Null = serving; else why not. */
    fun start(): String? {
        val ifs = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map { n ->
                Iface(n.name ?: "", n.isUp, n.isLoopback, n.inetAddresses.toList().filter { it.address.size == 4 }.map { it.address })
            }
        } catch (_: Exception) { emptyList() }
        val addr = TvAddr.pick(ifs) ?: return "Not on Wi-Fi. Connect the phone to your home Wi-Fi; the page starts by itself."
        val ia = InetAddress.getByAddress(addr)
        var s: ServerSocket? = null
        for (p in TvHttp.PORT..TvHttp.PORT + 5) {
            s = try { ServerSocket(p, 16, ia) } catch (_: Exception) { null }
            if (s != null) break
        }
        // C-25 (b): the build without network (no INTERNET) cannot open any port: say that, not "another app"
        val ss = s ?: return TvAddr.noPortWhy(app.checkSelfPermission(android.Manifest.permission.INTERNET) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        sock = ss
        url = "http://${TvAddr.text(addr)}:${ss.localPort}"
        val p = Executors.newFixedThreadPool(4)
        pool = p
        Thread {
            while (!ss.isClosed) {
                val c = try { ss.accept() } catch (_: Exception) { break }
                try { p.execute { serve(c) } } catch (_: Exception) { try { c.close() } catch (_: Exception) {} }
            }
        }.apply { isDaemon = true; name = "airlive-tv" }.start()
        return null
    }

    fun watching(now: Long) = watchers.count(now)

    fun stop() {
        try { sock?.close() } catch (_: Exception) {}
        sock = null
        pool?.shutdownNow()
        pool = null
    }

    private fun serve(c: Socket) {
        c.use { sk ->
            try {
                sk.soTimeout = 5_000
                val from = sk.inetAddress?.address
                val ip = sk.inetAddress?.hostAddress ?: "?"
                val out = sk.getOutputStream()
                if (from == null || !TvAddr.private(from)) { out.write(TvHttp.write(TvResp(403, "text/plain", "Only on this Wi-Fi".toByteArray()))); return }
                val inp = sk.getInputStream()
                val head = ByteArrayOutputStream()
                var last4 = 0
                while (head.size() < TvHttp.MAX_HEAD) {
                    val b = inp.read()
                    if (b < 0) break
                    head.write(b)
                    last4 = (last4 shl 8) or b
                    if (last4 == 0x0D0A0D0A) break
                }
                val req = TvHttp.parse(head.toString("UTF-8")) ?: return
                val body = if (req.length > 0) {
                    val buf = ByteArray(req.length); var n = 0
                    while (n < buf.size) { val r = inp.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    String(buf, 0, n, Charsets.UTF_8)
                } else ""
                val now = System.currentTimeMillis()
                val font = when (req.path) { "/inter.ttf" -> R.font.inter_regular; "/inter-semibold.ttf" -> R.font.inter_semibold; else -> null }
                val resp = if (font != null) {
                    TvResp(200, "font/ttf", font(req.path, font), listOf("Cache-Control: max-age=86400"))
                } else {
                    if (req.path == "/live.json") watchers.saw(ip, now)
                    TvHttp.route(req, body, pin, token, { snap }, guard, ip, now)
                }
                out.write(TvHttp.write(resp, req.method == "HEAD"))
                out.flush()
            } catch (_: Exception) {}
        }
    }

    /** Inter from res/font (a font file opens like a raw one). */
    @SuppressLint("ResourceType")
    @Synchronized
    private fun font(key: String, res: Int): ByteArray = fonts.getOrPut(key) {
        try { app.resources.openRawResource(res).use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
    }
}

// ================================================================ H14 the second heart

/** A heart rate sensor other than the band (a chest strap, an arm band, a watch sharing heart rate): scan, link, beats. */
@SuppressLint("MissingPermission") // every call checks [missing] first
class HrStrap(
    private val app: Context,
    private val address: String,
    private val name: String,
    private val onState: (StrapState, String?) -> Unit,
    private val onBpm: (Int) -> Unit,
) {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var gatt: BluetoothGatt? = null
    private var closed = false
    @Volatile private var lastBpm: Int? = null
    @Volatile private var lastAt = 0L

    /** The last bpm if it came in the last 5 seconds. */
    fun fresh(now: Long): Int? = lastBpm?.takeIf { now - lastAt < 5_000 }

    fun connect() {
        if (closed) return
        val bt = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (bt == null || !bt.isEnabled) { onState(StrapState.LOST, "Bluetooth is off."); retry(); return }
        val d = try { bt.getRemoteDevice(address) } catch (_: Exception) { null } ?: run { onState(StrapState.LOST, "That device is gone; find it again."); return }
        onState(StrapState.CONNECTING, null)
        try { gatt?.close() } catch (_: Exception) {}
        gatt = try { d.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE) } catch (_: SecurityException) { null }
        if (gatt == null) { onState(StrapState.LOST, "Allow Nearby devices to link the second heart."); }
    }

    private fun retry() { if (!closed) main.postDelayed({ connect() }, 5_000) }

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (closed) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) { try { g.discoverServices() } catch (_: SecurityException) {} }
                else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    try { g.close() } catch (_: Exception) {}
                    if (gatt === g) gatt = null
                    onState(StrapState.LOST, "$name went out of range or stopped sharing; trying again.")
                    retry()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val ch = g.getService(HeartRate.SERVICE)?.getCharacteristic(HeartRate.MEASUREMENT)
            main.post {
                if (closed) return@post
                if (ch == null) { onState(StrapState.LOST, "$name has no standard heart rate service."); return@post }
                try {
                    g.setCharacteristicNotification(ch, true)
                    val d = ch.getDescriptor(HeartRate.CCCD)
                    if (d != null) {
                        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        else @Suppress("DEPRECATION") run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
                    }
                    onState(StrapState.LINKED, null)
                } catch (_: SecurityException) { onState(StrapState.LOST, "Allow Nearby devices to link the second heart.") }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) = beat(ch, value)

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) beat(ch, ch.value ?: return)
        }
    }

    private fun beat(ch: BluetoothGattCharacteristic, v: ByteArray) {
        if (ch.uuid != HeartRate.MEASUREMENT) return
        val r = HeartRate.parse(v) ?: return
        if (r.bpm !in 25..250) return
        lastBpm = r.bpm
        lastAt = System.currentTimeMillis()
        main.post { onBpm(r.bpm) }
    }

    companion object {
        /** The runtime permissions the scan and the link still need (empty = none). */
        fun missing(ctx: Context): List<String> {
            val want = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            return want.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        }

        private var scanCb: ScanCallback? = null

        /** 10 seconds of looking for devices that share heart rate, the band left out; [out] gets each change. */
        fun scan(ctx: Context, band: String?, out: (StrapState, List<StrapFound>, String?) -> Unit) {
            val main = Handler(Looper.getMainLooper())
            val bt = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (bt == null || !bt.isEnabled) { out(StrapState.OFF, emptyList(), "Bluetooth is off. Turn it on, then tap Find again."); return }
            val sc = bt.bluetoothLeScanner ?: run { out(StrapState.OFF, emptyList(), "Bluetooth is off. Turn it on, then tap Find again."); return }
            val found = LinkedHashMap<String, StrapFound>()
            scanCb?.let { try { sc.stopScan(it) } catch (_: Exception) {} }
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, r: ScanResult) {
                    val a = r.device?.address ?: return
                    if (a.equals(band, ignoreCase = true)) return
                    val n = try { r.scanRecord?.deviceName ?: r.device.name } catch (_: SecurityException) { null } ?: "Heart rate sensor"
                    found[a] = StrapFound(a, n, r.rssi)
                    main.post { out(StrapState.SCANNING, found.values.sortedByDescending { it.rssi }, null) }
                }

                override fun onScanFailed(errorCode: Int) { main.post { out(StrapState.OFF, emptyList(), "The phone could not look for devices (code $errorCode). Try again.") } }
            }
            scanCb = cb
            Pwr.on(ctx, PwrPart.SCAN_REPEATER)
            try {
                sc.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(HeartRate.SERVICE)).build()),
                    ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            } catch (_: SecurityException) { Pwr.off(ctx, PwrPart.SCAN_REPEATER); out(StrapState.OFF, emptyList(), "Allow Nearby devices, then tap Find again."); return }
            out(StrapState.SCANNING, emptyList(), null)
            main.postDelayed({
                Pwr.off(ctx, PwrPart.SCAN_REPEATER)
                try { sc.stopScan(cb) } catch (_: Exception) {}
                if (scanCb === cb) scanCb = null
                out(StrapState.OFF, found.values.sortedByDescending { it.rssi }, if (found.isEmpty()) "Nothing found. Put the other device in its heart rate sharing mode and try again." else null)
            }, 10_000)
        }
    }
}

// ================================================================ H20 the repeater

/** The phone as a standard Bluetooth heart rate sensor: a GATT server with the Heart Rate service, advertised. */
@SuppressLint("MissingPermission") // [missing] is checked before start
class HrRepeater(private val app: Context, private val showName: Boolean, private val onUi: (RepUi) -> Unit) {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var server: BluetoothGattServer? = null
    private var meas: BluetoothGattCharacteristic? = null
    private val clients = LinkedHashMap<String, BluetoothDevice>()
    private val subs = LinkedHashSet<String>()
    private var advertising = false
    private var why: String? = null

    private fun ui() = main.post {
        onUi(RepUi(true, advertising, clients.values.map { d -> (try { d.name } catch (_: SecurityException) { null }) ?: "A device" }, subs.size, why))
    }

    /** Null = started (advertising follows); else why not. */
    fun start(): String? {
        val bm = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return "This phone has no Bluetooth."
        val bt = bm.adapter ?: return "This phone has no Bluetooth."
        if (!bt.isEnabled) return "Bluetooth is off. Turn it on and switch the repeater on again."
        bt.bluetoothLeAdvertiser ?: return "This phone cannot act as a Bluetooth sensor (no peripheral mode), so the repeater cannot run here."
        val s = try { bm.openGattServer(app, cb) } catch (_: SecurityException) { null } ?: return "The phone refused to open a Bluetooth server."
        server = s
        val svc = BluetoothGattService(HeartRate.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val m = BluetoothGattCharacteristic(HeartRate.MEASUREMENT, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        m.addDescriptor(BluetoothGattDescriptor(HeartRate.CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        svc.addCharacteristic(m)
        svc.addCharacteristic(BluetoothGattCharacteristic(LOCATION, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        meas = m
        if (!s.addService(svc)) { stop(); return "The phone refused the heart rate service." }
        return null
    }

    private fun advertise() {
        val adv = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.bluetoothLeAdvertiser ?: return
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).setTimeout(0).build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(HeartRate.SERVICE)).setIncludeDeviceName(false).setIncludeTxPowerLevel(false).build()
        val scan = AdvertiseData.Builder().setIncludeDeviceName(showName).build()
        try { adv.startAdvertising(settings, data, scan, advCb) } catch (_: SecurityException) { why = "Allow Nearby devices so Air Live can show itself as a sensor."; ui() }
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) { advertising = true; why = null; ui() }
        override fun onStartFailure(errorCode: Int) {
            advertising = false
            why = when (errorCode) {
                ADVERTISE_FAILED_DATA_TOO_LARGE -> "This phone's Bluetooth name is too long to show; switch the name off."
                ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "Too many apps show themselves over Bluetooth now; try again later."
                ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "This phone cannot act as a Bluetooth sensor (no peripheral mode)."
                ADVERTISE_FAILED_ALREADY_STARTED -> null
                else -> "The phone stopped the repeater (Bluetooth error $errorCode). Switch it off and on."
            }
            ui()
        }
    }

    private val cb = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) { main.post { if (status == BluetoothGatt.GATT_SUCCESS) advertise() else { why = "The phone refused the heart rate service."; ui() } } }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) clients[device.address] = device
                else { clients.remove(device.address); subs.remove(device.address) }
                ui()
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            val v = if (characteristic.uuid == LOCATION) byteArrayOf(HrPacket.WRIST) else ByteArray(0)
            try { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, if (offset < v.size) v.copyOfRange(offset, v.size) else ByteArray(0)) } catch (_: SecurityException) {}
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            val v = if (device.address in subs) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            try { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, v) } catch (_: SecurityException) {}
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean,
            responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val on = value != null && value.isNotEmpty() && (value[0].toInt() and 0x01) != 0
            main.post { if (descriptor.uuid == HeartRate.CCCD) { if (on) subs += device.address else subs.remove(device.address) }; ui() }
            if (responseNeeded) try { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) } catch (_: SecurityException) {}
        }
    }

    /** Once a second while the band has a fresh reading: the packet to every device that subscribed. */
    fun notify(bpm: Int, rr: List<Int>, contact: Boolean?) {
        val s = server ?: return
        val m = meas ?: return
        if (subs.isEmpty()) return
        val v = HrPacket.encode(bpm, rr, contact)
        for (a in subs.toList()) {
            val d = clients[a] ?: continue
            try {
                if (Build.VERSION.SDK_INT >= 33) s.notifyCharacteristicChanged(d, m, false, v)
                else @Suppress("DEPRECATION") run { m.value = v; s.notifyCharacteristicChanged(d, m, false) }
            } catch (_: SecurityException) {}
        }
    }

    fun stop() {
        try { (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advCb) } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        server = null
        advertising = false
        clients.clear(); subs.clear()
    }

    companion object {
        val LOCATION = Gatt.uuid(0x2A38)

        fun missing(ctx: Context): List<String> =
            if (Build.VERSION.SDK_INT < 31) emptyList()
            else listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
                .filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
    }
}

// ================================================================ I6 the bulbs on the local network

object LightIo {
    /** One target to one bulb; false = it could not be sent (no route, refused, timed out). */
    fun send(b: Bulb, t: LightTarget): Boolean = try {
        when (b.kind) {
            BulbKind.WIZ -> udp(b.ip, b.kind.port, listOf(Lights.wiz(t)))
            BulbKind.GOVEE -> udp(b.ip, b.kind.port, Lights.govee(t))
            BulbKind.YEELIGHT -> Socket().use { s ->
                s.connect(InetSocketAddress(b.ip, b.kind.port), 1_500)
                s.soTimeout = 1_500
                s.getOutputStream().apply { write(Lights.yeelight(t).toByteArray()); flush() }
                true
            }
        }
    } catch (_: Exception) { false }

    private fun udp(ip: String, port: Int, msgs: List<String>): Boolean {
        DatagramSocket().use { s ->
            val to = InetAddress.getByName(ip)
            for (m in msgs) { val b = m.toByteArray(); s.send(DatagramPacket(b, b.size, to, port)) }
        }
        return true
    }

    /** Ask the Wi-Fi for WiZ, Yeelight and Govee bulbs for 3 seconds; each answers straight to the asking socket. */
    fun discover(): List<Bulb> {
        val out = java.util.Collections.synchronizedList(ArrayList<Bulb>())
        val ts = listOf(
            Thread { listen(DatagramSocket().apply { broadcast = true }, "255.255.255.255", BulbKind.WIZ.port, Lights.WIZ_PROBE) { txt, ip -> Lights.parseWiz(txt, ip) }.let(out::addAll) },
            Thread { listen(DatagramSocket(), Lights.MULTICAST, Lights.YEE_PORT, Lights.YEE_SEARCH) { txt, _ -> Lights.parseYee(txt) }.let(out::addAll) },
            Thread {
                val s = try { DatagramSocket(Lights.GOVEE_REPLY_PORT) } catch (_: Exception) { null }
                if (s != null) listen(s, Lights.MULTICAST, Lights.GOVEE_SCAN_PORT, Lights.GOVEE_SCAN) { txt, _ -> Lights.parseGovee(txt) }.let(out::addAll)
            },
        )
        ts.forEach { it.isDaemon = true; it.start() }
        ts.forEach { it.join(4_000) }
        return Lights.merge(emptyList(), out.toList())
    }

    private fun listen(s: DatagramSocket, host: String, port: Int, msg: String, parse: (String, String) -> Bulb?): List<Bulb> {
        val found = ArrayList<Bulb>()
        s.use { sock ->
            try {
                val b = msg.toByteArray()
                sock.send(DatagramPacket(b, b.size, InetAddress.getByName(host), port))
                sock.soTimeout = 300
                val end = System.currentTimeMillis() + 3_000
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { sock.receive(p) } catch (_: java.net.SocketTimeoutException) { continue }
                    val ip = p.address?.hostAddress ?: continue
                    parse(String(p.data, 0, p.length, Charsets.UTF_8), ip)?.let { found += it }
                }
            } catch (_: Exception) {}
        }
        return found
    }
}

// ================================================================ H22 band wake (companion device)

object BandWake {
    fun supported(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 31 && ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    private fun cdm(ctx: Context): CompanionDeviceManager? = ctx.getSystemService(CompanionDeviceManager::class.java)

    /** The addresses Air Live is associated with (one: the band). */
    private fun addresses(ctx: Context): List<String> {
        val m = cdm(ctx) ?: return emptyList()
        return try {
            if (Build.VERSION.SDK_INT >= 33) m.myAssociations.mapNotNull { it.deviceMacAddress?.toString()?.uppercase() }
            else @Suppress("DEPRECATION") m.associations.map { it.uppercase() }
        } catch (_: Exception) { emptyList() }
    }

    /** Read the pairing and make sure Android watches for the band. */
    fun check(ctx: Context) {
        if (!supported(ctx)) {
            Out.set { it.copy(net = it.net.copy(wake = it.net.wake.copy(paired = null, why = "Needs Android 12 or newer with companion pairing: older Android cannot wake an app when a device comes into range."))) }
            return
        }
        val a = addresses(ctx).firstOrNull()
        if (a != null && Build.VERSION.SDK_INT >= 31) observe(ctx, a)
        val name = NetOut.bandName(ctx) ?: "Your band"
        val p = ctx.getSharedPreferences("outside", Context.MODE_PRIVATE)
        Out.set {
            it.copy(net = it.net.copy(wake = BandWakeUi(
                paired = if (a != null) name else null,
                appearedAt = p.getLong("h22.seen", 0L).takeIf { t -> t > 0 },
                goneAt = p.getLong("h22.gone", 0L).takeIf { t -> t > 0 },
            )))
        }
    }

    @RequiresApi(31)
    @Suppress("DEPRECATION")
    private fun observe(ctx: Context, address: String) {
        try { cdm(ctx)?.startObservingDevicePresence(address) } catch (_: Exception) {}
    }

    /** Android's own pairing sheet for the band (needs a screen); the pairing then shows on [check]. */
    fun pair(act: Activity) {
        if (!supported(act)) { check(act); return }
        val m = cdm(act) ?: return
        val band = NetOut.bandAddress(act)
        val scan = ScanFilter.Builder().apply {
            if (band != null && BluetoothAdapter.checkBluetoothAddress(band)) setDeviceAddress(band) else setServiceUuid(ParcelUuid(HeartRate.SERVICE))
        }.build()
        val req = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothLeDeviceFilter.Builder().setScanFilter(scan).build())
            .setSingleDevice(band != null)
            .build()
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("Android 12")
            override fun onDeviceFound(intentSender: IntentSender) = launch(act, intentSender)
            override fun onAssociationPending(intentSender: IntentSender) = launch(act, intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) { act.runOnUiThread { check(act) } }
            override fun onFailure(error: CharSequence?) {
                act.runOnUiThread { Out.set { it.copy(net = it.net.copy(wake = it.net.wake.copy(why = "Pairing did not finish" + (error?.let { e -> ": $e" } ?: ".") + " Keep the band near the phone and try again."))) } }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) m.associate(req, act.mainExecutor, cb)
            else @Suppress("DEPRECATION") m.associate(req, cb, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            Out.set { it.copy(net = it.net.copy(wake = it.net.wake.copy(why = "Android refused the pairing (${e.javaClass.simpleName})."))) }
        }
    }

    private fun launch(act: Activity, s: IntentSender) {
        try { act.startIntentSender(s, null, 0, 0, 0) } catch (_: Exception) {}
    }

    fun unpair(ctx: Context) {
        val m = cdm(ctx) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                m.myAssociations.forEach { info ->
                    info.deviceMacAddress?.toString()?.let { a -> @Suppress("DEPRECATION") try { m.stopObservingDevicePresence(a) } catch (_: Exception) {} }
                    m.disassociate(info.id)
                }
            } else @Suppress("DEPRECATION") m.associations.forEach { a ->
                if (Build.VERSION.SDK_INT >= 31) try { m.stopObservingDevicePresence(a) } catch (_: Exception) {}
                m.disassociate(a)
            }
        } catch (_: Exception) {}
        check(ctx)
    }

    /** The band came into range: link it, and record if that switch is on. */
    fun appeared(ctx: Context) {
        Out.ensure(ctx)
        val now = System.currentTimeMillis()
        ctx.getSharedPreferences("outside", Context.MODE_PRIVATE).edit().putLong("h22.seen", now).apply()
        val e = Engine.get(ctx)
        e.linkNow(true)
        if (Out.on(NetKeys.WAKE_REC) && !e.ui.recording) e.toggleRecord()
        Out.set { it.copy(net = it.net.copy(wake = it.net.wake.copy(appearedAt = now))) }
    }

    fun gone(ctx: Context) {
        val now = System.currentTimeMillis()
        ctx.getSharedPreferences("outside", Context.MODE_PRIVATE).edit().putLong("h22.gone", now).apply()
        Out.set { it.copy(net = it.net.copy(wake = it.net.wake.copy(goneAt = now))) }
    }
}

/** H22: Android binds this when the paired band comes into range or leaves (Android 12+). */
@RequiresApi(31)
class BandPresence : CompanionDeviceService() {
    @Deprecated("Android 12")
    override fun onDeviceAppeared(address: String) { if (Build.VERSION.SDK_INT < 33) BandWake.appeared(this) }

    @Deprecated("Android 12")
    override fun onDeviceDisappeared(address: String) { if (Build.VERSION.SDK_INT < 33) BandWake.gone(this) }

    @RequiresApi(33)
    @Deprecated("Android 13 to 15")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) { BandWake.appeared(this) }

    @RequiresApi(33)
    @Deprecated("Android 13 to 15")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) { BandWake.gone(this) }

    /** Android 16: one call for every presence change (appearing twice is harmless: the link and the recording check first). */
    @RequiresApi(36)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED, DevicePresenceEvent.EVENT_BT_CONNECTED -> BandWake.appeared(this)
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED, DevicePresenceEvent.EVENT_BT_DISCONNECTED -> BandWake.gone(this)
        }
    }
}
