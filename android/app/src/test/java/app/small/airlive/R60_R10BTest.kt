package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * Critic round 10: P-130 (the "doses missed" line, and the late card, named doses from before the reminder was on: an
 * item added at 13:00 with an 08:00 time was "missed" at 21:00) and C-181 (the line sent them to Medicines to log doses
 * from an earlier day, which Medicines cannot log). Each fix has its before-and-after pair. Made-up names and times.
 */
class R60_R10BTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d: LocalDate = LocalDate.of(2026, 12, 16)
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** Last evening's reminder run (another item's 21:00). */
    private val lastRun = MedMath.reach(ms(d.minusDays(1), 21))
    private val evening = MedItem(1, "Made-up drops", MedKind.MED, listOf(21 * 60), remind = true)

    // ---------------------------------------------------------------- P-130: never a dose from before the reminder was on

    @Test fun p130AnItemAddedAt1300WithAn0800TimeIsNotMissedAt2100() {
        // added at 13:00 (MedMath.add: its id is that clock time), its reminder on from then
        val iron = MedItem(ms(d, 13), "Made-up iron", MedKind.SUPP, listOf(8 * 60), remind = true)
        val now = ms(d, 21)
        val kept = mapOf(iron.id to ms(d, 13))
        assertTrue("with its kept start: no line", MedMath.missed(listOf(evening, iron), emptyList(), now, zone, lastRun, kept).isEmpty())
        assertTrue("with none kept, its id (the creation time) stands in", MedMath.missed(listOf(evening, iron), emptyList(), now, zone, lastRun).isEmpty())
        assertEquals("the 21:00 card as before", listOf(ms(d, 21)), MedMath.dueNow(listOf(evening, iron), emptyList(), now, zone, lastRun, kept).map { it.due })
        // the next morning its 08:00 is reminded as usual
        assertEquals(listOf(ms(d.plusDays(1), 8)), MedMath.dueNow(listOf(iron), emptyList(), ms(d.plusDays(1), 8, 1), zone, MedMath.reach(now), kept).map { it.due })
    }

    @Test fun p130AReminderSwitchedBackOnAfter5DaysOffNamesNoneOfTheOffDays() {
        // the reminder ran to d-6 (the last run then), was off for 5 days, and was switched on again at 12:00 on d
        val tablet = MedItem(2, "Made-up tablet", MedKind.MED, listOf(8 * 60), remind = true)
        val kept = mapOf(tablet.id to ms(d, 12))
        val since = MedMath.reach(ms(d.minusDays(6), 8))
        val now = ms(d.plusDays(1), 8, 1) // its next alarm
        assertTrue(MedMath.missed(listOf(tablet), emptyList(), now, zone, since, kept).isEmpty())
        assertEquals("the day's own dose: its card", listOf(ms(d.plusDays(1), 8)), MedMath.dueNow(listOf(tablet), emptyList(), now, zone, since, kept).map { it.due })
    }

    @Test fun p130TheLateCardSkipsATimeBeforeTheSwitchToo() {
        // switched on at 08:30: the 08:00 dose that morning is not "30 min late" at 08:30's run
        val tablet = MedItem(2, "Made-up tablet", MedKind.MED, listOf(8 * 60), remind = true)
        assertTrue(MedMath.dueNow(listOf(tablet), emptyList(), ms(d, 8, 31), zone, lastRun, mapOf(tablet.id to ms(d, 8, 30))).isEmpty())
    }

    @Test fun p130OldGoodCasesARealHeldBackDoseOfAnItemRemindedSinceLastWeekStillShows() {
        val tablet = MedItem(2, "Made-up tablet", MedKind.MED, listOf(8 * 60), remind = true)
        val iron = MedItem(ms(d.minusDays(7), 9), "Made-up iron", MedKind.SUPP, listOf(9 * 60), remind = true)
        val kept = mapOf(tablet.id to ms(d.minusDays(7), 9))
        val now = ms(d, 10, 30)
        // the 08:00 held back to 10:30: the line; iron's 09:00 (90 min late): its card
        assertEquals(listOf(ms(d, 8)), MedMath.missed(listOf(tablet, iron), emptyList(), now, zone, lastRun, kept).map { it.due })
        assertEquals(listOf(ms(d, 9)), MedMath.dueNow(listOf(tablet, iron), emptyList(), now, zone, lastRun, kept).map { it.due })
        // 45 min late: the round-8 card
        assertEquals(listOf(ms(d, 8)), MedMath.dueNow(listOf(tablet), emptyList(), ms(d, 8, 45), zone, lastRun, kept).map { it.due })
        // switching ANOTHER item on does not move the reach: the tablet's held-back dose still shows
        val drops = MedItem(3, "Made-up drops", MedKind.MED, listOf(20 * 60), remind = true)
        val edited = kept + (drops.id to ms(d, 10))
        assertEquals(listOf(ms(d, 8)), MedMath.missed(listOf(tablet, iron, drops), emptyList(), now, zone, lastRun, edited).map { it.due })
        // an item with no start known (an id that is no clock time, nothing kept): every planned time counts, as before
        assertEquals(listOf(ms(d, 8)), MedMath.missed(listOf(tablet), emptyList(), now, zone, lastRun).map { it.due })
        assertNull(MedMath.remindFrom(tablet, null, now))
        assertEquals(iron.id, MedMath.remindFrom(iron, null, now))
        assertEquals(ms(d, 12), MedMath.remindFrom(iron, ms(d, 12), now))
        assertEquals("food.remindFrom.2", MedMath.fromKey(2))
    }

    // ---------------------------------------------------------------- C-181: what the line asks for a dose from an earlier day

    private val night = MedItem(4, "Made-up night tablet", MedKind.MED, listOf(23 * 60), remind = true)
    private val tablet = MedItem(2, "Made-up tablet", MedKind.MED, listOf(8 * 60), remind = true)

    @Test fun c181ALast23hDoseNamedTheNextMorningSaysItStaysAsMissed() {
        // the 23:00 alarm held back until 07:00: Medicines cannot log yesterday's dose, so the line no longer asks for it
        val now = ms(d, 7)
        val m = MedMath.missed(listOf(night), emptyList(), now, zone, lastRun)
        assertEquals(listOf(ms(d.minusDays(1), 23)), m.map { it.due })
        val (title, text) = MedMath.missedText(m, now, zone)!!
        assertEquals("1 dose missed", title)
        assertEquals("Made-up night tablet ${Fmt.weekday(d.minusDays(1))} 23:00: no reminder came in time (the phone was off or Android held it back). " +
            "It stays as missed: Medicines logs today's doses only.", text)
        // two earlier days only: the plural
        val two = MedMath.missed(listOf(night), emptyList(), now, zone, MedMath.reach(ms(d.minusDays(2), 21)))
        assertEquals(2, two.size)
        assertTrue(MedMath.missedText(two, now, zone)!!.second.endsWith("They stay as missed: Medicines logs today's doses only."))
    }

    @Test fun c181YesterdaysAndTodaysDosesTogetherAskOnlyForTodays() {
        val now = ms(d, 10, 30)
        val m = MedMath.missed(listOf(night, tablet), emptyList(), now, zone, lastRun)
        assertEquals(listOf(ms(d.minusDays(1), 23), ms(d, 8)), m.map { it.due })
        assertTrue(MedMath.missedText(m, now, zone)!!.second.endsWith("Open Medicines to log today's; earlier ones stay as missed."))
    }

    @Test fun c181OldGoodCaseTodayOnlyLinesKeepTheirWords() {
        val now = ms(d, 10, 30)
        val one = MedMath.missed(listOf(tablet), emptyList(), now, zone, lastRun)
        assertEquals("1 dose missed" to "Made-up tablet 08:00: no reminder came in time (the phone was off or Android held it back). Open Medicines to log it.",
            MedMath.missedText(one, now, zone))
        val iron = MedItem(5, "Made-up iron", MedKind.SUPP, listOf(7 * 60), remind = true)
        val two = MedMath.missed(listOf(iron, tablet), emptyList(), now, zone, lastRun)
        assertEquals("2 doses missed", MedMath.missedText(two, now, zone)!!.first)
        assertTrue(MedMath.missedText(two, now, zone)!!.second.endsWith("Open Medicines to log them."))
        // English (no table) is the same text as before
        assertEquals(MedMath.missedText(one, now, zone), MedMath.missedText(one, now, zone, Lang.words(AppLang.EN)))
    }

    @Test fun c181TheLineIsInTheAppsLanguage() {
        val now = ms(d, 10, 30)
        val mix = MedMath.missed(listOf(night, tablet), emptyList(), now, zone, lastRun)
        val one = MedMath.missed(listOf(tablet), emptyList(), now, zone, lastRun)
        val past = MedMath.missed(listOf(night), emptyList(), ms(d, 7), zone, lastRun)
        val want = mapOf(
            AppLang.HI to listOf("2 खुराकें छूटीं", "पहले की छूटी हुई ही रहेंगी।", "1 खुराक छूटी", "इसे दर्ज करने के लिए दवाएँ खोलें।", "यह छूटी हुई ही रहेगी"),
            AppLang.TE to listOf("2 డోస్\u200Cలు తప్పాయి", "అంతకు ముందువి తప్పినవిగానే ఉంటాయి.", "1 డోస్ తప్పింది", "దీన్ని నమోదు చేయడానికి మందులు తెరవండి.", "ఇది తప్పినదిగానే ఉంటుంది"),
            AppLang.UR to listOf("2 خوراکیں چھوٹ گئیں", "پہلے والی چھوٹی ہوئی ہی رہیں گی۔", "1 خوراک چھوٹ گئی", "اسے درج کرنے کے لیے دوائیں کھولیں۔", "یہ چھوٹی ہوئی ہی رہے گی"),
        )
        for ((l, w) in want) {
            val words = Lang.words(l)
            val (mt, mb) = MedMath.missedText(mix, now, zone, words)!!
            assertEquals("$l", w[0], mt)
            assertTrue("$l: $mb", mb.endsWith(w[1]) && mb.startsWith("Made-up night tablet "))
            val (ot, ob) = MedMath.missedText(one, now, zone, words)!!
            assertEquals("$l", w[2], ot)
            assertTrue("$l: $ob", ob.endsWith(w[3]))
            assertTrue("$l", MedMath.missedText(past, ms(d, 7), zone, words)!!.second.contains(w[4]))
            for (b in listOf(mb, ob)) assertTrue("$l: no English left in $b", !b.contains("reminder came") && !b.contains("Open Medicines"))
        }
    }
}
