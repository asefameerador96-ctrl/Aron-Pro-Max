package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.AsthaQuarter
import com.aktcl.aron.rules.AsthaEligibility
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jdbi.v3.core.Handle
import java.math.BigDecimal
import java.time.Instant

/**
 * The server's reading of [AsthaEligibility] (D-MONEY-04): the outlet's target rows of the quarter come from the SAME query the bundle's `astha_targets` use ([BundleProgrammes.asthaTargets]:
 * targets of `app.astha_target`, achievement from the stored active sale memos), so the figures the phone holds and the figures the server judges with are one definition. Only the OUTLET's own
 * rows count. No rows or no target: [AsthaEligibility.Verdict.UNKNOWN] (nothing is judged that has no target).
 */
object AsthaEligibilityRead {
    /** The rows of [outletId] for [quarter] as the shared rule takes them. */
    internal fun rows(h: Handle, routeId: Long, outletId: Long, quarter: AsthaQuarter): List<AsthaEligibility.Row> =
        BundleProgrammes.asthaTargets(h, listOf(routeId), listOf(outletId), quarter, Instant.now())
            .filter { (it["outlet_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() == outletId }
            .map { toRow(it) }

    internal fun toRow(o: JsonObject): AsthaEligibility.Row {
        fun milli(k: String): Long = BigDecimal((o[k] as? JsonPrimitive)?.contentOrNull ?: "0").movePointRight(3).toLong()
        fun n(k: String): Long = (o[k] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
        return AsthaEligibility.Row((o["brand_id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(), milli("std_target"), milli("std_achieved"), n("memo_target"), n("memo_achieved"))
    }

    /** The verdict for [outletId] on [routeId] for the quarter [quarterLabel] (`YYYY-Qn`); UNKNOWN when the label does not parse. */
    fun verdict(h: Handle, routeId: Long, outletId: Long, quarterLabel: String, startMonth: Int): AsthaEligibility.Verdict {
        val q = AsthaQuarter.parse(quarterLabel, startMonth) ?: return AsthaEligibility.Verdict.UNKNOWN
        return AsthaEligibility.of(q.label, rows(h, routeId, outletId, q))
    }
}
