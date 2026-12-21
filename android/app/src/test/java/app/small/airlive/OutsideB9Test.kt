package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/*
 * 5.2 row 12 (B9, Outside the app): W5 demo mode's sample on the outside surfaces (widgets, tile, wallpaper, screen saver,
 * the floating heart, the record notification), marked Sample and never stored; H6 the floating heart over other apps
 * (where it sits, and "Display over other apps" asked only on its own button). Made-up data only (DemoTest's year).
 */
class OutsideB9Test {
    private val zone = DemoTest.zone
    private val now = DemoTest.now.toEpochMilli()
    private val built get() = DemoTest.built

    @Test fun demoModeShowsTheAppsOwnSampleOnEverySurfaceMarkedSample() {
        val s = DemoSurf.snap(built, now, zone)
        val u = built.ui
        assertTrue(s.sample)
        // the same numbers the app's screens show in demo mode
        assertEquals(u.bpm, s.bpmNow(now))
        assertEquals(u.history?.steps, s.steps)
        assertEquals(u.ins?.readiness?.score, s.ready)
        assertEquals(u.history?.sleepMin, s.sleepMin)
        assertNotNull(s.ready)
        val h = SurfText.heart(s, now, zone)
        assertEquals("${u.bpm}", h.big)
        assertTrue(h.line, h.line.startsWith("Sample · ") && h.line.contains("Resting "))
        assertTrue(h.desc, h.desc.startsWith("Sample, made-up numbers. Heart rate ${u.bpm} beats a minute") && !h.desc.contains("From your band"))
        assertTrue(SurfText.tile(s, now), SurfText.tile(s, now).startsWith("Sample · ${u.bpm} bpm"))
        val t = SurfText.today(s, now, zone)
        assertEquals("Sample: made-up numbers", t.age)
        assertTrue(t.lines.toString(), t.lines[0].endsWith(" steps") && t.lines[3].startsWith("Readiness ${u.ins?.readiness?.score}"))
        assertTrue(t.desc.startsWith("Sample: made-up numbers. "))
        // the record service's notification says the same as the tile
        assertEquals(SurfText.tile(s, now), Demo.noteText(s, now))
        // the in-app "How they look" screen in demo mode: the very same snapshot
        val shown = LiveSnap.shown(DemoShots.ui(built), now, zone)
        assertTrue(shown.sample)
        assertEquals(s.copy(at = shown.at), shown.copy(sample = true))
        // the floating heart and the bedside screen saver say Sample too
        assertEquals("Sample · ${u.bpm} bpm", SurfText.bedside(s.bpmNow(now), s.linked, now - 3_600_000L, now, null, zone, sample = true).first)
    }

    @Test fun whileTheSampleIsMadeTheSurfacesSaySoWithNoNumber() {
        val s = DemoSurf.snap(null, now, zone)
        assertTrue(s.sample)
        assertEquals("–", SurfText.heart(s, now, zone).big)
        assertEquals(SurfText.SAMPLE_MAKING, SurfText.heart(s, now, zone).line)
        assertEquals(SurfText.SAMPLE_MAKING, SurfText.tile(s, now))
        assertEquals(SurfText.SAMPLE_MAKING, SurfText.today(s, now, zone).age)
        assertEquals(Demo.NOTE_TEXT, Demo.noteText(s, now))
        assertEquals(SurfText.SAMPLE_MAKING, SurfText.bedside(null, false, now - 60_000L, now, null, zone, sample = true).first)
        // a real snapshot is never marked
        assertFalse(LiveSnap.of(CS.ui.copy(connected = true, bpm = 70, hrStaleS = 0), now, zone).sample)
        assertFalse(SurfText.tile(LiveSnap.of(CS.ui.copy(connected = true, bpm = 70, hrStaleS = 0), now, zone), now).contains("Sample"))
    }

    @Test fun theSampleIsNeverStoredAndTheRealStateNeverReachesASurfaceInDemoMode() {
        // the mark is not in the stored line: a snapshot read back from live.txt is never a sample
        val s = DemoSurf.snap(built, now, zone)
        assertFalse(LiveSnap.parse(s.line())!!.sample)
        val src = File("src/main/java/app/small/airlive/OutSurf.kt").readText()
        // the tick keeps live.txt and the real snapshot only with demo mode off; in demo mode every surface takes the sample
        val tick = src.substringAfter("override fun onSecond(").substringBefore("val st = Out.state.surf")
        assertTrue(tick, tick.contains("val sn = if (demo) DemoSurf.now(now) else LiveSnap.of(s, now)"))
        assertTrue(tick, tick.indexOf("if (!demo) {") in 0 until tick.indexOf("liveFile(a).zWrite") && tick.indexOf("snap = sn") > tick.indexOf("if (!demo) {"))
        assertTrue(src.contains("fun current(now: Long = System.currentTimeMillis()): LiveSnap? = if (Demo.active) DemoSurf.now(now)"))
        // LiveSnap.of (the real state) still gives nothing in demo mode
        val of = src.substringAfter("fun of(s: UiState, now: Long").substringBefore("fun shown(")
        assertTrue(of.contains("if (Demo.active) return LiveSnap(now)"))
        // every surface's glue reads the sample in demo mode, and the tile's tap only opens the app there
        val droid = File("src/main/java/app/small/airlive/OutSurfAndroid.kt").readText()
        for (w in listOf(
            "if (Demo.active) DemoSurf.now(now) else Surfaces.snap", // the wallpaper
            "if (Demo.active) System.currentTimeMillis().let { t -> DemoSurf.now(t)", // the screen saver
            "FloatGauge(if (demo) DemoSurf.ui() else e.ui, pip.value, sample = demo)", // picture-in-picture
            "FloatOverlayCard(if (demo) DemoSurf.ui() else e.ui, sample = demo", // over other apps
            "if (Demo.active) { if (isLocked) unlockAndRun { open(OutActions.SCREEN) } else open(OutActions.SCREEN); return }", // the tile
        )) assertTrue(w, droid.contains(w))
        assertTrue(File("src/main/java/app/small/airlive/RecordService.kt").readText().contains("Demo.noteText(DemoSurf.now(t), t)"))
        // the Today widget never reads the real band's steps in the background in demo mode (round 6 C-130: it skips the
        // read only while the app is on screen, never in demo mode)
        assertTrue(droid.contains("if (Engine.peek()?.isVisible() == true || Demo.active) return"))
    }

    @Test fun theFloatingHeartStartsTopRightAndStaysWholeOnTheScreen() {
        val w = 1080; val h = 2400; val size = 385
        assertEquals((1080 - 385 - 33) to 480, FloatPlace.start(w, h, size, 33))
        assertEquals(0 to 0, FloatPlace.clamp(-50, -9, w, h, size))
        assertEquals((w - size) to (h - size), FloatPlace.clamp(5_000, 9_000, w, h, size))
        assertEquals(300 to 700, FloatPlace.clamp(300, 700, w, h, size))
        // a screen smaller than the window: the corner
        assertEquals(0 to 0, FloatPlace.clamp(40, 40, 200, 200, size))
        assertEquals(312 to 1_204, FloatPlace.parse(FloatPlace.text(312, 1_204)))
        for (bad in listOf(null, "", "12", "a,b", "1,2,3")) assertEquals(bad, null, FloatPlace.parse(bad))
        assertEquals(-4 to 10, FloatPlace.parse(" -4 , 10 "))
    }

    @Test fun overOtherAppsIsAskedOnlyOnItsOwnButtonAndPictureInPictureStaysWithoutIt() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("<uses-permission android:name=\"android.permission.SYSTEM_ALERT_WINDOW\" />"))
        // not one of the permissions Play Protect's sideload check refuses (notification listener, SMS, accessibility)
        for (p in listOf("BIND_NOTIFICATION_LISTENER_SERVICE", "RECEIVE_SMS", "READ_SMS", "BIND_ACCESSIBILITY_SERVICE")) assertFalse(p, manifest.contains(p))
        // the picture-in-picture screen is still there and needs nothing
        assertTrue(manifest.contains("android:supportsPictureInPicture=\"true\""))
        val ui = File("src/main/java/app/small/airlive/ClearOutSurf.kt").readText()
        // the permission page opens from the Allow button only (once, in one place), and the window shows once allowed
        assertEquals(1, Regex("FloatOverlay\\.askIntent\\(").findAll(ui).count())
        assertTrue(ui.contains("else -> TextButton(\"Allow\") { ask?.invoke() ?: SurfAndroid.appSettings(ctx) }"))
        assertTrue(ui.contains("return { try { l.launch(FloatOverlay.askIntent(ctx)) }"))
        assertTrue(ui.contains("if (FloatOverlay.allowed(ctx)) FloatOverlay.show(ctx)"))
        // no other screen starts it
        val users = File("src/main/java/app/small/airlive").listFiles()!!.filter { it.readText().contains("FloatOverlay.show(") }.map { it.name }.toSet()
        assertEquals(setOf("ClearOutSurf.kt"), users)
        // it holds the band link while it shows with the screen on (round 4 C-100: never overnight with the screen off;
        // the record service names it) and closes with the service's Stop
        val src = File("src/main/java/app/small/airlive/OutSurf.kt").readText()
        assertTrue(src.contains("if ((floating || overlay) && screenOn) \"Floating heart rate\""))
        assertTrue(src.contains("if (Out.state.surf.overlay) app?.let { FloatOverlay.hide(it) }"))
    }
}
