package app.small.airlive

/**
 * Critic C-10 (round 1): what the screen on show needs from the phone. Before, the whole app kept the screen on, the
 * display at its top refresh rate whenever the band was linked, and GPS plus network location at 1 s on every page.
 * Pure (tested); Engine.onScreen and MainActivity apply it.
 */
object ScreenUse {
    /** Screens that show where the phone is now (the recording's map, places, the compass). */
    val LOCATION = setOf("record", "places", PLACES_TOOLS_ROUTE, "sensors")
    /**
     * Critic C-32 / P-17 (round 2): the heart tests that measure distance by GPS: A11 the walk test and K2 the pursuer (its
     * pace mode, the default). GPS warms up while their screen is on show, so a fix is there when Start is pressed.
     */
    val FIX_TESTS = setOf("test:walk", "test:pursuer")
    /** Screens that draw each live beat (the refresh rate goes up for them only). */
    private val BEATS = setOf("Today", "Heart", "live")

    /**
     * GPS runs while recording, while a test that needs fixes runs ([labFix] = Lab.needsFix, screen on or off: the walk
     * test and the pursuer go on with the screen off), or while a screen that shows the location or starts such a test
     * ([FIX_TESTS]) is on show.
     */
    fun wantsLocation(screen: String?, visible: Boolean, recording: Boolean, labFix: Boolean = false): Boolean =
        recording || labFix || (visible && (screen in LOCATION || screen in FIX_TESTS))

    /**
     * Critic C-37 (round 2): tests that run with the phone laid down and not watched: the falling-asleep test and the
     * wind-down exercise (the phone on the bed for up to 100 minutes; their screens say to turn the screen off, the test
     * goes on behind its notification) and the stand-ups through the day (a switch for the whole day). Round 7 C-161:
     * and the tests that go on in a pocket or face down: walk-to-run (30 to 40 minutes in a pocket), flip to start (face
     * down for up to 60 minutes), the stand-up test (lying with the phone in a pocket or on the chest), jump height, walk
     * quality and skipping (the phone in a trouser pocket); the pocket benchmarks count the same way ([dark]). Their pages
     * say "Turn the screen off: it goes on". The screen times out there as Android's setting says.
     */
    val DARK_TESTS = setOf(
        "test:asleep", "test:winddown", "test:standday",
        "test:walkrun", "test:flip", "test:standup", "test:jump", "test:gait", "test:" + ArcadeTests.SKIP,
    )

    /**
     * Round 7 C-161: a running test that goes on unwatched: one of [DARK_TESTS], or a benchmark the motion sensor counts in
     * a pocket (with no such sensor the user taps each rep, so the user watches it).
     */
    fun dark(run: LabRun?): Boolean =
        run != null && ("test:${run.kind}" in DARK_TESTS || (run is BenchRun && run.bench.how == BenchHow.MOTION && run.sensor))

    /**
     * The screen stays on only on the live heart and Show, on the recording's page while it records, and on a test's own
     * page while that test runs and the user watches it. Round 7 C-161: read from the running test ([run] while [running]), not
     * from the route: a test page opened just to read, or another test's page, never holds the screen, and a [dark] test
     * never does (not even on the recording's page, where Record a route's row starts walk-to-run). MainActivity applies it
     * again whenever the page, the running test or the recording changes.
     */
    fun keepsScreenOn(screen: String?, run: LabRun? = null, running: Boolean = false, recording: Boolean = false): Boolean {
        if (screen == null) return false
        val live = run?.takeIf { running }
        return when {
            // Show's routes (ClearShow.isShowRoute, written out here: that file's statics need the drawing library)
            screen == "live" || screen == "show" || screen.startsWith("show:") -> true
            screen == "record" -> recording && !dark(live)
            screen.startsWith("test:") ->
                live != null && !dark(live) && screen !in DARK_TESTS && screen.removePrefix("test:").substringBefore('.') == live.kind
            else -> false
        }
    }

    /** A live beat asks for the top refresh rate only on a screen that draws it. */
    fun beatsMove(screen: String?): Boolean =
        screen != null && (screen in BEATS || isShowRoute(screen) || screen.startsWith("test:"))
}
