package com.aktcl.aron.rules

/**
 * Astha gift eligibility of one outlet for one quarter (D-MONEY-04, vendor rule, D-OWNER-FOLLOW-APSIS-01): the outlet is eligible when its VOLUME achievement is at least 100 percent
 * AND its MEMO achievement is at least 100 percent, judged on the QUARTER (the months' targets and achievements added), never the month. The volume test is on the total of the
 * cigarette brands up to the quarter 2026-Q3 and on EACH brand that has a target from 2026-Q4 ([EACH_BRAND_FROM]).
 *
 * The phone (from the rows it holds, local memos included) and the server (from `app.astha_target` and the stored memos) call this ONE function with the same rows, so they cannot drift;
 * shared vectors in `contract/fixtures/astha-eligibility-vectors.json`. Integer thousandths of a stick (the unit of `AsthaRow` and of the server's `std_*` after a decimal-3 parse), no float.
 *
 * Offline first: the answer is only ever "eligible so far". [Verdict.NOT_YET] disables the choice on the phone and HOLDS a choice on the server for a reviewer (never a silent drop: the
 * phone's figures can be stale offline). [Verdict.UNKNOWN] is "no target to judge" (no volume target and no memo target in the rows): nothing is invented, the choice goes as before.
 * Not stated by the vendor and so NOT built: when in the quarter the gift may be chosen (the open-quarter window of the gift choice is kept).
 */
object AsthaEligibility {
    /** The first quarter judged brand by brand (the vendor: total cigarettes up to Q3 2026, EACH brand from Q4 2026). */
    const val EACH_BRAND_FROM: String = "2026-Q4"

    enum class Verdict { ELIGIBLE, NOT_YET, UNKNOWN }

    /** One target row of the quarter for ONE outlet: [brandId] null is the All Brand (memo) row. Volumes in thousandths of the base unit. */
    data class Row(val brandId: Long?, val stdTargetMilli: Long, val stdAchievedMilli: Long, val memoTarget: Long, val memoAchieved: Long)

    /** True when [quarterKey] (`YYYY-Qn`) is judged brand by brand. A key that does not parse is judged as the old total rule never would: brand by brand is the stricter and the current one. */
    fun eachBrand(quarterKey: String): Boolean = quarterKey >= EACH_BRAND_FROM // `YYYY-Qn` sorts as the quarters do

    fun of(quarterKey: String, rows: List<Row>): Verdict {
        val perBrand = rows.filter { it.brandId != null }.groupBy { it.brandId }
            .mapValues { (_, r) -> r.fold(0L to 0L) { a, x -> checkedAdd(a.first, x.stdTargetMilli) to checkedAdd(a.second, x.stdAchievedMilli) } }
            .filterValues { it.first > 0L }
        // Memo figures live on the All Brand (brand-null) row only: memo_achieved is joined to that row alone, and the Astha report and the phone's All Brand row read it alone.
        val memoRows = rows.filter { it.brandId == null }
        val memoTarget = memoRows.fold(0L) { a, r -> checkedAdd(a, r.memoTarget) }
        val memoAchieved = memoRows.fold(0L) { a, r -> checkedAdd(a, r.memoAchieved) }
        // A list without brands sets one volume target for all cigarettes on the All Brand row (D-ASTHA-LIST-02); it counts only where no brand has a target.
        val allTarget = memoRows.fold(0L) { a, r -> checkedAdd(a, r.stdTargetMilli) }
        val allAchieved = memoRows.fold(0L) { a, r -> checkedAdd(a, r.stdAchievedMilli) }
        if (perBrand.isEmpty() && allTarget <= 0L && memoTarget <= 0L) return Verdict.UNKNOWN
        val volumeOk = when {
            perBrand.isEmpty() -> allAchieved >= allTarget // no volume target: nothing to reach
            eachBrand(quarterKey) -> perBrand.values.all { it.second >= it.first }
            else -> perBrand.values.sumOf { it.second } >= perBrand.values.sumOf { it.first }
        }
        val memoOk = memoTarget <= 0L || memoAchieved >= memoTarget
        return if (volumeOk && memoOk) Verdict.ELIGIBLE else Verdict.NOT_YET
    }
}
