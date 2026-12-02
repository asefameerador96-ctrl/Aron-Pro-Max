package com.aktcl.aron.feature.sale.domain

/**
 * The sales plan of the zone decides what the SR can sell (vendor rule, D-OWNER-FOLLOW-APSIS-01, supersedes "the bundle's `sales_plan_sku_ids` is read by nothing").
 * [plan] is the union of `sales_plan_sku_ids` over the held routes; EMPTY means no plan is known (an older server, a zone without one) and every SKU is offered.
 * [onTodaysMemos] are SKUs already on a memo of the day: they stay offered so an edit of a memo (or a reprint) never loses a line of a SKU the plan dropped since.
 * Returns the SKUs to offer, or null for "all".
 */
object SalesPlanFilter {
    fun offered(plan: Set<Long>, onTodaysMemos: Set<Long> = emptySet()): Set<Long>? = if (plan.isEmpty()) null else plan + onTodaysMemos
}
