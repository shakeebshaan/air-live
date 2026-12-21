package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId

/*
 * 6.0 critic round 5 (C-77): every page that says whether a day reached the step goal judges it as Records' run does
 * (Insights.records): the day's MERGED steps (the phone's total where it is higher than the band's, a phone-only day
 * included; today = StepsNow, the number MOVE shows) against THAT day's goal (stepGoalOf: its own week's goal, never
 * today's eased one). The Records page's calendar and header, its milestones, Your week story and WEEK's weeks board read
 * these, so a goal eased on a low-readiness morning or raised this week never re-judges the days before it.
 */
internal object GoalDays {
    /** Each day's merged steps over [year] (RlWeekVs.merged), today's from StepsNow when [today] is the open day. */
    fun steps(s: UiState, year: List<DayRec>, today: LocalDate?, zone: ZoneId): Map<LocalDate, Int> {
        val out = HashMap<LocalDate, Int>()
        for (r in RlWeekVs.merged(year, s.phoneDays)) r.steps?.let { out[r.date] = it }
        if (today != null) StepsNow.steps(s, today, zone)?.let { out[today] = maxOf(out[today] ?: 0, it.toInt()) }
        return out
    }

    /** Whether [steps] reached [goal] (at least 1). */
    fun met(steps: Int?, goal: Int): Boolean = steps != null && steps >= goal.coerceAtLeast(1)

    /** "8,000+ steps" while every day in the run had one goal, else "your step goal" (each day at its own). */
    fun runWhat(r: Records): String = if (r.oneGoal) "${Fmt.count(r.goal)}+ steps" else "your step goal"

    /**
     * Round 5 C-97 / C-116: "N of M days" at their own goal over [days]: days up to [today], today ([open]) counted only once
     * it reaches its goal (it is not over yet). Your week story and the Today tab's Your week card read this one count.
     */
    fun count(by: Map<LocalDate, Int>, days: List<LocalDate>, today: LocalDate, open: LocalDate?, goalOf: (LocalDate) -> Int): Pair<Int, Int> {
        val over = days.count { d -> !d.isAfter(today) && met(by[d], goalOf(d)) }
        val todayOpen = open != null && open in days && !met(by[open], goalOf(open))
        return over to (days.count { !it.isAfter(today) } - if (todayOpen) 1 else 0)
    }

    /** Round 6 C-149: Records' run as it stands now ([r]), its days newest first, and the merged steps it was counted on. */
    data class RunNow(val r: Records, val run: List<LocalDate>, val by: Map<LocalDate, Int>)

    /**
     * Round 6 C-149: Records' header, streak rows and (i) sum counted as the calendar and the milestones count: each day's
     * merged steps, today's from StepsNow (MOVE's number now, not the insights' last snapshot), so the header never lags the
     * calendar. A run that reaches back to the oldest day the page holds while the insights counted a longer one (a run
     * older than the year the page holds) keeps the insights' own count. Null without records.
     */
    fun recordsNow(s: UiState, ins: Ins, zone: ZoneId, r0: Records? = ins.records): RunNow? {
        val r = r0 ?: return null
        val by = steps(s, ins.year, if (s.past) null else ins.today, zone)
        val first = by.keys.minOrNull() ?: return RunNow(r, emptyList(), by)
        val goalOf = stepGoalOf(s)
        val now = Insights.runBack(ins.today, first, s.out.tags.tags.keys, { d -> met(by[d], goalOf(d)) }, goalOf)
        if (now.days.lastOrNull() == first && r.current > now.days.size) return RunNow(r, now.days, by)
        val n = now.days.size
        val best = r.streak?.takeIf { it.third >= n } ?: now.days.takeIf { it.isNotEmpty() }?.let { Triple(it.last(), it.first(), n) }
        return RunNow(r.copy(current = n, frozen = now.frozen, oneGoal = now.goals.all { it == r.goal }, streak = best), now.days, by)
    }

    /** "at your goal of 8,000" when [goals] are one, else "at that day's goal". */
    fun atGoal(goals: Collection<Int>): String = goals.distinct().singleOrNull()?.let { "at your goal of ${Fmt.count(it)}" } ?: "at that day's goal"
}
