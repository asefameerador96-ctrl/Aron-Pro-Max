package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.NodeCalendar
import kotlinx.datetime.toKotlinLocalDate
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals

/** D-KPI-ABSENCE-01: the absence rule of the SR KPI dashboard (manual screen 60), without a database. Friday is the weekend. */
class SrKpiAbsenceTest {
    private val friday = setOf(kotlinx.datetime.DayOfWeek.FRIDAY)
    private fun cal(off: Set<String> = emptySet(), makeup: Set<String> = emptySet()) =
        NodeCalendar(friday, off.map { LocalDate.parse(it).toKotlinLocalDate() }.toSet(), makeup.map { LocalDate.parse(it).toKotlinLocalDate() }.toSet())
    private fun days(vararg d: String) = d.map(LocalDate::parse).toSet()
    private val jan = YearMonth.of(2027, 1)

    private fun absent(c: NodeCalendar, through: String, checkIns: Set<LocalDate> = emptySet(), from: String = "2027-01-01") =
        SrKpiAbsence.absentDays(c, jan, LocalDate.parse(from), LocalDate.parse(through), checkIns)

    @Test
    fun everyWorkingDayWithoutACheckInIsAbsentAndAFridayIsNot() {
        // 2027-01-01 is a Friday. Through Sunday the 10th: Sat 2, Sun 3, Mon 4, Tue 5, Wed 6, Thu 7, (Fri 8 weekend), Sat 9, Sun 10 = 8 working days.
        assertEquals(8, absent(cal(), "2027-01-10"))
        assertEquals(5, absent(cal(), "2027-01-10", days("2027-01-04", "2027-01-05", "2027-01-06")))
    }

    @Test
    fun aCheckInOnAWeekendDoesNotReduceTheCountAndHolidaysAndMakeUpDaysFollowTheCalendar() {
        assertEquals(8, absent(cal(), "2027-01-10", days("2027-01-01", "2027-01-08")))
        assertEquals(7, absent(cal(off = setOf("2027-01-05")), "2027-01-10"))
        assertEquals(9, absent(cal(makeup = setOf("2027-01-08")), "2027-01-10"), "a make-up Friday works")
    }

    @Test
    fun theWindowEndsAtThroughDateInclusive() {
        assertEquals(1, absent(cal(), "2027-01-02"))
        assertEquals(0, absent(cal(), "2027-01-02", days("2027-01-02")))
        assertEquals(0, absent(cal(), "2027-01-01"), "the 1st is a Friday: nothing yet")
    }

    @Test
    fun monthBoundaryTheFirstOfAMonthHasAnEmptyWindowAndDaysOfTheOtherMonthNeverCount() {
        // A bundle for Monday 2027-02-01 has through = 2027-01-31 (the last closed day): for month February the window is empty.
        val feb = YearMonth.of(2027, 2)
        assertEquals(0, SrKpiAbsence.absentDays(cal(), feb, LocalDate.parse("2027-02-01"), LocalDate.parse("2027-01-31"), emptySet()))
        // The day after: through = 1 Feb (Monday), one working day, absent without a check-in, present with one. A January check-in does not count for February.
        assertEquals(1, SrKpiAbsence.absentDays(cal(), feb, LocalDate.parse("2027-02-01"), LocalDate.parse("2027-02-01"), days("2027-01-31")))
        assertEquals(0, SrKpiAbsence.absentDays(cal(), feb, LocalDate.parse("2027-02-01"), LocalDate.parse("2027-02-01"), days("2027-02-01")))
        // A through_date past the month end is clamped to the month's last day: January 2027 has 26 working days (31 days, 5 Fridays).
        assertEquals(26, SrKpiAbsence.absentDays(cal(), jan, LocalDate.parse("2027-01-01"), LocalDate.parse("2027-02-20"), emptySet()))
        // A start before the month is clamped to the 1st.
        assertEquals(26, SrKpiAbsence.absentDays(cal(), jan, LocalDate.parse("2026-12-20"), LocalDate.parse("2027-01-31"), emptySet()))
    }

    @Test
    fun dhakaBusinessDateDecidesTheWindowNotTheUtcDate() {
        // 2027-01-31T19:00Z is 01:00 on 2027-02-01 in Dhaka: the bundle's last closed day is 2027-01-31 and February's window is still empty.
        val now = Instant.parse("2027-01-31T19:00:00Z")
        val through = SrMemoFigures.through(LocalDate.parse("2027-02-01"), now)
        assertEquals(LocalDate.parse("2027-01-31"), through)
        assertEquals(LocalDate.parse("2027-02-01"), BusinessDate.of(now.toEpochMilli()).let { LocalDate.of(it.year, it.monthNumber, it.dayOfMonth) })
        assertEquals(0, SrKpiAbsence.absentDays(cal(), YearMonth.of(2027, 2), LocalDate.parse("2027-02-01"), through, emptySet()))
        // Three hours earlier (16:00Z = 22:00 Dhaka on the 31st) the same bundle date cuts at the 30th.
        assertEquals(LocalDate.parse("2027-01-30"), SrMemoFigures.through(LocalDate.parse("2027-02-01"), Instant.parse("2027-01-31T16:00:00Z")))
    }

    @Test
    fun anSrWhoJoinedTheRouteMidMonthIsNotAbsentBeforeTheJoinDate() {
        // Joined on Thursday the 7th: Thu 7, Sat 9, Sun 10.
        assertEquals(3, absent(cal(), "2027-01-10", from = "2027-01-07"))
    }

    @Test
    fun limitOfReadsTheStoredValueAndFallsBackToTheManualsTwo() {
        assertEquals(2, SrKpiAbsence.limitOf("2"))
        assertEquals(5, SrKpiAbsence.limitOf("5"))
        assertEquals(0, SrKpiAbsence.limitOf("0"))
        assertEquals(31, SrKpiAbsence.limitOf("31"))
        assertEquals(2, SrKpiAbsence.limitOf("32"))
        assertEquals(2, SrKpiAbsence.limitOf("-1"))
        assertEquals(2, SrKpiAbsence.limitOf("\"x\""))
        assertEquals(2, SrKpiAbsence.limitOf(null))
        assertEquals(2, SrKpiAbsence.limitOf("not json"))
    }
}
