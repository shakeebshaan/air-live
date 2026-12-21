package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 4.14b fork B: the day games' part on the outside hub ([Out]). It samples nothing and holds nothing: it reads what
 * Air Live already keeps (the band's minutes, today's merged heart minutes, the day lines, the circuit log, the fasting clock,
 * meals, heart tests, the band's calories in Health Connect) on one background thread at MIN priority, at most once a minute
 * (every 20 s while a quest runs), and keeps a few small files in filesDir/daygames (private, no backup), written atomically.
 */
object DayGamesPart : OutPart {
    private const val DIR = "daygames"
    private const val TICK_MS = 60_000L
    private const val QUEST_TICK_MS = 20_000L
    private const val RECENT_MS = 30 * 60_000L
    private const val KCAL_MS = 15 * 60_000L

    private val lock = Any()
    private var dir: File? = null
    @Volatile private var busy = false
    @Volatile private var again = false
    @Volatile private var pending: UiState? = null
    private var lastCheck = 0L
    @Volatile private var lastRecent = 0L
    @Volatile private var recentDay: LocalDate? = null
    @Volatile private var kcalAt = 0L
    @Volatile private var kcalDay: LocalDate? = null
    @Volatile private var kcalRows: List<HcRow>? = null

    // kept on the phone (guarded by [lock])
    private val logs = HashMap<LocalDate, GameDayLog>()
    private val quests = HashMap<LocalDate, QuestDay>()
    private val cards = HashMap<LocalDate, BingoKept>()
    private var quest: QuestRun? = null

    private fun read(name: String): String = try { dir?.let { File(it, name) }?.takeIf { it.exists() }?.zText() ?: "" } catch (_: Exception) { "" }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    override fun init(app: Context) {
        dir = File(app.filesDir, DIR)
        synchronized(lock) {
            logs.clear(); quests.clear(); cards.clear()
            read("days.csv").lineSequence().mapNotNull { GameDayLog.parse(it) }.forEach { logs[it.date] = it }
            read("quests.csv").lineSequence().mapNotNull { QuestDay.parse(it) }.forEach { quests[it.date] = it }
            read("bingo.csv").lineSequence().mapNotNull { BingoKept.parse(it) }.forEach { cards[it.date] = it }
            quest = QuestRun.parse(read("quest.txt").trim().ifEmpty { null })
        }
        // the first tick (with the app's real state) works it out; nothing is shown before then
    }

    override fun onSecond(now: Long, s: UiState) {
        val running = synchronized(lock) { quest?.let { it.end == null } == true }
        if (now - lastCheck < if (running) QUEST_TICK_MS else TICK_MS) return
        lastCheck = now
        refresh(s)
    }

    private fun saveQuest() {
        val q = synchronized(lock) { quest }
        write("quest.txt", q?.line()?.plus("\n") ?: "")
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.DayGames) return
        val now = System.currentTimeMillis()
        when (val g = c.c) {
            DayGamesCmd.Cleared -> {
                synchronized(lock) { logs.clear(); quests.clear(); cards.clear(); quest = null }
                kcalRows = null; kcalAt = 0L; lastRecent = 0L
                Out.set { it.copy(dayGames = DayGamesUi()) }
                refresh(Out.ui())
            }
            DayGamesCmd.Refresh -> refresh(Out.ui())
            is DayGamesCmd.QuestStart -> {
                if (Out.ui().burn.ins?.fasting?.since == null) return
                val t = g.target.takeIf { it in DayGamesMath.TARGETS } ?: return
                synchronized(lock) { if (quest?.end == null && quest != null) return; quest = QuestRun(now, t) }
                saveQuest()
                refresh(Out.ui())
            }
            DayGamesCmd.QuestPause -> {
                synchronized(lock) { quest?.takeIf { it.end == null && !it.paused }?.let { quest = it.copy(pauses = it.pauses + (now to null)) } }
                saveQuest()
                refresh(Out.ui())
            }
            DayGamesCmd.QuestResume -> {
                synchronized(lock) {
                    quest?.takeIf { it.paused }?.let { q -> quest = q.copy(pauses = q.pauses.dropLast(1) + (q.pauses.last().first to now)) }
                }
                saveQuest()
                refresh(Out.ui())
            }
            DayGamesCmd.QuestQuit -> {
                synchronized(lock) {
                    quest?.takeIf { it.end == null }?.let { q ->
                        val closed = if (q.paused) q.pauses.dropLast(1) + (q.pauses.last().first to now) else q.pauses
                        quest = q.copy(pauses = closed, end = now)
                    }
                }
                saveQuest()
                refresh(Out.ui())
            }
        }
    }

    /** Works everything out off the main thread with the newest state (one run at a time; a call while busy runs once more). */
    private fun refresh(s: UiState) {
        synchronized(this) {
            pending = s
            if (busy) { again = true; return }
            busy = true
        }
        val t = Thread {
            try {
                while (true) {
                    val st = synchronized(this) { again = false; pending } ?: break
                    try { work(st) } catch (_: Exception) {}
                    synchronized(this) { if (!again) { busy = false; return@Thread } }
                }
            } finally {
                synchronized(this) { busy = false }
            }
        }
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    private fun work(s: UiState) {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        // 5.2 V10 (B11): the day you lived, its minutes counted from the date's midnight (DayClock.padded), so a minute still
        // reads as its clock time; the board's hours run on past 24:00 to the day's end
        val end = DayClock.endMin
        val today = DayClock.dayOfMs(now, zone, end)
        val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val n = DayClock.paddedMinutes(today, zone, end)
        val hours = 24 + end / 60
        val upTo = ((now - dayStart) / 60_000L).toInt().coerceIn(0, n)
        val e = Engine.peek()
        val z = s.zones
        val tags = DayTags.now.keys
        val recs = try { e?.dayRecs() } catch (_: Exception) { null }.orEmpty()
        val byDate = recs.associateBy { it.date }

        // 1. the kept days: filled in from the band's minutes (84 days back once; the 2 newest again every 30 minutes)
        val have = synchronized(lock) { HashMap(logs) }
        if (z != null && e != null) {
            var changed = false
            val recent = if (now - lastRecent >= RECENT_MS || recentDay != today) listOf(today.minusDays(1), today.minusDays(2)) else emptyList()
            val need = ((1..DayGamesMath.BACKFILL.toLong()).map { today.minusDays(it) }.filter { it !in have } + recent).distinct()
            if (need.isNotEmpty()) {
                val mins = try { e.minutesRange(need.min(), need.max().plusDays(if (end == 0) 0 else 1)) } catch (_: Exception) { emptyMap() }
                for (d in need) {
                    val nd = DayClock.paddedMinutes(d, zone, end)
                    val ds = d.atStartOfDay(zone).toInstant().toEpochMilli()
                    val wake = DayGamesMath.wakeOn(d, byDate, zone) ?: DayGamesMath.usualWake(byDate, d, zone) ?: DayGamesMath.DEFAULT_WAKE
                    val bed = DayGamesMath.bedOn(d, byDate, zone) ?: DayGamesMath.usualBed(byDate, d, zone) ?: DayGamesMath.DEFAULT_BED
                    val runsD = s.burn.runs.filter { DayClock.dayOfMs(it.start, zone, end) == d }
                    val log = DayGamesMath.logOf(d, DayClock.padded(d, zone, { c -> mins[c] }, end)?.hr, nd, z, wake, bed, DayGamesMath.circuitSpans(runsD, ds, nd), hours)
                    have[d] = log.copy(boss = have[d]?.boss ?: ' ')
                    changed = true
                }
                lastRecent = now
                recentDay = today
            }
            for (k in 1..DayGamesMath.JUDGE_BACK) {
                val d = today.minusDays(k.toLong())
                val l = have[d] ?: continue
                if (l.boss != ' ' && k > 2) continue
                val j = DayGamesMath.judge(d, have, tags)
                if (j != l.boss) { have[d] = l.copy(boss = j); changed = true }
            }
            for (d in have.keys.toList()) {
                val l = have[d] ?: continue
                if (d.isBefore(today.minusDays(DayGamesMath.KEEP_DAYS.toLong()))) { have.remove(d); changed = true }
                else if (d.isBefore(today.minusDays(DayGamesMath.CUM_DAYS.toLong())) && l.cum.isNotEmpty()) { have[d] = l.copy(cum = emptyList()); changed = true }
            }
            if (changed) {
                synchronized(lock) { logs.clear(); logs.putAll(have) }
                write("days.csv", have.values.sortedBy { it.date }.joinToString("") { it.line() + "\n" })
            }
        }

        // 2. today: the merged heart minutes (live and synced), the band's step minutes, today's circuits
        // the merged heart day runs from the day's end: moved to the minutes from the date's midnight (DayClock.padInts)
        val heart = s.heartToday?.takeIf { it.date == today }
        val todayMin = DayClock.padded(today, zone, { c ->
            s.history?.todayMin?.takeIf { it.date == c } ?: try { e?.minutesRange(c, c)?.get(c) } catch (_: Exception) { null }
        }, end)
        val hr: IntArray = heart?.bpm?.let { DayClock.padInts(it, today, zone, end) } ?: todayMin?.hr ?: IntArray(0)
        val stepMin = todayMin?.steps
        val runsToday = s.burn.runs.filter { DayClock.dayOfMs(it.start, zone, end) == today }
        val circ = DayGamesMath.circuitSpans(runsToday, dayStart, n)

        val sleepEnd = s.history?.sleepEnd?.takeIf { DayClock.dayOf(it, zone, end) == today }
        val (wake, wakeFrom) = when {
            sleepEnd != null -> sleepEnd.atZone(zone).let { it.hour * 60 + it.minute } to "your band's sleep"
            DayGamesMath.wakeOn(today, byDate, zone) != null -> DayGamesMath.wakeOn(today, byDate, zone)!! to "your band's sleep"
            DayGamesMath.usualWake(byDate, today, zone) != null -> DayGamesMath.usualWake(byDate, today, zone)!! to "your usual wake; no sleep from your band today yet"
            else -> DayGamesMath.DEFAULT_WAKE to "the default; no sleep from your band yet"
        }
        val (bed, bedFrom) = DayGamesMath.usualBed(byDate, today, zone)?.let { it to "the middle of your last 14 nights" }
            ?: (DayGamesMath.DEFAULT_BED to "the default; no bedtimes from your band yet")

        val labP = s.lab.prefs
        val energy0 = RaidEnergy(null, LiveBurn.weight(s, labP[LiveBurn.PREF_KG]), s.age, LiveBurn.sexOf(labP[LiveBurn.PREF_SEX]))
        val board0 = z?.let { DayGamesMath.board(today, hr, upTo, it, circ, wake, bed, wakeFrom, bedFrom, energy0, hours) }
        var board = board0
        if (z != null && e != null && board0 != null && board0.raids.isNotEmpty()) {
            if (kcalDay != today || now - kcalAt >= KCAL_MS) {
                kcalAt = now
                kcalDay = today
                kcalRows = try {
                    kotlinx.coroutines.runBlocking { e.bandKcal(Instant.ofEpochMilli(dayStart), Instant.ofEpochMilli(now)) }
                } catch (_: Exception) { null }
            }
            val perMin = kcalRows?.let { DayGamesMath.bandKcal(it, dayStart, n) }
            if (perMin != null) board = DayGamesMath.board(today, hr, upTo, z, circ, wake, bed, wakeFrom, bedFrom, RaidEnergy(perMin, energy0.kg, energy0.age, energy0.male), hours)
        }
        val logsNow = synchronized(lock) { HashMap(logs) }
        val boss = z?.let { DayGamesMath.boss(today, DayGamesMath.activeCum(hr, it, upTo), upTo, logsNow, tags) }

        // 3. X2: the quest (its minutes from the band's heart minutes; yesterday's for a quest started before midnight)
        val since = s.burn.ins?.fasting?.since
        val band = DayGamesMath.burnBandOf(s) // round 6 C-146: the zones' own maximum
        var q = synchronized(lock) { quest }
        var qMin = 0
        var qDone: Long? = null
        var qHrr: Double? = null
        var questChanged = false
        if (q != null && q.end == null && since == null) { q = q.copy(end = now); questChanged = true }
        if (q != null) {
            // 5.2 V10 (B11): a quest belongs to the day you lived it started in; minutes before today's start come from the days before
            val qDay = DayClock.dayOfMs(q.start, zone, end)
            val todayFrom = DayClock.startMs(today, zone, end)
            val older = if (q.start < todayFrom) try {
                val got = e?.minutesRange(qDay, today).orEmpty()
                DayClock.paddedAll((0..java.time.temporal.ChronoUnit.DAYS.between(qDay, today.minusDays(1))).map { qDay.plusDays(it) }, zone, { c -> got[c] }, end)
            } catch (_: Exception) { null }.orEmpty() else emptyMap()
            val hrAt: (Long) -> Int = { k ->
                val t = k * 60_000L
                if (t >= todayFrom) hr.getOrElse(((t - dayStart) / 60_000L).toInt()) { 0 }
                else {
                    val d = DayClock.dayOfMs(t, zone, end)
                    val m = older[d]
                    val i = ((t - d.atStartOfDay(zone).toInstant().toEpochMilli()) / 60_000L).toInt()
                    m?.hr?.getOrElse(i) { 0 } ?: 0
                }
            }
            if (band != null) {
                val (mins, doneAt, med) = DayGamesMath.questCount(q, now, band.first, band.second, hrAt, z)
                qMin = mins; qDone = doneAt; qHrr = med
                if (doneAt != null && q.end == null) { q = q.copy(end = doneAt); questChanged = true }
                val kept = QuestDay(qDay, q.target, mins, mins >= q.target)
                synchronized(lock) {
                    // the day's better quest stays: a met target over one not met, else the most minutes
                    val old = quests[qDay]
                    if (old != kept && (old == null || (kept.done && !old.done) || (kept.done == old.done && kept.minutes >= old.minutes))) {
                        quests[qDay] = kept
                        write("quests.csv", quests.values.sortedBy { it.date }.filter { !it.date.isBefore(today.minusDays(DayGamesMath.KEEP_DAYS.toLong())) }.joinToString("") { it.line() + "\n" })
                    }
                }
            }
            if (q.end != null && qDay != today) { q = null; questChanged = true }
        }
        if (questChanged) {
            synchronized(lock) { quest = q }
            saveQuest()
        }
        val qView = QuestView(since != null, since, band?.first, band?.second, q, qMin, qDone, qHrr)

        // 4. X9: today's card (kept once drawn, ticks only added)
        val needs = HashSet<BingoNeed>()
        if (s.burn.meals.on || s.burn.ins?.walks?.isNotEmpty() == true) needs += BingoNeed.MEALS
        if (s.history?.floors != null || s.history?.trends?.get(Kind.FLOORS)?.isNotEmpty() == true) needs += BingoNeed.FLOORS
        if (z != null) needs += BingoNeed.ZONES
        val yesterday = today.minusDays(1)
        val bedGoal = s.out.games.week?.goals?.firstOrNull { it.kind == GoalKind.BED }?.target
            ?: s.out.plans.promises.firstOrNull { it.kind == PromiseKind.BED && it.date == yesterday }?.min?.let { ((it - 18 * 60) % 1440 + 1440) % 1440 }
        if (bedGoal != null) needs += BingoNeed.BEDGOAL
        if (recs.any { it.night != null && !it.date.isBefore(today.minusDays(14)) } || s.history?.sleepMin != null) needs += BingoNeed.SLEEP
        if (s.history?.steps != null || stepMin != null) needs += BingoNeed.STEPS
        if (s.age != null) needs += BingoNeed.AGE
        val night = byDate[today]?.night
        val sleepStart = (if (sleepEnd != null) s.history?.sleepStart else null) ?: night?.start
        val asleep = (if (sleepEnd != null) s.history?.sleepMin else null) ?: night?.asleep
        val labKeys = s.lab.results.filter { DayClock.dayOfMs(it.t, zone, end) == today }.map { it.key }.toSet()
        val mealWalk = s.burn.ins?.walks?.any { it.done == true && DayClock.dayOfMs(it.meal, zone, end) == today } == true
        // C-16: the day's steps and floors only from a day read today (just after midnight it is still yesterday's)
        val hToday = DayGamesMath.readToday(s.history?.readAt, today, zone, end)
        val bi = BingoIn(
            upTo, if (hToday) s.history?.steps?.toInt() else null, stepMin, hr, z, band?.first, band?.second, circ.map { it.first }, mealWalk,
            if (hToday) s.history?.floors else null, sleepStart?.let { Challenges.bedMin(it, zone) }, bedGoal, asleep, labKeys, board?.raids?.size ?: 0,
        )
        val keptCard = synchronized(lock) { cards[today] }
        val card = DayGamesMath.card(today, keptCard, needs, bi)
        if (card != null) {
            val k = BingoKept(today, card.tasks.map { it.id }, DayGamesMath.mask(card.ticked))
            if (k != keptCard) synchronized(lock) {
                cards[today] = k
                write("bingo.csv", cards.values.filter { !it.date.isBefore(today.minusDays(DayGamesMath.KEEP_DAYS.toLong())) }.sortedBy { it.date }.joinToString("") { it.line() + "\n" })
            }
        }
        val (canTick, lack) = DayGamesMath.drawable(needs)

        // 5. runs and bests, then the screens
        val (qs, cs) = synchronized(lock) { HashMap(quests) to HashMap(cards) }
        val sums = DayGamesMath.sums(today, logsNow, qs, cs, tags, board, qView, card, boss)
        Out.set {
            it.copy(dayGames = DayGamesUi(
                ready = true, day = today, zones = z != null, board = board, quest = qView, card = card,
                cardHave = if (card == null) canTick else 0, cardMissing = if (card == null) lack else emptyList(), boss = boss, sums = sums,
            ))
        }
    }
}
