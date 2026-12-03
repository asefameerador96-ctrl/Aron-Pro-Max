package com.aktcl.aron.feature.programmes

import com.aktcl.aron.rules.AsthaEligibility
import com.aktcl.aron.rules.AsthaQuarters

/**
 * "Eligible so far" for the Astha gift of one outlet on this phone (D-MONEY-04, row 39): the SAME shared rule as the server ([AsthaEligibility]) over the rows this phone holds for the quarter.
 *
 * Conservative by design: the phone may only say [AsthaEligibility.Verdict.NOT_YET] (which disables choosing) when it holds the WHOLE quarter for the outlet, every month of it present and not cut by
 * the bundle's bound. A missing month would drop its target and its achievement together and could make a legitimate outlet look short, so anything less than all the months is
 * [AsthaEligibility.Verdict.UNKNOWN] and the choice stays open: the server is the enforcer (it holds a choice that is not eligible on its own figures, for a reviewer).
 * This phone's own memos are in the rows for the current month ([AsthaLocal]); the other months are the bundle's or the ones kept from online reads.
 */
object GiftEligibility {
    fun verdict(data: AsthaData?, outletId: Long, quarterKey: String, startMonth: Int?): AsthaEligibility.Verdict {
        if (data == null || startMonth == null || quarterKey.isEmpty()) return AsthaEligibility.Verdict.UNKNOWN
        val months = AsthaQuarters.parse(quarterKey, startMonth)?.months ?: return AsthaEligibility.Verdict.UNKNOWN
        val mine = data.rows.filter { it.outletId == outletId && it.month in months }
        // every month of the quarter must be held and whole
        if (months.any { m -> data.cutShort(m) || mine.none { it.month == m } }) return AsthaEligibility.Verdict.UNKNOWN
        return AsthaEligibility.of(quarterKey, mine.map { AsthaEligibility.Row(it.brandId, it.stdTargetMilli, it.stdAchievedMilli, it.memoTarget, it.memoAchieved) })
    }
}
