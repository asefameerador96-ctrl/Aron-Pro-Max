package com.aktcl.aron.backend.platform.audience

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Evaluation of an audience rule (lane audience-rules, contract 1.57.0): ONE function for the preview, the count of a write and the materialise job.
 *
 * - Source: `dw.agg_daily_outlet_sku.sold_qty_base` summed across routes (the aggregate already keeps only sale lines of active, unvoided memos; no `data_origin` filter,
 *   as no other reader of `dw` filters by origin). A brand is resolved AS OF THE SALE DATE through `dw.v_dim_product_history` (the semantics of the aggregator's product
 *   join), falling back to the SKU's current brand when the history has no period for the day.
 * - Universe: outlets with `status = 'active'`; an outlet with no history is never a member.
 * - Window: the N complete Dhaka months before `as_of_month`; a month with no rows counts as 0.
 * - Units: the SKUs that contributed rows to one leaf must share one `app.sku.base_unit`, else the result is [Result.mixedUnits] and carries no member.
 * - All arithmetic is bigint in SQL and Long here. No division, no float. Every value is a bound parameter; the only generated SQL text is the leaf index.
 */
object AudienceEval {
    class Member(val outletId: Long, val evidence: JsonObject)

    /**
     * [members]: the first `limit` members in outlet id order, each with its evidence. [memberCount]: every member (may exceed `members.size`). [evaluated]: the active
     * outlets. [membersSha]: SHA-256 of the ids of [members] in ascending order, joined by commas (of the empty string when there is none).
     */
    class Result(val members: List<Member>, val memberCount: Int, val evaluated: Int, val membersSha: ByteArray, val mixedUnits: Boolean)

    private val DHAKA: ZoneOffset = ZoneOffset.ofHours(6)

    /** The month a rule is evaluated for: the current Dhaka month once Dhaka time is at or past day 2, 02:00 (the last day of the previous month has been aggregated), else the previous month. */
    fun asOfMonth(now: Instant): LocalDate {
        val t = now.atOffset(DHAKA).toLocalDateTime()
        val first = t.toLocalDate().withDayOfMonth(1)
        return if (t.isBefore(first.plusDays(1).atTime(2, 0))) first.minusMonths(1) else first
    }

    /** First day of the window of [n] complete months that ends (exclusive) at [asOfMonth]. */
    fun windowFrom(asOfMonth: LocalDate, n: Int): LocalDate = asOfMonth.minusMonths(n.toLong())

    /** The rows of the aggregate one leaf counts: `a` is the aggregate row, `s` its SKU. Binds `:wf`, `:wt` and `:ids<i>`. */
    internal fun source(leaf: AudienceMeasures.Leaf, i: Int): String =
        if (leaf.measure == AudienceMeasures.BRAND_QTY) {
            "FROM dw.agg_daily_outlet_sku a JOIN app.sku s ON s.id = a.sku_id JOIN app.product_node v ON v.id = s.variant_id " +
                "LEFT JOIN LATERAL (SELECT x.brand_id FROM dw.v_dim_product_history x WHERE x.sku_id = a.sku_id AND (x.valid_from IS NULL OR x.valid_from <= a.business_date) " +
                "AND (x.valid_to IS NULL OR x.valid_to > a.business_date) LIMIT 1) ph ON true " +
                "WHERE a.business_date >= :wf AND a.business_date < :wt AND coalesce(ph.brand_id, v.parent_id) = ANY(:ids$i)"
        } else {
            "FROM dw.agg_daily_outlet_sku a JOIN app.sku s ON s.id = a.sku_id WHERE a.business_date >= :wf AND a.business_date < :wt AND a.sku_id = ANY(:ids$i)"
        }

    /** The member query. Binds `:wf` (window start), `:wl` (first day of the last month), `:wt` (window end, exclusive), `:lim`, and per leaf `:ids<i>` and `:t<i>`. */
    internal fun sql(tree: AudienceMeasures.Tree): String {
        val sb = StringBuilder("WITH months AS (SELECT CAST(g AS date) AS m FROM generate_series(CAST(:wf AS timestamp), CAST(:wl AS timestamp), interval '1 month') g)")
        tree.leaves.forEachIndexed { i, l ->
            sb.append(", s$i AS (SELECT a.outlet_id, CAST(date_trunc('month', CAST(a.business_date AS timestamp)) AS date) AS m, CAST(sum(a.sold_qty_base) AS bigint) AS qty ")
                .append(source(l, i)).append(" GROUP BY 1, 2)")
            sb.append(", l$i AS (SELECT q.outlet_id, array_to_string(array_agg(q.qty ORDER BY q.m), ',') AS months, CAST(sum(q.qty) AS bigint) AS total FROM (")
                .append("SELECT o.outlet_id, mo.m, coalesce(s.qty, 0) AS qty FROM (SELECT DISTINCT outlet_id FROM s$i) o CROSS JOIN months mo LEFT JOIN s$i s ON s.outlet_id = o.outlet_id AND s.m = mo.m")
                .append(") q GROUP BY q.outlet_id HAVING ").append(if (l.mode == AudienceMeasures.EVERY_MONTH) "min(q.qty)" else "sum(q.qty)").append(" >= :t$i)")
        }
        sb.append(" SELECT o.id AS outlet_id, count(*) OVER () AS member_count")
        tree.leaves.indices.forEach { i -> sb.append(", l$i.months AS months$i, l$i.total AS total$i") }
        sb.append(" FROM app.outlet o")
        tree.leaves.indices.forEach { i -> sb.append(" JOIN l$i ON l$i.outlet_id = o.id") }
        sb.append(" WHERE o.status = 'active' ORDER BY o.id LIMIT :lim")
        return sb.toString()
    }

    fun sha256OfIds(ids: List<Long>): ByteArray = MessageDigest.getInstance("SHA-256").digest(ids.sorted().joinToString(",").toByteArray(Charsets.UTF_8))

    /** `dw.summary_freshness.last_updated_at` of the aggregate the measures read, or null when the projector has not written the row yet. */
    fun watermark(h: Handle): Instant? =
        h.createQuery("SELECT last_updated_at FROM dw.summary_freshness WHERE table_name = 'agg_daily_outlet_sku'").map { rs, _ -> rs.getTimestamp(1).toInstant() }.findOne().orElse(null)

    /**
     * Evaluates [tree] over the [n] complete months before [asOfMonth] and returns at most [limit] members (lowest outlet ids first) with the count of all of them.
     * The caller sets the statement timeout (`SET LOCAL statement_timeout`) inside its own transaction.
     */
    fun evaluate(h: Handle, tree: AudienceMeasures.Tree, n: Int, asOfMonth: LocalDate, limit: Int): Result {
        val from = windowFrom(asOfMonth, n)
        val evaluated = h.createQuery("SELECT count(*) FROM app.outlet WHERE status = 'active'").mapTo(Int::class.java).one()
        tree.leaves.forEachIndexed { i, l ->
            val units = h.createQuery("SELECT count(DISTINCT s.base_unit) " + source(l, i)).bind("wf", from).bind("wt", asOfMonth)
                .bindArray("ids$i", Long::class.javaObjectType, l.ids).mapTo(Int::class.java).one()
            if (units > 1) return Result(emptyList(), 0, evaluated, sha256OfIds(emptyList()), true)
        }
        var q = h.createQuery(sql(tree)).bind("wf", from).bind("wl", asOfMonth.minusMonths(1)).bind("wt", asOfMonth).bind("lim", limit)
        tree.leaves.forEachIndexed { i, l -> q = q.bindArray("ids$i", Long::class.javaObjectType, l.ids).bind("t$i", l.threshold) }
        var count = 0
        val members = q.map { rs, _ ->
            count = rs.getInt("member_count")
            Member(rs.getLong("outlet_id"), buildJsonObject {
                put("n", n)
                put("leaves", buildJsonArray {
                    tree.leaves.indices.forEach { i ->
                        add(buildJsonObject {
                            put("i", i)
                            put("months", buildJsonArray { rs.getString("months$i").split(',').forEach { add(JsonPrimitive(it.toLong())) } })
                            put("total", rs.getLong("total$i"))
                        })
                    }
                })
            })
        }.list()
        return Result(members, count, evaluated, sha256OfIds(members.map { it.outletId }), false)
    }
}
