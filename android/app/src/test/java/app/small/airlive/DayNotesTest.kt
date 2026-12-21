package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/*
 * 4.13 fork D, V7 notes on every chart: the note file (round trip, cleaning, bad lines), add / edit / remove, search, the
 * chart slots for days and for week / month buckets, and that no AI insights request ever carries a note's words. Made-up
 * notes and days only.
 */
class DayNotesTest {
    private val d0 = LocalDate.of(2026, 3, 18)

    private fun n(daysAgo: Long, at: Long, text: String) = DayNote(d0.minusDays(daysAgo), at, text)

    // ------------------------------------------------------------ the file

    @Test fun fileRoundTrip() {
        val notes = listOf(n(3, 1_000, "fever"), n(3, 2_000, "early night"), n(0, 3_000, "new shoes"), n(40, 500, "wedding"))
        val back = DayNotes.parse(DayNotes.text(notes))
        assertEquals(notes.sortedWith(DayNotes.ORDER), back)
        assertEquals("2026-02-06,500,wedding\n", DayNotes.text(listOf(n(40, 500, "wedding"))))
    }

    @Test fun cleaningKeepsOneLineOfSixtyCharacters() {
        assertEquals("fever cough", DayNotes.clean("fever,\ncough"))
        assertEquals("a b", DayNotes.clean("  a \t\r\n  b  "))
        assertEquals(60, DayNotes.clean("x".repeat(80)).length)
        assertEquals("", DayNotes.clean(" ,\n "))
        // a comma inside a note never breaks the file
        val back = DayNotes.parse(DayNotes.text(listOf(DayNote(d0, 1, "one, two, three"))))
        assertEquals(listOf(DayNote(d0, 1, "one two three")), back)
    }

    @Test fun badLinesAreSkipped() {
        val text = "2026-03-18,100,good\nnot a line\n2026-13-40,5,bad date\n2026-03-17,x,bad time\n2026-03-16,7,\n2026-03-18,100,same id again\n"
        assertEquals(listOf(DayNote(d0, 100, "good")), DayNotes.parse(text))
        assertEquals(emptyList<DayNote>(), DayNotes.parse(""))
    }

    @Test fun addEditRemove() {
        var notes = DayNotes.add(emptyList(), d0, "fever", 1_000)
        notes = DayNotes.add(notes, d0, "  early night ", 900) // a clock that went back still writes a later id
        assertEquals(listOf("fever", "early night"), DayNotes.on(notes, d0).map { it.text })
        assertTrue(notes[1].at > notes[0].at)
        assertEquals(notes, DayNotes.add(notes, d0, " , ", 5_000)) // empty words add nothing
        val first = notes[0]
        notes = DayNotes.edit(notes, first, "high fever")
        assertEquals("high fever", DayNotes.on(notes, d0)[0].text)
        notes = DayNotes.edit(notes, notes[1], "")
        assertEquals(1, notes.size)
        notes = DayNotes.remove(notes, notes[0])
        assertTrue(notes.isEmpty())
    }

    @Test fun searchIsPlainContainsNewestFirst() {
        val notes = listOf(n(10, 1, "New shoes"), n(2, 2, "fever"), n(2, 3, "shoes hurt"), n(30, 4, "wedding"))
        assertEquals(listOf("shoes hurt", "New shoes"), DayNotes.search(notes, "SHOES").map { it.text })
        assertEquals(listOf("shoes hurt", "fever", "New shoes", "wedding"), DayNotes.search(notes, "  ").map { it.text })
        assertTrue(DayNotes.search(notes, "zzz").isEmpty())
        assertEquals(listOf("wedding"), DayNotes.search(notes, "dd").map { it.text })
    }

    // ------------------------------------------------------------ the chart slots

    @Test fun slotsOnDays() {
        val dates = (6L downTo 0L).map { d0.minusDays(it) }
        val notes = listOf(n(0, 2, "new shoes"), n(0, 1, "fever"), n(3, 3, "wedding"), n(20, 4, "off the chart"))
        assertEquals(listOf(3 to "wedding", 6 to "fever; new shoes"), DayNotes.slots(dates, true, notes))
        assertTrue(DayNotes.slots(dates, true, emptyList()).isEmpty())
        assertTrue(DayNotes.slots(emptyList(), true, notes).isEmpty())
        // more than three on one slot: three named, the rest counted
        val many = (1..5).map { DayNote(d0, it.toLong(), "note $it") }
        assertEquals(listOf(6 to "note 1; note 2; note 3; + 2 more"), DayNotes.slots(dates, true, many))
    }

    @Test fun slotsOnWeeksRunToTheNextSlot() {
        val mondays = (3 downTo 0).map { LocalDate.of(2026, 3, 16).minusWeeks(it.toLong()) } // 23 Feb .. 16 Mar
        val notes = listOf(
            DayNote(LocalDate.of(2026, 2, 22), 1, "before"), // the day before the first week: on no slot
            DayNote(LocalDate.of(2026, 2, 23), 2, "first day"),
            DayNote(LocalDate.of(2026, 3, 1), 3, "last day of week 1"),
            DayNote(LocalDate.of(2026, 3, 9), 4, "week 3"),
            DayNote(LocalDate.of(2026, 3, 22), 5, "last week's sunday"),
            DayNote(LocalDate.of(2026, 3, 23), 6, "after the last week"),
        )
        assertEquals(
            listOf(0 to "first day; last day of week 1", 2 to "week 3", 3 to "last week's sunday"),
            DayNotes.slots(mondays, false, notes),
        )
    }

    @Test fun slotsOnMonthsAndTheLastBucket() {
        val months = listOf(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 1))
        val notes = listOf(DayNote(LocalDate.of(2026, 2, 28), 1, "end of feb"), DayNote(LocalDate.of(2026, 3, 31), 2, "end of mar"), DayNote(LocalDate.of(2026, 4, 1), 3, "april"))
        assertEquals(listOf(1 to "end of feb", 2 to "end of mar"), DayNotes.slots(months, false, notes))
        assertEquals(LocalDate.of(2026, 4, 1), DayNotes.lastEnd(months))
        assertEquals(LocalDate.of(2026, 3, 23), DayNotes.lastEnd(listOf(LocalDate.of(2026, 3, 9), LocalDate.of(2026, 3, 16))))
        assertEquals(LocalDate.of(2026, 3, 23), DayNotes.lastEnd(listOf(LocalDate.of(2026, 3, 16))))
    }

    @Test fun noteSlotsReadTheState() {
        val dates = (2L downTo 0L).map { d0.minusDays(it) }
        val s = UiState(out = OutUi(dayNotes = NotesUi(true, listOf(n(1, 1, "fever")))))
        assertEquals(listOf(1 to "fever"), noteSlots(dates, true, s))
        // asked again with the same lists: the same answer (kept, not worked out again)
        assertTrue(noteSlots(dates, true, s) === noteSlots(dates, true, s))
        assertTrue(noteSlots(dates, true, UiState()).isEmpty())
    }

    // ------------------------------------------------------------ never in an AI request

    @Test fun aiRequestsNeverCarryANote() {
        val words = listOf("Zebrafinch party at the quayside", "kumquat fever", "tangerine wedding")
        val today = Sample34.today
        val notes = words.mapIndexed { i, w -> DayNote(today.minusDays(i.toLong()), 1_000L + i, w) }
        val s = UiState(out = OutUi(dayNotes = NotesUi(true, notes)))
        val input = AiInput.from(s, Sample34.days, Sample34.scores, today, Sample34.zone)
        val qs = AiQuestions.PRESETS.map { AiQ.Preset(it) } + AiQ.Preset(AiQuestions.TODAY) +
            (AiMask.DAY_FIELDS.map { it.key } + AiMask.SCORE_FIELDS.map { it.first } + "weight").map { AiQ.Explain(it) } +
            AiQ.Free(QuestionGuard.clean("why was my sleep short this week", today))
        val unique = listOf("zebrafinch", "quayside", "kumquat", "tangerine")
        for (q in qs) {
            for (model in listOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile")) {
                val body = AiRun.preview(q, input, model).second.lowercase()
                for (w in unique) assertFalse("${q.key} carries \"$w\"", body.contains(w))
            }
            // and the masked payload passes the allow-list audit as before
            assertEquals(q.key, emptyList<String>(), AiMask.audit(AiMask.build(q, input).first, q))
        }
    }

    @Test fun privacyAndTrustTexts() {
        assertTrue(NotesText.PRIVACY.contains("never part of an AI insights request"))
        assertEquals(Src.PHONE, NotesText.CARDS["Day notes"])
        assertTrue("Day notes" in NotesText.NO_SUM)
        // no person, no exclamation marks in what the screens say
        for (t in NotesText.FEATURES.keys + NotesText.FEATURES.values + NotesText.PRIVACY + DayClock.FOLLOWS + DayClock.STAYS + DayClock.WHEN) {
            assertFalse(t, t.contains('!'))
        }
    }
}
