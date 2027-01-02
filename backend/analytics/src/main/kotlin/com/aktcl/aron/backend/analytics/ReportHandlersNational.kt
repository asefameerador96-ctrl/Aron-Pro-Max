package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle

/*
 * Lane national-reports (contract 1.68.0): the national portal's report pages that were still missing. Every handler here goes through the one report engine
 * (scope, ordering, paging, masking, export, audit); nothing is a parallel mechanism. Where the model holds no data for a vendor column the column is listed and its
 * cells are null (never an invented rule); docs/status/national-reports.md lists them.
 */

/** Roles of the national pages: the report roles without BRAND (a brand team's reports are brand-cut reports only; these are not). */
internal val NATIONAL_ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

/**
 * The programme families the national pages offer as pick-lists. A family is a predicate over `app.programme` (alias `p`); the lists are data-driven (a new programme
 * of the family shows up by itself). The name patterns follow the captured vendor option labels; they are a derivation, not a stored mapping (status file, unverified).
 */
internal object ProgrammeFamilies {
    private val predicate: Map<String, String> = mapOf(
        "trend_setter" to "lower(p.name_en) LIKE 'trend setter%'",
        "maxim_trend_setter" to "lower(p.name_en) LIKE 'maxim trend setter%'",
        "superstar" to "(p.kind = 'superstar' OR lower(p.name_en) LIKE 'super star%')",
        "tri_max" to "(lower(p.name_en) LIKE 'avon aris%' OR lower(p.name_en) LIKE 'maxim tri max%')",
        "match_box_lifting_star" to "lower(p.name_en) LIKE 'match box lifting star%'",
        "gift_redemption" to "(p.kind = 'diamond_league' OR lower(p.name_en) LIKE 'diamond league%' OR lower(p.name_en) LIKE 'marise max%')",
    )

    fun has(name: String) = name in predicate
    fun pred(family: String): String = predicate.getValue(family)

    /**
     * The SELECT of the programme ids a run reads: the chosen programme (when it belongs to the family), else every programme of the family; [firstOnly] keeps the first
     * by start date (the vendor's default option). The id is a Long, so it is written as a literal.
     */
    fun ids(family: String, id: Long?, firstOnly: Boolean): String {
        val lit = id ?: 0L
        val base = "SELECT p.id FROM app.programme p WHERE ${pred(family)} AND ($lit = 0 OR p.id = $lit)"
        return if (firstOnly) "$base ORDER BY p.active_from, p.id LIMIT 1" else base
    }
}

internal object NatReportSql {
    /** The geography joins of an outlet (alias `o` already in the FROM): zone, territory, division, wing, the zone's house and the route. */
    const val OUTLET_JOINS = """JOIN app.zone z ON z.id = o.zone_id JOIN app.territory t ON t.id = z.territory_id JOIN app.division dv ON dv.id = t.division_id
        JOIN app.wing w ON w.id = dv.wing_id LEFT JOIN app.house hs ON hs.id = z.house_id LEFT JOIN app.route r ON r.id = o.route_id"""

    fun scope(ctx: ReportContext) = "${ctx.zoneClause("o.zone_id")} AND ${ctx.routeClause("o.route_id")}"

    /**
     * The enrolment CTEs of a campaign report. Members are the outlets enrolled in, or holding a target of, the programmes of [family]; the target is the programme's
     * latest monthly target up to the end of the period (a campaign of one month keeps answering after it); the achievement is the base quantity of the outlet's own
     * campaign SKUs (those with a SKU target row that month) and the distinct memos carrying one, over the period (SrCampaigns.kt definition). [rewardPeriod] reads the
     * programme's own dates instead of the request period (the Superstar Reward sheet has no date filter).
     */
    private fun ruleOf(rules: String, key: String) = "CASE WHEN $rules->>($key) ~ '^[0-9]{1,9}([.][0-9]{1,3})?$' THEN ($rules->>($key))::numeric END"
    private fun rule(key: String) = ruleOf("p.rules", "'$key'")

    /** 'Yes' for every member of a campaign that sets no criteria (the vendor's Maxim sheet); else whether the member has the qualifying memo. */
    const val CRITERIA = "CASE WHEN mp.outlet_id IS NULL THEN NULL WHEN rl.memo_qty IS NULL AND rl.memo_high IS NULL THEN 'Yes' WHEN coalesce(crit.met, false) THEN 'Yes' ELSE 'No' END"
    const val SLAB = "coalesce(tr.label_en, enr.tier_code)"
    /** The share of the target reached by the checkpoint day; a campaign without a checkpoint asks for none. */
    const val CHECKPOINT = "(rl.cp_day IS NULL OR rl.cp_pct IS NULL OR coalesce(ach.cp_ach, 0) * 100 >= rl.cp_pct * tsum.std_target)"
    const val REWARD = "(tsum.std_target > 0 AND $CHECKPOINT AND coalesce(ach.std_ach, 0) >= tsum.std_target AND coalesce(ach.memo_ach, 0) >= tsum.memo_target)"

    fun campaignCtes(ctx: ReportContext, family: String, single: Boolean, rewardPeriod: Boolean = false): String {
        val progs = ProgrammeFamilies.ids(family, ctx.query.programme, single)
        val asOf = if (rewardPeriod) "coalesce(pr.active_to, CAST(:to AS date))" else "CAST(:to AS date)"
        val within = if (rewardPeriod) "l.business_date BETWEEN pr.active_from AND coalesce(pr.active_to, CAST(:to AS date))" else ctx.dateClause("l.business_date")
        fun days(col: String) = if (rewardPeriod) "$col BETWEEN (SELECT min(p.active_from) FROM app.programme p WHERE p.id IN (SELECT id FROM progs)) AND (SELECT max(coalesce(p.active_to, CAST(:to AS date))) FROM app.programme p WHERE p.id IN (SELECT id FROM progs))"
            else ctx.dateClause(col)
        return """
            progs AS ($progs),
            tg AS (SELECT DISTINCT ON (t.programme_id, t.outlet_id) t.programme_id, t.outlet_id, t.month, t.std_target, t.memo_target
                     FROM app.outlet_campaign_target t JOIN app.programme pr ON pr.id = t.programme_id
                    WHERE t.programme_id IN (SELECT id FROM progs) AND t.month <= $asOf
                    ORDER BY t.programme_id, t.outlet_id, t.month DESC),
            tsum AS (SELECT outlet_id, sum(std_target) AS std_target, sum(memo_target)::bigint AS memo_target FROM tg GROUP BY outlet_id),
            mem AS (SELECT outlet_id FROM tg UNION SELECT e.outlet_id FROM app.programme_enrolment e WHERE e.programme_id IN (SELECT id FROM progs)),
            enr AS (SELECT DISTINCT ON (e.outlet_id) e.outlet_id, e.tier_code, e.base_target, e.created_by
                      FROM app.programme_enrolment e WHERE e.programme_id IN (SELECT id FROM progs) ORDER BY e.outlet_id, e.valid_from DESC, e.id DESC),
            ks AS (SELECT DISTINCT ON (tg.outlet_id, k.sku_id) tg.outlet_id, k.sku_id, tg.programme_id
                     FROM tg JOIN app.outlet_campaign_sku_target k ON k.programme_id = tg.programme_id AND k.month = tg.month AND k.outlet_id = tg.outlet_id
                    ORDER BY tg.outlet_id, k.sku_id, tg.programme_id),
            -- The campaign's own settings (`app.programme.rules`, edited on the campaign page): a setting that is not a plain number counts as not set.
            rl AS (SELECT p.id, p.active_from, ${rule("criteria_memo_qty")} AS memo_qty, ${rule("criteria_memo_qty_high")} AS memo_high,
                          string_to_array(coalesce(p.rules->>'criteria_low_sku_ids', ''), ',') AS low, ${rule("checkpoint_day")}::int AS cp_day, ${rule("checkpoint_pct")} AS cp_pct, p.rules
                     FROM app.programme p WHERE p.id IN (SELECT id FROM progs)),
            mp AS (SELECT DISTINCT ON (outlet_id) outlet_id, programme_id FROM (SELECT outlet_id, programme_id FROM tg
                     UNION ALL SELECT e.outlet_id, e.programme_id FROM app.programme_enrolment e WHERE e.programme_id IN (SELECT id FROM progs)) x ORDER BY outlet_id, programme_id),
            -- The campaign's products, for an outlet without a target per SKU of its own.
            qs AS (SELECT DISTINCT p.id AS programme_id, s.id AS sku_id
                     FROM app.programme p JOIN app.programme_version_product q ON q.programme_version_id = p.current_version_id
                     JOIN app.sku s ON true JOIN app.product_node va ON va.id = s.variant_id
                     LEFT JOIN app.product_node b1 ON b1.id = va.parent_id LEFT JOIN app.product_node b2 ON b2.id = b1.parent_id LEFT JOIN app.product_node b3 ON b3.id = b2.parent_id
                    WHERE p.id IN (SELECT id FROM progs)
                      AND CASE WHEN q.product_level = 'sku' THEN s.id = q.product_id ELSE q.product_id IN (va.id, b1.id, b2.id, b3.id) END),
            -- The sale lines are found through the members' own memos: the line table has no index on the outlet, so asking it for outlets reads the whole period. The caller's
            -- area first, and on the screen the page's own outlets only (`pageSales`). Each outlet carries its campaign and its SKU targets (sku -> campaign) down to the line:
            -- a join of the lines to those lists is estimated at one row and can compare every line with every target.
            kj AS (SELECT outlet_id, jsonb_object_agg(sku_id::text, programme_id) AS skus FROM ks GROUP BY outlet_id),
            mo AS MATERIALIZED (SELECT o.id AS outlet_id, mp.programme_id, kj.skus FROM mp JOIN app.outlet o ON o.id = mp.outlet_id LEFT JOIN kj ON kj.outlet_id = mp.outlet_id
                                 WHERE ${scope(ctx)} AND ${ctx.pageClause("o.code")}),
            mm AS MATERIALIZED (SELECT m.memo_client_uuid, m.business_date, mo.programme_id, mo.skus FROM mo JOIN dw.v_memo m ON m.outlet_id = mo.outlet_id AND ${days("m.business_date")}),
            sl AS MATERIALIZED (SELECT l.outlet_id, l.sku_id, l.qty_base, l.memo_client_uuid, l.business_date, mm.skus IS NULL AS by_product,
                                       CASE WHEN mm.skus IS NULL THEN mm.programme_id ELSE (mm.skus->>(l.sku_id::text))::bigint END AS programme_id
                                  FROM mm JOIN dw.v_memo_line l ON l.memo_client_uuid = mm.memo_client_uuid AND l.business_date = mm.business_date
                                 WHERE l.is_effective AND l.line_kind = 'sale' AND ${days("l.business_date")}),
            sold AS (SELECT l.outlet_id, l.sku_id, l.qty_base, l.memo_client_uuid, l.business_date, l.programme_id
                       FROM sl l JOIN app.programme pr ON pr.id = l.programme_id
                      WHERE $within AND (NOT l.by_product OR (l.programme_id, l.sku_id) IN (SELECT qs.programme_id, qs.sku_id FROM qs))),
            ach AS (SELECT s.outlet_id, sum(s.qty_base)::bigint AS std_ach, count(DISTINCT s.memo_client_uuid)::bigint AS memo_ach,
                           coalesce(sum(s.qty_base) FILTER (WHERE s.business_date < rl.active_from + rl.cp_day), 0) AS cp_ach
                      FROM sold s JOIN rl ON rl.id = s.programme_id GROUP BY s.outlet_id),
            -- The sales criteria (D-CAMPAIGN-RULES-01): one memo of the campaign's products of at least the set size, or of the smaller size without the low products.
            crit AS (SELECT m.outlet_id, bool_or(m.qty >= m.memo_qty OR m.high >= m.memo_high) AS met
                       FROM (SELECT s.outlet_id, rl.memo_qty, rl.memo_high, sum(s.qty_base) AS qty, sum(s.qty_base) FILTER (WHERE NOT s.sku_id::text = ANY(rl.low)) AS high
                               FROM sold s JOIN rl ON rl.id = s.programme_id GROUP BY s.outlet_id, s.memo_client_uuid, rl.memo_qty, rl.memo_high) m GROUP BY m.outlet_id),
            tier AS (SELECT p.id AS programme_id, t.tier_code, t.label_en, t.threshold, ${ruleOf("p.rules", "'reward_' || t.tier_code")} AS reward, t.sort_order
                       FROM app.programme p JOIN app.programme_version_tier t ON t.programme_version_id = p.current_version_id WHERE p.id IN (SELECT id FROM progs))
        """
    }

    const val MEMBER_JOINS = """FROM mem JOIN app.outlet o ON o.id = mem.outlet_id ${OUTLET_JOINS}
        LEFT JOIN enr ON enr.outlet_id = o.id LEFT JOIN app.app_user su ON su.id = enr.created_by LEFT JOIN tsum ON tsum.outlet_id = o.id LEFT JOIN ach ON ach.outlet_id = o.id
        LEFT JOIN mp ON mp.outlet_id = o.id LEFT JOIN rl ON rl.id = mp.programme_id LEFT JOIN crit ON crit.outlet_id = o.id
        LEFT JOIN tier tr ON tr.programme_id = mp.programme_id AND tr.tier_code = enr.tier_code
        LEFT JOIN LATERAL (SELECT f.label_en, f.reward FROM tier f WHERE f.programme_id = mp.programme_id
                            ORDER BY (coalesce(f.threshold, 0) <= coalesce(ach.std_ach, 0)) DESC, CASE WHEN coalesce(f.threshold, 0) <= coalesce(ach.std_ach, 0) THEN -f.sort_order ELSE f.sort_order END LIMIT 1) ft ON true"""

    /** Programme name of the run's chosen programme (the file name of an Excel-only page); null when none is chosen or it is not of the family. */
    fun programmeName(h: Handle, ctx: ReportContext, family: String, firstOnly: Boolean): String? =
        h.createQuery("SELECT p.name_en FROM app.programme p WHERE p.id IN (${ProgrammeFamilies.ids(family, ctx.query.programme, firstOnly)}) ORDER BY p.active_from, p.id LIMIT 1")
            .mapTo(String::class.java).findOne().orElse(null)

    /** Text inside the last parentheses of a programme name (`Super Star (October)` -> `October`), else the whole name. */
    fun inParens(name: String): String = Regex("\\(([^)]*)\\)\\s*$").find(name)?.groupValues?.get(1) ?: name
}

/**
 * `report-pick-list`: the option lists of the national pages (programme families, product categories, promotions), one engine report so that no new route is needed
 * and the role rules stay the engine's. Rows are `id`, `label`; `ord` keeps the vendor's order (first row = the page's default).
 */
object ReportPickList : ReportHandler {
    override val roles = NATIONAL_ROLES
    override val definition = definition(
        "report-pick-list", "Pick list", "ops", "option",
        listOf(col("id", "Id", "integer"), col("label", "Label", "string"), col("ord", "Order", "integer")),
        listOf("pick_list"), formats = listOf("json"),
    )
    override val defaultSort get() = listOf("ord" to "asc")

    override fun check(ctx: ReportContext) {
        if (ctx.query.pick_list == null) throw ApiProblem(ProblemCode.ERR_VALIDATION, "pick_list is required", errors = listOf(FieldError("query.pick_list", "required")))
    }

    override fun spec(ctx: ReportContext): SqlSpec {
        val list = ctx.query.pick_list ?: "category"
        val sql = when {
            list == "category" ->
                "SELECT n.id AS id, n.name AS label, (row_number() OVER (ORDER BY n.sort, n.id))::int AS ord FROM app.product_node n WHERE n.level = 'category' AND n.status = 'active'"
            // Every sub channel, the retired one too: outlets of earlier periods still carry it. The ids are those of the outlets, which the `sub_channels` filter compares.
            list == "sub_channel" ->
                "SELECT s.id::bigint AS id, s.name AS label, (row_number() OVER (ORDER BY s.id))::int AS ord FROM app.sub_channel s"
            list == "promotion" ->
                "SELECT v.offer_id AS id, coalesce(v.title_en, og.name_en, v.offer_code) AS label, (row_number() OVER (ORDER BY coalesce(v.title_en, og.name_en, v.offer_code), v.offer_id))::int AS ord " +
                    "FROM dw.v_offer v LEFT JOIN app.offer_group og ON og.group_code = v.group_code WHERE v.status <> 'draft'"
            ProgrammeFamilies.has(list) ->
                "SELECT p.id AS id, p.name_en AS label, (row_number() OVER (ORDER BY p.active_from, p.id))::int AS ord FROM app.programme p WHERE ${ProgrammeFamilies.pred(list)}"
            else -> "SELECT NULL::bigint AS id, NULL::text AS label, NULL::int AS ord WHERE false"
        }
        return SqlSpec(sql)
    }
}

/** Shared shape of the programme outlet reports: a column list, one SELECT over the campaign CTEs, the family and the layout of the vendor sheet. */
abstract class ProgrammeOutletReport(
    key: String, title: String, area: String, columns: List<ReportColumn>, private val family: String, private val single: Boolean,
    private val rewardPeriod: Boolean = false,
) : ReportHandler {
    override val roles = NATIONAL_ROLES
    override val maskedColumnsStay get() = true
    override val definition = definition(key, title, area, "outlet", columns, listOf("geo", "period", "programme", "pick_list"))
    override val defaultSort get() = listOf("territory_code" to "asc", "route_code" to "asc", "outlet_code" to "asc")

    /** The SELECT list over [NatReportSql.MEMBER_JOINS] (aliases w dv t hs z r o enr su tsum ach cl). */
    protected abstract fun select(): String

    override fun spec(ctx: ReportContext) = SqlSpec(
        "WITH ${NatReportSql.campaignCtes(ctx, family, single, rewardPeriod)} SELECT ${select()} ${NatReportSql.MEMBER_JOINS} LEFT JOIN app.cluster cl ON cl.id = o.cluster_id WHERE ${NatReportSql.scope(ctx)}",
    )
}

private val CAMPAIGN_SELECT = """w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, hs.name AS house, z.code AS zone_code, z.name AS zone,
    r.code AS route_code, r.name AS route, o.code AS outlet_code, o.name AS outlet_name, o.owner_name AS owner_name, ${NatReportSql.SLAB} AS incentive_slab, su.role AS submitted_by,
    ${NatReportSql.CRITERIA} AS sales_criteria_achieved, enr.base_target AS base_target, tsum.std_target AS std_target, tsum.memo_target AS memo_target,
    coalesce(ach.std_ach, 0) AS std_achievement, coalesce(ach.memo_ach, 0) AS memo_achievement"""

private val CAMPAIGN_PAGE_SALES = PageSales("outlet_code", setOf("sales_criteria_achieved", "std_achievement", "memo_achievement"))

private fun campaignColumns() = listOf(
    col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"),
    col("house", "House", "string"), col("zone_code", "Zone Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route Code", "string"), col("route", "Route", "string"),
    col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"), col("owner_name", "Owner Name", "string", pii = true),
    col("incentive_slab", "Incentive Slab", "string"), col("submitted_by", "Submitted By", "string"), col("sales_criteria_achieved", "Is Sales Criteria Achieved", "string"),
    col("base_target", "Base Target", "decimal"), col("std_target", "Std Target", "decimal"), col("memo_target", "Memo Target", "integer"),
    col("std_achievement", "Std Achievement", "integer"), col("memo_achievement", "Memo Achievement", "integer"),
)

/** `maxim-trend-setter`: the Maxim Trend Setter Campaign page (menu Reports). */
object MaximTrendSetterReport : ProgrammeOutletReport("maxim-trend-setter", "Maxim Trend Setter Campaign", "sales", campaignColumns(), "maxim_trend_setter", single = true) {
    override val pageSales get() = CAMPAIGN_PAGE_SALES
    override fun select() = CAMPAIGN_SELECT

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout? {
        val name = NatReportSql.programmeName(h, ctx, "maxim_trend_setter", true) ?: return null
        return ReportOutputs.XlsxLayout("campaign target achievment", "By Outlet Target Achievement($name)", 5, 1, "By Outlet Target Achievement-($name).xlsx", body = true)
    }
}

/** `superstar-campaign`: the Superstar Campaign Report page (Campaign Portal). */
object SuperstarCampaignReport : ProgrammeOutletReport("superstar-campaign", "Superstar Campaign Report", "sales", campaignColumns(), "superstar", single = true) {
    override val pageSales get() = CAMPAIGN_PAGE_SALES
    override fun select() = CAMPAIGN_SELECT
}

/** `trend-setter`: the Trendsetter Report page, 17 columns, over every Trend Setter programme (the page has no campaign filter). */
object TrendSetterReport : ProgrammeOutletReport(
    "trend-setter", "Trendsetter Report", "sales",
    listOf(
        col("wing_code", "WING_CODE", "string"), col("wing", "WING", "string"), col("division_code", "DIVISION_CODE", "string"), col("division", "DIVISION", "string"),
        col("territory_code", "TERRITORY_CODE", "string"), col("territory", "TERRITORY", "string"), col("house_code", "HOUSE_CODE", "string"), col("house", "HOUSE", "string"),
        col("zone_code", "ZONE_CODE", "string"), col("zone", "ZONE", "string"), col("route_code", "ROUTE_CODE", "string"), col("route", "ROUTE", "string"),
        col("outlet_code", "OUTLET_CODE", "string"), col("outlet_name", "OUTLET_NAME", "string"), col("cluster_name", "CLUSTER_NAME", "string"),
        col("target", "TARGET", "decimal"), col("achievement", "ACHIEVEMENT", "integer"),
    ),
    "trend_setter", single = false,
) {
    override val pageSales get() = PageSales("outlet_code", setOf("achievement"))
    override fun select() = """w.code AS wing_code, w.name AS wing, dv.code AS division_code, dv.name AS division, t.code AS territory_code, t.name AS territory,
        hs.code AS house_code, hs.name AS house, z.code AS zone_code, z.name AS zone, r.code AS route_code, r.name AS route, o.code AS outlet_code, o.name AS outlet_name,
        cl.name AS cluster_name, tsum.std_target AS target, coalesce(ach.std_ach, 0) AS achievement"""
}

/** `superstar-reward`: the Superstar Reward Portal sheet (30 columns). Columns whose rule is not in the evidence are null. */
object SuperstarRewardReport : ProgrammeOutletReport(
    "superstar-reward", "Superstar Reward Portal", "sales",
    listOf(
        col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"),
        col("house", "House", "string"), col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
        col("outlet_code", "Outlet_Code", "string"), col("outlet_name", "Outlet_Name", "string"), col("owner_name", "Owner_Name", "string", pii = true),
        col("visit_day", "Visit_Day", "string"), col("outlet_category", "Outlet_Category", "string"), col("initial_slab", "Initial_Slab", "string"), col("submitted_by", "Submitted_By", "string"),
        col("sales_criteria_achieved", "Is_Sales_Criteria_Achieved", "string"), col("base_target", "Base_Target", "decimal"), col("std_target", "Std_Target", "decimal"),
        col("memo_target", "Memo_Target", "integer"), col("std_achievement", "Std_Achievement", "integer"), col("memo_achievement", "Memo_Achievement", "integer"),
        col("std_achieve_percentage", "Std_Achieve_Percentage", "pct", unit = "%"), col("memo_achieve_percentage", "Memo_Achieve_Percentage", "pct", unit = "%"),
        col("eligible_40", "40%_Eligible", "string"), col("final_slab", "Final_Slab", "string"), col("reward_eligible", "Reward_Eligible", "string"),
        col("reward_amount", "Reward_Amount", "integer"), col("is_delivered", "Is_Delivered", "string"), col("signature", "Signature", "string"),
    ),
    "superstar", single = true, rewardPeriod = true,
) {
    override fun select() = """w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, hs.name AS house, z.code AS zone_code, z.name AS zone,
        r.code AS route_code, r.name AS route, o.code AS outlet_code, o.name AS outlet_name, o.owner_name AS owner_name, 
        CASE WHEN r.visit_kind = 'daily' THEN 'Daily' ELSE '(' || array_to_string(ARRAY[CASE WHEN (r.visit_days_mask & 1) > 0 THEN 'Sat' END, CASE WHEN (r.visit_days_mask & 2) > 0 THEN 'Sun' END,
            CASE WHEN (r.visit_days_mask & 4) > 0 THEN 'Mon' END, CASE WHEN (r.visit_days_mask & 8) > 0 THEN 'Tue' END, CASE WHEN (r.visit_days_mask & 16) > 0 THEN 'Wed' END,
            CASE WHEN (r.visit_days_mask & 32) > 0 THEN 'Thu' END], ', ') || ')' END AS visit_day,
        (SELECT sc.name FROM app.sub_channel sc WHERE sc.id = o.sub_channel_id) AS outlet_category, ${NatReportSql.SLAB} AS initial_slab, su.role AS submitted_by,
        ${NatReportSql.CRITERIA} AS sales_criteria_achieved, enr.base_target AS base_target, tsum.std_target AS std_target, tsum.memo_target AS memo_target,
        coalesce(ach.std_ach, 0) AS std_achievement, coalesce(ach.memo_ach, 0) AS memo_achievement,
        round(100::numeric * coalesce(ach.std_ach, 0) / nullif(tsum.std_target, 0), 2) AS std_achieve_percentage,
        round(100::numeric * coalesce(ach.memo_ach, 0) / nullif(tsum.memo_target, 0), 2) AS memo_achieve_percentage,
        CASE WHEN tsum.std_target IS NULL THEN NULL WHEN ${NatReportSql.CHECKPOINT} THEN 'Yes' ELSE 'No' END AS eligible_40,
        CASE WHEN ${NatReportSql.REWARD} THEN ft.label_en ELSE 'Not Eligible' END AS final_slab, CASE WHEN ${NatReportSql.REWARD} THEN 'Yes' ELSE 'No' END AS reward_eligible,
        CASE WHEN ${NatReportSql.REWARD} THEN ft.reward ELSE 0 END::bigint AS reward_amount,
        CASE WHEN EXISTS (SELECT 1 FROM app.redemption rd WHERE rd.programme_id = mp.programme_id AND rd.outlet_id = o.id AND rd.voided_at IS NULL) THEN 'Yes' ELSE 'No' END AS is_delivered,
        NULL::text AS signature"""

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout? {
        val name = NatReportSql.programmeName(h, ctx, "superstar", true) ?: return null
        return ReportOutputs.XlsxLayout("Superstar Reward", "Superstar Reward($name)", 5, 1, "Superstar Reward-($name).xlsx", body = true, fractionPct = true)
    }
}

/** `tri-max-reward`: the Tri-max Reward Report sheet. Total Reward Amount has no rule in the evidence (null); Frequency Day carries the route's visit kind. */
object TriMaxRewardReport : ProgrammeOutletReport(
    "tri-max-reward", "Tri-max Reward Report", "sales",
    listOf(
        col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"),
        col("zone_id", "Zone ID", "string"), col("zone", "Zone", "string"), col("route_id", "Route ID", "string"), col("route", "Route", "string"),
        col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"), col("owner_name", "Owner Name", "string", pii = true),
        col("frequency_day", "Frequency Day", "string"), col("total_reward_amount", "Total Reward Amount", "string"),
    ),
    "tri_max", single = true,
) {
    override val defaultSort get() = listOf("territory_code" to "asc", "route_id" to "asc", "outlet_code" to "asc")

    override fun select() = """w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, z.code AS zone_id, z.name AS zone, r.code AS route_id,
        r.name AS route, o.code AS outlet_code, o.name AS outlet_name, o.owner_name AS owner_name, r.visit_kind AS frequency_day, NULL::text AS total_reward_amount"""

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout {
        val name = NatReportSql.programmeName(h, ctx, "tri_max", true) ?: "Tri-max"
        return ReportOutputs.XlsxLayout("Reward Report", "Reward Report($name)", 5, 1, "Reward Report-($name).xlsx", ReportOutputs.Span(1, 1, 2, 10), body = true)
    }
}

/** `campaign-gift-redemption`: one row per outlet and gift of the chosen programme (no default programme; none chosen = every programme of the family). */
object CampaignGiftRedemptionReport : ReportHandler {
    override val roles = NATIONAL_ROLES
    override val maskedColumnsStay get() = true
    override val definition = definition(
        "campaign-gift-redemption", "Campaign Redemption Data", "outlet", "outlet gift",
        listOf(
            col("wing_code", "Wing_Code", "string"), col("wing", "Wing", "string"), col("division_code", "Division_Code", "string"), col("division", "Division", "string"),
            col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"), col("house_code", "House_Code", "string"), col("house", "House", "string"),
            col("zone_code", "Zone_Code", "string"), col("zone", "Zone", "string"), col("route_code", "Route_Code", "string"), col("route", "Route", "string"),
            col("outlet_code", "Outlet_Code", "string"), col("outlet_name", "Outlet_Name", "string"), col("owner_name", "Owner_Name", "string", pii = true),
            col("contact_number", "Contact_Number", "string", pii = true), col("gift_name", "Gift_Name", "string"), col("redeem_points", "Redeem_Points", "integer"),
        ),
        listOf("geo", "programme", "pick_list"),
    )
    override val defaultSort get() = listOf("territory_code" to "asc", "route_code" to "asc", "outlet_code" to "asc", "gift_name" to "asc")

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT w.code AS wing_code, w.name AS wing, dv.code AS division_code, dv.name AS division, t.code AS territory_code, t.name AS territory, hs.code AS house_code, hs.name AS house,
               z.code AS zone_code, z.name AS zone, r.code AS route_code, r.name AS route, o.code AS outlet_code, o.name AS outlet_name, o.owner_name AS owner_name,
               o.contact_number AS contact_number, coalesce(g.name_bn, g.name_en) AS gift_name, sum(rl.points_total)::bigint AS redeem_points
          FROM app.redemption_line rl
          JOIN app.redemption rd ON rd.client_uuid = rl.redemption_client_uuid AND rd.voided_at IS NULL
          JOIN app.gift g ON g.id = rl.gift_id
          JOIN app.outlet o ON o.id = rd.outlet_id ${NatReportSql.OUTLET_JOINS}
         WHERE rd.programme_id IN (${ProgrammeFamilies.ids("gift_redemption", ctx.query.programme, false)}) AND ${NatReportSql.scope(ctx)}
         GROUP BY w.code, w.name, dv.code, dv.name, t.code, t.name, hs.code, hs.name, z.code, z.name, r.code, r.name, o.code, o.name, o.owner_name, o.contact_number, g.id, g.name_bn, g.name_en
        """,
    )

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout? {
        val name = NatReportSql.programmeName(h, ctx, "gift_redemption", false) ?: return null
        return ReportOutputs.XlsxLayout("Gift Redemption report", "", 3, 1, "Gift Redemption Report $name.xlsx", body = true)
    }
}

/**
 * `outlet-reach`: one row per route (Reach Report). Target, visited and successful are the sums of the daily route aggregate over the period for the planned, non-excepted
 * routes of the national route set; Non Visited = target - visited; Zero Memo = visited - successful calls (derivations, status file).
 */
object OutletReachReport : ReportHandler {
    override val roles = NATIONAL_ROLES
    override val definition = definition(
        "outlet-reach", "Reach Report", "field_force", "route",
        listOf(
            col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"),
            col("zone", "Zone", "string"), col("route_code", "Route Code", "string"), col("route", "Route", "string"), col("target_outlet", "Target Outlet", "integer"),
            col("visited_outlet", "Visited Outlet", "integer"), col("non_visited_outlet", "Non Visited Outlet", "integer"), col("successful_call", "Successful Call", "integer"),
            col("zero_memo_outlet", "Zero Memo Outlet", "integer"),
        ),
        listOf("geo", "period"),
    )
    override val defaultSort get() = listOf("territory_code" to "asc", "route_code" to "asc")

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, z.name AS zone, r.code AS route_code, r.name AS route,
               s.target AS target_outlet, s.visited AS visited_outlet, greatest(s.target - s.visited, 0) AS non_visited_outlet, s.successful AS successful_call,
               greatest(s.visited - s.successful, 0) AS zero_memo_outlet
          FROM (SELECT a.route_id, sum(a.target_outlets)::int AS target, sum(a.visited_outlets)::int AS visited, sum(a.successful_calls)::int AS successful
                  FROM dw.agg_daily_route a JOIN dw.dim_geo g ON g.route_id = a.route_id
                 WHERE ${ctx.dateClause("a.business_date")} AND a.planned AND NOT a.exception_approved AND $VENDOR_CPR_ROUTE
                   AND ${ctx.zoneClause("a.zone_id")} AND ${ctx.routeClause("a.route_id")}
                 GROUP BY a.route_id) s
          JOIN app.route r ON r.id = s.route_id JOIN app.zone z ON z.id = r.zone_id JOIN app.territory t ON t.id = z.territory_id
          JOIN app.division dv ON dv.id = t.division_id JOIN app.wing w ON w.id = dv.wing_id
        """,
    )
}

/** `unique-memo`: distinct effective memos per Location (Wing default) over the period; two columns, the first named by the location. */
object UniqueMemoReport : ReportHandler {
    override val roles = NATIONAL_ROLES
    override val definition = definition(
        "unique-memo", "Unique Memo Report", "sales", "location",
        listOf(col("location_name", "Wing", "string"), col("unique_memo", "Unique_Memo", "integer")),
        listOf("geo", "period", "location"), formats = listOf("json", "xlsx"),
    )
    override val dynamicColumns get() = true
    override val defaultSort get() = listOf("location_name" to "asc")

    private fun loc(ctx: ReportContext) = ctx.query.location ?: "wing"

    override fun check(ctx: ReportContext) {
        if (loc(ctx) !in setOf("wing", "division", "territory", "zone", "route"))
            throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad location", errors = listOf(FieldError("query.location", "invalid_value")))
    }

    override fun columns(ctx: ReportContext) = listOf(col("location_name", loc(ctx).replaceFirstChar { it.uppercase() }, "string"), col("unique_memo", "Unique_Memo", "integer"))

    override fun spec(ctx: ReportContext): SqlSpec {
        val (id, name) = when (loc(ctx)) {
            "division" -> "dv.id" to "dv.name"
            "territory" -> "t.id" to "t.name"
            "zone" -> "z.id" to "z.name"
            "route" -> "r.id" to "r.name"
            else -> "w.id" to "w.name"
        }
        return SqlSpec(
            """
            SELECT $name AS location_name, count(DISTINCT l.memo_client_uuid)::bigint AS unique_memo
              FROM dw.v_memo_line l JOIN app.outlet o ON o.id = l.outlet_id ${NatReportSql.OUTLET_JOINS}
             WHERE l.is_effective AND l.line_kind = 'sale' AND ${ctx.dateClause("l.business_date")} AND ${NatReportSql.scope(ctx)} AND $id IS NOT NULL
             GROUP BY $id, $name
            """,
        )
    }

    override fun xlsxLayout(h: Handle, ctx: ReportContext) =
        ReportOutputs.XlsxLayout("Unique Memo", "Unique Memo Report ( ${ctx.from} to ${ctx.to} )", 4, 1, "By ${loc(ctx).replaceFirstChar { it.uppercase() }} Wise Unique Memo Report.xlsx")
}

/**
 * `match-box-lifting-star`: the SR wise sheet, one row per SR with up to three routes (an SR's further routes count in the sales). The programme's month M is the month it
 * starts in. The rules are those that reproduce every row of the vendor's own sheet (D-PORTAL-PARITY-20):
 *  - Only an SR with a match sale in the two months before is listed: no row of the vendor's sheet has a base of zero.
 *  - Sales are match sales in gross (12 dozen) of M-2, M-1 and M; Avg_Base_Sales = (M-2 + M-1) / 2; the 15% target = base x 1.15; Program_Target = the larger of it and 20 gross.
 *  - Projection = sales of M / elapsed working days x working days of M; Achievement = projection / Program_Target. ADS = sales / working days; Growth = ADS of M over ADS of M-1, less 1.
 *  - Winner = achievement of at least 99.5 % and no negative growth, else Keep Pushing. A winner's slab follows the projection: Silver below 30 gross (15 taka per gross),
 *    Gold from 30 (18), Diamond from 50 (20), Platinum from 80 (22); the incentive is projection x rate. In a running month the vendor's basis was not seen: the projection is ours.
 */
object MatchBoxLiftingStarReport : ReportHandler {
    override val roles = NATIONAL_ROLES
    override val definition = definition(
        "match-box-lifting-star", "Match Box Lifting Star Program", "sales", "SR",
        listOf(
            col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory_Code", "string"), col("territory", "Territory", "string"),
            col("zone", "Zone", "string"), col("route_1_id", "Route_1_Id", "string"), col("route_2_id", "Route_2_Id", "string"), col("route_3_id", "Route_3_Id", "string"),
            col("route_1_name", "Route_1_Name", "string"), col("route_2_name", "Route_2_Name", "string"), col("route_3_name", "Route_3_Name", "string"),
            col("sr_id", "Sr_Id", "string"), col("sr_name", "Sr_Name", "string"),
            col("sales_prev2", "Sales (Gross) M-2", "decimal"), col("sales_prev1", "Sales (Gross) M-1", "decimal"), col("avg_base_sales", "Avg_Base_Sales", "decimal"),
            col("target_15", "15%_Increase_Target", "decimal"), col("program_target", "Program_Target", "decimal"), col("month_sales", "Month_Sales", "decimal"),
            col("projection", "Projection", "decimal"), col("achievement", "Achievement", "pct"), col("ads_prev", "Ads_M-1", "decimal"), col("ads_month", "Ads_Month", "decimal"),
            col("growth", "Growth", "pct"), col("status", "Status", "string"), col("achieved_slab", "Achieved_Slab", "string"), col("slab_amount", "Slab_Amount_(Per_Gross)", "decimal"),
            col("total_incentive", "Total_Achieve_Incentive_(Projected Amount)", "decimal"),
        ),
        listOf("geo", "programme", "pick_list"), formats = listOf("json", "xlsx"),
    )
    override val defaultSort get() = listOf("territory_code" to "asc", "route_1_id" to "asc")

    /** The programme's month and its working days: `m` (first day), `upto` (the last day counted), the days of M-1, of M and those of M elapsed by `upto`. */
    private fun monthCtes(ctx: ReportContext) = """
        pg AS (SELECT date_trunc('month', p.active_from)::date AS m FROM app.programme p
                WHERE p.id IN (${ProgrammeFamilies.ids("match_box_lifting_star", ctx.query.programme, true)})),
        mo AS (SELECT pg.m, (pg.m - interval '2 months')::date AS m2, (pg.m - interval '1 month')::date AS m1,
                      least((pg.m + interval '1 month')::date - 1, CAST(:to AS date)) AS upto FROM pg),
        wd AS (SELECT mo.m, count(*) FILTER (WHERE d.day < mo.m) AS prev, count(*) FILTER (WHERE d.day >= mo.m) AS cur, count(*) FILTER (WHERE d.day >= mo.m AND d.day <= mo.upto) AS ewd
                 FROM mo JOIN dw.v_working_day d ON d.working AND d.day >= mo.m1 AND d.day < (mo.m + interval '1 month')::date GROUP BY mo.m)"""

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        WITH ${monthCtes(ctx)},
        rt AS (SELECT r.id, r.code, r.name, r.zone_id, sr.id AS uid, sr.username, sr.full_name
                 FROM app.route r JOIN dw.dim_geo g ON g.route_id = r.id CROSS JOIN mo
                 LEFT JOIN LATERAL (SELECT u.id, u.username, u.full_name FROM app.route_assignment ra JOIN app.app_user u ON u.id = ra.user_id
                                     WHERE ra.route_id = r.id AND ra.kind = 'primary' AND ra.valid_from <= mo.upto AND (ra.valid_to IS NULL OR ra.valid_to > mo.upto)
                                     ORDER BY ra.valid_from DESC, ra.id DESC LIMIT 1) sr ON true
                WHERE $VENDOR_CPR_ROUTE AND ${ctx.zoneClause("r.zone_id")} AND ${ctx.routeClause("r.id")}),
        sl AS (SELECT a.route_id, sum(a.sold_qty_base) FILTER (WHERE a.business_date < mo.m1) AS s2, sum(a.sold_qty_base) FILTER (WHERE a.business_date >= mo.m1 AND a.business_date < mo.m) AS s1,
                      sum(a.sold_qty_base) FILTER (WHERE a.business_date >= mo.m) AS s0
                 FROM mo JOIN dw.agg_daily_route_sku a ON a.business_date >= mo.m2 AND a.business_date <= mo.upto
                 JOIN dw.dim_product p ON p.sku_id = a.sku_id AND p.category_code = 'match'
                WHERE a.route_id IN (SELECT id FROM rt) GROUP BY a.route_id),
        sr AS (SELECT array_agg(rt.code ORDER BY rt.code, rt.id) AS codes, array_agg(rt.name ORDER BY rt.code, rt.id) AS names, (array_agg(rt.zone_id ORDER BY rt.code, rt.id))[1] AS zone_id,
                      min(rt.username) AS sr_id, min(rt.full_name) AS sr_name,
                      coalesce(sum(sl.s2), 0) / 12.0 AS s2, coalesce(sum(sl.s1), 0) / 12.0 AS s1, coalesce(sum(sl.s0), 0) / 12.0 AS s0
                 FROM rt LEFT JOIN sl ON sl.route_id = rt.id GROUP BY coalesce(rt.uid, -rt.id)),
        c1 AS (SELECT sr.*, (s2 + s1) / 2 AS base, greatest((s2 + s1) / 2 * 1.15, 20) AS target, coalesce(s0 / nullif(wd.ewd, 0) * wd.cur, 0) AS proj,
                      coalesce(s1 / nullif(wd.prev, 0), 0) AS ads1, coalesce(s0 / nullif(wd.ewd, 0), 0) AS ads0
                 FROM sr CROSS JOIN wd WHERE s2 + s1 > 0),
        c2 AS (SELECT c1.*, proj / target AS ach, coalesce(ads0 / nullif(ads1, 0) - 1, 0) AS gr FROM c1),
        c3 AS (SELECT c2.*, CASE WHEN ach < 0.995 OR gr < 0 THEN 0 WHEN proj < 30 THEN 1 WHEN proj < 50 THEN 2 WHEN proj < 80 THEN 3 ELSE 4 END AS slab FROM c2)
        SELECT w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, z.name AS zone, c3.codes[1] AS route_1_id, c3.codes[2] AS route_2_id, c3.codes[3] AS route_3_id,
               c3.names[1] AS route_1_name, c3.names[2] AS route_2_name, c3.names[3] AS route_3_name, c3.sr_id, c3.sr_name,
               round(c3.s2, 4) AS sales_prev2, round(c3.s1, 4) AS sales_prev1, round(c3.base, 4) AS avg_base_sales, round(c3.base * 1.15, 4) AS target_15, round(c3.target, 4) AS program_target,
               round(c3.s0, 4) AS month_sales, round(c3.proj, 4) AS projection, round(c3.ach, 6) AS achievement, round(c3.ads1, 4) AS ads_prev, round(c3.ads0, 4) AS ads_month, round(c3.gr, 6) AS growth,
               CASE WHEN c3.slab > 0 THEN 'Winner' ELSE 'Keep Pushing' END AS status, (ARRAY['-', 'Silver', 'Gold', 'Diamond', 'Platinum'])[c3.slab + 1] AS achieved_slab,
               (ARRAY[0, 15, 18, 20, 22]::numeric[])[c3.slab + 1] AS slab_amount, round(c3.proj * (ARRAY[0, 15, 18, 20, 22])[c3.slab + 1], 2) AS total_incentive
          FROM c3 JOIN app.zone z ON z.id = c3.zone_id JOIN app.territory t ON t.id = z.territory_id JOIN app.division dv ON dv.id = t.division_id JOIN app.wing w ON w.id = dv.wing_id
        """,
    )

    override fun xlsxLayout(h: Handle, ctx: ReportContext): ReportOutputs.XlsxLayout? {
        val name = NatReportSql.programmeName(h, ctx, "match_box_lifting_star", true) ?: return null
        val file = "SR Wise Match Box Lifting Star (${NatReportSql.inParens(name)}).xlsx"
        val days = h.createQuery("WITH ${monthCtes(ctx)} SELECT m, prev, cur, ewd FROM wd").bind("to", ctx.to)
            .map { rs, _ -> rs.getObject(1, java.time.LocalDate::class.java) to listOf(rs.getLong(2), rs.getLong(3), rs.getLong(4)) }.findOne().orElse(null) ?: return null
        val (m, wd) = days
        fun mon(back: Long) = m.minusMonths(back).format(java.time.format.DateTimeFormatter.ofPattern("MMM-yy", java.util.Locale.ENGLISH))
        val text = { s: String -> kotlinx.serialization.json.JsonPrimitive(s) }; val num = { n: Long -> kotlinx.serialization.json.JsonPrimitive(n) }
        // The two heading rows of the vendor's sheet (rows 6 and 7, from column B): single headings over both rows, then Sales, ADS and Incentive over their own columns.
        val heads = ArrayList<ReportOutputs.Span>(); var c = 1
        fun tall(s: String) { heads += ReportOutputs.Span(5, c, 6, c, s); c++ }
        fun group(s: String, vararg subs: String) { heads += ReportOutputs.Span(5, c, 5, c + subs.size - 1, s); subs.forEach { heads += ReportOutputs.Span(6, c, 6, c, it); c++ } }
        definition.columns.take(13).forEach { tall(it.label_en) }
        group("Sales (Gross)", mon(2), mon(1))
        listOf("Avg_Base_Sales", "15%_Increase_Target", "Program_Target", "${mon(0)}_Sales", "Projection (${mon(0)})", "Achievement").forEach { tall(it) }
        group("ADS (Qualify)", "Ads_${mon(1)}", "Ads_${mon(0)}", "Growth")
        tall("Status")
        group("Incentive", "Achieved_Slab", "Slab_Amount_(Per_Gross)", "Total_Achieve_Incentive_(Projected Amount)")
        return ReportOutputs.XlsxLayout(
            "SR Wise Match Box Lifting", "SR Wise Match Box Lifting Star Program(${mon(0)})", 5, 1, file, ReportOutputs.Span(1, 3, 2, 7), 2, heads,
            listOf(
                Triple(1, 9, text("${mon(1)} - WD")), Triple(1, 10, num(wd[0])), Triple(2, 9, text("${mon(0)} - WD")), Triple(2, 10, num(wd[1])),
                Triple(3, 9, text("${mon(0)} - EWD")), Triple(3, 10, num(wd[2])),
            ), body = true, fractionPct = true,
        )
    }
}

/**
 * `browse-retailer`: the Outlets page (25 columns, ACTION last). The personal columns (owner, contact, address, NID, TIN, trade licence) keep their position and are null
 * for a caller without the reveal ([maskedColumnsStay]); NID, TIN and trade licence are held encrypted (V0049), a report cannot read them, so they are always null.
 * `column_filters` is the header search; `outlet_code` selects one outlet (the Edit Retailer page). ACTION carries the outlet id; an xlsx has no ACTION column.
 */
object BrowseRetailerReport : ReportHandler {
    override val roles = REPORT_ROLES - Role.BRAND
    override val maskedColumnsStay get() = true
    override val dynamicColumns get() = true
    override val definition = definition(
        "browse-retailer", "Outlets", "outlet", "outlet",
        listOf(
            col("wing", "Wing", "string"), col("division", "Division", "string"), col("territory_code", "Territory Code", "string"), col("territory", "Territory", "string"),
            col("zone_code", "Zone Code", "string"), col("zone_name", "Zone Name", "string"), col("outlet_name", "Outlet Name", "string"), col("owner_name", "Owner Name", "string", pii = true),
            col("contact_number", "Contact Number", "string", pii = true), col("route_code", "Route Code", "string"), col("route", "Route", "string"), col("outlet_code", "Outlet Code", "string"),
            col("cluster_type", "Cluster Type", "string"), col("cluster_name", "Cluster Name", "string"), col("address", "Address", "string", pii = true),
            col("nid", "NID", "string", pii = true), col("tin", "TIN", "string", pii = true), col("trade_license", "Trade License", "string", pii = true),
            col("latitude", "Latitude", "decimal"), col("longitude", "Longitude", "decimal"), col("geo_classification", "Geo Classification", "string"),
            col("sub_channel", "Sub Channel", "string"), col("created_at", "Created At", "string"), col("updated_at", "Updated At", "string"), col("action", "ACTION", "integer"),
        ),
        listOf("geo", "outlet_code", "column_filters"),
    )
    override val defaultSort get() = listOf("territory_code" to "asc", "route_code" to "asc", "outlet_code" to "asc")

    override fun columns(ctx: ReportContext) =
        if (ctx.query.output.format == "xlsx") definition.columns.filter { it.key != "action" } else definition.columns

    override fun spec(ctx: ReportContext): SqlSpec {
        val code = ctx.query.outlet_code
        val binds = if (code != null) mapOf<String, Any?>("oc" to code) else emptyMap()
        return SqlSpec(
            """
            SELECT w.name AS wing, dv.name AS division, t.code AS territory_code, t.name AS territory, z.code AS zone_code, z.name AS zone_name, o.name AS outlet_name,
                   o.owner_name AS owner_name, o.contact_number AS contact_number, r.code AS route_code, r.name AS route, o.code AS outlet_code, cl.cluster_type AS cluster_type,
                   cl.name AS cluster_name, o.address AS address, NULL::text AS nid, NULL::text AS tin, NULL::text AS trade_license,
                   coalesce(o.lat, o.provisional_lat) AS latitude, coalesce(o.lng, o.provisional_lng) AS longitude, o.geo_class AS geo_classification, sc.name AS sub_channel,
                   to_char(o.created_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH24:MI:SS') AS created_at, to_char(o.updated_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH24:MI:SS') AS updated_at,
                   o.id AS action
              FROM app.outlet o ${NatReportSql.OUTLET_JOINS} LEFT JOIN app.cluster cl ON cl.id = o.cluster_id LEFT JOIN app.sub_channel sc ON sc.id = o.sub_channel_id
             WHERE ${NatReportSql.scope(ctx)}${if (code != null) " AND o.code = :oc" else ""}
            """,
            binds,
        )
    }
}

/** The national pages' handlers, appended to [ReportHandlers.all]. */
object NationalReports {
    val all: List<ReportHandler> = listOf(
        ReportPickList, TrendSetterReport, MaximTrendSetterReport, SuperstarCampaignReport, OutletReachReport, SuperstarRewardReport, TriMaxRewardReport,
        CampaignGiftRedemptionReport, MatchBoxLiftingStarReport, UniqueMemoReport, BrowseRetailerReport,
    )
}
