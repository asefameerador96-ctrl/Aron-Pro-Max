package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.exitIfFatal
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.KpiPayout
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The FF-KPI engine around the rules of [KpiEngine] (D-KPI-ENGINE-01..08): the monthly preparation and the daily calculation. It runs in the worker and is the only writer of
 * the result table; the report, the workbook, the explanation page and the SR app read what it stored.
 *
 * - [prepare]: the territory decisions from the previous calendar month, the active SRs with the routes they hold, and per SR and line the target and the amount. Each run is a new
 *   version and the earlier one is kept. A change of a target, an amount or an assignment counts only after another run.
 * - [calculate]: the month from its 1st to a date, from the daily aggregates (never the memo lines), upserted per SR and line: running it twice stores the same rows.
 * - [daily]: once a day, the month that contains yesterday; on the 1st that is the previous month with its last day, which is then closed and locked, and the new month is prepared.
 */
class KpiEngineService(private val db: Database, private val clock: AronClock = AronClock.SYSTEM, private val config: ServerConfig? = null) {
    private val log = LoggerFactory.getLogger("aron.kpi-engine")

    enum class Outcome(val wire: String) { DONE("done"), NO_PLAN("no_plan"), CLOSED("closed"), FAILED("failed") }
    class Prepared(val outcome: Outcome, val id: Long?)

    private fun today(): LocalDate = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()
    private fun first(d: LocalDate): LocalDate = d.withDayOfMonth(1)
    private fun last(month: LocalDate): LocalDate = YearMonth.from(month).atEndOfMonth()

    private fun lock(h: Handle, month: LocalDate) {
        h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", "kpi-engine:$month").mapTo(String::class.java).findOne()
    }

    private class Sr(val id: Long) { val routes = ArrayList<Long>(); val zones = HashMap<Long, Int>(); var zone = 0L; var territory = 0L }
    private class Cell(val user: Long, val key: String, val target: Long, val amount: Long, val bonus: Long, val reason: String)

    /** Prepares [month] as its next version. A closed month is not prepared again. */
    fun prepare(month: LocalDate, by: Long? = null): Prepared = db.jdbi.inTransaction<Prepared, Exception> { h ->
        lock(h, month)
        val current = KpiEngineStore.current(h, month)
        if (current?.closedAt != null) return@inTransaction Prepared(Outcome.CLOSED, current.id)
        val plan = KpiPlans.effective(h, month) ?: return@inTransaction Prepared(Outcome.NO_PLAN, null)
        val rules = plan.engine ?: return@inTransaction Prepared(Outcome.NO_PLAN, null)
        val lines = plan.ordered().filter { it.active }
        val prevFrom = month.minusMonths(1)
        val prevTo = month.minusDays(1)

        // Last month's sales of every territory: per brand, and its cigarettes as a whole.
        val brandSales = HashMap<Pair<Long, Long>, Long>()
        val cigarettes = HashMap<Long, Long>()
        h.createQuery(
            """
            SELECT z.territory_id, v.parent_id, s.category_code, sum(a.sold_qty_base)
              FROM dw.agg_daily_route_sku a JOIN app.sku s ON s.id = a.sku_id LEFT JOIN app.product_node v ON v.id = s.variant_id
              JOIN app.route r ON r.id = a.route_id JOIN app.zone z ON z.id = r.zone_id
             WHERE a.business_date BETWEEN :f AND :t GROUP BY 1, 2, 3
            """,
        ).bind("f", prevFrom).bind("t", prevTo).map { rs, _ ->
            val territory = rs.getLong(1); val brand = rs.getLong(2); val sold = rs.getLong(4)
            brandSales.merge(territory to brand, sold, Long::plus)
            if (rs.getString(3) == "cigarette") cigarettes.merge(territory, sold, Long::plus)
        }.list()

        // The active SRs that hold a route, as the month stands now (its last day once it is over, its first day before it starts).
        val asOf = today().coerceIn(month, last(month))
        val srs = LinkedHashMap<Long, Sr>()
        val territoryOf = HashMap<Long, Long>()
        h.createQuery(
            """
            SELECT a.user_id, a.route_id, r.zone_id, z.territory_id
              FROM app.route_assignment a JOIN app.route r ON r.id = a.route_id JOIN app.zone z ON z.id = r.zone_id JOIN app.app_user u ON u.id = a.user_id
             WHERE a.kind = 'primary' AND a.valid_from <= :d AND (a.valid_to IS NULL OR a.valid_to > :d) AND r.kind = 'sr' AND r.status = 'active' AND u.role = 'SR' AND u.status = 'active'
             ORDER BY a.user_id, a.route_id
            """,
        ).bind("d", asOf).map { rs, _ ->
            val sr = srs.getOrPut(rs.getLong(1)) { Sr(rs.getLong(1)) }
            sr.routes += rs.getLong(2); sr.zones.merge(rs.getLong(3), 1, Int::plus); territoryOf[rs.getLong(3)] = rs.getLong(4)
        }.list()
        srs.values.forEach { sr -> sr.zone = sr.zones.entries.sortedWith(compareBy({ -it.value }, { it.key })).first().key; sr.territory = territoryOf.getValue(sr.zone) }
        val srOf = HashMap<Long, Long>().also { m -> srs.values.forEach { sr -> sr.routes.forEach { m[it] = sr.id } } }

        // The approved targets of the month and last month's calls, by route, added up to the SR that holds the route.
        fun <K> targets(sql: String, key: (java.sql.ResultSet) -> K): Map<Pair<Long, K>, Long> {
            val out = HashMap<Pair<Long, K>, Long>()
            h.createQuery(sql).bind("m", month).map { rs, _ -> srOf[rs.getLong(1)]?.let { out.merge(it to key(rs), rs.getLong(3), Long::plus) } }.list()
            return out
        }
        val brandTarget = targets(
            "SELECT t.route_id, v.parent_id, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id JOIN app.product_node v ON v.id = s.variant_id WHERE t.month = :m GROUP BY 1, 2",
        ) { it.getLong(2) }
        val categoryTarget = targets("SELECT t.route_id, s.category_code, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id WHERE t.month = :m GROUP BY 1, 2") { it.getString(2) }
        // The brand table, as every other reader: a territory target set writes its sum per brand there, and the admin's KPI target upload writes only there.
        val memoTarget = targets("SELECT t.route_id, t.brand_id, sum(t.memo_target) FROM app.route_brand_kpi_target t WHERE t.month = :m GROUP BY 1, 2") { it.getLong(2) }
        val calls = HashMap<Long, LongArray>()
        h.createQuery("SELECT route_id, sum(successful_calls), sum(target_outlets), sum(visits) FROM dw.agg_daily_route WHERE business_date BETWEEN :f AND :t GROUP BY 1").bind("f", prevFrom).bind("t", prevTo)
            .map { rs, _ -> srOf[rs.getLong(1)]?.let { sr -> calls.getOrPut(sr) { LongArray(3) }.let { a -> for (i in 0..2) a[i] += rs.getLong(2 + i) } } }.list()

        // The amount of a line at a territory: its own row, else the division, the wing, the company default; no row is 0.
        val planRows = plan.amounts.associateBy { Triple(it.componentKey, it.scopeType, it.scopeId) }
        val chains = h.createQuery("SELECT t.id, t.division_id, d.wing_id FROM app.territory t JOIN app.division d ON d.id = t.division_id WHERE t.id = ANY(:t)")
            .bindArray("t", Long::class.javaObjectType, srs.values.map { it.territory }.distinct())
            .map { rs, _ -> rs.getLong(1) to listOf("territory" to rs.getLong(1), "division" to rs.getLong(2), "wing" to rs.getLong(3), "default" to 0L) }.list().toMap()
        fun amount(territory: Long, key: String) = chains.getValue(territory).firstNotNullOfOrNull { (type, id) -> planRows[Triple(key, type, id)]?.amountMtk } ?: 0L

        val decisions = HashMap<Long, Map<String, KpiEngine.Decision>>()
        for (t in chains.keys) {
            fun of(section: String) = lines.filter { it.section == section }
            fun priced(section: String) = of(section).map { KpiEngine.Line(it.key, amount(t, it.key)) }
            fun sold(section: String) = of(section).associate { it.key to (brandSales[t to it.brandId!!] ?: 0L) }
            decisions[t] = (KpiEngine.salesDecisions(rules, priced("cig_sales"), sold("cig_sales"), cigarettes[t] ?: 0L) + KpiEngine.memoDecisions(rules, priced("cig_memo"), sold("cig_memo"))).associateBy { it.key }
        }

        if (current != null) h.createUpdate("UPDATE app.kpi_preparation SET is_current = false WHERE id = :i").bind("i", current.id).execute()
        val snapshot = JsonObject(plan.json() + ("name" to JsonPrimitive(plan.name)))
        val id = h.createQuery(
            "INSERT INTO app.kpi_preparation (month, version, plan_month, plan_version, plan, days_total, sr_count, prepared_by) " +
                "VALUES (:m, (SELECT COALESCE(max(version), 0) + 1 FROM app.kpi_preparation WHERE month = :m), :pm, :pv, CAST(:p AS jsonb), :d, :n, :by) RETURNING id",
        ).bind("m", month).bind("pm", plan.month).bind("pv", plan.version).bind("p", snapshot.toString()).bind("d", rules.daysTotal).bind("n", srs.size).bind("by", by).mapTo(Long::class.java).one()

        val rowsD = decisions.entries.sortedBy { it.key }.flatMap { (t, ds) -> ds.values.map { t to it } }
        batch(h, rowsD, "INSERT INTO app.kpi_territory_decision (preparation_id, territory_id, component_key, previous_sales, amount_mtk, bonus_mtk, reason) VALUES (:p, :t, :k, :s, :a, :b, :r)") { q, (t, d) ->
            q.bind("p", id).bind("t", t).bind("k", d.key).bind("s", d.previousSales).bind("a", d.amountMtk).bind("b", d.bonusMtk).bind("r", d.reason.wire)
        }
        val previousCpr = srs.keys.associateWith { u -> calls[u]?.takeIf { it[0] > 0L || it[2] > 0L }?.let { KpiEngine.cprBp(it[0], it[1]) } }
        batch(h, srs.values.toList(), "INSERT INTO app.kpi_prepared_sr (preparation_id, user_id, zone_id, territory_id, route_ids, previous_cpr_bp) VALUES (:p, :u, :z, :t, CAST(:r AS bigint[]), :c)") { q, sr ->
            q.bind("p", id).bind("u", sr.id).bind("z", sr.zone).bind("t", sr.territory).bind("r", sr.routes.joinToString(",", "{", "}")).bind("c", previousCpr[sr.id])
        }
        val cells = srs.values.flatMap { sr ->
            lines.mapNotNull { c ->
                val d = decisions.getValue(sr.territory)[c.key]
                when (c.section) {
                    "cig_sales" -> d!!.takeIf { it.shown }?.let { Cell(sr.id, c.key, if (it.reason == KpiEngine.Reason.NOT_ELIGIBLE) 0L else brandTarget[sr.id to c.brandId!!] ?: 0L, it.amountMtk, it.bonusMtk, it.reason.wire) }
                    "cig_memo" -> Cell(sr.id, c.key, memoTarget[sr.id to c.brandId!!] ?: 0L, d!!.amountMtk, 0L, d.reason.wire)
                    "blm" -> Cell(sr.id, c.key, categoryTarget[sr.id to c.category!!] ?: 0L, amount(sr.territory, c.key), 0L, "eligible")
                    // No call records last month: no CPR KPI for the SR.
                    else -> previousCpr[sr.id]?.let { Cell(sr.id, c.key, KpiEngine.cprTargetBp(it, rules.cpr).toLong(), amount(sr.territory, c.key), 0L, "eligible") }
                }
            }
        }
        batch(h, cells, "INSERT INTO app.kpi_sr_result (preparation_id, user_id, component_key, month, target, amount_mtk, bonus_mtk, reason) VALUES (:p, :u, :k, :m, :t, :a, :b, :r)") { q, c ->
            q.bind("p", id).bind("u", c.user).bind("k", c.key).bind("m", month).bind("t", c.target).bind("a", c.amount).bind("b", c.bonus).bind("r", c.reason)
        }
        log.info("kpi month {} prepared: {} SRs, {} lines", YearMonth.from(month), srs.size, cells.size)
        Prepared(Outcome.DONE, id)
    }

    private fun <T> batch(h: Handle, rows: List<T>, sql: String, bind: (org.jdbi.v3.core.statement.PreparedBatch, T) -> Unit) {
        for (part in rows.chunked(2_000)) { val b = h.prepareBatch(sql); part.forEach { bind(b, it); b.add() }; b.execute() }
    }

    /**
     * Calculates the current preparation of [month] up to [through] and stores the result of every SR and line. [close] locks the month afterwards (its last day must be counted).
     * Answers the number of rows, or null when the month has no preparation or is closed.
     */
    fun calculate(month: LocalDate, through: LocalDate, close: Boolean = false): Int? {
        require(through in month..last(month)) { "through $through is not in the month" }
        require(!close || through == last(month)) { "a month is closed with its last day" }
        val started = System.nanoTime()
        return db.jdbi.inTransaction<Int?, Exception> { h ->
            lock(h, month)
            val prep = KpiEngineStore.current(h, month)?.takeIf { it.closedAt == null } ?: return@inTransaction null
            val lines = prep.plan.components.associateBy { it.key }
            // One company-wide figure: the dates with any sale, Fridays left out.
            val worked = h.createQuery("SELECT count(DISTINCT business_date) FROM dw.agg_daily_route WHERE business_date BETWEEN :f AND :t AND active_memo_count > 0 AND extract(isodow FROM business_date) <> 5")
                .bind("f", month).bind("t", through).mapTo(Int::class.java).one()
            val elapsed = KpiEngine.daysElapsed(worked, prep.daysTotal)
            fun <K> actuals(sql: String, key: (java.sql.ResultSet) -> K): Map<Pair<Long, K>, LongArray> =
                h.createQuery(sql).bind("p", prep.id).bind("f", month).bind("t", through).map { rs, _ -> (rs.getLong(1) to key(rs)) to longArrayOf(rs.getLong(3), rs.getLong(4)) }.list().toMap()
            val routes = "FROM app.kpi_prepared_sr p CROSS JOIN LATERAL unnest(p.route_ids) AS r(id)"
            val brand = actuals("SELECT p.user_id, a.brand_id, sum(a.sold_qty_base), sum(a.memo_count) $routes JOIN dw.agg_daily_route_brand a ON a.route_id = r.id AND a.business_date BETWEEN :f AND :t WHERE p.preparation_id = :p GROUP BY 1, 2") { it.getLong(2) }
            val category = actuals(
                "SELECT p.user_id, s.category_code, sum(a.sold_qty_base), 0 $routes JOIN dw.agg_daily_route_sku a ON a.route_id = r.id AND a.business_date BETWEEN :f AND :t JOIN app.sku s ON s.id = a.sku_id WHERE p.preparation_id = :p GROUP BY 1, 2",
            ) { it.getString(2) }
            val calls = actuals("SELECT p.user_id, 0, sum(a.successful_calls), sum(a.target_outlets) $routes JOIN dw.agg_daily_route a ON a.route_id = r.id AND a.business_date BETWEEN :f AND :t WHERE p.preparation_id = :p GROUP BY 1") { 0 }
            val rows = h.createQuery("SELECT user_id, component_key, target, amount_mtk FROM app.kpi_sr_result WHERE preparation_id = :p ORDER BY user_id, component_key").bind("p", prep.id)
                .map { rs, _ -> Cell(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), 0L, "") }.list()
            val now = java.time.OffsetDateTime.ofInstant(clock.now(), java.time.ZoneOffset.UTC)
            batch(
                h, rows,
                "UPDATE app.kpi_sr_result SET actual = :a, projection_milli = :pr, raw_bp = :raw, printed_bp = :pb, earned_mtk = :e, status = :s, through_date = :t, calculated_at = :now " +
                    "WHERE preparation_id = :p AND user_id = :u AND component_key = :k",
            ) { q, r ->
                val c = lines.getValue(r.key)
                val actual = when (c.measure) {
                    "sales_volume_brand" -> brand[r.user to c.brandId!!]?.get(0) ?: 0L
                    "memo_count_brand" -> brand[r.user to c.brandId!!]?.get(1) ?: 0L
                    "sales_volume_category" -> category[r.user to c.category!!]?.get(0) ?: 0L
                    else -> calls[r.user to 0]?.let { KpiEngine.cprBp(it[0], it[1]) }?.toLong() ?: 0L
                }.coerceIn(0L, KpiPayout.MAX_QUANTITY)
                val x = KpiEngine.line(r.target, actual, r.amount, c.thresholdBp ?: prep.plan.thresholdBp, c.capBp ?: prep.plan.capBp, prep.daysTotal, elapsed, c.measure == "cpr", KpiPayout.Display.fromWire(c.display))
                q.bind("a", actual).bind("pr", x.projectionMilli).bind("raw", x.rawBp).bind("pb", x.printedBp).bind("e", x.earnedMtk).bind("s", x.status.wire).bind("t", through).bind("now", now)
                    .bind("p", prep.id).bind("u", r.user).bind("k", r.key)
            }
            val ms = ((System.nanoTime() - started) / 1_000_000L).toInt()
            h.createUpdate("INSERT INTO app.kpi_calculation (preparation_id, through_date, days_total, days_elapsed, sr_count, row_count, duration_ms) VALUES (:p, :t, :d, :e, :n, :r, :ms)")
                .bind("p", prep.id).bind("t", through).bind("d", prep.daysTotal).bind("e", elapsed).bind("n", prep.srCount).bind("r", rows.size).bind("ms", ms).execute()
            if (close) h.createUpdate("UPDATE app.kpi_preparation SET closed_at = now() WHERE id = :p").bind("p", prep.id).execute()
            log.info("kpi month {} calculated to {}: {} SRs, {} rows, {} ms{}", YearMonth.from(month), through, prep.srCount, rows.size, ms, if (close) ", closed" else "")
            rows.size
        }
    }

    private fun prepared(month: LocalDate): Boolean = db.jdbi.withHandle<Boolean, Exception> { h -> KpiEngineStore.current(h, month) != null }

    /** True when the current preparation of [month] has a calculation up to [through]. */
    private fun calculated(month: LocalDate, through: LocalDate): Boolean = db.jdbi.withHandle<Boolean, Exception> { h ->
        h.createQuery("SELECT EXISTS (SELECT 1 FROM app.kpi_calculation c JOIN app.kpi_preparation p ON p.id = c.preparation_id WHERE p.month = :m AND p.is_current AND c.through_date >= :t)")
            .bind("m", month).bind("t", through).mapTo(Boolean::class.java).one()
    }

    /**
     * True when the daily totals of [from]..[to] are finished: no route-day of the range waits in the rebuild queue, and every planned route of the last day has its row.
     * A key that failed for good (`dead_at`) does not hold the month up; the sync-health page shows it.
     */
    private fun totalsReady(from: LocalDate, to: LocalDate): Boolean = db.jdbi.withHandle<Boolean, Exception> { h ->
        h.createQuery(
            """
            SELECT NOT EXISTS (SELECT 1 FROM app.dirty_key k WHERE k.kind = 'route_day_agg' AND k.business_date BETWEEN :f AND :t AND k.dead_at IS NULL)
               AND NOT EXISTS (SELECT 1 FROM app.route_day rd WHERE rd.business_date = :t AND rd.planned
                                  AND NOT EXISTS (SELECT 1 FROM dw.agg_daily_route a WHERE a.route_id = rd.route_id AND a.business_date = rd.business_date))
            """,
        ).bind("f", from).bind("t", to).mapTo(Boolean::class.java).one()
    }

    /**
     * True when an SR was prepared without any sales target (or any memo target) and a target of that kind arrived for one of the SR's routes afterwards: the targets of a month are
     * often approved after the 1st, and the SR would earn nothing until somebody pressed "Run preparation again" (D-KPI-ENGINE-10). A change of an existing target still waits for that button.
     */
    private fun targetsArrived(month: LocalDate): Boolean = db.jdbi.withHandle<Boolean, Exception> { h ->
        val prep = KpiEngineStore.current(h, month)?.takeIf { it.closedAt == null } ?: return@withHandle false
        fun arrived(table: String, quantity: String, sections: Set<String>): Boolean {
            val keys = prep.plan.components.filter { it.section in sections }.map { it.key }
            return keys.isNotEmpty() && h.createQuery(
                """
                SELECT EXISTS (SELECT 1 FROM app.kpi_prepared_sr s JOIN app.kpi_preparation p ON p.id = s.preparation_id CROSS JOIN LATERAL unnest(s.route_ids) AS r(id)
                                 JOIN $table t ON t.route_id = r.id AND t.month = p.month AND t.$quantity > 0 AND t.updated_at > p.prepared_at
                                WHERE s.preparation_id = :p AND NOT EXISTS (SELECT 1 FROM app.kpi_sr_result x WHERE x.preparation_id = s.preparation_id AND x.user_id = s.user_id
                                                                               AND x.component_key = ANY(:k) AND x.target > 0))
                """,
            ).bind("p", prep.id).bindArray("k", String::class.java, keys).mapTo(Boolean::class.java).one()
        }
        arrived("app.route_monthly_target", "qty_base", setOf("cig_sales", "blm")) || arrived("app.route_brand_kpi_target", "memo_target", setOf("cig_memo"))
    }

    private var changedCheckAt: Instant = Instant.EPOCH

    /** Totals of [month]..[through] that changed after the last calculation (a phone that uploaded late). Looked at once an hour, and a calculation is repeated after [RECALC_HOURS] at the earliest. */
    private fun changedSince(month: LocalDate, through: LocalDate): Boolean {
        if (clock.now().isBefore(changedCheckAt.plusSeconds(3_600))) return false
        changedCheckAt = clock.now()
        return db.jdbi.withHandle<Boolean, Exception> { h ->
            h.createQuery(
                """
                SELECT EXISTS (SELECT 1 FROM (SELECT c.finished_at FROM app.kpi_calculation c JOIN app.kpi_preparation p ON p.id = c.preparation_id
                                               WHERE p.month = :m AND p.is_current ORDER BY c.id DESC LIMIT 1) l
                                 JOIN dw.agg_daily_route a ON a.business_date BETWEEN :m AND :t AND a.updated_at > l.finished_at
                                WHERE l.finished_at < CAST(:before AS timestamptz))
                """,
            ).bind("m", month).bind("t", through).bind("before", java.time.OffsetDateTime.ofInstant(clock.now().minusSeconds(RECALC_HOURS * 3_600L), java.time.ZoneOffset.UTC)).mapTo(Boolean::class.java).one()
        }
    }

    /**
     * The scheduled work of the day; safe to call again (it does nothing once the day is done). Every ended month that is still open is calculated with its last day and closed, so a
     * worker that was down on the 1st closes it on its next day; then the running month is prepared if it is not, and calculated up to yesterday.
     *
     * A locked month cannot be corrected and the decisions and CPR targets of a month come from the month before, so both wait until the daily totals of the ended month are finished
     * (D-KPI-ENGINE-09): on 1 January 2027 pre-prod locked December with two days of calls missing. Until then the ended month shows its figures so far. After [WAIT_DAYS] days they go ahead.
     */
    fun daily() {
        val today = today()
        val yesterday = today.minusDays(1)
        val running = first(today)
        if (first(yesterday) != running && !prepared(first(yesterday))) prepare(first(yesterday))
        val late = today.dayOfMonth > WAIT_DAYS
        val ended = db.jdbi.withHandle<List<LocalDate>, Exception> { h ->
            h.createQuery("SELECT month FROM app.kpi_preparation WHERE is_current AND closed_at IS NULL AND month < :m ORDER BY month").bind("m", running).mapTo(LocalDate::class.java).list()
        }
        for (month in ended) {
            if (targetsArrived(month)) prepare(month)
            val ready = totalsReady(month, last(month))
            if (!ready && late) log.error("kpi month {} is closed with daily totals still waiting", YearMonth.from(month))
            if (ready || late) calculate(month, last(month), close = true)
            else if (!calculated(month, last(month))) { calculate(month, last(month)); log.warn("kpi month {} stays open: daily totals are still waiting", YearMonth.from(month)) }
        }
        if (!prepared(running)) {
            val previous = running.minusMonths(1)
            if (!late && !totalsReady(previous, last(previous))) return
            prepare(running)
        }
        if (yesterday.isBefore(running)) return
        val due = !calculated(running, yesterday)
        if (due && targetsArrived(running)) prepare(running)
        if (due || changedSince(running, yesterday)) calculate(running, yesterday)
    }

    /** The open "Run preparation again" requests, oldest first: prepare, then calculate what the month has so far. A failed one is answered `failed` and does not stop the others. */
    fun runRequests(): Int {
        val open = db.jdbi.withHandle<List<Triple<UUID, LocalDate, Long>>, Exception> { h ->
            h.createQuery("SELECT request_uuid, month, requested_by FROM app.kpi_run_request WHERE outcome IS NULL ORDER BY requested_at LIMIT 20")
                .map { rs, _ -> Triple(rs.getObject(1, UUID::class.java), rs.getObject(2, LocalDate::class.java), rs.getLong(3)) }.list()
        }
        for ((uuid, month, by) in open) {
            val r = try {
                val p = prepare(month, by)
                val through = minOf(today().minusDays(1), last(month))
                // A run asked for by hand never closes a month: [daily] does.
                if (p.outcome == Outcome.DONE && !through.isBefore(month)) calculate(month, through)
                p
            } catch (e: Exception) {
                log.error("kpi run request failed: {}", e.javaClass.simpleName)
                Prepared(Outcome.FAILED, null)
            }
            db.jdbi.useHandle<Exception> { h ->
                h.createUpdate("UPDATE app.kpi_run_request SET outcome = :o, preparation_id = :p, finished_at = now() WHERE request_uuid = :u AND outcome IS NULL").bind("o", r.outcome.wire).bind("p", r.id).bind("u", uuid).execute()
            }
        }
        return open.size
    }

    /** The worker's timer: requests every minute, the daily run from `cfg.kpi.engine_hour` of the Dhaka day. */
    fun start() {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "kpi-engine").apply { isDaemon = true } }.scheduleWithFixedDelay({
            runCatching {
                runRequests()
                if (clock.now().atZone(DHAKA).hour >= (config?.int(HOUR_KEY) ?: 2)) daily()
            }.onFailure { it.exitIfFatal(log, "kpi engine"); log.error("kpi engine failed: {}", it.javaClass.simpleName) }
        }, 2, 1, TimeUnit.MINUTES)
    }

    companion object {
        const val HOUR_KEY = "cfg.kpi.engine_hour"

        /** The last day of a month on which the closing of the month before still waits for its daily totals. */
        const val WAIT_DAYS = 3
        const val RECALC_HOURS = 3
        private val DHAKA = java.time.ZoneId.of("Asia/Dhaka")
    }
}

/** A prepared month as its readers need it. */
internal class KpiPreparation(val id: Long, val month: LocalDate, val version: Int, val plan: KpiPlan, val daysTotal: Int, val srCount: Int, val preparedAt: Instant, val closedAt: Instant?)

/** The reads of the engine's tables, shared by the engine and its readers. */
internal object KpiEngineStore {
    fun current(h: Handle, month: LocalDate): KpiPreparation? =
        h.createQuery("SELECT id, version, plan::text, days_total, sr_count, prepared_at, closed_at FROM app.kpi_preparation WHERE month = :m AND is_current").bind("m", month).map { rs, _ ->
            KpiPreparation(rs.getLong(1), month, rs.getInt(2), KpiPlans.ofSnapshot(month, Json.parseToJsonElement(rs.getString(3)).jsonObject), rs.getInt(4), rs.getInt(5), rs.getTimestamp(6).toInstant(), rs.getTimestamp(7)?.toInstant())
        }.findOne().orElse(null)

    /** The last calculation of a preparation: the through date and the days counted. */
    fun lastRun(h: Handle, preparationId: Long): Pair<LocalDate, Int>? =
        h.createQuery("SELECT through_date, days_elapsed FROM app.kpi_calculation WHERE preparation_id = :p ORDER BY id DESC LIMIT 1").bind("p", preparationId)
            .map { rs, _ -> rs.getObject(1, LocalDate::class.java) to rs.getInt(2) }.findOne().orElse(null)

    /** The months that have a preparation, with the plan each was made from. */
    fun months(h: Handle): List<KpiPlan> = h.createQuery("SELECT month FROM app.kpi_preparation WHERE is_current ORDER BY month DESC").mapTo(LocalDate::class.java).list().mapNotNull { current(h, it)?.plan }

    /** The preparations of a month, newest first, each with its last calculation, and the run requests that wait or ended last. */
    fun runs(h: Handle, month: LocalDate): JsonObject = buildJsonObject {
        put("month", YearMonth.from(month).toString())
        put("preparations", buildJsonArray {
            h.createQuery(
                """
                SELECT p.version, p.is_current, p.plan_month, p.plan_version, p.sr_count, p.prepared_at, u.username, p.closed_at, c.through_date, c.days_elapsed, c.days_total, c.row_count, c.duration_ms, c.finished_at
                  FROM app.kpi_preparation p LEFT JOIN app.app_user u ON u.id = p.prepared_by
                  LEFT JOIN LATERAL (SELECT * FROM app.kpi_calculation x WHERE x.preparation_id = p.id ORDER BY x.id DESC LIMIT 1) c ON true
                 WHERE p.month = :m ORDER BY p.version DESC LIMIT 50
                """,
            ).bind("m", month).map { rs, _ ->
                buildJsonObject {
                    put("version", rs.getInt(1)); put("current", rs.getBoolean(2)); put("plan_month", YearMonth.from(rs.getObject(3, LocalDate::class.java)).toString()); put("plan_version", rs.getInt(4))
                    put("sr_count", rs.getInt(5)); put("prepared_at", rs.getTimestamp(6).toInstant().wire()); put("prepared_by", rs.getString(7)?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("closed_at", rs.getTimestamp(8)?.toInstant()?.wire()?.let { JsonPrimitive(it) } ?: JsonNull)
                    val through = rs.getObject(9, LocalDate::class.java)
                    if (through == null) put("calculation", JsonNull) else put("calculation", buildJsonObject {
                        put("through_date", through.toString()); put("days_elapsed", rs.getInt(10)); put("days_total", rs.getInt(11)); put("rows", rs.getInt(12)); put("duration_ms", rs.getInt(13))
                        put("finished_at", rs.getTimestamp(14).toInstant().wire())
                    })
                }
            }.list().forEach { add(it) }
        })
        put("requests", buildJsonArray {
            h.createQuery("SELECT q.request_uuid, q.reason, u.username, q.requested_at, q.outcome, q.finished_at FROM app.kpi_run_request q JOIN app.app_user u ON u.id = q.requested_by WHERE q.month = :m ORDER BY q.requested_at DESC LIMIT 10")
                .bind("m", month).map { rs, _ ->
                    buildJsonObject {
                        put("request_uuid", rs.getString(1)); put("reason", rs.getString(2)); put("requested_by", rs.getString(3)); put("requested_at", rs.getTimestamp(4).toInstant().wire())
                        put("outcome", rs.getString(5) ?: "waiting"); put("finished_at", rs.getTimestamp(6)?.toInstant()?.wire()?.let { JsonPrimitive(it) } ?: JsonNull)
                    }
                }.list().forEach { add(it) }
        })
    }

    /** Asks the worker to prepare [month] again. The same uuid is answered as the first time; a month without an engine plan or a closed month is refused at once. */
    fun request(db: Database, actor: AronPrincipal, month: LocalDate, uuid: UUID, reason: String, requestId: String?): JsonObject = db.jdbi.inTransaction<JsonObject, Exception> { h ->
        val known = h.createQuery("SELECT month FROM app.kpi_run_request WHERE request_uuid = :u").bind("u", uuid).mapTo(LocalDate::class.java).findOne().orElse(null)
        if (known != null && known != month) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the request id was used for another month")
        if (known == null) {
            if (current(h, month)?.closedAt != null) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the KPI month is closed")
            if (KpiPlans.effective(h, month) == null) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no engine plan applies to ${YearMonth.from(month)}")
            h.createUpdate("INSERT INTO app.kpi_run_request (request_uuid, month, reason, requested_by) VALUES (:u, :m, :r, :by)").bind("u", uuid).bind("m", month).bind("r", reason).bind("by", actor.userId).execute()
            AuditLog.write(h, actor, "kpi_run_request", uuid.toString(), "create", null, buildJsonObject { put("month", YearMonth.from(month).toString()) }, reason, requestId)
        }
        runs(h, month)
    }
}
