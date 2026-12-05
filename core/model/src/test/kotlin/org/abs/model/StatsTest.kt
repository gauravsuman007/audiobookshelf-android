package org.abs.model

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class StatsTest {
    private val today = LocalDate.of(2026, 3, 2)
    @Test fun summarisesWeekAndStreak() {
        val s = summarize(7200.0, mapOf("2026-03-01" to 600.0, "2026-02-28" to 1200.0, "2026-02-26" to 60.0, "2026-01-01" to 60.0), today)
        assertEquals(120, s.totalMinutes); assertEquals(4, s.daysListened); assertEquals(2, s.streak)
        assertEquals(7, s.lastWeek.size); assertEquals(20, s.bestDayMinutes); assertEquals(31, s.weekMinutes); assertEquals(4, s.dailyAverageMinutes)
    }
    @Test fun emptyHistory() { val s = summarize(0.0, emptyMap(), today); assertEquals(0, s.streak); assertEquals(0, s.bestDayMinutes) }
}
