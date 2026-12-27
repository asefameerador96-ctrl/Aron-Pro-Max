package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * One-workbook exports (lane reports-parity-2, contract 1.66.0, D-REPORTS-PARITY-06): the current portal hands out SR Efficiency as ONE file of 13 sheets and Online
 * Offline Sales as ONE file of 4 sheets. A workbook is a report key of its own whose only format is xlsx and which always runs as an export job; every sheet is an
 * existing report, run with its own context, so scope, role and masking of personal columns are exactly those of that report. No figure is defined here.
 */
class WorkbookSheet(
    val reportKey: String, val layout: (ReportContext) -> ReportOutputs.SheetLayout, val query: (ReportQuery) -> ReportQuery = { it },
    /** Columns of the report the sheet leaves out (the vendor's Top SR sheet has no login column). */ val dropColumns: Set<String> = emptySet(),
    /** Rows of the report that belong on this sheet, as a condition on its columns; null = all of them. The database applies it, so a national rule sheet reads its few rows only. */ val only: String? = null,
    /** Text cells that need the database (the names of the chosen places), besides those of [layout]. */ val cells: ((Handle, ReportContext) -> List<Triple<Int, Int, String>>)? = null,
) {
    fun copyDropping(columns: Set<String>) = WorkbookSheet(reportKey, layout, query, dropColumns + columns, only, cells)
}

class WorkbookHandler(
    key: String, title: String, area: String, override val roles: Set<Role>, val sheets: List<WorkbookSheet>,
    /** Sheets that depend on the master data (one per brand), after the first of [sheets]; the size check of the request leaves them to the job. */ val afterFirst: ((Handle) -> List<WorkbookSheet>)? = null,
    /** The download name of the file for a period, as the current portal builds it. */ val fileName: (LocalDate, LocalDate) -> String,
) : ReportHandler {
    override val definition = definition(key, title, area, "workbook", emptyList(), listOf("period", "geo"), formats = listOf("xlsx"))
    override fun spec(ctx: ReportContext): SqlSpec = error("a workbook has no query of its own: each sheet runs its report")
}

internal object ReportWorkbooks {
    private val ROLES: Set<Role> = REPORT_ROLES - Role.BRAND

    private fun range(ctx: ReportContext) = "${ctx.from} to ${ctx.to}"

    /** SR Efficiency sheets: no empty column A, `Duration:` in A2 with the range in B2, the header on row 4 (Summary and the Top sheets) or row 3 (the row sheets). */
    private fun air(key: String, name: String, headerRow: Int, drop: Set<String> = emptySet(), footer: List<String> = emptyList()) = WorkbookSheet(
        key, { ctx -> ReportOutputs.SheetLayout(name, headerRow, 0, listOf(Triple(1, 0, "Duration:"), Triple(1, 1, range(ctx))), footer) }, dropColumns = drop,
    )

    /** Online Offline sheets: column A empty, the title in B2, the header on row 6. */
    private fun onOff(key: String, location: String, name: String, title: String) = WorkbookSheet(
        key, { ctx -> ReportOutputs.SheetLayout(name, 5, 1, listOf(Triple(1, 1, "$title(${range(ctx)})"))) }, { q -> q.copy(location = location) },
    )

    val srEfficiency = WorkbookHandler(
        "sr-efficiency-workbook", "SR Efficiency Report", "field_force", ROLES,
        listOf(
            air("sr-air-summary", "Summary", 3, footer = listOf("A: 1-20%", "B: 21-40%", "C: 40%+")),
            air("sr-air-top-division", "Top Division", 3), air("sr-air-top-territory", "Top Territory", 3), air("sr-air-top-zone", "Top Zone", 3),
            air("sr-air-top-sr", "Top SR", 3, drop = setOf("username")),
            air("sr-air-first-call", "First Call After 10am", 2), air("sr-air-memo-one-sku", "Memo With 1 SKU(Cigarette)", 2), air("sr-air-memo-two-sku", "Memo With 2 SKU(Cigarette)", 2),
            air("sr-air-memo-no-blm", "Memo With No BLM", 2), air("sr-air-memo-no-internet", "Memo With No Internet", 2), air("sr-air-short-calls", "Avg Call < 3 Min", 2),
            air("sr-air-outside-geo", "Outside Geo > 10 Calls", 2), air("sr-air-raw", "Raw Data", 2),
        ),
    ) { from, to -> "SR Efficiency Report from ($from-$to).xlsx" }

    val onlineOffline = WorkbookHandler(
        "online-offline-workbook", "Online Offline Sales Report", "ops", ROLES,
        listOf(
            onOff("online-offline-sales", "territory", "Territory Sales(Cigarette)", "Territory Wise Online Offline Sales(Cigarette)"),
            onOff("online-offline-sales", "route", "Route Sales(Cigarette)", "Route Wise Online Offline Sales(Cigarette)"),
            onOff("online-offline-calls", "territory", "Territory Wise Call", "Territory Wise Online Offline Call"),
            onOff("online-offline-calls", "route", "Route Wise Call", "Route Wise Online Offline Call"),
        ),
    ) { from, to -> "Online Offline Sales Report ($from to $to).xlsx" }

    val all: List<ReportHandler> = listOf(srEfficiency, onlineOffline, Gigo.workbook, SrDaily.workbook)

    /**
     * Writes every sheet of [wb] into [out], one after the other, each from its own report context (the user's reach of today, the sheet report's roles and masking).
     * A sheet above [maxRows] refuses the whole file. [beat] is called per row (the job's lease renewal). Returns the rows written over all sheets.
     */
    fun produce(
        h: Handle, engine: ReportEngine, wb: WorkbookHandler, query: ReportQuery, reach: Reach, p: AronPrincipal, today: LocalDate, maxRows: Int,
        out: ReportOutputs.WorkbookWriter, beat: () -> Unit,
    ): Int {
        var total = 0
        for (s in wb.sheets.take(1) + wb.afterFirst?.invoke(h).orEmpty() + wb.sheets.drop(1)) {
            val q = s.query(query).let { it.copy(output = it.output.copy(format = "json", sort = emptyList())) }
            val ctx = engine.context(h, s.reportKey, q, reach, p, today)
            val n = engine.count(h, s.reportKey, ctx, s.only)
            if (n > maxRows) throw ExportRefused("a sheet of the workbook has $n rows; narrow the filters")
            val cols = engine.visibleColumns(s.reportKey, ctx).filter { it.key !in s.dropColumns }
            val layout = s.layout(ctx).let { l -> s.cells?.let { l.plusCells(it(h, ctx)) } ?: l }
            total += out.sheet(layout, cols) { sink -> engine.stream(h, s.reportKey, ctx, s.only) { sink(it); beat() } }
        }
        return total
    }
}
