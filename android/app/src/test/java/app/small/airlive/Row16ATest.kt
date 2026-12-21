package app.small.airlive

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Air Live 5.2 row 16, fork A: the critic round-2 findings on lifecycle, files and keys (C-33, C-36, C-37, C-39, C-47,
 * C-50 a, b, d, e). C-49 (c) and C-50 (c) are code-only (inspected).
 */
class Row16ATest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------ C-33 an outside action runs once

    @Test fun c33_onlyARealLaunchActsOnItsIntent() {
        assertTrue("a launch from the tile or a shortcut", OutGate.freshLaunch(restored = false, flags = 0))
        assertFalse("recreated (font size, split screen, a fold): the same intent again", OutGate.freshLaunch(restored = true, flags = 0))
        assertFalse("back from Recents after Android closed the app", OutGate.freshLaunch(false, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertFalse(OutGate.freshLaunch(false, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("other flags do not matter", OutGate.freshLaunch(false, Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test fun c33_aSpentIntentCarriesNothing() {
        assertTrue(OutGate.carries(OutActions.RECORD, hasData = false))
        assertTrue("an NFC tag's data", OutGate.carries(null, hasData = true))
        assertFalse("the launcher", OutGate.carries(Intent.ACTION_MAIN, hasData = false))
        assertFalse(OutGate.carries(null, hasData = false))
    }

    // ------------------------------------------------------------ C-36 find my band

    @Test fun c36_aFixIsWhereThePhoneIsOnlyWhenFresh() {
        assertFalse("no fix", BandSpot.fresh(null))
        assertTrue(BandSpot.fresh(0))
        assertTrue(BandSpot.fresh(60))
        assertFalse("the morning's position, GPS off since", BandSpot.fresh(61))
        assertFalse(BandSpot.fresh(-1))
    }

    @Test fun c36_theLineNamesTheSpotsOwnTimeAndNeverMeasuresFromAStalePlace() {
        val z = ZoneId.of("Asia/Kolkata")
        fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 15, h, m).atZone(z).toInstant().toEpochMilli()
        val home = Triple(at(9, 5), 12.9716, 77.5946)
        // the critic's case: linked all day on Today, GPS last on in the morning at home, the band lost at 15:42
        val noFix = BandSpot.line(at(15, 42), home, here = null, zone = z)!!
        assertTrue(noFix, noFix.startsWith("Last linked "))
        assertTrue(noFix, noFix.contains(Fmt.clock(java.time.LocalTime.of(15, 42))))
        assertTrue("the place's own time", noFix.contains("Last place known with it: ") && noFix.contains(Fmt.clock(java.time.LocalTime.of(9, 5))))
        assertFalse("no distance without a fresh fix", noFix.contains("from here"))
        // with a fresh fix 1.1 km away
        val withFix = BandSpot.line(at(15, 42), home, here = 12.9816 to 77.5946, zone = z)!!
        assertTrue(withFix, withFix.contains(" from here"))
        assertFalse(withFix, withFix.contains(" 0 m from here"))
        // the spot taken at the last link: one time only
        val same = BandSpot.line(at(15, 42), Triple(at(15, 41), 12.9716, 77.5946), null, z)!!
        assertFalse(same, same.contains("Last place known"))
        // an older build kept only the spot
        assertNotNull(BandSpot.line(null, home, null, z))
        assertNull("never linked", BandSpot.line(null, null, null, z))
    }

    // ------------------------------------------------------------ C-37 screen on only where the user watches

    @Test fun c37_theScreenIsNotKeptOnThroughTheBedTests() {
        assertFalse("falling asleep: phone on the bed", ScreenUse.keepsScreenOn("test:asleep"))
        assertFalse("wind-down: phone on the bed (its words keep the screen on by themselves)", ScreenUse.keepsScreenOn("test:winddown"))
        assertFalse("stand-ups through the day: a switch for the whole day", ScreenUse.keepsScreenOn("test:standday"))
        // round 7 C-161: a watched test holds the screen while it runs (no longer by the route alone)
        assertTrue("the breathing coach draws the pace the user follows", ScreenUse.keepsScreenOn("test:breathe", object : LabRun { override val kind = "breathe" }, running = true))
        assertTrue(ScreenUse.keepsScreenOn("test:walk", object : LabRun { override val kind = "walk" }, running = true))
        assertTrue(ScreenUse.keepsScreenOn("live"))
        assertTrue(ScreenUse.keepsScreenOn("record", recording = true))
        assertFalse(ScreenUse.keepsScreenOn("Today"))
    }

    // ------------------------------------------------------------ C-39 the one-time move never loses a recording

    @Test fun c39_aTargetAlreadyThereNeverDeletesADifferentSource() {
        val ext = tmp.newFolder("ext"); val rec = tmp.newFolder("rec")
        val src = File(ext, "airlive-20261201-0700.csv").apply { writeText("time_utc,bpm\n1,60\n2,61\n") }
        // an older build's copy straight to the final name, cut off half way
        File(rec, src.name).writeText("time_utc,bpm\n")
        val got = AppFiles.moveTo(src, File(rec, src.name))
        assertEquals("kept under a free name", File(rec, "airlive-20261201-0700-2.csv").absolutePath, got?.absolutePath)
        assertEquals("time_utc,bpm\n1,60\n2,61\n", got!!.readText())
        assertEquals("the partial copy is left as it was", "time_utc,bpm\n", File(rec, src.name).readText())
        assertFalse(src.exists())
    }

    @Test fun c39_aFinishedMoveWhoseSourceWasNotDeletedEndsCleanly() {
        val ext = tmp.newFolder("ext"); val rec = tmp.newFolder("rec")
        val src = File(ext, "airlive-x.csv").apply { writeText("abc") }
        File(rec, src.name).writeText("abc")
        assertEquals(File(rec, src.name).absolutePath, AppFiles.moveTo(src, File(rec, src.name))?.absolutePath)
        assertFalse(src.exists())
        assertEquals(1, rec.list()!!.size)
    }

    @Test fun c39_aMissingSourceMovesNothing() {
        val rec = tmp.newFolder("rec")
        assertNull(AppFiles.moveTo(File(rec, "gone.csv"), File(rec, "to.csv")))
    }

    @Test fun c39_theMoverLeavesTheLogOfARecordingBeingPickedUp() {
        val ext = tmp.newFolder("ext"); val files = tmp.newFolder("files")
        val busy = File(ext, "airlive-20261201-0700.csv").apply { writeText("time_utc,bpm\n") }
        File(ext, "airlive-20261130-0700.csv").writeText("time_utc,bpm\n")
        val (moved, _) = AppFiles.moveOut(ext, File(files, "rec"), File(files, "export"), setOf(busy.absolutePath))
        assertEquals(1, moved)
        assertTrue("still where the recorder appends", busy.exists())
        assertTrue(File(files, "rec/airlive-20261130-0700.csv").exists())
    }

    // ------------------------------------------------------------ C-47 the Health Connect sheet after Setup

    @Test fun c47_setupAnsweredHealthConnectSoTheSheetNeverPopsAfterIt() {
        // every sheet counts as the ask (Setup's own step, its Turn on, a card's)
        assertTrue(HcAutoAsk.marks(sheet = true, wasSeen = false, seenNow = false))
        // Setup finishing (Health Connect declined, skipped or left out) counts too
        assertTrue(HcAutoAsk.marks(sheet = false, wasSeen = false, seenNow = true))
        assertFalse("any other Setup change", HcAutoAsk.marks(sheet = false, wasSeen = true, seenNow = true))
        assertFalse(HcAutoAsk.marks(sheet = false, wasSeen = false, seenNow = false))
        assertFalse("asked", HcAutoAsk.pops(asked = true, onScreen = true, setupSeen = true))
        assertFalse("never over Setup (C-22)", HcAutoAsk.pops(asked = false, onScreen = true, setupSeen = false))
        assertFalse("not with the app closed", HcAutoAsk.pops(asked = false, onScreen = false, setupSeen = true))
        assertTrue("a Setup done in a build before this rule, never asked", HcAutoAsk.pops(asked = false, onScreen = true, setupSeen = true))
    }

    // ------------------------------------------------------------ C-50 (a) the nightly backup

    @Test fun c50a_signedOutOrEndedStopsTheNightlyJobButAnOfflineNightDoesNot() {
        assertTrue(BackupGate.cancels(CloudError.SignedOut))
        assertTrue(BackupGate.cancels(CloudError.NotSetUp))
        assertTrue("Google ended the 7-day sign-in", BackupGate.cancels(CloudError.Ended))
        assertFalse(BackupGate.cancels(CloudError.Offline))
        assertFalse(BackupGate.cancels(CloudError.Timeout))
        assertFalse(BackupGate.cancels(CloudError.SignIn))
        assertFalse(BackupGate.cancels(null))
    }

    // ------------------------------------------------------------ C-50 (b) a secret the key store did not keep

    @Test fun c50b_aNewSecretTheKeyStoreRefusedIsNotShownAsMade() {
        val refusing = object : PushKeep {
            val m = PushKeep.Mem()
            override fun get(k: String): String? = m.get(k)
            override fun put(k: String, v: String?) { if (k != Push.K_SECRET) m.put(k, v) } // sealing fails: nothing kept
        }
        try {
            PushPart.useKeep(refusing)
            Out.cmd(OutCmd.Push(PushCmd.NewSecret))
            val u = Out.state.push
            assertTrue("said on screen", u.secretNotKept)
            assertNull("no last 4 of a secret that does not exist", u.secretTail)
            assertNull("never shown whole", u.secretOnce)
            val ok = PushKeep.Mem()
            PushPart.useKeep(ok)
            Out.cmd(OutCmd.Push(PushCmd.NewSecret))
            val v = Out.state.push
            assertFalse(v.secretNotKept)
            assertEquals(ok.get(Push.K_SECRET)!!.takeLast(4), v.secretTail)
            assertEquals(ok.get(Push.K_SECRET), v.secretOnce)
        } finally {
            Out.cmd(OutCmd.Push(PushCmd.Copied))
            PushPart.useKeep(PushKeep.Mem())
        }
        assertTrue(Push.kept("ab", "ab"))
        assertFalse(Push.kept("ab", null))
        assertFalse("the old one still stands", Push.kept("ab", "cd"))
    }

    // ------------------------------------------------------------ C-50 (d) shortcut ids, (e) share copies

    @Test fun c50d_theShortcutsNeverReuseARemovedStaticId() {
        val old = setOf("record", "session", "breathe", "mark")
        assertEquals(4, OutGate.SHORTCUT_IDS.toSet().size)
        assertTrue(OutGate.SHORTCUT_IDS.none { it in old })
    }

    @Test fun c50e_aShareCopyStaysForThirtyMinutes() {
        assertEquals(30 * 60_000L, AppFiles.SHARE_KEEP_MS)
        val dir = tmp.newFolder("share")
        val now = System.currentTimeMillis()
        val fresh = File(dir, "route.gpx").apply { writeText("<gpx/>"); setLastModified(now - 5 * 60_000L) }
        val old = File(dir, "poster.png").apply { writeText("x"); setLastModified(now - 31 * 60_000L) }
        AppFiles.sweep(dir, now - AppFiles.SHARE_KEEP_MS) // what the sheet's close (and the next start) sweeps
        assertTrue("a slow chat pick or a queued upload still finds it", fresh.exists())
        assertFalse(old.exists())
    }
}
