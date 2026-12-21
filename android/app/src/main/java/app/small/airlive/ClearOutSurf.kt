package app.small.airlive

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FlipToFront
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* Air Live 4.3, fork SURFACES: the in-app rows and screens of H2, H3, H5, H6, H8, H17, and the floating heart's view. */

/** Settings > Outside the app: the surfaces' section. */
@Composable
fun SurfSection(s: UiState) {
    val ctx = LocalContext.current
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.surf
    val clock = s.out.pref("h3.style") == "clock"
    Section("On your screens") {
        RowGroup {
            ListRow(
                "Heart rate widget",
                if (u.heartWidgets > 0) "On your home screen · live heart rate, zone and resting" else "Live heart rate, zone and resting on your home screen",
                Icons.Rounded.Favorite, value = if (u.heartWidgets > 0) "Added" else null,
                trailing = if (u.heartWidgets == 0 && u.pinOk) { { TextButton("Add") { SurfAndroid.pinWidget(ctx, true) } } } else null,
            )
            Divider(56.dp)
            ListRow(
                "Today widget",
                "Steps, zone 2+ minutes and sleep as rings, last night and readiness",
                Icons.Rounded.Widgets, value = if (u.todayWidgets > 0) "Added" else null,
                trailing = if (u.todayWidgets == 0 && u.pinOk) { { TextButton("Add") { SurfAndroid.pinWidget(ctx, false) } } } else null,
            )
            Divider(56.dp)
            ListRow(
                "Live wallpaper",
                if (clock) "Day clock: 24 hours, each hour in its heart zone, last night's sleep" else "Pulse: a ring that beats with your heart",
                Icons.Rounded.Image, value = if (u.wallpaperOn) "On" else null, chevron = !u.wallpaperOn,
            ) { if (!u.wallpaperOn) SurfAndroid.setWallpaper(ctx) }
            Divider(56.dp)
            ListRow("Bedside screen saver", "A dim red clock, your heart rate and the night so far while the phone charges", Icons.Rounded.Bedtime, chevron = true) { SurfAndroid.dreamSettings(ctx) }
            Divider(56.dp)
            // 5.2 B9 H6: over other apps, Android's "Display over other apps" asked on its own button; it opens once allowed
            val ask = overlayAsker(ctx)
            ListRow(
                "Floating heart rate",
                when {
                    u.overlay -> "Floating now · close it with its ×"
                    u.overlayOk -> "A small window over other apps while you trade, play or watch"
                    else -> "Over other apps while you trade, play or watch · asks to display over other apps"
                },
                Icons.Rounded.FlipToFront,
                trailing = {
                    when {
                        u.overlay -> TextButton("Close") { FloatOverlay.hide(ctx) }
                        u.overlayOk -> TextButton("Show") { FloatOverlay.show(ctx) }
                        else -> TextButton("Allow") { ask?.invoke() ?: SurfAndroid.appSettings(ctx) }
                    }
                },
            )
            Divider(56.dp)
            ListRow(
                "Picture-in-picture heart rate",
                when {
                    !u.pipOk -> "This phone has no picture-in-picture, so it cannot float"
                    !u.pipAllowed -> "Picture-in-picture is off for Air Live: turn it on in the app's settings"
                    u.floating -> "Floating now · close it with its ×"
                    else -> "No permission needed: Android's own small window, one at a time (a video's takes its place)"
                },
                Icons.Rounded.PictureInPictureAlt, chevron = u.pipOk,
            ) { if (u.pipOk && !u.pipAllowed) SurfAndroid.appSettings(ctx) else if (u.pipOk) SurfAndroid.openFloat(ctx) }
            Divider(56.dp)
            ListRow(
                "Quick settings tile",
                if (u.tileAsk) "Link the band or start a recording from the pull-down panel" else "Pull down the panel twice, tap edit and drag Air Live in",
                Icons.Rounded.ViewModule,
                trailing = if (u.tileAsk) { { TextButton("Add") { SurfAndroid.addTile(ctx) } } } else null,
            )
            Divider(56.dp)
            ListRow("Shortcuts on the icon", "Press and hold the Air Live icon: Record, Session, Breathe, Marker", Icons.Rounded.TouchApp)
            Divider(56.dp)
            ListRow("See how they look", "Each one with your numbers now", Icons.Rounded.Visibility, chevron = true) { nav.open("out:surf/look") }
        }
        Spacer(Modifier.height(16.dp))
        T("Wallpaper style", AirType.label, color = air.text2)
        ChoiceChips(listOf("Pulse", "Day clock"), if (clock) 1 else 0) { a.out(OutCmd.Pref("h3.style", if (it == 1) "clock" else null)) }
        Spacer(Modifier.height(8.dp))
        Note(
            "Live heart rate needs your band linked to this phone. The floating heart and the screen saver keep the link while " +
                "they show. Widgets, the tile and the wallpaper are live while Air Live has the link (open, recording or another live piece " +
                "here); otherwise they show the last reading with its time, never as now.",
        )
    }
}

/** "out:surf/<name>": "look" shows every surface drawn with the numbers now. */
@Composable
fun SurfScreen(name: String, s: UiState) {
    if (name != "look") { DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }; return }
    val now = LocalClock.current.millis()
    val zone = LocalClock.current.zone
    val snap = remember(s, now) { LiveSnap.shown(s, now, zone) } // 5.2 W5: demo mode's sample here too, marked Sample
    val dark = LocalDark.current
    val ctx = LocalContext.current
    val num = remember { OutDraw.inter(ctx, true) }
    val body = remember { OutDraw.inter(ctx) }
    val info = InfoText(
        what = "Each surface outside the app, drawn with your numbers now.",
        how = "Heart rate: the band's live reading, shown as now only while it is under 10 seconds old. Zone 2+ minutes: minutes at zone 2 or higher in today's minute-by-minute heart rate; that ring fills at 30 minutes. Steps against 10,000; sleep against your need.",
        from = "Heart rate, steps and sleep: your band. Zones, readiness and the rings: worked out on this phone.",
        good = "With the app closed, the Today widget reads today's band steps again every 30 minutes if Health Connect allows reading in the background; last night and readiness wait for the app.",
    )
    DetailScreen("How they look", info) {
        Section("Heart rate widget") { HeartWidgetLook(snap, now, dark) }
        Section("Today widget") { TodayWidgetLook(snap, now, dark) }
        Section("Live wallpaper") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(false, true).forEach { clock ->
                    Column(Modifier.weight(1f)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(9f / 17f).clip(Radius.md).border(1.dp, air.outline, Radius.md).semantics {
                            contentDescription = if (clock) "Day clock wallpaper" else "Pulse wallpaper"
                        }) {
                            Canvas(Modifier.fillMaxSize()) {
                                drawIntoCanvas { c ->
                                    if (clock) OutDraw.dayClock(c.nativeCanvas, size.width, size.height, snap, now, zone, dark, num, body)
                                    else OutDraw.pulse(c.nativeCanvas, size.width, size.height, 0.7f, SurfText.heart(snap, now, zone), dark, num, body)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        T(if (clock) "Day clock" else "Pulse", AirType.label, color = air.text2)
                    }
                }
            }
        }
        Section("Bedside screen saver") {
            val (heart, line) = SurfText.bedside(snap.bpmNow(now), snap.linked, now - 3 * 3_600_000L - 25 * 60_000L, now, null, zone, sample = snap.sample)
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(Radius.md).semantics { contentDescription = "Bedside screen saver: $heart, $line" }) {
                Canvas(Modifier.fillMaxSize()) {
                    drawIntoCanvas { c -> OutDraw.bedside(c.nativeCanvas, size.width, size.height, SurfText.clock(now, zone), heart, line, 0 to 0, num, body) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Dim deep red on black, so it keeps your eyes used to the dark; it moves a few pixels each minute so nothing burns in.")
        }
        Section("Quick settings tile") {
            Row(
                Modifier.heightIn(min = 64.dp).clip(Radius.full).background(if (snap.linked) air.accentC else air.surface2).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Favorite, null, Modifier.size(24.dp), tint = if (snap.linked) air.onAccentC else air.text2)
                Spacer(Modifier.width(12.dp))
                Column {
                    T("Air Live", AirType.bodyStrong, color = if (snap.linked) air.onAccentC else air.text)
                    T(SurfText.tile(snap, now), AirType.secondary, color = if (snap.linked) air.onAccentC else air.text2)
                }
            }
        }
        Section("Floating heart rate") {
            val demo = Demo.on(s.out)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(FloatPlace.SIZE_DP.dp)) { FloatOverlayCard(s, sample = demo, onOpen = {}, onClose = {}) }
                    Spacer(Modifier.height(8.dp))
                    T("Over other apps", AirType.label, color = air.text2)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(FloatPlace.SIZE_DP.dp).clip(Radius.md).border(1.dp, air.outline, Radius.md)) { FloatGauge(s, pip = true, sample = demo) {} }
                    Spacer(Modifier.height(8.dp))
                    T("Picture-in-picture", AirType.label, color = air.text2)
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Over other apps: drag it anywhere, tap it for Live heart, × to close.")
            Spacer(Modifier.height(4.dp))
            Note("A picture-in-picture window: drag it anywhere, pinch to resize, × to close.")
        }
    }
}

@Composable
private fun WidgetFrame(desc: String, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(Radius.md).background(air.surface).padding(12.dp).semantics(mergeDescendants = true) { contentDescription = desc }) { content() }
}

/** The heart widget as it sits on the home screen (the same words and gauge as the launcher's copy). */
@Composable
private fun HeartWidgetLook(snap: LiveSnap, now: Long, dark: Boolean) {
    val h = SurfText.heart(snap, now)
    WidgetFrame(h.desc) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(48.dp)) { drawIntoCanvas { OutDraw.drawGauge(it.nativeCanvas, size.minDimension, h.zone, dark) } }
            Spacer(Modifier.width(12.dp))
            Column {
                Row(verticalAlignment = Alignment.Bottom) {
                    T(h.big, AirType.numL)
                    if (h.big != "–") { Spacer(Modifier.width(4.dp)); T("bpm", AirType.secondary, Modifier.padding(bottom = 6.dp), air.text2) }
                }
                T(h.line, AirType.secondary, color = air.text2, maxLines = 2)
            }
        }
    }
}

/** The Today widget: rings and their lines, readiness, the age line when the numbers are not from now. */
@Composable
private fun TodayWidgetLook(snap: LiveSnap, now: Long, dark: Boolean) {
    val t = SurfText.today(snap, now)
    val rings = SurfText.rings(snap, now)
    val cols = OutDraw.air(dark).let { listOf(it.accent, it.z[1], it.core) }
    WidgetFrame(t.desc) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(88.dp)) { drawIntoCanvas { OutDraw.drawRings(it.nativeCanvas, size.minDimension, rings, dark) } }
            Spacer(Modifier.width(12.dp))
            Column {
                t.lines.forEachIndexed { i, line ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (i < 3) { Box(Modifier.size(8.dp).background(cols[i], CircleShape)); Spacer(Modifier.width(8.dp)) }
                        T(line, AirType.secondary, maxLines = 1)
                    }
                }
                t.age?.let { T(it, AirType.secondary, color = air.text2) }
            }
        }
    }
}

/**
 * H6: the floating heart's view (picture-in-picture or full): the live bpm, its zone, the last minute of beats. Sizes
 * follow the window, so a small floating window still reads at a glance.
 */
@Composable
fun FloatGauge(s: UiState, pip: Boolean, sample: Boolean = false, onClose: () -> Unit) {
    val fresh = if (s.connected && s.bpm != null && s.hrStaleS < 5) s.bpm else null
    val zone = fresh?.let { b -> s.zones?.zoneOf(b) }
    val words = when {
        // 5.2 B9 W5: demo mode's made-up beats say so
        sample && fresh == null -> SurfText.SAMPLE_MAKING
        sample -> SurfText.SAMPLE + " · " + (SurfText.zoneWords(zone) ?: "no zones")
        fresh != null -> SurfText.zoneWords(zone) ?: "Set your age for zones"
        s.connected -> "Waiting for a beat"
        else -> "Band not linked"
    }
    val line = s.hrHistory.takeLast(60)
    val col = when {
        fresh == null -> air.outline
        zone == null || zone <= 0 -> air.series
        else -> air.z[zone - 1]
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(air.bg).semantics(mergeDescendants = true) {
        contentDescription = (fresh?.let { "Heart rate $it beats a minute, " } ?: "No live heart rate, ") + words
    }) {
        val w = maxWidth.value
        val lineH = (maxHeight.value * 0.18f).coerceIn(20f, 96f)
        // the 140 dp window over other apps (5.2 B9 H6): a smaller number so "128 bpm" stays on one line, the words on two
        val small = pip && w < 170f
        val big = (w * if (small) 0.29f else if (pip) 0.34f else 0.26f).coerceIn(36f, 120f)
        Column(Modifier.fillMaxSize().padding(if (pip) 8.dp else 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.Bottom) {
                T(fresh?.toString() ?: "–", AirType.hero.copy(fontSize = big.sp, lineHeight = (big * 1.08f).sp))
                if (fresh != null) T("bpm", AirType.label, Modifier.padding(start = 4.dp, bottom = (big * 0.16f).dp), air.text2)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (zone != null && zone > 0) { Box(Modifier.size(10.dp).background(air.z[zone - 1], CircleShape)); Spacer(Modifier.width(6.dp)) }
                T(words, AirType.label, color = air.text2, maxLines = if (small) 2 else 1, align = TextAlign.Center)
            }
            Spacer(Modifier.height(if (pip) 6.dp else 16.dp))
            // the last minute of beats only while the reading is live (an old line is never shown as now)
            if (fresh != null && line.size >= 2) {
                Canvas(Modifier.fillMaxWidth().height(lineH.dp)) {
                    val lo = (line.min() - 3).toFloat()
                    val hi = (line.max() + 3).toFloat()
                    val p = Path()
                    line.forEachIndexed { i, v ->
                        val x = size.width * i / (line.size - 1)
                        val y = size.height * (1 - (v - lo) / (hi - lo))
                        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                    }
                    drawPath(p, col, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawCircle(col, 3.dp.toPx(), Offset(size.width, size.height * (1 - (line.last() - lo) / (hi - lo))))
                }
            }
            if (!pip) {
                Spacer(Modifier.height(24.dp))
                Note("It floats over other apps: go home or open any app and it stays in a small window you can drag anywhere.")
                Spacer(Modifier.height(8.dp))
                TextButton("Close", onClick = onClose)
            }
        }
    }
}

/**
 * 5.2 B9 H6: the floating heart over other apps (FloatOverlay): the same gauge as the picture-in-picture one in a small
 * card; a tap on it opens Live heart, its × closes it (a 40 dp target in the corner). The window is dragged by its frame.
 */
@Composable
fun FloatOverlayCard(s: UiState, sample: Boolean, onOpen: () -> Unit, onClose: () -> Unit) {
    Box(
        Modifier.fillMaxSize().clip(Radius.md).border(1.dp, air.outline, Radius.md)
            .clickable(onClickLabel = "open Live heart", onClick = onOpen),
    ) {
        FloatGauge(s, pip = true, sample = sample) {}
        Box(
            Modifier.align(Alignment.TopEnd).size(40.dp).clickable(onClickLabel = "close", onClick = onClose)
                .semantics { contentDescription = "Close the floating heart rate" },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(24.dp).background(air.surface2, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, null, Modifier.size(16.dp), tint = air.text2)
            }
        }
    }
}

/** H6: Android's "Display over other apps" page, then the window once allowed; null where there is no result registry
 *  (renders: Allow opens App info instead). */
@Composable
private fun overlayAsker(ctx: android.content.Context): (() -> Unit)? {
    if (LocalActivityResultRegistryOwner.current == null) return null
    val l = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (FloatOverlay.allowed(ctx)) FloatOverlay.show(ctx)
        Out.cmd(OutCmd.Surf(SurfCmd.Refresh))
    }
    return { try { l.launch(FloatOverlay.askIntent(ctx)) } catch (_: Exception) { SurfAndroid.appSettings(ctx) } }
}
