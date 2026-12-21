package app.small.airlive

import android.content.Context
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/*
 * Air Live 4.5, fork T: the Today board's Android side ([TodayBoard], a part of the outside hub). It keeps the morning
 * guesses (U2) and the facts shown (U5) in filesDir/board/ (private, no backup) and picks the day's fact from every
 * kept day once a day, off the main thread. The headline (U1), the moments (U13), the year (U11) and the pin board (V6)
 * are worked out on the screen from the state the app already holds (ClearBoard.kt).
 */
object TodayBoard : OutPart {
    /** How often the part looks whether the day changed (the fact is picked once a day). */
    private const val CHECK_MS = 60_000L
    /** Facts shown kept on file (well over the 60-day gap). */
    private const val KEEP_SHOWN = 200
    private const val KEEP_GUESSES = 400

    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null
    private var lastCheck = 0L

    private fun dir(a: Context) = File(a.filesDir, "board")
    private fun guessFile(a: Context) = File(dir(a), "guesses.csv")
    private fun shownFile(a: Context) = File(dir(a), "facts.csv")

    override fun init(app: Context) {
        this.app = app
        io.execute {
            val g = read(guessFile(app)).mapNotNull(Guess::parse).sortedBy { it.date }
            val shown = read(shownFile(app)).mapNotNull(FactPick::parse)
            Out.set { it.copy(board = it.board.copy(guesses = g, shown = shown)) }
            pickFact(app, force = false)
        }
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        if (now - lastCheck < CHECK_MS) return
        lastCheck = now
        val st = s.out.board
        if (st.factDate != LocalDate.now() || (st.fact == null && st.factDays == 0)) io.execute { pickFact(a, force = false) }
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        if (c !is OutCmd.Board) return
        when (val b = c.c) {
            BoardCmd.Refresh -> io.execute { pickFact(a, force = true) }
            BoardCmd.Cleared -> { lastCheck = 0L; Out.set { it.copy(board = BoardUi()) } }
            is BoardCmd.Rate -> {
                val next = (Out.state.board.guesses.filter { it.date != b.guess.date } + b.guess).sortedBy { it.date }.takeLast(KEEP_GUESSES)
                Out.set { it.copy(board = it.board.copy(guesses = next)) }
                io.execute { write(guessFile(a), next.map { it.line() }) }
            }
        }
    }

    /** U5: today's fact from every kept day (the app's day history); the pick is kept so it stays the same all day. */
    private fun pickFact(a: Context, force: Boolean) {
        val days = try { Engine.peek()?.dayRecs() } catch (_: Exception) { null } ?: return
        val today = LocalDate.now()
        val st = Out.state.board
        if (!force && st.factDate == today && st.fact != null) return
        // 6.0 C-56: the run fact counts at the goal Today shows
        val goal = try { Engine.peek()?.ui?.let { stepGoal(it) } } catch (_: Exception) { null } ?: 10_000
        val all = try { Facts.all(days, today, ZoneId.systemDefault(), goal = goal) } catch (_: Exception) { emptyList() }
        val f = Facts.pick(all, today, st.shown)
        var shown = st.shown
        if (f != null && shown.none { it.date == today && it.id == f.id }) {
            shown = (shown.filter { it.date != today } + FactPick(today, f.id)).takeLast(KEEP_SHOWN)
            write(shownFile(a), shown.map { it.line() })
        }
        Out.set { it.copy(board = it.board.copy(fact = f, factDate = today, factDays = days.size, shown = shown)) }
    }

    private fun read(f: File): List<String> = try { if (f.exists()) f.zLines() else emptyList() } catch (_: Exception) { emptyList() }

    private fun write(f: File, lines: List<String>) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, (lines.joinToString("") { "$it\n" }).toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}
