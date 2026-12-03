package com.aktcl.aron.backend.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cash-back gift on the server (D-MONEY-03, row 49): the stated cash is the points at the stated rate, within the cap and within the redemption's own points. No database. */
class RedemptionCashChecksTest {
    private fun redemption(points: Long, cash: Long, mtk: Long, rate: Long = 2_000L): JsonObject = Json.parseToJsonElement(
        """{"outlet_id":10,"programme_id":3,"balance_before_points":500,"points_total":$points,"cash_points":$cash,"cash_mtk":$mtk,"cash_rate_mtk_per_point":$rate,"line_count":0,"confirmed_at":"2026-12-10T05:00:00.000Z"}""",
    ) as JsonObject
    private fun check(p: JsonObject, cap: Long = 199L, rate: Long? = null) = MemoChecks.recordMismatch("redemption", p, "r1", cap, rate)

    @Test fun aRedemptionWithNoCashIsUntouched() {
        assertNull(check(redemption(200, 0, 0, rate = 0))) // what every build before cash-back sends
        assertNull(check(redemption(200, 0, 0)))
    }

    @Test fun cashIsPointsTimesTheRateInIntegerMilliTaka() {
        assertNull(check(redemption(50, 50, 100_000)))        // 50 points x 2 Tk
        assertNull(check(redemption(199, 199, 398_000)))      // the cap exactly
        assertNotNull(check(redemption(50, 50, 100_001)))     // one milli-taka off
        assertTrue(check(redemption(50, 50, 99_000))!!.startsWith("redemption r1: cash_mtk 99000, recomputed 100000"))
    }

    @Test fun moreThanTheCapIsHeldNotDropped() {
        val why = check(redemption(200, 200, 400_000))
        assertNotNull(why); assertTrue(why!!.contains("above the cap 199"), why)
        assertNull(check(redemption(200, 200, 400_000), cap = 300)) // the cap is the config's, read at ingest
    }

    @Test fun aSelfConsistentCashAtAnotherRateThanTheConfiguredOneIsHeld() {
        // D-MONEY-09: 199 points at a stated rate of 5000 is 995,000 and adds up, but the configured rate is 2000 (398,000): held
        val why = check(redemption(199, 199, 995_000, rate = 5_000), rate = 2_000)
        assertNotNull(why); assertTrue(why!!.contains("not the configured rate 2000"), why)
        assertNull(check(redemption(199, 199, 398_000), rate = 2_000))
        assertNull(check(redemption(200, 0, 0, rate = 0), rate = 2_000)) // no cash: the rate is not judged
        assertNull(check(redemption(199, 199, 995_000, rate = 5_000), rate = 5_000)) // a wing's own rate is the one passed in
    }

    @Test fun aRateOrCapChangedAfterThePhonesBundleIsStillAccepted() {
        // D-MONEY-13: the configured rate went 2000 -> 2500 after the bundle; the phone paid 50 x 2000 = 100,000, which adds up
        assertNotNull(check(redemption(50, 50, 100_000), rate = 2_500)) // judged against 2500 alone: held
        assertNull(MemoChecks.recordMismatch("redemption", redemption(50, 50, 100_000), "r1", 199L, 2_500L, otherRates = setOf(2_000L, 2_500L)))
        // a rate never in force in the window is still held, and the arithmetic is never relaxed
        assertNotNull(MemoChecks.recordMismatch("redemption", redemption(199, 199, 995_000, rate = 5_000), "r1", 199L, 2_500L, otherRates = setOf(2_000L, 2_500L)))
        assertNotNull(MemoChecks.recordMismatch("redemption", redemption(50, 50, 100_001), "r1", 199L, 2_500L, otherRates = setOf(2_000L, 2_500L)))
        // the cap was lowered 199 -> 100 after the bundle; 150 points paid under the old cap
        assertNotNull(check(redemption(150, 150, 300_000), cap = 100))
        assertNull(MemoChecks.recordMismatch("redemption", redemption(150, 150, 300_000), "r1", 100L, null, otherCaps = setOf(199L, 100L)))
        assertNotNull(MemoChecks.recordMismatch("redemption", redemption(10, 20, 40_000), "r1", 100L, null, otherCaps = setOf(199L))) // cp > points_total stays held
    }

    @Test fun cashCannotExceedThePointsOfTheRedemption() {
        assertTrue(check(redemption(10, 20, 40_000))!!.contains("more than points_total"))
    }

    @Test fun anUnreadableCashMemberIsHeld() {
        val p = Json.parseToJsonElement("""{"points_total":10,"cash_points":"x"}""") as JsonObject
        assertNotNull(check(p))
    }

    @Test fun otherTypesAreNotAffected() {
        assertNull(MemoChecks.recordMismatch("redemption_line", redemption(50, 50, 1), "x"))
    }
}
