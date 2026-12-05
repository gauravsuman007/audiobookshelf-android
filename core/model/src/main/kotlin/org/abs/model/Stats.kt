package org.abs.model

import java.time.LocalDate

data class StatsSummary(
    val totalMinutes: Int, val daysListened: Int, val lastWeek: List<Pair<LocalDate, Int>>, val bestDayMinutes: Int,
    val dailyAverageMinutes: Int, val streak: Int, val weekMinutes: Int,
)

/** [days] maps ISO dates to seconds listened, as /me/listening-stats returns them. */
fun summarize(totalSeconds: Double, days: Map<String, Double>, today: LocalDate): StatsSummary {
    fun minutes(d: LocalDate) = ((days[d.toString()] ?: 0.0) / 60).toInt()
    val week = (6 downTo 0).map { today.minusDays(it.toLong()).let { d -> d to minutes(d) } }
    val listened = days.filterValues { it > 0 }
    // A streak survives until a full day is missed, so today without listening doesn't break it.
    var day = if ((days[today.toString()] ?: 0.0) > 0) today else today.minusDays(1)
    var streak = 0
    while ((days[day.toString()] ?: 0.0) > 0) { streak++; day = day.minusDays(1) }
    return StatsSummary(
        totalMinutes = (totalSeconds / 60).toInt(), daysListened = listened.size, lastWeek = week,
        bestDayMinutes = week.maxOf { it.second }, dailyAverageMinutes = week.sumOf { it.second } / 7,
        streak = streak, weekMinutes = week.sumOf { it.second },
    )
}
