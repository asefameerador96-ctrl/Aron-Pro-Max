package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.WorkingCalendarRepo
import com.aktcl.aron.rules.NodeCalendar
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.YearMonth

/**
 * The absence figures of the SR KPI dashboard (manual screen 60; request docs/requests/sr-kpi-absence-count.md; D-KPI-ABSENCE-01), added to `RouteSnapshot.kpi` as
 * `absent_days` and `absent_limit_days` (contract 1.33.0, additive).
 *
 * RULE (the manual's: "an SR absent more than 2 days in a month is not considered for that month's KPI bonus"; the owner has not defined anything finer, so the literal reading is built):
 * - the window is the Dhaka month of the bundle date, from its 1st (or the day the SR's assignment to the route began, when later) up to and including `through_date`, the last
 *   CLOSED business date (today is never in a server figure, same rule as the other KPI figures);
 * - a day counts only when it is a WORKING day at the route's zone path (weekend, holidays and make-up days of [WorkingCalendarRepo], the same calendar that fills `RouteCalendar`);
 * - the SR is absent on such a day when the server holds no check-in of the SR for that business date (`app.attendance_event`, kind `check_in`, not voided, by `user_id`;
 *   the unique index `attendance_event_once` makes it one per user and date). Approved leave and a half day are NOT treated differently: the office has no leave-as-present rule from the owner yet, so a leave day
 *   without a check-in is an absent day (open question for the owner, listed in the request file);
 * - the limit is `cfg.target.kpi_absent_limit_days` (global, admin portal settings, default 2 = the manual); read from the database INSIDE the bundle snapshot, never through the process-wide
 *   config cache (rule C3 of the bundle builder), like the global weekend.
 * A route with no SR (and a route with no `kpi` object at all) carries neither member: nothing is invented. An empty window (the 1st of the month: `through_date` is the last day of the month before) counts 0.
 * Never accepts a client id.
 */
object SrKpiAbsence {
    const val LIMIT_KEY = "cfg.target.kpi_absent_limit_days"
    const val DEFAULT_LIMIT = 2

    /** Working days of `[from, through]` (clamped to [month]) at [cal] with no date in [checkIns]. An empty window counts 0. */
    fun absentDays(cal: NodeCalendar, month: YearMonth, from: LocalDate, through: LocalDate, checkIns: Set<LocalDate>): Int {
        var d = maxOf(from, month.atDay(1))
        val end = minOf(through, month.atEndOfMonth())
        var n = 0
        while (!d.isAfter(end)) {
            if (cal.isWorking(d.toKotlinLocalDate()) && d !in checkIns) n++
            d = d.plusDays(1)
        }
        return n
    }

    /** A stored limit value as the integer the contract carries: 0..31, else the manual's default. */
    fun limitOf(raw: String?): Int =
        runCatching { Json.parseToJsonElement(raw!!).jsonPrimitive.intOrNull }.getOrNull()?.takeIf { it in 0..31 } ?: DEFAULT_LIMIT

    /** The global limit valid at [at] (the cfg_value row, else the registry default of cfg_key, else [DEFAULT_LIMIT]). */
    fun limit(h: Handle, at: Instant): Int = limitOf(
        h.createQuery(
            """
            SELECT coalesce((SELECT v.value FROM app.cfg_value v WHERE v.key = k.key AND v.scope_type = 'global' AND v.effective_from <= :at
                                AND (v.effective_to IS NULL OR v.effective_to > :at) ORDER BY v.effective_from DESC LIMIT 1), k.default_value)::text
              FROM app.cfg_key k WHERE k.key = :k
            """,
        ).bind("k", LIMIT_KEY).bind("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC)).mapTo(String::class.java).findOne().orElse(null),
    )

    /**
     * Adds `absent_days` and `absent_limit_days` to the `kpi` object of each route that has one and an SR. [routes]: route id to zone id; [srs]: route id to the SR's user id.
     * Routes without a `kpi` object, or without an SR, are returned unchanged.
     */
    fun addTo(
        h: Handle, kpi: Map<Long, JsonObject>, routes: Map<Long, Long>, srs: Map<Long, Long>, date: LocalDate, through: LocalDate, now: Instant,
    ): Map<Long, JsonObject> {
        val targets = kpi.keys.filter { it in srs && it in routes }
        if (targets.isEmpty()) return kpi
        val month = YearMonth.from(date)
        val first = month.atDay(1)
        val end = minOf(through, month.atEndOfMonth())
        val limit = limit(h, now)
        val cals = WorkingCalendarRepo.load(h, month, now, null)   // config = null: the global weekend from the database inside the snapshot (C3)
        val paths = WorkingCalendarRepo.zonePaths(h, targets.map { routes.getValue(it) })
        val users = targets.map { srs.getValue(it) }.distinct()
        val checkIns: Map<Long, Set<LocalDate>> = if (end.isBefore(first)) emptyMap() else h.createQuery(
            "SELECT user_id, business_date FROM app.attendance_event WHERE kind = 'check_in' AND voided_at IS NULL AND user_id = ANY(:u) AND business_date BETWEEN :a AND :b",
        ).bindArray("u", Long::class.javaObjectType, users).bind("a", first).bind("b", end)
            .map { rs, _ -> rs.getLong(1) to rs.getObject(2, LocalDate::class.java) }.list().groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        // The day the SR's assignment to the route began, when later than the 1st: a rep who joined the route on the 10th was not absent on the 1st to 9th.
        val since: Map<Pair<Long, Long>, LocalDate> = h.createQuery(
            "SELECT route_id, user_id, min(valid_from) FROM app.route_assignment WHERE route_id = ANY(:r) AND ended_at IS NULL AND (valid_to IS NULL OR valid_to > :a) GROUP BY route_id, user_id",
        ).bindArray("r", Long::class.javaObjectType, targets).bind("a", first)
            .map { rs, _ -> (rs.getLong(1) to rs.getLong(2)) to rs.getObject(3, LocalDate::class.java) }.list().toMap()
        return kpi.mapValues { (route, obj) ->
            if (route !in targets) return@mapValues obj
            val user = srs.getValue(route)
            val cal = cals.at(paths[routes.getValue(route)] ?: com.aktcl.aron.rules.NodePath.GLOBAL)
            val from = maxOf(first, since[route to user] ?: first)
            val absent = absentDays(cal, month, from, through, checkIns[user].orEmpty())
            JsonObject(obj + mapOf("absent_days" to kotlinx.serialization.json.JsonPrimitive(absent), "absent_limit_days" to kotlinx.serialization.json.JsonPrimitive(limit)))
        }
    }
}
