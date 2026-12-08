package app.small.airlive

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * Air Live 4.0 CLEAR: five tabs of summary cards, a detail behind each card, Settings behind the gear, Setup on the
 * first start. design/clear/DESIGN.md has every token and component; IA.md says where every feature lives.
 */

/** The map tile store (Record a route, Today's trail) and the phone's motion feed (Phone sensors), from the engine. */
internal val LocalTiles = staticCompositionLocalOf<TileStore?> { null }
internal val LocalMotion = staticCompositionLocalOf<MotionFeed?> { null }

/** A tab root re-tapped: its screen scrolls to the top (the nonce changes). */
val LocalTopNonce = staticCompositionLocalOf { 0 }

/**
 * The whole app. [startTab] / [startStack] / [startSheet] open it somewhere (renders, a notification). Each tab keeps
 * its own back stack of screen ids (IA.md 3) and its scroll positions.
 */
@Composable
fun ClearApp(s: UiState, a: Actions, startTab: Int = 0, startStack: List<String> = emptyList(), startSheet: String? = null, startInfo: InfoText? = null) {
    val setup = s.setup
    CompositionLocalProvider(LocalActs provides a, LocalHaptics provides s.settings.haptics, LocalState provides s) {
        Box(Modifier.fillMaxSize().background(air.bg)) {
            when {
                setup.guide != null -> GuideScreen(s)
                setup.run.at == SetupStep.DONE -> SetupDone(s)
                !setup.seen -> SetupOverview(s)
                else -> Tabs(s, a, startTab, startStack, startSheet, startInfo)
            }
        }
    }
}

@Composable
private fun Tabs(s: UiState, a: Actions, startTab: Int, startStack: List<String>, startSheet: String?, startInfo: InfoText?) {
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    val stacks = remember { List(5) { i -> mutableStateListOf<String>().apply { if (i == startTab) addAll(startStack) } } }
    var sheet by remember { mutableStateOf(startSheet) }
    var info by remember { mutableStateOf(startInfo) }
    val nonces = remember { mutableStateListOf(0, 0, 0, 0, 0) }
    var forward by remember { mutableStateOf(true) }
    val holder = rememberSaveableStateHolder()
    val still = LocalStill.current

    val nav = remember {
        Nav(
            open = { id -> forward = true; stacks[tab].add(id) },
            back = { forward = false; if (stacks[tab].isNotEmpty()) stacks[tab].removeAt(stacks[tab].lastIndex) },
            tab = { t -> forward = true; if (t == tab) { if (stacks[t].isNotEmpty()) stacks[t].clear() else nonces[t]++ } else tab = t },
            info = { info = it },
            band = { sheet = "band" },
        )
    }
    BackHandler(enabled = info != null || sheet != null || stacks[tab].isNotEmpty() || tab != 0) {
        when {
            info != null -> info = null
            sheet != null -> sheet = null
            stacks[tab].isNotEmpty() -> nav.back()
            else -> tab = 0
        }
    }
    // a notification opened the app on a screen (the circuit, a meeting's calm, a recording, the trail)
    LaunchedEffect(s.goNonce) {
        val go = s.goPage ?: return@LaunchedEffect
        val (t, id) = when (go) {
            Engine.BURN_PAGE -> 2 to if (s.burn.live != null) "circuit-run" else "move"
            Engine.PHONE_PAGE -> 1 to "context"
            Engine.MAP_PAGE -> 2 to "record"
            Engine.PLACES_PAGE -> 2 to "places"
            else -> return@LaunchedEffect
        }
        tab = t
        if (stacks[t].lastOrNull() != id) { stacks[t].clear(); stacks[t].add(id) }
    }
    val route = stacks[tab].lastOrNull()
    LaunchedEffect(tab, route) { a.onScreen(route ?: TABS[tab]) }
    CompositionLocalProvider(LocalNav provides nav) { Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = tab to route,
                    transitionSpec = { if (still) noMotion() else if (initialState.first != targetState.first) tabMotion() else screenMotion(forward) },
                    label = "screen",
                ) { (t, r) ->
                    holder.SaveableStateProvider("$t/${r ?: ""}/${stacks[t].size}") {
                        CompositionLocalProvider(LocalTopNonce provides nonces[t]) {
                            if (r == null) TabRoot(t, s) else Screen(r, s)
                        }
                    }
                }
            }
            if (route == null) AirBottomBar(tab) { nav.tab(it) }
        }
        Sheet(visible = sheet == "band", onClose = { sheet = null }) { BandSheet(s) { sheet = null } }
        Sheet(visible = info != null, onClose = { info = null }) { info?.let { InfoSheetContent(it) { info = null } } }
    } }
}

private fun noMotion(): ContentTransform = EnterTransition.None togetherWith ExitTransition.None
private fun tabMotion(): ContentTransform = fadeIn(tween(Motion.MEDIUM, delayMillis = 60, easing = Motion.standard)) togetherWith fadeOut(tween(60))
private fun screenMotion(forward: Boolean): ContentTransform =
    if (forward) (fadeIn(tween(Motion.LONG, easing = Motion.decelerate)) + slideInVertically(tween(Motion.LONG, easing = Motion.decelerate)) { 72 }) togetherWith fadeOut(tween(Motion.SHORT))
    else fadeIn(tween(Motion.MEDIUM)) togetherWith (fadeOut(tween(Motion.MEDIUM, easing = Motion.accelerate)) + slideOutVertically(tween(Motion.MEDIUM, easing = Motion.accelerate)) { 72 })

/** A tab's summary (IA.md 2). */
@Composable
fun TabRoot(tab: Int, s: UiState) = when (tab) {
    0 -> TodayTab(s)
    1 -> HeartTab(s)
    2 -> ActivityTab(s)
    3 -> SleepTab(s)
    else -> TrendsTab(s)
}

/** A detail screen by its IA.md id; "number:<key>" is a number's history, "years:<key>" its year grids. */
@Composable
fun Screen(id: String, s: UiState) {
    when {
        id.startsWith("number:") -> NumberDetail(id.removePrefix("number:"), s)
        id.startsWith("years:") -> YearsScreen(id.removePrefix("years:"), s)
        id in SETTINGS_IDS -> SettingsScreen(id, s)
        id in HEART_IDS -> HeartDetail(id, s)
        id in ACTIVITY_IDS -> ActivityDetail(id, s)
        id in SLEEP_IDS -> SleepDetail(id, s)
        id in TRENDS_IDS -> TrendsDetail(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- the two screen frames (DESIGN.md 3)

/** A tab: top bar, past-day banner, headline + date line, cards 12 apart, 24 end space. */
@Composable
fun TabScreen(tab: Int, s: UiState, headline: String, sub: String?, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    TopOnNonce(scroll)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TabTopBar(TABS[tab], s, scroll.value > 0)
        Banner(s)
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = Space.side),
            verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            Headline(headline, sub)
            content()
            Spacer(Modifier.height(24.dp - Space.cardGap))
        }
    }
}

/** A detail: back + title + (i), past-day banner, sections 32 apart. */
@Composable
fun DetailScreen(title: String, info: InfoText?, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    val s = LocalState.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        DetailTopBar(title, info, scroll.value > 0)
        s?.let { Banner(it) }
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = Space.side).padding(top = 8.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            content()
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** The state for frames that need it without a parameter (the banner on a detail). */
val LocalState = staticCompositionLocalOf<UiState?> { null }

@Composable
private fun TopOnNonce(scroll: ScrollState) {
    val nonce = LocalTopNonce.current
    val first = remember { mutableIntStateOf(nonce) }
    LaunchedEffect(nonce) { if (nonce != first.intValue) scroll.animateScrollTo(0) }
}

@Composable
private fun Banner(s: UiState) {
    val a = LocalActs.current
    s.hist.past?.let { p -> PastDayBanner("Showing ${Fmt.date(p.date)} as it stood that evening") { a.hist(HistCmd.ViewDay(null)) } }
}

// ---------------------------------------------------------------- sheets (DESIGN.md 3: handle, title, content, actions)

/** A modal bottom sheet drawn in the app's own tree (so renders show it): scrim, radius 28 top, surface2, handle. */
@Composable
fun BoxScope.Sheet(visible: Boolean, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val still = LocalStill.current
    AnimatedVisibility(visible, enter = if (still) EnterTransition.None else fadeIn(tween(Motion.LONG)), exit = if (still) ExitTransition.None else fadeOut(tween(Motion.MEDIUM))) {
        Box(Modifier.fillMaxSize().background(air.scrim).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onClose))
    }
    AnimatedVisibility(
        visible, Modifier.align(Alignment.BottomCenter),
        enter = if (still) EnterTransition.None else slideInVertically(tween(Motion.LONG, easing = Motion.decelerate)) { it },
        exit = if (still) ExitTransition.None else slideOutVertically(tween(Motion.MEDIUM, easing = Motion.accelerate)) { it },
    ) {
        Column(
            Modifier.fillMaxWidth().clip(Radius.sheet).background(air.surface2).clickable(remember { MutableInteractionSource() }, null) {}
                .navigationBarsPadding().padding(top = 12.dp).verticalScroll(rememberScrollState()),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(32.dp, 4.dp).clip(Radius.full).background(air.outline))
            Spacer(Modifier.height(16.dp))
            content()
        }
    }
}

// ---------------------------------------------------------------- the Band sheet (IA.md `band`)

@Composable
fun BandSheet(s: UiState, onClose: () -> Unit) {
    val a = LocalActs.current
    val t = s.trail
    val zone = ZoneId.systemDefault()
    val now = LocalClock.current.millis()
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        T("Fitbit Air", AirType.titleL, Modifier.semantics { heading() })
        RowGroup {
            ListRow("Status", null, Icons.Rounded.Bluetooth, value = when {
                s.connected && s.bpm != null -> "Connected · live"
                s.connected -> "Connected"
                s.scanning -> "Searching…"
                else -> "Not connected"
            })
            Divider(56.dp)
            ListRow("Battery", null, Icons.Rounded.BatteryFull, value = listOfNotNull(
                (s.batteryPct ?: s.phone.bandBattery)?.let { "Band ${Fmt.pct(it)}" },
                s.phone.battery?.let { "phone ${Fmt.pct(it)}${if (s.phone.charging) ", charging" else ""}" },
            ).joinToString(" · ").ifEmpty { "–" })
            Divider(56.dp)
            ListRow("Last sync", s.history?.source?.let { "Through Health Connect" }, Icons.Rounded.Sync,
                value = s.history?.newest?.let { Fmt.clock(it.atZone(zone).toLocalTime()) + " · " + ago(it, now) } ?: "–")
        }
        if (s.connected) OutlinedButton("Disconnect", modifier = Modifier.fillMaxWidth()) { a.disconnect(); onClose() }
        else FilledButton(if (s.scanning) "Searching…" else "Connect", Icons.Rounded.Bluetooth, Modifier.fillMaxWidth()) { a.scan() }
        // D16 find my band
        T("Find my band", AirType.titleS)
        val spot = t.bandSpot
        Note(when {
            s.connected -> "Linked now."
            spot != null -> "Last linked ${Fmt.date(Instant.ofEpochMilli(spot.first).atZone(zone).toLocalDate())} at ${Fmt.clock(Instant.ofEpochMilli(spot.first).atZone(zone).toLocalTime())}" +
                (s.lat?.let { la -> " · " + Fmt.dist(TrackMath.dist(spot.second, spot.third, la, s.lon ?: spot.third)) + " from here" } ?: "") + "."
            else -> "Not linked on this phone yet."
        })
        if (t.finding) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.LocationOn, null, Modifier.size(24.dp), tint = air.accent)
                Spacer(Modifier.width(8.dp))
                T(t.rssi?.let { "Signal $it dBm: walk and watch it rise" } ?: "Listening for your band…", AirType.body)
            }
            TextButton("Stop") { a.trail(TrailCmd.Find(false)) }
        } else if (!s.connected) TonalButton("Hot and cold finder") { a.trail(TrailCmd.Find(true)) }
        Note("The finder listens for your band's Bluetooth signal for 2 minutes: stronger = closer. It works only while the band is not linked to another phone.")
    }
}

private fun ago(t: Instant, nowMs: Long): String {
    val m = ((nowMs - t.toEpochMilli()) / 60_000).toInt()
    return if (m < 1) "just now" else if (m < 60) "${m} min ago" else if (m < 48 * 60) "${(m / 60.0).roundToInt()} h ago" else "${m / 1440} days ago"
}
