package app.small.airlive

import android.content.Context
import java.io.File
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * Air Live 4.13 fork D: V7 notes on every chart (a short note on any day; dots under that day on every chart; searchable;
 * never part of an AI request) and V10 your day ends when you say (the setting's switch lives here; the seams in DayClock.kt).
 * Pure logic here (JVM tests): the note file, cleaning, search and the chart slots; the screens in ClearDayNotes.kt.
 */

/** One note: the day it is on, when it was written (ms, also its id) and its words (cleaned, 60 characters at most). */
data class DayNote(val date: LocalDate, val at: Long, val text: String)

/** What this part draws (OutUi.dayNotes): every note, oldest day first. */
data class NotesUi(val ready: Boolean = false, val notes: List<DayNote> = emptyList())

sealed interface NotesCmd {
    /** A new note on [date] (several a day allowed). */
    data class Add(val date: LocalDate, val text: String) : NotesCmd
    /** New words for [note] (empty words remove it). */
    data class Edit(val note: DayNote, val text: String) : NotesCmd
    data class Remove(val note: DayNote) : NotesCmd
    /** Delete all data (Settings > Band and data) removed this part's folder: drop the live state too. */
    data object Cleared : NotesCmd
}

object NotesText {
    /** One privacy paragraph (empty = nothing kept). */
    const val PRIVACY = "Day notes (4.13): the short notes you type on a day (60 characters at most) are kept in the app's private " +
        "storage (filesDir/daynotes) with their date and the time you wrote them, until you delete them, one by one or with " +
        "Delete all history. They show only on this phone's charts and screens; they are never part of an AI insights request and " +
        "never leave the phone by themselves (an export you make yourself carries them, as it carries the heart graph's notes). " +
        "The hour your day ends is one setting in the app's private preferences."
    val CARDS: Map<String, Src> = mapOf("Day notes" to Src.PHONE)
    val NO_SUM: Map<String, String> = mapOf("Day notes" to "a count of the notes you typed; nothing is worked out in its line")
    val FEATURES: Map<String, String> = mapOf(
        "Short notes you type on a day" to "your own notes on days, shown as dots on the charts",
        "The hour your day ends" to "a setting for where one day stops and the next begins",
    )
    val NUMS: List<Num> = emptyList()
}

object DayNotes {
    /** The longest note (characters). */
    const val MAX = 60
    /** The most notes a chart slot names in its readout (the rest are counted). */
    const val SLOT_WORDS = 3

    /** A note's words: line breaks, tabs and commas become spaces, runs of spaces one, trimmed, [MAX] characters at most. */
    fun clean(text: String): String = text.replace(Regex("[,\\r\\n\\t]+"), " ").replace(Regex(" +"), " ").trim().take(MAX).trim()

    /** notes.csv: "date,written_ms,words" a line. Lines that do not read are skipped. */
    fun parse(text: String): List<DayNote> = text.lineSequence().mapNotNull { l ->
        val p = l.split(',', limit = 3)
        if (p.size < 3) return@mapNotNull null
        val d = try { LocalDate.parse(p[0].trim()) } catch (_: Exception) { return@mapNotNull null }
        val at = p[1].trim().toLongOrNull() ?: return@mapNotNull null
        val w = clean(p[2])
        if (w.isEmpty()) null else DayNote(d, at, w)
    }.distinctBy { it.date to it.at }.sortedWith(ORDER).toList()

    fun text(notes: List<DayNote>): String = notes.sortedWith(ORDER).joinToString("") { "${it.date},${it.at},${clean(it.text)}\n" }

    /** Oldest day first, then the order written. */
    val ORDER: Comparator<DayNote> = compareBy<DayNote>({ it.date }, { it.at })

    /** [notes] with a new one on [date] written at [now] (a later [at] than any kept, so it never replaces one); empty words add nothing. */
    fun add(notes: List<DayNote>, date: LocalDate, text: String, now: Long): List<DayNote> {
        val w = clean(text)
        if (w.isEmpty()) return notes
        val at = maxOf(now, (notes.maxOfOrNull { it.at } ?: Long.MIN_VALUE) + 1)
        return (notes + DayNote(date, at, w)).sortedWith(ORDER)
    }

    /** [note] with new words; empty words remove it. */
    fun edit(notes: List<DayNote>, note: DayNote, text: String): List<DayNote> {
        val w = clean(text)
        return notes.mapNotNull { if (it.date == note.date && it.at == note.at) (if (w.isEmpty()) null else it.copy(text = w)) else it }
    }

    fun remove(notes: List<DayNote>, note: DayNote): List<DayNote> = notes.filterNot { it.date == note.date && it.at == note.at }

    /** The notes on [date], in the order written. */
    fun on(notes: List<DayNote>, date: LocalDate): List<DayNote> = notes.filter { it.date == date }.sortedBy { it.at }

    /** Plain case-insensitive "contains" on the words; newest day first (then the latest written). Blank = every note. */
    fun search(notes: List<DayNote>, query: String): List<DayNote> {
        val q = query.trim().lowercase(Locale.ROOT)
        return notes.filter { q.isEmpty() || it.text.lowercase(Locale.ROOT).contains(q) }
            .sortedWith(compareByDescending<DayNote> { it.date }.thenByDescending { it.at })
    }

    /** A slot's words: up to [SLOT_WORDS] notes joined "; ", then "+ n more". */
    fun words(here: List<DayNote>): String {
        val shown = here.take(SLOT_WORDS).joinToString("; ") { it.text }
        val more = here.size - SLOT_WORDS
        return if (more > 0) "$shown; + $more more" else shown
    }

    /** Where the last bucket of a week or month chart ends: a month on after a month start, else the gap of the slots before. */
    fun lastEnd(dates: List<LocalDate>): LocalDate {
        val last = dates.last()
        val prev = dates.getOrNull(dates.size - 2)
        val monthly = last.dayOfMonth == 1 && (prev == null || (prev.dayOfMonth == 1 && ChronoUnit.DAYS.between(prev, last) >= 28))
        return when {
            monthly -> last.plusMonths(1)
            prev != null -> last.plusDays(ChronoUnit.DAYS.between(prev, last).coerceAtLeast(1))
            else -> last.plusDays(7)
        }
    }

    /**
     * The chart slots [notes] fall on, for slots starting at [dates] (oldest first): one day each when [days], else each slot
     * runs from its date to the next one's (the last as long as a month after a month start, else as the slot before it).
     * One pair per noted slot: (slot, its words). Notes on no slot are left out.
     */
    fun slots(dates: List<LocalDate>, days: Boolean, notes: List<DayNote>): List<Pair<Int, String>> {
        if (dates.isEmpty() || notes.isEmpty()) return emptyList()
        if (days) {
            val by = notes.groupBy { it.date }
            return dates.mapIndexedNotNull { i, d -> by[d]?.let { i to words(it.sortedBy { n -> n.at }) } }
        }
        val sorted = notes.sortedWith(ORDER)
        val out = ArrayList<Pair<Int, String>>()
        var k = 0
        for (i in dates.indices) {
            val from = dates[i]
            val to = dates.getOrNull(i + 1) ?: lastEnd(dates)
            while (k < sorted.size && sorted[k].date.isBefore(from)) k++
            var j = k
            while (j < sorted.size && sorted[j].date.isBefore(to)) j++
            if (j > k) out += i to words(sorted.subList(k, j))
            k = j
        }
        return out
    }

    // the last answer (a chart asks again on every recomposition: the same dates and notes give the same list)
    private class Memo(val dates: List<LocalDate>, val days: Boolean, val notes: List<DayNote>, val out: List<Pair<Int, String>>)
    @Volatile private var memo: Memo? = null

    internal fun slotsOnce(dates: List<LocalDate>, days: Boolean, notes: List<DayNote>): List<Pair<Int, String>> {
        val m = memo
        if (m != null && m.dates === dates && m.days == days && m.notes === notes) return m.out
        return slots(dates, days, notes).also { memo = Memo(dates, days, notes, it) }
    }
}

/**
 * The chart slots your day notes fall on, for a chart whose slots start at [dates] (one day each when [days], else each slot
 * runs from its date to the next one's): (slot, the note's words). Empty = no dots. Used by NumberDetail and any day chart.
 */
fun noteSlots(dates: List<java.time.LocalDate>, days: Boolean, s: UiState): List<Pair<Int, String>> =
    DayNotes.slotsOnce(dates, days, s.out.dayNotes.notes)

/** The part: the note file (filesDir/daynotes/notes.csv, written whole and atomically) and the day's end setting. */
object NotesPart : OutPart {
    private var dir: File? = null

    private fun file(): File? = dir?.let { File(it, "notes.csv") }

    private fun save(notes: List<DayNote>) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, "notes.csv")
            val tmp = File(d, "notes.csv.tmp")
            SafeIo.writeAtomic(f, (DayNotes.text(notes)).toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    override fun init(app: Context) {
        // V10: the day's end, before anything reads a day (Out.ensure runs this from the Engine's constructor)
        DayClock.endMin = DayClock.setting(Out.pref(DayClock.KEY))
        dir = File(app.filesDir, "daynotes")
        val notes = try { file()?.takeIf { it.exists() }?.zText()?.let { DayNotes.parse(it) } } catch (_: Exception) { null }.orEmpty()
        Out.set { it.copy(dayNotes = NotesUi(true, notes)) }
    }

    private fun put(notes: List<DayNote>) {
        Out.set { it.copy(dayNotes = it.dayNotes.copy(ready = true, notes = notes)) }
        save(notes)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Pref && c.key == DayClock.KEY) {
            // V10: the day's end moved: the engine reads the last 30 days again with the new hours
            val end = DayClock.setting(c.value)
            if (end != DayClock.endMin) {
                DayClock.endMin = end
                NotesDroid.dayEndMoved()
            }
            return
        }
        if (c !is OutCmd.Notes) return
        val now = Out.state.dayNotes.notes
        when (val n = c.c) {
            is NotesCmd.Add -> put(DayNotes.add(now, n.date, n.text, System.currentTimeMillis()))
            is NotesCmd.Edit -> put(DayNotes.edit(now, n.note, n.text))
            is NotesCmd.Remove -> put(DayNotes.remove(now, n.note))
            NotesCmd.Cleared -> Out.set { it.copy(dayNotes = NotesUi(true)) }
        }
    }
}
