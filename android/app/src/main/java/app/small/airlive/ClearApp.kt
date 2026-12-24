package app.small.airlive

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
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
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/*
 * Air Live 4.0 CLEAR: five tabs of summary cards, a detail behind each card, Settings behind the gear, Setup on the
 * first start. design/clear/DESIGN.md has every token and component; IA.md says where every feature lives.
 */

/** The map tile store (Record a route, Today's trail) and the phone's motion feed (Phone sensors), from the engine. */
internal val LocalTiles = staticCompositionLocalOf<TileStore?> { null }
internal val LocalMotion = staticCompositionLocalOf<MotionFeed?> { null }

/** A tab root re-tapped: its screen scrolls to the top (the nonce changes). */
val LocalTopNonce = staticCompositionLocalOf { 0 }

/** G24 (critic round 1): the page change a shared piece (the Steps goal bar) grows across; null in renders of one screen. */
@OptIn(ExperimentalSharedTransitionApi::class)
class SharedPage(val layout: SharedTransitionScope, val page: AnimatedVisibilityScope)
internal val LocalSharedPage = staticCompositionLocalOf<SharedPage?> { null }

/** What the screen area shows: a tab, the screen on top of its stack (null = the tab's summary) and the stack's depth. */
internal data class Shown(val tab: Int, val route: String?, val depth: Int)

/**
 * The whole app. [startTab] / [startStack] / [startSheet] open it somewhere (renders, a notification). Each tab keeps
 * its own back stack of screen ids (IA.md 3) and its scroll positions.
 */
@Composable
fun ClearApp(s: UiState, a: Actions, startTab: Int = 0, startStack: List<String> = emptyList(), startSheet: String? = null, startInfo: InfoText? = null) {
    val setup = s.setup
    // 4.2: the look flags (G14, G22, G23, Show's switches, lite) change only with a setting, not every second
    val lite = Lite.on
    val look = remember(s.settings, lite) { Look.of(s.settings, lite) }
    // 5.2 G15: Sky colours tint the ground (from the top bar's tint down to the ground's by 40 % of the height) and the bars
    val tone = rememberSkyTone(s)
    CompositionLocalProvider(LocalActs provides a, LocalHaptics provides s.settings.haptics, LocalState provides s, LocalLook provides look, LocalSkyTone provides tone) {
        Box(Modifier.fillMaxSize().then(if (tone == null) Modifier.background(air.bg)
            else Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to tone.bar, 0.4f to tone.ground, 1f to tone.ground)))) {
            when {
                setup.guide != null -> GuideScreen(s)
                setup.run.at == SetupStep.DONE -> SetupDone(s)
                !setup.seen -> SetupOverview(s)
                else -> Tabs(s, a, startTab, startStack, startSheet, startInfo)
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Tabs(s: UiState, a: Actions, startTab: Int, startStack: List<String>, startSheet: String?, startInfo: InfoText?) {
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    val stacks = remember { List(5) { i -> mutableStateListOf<String>().apply { if (i == startTab) addAll(startStack) } } }
    var sheet by remember { mutableStateOf(startSheet) }
    var info by remember { mutableStateOf(startInfo) }
    // 4.2c: a sheet a card opens (the heart graph's Layers, Compare with, Note, Share)
    var custom by remember { mutableStateOf<(@Composable ColumnScope.(() -> Unit) -> Unit)?>(null) }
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
    val route = stacks[tab].lastOrNull()
    val shown = Shown(tab, route, stacks[tab].size)
    // G24: the screen change is a seekable transition, so the system back swipe can scrub it (predictive back)
    val seek = remember { SeekableTransitionState(shown) }
    LaunchedEffect(shown) { if (seek.currentState != shown || seek.targetState != shown) { if (still) seek.snapTo(shown) else seek.animateTo(shown) } }
    PredictiveBackHandler(enabled = info != null || sheet != null || custom != null || stacks[tab].isNotEmpty() || tab != 0) { swipe ->
        // a page under a page: the swipe shrinks this page back towards its card as the finger moves (Remove animations: none)
        val st = stacks[tab]
        val prev = if (!still && info == null && custom == null && sheet == null && st.isNotEmpty()) Shown(tab, st.getOrNull(st.lastIndex - 1), st.size - 1) else null
        val from = Shown(tab, st.lastOrNull(), st.size)
        try {
            if (prev != null) { forward = false; swipe.collect { e -> seek.seekTo(e.progress.coerceIn(0f, 1f), prev) } }
            else swipe.collect { }
        } catch (e: CancellationException) {
            if (prev != null) withContext(NonCancellable) { seek.animateTo(from) }
            throw e
        }
        when {
            info != null -> info = null
            custom != null -> custom = null
            sheet != null -> sheet = null
            stacks[tab].isNotEmpty() -> nav.back()
            else -> tab = 0
        }
    }
    // a notification opened the app on a screen (the circuit, a meeting's calm, a recording, the trail)
    LaunchedEffect(s.goNonce) {
        // 4.3: a shortcut, the tile, a widget, a tag or a 4.3 notification names its tab and screen
        s.goScreen?.let { (t, id) ->
            tab = t.coerceIn(0, TABS.lastIndex)
            if (id == null) stacks[tab].clear() else if (stacks[tab].lastOrNull() != id) { stacks[tab].clear(); stacks[tab].add(id) }
            return@LaunchedEffect
        }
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
    LaunchedEffect(tab, route) { a.onScreen(route ?: TABS[tab]) }
    // 6.0.1: the page the bug button's report names (nothing outside the tabs: Setup)
    androidx.compose.runtime.SideEffect { BugNow.at(tab, route) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { BugNow.at(null, null) } }
    val host = remember { SheetHost { custom = it } }
    CompositionLocalProvider(LocalNav provides nav, LocalSheetHost provides host) { Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            val screens = rememberTransition(seek, label = "screen")
            SharedTransitionLayout(Modifier.weight(1f).fillMaxWidth()) {
                val layout = this
                screens.AnimatedContent(
                    // 5.0 REDLINE: the page swaps in one cut under the livery band (LiveryWipe) when the tab changes
                    transitionSpec = { if (still) noMotion() else if (initialState.tab != targetState.tab) { if (LookNow.redline && !Lite.on) wipeMotion() else tabMotion() } else screenMotion(forward) },
                ) { (t, r, depth) ->
                    holder.SaveableStateProvider("$t/${r ?: ""}/$depth") {
                        // C-49 (c) (critic round 2): one SharedPage per page, not a new one on each state change (a new
                        // object in this static local made every visible page lose skipping once or twice a second)
                        val page = this
                        val shared = remember(layout, page) { SharedPage(layout, page) }
                        CompositionLocalProvider(LocalTopNonce provides nonces[t], LocalSharedPage provides shared) {
                            if (r == null) TabRoot(t, s) else Screen(r, s)
                        }
                    }
                }
            }
            if (route == null) { if (LookNow.redline) RlBottomBar(tab) { nav.tab(it) } else AirBottomBar(tab) { nav.tab(it) } }
        }
        if (LookNow.redline) LiveryWipe(tab)
        // 4.2 G15: rain over the tab's head while it rains outside (Sky appearance); G12 / G13 moments over everything
        if (route == null) SkyRainLayer(s)
        MomentsLayer(s)
        // 4.14 Z8: the approval sheet of a held AI request opens by itself wherever you are
        AiApproveLayer(s)
        Sheet(visible = sheet == "band", onClose = { sheet = null }) { BandSheet(s) { sheet = null } }
        Sheet(visible = custom != null, onClose = { custom = null }) { custom?.invoke(this) { custom = null } }
        Sheet(visible = info != null, onClose = { info = null }) { info?.let { InfoSheetContent(it) { info = null } } }
    } }
}

private fun noMotion(): ContentTransform = EnterTransition.None togetherWith ExitTransition.None
private fun tabMotion(): ContentTransform = fadeIn(tween(Motion.MEDIUM, delayMillis = 60, easing = Motion.standard)) togetherWith fadeOut(tween(60))
private fun wipeMotion(): ContentTransform = fadeIn(tween(1, delayMillis = WIPE_SWAP_MS)) togetherWith fadeOut(tween(1, delayMillis = WIPE_SWAP_MS))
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
        isShowRoute(id) -> ShowRoute(id, s)
        id.startsWith("number:") -> NumberDetail(id.removePrefix("number:"), s)
        id.startsWith("years:") -> YearsScreen(id.removePrefix("years:"), s)
        id.startsWith("test:") -> LabScreen(id.removePrefix("test:"), s)
        id.startsWith("out:") -> OutRoute(id.removePrefix("out:"), s)
        id.startsWith(Daily.ROUTE) -> DailyRoute(id.removePrefix(Daily.ROUTE), s)
        id.startsWith(X47.ROUTE) -> X47Route(id.removePrefix(X47.ROUTE), s)
        id.startsWith(X48.ROUTE) -> X48Route(id.removePrefix(X48.ROUTE), s)
        id.startsWith(X49.ROUTE) -> X49Route(id.removePrefix(X49.ROUTE), s)
        id.startsWith(X410.ROUTE) -> X410Route(id.removePrefix(X410.ROUTE), s)
        id.startsWith(X411.ROUTE) -> X411Route(id.removePrefix(X411.ROUTE), s)
        id.startsWith(X412.ROUTE) -> X412Route(id.removePrefix(X412.ROUTE), s)
        id.startsWith(X413.ROUTE) -> X413Route(id.removePrefix(X413.ROUTE), s)
        id.startsWith(X414.ROUTE) -> X414Route(id.removePrefix(X414.ROUTE), s)
        id.startsWith(X414b.ROUTE) -> X414bRoute(id.removePrefix(X414b.ROUTE), s)
        // 5.1: rooms at home (a Wi-Fi guess, only where it is good) and the old PLACES cards under TRAILS
        id == "rooms" -> RoomsScreen(s)
        id == PLACES_TOOLS_ROUTE -> PlacesToolsScreen(s)
        // 6.0 row 4: TOOLS under the gear, WEEK's every-number page and HEART's live page (REDLINE)
        id == RL_TOOLS_ROUTE -> RlToolsScreen(s)
        id == RL_WEEK_NUMBERS_ROUTE -> RlWeekNumbersScreen(s)
        id == RL_HEART_NOW_ROUTE -> RlHeartNowScreen(s)
        id == TODAY_CARDS_ROUTE -> DetailScreen("Today cards", null) { TodayCards(s) }
        id == RL_NOW_ROUTE -> RlNowScreen(s) // round 5 P-51
        id.startsWith(RL_MORE_ROUTE) -> RlMoreRoute(id.removePrefix(RL_MORE_ROUTE), s) // round 6 P-98, P-100
        id == ACTIVITY_CARDS_ROUTE -> DetailScreen("Activity cards", null) { ActivityCards(s) }
        id == AUTO_WHY_ROUTE -> AutoWhyScreen(s)
        id == BATTERY_USE_ROUTE -> BatteryUseScreen(s)
        id == SLEEP_CARDS_ROUTE -> DetailScreen("Sleep cards", null) { SleepCards(s) }
        id == TRENDS_CARDS_ROUTE -> DetailScreen("Trends cards", null) { TrendsCards(s) }
        id in LAB_IDS -> TestsScreen(s)
        id in AI_IDS -> AiScreens(id, s)
        id in SETTINGS_IDS -> SettingsScreen(id, s)
        id in HEART_IDS -> HeartDetail(id, s)
        id in ACTIVITY_IDS -> ActivityDetail(id, s)
        id in SLEEP_IDS -> SleepDetail(id, s)
        id in TRENDS_IDS -> TrendsDetail(id, s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- the two screen frames (DESIGN.md 3)

/** 5.0: every Today card in the CLEAR order, one row under the REDLINE board (the board stands in for them on Today). */
const val TODAY_CARDS_ROUTE = "today-cards"
/** 5.0: the Activity, Sleep and Trends cards in the CLEAR order, one row under each REDLINE board. */
const val ACTIVITY_CARDS_ROUTE = "activity-cards"
const val SLEEP_CARDS_ROUTE = "sleep-cards"
const val TRENDS_CARDS_ROUTE = "trends-cards"

/**
 * A tab: top bar, past-day banner, headline + date line, cards 12 apart, 24 end space. REDLINE: the yellow sunstrip
 * with [bar] under the tab's name, on the carbon twill.
 */
@Composable
fun TabScreen(tab: Int, s: UiState, headline: String, sub: String?, bar: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val start = pageScrollStart()
    val scroll = rememberSaveable(saver = ScrollState.Saver) { ScrollState(start) }
    TopOnNonce(scroll)
    val rl = LookNow.redline
    Column(Modifier.fillMaxSize().then(if (rl) Modifier.twill() else Modifier.statusBarsPadding())) {
        // 6.0 row 4: the REDLINE tabs by subject (MOVE ... WEEK); Show moved to TOOLS under the gear
        if (rl) RlTopBar(RL_TABS[tab], bar, s, show = false) else TabTopBar(TABS[tab], s, scroll.value > 0, show = tab == 0)
        Banner(s)
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = Space.side),
            verticalArrangement = Arrangement.spacedBy(Space.cardGap),
        ) {
            if (headline.isNotEmpty()) Headline(headline, sub) else Spacer(Modifier.height(0.dp))
            content()
            // 6.0 row 5: room under the last card on every tab, so no line ever ends at the tab bar; 6.0.1: and room to
            // scroll the last card clear of the bug button
            Spacer(Modifier.height(Space.endPad - Space.cardGap + bugRoom(underBar = true)))
        }
    }
}

/** A detail: back + title + (i), past-day banner, sections 32 apart. */
@Composable
fun DetailScreen(title: String, info: InfoText?, content: @Composable ColumnScope.() -> Unit) {
    val start = pageScrollStart()
    val scroll = rememberSaveable(saver = ScrollState.Saver) { ScrollState(start) }
    val s = LocalState.current
    Column(Modifier.fillMaxSize().then(if (LookNow.redline) Modifier.twill() else Modifier).statusBarsPadding()) {
        DetailTopBar(title, info, scroll.value > 0)
        s?.let { Banner(it) }
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = Space.side).padding(top = 8.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            content()
            // 6.0 row 5: the same room under the last section of every deeper page; 6.0.1: and room to scroll it clear
            // of the bug button
            Spacer(Modifier.height(Space.endPad - 24.dp + bugRoom(underBar = false)))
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
    // 4.6 Y6: a made-up live heart rate is on show
    SimBanner(s)
    // 4.14 W5: demo mode is on (every number on screen is made up)
    SampleBanner(s)
}

// ---------------------------------------------------------------- sheets (DESIGN.md 3: handle, title, content, actions)

/** 4.2c: lets a card open its own bottom sheet at the screen's root ([open] null closes it). */
class SheetHost(val open: ((@Composable ColumnScope.(close: () -> Unit) -> Unit)?) -> Unit)

val LocalSheetHost = staticCompositionLocalOf<SheetHost?> { null }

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
        // 6.0.1 C-6: while a sheet is up the bug button is the right-edge tab, inside the sheet's 24 dp side padding
        BugCover()
        Column(
            Modifier.fillMaxWidth().clip(Radius.sheet).background(air.surface2).clickable(remember { MutableInteractionSource() }, null) {}
                .navigationBarsPadding().padding(top = 12.dp).verticalScroll(rememberScrollState(pageScrollStart())),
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
                // round 5 C-51: the simulated source is never "Connected" (no band is)
                !s.connected && s.out.guard.sim && heartLive(s) -> "Simulated · no band"
                heartLive(s) -> "Connected · live" // 6.0 C-51: live only with a fresh reading (heartLive), never a held bpm
                s.connected -> "Connected"
                s.scanning -> "Searching…"
                else -> "Not connected"
            })
            // round 6 C-143: why the band is not linked (Location off, Nearby devices, Bluetooth off), the engine's own words
            RlHeartGone.sheetLine(s, heartLive(s))?.let { line -> T(line, AirType.secondary, Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, bottom = 12.dp), color = air.text2) }
            Divider(56.dp)
            ListRow("Battery", null, Icons.Rounded.BatteryFull, value = listOfNotNull(
                (s.batteryPct ?: s.phone.bandBattery)?.let { "Band ${Fmt.pct(it)}" },
                s.phone.battery?.let { "phone ${Fmt.pct(it)}${if (s.phone.charging) ", charging" else ""}" },
            ).joinToString(" · ").ifEmpty { "–" })
            Divider(56.dp)
            ListRow("Last sync", s.history?.source?.let { "Through Health Connect" }, Icons.Rounded.Sync,
                value = s.history?.newest?.let { Fmt.clock(it.atZone(zone).toLocalTime()) + " · " + ago(it, now) } ?: "–")
        }
        // 4.14 W3: the best time to charge the band
        ChargeRow(s, onClose)
        if (s.connected) OutlinedButton("Disconnect", modifier = Modifier.fillMaxWidth()) { a.disconnect(); onClose() }
        else FilledButton(if (s.scanning) "Searching…" else "Connect", Icons.Rounded.Bluetooth, Modifier.fillMaxWidth()) { a.scan() }
        // D16 find my band
        T("Find my band", AirType.titleS)
        // C-36 (critic round 2): the place is from a fix under a minute old, with its own time; "from here" only from a fresh fix
        val here = s.lat?.let { la -> s.lon?.let { lo -> (la to lo).takeIf { BandSpot.fresh(s.fixAgeS) } } }
        Note(if (s.connected) "Linked now." else BandSpot.line(t.bandLast, t.bandSpot, here, zone) ?: "Not linked on this phone yet.")
        if (t.finding) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.LocationOn, null, Modifier.size(24.dp), tint = air.accent)
                Spacer(Modifier.width(8.dp))
                T(t.rssi?.let { "Signal $it dBm: walk and watch it rise" } ?: "Listening for your band…", AirType.body)
            }
            TextButton("Stop") { a.trail(TrailCmd.Find(false)) }
        } else if (!s.connected) TonalButton("Hot and cold finder") { a.trail(TrailCmd.Find(true)) }
        Note("The finder listens for your band's Bluetooth signal for 2 minutes: stronger = closer. It works only while the band is not linked to another phone.")
        LinkHealthSection(s)
        // 4.4 C18: where the phone is (pocket, hand, bag, desk)
        PhonePlaceSection(s)
        // 4.5 P17 tonight's data check, W8 sync nudge, Y5 share-heart-rate guard
        BandDataSection(s)
        // 4.6 Y4 out of range, off the wrist or sharing off; W13 readings dropped
        BandTrustSection(s)
    }
}

private fun ago(t: Instant, nowMs: Long): String {
    val m = ((nowMs - t.toEpochMilli()) / 60_000).toInt()
    return if (m < 1) "just now" else if (m < 60) "${m} min ago" else if (m < 48 * 60) "${(m / 60.0).roundToInt()} h ago" else "${m / 1440} days ago"
}
