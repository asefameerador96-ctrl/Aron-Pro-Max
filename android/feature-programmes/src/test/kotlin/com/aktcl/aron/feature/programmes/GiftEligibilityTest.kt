package com.aktcl.aron.feature.programmes

import com.aktcl.aron.rules.AsthaEligibility.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** D-MONEY-04 on the phone: the shared rule over the rows the phone holds, and "unknown" (never "not yet") whenever the quarter is not wholly held. No Android needed. */
class GiftEligibilityTest {
    private fun eq(expected: Verdict, actual: Verdict, message: String = "") = assertEquals(message, expected, actual)

    private fun row(month: String, brand: Long?, target: Long, achieved: Long, memoT: Long = 0, memoA: Long = 0, outlet: Long = 10) =
        AsthaRow(7, outlet, brand, month, target, achieved, memoT, memoA, 0, 0, emptyList())

    private fun data(rows: List<AsthaRow>, cutMonths: Set<String> = emptySet()) = AsthaData(rows, null, cutMonths.isNotEmpty(), emptyMap(), truncatedMonths = cutMonths)

    private val q4 = listOf("2026-10", "2026-11", "2026-12")

    private fun wholeQuarter(achieved: Long, memoA: Long) = q4.flatMap { m -> listOf(row(m, 7, 400_000, achieved), row(m, null, 0, 0, 4, memoA)) }

    @Test fun aWholeQuarterThatReachedBothIsEligible() {
        eq(Verdict.ELIGIBLE, GiftEligibility.verdict(data(wholeQuarter(400_000, 4)), 10, "2026-Q4", 1))
    }

    @Test fun aWholeQuarterShortOnMemosOrVolumeIsNotYet() {
        eq(Verdict.NOT_YET, GiftEligibility.verdict(data(wholeQuarter(400_000, 3)), 10, "2026-Q4", 1), "memos 9 of 12")
        eq(Verdict.NOT_YET, GiftEligibility.verdict(data(wholeQuarter(399_999, 4)), 10, "2026-Q4", 1), "volume a hair short")
    }

    @Test fun aMissingMonthIsUnknownNeverNotYet() {
        val two = wholeQuarter(0, 0).filter { it.month != "2026-12" }
        eq(Verdict.UNKNOWN, GiftEligibility.verdict(data(two), 10, "2026-Q4", 1), "the third month is not on this phone: the verdict could be wrong")
    }

    @Test fun aMonthTheBundleCutShortIsUnknown() {
        eq(Verdict.UNKNOWN, GiftEligibility.verdict(data(wholeQuarter(0, 0), cutMonths = setOf("2026-11")), 10, "2026-Q4", 1))
    }

    @Test fun otherOutletsRowsAreNotCounted() {
        val others = wholeQuarter(999_999_999, 99).map { it.copy(outletId = 11) }
        eq(Verdict.UNKNOWN, GiftEligibility.verdict(data(others), 10, "2026-Q4", 1))
    }

    @Test fun noDataNoStartMonthNoQuarterIsUnknown() {
        eq(Verdict.UNKNOWN, GiftEligibility.verdict(null, 10, "2026-Q4", 1))
        eq(Verdict.UNKNOWN, GiftEligibility.verdict(data(wholeQuarter(0, 0)), 10, "2026-Q4", null))
        eq(Verdict.UNKNOWN, GiftEligibility.verdict(data(wholeQuarter(0, 0)), 10, "", 1))
    }
}
