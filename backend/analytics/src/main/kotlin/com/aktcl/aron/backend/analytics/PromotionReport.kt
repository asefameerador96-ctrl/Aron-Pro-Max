package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Base64

/** Contract PromotionFlagCounts (1.30.0): distinct memos in scope and range carrying each promotion flag. */
@Serializable
data class PromotionFlagCounts(val promo_mismatch: Long, val promo_not_applied: Long, val promo_incomplete: Long)

/** Contract PromotionFigures (1.30.0): the figures of a group or of the whole report. */
@Serializable
data class PromotionFigures(
    val memo_count: Long, val applied_rows: Long, val discount_value_mtk: Long, val free_goods_qty_base: Long, val free_goods_value_mtk: Long,
)

/** Contract PromotionRow (1.30.0): the group key members of the chosen `group_by` are set, the others are null. */
@Serializable
data class PromotionRow(
    val offer_id: Long?, val offer_code: String?, val offer_title_en: String?, val offer_title_bn: String?,
    val day: String?, val route_id: Long?, val figures: PromotionFigures,
    /** Contract 1.44.0: set when `group_by` is `discount_type` (Absolute Cash, Gift or Product Discount), null otherwise. */
    val discount_type: String? = null,
)

/** Contract PromotionReport (1.30.0). */
@Serializable
data class PromotionReport(
    val as_of: String, val from: String, val to: String, val group_by: String, val node: NodeRefDto,
    val totals: PromotionFigures, val flag_counts: PromotionFlagCounts?, val items: List<PromotionRow>, val next_cursor: String?,
)

/**
 * getPromotionReport (contract 1.30.0, D-OWNER-PROMO-01, lane S-PROMO1): the promotions applied on memos, by offer, day or route, read from the stable view `dw.v_memo_promotion` (V0214) under the
 * caller's reach like the other dashboards (zones of the scoped node; a node outside the reach is 403 `ERR_OUT_OF_SCOPE`; the client sends no scope ids).
 *  - Only `is_effective` rows count: the memo is active (not voided, not superseded by an edit) and neither it nor the row is data-voided.
 *  - `memo_count` of a group is the distinct memos in THAT group: a memo with two offers counts in both offer rows; `totals.memo_count` counts every memo once.
 *  - A BRAND user reads only rows whose SKU belongs to its brands (the token's `brands`); a BRAND user without brands is 403 (fail closed). EVERY figure of the answer is cut the same way, totals included.
 *    `flag_counts` is memo-level (a flag says nothing about a brand), so it is null for a BRAND user: no figure a BRAND user sees includes another brand's rows.
 *  - `flag_counts` (every other level): distinct effective memos in scope and range carrying `promo_mismatch`, `promo_not_applied`, `promo_incomplete` (`dw.v_memo_flags`). With `offer_id` they narrow to the
 *    effective memos that carry a promotion row of that offer (S-PROMO-APPROVAL); a memo flagged because no offer was applied carries none, so those flags read 0 for one offer.
 *  - `group_by` offer (default), day, route or (contract 1.44.0) discount_type; `category` (1.44.0) keeps the rows whose bought line is of that category; both read through [PromotionSpecSql]
 *    (docs/reports/09-promotion.md: the same discount type and category as the `promotion` report, so the two never disagree). The range is at most 92 days; rows are paged with `limit` and an opaque `cursor`.
 */
class PromotionReportService(private val db: Database, private val clock: AronClock = AronClock.SYSTEM) {
    fun report(
        reach: Reach, brands: List<Long>?, brandUser: Boolean, from: LocalDate, to: LocalDate, groupBy: String, level: String?, nodeId: Long?, offerId: Long?, limit: Int, cursor: String?,
        category: String? = null,
    ): PromotionReport {
        if (brandUser && brands == null) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "no brand scope") // fail closed
        if (category != null && category !in CATEGORIES) throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad category", errors = listOf(FieldError("query.category", "invalid_value")))
        if (groupBy !in GROUPS) throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad group_by", errors = listOf(FieldError("query.group_by", "invalid_value")))
        if (to.isBefore(from)) throw ApiProblem(ProblemCode.ERR_VALIDATION, "to is before from", errors = listOf(FieldError("query.to", "invalid_value")))
        if (ChronoUnit.DAYS.between(from, to) > MAX_DAYS) throw ApiProblem(ProblemCode.ERR_VALIDATION, "to is more than $MAX_DAYS days after from", errors = listOf(FieldError("query.to", "out_of_range")))
        val offset = cursor?.let { c -> runCatching { String(Base64.getUrlDecoder().decode(c)).removePrefix("o:").toInt().takeIf { it >= 0 } }.getOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad cursor", errors = listOf(FieldError("query.cursor", "invalid_value"))) } ?: 0
        return db.readJdbi.withHandle<PromotionReport, Exception> { h ->
            val node = resolveScopedNode(h, reach, level, nodeId, ProblemCode.ERR_OUT_OF_SCOPE, from, to)
            val brandCut = if (brandUser) " AND v.brand_id = ANY(:brands)" else ""
            // A category filter or the discount-type grouping reads the promotion rows through the shared definition of docs/reports/09 (PromotionSpecSql: discount type, category of the
            // BOUGHT line); every other call reads the stable view exactly as before.
            val viaSpec = category != null || groupBy == "discount_type"
            val cte = if (viaSpec) "WITH ${PromotionSpecSql.prCte("v.business_date BETWEEN :from AND :to")} " else ""
            val src = if (viaSpec) "pr" else "dw.v_memo_promotion"
            val where = "v.is_effective AND v.business_date BETWEEN :from AND :to AND ${node.clause("v.zone_id", "v.route_id")}${if (offerId != null) " AND v.offer_id = :offer" else ""}$brandCut" +
                (if (category != null) " AND v.category_code = :category" else "")
            fun <Q : org.jdbi.v3.core.statement.SqlStatement<Q>> Q.binds(): Q {
                bind("from", from).bind("to", to)
                offerId?.let { bind("offer", it) }
                category?.let { bind("category", it) }
                if (brandUser) bindArray("brands", Long::class.javaObjectType, brands!!.ifEmpty { listOf(-1L) })
                return this
            }
            val figures = "count(DISTINCT v.memo_id) AS memos, count(*) AS rows_n, " +
                "COALESCE(sum(v.value_mtk) FILTER (WHERE v.kind = 'offer'), 0) AS discount, " +
                "COALESCE(sum(v.qty_base) FILTER (WHERE v.kind = 'free_goods'), 0) AS free_qty, COALESCE(sum(v.value_mtk) FILTER (WHERE v.kind = 'free_goods'), 0) AS free_val"
            fun figs(rs: java.sql.ResultSet) = PromotionFigures(rs.getLong("memos"), rs.getLong("rows_n"), rs.getLong("discount"), rs.getLong("free_qty"), rs.getLong("free_val"))
            val totals = node.bind(h.createQuery("${cte}SELECT $figures FROM $src v WHERE $where")).binds().map { rs, _ -> figs(rs) }.one()
            val none = "NULL::bigint AS g_offer, NULL::text AS g_code, NULL::text AS g_en, NULL::text AS g_bn, NULL::date AS g_day, NULL::bigint AS g_route, NULL::text AS g_dt"
            val (select, from2, group, order) = when (groupBy) {
                "offer" -> Quad("v.offer_id AS g_offer, o.code AS g_code, ov.title_en AS g_en, ov.title_bn AS g_bn, NULL::date AS g_day, NULL::bigint AS g_route, NULL::text AS g_dt",
                    "$src v LEFT JOIN app.offer o ON o.id = v.offer_id LEFT JOIN app.offer_version ov ON ov.id = o.current_version_id", "v.offer_id, o.code, ov.title_en, ov.title_bn", "v.offer_id")
                "day" -> Quad(none.replace("NULL::date AS g_day", "v.business_date AS g_day"), "$src v", "v.business_date", "v.business_date")
                "discount_type" -> Quad(none.replace("NULL::text AS g_dt", "v.discount_type AS g_dt"), "$src v", "v.discount_type", "v.discount_type")
                else -> Quad(none.replace("NULL::bigint AS g_route", "v.route_id AS g_route"), "$src v", "v.route_id", "v.route_id")
            }
            val rows = node.bind(h.createQuery("${cte}SELECT $select, $figures FROM $from2 WHERE $where GROUP BY $group ORDER BY $order LIMIT :lim OFFSET :off"))
                .binds().bind("lim", limit + 1).bind("off", offset).map { rs, _ ->
                    PromotionRow(
                        rs.getObject("g_offer")?.let { (it as Number).toLong() }, rs.getString("g_code"), rs.getString("g_en"), rs.getString("g_bn"),
                        rs.getObject("g_day", LocalDate::class.java)?.toString(), rs.getObject("g_route")?.let { (it as Number).toLong() }, figs(rs), rs.getString("g_dt"),
                    )
                }.list()
            val page = rows.take(limit)
            val next = if (rows.size > limit) Base64.getUrlEncoder().withoutPadding().encodeToString("o:${offset + limit}".toByteArray()) else null
            val flags = if (brandUser) null else node.bind(
                h.createQuery(
                    "SELECT count(*) FILTER (WHERE 'promo_mismatch' = ANY(f.flags)) AS a, count(*) FILTER (WHERE 'promo_not_applied' = ANY(f.flags)) AS b, count(*) FILTER (WHERE 'promo_incomplete' = ANY(f.flags)) AS c " +
                        "FROM dw.v_memo_flags f WHERE f.is_effective AND f.business_date BETWEEN :from AND :to AND ${node.clause("f.zone_id", "f.route_id")}" +
                        // with an offer_id the counts narrow to the effective memos that carry that offer (a memo flagged because NO offer was applied carries none, so it is not counted)
                        (if (offerId != null) " AND EXISTS (SELECT 1 FROM dw.v_memo_promotion pv WHERE pv.memo_id = f.memo_id AND pv.is_effective AND pv.offer_id = :offer)" else ""),
                ),
            ).bind("from", from).bind("to", to).also { q -> offerId?.let { q.bind("offer", it) } }.map { rs, _ -> PromotionFlagCounts(rs.getLong("a"), rs.getLong("b"), rs.getLong("c")) }.one()
            PromotionReport(clock.now().wire(), from.toString(), to.toString(), groupBy, node.ref, totals, flags, page, next)
        }
    }

    private data class Quad(val select: String, val from: String, val group: String, val order: String)

    companion object {
        val GROUPS = setOf("offer", "day", "route", "discount_type")
        val CATEGORIES = setOf("cigarette", "bidi", "lighter", "match")
        const val MAX_DAYS = 92L // as getFlaggedMemos: `to` at most 92 days after `from`
    }
}

/** Who reads the promotion report: the dashboard readers (TSO and above, ANALYST, ADMIN under `reports:r`) and BRAND (own brands only). SR and AMO have no portal; SUPPORT reads sync health only. */
internal val PROMOTION_ROLES: Set<Role> = DASHBOARD_ROLES

class PromotionReportDeps(val service: PromotionReportService, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM) {
    /** Mounts the route on [route]: one appended line in Wiring.kt's routes block. */
    fun install(route: Route) = route.promotionReportRoutes(this)
}

fun Route.promotionReportRoutes(d: PromotionReportDeps) {
    authenticated(d.guard) {
        get("/dashboards/promotions") {
            val p = call.principal
            if (p.role !in PROMOTION_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "the promotion report is not available to this role")
            val q = call.request.queryParameters
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            fun bad(name: String, code: String = "invalid_value"): Nothing = throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad $name", errors = listOf(FieldError("query.$name", code)))
            fun date(name: String) = q[name]?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: bad(name) } ?: today
            val nodeId = q["node_id"]?.let { it.toLongOrNull()?.takeIf { v -> v >= 0 } ?: bad("node_id") }
            val offerId = q["offer_id"]?.let { it.toLongOrNull()?.takeIf { v -> v > 0 } ?: bad("offer_id") }
            val limit = q["limit"]?.let { it.toIntOrNull()?.takeIf { v -> v in 1..500 } ?: bad("limit", "out_of_range") } ?: 100
            val category = q["category"]?.also { if (it !in PromotionReportService.CATEGORIES) bad("category") }
            val reach = d.reach.reach(p.userId, p.role, p.scopeVersion, today)
            call.respond(d.service.report(reach, p.brands, p.role == Role.BRAND, date("from"), date("to"), q["group_by"] ?: "offer", q["level"], nodeId, offerId, limit, q["cursor"], category))
        }
    }
}
