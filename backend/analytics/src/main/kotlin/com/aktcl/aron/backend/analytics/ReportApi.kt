package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/** Asynchronous exports (xlsx above the sync limit, every pdf): implemented with F-SYS-064 once `app.report_export` exists (docs/requests/backend-reports-export-tables.md). */
fun interface ExportJobs {
    fun enqueue(key: String, format: String, ctx: ReportContext, rows: Int): ExportJob

    companion object {
        val UNAVAILABLE = ExportJobs { _, _, _, _ -> throw ApiProblem(ProblemCode.ERR_SERVICE_UNAVAILABLE, "asynchronous exports are not enabled yet", retryAfterS = 60, headers = mapOf("Retry-After" to "60")) }
    }
}

class ReportDeps(
    val db: Database, val engine: ReportEngine, val reach: ReachResolver, val guard: AuthGuardDeps,
    val clock: AronClock = AronClock.SYSTEM, val jobs: ExportJobs = ExportJobs.UNAVAILABLE, val exportService: ExportJobService? = null,
)

private val XLSX = ContentType.parse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
/** Who sees everyone's exports (log and jobs, whose download URL carries the rows): not SUPPORT, which runs no business report (AZ-2, AZ-6). */
private val ADMIN_VIEWERS = setOf(Role.ADMIN, Role.SUPERADMIN)

fun Route.reportRoutes(d: ReportDeps) {
    val log = org.slf4j.LoggerFactory.getLogger("aron.reports")
    authenticated(d.guard) {
        get("/reports") {
            val p = call.principal
            call.respond(ReportDefinitionList(d.engine.definitions().filter { d.engine.mayRun(p.role, it.report_key) }))
        }

        post("/reports/{report_key}/query") {
            val p = call.principal
            val key = call.parameters["report_key"].orEmpty()
            val handler = d.engine.handler(key)
            // Role first, then the body: a caller who may not run the report learns nothing about its filters.
            if (!d.engine.mayRun(p.role, key)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "this report is not available to your role")
            val q = call.receiveStrict(ReportQuery.serializer())
            val today = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()
            val reach = d.reach.reach(p.userId, p.role, p.scopeVersion, today)
            val format = q.output.format
            val result = d.db.readJdbi.withHandle<Any, Exception> { h ->
                val ctx = d.engine.context(h, key, q, reach, p, today)
                // Out of time is not "busy, try again": the same run would fail again. The answer says what helps, a smaller area or period or the download, which has no such limit.
                if (format == "json") return@withHandle try { d.engine.json(h, key, ctx) } catch (e: Exception) {
                    if (!timedOut(e)) throw e
                    log.warn("report {} stopped at the time limit, {} to {}, zones {}", key, ctx.from, ctx.to, ctx.zoneIds?.size ?: "all")
                    throw ApiProblem(ProblemCode.ERR_REPORT_TOO_LARGE, "the report took too long on the screen; narrow the area or the period, or download it")
                }
                if (handler is WorkbookHandler) return@withHandle workbookJob(d, h, handler, q, reach, p, today, ctx, call.requestId)
                // A download too big to be counted at once is made in the background, where the time and the row limit are checked again. A file with personal columns is always
                // counted here: its rows are taken from the reader's daily budget.
                fun background(): ExportJob {
                    val job = d.jobs.enqueue(key, format, ctx, 0)
                    d.db.jdbi.useHandle<Exception> { w -> d.engine.logExport(w, job.export_id, key, format, ctx, null, call.requestId) }
                    return job
                }
                val mayWait = format == "xlsx" && !d.engine.readsPii(key, ctx)
                val rows = if (mayWait) d.engine.quickCount(h, key, ctx) ?: return@withHandle background() else d.engine.count(h, key, ctx)
                val syncMax = d.engine.syncMaxRows(h, p.role)
                if (rows > d.engine.exportMaxRows(h, p.role)) throw ApiProblem(ProblemCode.ERR_REPORT_TOO_LARGE, "the report has $rows rows; narrow the filters")
                val exportId = UUID.randomUUID().toString()
                val def = handler.definition
                val cols = d.engine.visibleColumns(key, ctx)
                val watermark = "Exported by ${p.username} (${p.role.wire}) at ${d.clock.now().wire()} · export $exportId"
                when {
                    format == "pdf" || (format == "xlsx" && rows > syncMax) -> {
                        val job = d.jobs.enqueue(key, format, ctx, rows)
                        d.db.jdbi.useHandle<Exception> { w -> d.engine.logExport(w, job.export_id, key, format, ctx, rows, call.requestId) }
                        job
                    }
                    format == "xlsx" -> {
                        d.engine.beginExport(exportId, key, format, ctx, rows, "running")
                        val all = ArrayList<Map<String, JsonElement>>(rows)
                        try { d.engine.stream(h, key, ctx) { all += it } } catch (e: Exception) {
                            d.engine.failExport(exportId, "export failed (${e.javaClass.simpleName})")
                            if (mayWait && timedOut(e)) return@withHandle background()
                            throw e
                        }
                        d.engine.finishExport(exportId, all.size)
                        d.db.jdbi.useHandle<Exception> { w -> d.engine.logExport(w, exportId, key, format, ctx, all.size, call.requestId) }
                        val layout = d.engine.handler(key).xlsxLayout(h, ctx)
                        XlsxBody(ReportOutputs.xlsxBytes(def, cols, all, watermark, layout, d.engine.handler(key).xlsxSubtotals(ctx)), layout?.fileName ?: "$key-${ctx.from}_${ctx.to}.xlsx")
                    }
                    else -> {   // print: a screen-sized view; bigger sets are xlsx
                        if (rows > syncMax) throw ApiProblem(ProblemCode.ERR_REPORT_TOO_LARGE, "the print view is limited to $syncMax rows; narrow the filters or export xlsx")
                        d.engine.beginExport(exportId, key, format, ctx, rows, "running")
                        val all = ArrayList<Map<String, JsonElement>>(rows)
                        try { d.engine.stream(h, key, ctx) { all += it } } catch (e: Exception) { d.engine.failExport(exportId, "export failed (${e.javaClass.simpleName})"); throw e }
                        d.engine.finishExport(exportId, all.size)
                        d.db.jdbi.useHandle<Exception> { w -> d.engine.logExport(w, exportId, key, format, ctx, all.size, call.requestId) }
                        ReportOutputs.printHtml(def, cols, all.iterator(), watermark).first
                    }
                }
            }
            when (result) {
                is ReportResult -> call.respond(result)
                is ExportJob -> call.respond(HttpStatusCode.Accepted, result)
                is XlsxBody -> { call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${result.name}\""); call.respondBytes(result.bytes, XLSX) }
                else -> call.respondText(result as String, ContentType.Text.Html)
            }
        }

        get("/report-exports") {
            val p = call.principal
            val q = call.request.queryParameters
            fun lng(n: String) = q[n]?.let { it.toLongOrNull()?.takeIf { v -> v >= 1 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad $n", errors = listOf(FieldError("query.$n", "invalid_value"))) }
            val limit = q["limit"]?.let { it.toIntOrNull()?.takeIf { v -> v in 1..500 } ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad limit", errors = listOf(FieldError("query.limit", "out_of_range"))) } ?: 100
            // Everyone sees their own exports; the admin roles see everyone's and may narrow by user.
            val userFilter = if (p.role in ADMIN_VIEWERS) lng("user_id") else p.userId
            val cursor = q["cursor"]?.let { it.toLongOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad cursor", errors = listOf(FieldError("query.cursor", "invalid_value"))) }
            val key = q["report_key"]
            fun date(n: String) = q[n]?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "bad $n", errors = listOf(FieldError("query.$n", "invalid_value"))) }
            val from = date("from"); val to = date("to")
            val page = d.db.readJdbi.withHandle<ExportLogPage, Exception> { h ->
                val sql = StringBuilder("SELECT e.seq, e.export_id::text, e.report_key, e.user_id, u.username, e.format, e.filters::text, coalesce(e.row_count, 0), e.pii_included, e.created_at FROM (SELECT *, row_number() OVER (ORDER BY created_at, export_id) AS seq FROM app.report_export) e JOIN app.app_user u ON u.id = e.user_id WHERE true")
                if (userFilter != null) sql.append(" AND e.user_id = :uid")
                if (key != null) sql.append(" AND e.report_key = :key")
                if (from != null) sql.append(" AND (e.created_at AT TIME ZONE 'Asia/Dhaka')::date >= :from")
                if (to != null) sql.append(" AND (e.created_at AT TIME ZONE 'Asia/Dhaka')::date <= :to")
                if (cursor != null) sql.append(" AND e.seq < :cur")
                sql.append(" ORDER BY e.seq DESC LIMIT :lim")
                val st = h.createQuery(sql.toString()).bind("lim", limit + 1)
                userFilter?.let { st.bind("uid", it) }; key?.let { st.bind("key", it) }; from?.let { st.bind("from", it) }; to?.let { st.bind("to", it) }; cursor?.let { st.bind("cur", it) }
                val rows = st.map { rs, _ ->
                    rs.getLong(1) to ExportLogEntry(
                        rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6),
                        Json.parseToJsonElement(rs.getString(7)).jsonObject.toMap(), rs.getInt(8), rs.getBoolean(9), rs.getObject(10, java.time.OffsetDateTime::class.java).toInstant().wire(),
                    )
                }.list()
                ExportLogPage(rows.take(limit).map { it.second }, if (rows.size > limit) rows[limit - 1].first.toString() else null)
            }
            call.respond(page)
        }

        get("/report-exports/{export_id}") {
            val p = call.principal
            val job = d.exportService?.job(call.parameters["export_id"].orEmpty(), p, p.role in ADMIN_VIEWERS)
                ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no such export job")
            call.respond(job)
        }
    }
}

private class XlsxBody(val bytes: ByteArray, val name: String)

/**
 * A workbook report (several sheets in one file, D-REPORTS-PARITY-06) is always an export job: every sheet's row count is checked against the role's export limit,
 * then ONE job is queued under the workbook key and logged; the job re-derives scope and masking per sheet from the sheet's own report.
 */
private fun workbookJob(
    d: ReportDeps, h: org.jdbi.v3.core.Handle, wb: WorkbookHandler, q: ReportQuery, reach: com.aktcl.aron.backend.platform.Reach,
    p: com.aktcl.aron.backend.platform.AronPrincipal, today: java.time.LocalDate, ctx: ReportContext, requestId: String?,
): ExportJob {
    val key = wb.definition.report_key
    val max = d.engine.exportMaxRows(h, p.role)
    var rows = 0
    // Sheets that are parts of one report (the GIGO rule sheets) are counted once: they repeat rows of the full sheet.
    for ((reportKey, query) in wb.sheets.map { s -> s.reportKey to s.query(q).let { it.copy(output = it.output.copy(format = "json", sort = emptyList())) } }.distinct()) {
        val n = d.engine.count(h, reportKey, d.engine.context(h, reportKey, query, reach, p, today))
        if (n > max) throw ApiProblem(ProblemCode.ERR_REPORT_TOO_LARGE, "a sheet of the workbook has $n rows; narrow the filters")
        rows += n
    }
    val job = d.jobs.enqueue(key, "xlsx", ctx, rows)
    d.db.jdbi.useHandle<Exception> { w -> d.engine.logExport(w, job.export_id, key, "xlsx", ctx, rows, requestId) }
    return job
}
private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull.orEmpty()
