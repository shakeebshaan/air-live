package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate

// Air Live 4.13 fork D: V7 notes on every chart (the quick-log row, the note sheet, a day's notes on every history screen and
// on Go to a day, the Trends card and the search screen) and V10 your day ends when you say (Settings > Your body and goals).

/** The (i) of the day notes (a feature: NotesText.FEATURES). */
private val notesInfo = InfoText(
    what = "Short notes you type on a day (\"fever\", \"wedding\", \"new shoes\"), shown as a dot under that day on every chart.",
    how = "Up to ${DayNotes.MAX} characters each, several a day. A day chart puts a small outlined dot under each day with a note; a " +
        "week or month chart under the week or month it falls in. Scrub to the day and the readout says the note. Search finds " +
        "the words anywhere in a note, in capitals or not.",
    from = "You, typed on this phone. Never part of an AI insights request.",
    good = "A note is yours, not band data: nothing is worked out from it.",
)

/** The (i) of the day's end (a feature: NotesText.FEATURES). */
private val dayEndInfo = InfoText(
    what = "The hour your day ends: what you do before it counts for the day before, for late nights.",
    how = "With 04:00, a day runs from 04:00 to 04:00 the next morning: steps at 01:30 belong to the evening you lived. " +
        "${DayClock.FOLLOWS} ${DayClock.STAYS}",
    from = "A setting on this phone. Health Connect is asked for day totals that start at this hour.",
    good = DayClock.WHEN,
)

/** "Today", else "Mon 16 Nov". */
private fun dayWords(d: LocalDate, real: LocalDate): String = if (d == real) "today" else Fmt.date(d, real)

/** Opens the note sheet for [date] (a new note, or [existing] to edit). */
@Composable
private fun noteOpener(): (LocalDate, DayNote?) -> Unit {
    val host = LocalSheetHost.current
    return { d, n -> host?.open?.invoke { close -> DayNoteSheet(d, n, close) } }
}

// ---------------------------------------------------------------- Today > Quick log

/** Today > Quick log card (ClearToday.kt QuickLogCard), after the food chips, before Mood: a note on today. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteQuickRow(s: UiState) {
    val open = noteOpener()
    val today = heartToday(s)
    val here = DayNotes.on(s.out.dayNotes.notes, today)
    Spacer(Modifier.height(8.dp))
    T("Note", AirType.label, color = air.text2)
    for (n in here) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.EditNote, null, Modifier.size(20.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T(n.text, AirType.body, Modifier.weight(1f))
            TextButton("Edit") { open(today, n) }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(if (here.isEmpty()) "Add a note" else "Add another note", false) { open(today, null) }
    }
}

// ---------------------------------------------------------------- the sheet

/** The note sheet: a text field (60 characters), Save; Remove when editing. [start] = the words it opens with. */
@Composable
fun DayNoteSheet(date: LocalDate, existing: DayNote?, close: () -> Unit, start: String = existing?.text.orEmpty()) {
    val a = LocalActs.current
    val c = air
    val real = DayClock.today(LocalClock.current)
    var text by remember(date, existing) { mutableStateOf(start.take(DayNotes.MAX)) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        T(if (existing != null) "Your note" else "Add a note", AirType.titleL, Modifier.semantics { heading() })
        Spacer(Modifier.height(4.dp))
        T(if (date == real) "Today, ${Fmt.date(date, real)}" else Fmt.date(date, real), AirType.secondary, color = c.text2)
        Spacer(Modifier.height(16.dp))
        BasicTextField(
            text, { text = it.replace('\n', ' ').take(DayNotes.MAX) },
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 16.dp).semantics { contentDescription = "Your note, up to ${DayNotes.MAX} characters" },
            // wraps (up to 3 lines) so the whole note stays in view at large text; a new line typed becomes a space
            textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = false, maxLines = 3,
            decorationBox = { inner -> Box { if (text.isEmpty()) T("A word or two: fever, new shoes", AirType.body, color = c.text2); inner() } },
        )
        Spacer(Modifier.height(4.dp))
        T("${text.length} of ${DayNotes.MAX} characters", AirType.secondary, color = c.text2)
        Spacer(Modifier.height(12.dp))
        Note("Your words, kept on this phone. A dot marks this day on every chart; never part of an AI insights request.")
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (existing != null) TextButton("Remove") { a.out(OutCmd.Notes(NotesCmd.Remove(existing))); close() }
            Spacer(Modifier.weight(1f))
            TextButton("Cancel", onClick = close)
            Spacer(Modifier.width(8.dp))
            FilledButton("Save", modifier = Modifier.widthIn(min = 120.dp)) {
                if (existing != null) a.out(OutCmd.Notes(NotesCmd.Edit(existing, text)))
                else if (DayNotes.clean(text).isNotEmpty()) a.out(OutCmd.Notes(NotesCmd.Add(date, text)))
                close()
            }
        }
    }
}

// ---------------------------------------------------------------- a day's notes (history screens, Go to a day)

/** The notes on [date] as rows (tap = edit) and "Add a note". */
@Composable
private fun DayNoteRows(date: LocalDate, s: UiState) {
    val open = noteOpener()
    val real = DayClock.today(LocalClock.current)
    val here = DayNotes.on(s.out.dayNotes.notes, date)
    RowGroup {
        here.forEachIndexed { i, n ->
            if (i > 0) Divider()
            ListRow(n.text, "Your note on ${dayWords(date, real)} · tap to edit", Icons.Rounded.EditNote) { open(date, n) }
        }
        if (here.isNotEmpty()) Divider()
        ListRow(
            if (here.isEmpty()) "Add a note on ${dayWords(date, real)}" else "Add another note",
            "A dot under this day on every chart", Icons.Rounded.Add,
        ) { open(date, null) }
    }
}

/** Every number's history screen (NumberDetail.kt), after "Open <day>" (day views only): the note on [date]. */
@Composable
fun HistoryNoteRow(date: LocalDate, s: UiState) {
    DayNoteRows(date, s)
}

/** Trends > Go to a day (TrDayScreen), after 4.7's MarkChangeSection: the note on the day shown. */
@Composable
fun DayNoteSection(s: UiState) {
    val nav = LocalNav.current
    val real = DayClock.today(LocalClock.current)
    val day = s.hist.viewDay ?: real
    Section("Day notes", notesInfo) {
        T(if (day == real) "Today, ${Fmt.date(day, real)}" else Fmt.date(day, real), AirType.bodyStrong)
        Spacer(Modifier.height(8.dp))
        DayNoteRows(day, s)
        Spacer(Modifier.height(8.dp))
        Note("A short note on the day shows as a dot under it on every chart. Kept on this phone, never sent to the AI insights.")
        if (s.out.dayNotes.notes.isNotEmpty()) TextButton("Search your notes") { nav.open(X413.ROUTE + "notes") }
    }
}

// ---------------------------------------------------------------- Trends card and the search

/** Trends tab, at the end: your day notes (search). */
@Composable
fun NotesTrendsCard(s: UiState) {
    val nav = LocalNav.current
    val real = DayClock.today(LocalClock.current)
    val notes = s.out.dayNotes.notes
    val newest = notes.maxWithOrNull(DayNotes.ORDER)
    SummaryCard(
        Icons.Rounded.EditNote, "Day notes", if (notes.isEmpty()) null else "${notes.size}",
        unit = if (notes.size == 1) "note" else "notes",
        line = newest?.let { "Newest: ${dayWords(it.date, real)}, ${it.text}" },
        state = if (notes.isEmpty()) CardState.Empty("A short note on a day shows as a dot on every chart. Add one from Tools > Quick log or a day's history.")
        else CardState.Normal,
        onClick = { nav.open(X413.ROUTE + "notes") },
    )
}

/** The most rows the search shows at once (type to narrow). */
private const val SHOWN = 200

/** "x413:notes" (the search; "x413:notes/<words>" opens with those words typed). */
@Composable
fun NotesScreen(id: String, s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val c = air
    val real = DayClock.today(LocalClock.current)
    val notes = s.out.dayNotes.notes
    var query by rememberSaveable(id) { mutableStateOf(id.removePrefix("notes").removePrefix("/")) }
    val found = remember(notes, query) { DayNotes.search(notes, query) }
    DetailScreen("Day notes", notesInfo) {
        if (notes.isEmpty()) {
            EmptyBlock("No notes yet. Add a short note on a day from Tools > Quick log, any number's history or Go to a day; it shows as a dot on every chart.")
            return@DetailScreen
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, Modifier.size(24.dp), tint = c.text2)
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                query, { query = it.replace('\n', ' ').take(DayNotes.MAX) },
                Modifier.weight(1f).padding(vertical = 16.dp).semantics { contentDescription = "Search your notes" },
                textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
                decorationBox = { inner -> Box { if (query.isEmpty()) T("Search your notes", AirType.body, color = c.text2); inner() } },
            )
            if (query.isNotEmpty()) TextButton("Clear") { query = "" }
        }
        Column {
            if (found.isEmpty()) {
                EmptyBlock("No note has \"${query.trim()}\" in it. ${notes.size} ${if (notes.size == 1) "note" else "notes"} kept.")
                return@Column
            }
            T(
                if (query.isBlank()) "${notes.size} ${if (notes.size == 1) "note" else "notes"}, newest first"
                else "${found.size} of ${notes.size} notes have \"${query.trim()}\", newest first",
                AirType.secondary, color = c.text2,
            )
            Spacer(Modifier.height(8.dp))
            RowGroup {
                found.take(SHOWN).forEachIndexed { i, n ->
                    if (i > 0) Divider()
                    ListRow(n.text, Fmt.date(n.date, real), chevron = true) {
                        a.hist(HistCmd.ViewDay(if (n.date == real) null else n.date))
                        nav.open("day")
                    }
                }
            }
            if (found.size > SHOWN) { Spacer(Modifier.height(8.dp)); Note("The newest $SHOWN shown: type a word to narrow them.") }
            Spacer(Modifier.height(8.dp))
            Note("Tap a note to open its day: the whole app as it stood that evening, with the note on Go to a day.")
        }
    }
}

// ---------------------------------------------------------------- V10 the day's end

/** Settings > Your body and goals (ClearSettings.kt BodyScreen), after Sleep: V10 the hour your day ends (draws its own Section). */
@Composable
fun DayEndSection(s: UiState) {
    val a = LocalActs.current
    val end = DayClock.parse(s.out.pref(DayClock.KEY))
    val idx = DayClock.CHOICES.indexOf(end).coerceAtLeast(0)
    Section("Your day ends at", dayEndInfo) {
        ChoiceChips(DayClock.CHOICES.map { DayClock.word(it) }, idx) { i ->
            val v = DayClock.CHOICES[i]
            a.out(OutCmd.Pref(DayClock.KEY, if (v == 0) null else "$v"))
        }
        Spacer(Modifier.height(8.dp))
        T(
            if (end == 0) "Each day runs from midnight to midnight."
            else "Each day runs from ${DayClock.word(end)} to ${DayClock.word(end)} the next morning: what you do before ${DayClock.word(end)} counts for the day before.",
            AirType.body,
        )
        Spacer(Modifier.height(4.dp))
        Note("${DayClock.FOLLOWS} ${DayClock.STAYS} ${DayClock.WHEN}")
    }
}
