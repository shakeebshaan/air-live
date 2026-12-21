package app.small.airlive

import java.time.LocalDate
import java.time.YearMonth

/*
 * The made-up state the 4.0 renders, the demo clip and the tests use (never a real person's data): the 3.2 sample linked
 * and live (battery 71 %), the 3.4 three-year history, and every permission on.
 */

/** 3.4's screens on the made-up three-year history (Sample34): the history views, a past day, the DATA decks. */
internal object Hist34 {
    // 6.0 row 8 (P-44): the one coherent sample day (Sample60)
    // round 4 P-65: the stored sleep scores, as the phone keeps them (SLEEP's usual score range reads them)
    // round 7 P-123 (3): Sleep rhythm's worst night of the week reads that same store, its last 8 weeks, as
    // ExperimentsAndroid hands it over (exp.scores), so the rhythm page never says the scores SLEEP shows are not kept
    val base: UiState = Sample60.coherent(Sample32.ui.copy(connected = true, hrStaleS = 0, batteryPct = 71)).copy(sleepScores = SeriesData.sleepScores(Sample34.scores))
        .let { b -> b.copy(out = b.out.copy(exp = b.out.exp.copy(scores = b.sleepScores.filterKeys { !it.isBefore(Sample34.today.minusDays(WorstNight.WEEKS * 7L)) }))) }
    private val cache = HashMap<String, SeriesData>()
    private val insCache = HashMap<LocalDate, Ins>()
    val keys: List<String> = Metrics.all.map { it.key }.filter { k -> runCatching { data(k) }.isSuccess }

    fun data(key: String): SeriesData = cache.getOrPut(key) { Sample34.series(key) }

    /** The screen's work as it stood at the end of [d]: the data up to that day only. */
    fun ins(d: LocalDate): Ins = insCache.getOrPut(d) {
        val upTo = Sample34.days.filter { !it.date.isAfter(d) }
        val w = (0L..ScoreHistory.MIN_WINDOW).mapNotNull { k -> d.minusDays(k).let { x -> Sample34.minutes(x)?.let { x to it } } }.toMap()
        // 6.0 C-79: as HistCtl.pastIns builds a past day: over (its 7 days end on it), with the workouts known by its end
        val end = ScoreHistory.endOf(d, Sample34.zone)
        val ws = (base.history?.workouts.orEmpty() + base.insight?.workouts?.items?.map { it.w }.orEmpty()).distinctBy { it.start }.filter { !it.start.isAfter(end) }
        Insights.compute(InsIn(upTo, w, end, Sample34.zone, Sample34.zones, 480, ws, past = true))
    }

    fun inputs(key: String, d: LocalDate): Pair<LocalDate, List<Part>>? = when (key) {
        "readiness" -> ins(d).readiness?.parts
        "sleepScore" -> ins(d).sleepScore?.parts
        "stressScore" -> ins(d).stressScore?.parts
        else -> null
    }?.let { d to it }

    val fill = FillUi(
        state = FillState(YearMonth.from(Sample34.first).minusMonths(3), 3, true, 41, YearMonth.from(Sample34.first), records = 1_912_400),
        allowed = true,
    )
    val store = StoreUi(Sample34.first, Sample34.days.size, Sample34.days.size, 1_448_000)
    /** Made-up apps (not real package names): the band's app, a phone step counter, a scale. */
    val origins: Map<Kind, Map<String, Int>> = linkedMapOf(
        Kind.HEART_RATE to mapOf("org.example.band" to 1_611_300),
        Kind.STEPS to mapOf("org.example.band" to 401_220, "org.example.phonesteps" to 88_410),
        Kind.SLEEP to mapOf("org.example.band" to 1_093),
        Kind.RESTING_HR to mapOf("org.example.band" to 1_101),
        Kind.HRV to mapOf("org.example.band" to 1_088),
        Kind.SPO2 to mapOf("org.example.band" to 1_079),
        Kind.WEIGHT to mapOf("org.example.scale" to 152),
    )
    val meter = MeterUi(
        on = true, hz = 120f, topHz = 120f,
        pages = listOf(
            PageFrames("LIVE", 4_210, 21, 6.25f, 7.75f, 11.5f, 1.0f),
            PageFrames("HISTORY", 2_874, 9, 6.0f, 7.5f, 9.75f, 0.0f),
            PageFrames("DATA", 960, 6, 6.5f, 8.25f, 14.25f, 1.0f),
        ),
    )

    fun ui(key: String? = null, inputsAt: LocalDate? = null, viewDay: LocalDate? = null, meter: MeterUi = MeterUi(hz = 60f, topHz = 120f)): UiState {
        val d = key?.let { data(it) }
        val past = viewDay?.let { v ->
            Past(v, PastDay.band(Sample34.days.firstOrNull { it.date == v }, Sample34.minutes(v), base.history?.source, v, Sample34.zone), ins(v))
        }
        return base.copy(
            hist = HistUi(
                open = key, data = d,
                weeks = d?.let { Rollups.of(it, Level.WEEK) }.orEmpty(), months = d?.let { Rollups.of(it, Level.MONTH) }.orEmpty(),
                inputs = if (key != null && inputsAt != null) inputs(key, inputsAt) else null,
                keys = keys, fill = fill, store = store, origins = origins, viewDay = viewDay, past = past, meter = meter,
            ),
        )
    }

}

/** Made-up beat-to-beat intervals (ms) around the sample's bpm, slightly uneven like a real heart. */
internal fun sampleRr(bpm: Int): IntArray {
    val base = 60_000 / bpm
    return IntArray(17) { base + listOf(-9, 4, 11, -3, -12, 6, 2, -6, 9, -1, 5, -8, 3, 7, -4, 0, -5)[it] }
}

/** Every permission on at Android 15 with Setup seen: what most renders show. */
internal object CS {
    val snap: PermSnapshot = allOn(35)
    val ui: UiState = Hist34.ui().copy(setup = SetupUi(snap = snap, seen = true), heartToday = SampleHeart.day(SampleHeart.today), live3 = SampleHeart.live3)
    /** The same with a number's history open (and its inputs on [inputsAt] for a score). */
    fun hist(key: String, inputsAt: LocalDate? = null, viewDay: LocalDate? = null): UiState = Hist34.ui(key, inputsAt, viewDay).copy(setup = ui.setup)
}

internal val noop40 = object : Actions {
    override fun scan() {}
    override fun connect(f: Found) {}
    override fun disconnect() {}
    override fun toggleRecord() {}
    override fun share() {}
    override fun openMap() {}
    override fun allowHistory() {}
    override fun refreshHistory() {}
}
