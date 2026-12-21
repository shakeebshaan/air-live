package app.small.airlive

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** 4.14 fork A: Z1 (the sealed records, the stores through SafeIo, the rewrite, a lost key) and W4 (the file, the merge rules). Made-up values only. */
class SafeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 20)
    private val keyA = GcmKey.soft(ByteArray(32) { it.toByte() })
    private val keyB = GcmKey.soft(ByteArray(32) { (100 + it).toByte() })
    private val pw = "made-up pass 1".toCharArray()

    @After fun plainAgain() = SafeIo.reset()

    private fun on(k: GcmKey = keyA) = SafeIo.setUp(k, true)
    private fun noon(d: LocalDate): Long = d.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun mins(d: LocalDate, base: Int): Minutes {
        val n = 1440
        val hr = IntArray(n) { if (it % 3 == 0) 0 else base + it % 20 }
        return Minutes(d, hr, IntArray(n) { it % 7 }, IntArray(n) { if (hr[it] == 0) 0 else hr[it] - 2 }, IntArray(n) { if (hr[it] == 0) 0 else hr[it] + 3 }, IntArray(n) { if (hr[it] > 0) 2 else 0 })
    }

    /** Every file under [root] (but the restore's staging) with its bytes. */
    private fun snapshot(root: File): Map<String, List<Byte>> = root.walkTopDown().filter { it.isFile }
        .associate { SafeInventory.rel(root, it) to it.readBytes().toList() }

    /** A made-up phone's folder: day lines, minutes, lanes, live seconds, live HRV, notes and rollups. */
    private fun fill(root: File, days: IntRange, steps: Int = 1000, notes: List<Long> = listOf(1000L, 2000L)) {
        val a = Archive(File(root, "history"))
        for (i in days) a.put(DayRec(today.minusDays(i.toLong()), steps = steps + i, rest = 58.0, hrv = 40.0 + i % 5))
        a.save()
        for (i in days.first..minOf(days.last, days.first + 3)) a.putMinutes(mins(today.minusDays(i.toLong()), 60 + i))
        SafeLive.drop(a)
        LaneStore(File(root, "history/lanes")).put(today.minusDays(days.first.toLong() + 1), LaneStore.Part(kcalHour = FloatArray(24) { it * 1.5f }, floors = IntArray(1440) { if (it % 100 == 0) 1 else 0 }))
        val lh = LiveHeartStore(File(root, "liveheart"), zone)
        val d = today.minusDays(days.first.toLong() + 1)
        for (s in 0 until 600) lh.onBpm(noon(d) + s * 1000L, 70 + s % 30)
        lh.flush()
        val hrv = LiveHrvStore(File(root, "livehrv"), zone)
        for (k in 0 until 80) hrv.onRr(noon(d) + k * 1000L, listOf(800 + k % 7, 810 - k % 5))
        hrv.flush()
        val ns = NoteStore(File(root, "notes.csv"))
        notes.forEach { ns.put(HrNote(it, NoteKind.COFFEE, "made-up $it")) }
        SafeLive.drop(ns)
        File(root, "history/rollups.csv").writeText("steps,MONTH,2026-03-01,20,160000.0,4000.0,12000.0\nsteps,WEEK,2026-03-16,5,40000.0,6000.0,9000.0\n")
    }

    // ------------------------------------------------------------ the record format

    @Test fun recordsSealOpenAndEachHasItsOwnIv() {
        val data = ByteArray(200_000) { (it * 7 + it / 300).toByte() }
        val b = SafeRec.whole(keyA, data)
        assertTrue(SafeRec.isSealed(b))
        val o = SafeRec.open(keyA, b)
        assertArrayEquals(data, o.data)
        assertEquals(4, o.ok) // 200,000 bytes in 64 KB records
        assertEquals(0, o.bad)
        val iv1 = b.copyOfRange(5, 17)
        val iv2 = b.copyOfRange(SafeRec.HEAD + SafeRec.TAG + 1 + 65_536 + 5, SafeRec.HEAD + SafeRec.TAG + 1 + 65_536 + 17)
        assertFalse(iv1.contentEquals(iv2))
        // the same bytes sealed twice differ (a new IV each time)
        assertFalse(SafeRec.whole(keyA, data).contentEquals(b))
    }

    @Test fun plainStoreFilesNeverStartWithTheMark() {
        val root = tmp.newFolder("plain")
        fill(root, 0..5)
        val files = SafeInventory.files(root)
        assertEquals(1 + 1 + 1 + 4 + 1 + 1 + 1 + 2, files.size) // + the live stores' day starts (C-38, starts.csv)
        for (f in files) assertFalse(f.name, SafeIo.sealed(f))
        // the live seconds hold 0 or 25-250 bpm: never 0xFF, the mark's first byte
        assertTrue(LiveHeartStore.MAX_BPM < 0xFF)
    }

    @Test fun aChangedByteLosesOnePartNotTheFile() {
        val data = ByteArray(3 * 65_536) { (it % 251).toByte() }
        val b = SafeRec.whole(keyA, data)
        val second = SafeRec.HEAD + SafeRec.TAG + 1 + 65_536
        b[second + SafeRec.HEAD + 100] = (b[second + SafeRec.HEAD + 100].toInt() xor 1).toByte()
        val o = SafeRec.open(keyA, b)
        assertEquals(2, o.ok)
        assertEquals(1, o.bad)
        assertArrayEquals(data.copyOfRange(0, 65_536) + data.copyOfRange(2 * 65_536, 3 * 65_536), o.data)
    }

    @Test fun anotherKeyOpensNothing() {
        val f = tmp.newFile("x.bin")
        on(keyA)
        SafeIo.write(f, "made-up day line".toByteArray())
        SafeIo.setUp(keyB, false)
        try { SafeIo.read(f); fail("read with the wrong key") } catch (_: SafeLocked) {}
        SafeIo.setUp(null, false)
        try { SafeIo.read(f); fail("read with no key") } catch (_: SafeLocked) {}
    }

    @Test fun aCutShortTailIsSkippedAndLaterRecordsStillRead() {
        val f = tmp.newFile("live.bin")
        on()
        val full = ByteArray(100)
        fun put(off: Int, v: Int) { full[off] = v.toByte(); SafeIo.patch(f, off, byteArrayOf(v.toByte())) { full } }
        put(3, 61); put(4, 62)
        val len = f.length()
        put(5, 63)
        // the last record cut short (a kill mid-write)
        java.io.RandomAccessFile(f, "rw").use { it.setLength(f.length() - 7) }
        assertTrue(f.length() > len)
        put(6, 64)
        val got = SafeIo.read(f)!!
        assertEquals(61, got[3].toInt()); assertEquals(62, got[4].toInt()); assertEquals(0, got[5].toInt()); assertEquals(64, got[6].toInt())
    }

    @Test fun linesReadLikeFileReadLines() {
        val f = tmp.newFile("t.txt")
        for (t in listOf("a\nb\n", "a\r\nb", "\n\nc\n", "", "one")) {
            f.writeText(t)
            assertEquals(t, f.readLines(), SafeIo.lines(f))
        }
        assertNull(SafeIo.lines(File(tmp.root, "none.txt")))
    }

    // ------------------------------------------------------------ Z1 off: the same bytes as before

    private fun legacyMinutes(m: Minutes, f: File) {
        f.parentFile?.mkdirs()
        val t = File(f.path + ".tmp")
        DataOutputStream(java.util.zip.GZIPOutputStream(t.outputStream().buffered())).use { o ->
            o.writeInt(if (m.n != null) 3 else 2)
            o.writeInt(m.size)
            for (v in m.hr) o.writeByte(v.coerceIn(0, 255))
            for (i in 0 until m.size) o.writeByte((m.lo?.get(i) ?: m.hr[i]).coerceIn(0, 255))
            for (i in 0 until m.size) o.writeByte((m.hi?.get(i) ?: m.hr[i]).coerceIn(0, 255))
            for (v in m.steps) o.writeShort(v.coerceIn(0, 65_535))
            m.n?.forEach { o.writeByte(it.coerceIn(0, 255)) }
        }
        if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
    }

    @Test fun z1OffWritesTheSameBytesAsBefore() {
        val root = tmp.newFolder("same")
        // minutes
        val m = mins(today, 64)
        val f1 = File(root, "new.bin"); val f2 = File(root, "old.bin")
        m.write(f1); legacyMinutes(m, f2)
        assertArrayEquals(f2.readBytes(), f1.readBytes())
        val m2 = Minutes(today, m.hr, m.steps, m.lo, m.hi) // format 2
        m2.write(f1); legacyMinutes(m2, f2)
        assertArrayEquals(f2.readBytes(), f1.readBytes())
        // day lines
        val a = Archive(File(root, "history"))
        val recs = (0..9).map { DayRec(today.minusDays(it.toLong()), steps = 4000 + it, rest = 57.25, night = Sleep(Instant.ofEpochSecond(1_000_000L + it), Instant.ofEpochSecond(1_030_000L + it), 400, 60, 250, 80, 10)) }
        recs.forEach { a.put(it) }
        a.save()
        SafeLive.drop(a)
        assertEquals(DayRec.HEADER + "\n" + recs.sortedBy { it.date }.joinToString("") { it.line() + "\n" }, File(root, "history/days.csv").readText())
        // notes
        val ns = NoteStore(File(root, "notes.csv"))
        val notes = listOf(HrNote(5, NoteKind.MEAL), HrNote(3, NoteKind.CUSTOM, "made-up words, with a comma"))
        notes.forEach { ns.put(it) }
        SafeLive.drop(ns)
        assertEquals(notes.sortedBy { it.atMs }.joinToString("") { it.line() + "\n" }, File(root, "notes.csv").readText())
        // lanes
        val part = LaneStore.Part(kcalHour = FloatArray(24) { if (it == 3) Float.NaN else it * 2.5f }, floors = IntArray(1440) { if (it % 200 == 0) 2 else 0 })
        LaneStore(File(root, "lanes")).put(today, part)
        assertEquals(LaneStore.lines(part).joinToString("\n"), File(root, "lanes/$today.txt").readText())
        // live HRV: plain lines "bin:sum:count"
        val hrv = LiveHrvStore(File(root, "livehrv"), zone)
        for (k in 0 until 60) hrv.onRr(noon(today) + k * 1000L, listOf(800 + k % 9))
        hrv.flush()
        val t = File(root, "livehrv/$today.txt").readText()
        assertTrue(t, Regex("""(\d+:\d+\.\d:\d+\n)+""").matches(t))
        // live seconds: written in place, a span at a time, as RandomAccessFile did
        val lh = LiveHeartStore(File(root, "liveheart"), zone)
        val expect = ByteArray(43_210 + 1)
        for (s in listOf(43_200, 43_201, 43_205)) { lh.onBpm(noon(today) + (s - 43_200) * 1000L, 70 + s % 10); expect[s] = (70 + s % 10).toByte() }
        lh.flush()
        assertArrayEquals(expect.copyOf(43_206), File(root, "liveheart/$today.bin").readBytes())
        lh.onBpm(noon(today) + 10_000L, 99); expect[43_210] = 99
        lh.flush()
        assertArrayEquals(expect, File(root, "liveheart/$today.bin").readBytes())
        // rollups: read and written back unchanged
        val r = File(root, "history/rollups.csv")
        val text = "hrv,WEEK,2026-03-16,5,201.0,38.0,42.5\nsteps,MONTH,2026-03-01,20,160000.0,4000.0,12000.0\n"
        r.writeText(text)
        val rs = RollupStore(File(root, "history"))
        rs.load(); rs.save()
        assertEquals(text, r.readText())
        for (f in SafeInventory.files(root)) assertFalse(f.name, SafeIo.sealed(f))
    }

    // ------------------------------------------------------------ Z1 on: every store through sealed files

    @Test fun z1OnStoresReadBackAndNoPlainTextIsLeft() {
        on()
        val root = tmp.newFolder("sealed")
        fill(root, 0..9)
        val files = SafeInventory.files(root)
        assertEquals(1 + 1 + 1 + 4 + 1 + 1 + 1 + 2, files.size) // + the live stores' day starts (C-38, starts.csv)
        for (f in files.filter { it.name != "rollups.csv" }) assertTrue(f.name, SafeIo.sealed(f))
        assertFalse(String(File(root, "history/days.csv").readBytes(), Charsets.ISO_8859_1).contains("2026-03"))
        assertFalse(String(File(root, "notes.csv").readBytes(), Charsets.ISO_8859_1).contains("COFFEE"))
        // fresh stores read it all back
        val a = Archive(File(root, "history")).also { it.load() }
        SafeLive.drop(a)
        assertEquals(10, a.days().size)
        assertEquals(1009, a.day(today.minusDays(9))!!.steps)
        assertArrayEquals(mins(today.minusDays(2), 62).hr, a.minutes(today.minusDays(2))!!.hr)
        val ns = NoteStore(File(root, "notes.csv")); SafeLive.drop(ns)
        assertEquals(listOf(1000L, 2000L), ns.all().map { it.atMs })
        val d = today.minusDays(1)
        assertEquals(24, LaneStore(File(root, "history/lanes")).get(d)!!.kcalHour!!.size)
        val secs = LiveHeartStore(File(root, "liveheart"), zone).seconds(d)!!
        assertEquals(70, secs[43_200].toInt()); assertEquals(70 + 599 % 30, secs[43_799].toInt())
        assertNotNull(LiveHrvStore(File(root, "livehrv"), zone).rmssd(d))
    }

    @Test fun liveSecondsAddOnePatchRecordAMinute() {
        on()
        val root = tmp.newFolder("patch")
        val lh = LiveHeartStore(File(root, "liveheart"), zone)
        for (s in 0 until 60) lh.onBpm(noon(today) + s * 1000L, 80)
        lh.flush()
        val f = File(root, "liveheart/$today.bin")
        val first = f.length()
        assertEquals((SafeRec.HEAD + SafeRec.TAG + 5 + 60).toLong(), first)
        for (s in 60 until 120) lh.onBpm(noon(today) + s * 1000L, 90)
        lh.flush()
        assertEquals(first + SafeRec.HEAD + SafeRec.TAG + 5 + 60, f.length())
        val back = LiveHeartStore(File(root, "liveheart"), zone).seconds(today)!!
        assertEquals(80, back[43_200].toInt()); assertEquals(90, back[43_319].toInt()); assertEquals(0, back[43_320].toInt())
    }

    @Test fun switchingOnEncryptsResumablyAndOffGivesTheSameBytesBack() {
        val root = tmp.newFolder("move")
        fill(root, 0..20)
        val before = snapshot(root)
        on()
        var n = 0
        val s1 = SafeMove.run(root, true, { n++ < 3 })
        assertEquals(3, s1.done)
        val files = SafeInventory.files(root)
        assertEquals(3, files.count { SafeIo.sealed(it) })
        // a folder half way reads whole
        val a = Archive(File(root, "history")).also { it.load() }; SafeLive.drop(a)
        assertEquals(21, a.days().size)
        assertEquals(62, a.minutes(today.minusDays(1))!!.hr[1])
        val s2 = SafeMove.run(root, true)
        assertEquals(files.size - 3, s2.total)
        assertTrue(SafeInventory.files(root).all { SafeIo.sealed(it) })
        assertTrue(SafeInventory.count(root).all { it.sealed == it.files })
        // a kill left a .z1tmp: cleaned up at the next run
        File(root, "history/days.csv.z1tmp").writeText("left over")
        SafeIo.setUp(keyA, false)
        SafeMove.run(root, false)
        assertFalse(File(root, "history/days.csv.z1tmp").exists())
        assertEquals(before, snapshot(root))
    }

    @Test fun anEncryptedFileIsNeverWrittenOverWithoutTheKey() {
        val root = tmp.newFolder("guard")
        on()
        fill(root, 0..3)
        val before = snapshot(root)
        SafeIo.setUp(null, false)
        val a = Archive(File(root, "history")); SafeLive.drop(a)
        a.load()
        assertEquals(0, a.days().size) // cannot be read
        a.put(DayRec(today.plusDays(1), steps = 1))
        a.save() // refused: the day lines stay as they were
        NoteStore(File(root, "notes.csv")).also { SafeLive.drop(it) }.put(HrNote(9, NoteKind.MEAL))
        assertEquals(before, snapshot(root))
    }

    @Test fun aLostKeySetsAsideOnlyTheEncryptedFiles() {
        val root = tmp.newFolder("lost")
        fill(root, 0..3)
        on()
        SafeIo.convert(File(root, "history/days.csv"), true)
        SafeIo.convert(File(root, "notes.csv"), true)
        SafeIo.setUp(null, false)
        val aside = File(root, "safe/unreadable")
        val (n, b) = SafeMove.setAside(root, aside)
        assertEquals(2, n)
        assertTrue(b > 0)
        assertFalse(File(root, "history/days.csv").exists())
        assertTrue(File(aside, "history/days.csv").isFile)
        assertTrue(File(aside, "notes.csv").isFile)
        assertTrue(File(root, "history/min/$today.bin").isFile)
        // the app carries on: a new day line is written plain
        val a = Archive(File(root, "history")); SafeLive.drop(a)
        a.put(DayRec(today, steps = 5)); a.save()
        assertFalse(SafeIo.sealed(File(root, "history/days.csv")))
    }

    @Test fun theStartDecides() {
        val K = SafeMove.KeyFound.entries
        assertEquals(Z1Phase.ENCRYPTING, SafeMove.decide(true, K[0], 3, 2))
        assertEquals(Z1Phase.ON, SafeMove.decide(true, SafeMove.KeyFound.OK, 5, 0))
        assertEquals(Z1Phase.DECRYPTING, SafeMove.decide(false, SafeMove.KeyFound.OK, 5, 0))
        assertEquals(Z1Phase.OFF, SafeMove.decide(false, SafeMove.KeyFound.OK, 0, 5))
        assertEquals(Z1Phase.LOST, SafeMove.decide(true, SafeMove.KeyFound.NONE, 5, 0))
        assertEquals(Z1Phase.LOST, SafeMove.decide(false, SafeMove.KeyFound.BROKEN, 1, 9))
        assertEquals(Z1Phase.OFF, SafeMove.decide(true, SafeMove.KeyFound.NONE, 0, 9))
        assertEquals(Z1Phase.ON, SafeMove.decide(true, SafeMove.KeyFound.UNREACHABLE, 5, 0))
        assertTrue(SafeMove.strongBoxQuick(40))
        assertFalse(SafeMove.strongBoxQuick(800))
    }

    // ------------------------------------------------------------ W4: the file

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun pbkdf2MatchesTheJdk() {
        val salt = ByteArray(16) { (it * 13).toByte() }
        for (p in listOf("made-up pass 1", "password", "longer made-up phrase with spaces")) {
            val jdk = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(p.toCharArray(), salt, 1000, 256)).encoded
            assertArrayEquals(jdk, SafeFile.pbkdf2(p.toByteArray(), salt, 1000, 32))
        }
    }

    @Test fun pbkdf2MatchesRfc7914() {
        // RFC 7914 section 11: PBKDF2-HMAC-SHA256, P = "passwd", S = "salt", c = 1, dkLen = 64
        val want = hex("55 ac 04 6e 56 e3 08 9f ec 16 91 c2 25 44 b6 05 f9 41 85 21 6d de 04 65 e6 8b 9d 57 c2 0d ac bc " +
            "49 ca 9c cc f1 79 b6 45 99 16 64 b3 9d 77 ef 31 7c 71 b8 45 b1 e3 0b d5 09 11 20 41 d3 a1 97 83")
        assertArrayEquals(want, SafeFile.pbkdf2("passwd".toByteArray(), "salt".toByteArray(), 1, 64))
    }

    private fun backup(root: File, rounds: Int = 1000, chunk: Int = SafeFile.CHUNK, password: CharArray = pw): ByteArray {
        val o = ByteArrayOutputStream()
        SafeBackup.write(root, o, password, Instant.parse("2026-03-20T10:00:00Z"), zone, rounds, chunk)
        return o.toByteArray()
    }

    private fun names(file: ByteArray, password: CharArray = pw): List<String> {
        val z = ZipInputStream(SafeFile.opener(ByteArrayInputStream(file), password))
        return generateSequence { z.nextEntry?.name }.toList()
    }

    @Test fun aFileMadeWithTheDefaultsHasAtLeast310000Rounds() {
        val root = tmp.newFolder("rounds")
        fill(root, 0..2)
        val o = ByteArrayOutputStream()
        SafeBackup.write(root, o, pw, Instant.parse("2026-03-20T10:00:00Z"), zone)
        val b = o.toByteArray()
        assertTrue(SafeFile.rounds(b) >= 310_000)
        assertTrue(names(b).contains("history/days.csv"))
        try { SafeBackup.write(root, ByteArrayOutputStream(), "short".toCharArray(), Instant.EPOCH, zone, 1000); fail("a short password") } catch (e: BackupError) { assertEquals(BackupError.Kind.SHORT_PASSWORD, e.kind) }
    }

    @Test fun noSecretEverGoesIn() {
        val root = tmp.newFolder("secrets")
        fill(root, 0..2)
        for ((p, t) in listOf("ai/groq.txt" to "made-up key", "cloud/token.json" to "{}", "push/secret.txt" to "x", "records/api_key.txt" to "x",
            "shared_prefs/outside.xml" to "<map/>", "outside/live.txt" to "1", "records/bp.csv" to "1,120,80\n", "strap/pair.txt" to "00:11:22:33:44:55")) {
            File(root, p).apply { parentFile?.mkdirs() }.writeText(t)
        }
        val n = names(backup(root))
        assertTrue(n.contains("parts/records/bp.csv"))
        for (bad in listOf("groq", "token", "secret", "api_key", "shared_prefs", "outside", "strap", "ai/", "cloud/", "push/")) assertTrue(bad, n.none { it.contains(bad) })
    }

    @Test fun aWrongPasswordOrADamagedFileWritesNothing() {
        val src = tmp.newFolder("src"); fill(src, 0..30)
        val phone = tmp.newFolder("phone"); fill(phone, 25..40, steps = 5000)
        val file = backup(src, chunk = 512)
        assertTrue("several parts", file.size > SafeFile.HEAD + 3 * (4 + 512 + 16))
        val before = snapshot(phone)
        val stage = File(phone, "safe/restore/new")
        fun expect(kind: BackupError.Kind, b: ByteArray, p: CharArray = pw) {
            try { SafeRestore.stage(ByteArrayInputStream(b), p, stage); fail(kind.name) } catch (e: BackupError) { assertEquals(kind, e.kind) }
            assertFalse(stage.exists())
            assertEquals(before, snapshot(phone))
        }
        expect(BackupError.Kind.PASSWORD, file, "wrong pass 99".toCharArray())
        expect(BackupError.Kind.NOT_OURS, "PK made-up zip".toByteArray() + ByteArray(60))
        expect(BackupError.Kind.DAMAGED, file.copyOf(file.size - 100))
        val flipped = file.copyOf(); val at = SafeFile.HEAD + 4 + (512 + 16) + 4 + 50
        flipped[at] = (flipped[at].toInt() xor 0x10).toByte()
        expect(BackupError.Kind.DAMAGED, flipped)
        // the last part dropped whole (the part before it was not sealed as the last)
        var p = SafeFile.HEAD; var lastStart = p
        while (p < file.size) { lastStart = p; p += 4 + ByteBuffer.wrap(file, p, 4).int }
        assertEquals(file.size, p)
        expect(BackupError.Kind.DAMAGED, file.copyOf(lastStart))
        val newer = file.copyOf(); newer[8] = 9
        expect(BackupError.Kind.NEWER, newer)
    }

    @Test fun namesOutsideTheAppsFoldersAreRefused() {
        for (n in listOf("../x", "/etc/x", "history/min/../../x.bin", "parts/ai/key.txt", "parts/records/../../x", "parts/records", "parts/cloud/a.txt",
            "parts/records/api_key.txt", "shared_prefs/a.xml", "history/min/x.bin", "tracks/../a.csv", "parts\\records\\a.csv")) assertFalse(n, SafeRestore.allowed(n))
        for (n in listOf("parts/records/bp.csv", "history/min/2026-01-01.bin", "liveheart/2026-01-01.bin", "tracks/1733000000000.csv", "trails/2026-01-01.hpa", "notes.csv"))
            assertTrue(n, SafeRestore.allowed(n))
    }

    // ------------------------------------------------------------ W4: the merge rules

    /** The made-up phone that made the file (days 1 to 15 of March) and the phone it is read into (10 to 20 March). */
    private fun twoPhones(): Pair<File, File> {
        val a = tmp.newFolder()
        val arch = Archive(File(a, "history"))
        for (d in 1..15) arch.put(DayRec(LocalDate.of(2026, 3, d), steps = 1000 + d, rest = 60.0))
        arch.save()
        for (d in 10..15) arch.putMinutes(mins(LocalDate.of(2026, 3, d), 60 + d))
        SafeLive.drop(arch)
        LaneStore(File(a, "history/lanes")).put(LocalDate.of(2026, 3, 12), LaneStore.Part(kcalHour = FloatArray(24) { 3f }))
        for (d in listOf(14, 20)) {
            val lh = LiveHeartStore(File(a, "liveheart"), zone)
            for (s in 0 until 30) lh.onBpm(noon(LocalDate.of(2026, 3, d)) + s * 1000L, 77)
            lh.flush()
        }
        val hrv = LiveHrvStore(File(a, "livehrv"), zone)
        for (k in 0 until 50) hrv.onRr(noon(LocalDate.of(2026, 3, 14)) + k * 1000L, listOf(820))
        hrv.flush()
        val ns = NoteStore(File(a, "notes.csv")); SafeLive.drop(ns)
        ns.put(HrNote(1000, NoteKind.COFFEE)); ns.put(HrNote(2000, NoteKind.CUSTOM, "made-up from the file"))
        File(a, "daynotes").mkdirs()
        File(a, "daynotes/notes.csv").writeText("2026-03-12,5000,made-up one\n2026-03-13,6000,made-up two\n")
        File(a, "tracks").mkdirs()
        File(a, "tracks/index.csv").writeText(SessionMeta(1_772_000_000_000, 1_772_000_900_000, 2500.0, 3).line() + "\n" + SessionMeta(1_772_100_000_000, 1_772_100_600_000, 1500.0, 2).line() + "\n")
        File(a, "tracks/1772000000000.csv").writeText("1772000000000,1.0,2.0,5,0,0,90\n")
        File(a, "tracks/1772100000000.csv").writeText("1772100000000,1.0,2.0,5,0,0,95\n")
        File(a, "trails").mkdirs()
        for (e in listOf("csv", "mode", "hpa")) File(a, "trails/2026-03-11.$e").writeText("made-up $e\n")
        File(a, "records").mkdirs(); File(a, "records/bp.csv").writeText("from the file\n")
        File(a, "exp").mkdirs(); File(a, "exp/runs.csv").writeText("made-up run\n")

        val b = tmp.newFolder()
        val pa = Archive(File(b, "history"))
        for (d in 10..20) pa.put(DayRec(LocalDate.of(2026, 3, d), steps = 5000 + d, rest = 55.0))
        pa.save()
        pa.putMinutes(mins(LocalDate.of(2026, 3, 12), 99))
        SafeLive.drop(pa)
        val pn = NoteStore(File(b, "notes.csv")); SafeLive.drop(pn)
        pn.put(HrNote(2000, NoteKind.CUSTOM, "made-up on the phone")); pn.put(HrNote(3000, NoteKind.MEAL))
        File(b, "daynotes").mkdirs(); File(b, "daynotes/notes.csv").writeText("2026-03-13,6000,phone two\n")
        File(b, "tracks").mkdirs(); File(b, "tracks/index.csv").writeText(SessionMeta(1_772_000_000_000, 1_772_000_900_000, 2500.0, 3).line() + "\n")
        File(b, "tracks/1772000000000.csv").writeText("phone's own points\n")
        File(b, "records").mkdirs(); File(b, "records/bp.csv").writeText("phone's own\n")
        return a to b
    }

    private fun restore(file: ByteArray, phone: File, hooks: SafeRestore.Hooks = SafeRestore.Hooks(now = 1)): Restored {
        val stage = File(phone, "safe/restore/new")
        val skipped = SafeRestore.stage(ByteArrayInputStream(file), pw, stage)
        return SafeRestore.merge(phone, stage, today, hooks, skipped)
    }

    @Test fun aDayThePhoneHasKeepsItsOwnAndAMissingDayIsAdded() {
        val (a, b) = twoPhones()
        // the app's own archive is open on the phone: the restore adds through it
        val live = Archive(File(b, "history")).also { it.load() }
        val file = backup(a)
        var told: List<SessionMeta> = emptyList()
        var dayNotes: List<DayNote> = emptyList()
        val r = restore(file, b, SafeRestore.Hooks(now = 7, dayNotes = { dayNotes = it }, sessions = { told = it }))
        assertEquals(9, r.days) // 1-9 March
        assertEquals(6, r.daysKept) // 10-15 March stay the phone's
        assertEquals(20, live.days().size)
        assertEquals(5010, live.day(LocalDate.of(2026, 3, 10))!!.steps)
        assertEquals(1001, live.day(LocalDate.of(2026, 3, 1))!!.steps)
        // minutes: 10, 11, 13, 14, 15 added; 12 is the phone's
        assertEquals(99 + 1, live.minutes(LocalDate.of(2026, 3, 12))!!.hr[1])
        assertEquals(72, Minutes.read(File(b, "history/min/2026-03-11.bin"), LocalDate.of(2026, 3, 11))!!.hr[1])
        // 5 minute days + lanes 12 + live seconds 14 (not 20: today) + live HRV 14
        assertEquals(8, r.dayFiles)
        assertFalse(File(b, "liveheart/2026-03-20.bin").exists())
        // notes joined by their time: 1000 added, 2000 stays the phone's
        assertEquals(1, r.notes)
        val notes = NoteStore(File(b, "notes.csv")).also { SafeLive.drop(it) }.all()
        assertEquals(listOf(1000L, 2000L, 3000L), notes.map { it.atMs })
        assertEquals("made-up on the phone", notes[1].text)
        assertEquals(1, r.dayNotes)
        assertEquals(listOf("made-up one", "phone two"), dayNotes.map { it.text })
        // recordings by their start: the second added with its points; the first keeps the phone's points
        assertEquals(1, r.recordings)
        assertEquals(listOf(1_772_100_000_000), told.map { it.start })
        assertEquals(2, File(b, "tracks/index.csv").readLines().mapNotNull(SessionMeta::parse).size)
        assertEquals("phone's own points\n", File(b, "tracks/1772000000000.csv").readText())
        assertTrue(File(b, "tracks/1772100000000.csv").isFile)
        assertEquals(1, r.trails)
        assertTrue(File(b, "trails/2026-03-11.hpa").isFile)
        // the parts: what the phone lacks waits for the next start; what it has stays
        assertEquals(1, r.parts)
        assertFalse(File(b, "exp/runs.csv").exists())
        assertEquals(1, SafeRestore.waiting(b))
        assertEquals(1, SafeRestore.applyWaiting(b))
        assertEquals("made-up run\n", File(b, "exp/runs.csv").readText())
        assertEquals("phone's own\n", File(b, "records/bp.csv").readText())
        assertFalse(File(b, "safe/restore").walkTopDown().any { it.isFile })
        SafeLive.drop(live)
    }

    @Test fun theSameFileTwiceChangesNothing() {
        val (a, b) = twoPhones()
        val file = backup(a)
        val first = restore(file, b)
        assertTrue(first.added > 0)
        val after = snapshot(b)
        val second = restore(file, b)
        assertEquals(0, second.added)
        assertEquals(15, second.daysKept)
        assertEquals(after, snapshot(b))
        SafeRestore.applyWaiting(b)
        val third = restore(file, b)
        assertEquals(0, third.added)
    }

    @Test fun itWorksWithZ1OnOrOffOnEitherPhone() {
        for ((madeOn, readOn) in listOf(true to false, false to true, true to true, false to false)) {
            SafeIo.reset()
            val (a, b) = twoPhones()
            if (madeOn) { on(keyA); SafeMove.run(a, true); assertTrue(SafeIo.sealed(File(a, "history/days.csv"))) }
            val file = backup(a)
            SafeIo.reset()
            if (readOn) { on(keyB); SafeMove.run(b, true) }
            val r = restore(file, b)
            assertEquals("$madeOn $readOn", 9, r.days)
            assertEquals(8, r.dayFiles)
            val f = File(b, "history/min/2026-03-11.bin")
            assertEquals(readOn, SafeIo.sealed(f))
            assertEquals(readOn, SafeIo.sealed(File(b, "history/days.csv")))
            assertEquals(72, Minutes.read(f, LocalDate.of(2026, 3, 11))!!.hr[1])
            val arch = Archive(File(b, "history")).also { it.load() }; SafeLive.drop(arch)
            assertEquals(20, arch.days().size)
            assertEquals(15, restore(file, b).daysKept)
        }
    }

    @Test fun missingRulesByKey() {
        val phone = listOf(1 to "a", 2 to "b")
        val back = listOf(2 to "x", 3 to "c", 3 to "d")
        assertEquals(listOf(3 to "c"), SafeRestore.missing(phone, back) { it.first })
        val d1 = DayRec(today, steps = 1); val d0 = DayRec(today.minusDays(1), steps = 2)
        assertEquals(listOf(d0), SafeRestore.missingDays(setOf(today), listOf(d1, d0, d0.copy(steps = 9))))
    }

    // ------------------------------------------------------------ speed: the 30-day read path, Z1 off and on

    private fun readPath(root: File) {
        val a = Archive(File(root, "history")); SafeLive.drop(a)
        a.load(); a.days(); a.minutesRange(today.minusDays(29), today)
        val lh = LiveHeartStore(File(root, "liveheart"), zone)
        val lanes = LaneStore(File(root, "history/lanes"))
        val hrv = LiveHrvStore(File(root, "livehrv"), zone)
        for (i in 0 until 30) {
            val d = today.minusDays(i.toLong())
            lh.seconds(d); lanes.get(d); hrv.rmssd(d)
        }
        NoteStore(File(root, "notes.csv")).also { SafeLive.drop(it) }.all()
    }

    @Test fun thirtyDayReadPathTimings() {
        val root = tmp.newFolder("speed")
        val a = Archive(File(root, "history")); SafeLive.drop(a)
        for (i in 0 until 400) a.put(DayRec(today.minusDays(i.toLong()), steps = 6000 + i, rest = 57.0, hrv = 41.0, night = Sleep(Instant.ofEpochSecond(1_000_000L * i), Instant.ofEpochSecond(1_000_000L * i + 28_000), 420, 60, 260, 90, 10)))
        a.save()
        val lanes = LaneStore(File(root, "history/lanes"))
        for (i in 0 until 30) {
            val d = today.minusDays(i.toLong())
            a.putMinutes(mins(d, 55 + i))
            lanes.put(d, LaneStore.Part(kcalHour = FloatArray(24) { 60f + it }, floors = IntArray(1440) { if (it % 50 == 0) 1 else 0 }))
            File(root, "liveheart").mkdirs()
            File(root, "liveheart/$d.bin").writeBytes(ByteArray(86_400) { if (it % 5 == 0) 0 else (60 + it % 50).toByte() })
            File(root, "livehrv").mkdirs()
            File(root, "livehrv/$d.txt").writeText((0 until 288).joinToString("") { "$it:${1200 + it}.5:${40 + it % 9}\n" })
        }
        val ns = NoteStore(File(root, "notes.csv")); SafeLive.drop(ns)
        for (k in 0 until 200) ns.put(HrNote(1_000_000L * k, NoteKind.COFFEE))
        // the same data twice: plain, and a copy encrypted; timed in turns so both see the same machine load
        val enc = tmp.newFolder("speed-on")
        root.copyRecursively(enc, overwrite = true)
        on()
        SafeMove.run(enc, true)
        assertTrue(SafeInventory.files(enc).all { SafeIo.sealed(it) })
        assertTrue(SafeInventory.files(root).none { SafeIo.sealed(it) })
        fun ms(f: () -> Unit): Double { val t = System.nanoTime(); f(); return (System.nanoTime() - t) / 1e6 }
        // warm-up: the JVM needs a few thousand AES-GCM calls before its fast path; a phone's crypto is native code
        repeat(25) { readPath(root); readPath(enc) }
        val offs = ArrayList<Double>(); val ons = ArrayList<Double>()
        repeat(15) { offs += ms { readPath(root) }; ons += ms { readPath(enc) } }
        val off = offs.sorted()[7]
        val onMs = ons.sorted()[7]
        val pct = (onMs - off) / off * 100
        // the AES-GCM alone: open every encrypted file's records once (what the read path adds)
        val sealed = SafeInventory.files(enc).map { it.readBytes() }
        val gcm = (0 until 15).map { ms { for (b in sealed) SafeRec.open(keyA, b) } }.sorted()[7]
        val mb = sealed.sumOf { it.size } / 1e6
        println(String.format(java.util.Locale.US, "Z1 30-day read path (400 day lines, 30 days of minutes, lanes, live seconds, live HRV, 200 notes): off %.1f ms, on %.1f ms (%+.0f %%); opening the %.2f MB of records alone %.1f ms", off, onMs, pct, mb, gcm))
        assertTrue("on $onMs ms vs off $off ms", onMs < off * 3 + 50)
    }
}
