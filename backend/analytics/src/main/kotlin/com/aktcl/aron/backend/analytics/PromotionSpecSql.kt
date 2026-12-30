package com.aktcl.aron.backend.analytics

/**
 * One definition of the promotion rows of docs/reports/09-promotion.md, shared by the `promotion` report (the spec grain: date x route x promotion x discount
 * type, per category, streamed export) and by `getPromotionReport` (the `category` filter and the `discount_type` grouping). Every figure is read through the
 * stable views `dw.v_memo_promotion` (the promotion rows of ACTIVE memos only: a voided, superseded or data-voided memo or row is never counted, so an edited
 * memo is counted once, as its latest version), `dw.v_offer_version` (the rule the row was priced with), `dw.v_memo_line` and `dw.v_dim_product`.
 *
 * What a row is (D-REPORT-PROMO-01):
 *  - Discount type. A `free_goods` row of an offer whose version carries `cross_sku: true` is `Product Discount` (a free product of another kind, train 153 cross-SKU
 *    free goods); any other `free_goods` row is `Gift` (the same product, more of it); an `offer` row (percent, per unit, slab, stacked, entire memo) is `Absolute Cash`.
 *    Ladder offers (lane promo-engine-2, contract 1.59.0, tier, prize and gift of the row itself): a row a prize draw gave is `Card` whatever it gave; a gift row
 *    (`gift_id`) is `Gift`; a free SKU of a ladder tier is `Product Discount`; ladder cash is `Absolute Cash`.
 *  - `basis_qty_base` is the bought quantity the offer was measured on for the row (the vendor's Sales_Volume). Rows of one offer on one memo line (or on the memo,
 *    for a memo-level offer) repeat it, so a caller takes it once per (memo, offer, line), never as a plain sum of rows. The phone stores it for ladder offers only;
 *    a row without it takes the quantity of the bought line it names (D-PORTAL-PARITY-21). An entire-memo row names no line and stays empty.
 *  - Category: the category of the BOUGHT line (the memo line the row names by `line_no`), so a lighter bought with a free match product counts as a Lighter
 *    promotion and the free match box is its Volume. A row that names no line falls back to the category of its own SKU. An ENTIRE-MEMO row has neither a
 *    line nor a SKU: it takes the category with the largest gross on the memo's sale lines (ties: the smallest category code), so it is counted once, in one category,
 *    never split and never repeated in two downloads.
 *  - No double count: a stacked pair is two rows (two offers, two amounts on one line) and both are real cost; the join to the bought line is on the memo's unique
 *    (memo, line_no), at most one line per row; the figures are sums of row quantities and values, never of a joined line.
 *  - Volume = free units (the free-goods rows, in base units of the reward SKU), Value = taka given back (the offer rows, milli-taka). A row group with neither is left out.
 *
 * The caller adds the scope, date, category and brand clauses; the CTE exposes `pr`.
 */
internal object PromotionSpecSql {
    const val DISCOUNT_TYPES = "Absolute Cash, Card, Gift, Product Discount"

    private const val CATEGORY_JOIN = """
            LEFT JOIN dw.v_dim_product bp ON bp.sku_id = coalesce(bl.sku_id, v.sku_id)
            LEFT JOIN LATERAL (
              SELECT p2.category_id, p2.category_code
                FROM dw.v_memo_line l2 JOIN dw.v_dim_product p2 ON p2.sku_id = l2.sku_id
               WHERE v.sku_id IS NULL AND bl.sku_id IS NULL AND l2.memo_client_uuid = v.memo_client_uuid AND l2.business_date = v.business_date
                 AND l2.line_kind = 'sale' AND NOT l2.voided
               GROUP BY p2.category_id, p2.category_code ORDER BY sum(l2.gross_mtk) DESC, p2.category_code LIMIT 1) mp ON true"""

    /**
     * `pr`: one row per effective promotion row with its discount type and category. `scopeWhere` is the full WHERE of the inner select (scope, dates, brand cut).
     * The rows of the scope are picked first (`pv`, a step of its own): the planner otherwise looked up the bought line for every wing and dropped the others last.
     * With [category] false the category columns are null: a caller that neither shows nor filters it must not pay for a look at the memo's lines per row.
     */
    fun prCte(scopeWhere: String, category: Boolean = true): String =
        """
        pv AS MATERIALIZED (SELECT v.* FROM dw.v_memo_promotion v WHERE v.is_effective AND $scopeWhere),
        pr AS (
          SELECT true AS is_effective, v.discount_id, v.memo_id, v.business_date, v.route_id, v.zone_id, v.territory_id, v.division_id, v.wing_id, v.kind, v.offer_id, v.brand_id, v.qty_base, v.value_mtk,
                 v.line_no, coalesce(vt.basis_qty_base, bl.qty_base) AS basis_qty_base,
                 CASE WHEN vt.prize_no IS NOT NULL THEN 'Card'
                      WHEN vt.gift_id IS NOT NULL THEN 'Gift'
                      WHEN v.kind = 'offer' THEN 'Absolute Cash'
                      WHEN vt.tier_no IS NOT NULL OR coalesce(ov.rule ->> 'cross_sku', 'false') = 'true' THEN 'Product Discount'
                      ELSE 'Gift' END AS discount_type,
                 ${if (category) "coalesce(bp.category_id, mp.category_id) AS category_id, coalesce(bp.category_code, mp.category_code) AS category_code" else "NULL::bigint AS category_id, NULL::text AS category_code"}
            FROM pv v
            LEFT JOIN dw.v_offer_version ov ON ov.offer_version_id = v.offer_version_id
            LEFT JOIN app.memo_discount vt ON vt.id = v.discount_id
            LEFT JOIN dw.v_memo_line bl ON bl.memo_client_uuid = v.memo_client_uuid AND bl.business_date = v.business_date AND bl.line_no = v.line_no AND bl.line_kind = 'sale'
                 AND (v.kind <> 'offer' OR v.sku_id IS NULL OR vt.basis_qty_base IS NULL)
            ${if (category) CATEGORY_JOIN else ""}
        )
        """.trimIndent()
}
