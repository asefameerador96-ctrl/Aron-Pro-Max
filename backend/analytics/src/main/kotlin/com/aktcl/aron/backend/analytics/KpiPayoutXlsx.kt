package com.aktcl.aron.backend.analytics

import org.dhatim.fastexcel.Workbook
import org.dhatim.fastexcel.Worksheet
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.math.BigDecimal

/**
 * The KPI Report workbook in the layout the current portal exports (lane kpi-payout, D-KPI-PAY-09; owner ruling 2026-12-04 section 4): sheet
 * `KPI Report`, the title in B2, a three-level header on rows 4 to 6 and one row per SR from row 7.
 * - B to I: Wing, Division, Territory_Code, Territory, Zone_Code, Zone, Username, Fullname.
 * - Cigarette Sales, Cigarette Memo and BLM: per component Target, Sales (Memo in the memo section), Monthly_Projection, Achievement, Kpi_Amount,
 *   Earned_Kpi, then the section's Total KPI Amount and Total Earned KPI.
 * - CPR: Target, Achievement, Kpi_Amount, Earned_Kpi. Then the row's Total KPI Amount and Total Earned KPI.
 * The layout is data driven: the columns follow the plan's components in print order (the standard 20 components give the vendor's letters, J to EE);
 * a section with no component is left out. The totals are spreadsheet formulas over the cells of the row (`SUM(N7,T7,...)`), built from cell
 * addresses and never from data; every text cell goes through [ReportOutputs.sanitize]. Numbers are written as exact decimals (milli-taka with three
 * places, percentages with two), never through floating point. Borders and cached formula values are not written (the writer has neither).
 */
internal object KpiPayoutXlsx {
    const val SHEET = "KPI Report"
    private const val TOP = 3
    private const val SUB = 4
    private const val HEAD = 5
    private const val FIRST_ROW = 6
    private const val FIRST_COL = 1
    val IDENTITY = listOf("Wing", "Division", "Territory_Code", "Territory", "Zone_Code", "Zone", "Username", "Fullname")
    private val RATE_HEAD = listOf("Target", "Achievement", "Kpi_Amount", "Earned_Kpi")
    private const val NUMBER_FORMAT = "#,##0.000"
    private const val FLUSH_EVERY = 500

    /** One component's block: its first column (0-based) and whether it is the 4-column rate block (CPR) or the 6-column projected one. */
    class Block(val component: KpiPlanComponent, val col: Int, val rate: Boolean) {
        val width: Int get() = if (rate) 4 else 6
        val amountCol: Int get() = col + width - 2
        val earnedCol: Int get() = col + width - 1
    }

    /** A section: its first column, its blocks, and the first of its two total columns (null for the CPR, which has none). */
    class Section(val key: String, val col: Int, val blocks: List<Block>, val totalCol: Int?) {
        val lastCol: Int get() = if (totalCol != null) totalCol + 1 else blocks.last().earnedCol
    }

    class Layout(val sections: List<Section>, val grandAmountCol: Int) {
        val grandEarnedCol: Int get() = grandAmountCol + 1
        val blocks: List<Block> get() = sections.flatMap { it.blocks }
    }

    /** The spreadsheet letters of a 0-based column: 0 = A, 9 = J, 134 = EE. */
    fun letters(col: Int): String {
        val sb = StringBuilder()
        var n = col
        while (n >= 0) {
            sb.insert(0, 'A' + n % 26)
            n = n / 26 - 1
        }
        return sb.toString()
    }

    fun layout(components: List<KpiPlanComponent>): Layout {
        var col = FIRST_COL + IDENTITY.size
        val sections = ArrayList<Section>()
        for (key in KpiPlans.SECTIONS) {
            val cs = components.filter { it.section == key }
            if (cs.isEmpty()) continue
            val first = col
            val rate = key == "cpr"
            val blocks = ArrayList<Block>()
            for (c in cs) {
                val b = Block(c, col, rate)
                blocks += b
                col += b.width
            }
            var total: Int? = null
            if (!rate) {
                total = col
                col += 2
            }
            sections += Section(key, first, blocks, total)
        }
        return Layout(sections, col)
    }

    /** `SUM(N7,T7,...)` over the given columns of the 0-based [row]. */
    fun sum(cols: List<Int>, row: Int): String = "SUM(" + cols.joinToString(",") { letters(it) + (row + 1) } + ")"

    private fun actualHead(section: String): String = if (section == "cig_memo") "Memo" else "Sales"

    private fun header(ws: Worksheet, l: Layout) {
        ws.value(1, FIRST_COL, "KPI Report")
        ws.range(1, FIRST_COL, 2, FIRST_COL + IDENTITY.size - 1).merge()
        IDENTITY.forEachIndexed { i, t -> ws.value(HEAD, FIRST_COL + i, t) }
        for (s in l.sections) {
            ws.value(TOP, s.col, KpiPlans.SECTION_LABEL.getValue(s.key))
            val total = s.totalCol
            if (total == null) {
                ws.range(TOP, s.col, SUB, s.lastCol).merge()
                s.blocks.forEach { b -> RATE_HEAD.forEachIndexed { i, t -> ws.value(HEAD, b.col + i, t) } }
            } else {
                ws.range(TOP, s.col, TOP, s.lastCol).merge()
                for (b in s.blocks) {
                    ws.value(SUB, b.col, ReportOutputs.sanitize(b.component.labelEn))
                    ws.range(SUB, b.col, SUB, b.earnedCol).merge()
                    listOf("Target", actualHead(s.key), "Monthly_Projection", "Achievement", "Kpi_Amount", "Earned_Kpi").forEachIndexed { i, t -> ws.value(HEAD, b.col + i, t) }
                }
                ws.value(SUB, total, "Total")
                ws.range(SUB, total, SUB, total + 1).merge()
                ws.value(HEAD, total, "Total KPI Amount")
                ws.value(HEAD, total + 1, "Total Earned KPI")
            }
        }
        ws.value(TOP, l.grandAmountCol, "Total KPI Amount")
        ws.range(TOP, l.grandAmountCol, HEAD, l.grandAmountCol).merge()
        ws.value(TOP, l.grandEarnedCol, "Total Earned KPI")
        ws.range(TOP, l.grandEarnedCol, HEAD, l.grandEarnedCol).merge()
        // Fills as the vendor's sheet: the section row blue-grey, the brand and column rows grey, the Total cells olive.
        ws.range(1, FIRST_COL, 2, FIRST_COL + IDENTITY.size - 1).style().bold().fontSize(10).set()
        ws.range(TOP, FIRST_COL, HEAD, l.grandEarnedCol).style().bold().fontSize(10).horizontalAlignment("center").verticalAlignment("center").fillColor("D9D9D9").set()
        for (s in l.sections) {
            val total = s.totalCol ?: continue
            ws.range(TOP, s.col, TOP, s.lastCol).style().fillColor("8EA9DB").set()
            ws.range(SUB, total, HEAD, total + 1).style().fillColor("948A54").set()
        }
    }

    private fun exact(v: Long, scale: Int): BigDecimal = BigDecimal.valueOf(v, scale)

    private fun writeRow(ws: Worksheet, l: Layout, r: Int, row: KpiPayoutRow) {
        listOf(row.wing, row.division, row.territoryCode, row.territory, row.zoneCode, row.zone, row.username, row.fullname)
            .forEachIndexed { i, t -> ws.value(r, FIRST_COL + i, ReportOutputs.sanitize(t)) }
        val cells = row.cells.associateBy { it.component.key }
        for (b in l.blocks) {
            val c = cells.getValue(b.component.key)
            if (b.rate) {
                ws.value(r, b.col, exact(c.target, 2))
                ws.value(r, b.col + 1, exact(c.result.printedBp, 2))
            } else {
                ws.value(r, b.col, c.target)
                ws.value(r, b.col + 1, c.actual)
                ws.value(r, b.col + 2, exact(c.result.projectionMilli ?: 0L, 3))
                ws.value(r, b.col + 3, exact(c.result.printedBp, 2))
            }
            ws.value(r, b.amountCol, exact(c.amountMtk, 3))
            ws.value(r, b.earnedCol, exact(c.result.earnedMtk, 3))
        }
        for (s in l.sections) {
            val total = s.totalCol ?: continue
            ws.formula(r, total, sum(s.blocks.map { it.amountCol }, r))
            ws.formula(r, total + 1, sum(s.blocks.map { it.earnedCol }, r))
        }
        ws.formula(r, l.grandAmountCol, sum(l.blocks.map { it.amountCol }, r))
        ws.formula(r, l.grandEarnedCol, sum(l.blocks.map { it.earnedCol }, r))
        ws.range(r, FIRST_COL + IDENTITY.size, r, l.grandEarnedCol).style().format(NUMBER_FORMAT).fontSize(10).set()
    }

    fun write(out: OutputStream, s: KpiPayoutSheet): Int {
        val wb = Workbook(out, "Aron", "1.0")
        val ws = wb.newWorksheet(SHEET)
        val l = layout(s.components)
        header(ws, l)
        s.rows.forEachIndexed { i, sr ->
            writeRow(ws, l, FIRST_ROW + i, sr)
            if ((i + 1) % FLUSH_EVERY == 0) ws.flush()
        }
        val info = wb.newWorksheet("Info")
        info.value(0, 0, ReportOutputs.sanitize(s.plan.name))
        info.value(1, 0, if (s.isFinal) "Final: the month is over, Monthly_Projection is the actual" else "Projection through ${s.throughDate ?: "-"} (${s.days.elapsed}/${s.days.period} days)")
        info.value(2, 0, "rows: ${s.rows.size}")
        wb.close()
        return s.rows.size
    }

    fun bytes(s: KpiPayoutSheet): ByteArray = ByteArrayOutputStream().also { write(it, s) }.toByteArray()
}
