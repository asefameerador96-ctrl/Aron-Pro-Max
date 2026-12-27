package com.aktcl.aron.backend.masterdata

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.dhatim.fastexcel.VisibilityState
import org.dhatim.fastexcel.Workbook
import org.dhatim.fastexcel.Worksheet
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/**
 * The target grid as the workbook the TSO fills (lane portal-parity, docs/reports/14-territory-target.md): title in row 2, configuration name in row 5, criteria and
 * grouping in row 7, the territory's targets in row 9, mother headers in row 10, sub headers in row 11, routes from row 12 with a subtotal per zone and the
 * territory total. Column A is empty. Only "Edited By TSO" is typed. A hidden sheet names the territory, the month and the grid's hash; the portal reads it back.
 */
internal object TargetGridXlsx {
    const val SHEET = "Target Setting Sample"
    const val META_SHEET = "Grid"
    const val MOTHER_ROW = 9
    const val SUB_ROW = 10
    const val DATA_ROW = 11
    const val FIRST_COL = 1
    val FIXED = listOf("Wing", "Division", "Territory", "House", "Zone", "Route_Id", "Route", "Route_Frequency", "Service_Day")
    const val BLOCK = 11
    const val COL_PREFILLED = 5
    const val COL_EDITED = 6
    const val COL_MEMO = 10
    private val CATEGORY = mapOf("cigarette" to "Total Cigarette", "bidi" to "Total Bidi", "lighter" to "Total Lighter", "match" to "Total Match")
    private const val HEAD = "DDDDDD"
    private const val ZONE = "FFFF00"
    private const val TERRITORY = "FFC000"

    /** One mother column: a variant ([variant] is its index) or a total of the blocks in [parts]. */
    class Block(val title: String, val variant: Int?, val parts: List<Int>)

    /** The mother columns in the order of the grid's variants: a brand of several variants gets its total, every category its total. */
    fun blocks(variants: List<JsonObject>): List<Block> {
        val out = ArrayList<Block>()
        fun text(v: JsonObject, k: String) = v.getValue(k).jsonPrimitive.content
        val indexed = variants.withIndex().toList()
        for ((category, inCategory) in indexed.groupBy { text(it.value, "category") }) {
            val all = ArrayList<Int>()
            for ((_, inBrand) in inCategory.groupBy { text(it.value, "brand_id") }) {
                val mine = inBrand.map { v -> out += Block(text(v.value, "name"), v.index, emptyList()); out.lastIndex }
                if (mine.size > 1) out += Block("${text(inBrand.first().value, "brand")} Total", null, mine)
                all += mine
            }
            out += Block(CATEGORY[category] ?: "Total ${category.replaceFirstChar { it.uppercase() }}", null, all)
        }
        return out
    }

    fun subHeaders(months: List<YearMonth>, target: YearMonth): List<String> {
        fun name(m: YearMonth) = m.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        return months.map(::name) + listOf("Avg", "Cont", "Prefilled target for ${name(target)}", "Edited By TSO") + months.map { "${name(it)} Memo" } + "Memo Target for ${name(target)}"
    }

    /** 0 = A, 26 = AA. */
    fun letter(col: Int): String {
        var n = col
        val sb = StringBuilder()
        while (n >= 0) { sb.insert(0, 'A' + n % 26); n = n / 26 - 1 }
        return sb.toString()
    }

    fun fileName(territoryName: String, month: LocalDate): String =
        "Territory - $territoryName - Route Wise Target of - ${month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}-${month.year}".replace(Regex("[^A-Za-z0-9.-]+"), "_").take(110) + ".xlsx"

    /** [entered] = what the territory's current set holds per route id and variant id; the workbook opens with those figures typed in. */
    fun write(t: TerritoryTargets.Territory, month: LocalDate, g: TargetGrid.Snapshot, entered: Map<Pair<Long, Long>, Long>): ByteArray {
        val variants = g.variants
        val blocks = blocks(variants)
        val months = g.content.getValue("months").jsonArray.map { YearMonth.parse(it.jsonPrimitive.content) }
        val subs = subHeaders(months, YearMonth.from(month))
        val first = FIRST_COL + FIXED.size
        fun col(block: Int, at: Int) = first + block * BLOCK + at
        val zones = g.routes.groupBy { it.getValue("zone_id").jsonPrimitive.long }.values.toList()
        // Rows are 0-based here and 1-based in a formula.
        val totalRow = DATA_ROW + g.routes.size + zones.size
        val out = ByteArrayOutputStream()
        Workbook(out, "Aron", "1.0").use { wb ->
            val ws = wb.newWorksheet(SHEET)
            fun text(r: Int, c: Int, s: String) = ws.value(r, c, TerritoryTargetSheet.text(s))
            text(1, 4, "Target Setting Sample"); ws.range(1, 4, 1, 12).merge(); ws.style(1, 4).bold().fontSize(14).horizontalAlignment("center").set()
            text(4, 1, "Configuration Name :"); text(4, 3, TerritoryTargets.setName(t.name, month))
            text(6, 1, "Criteria : "); text(6, 3, "stt"); text(6, 7, "Grouping : "); text(6, 9, "VARIANT"); text(6, 11, "Target Modality :"); text(6, 13, "Custom Range")
            for (c in listOf(1, 3)) ws.style(4, c).bold().set()
            FIXED.forEachIndexed { i, hd -> text(MOTHER_ROW, FIRST_COL + i, hd); ws.range(MOTHER_ROW, FIRST_COL + i, SUB_ROW, FIRST_COL + i).merge() }
            blocks.forEachIndexed { b, bl ->
                text(MOTHER_ROW, col(b, 0), bl.title); ws.range(MOTHER_ROW, col(b, 0), MOTHER_ROW, col(b, BLOCK - 1)).merge()
                subs.forEachIndexed { i, s -> text(SUB_ROW, col(b, i), s) }
                bl.variant?.let { TargetGrid.territoryTarget(variants[it]) }?.let { ws.value(MOTHER_ROW - 1, col(b, COL_PREFILLED), it) }
            }
            val last = col(blocks.lastIndex, BLOCK - 1)
            ws.range(MOTHER_ROW, FIRST_COL, SUB_ROW, last).style().bold().fillColor(HEAD).horizontalAlignment("center").wrapText(true).borderStyle("thin").set()

            fun totals(r: Int, from: Int, to: Int, label: String, colour: String, sources: List<Int>?) {
                text(r, FIRST_COL + 4, label)
                blocks.indices.forEach { b ->
                    (0 until BLOCK).forEach { i ->
                        val c = letter(col(b, i))
                        val cells = sources?.joinToString(",") { "$c${it + 1}" } ?: "$c${from + 1}:$c${to + 1}"
                        ws.formula(r, col(b, i), "IF(COUNT($cells)=0,\"\",SUM($cells))")
                        if (i == 4) ws.style(r, col(b, i)).format("0.00%").set()
                    }
                }
                ws.range(r, FIRST_COL, r, last).style().bold().fillColor(colour).borderStyle("thin").set()
            }

            var r = DATA_ROW
            val zoneRows = ArrayList<Int>()
            for (zone in zones) {
                val from = r
                for (route in zone) {
                    fun s(k: String) = route.getValue(k).jsonPrimitive.content
                    val rowId = route.getValue("id").jsonPrimitive.long
                    listOf(t.wingName, t.divisionName, t.name, s("house"), s("zone"), s("code"), s("name"), s("frequency"), s("service_day")).forEachIndexed { i, v -> text(r, FIRST_COL + i, v) }
                    val cells = route.getValue("cells").jsonArray.map { it.jsonObject }
                    blocks.forEachIndexed { b, bl -> row(ws, r, b, bl, ::col, totalRow, bl.variant?.let { cells[it] }, bl.variant?.let { entered[rowId to variants[it].getValue("id").jsonPrimitive.long] }) }
                    r++
                }
                zoneRows += r
                totals(r, from, r - 1, "Zone:" + zone.first().getValue("zone").jsonPrimitive.content, ZONE, null)
                r++
            }
            if (zoneRows.isNotEmpty()) totals(r, 0, 0, t.name, TERRITORY, zoneRows)
            listOf(14.0, 14.0, 14.0, 22.0, 18.0, 14.0, 24.0, 10.0, 22.0).forEachIndexed { i, w -> ws.width(FIRST_COL + i, w) }
            blocks.indices.forEach { b -> (0 until BLOCK).forEach { ws.width(col(b, it), if (it == COL_PREFILLED || it == COL_MEMO) 14.0 else 11.0) } }
            ws.freezePane(FIRST_COL + 7, DATA_ROW)

            val meta = wb.newWorksheet(META_SHEET)
            listOf("grid_sha256" to g.sha256, "territory_id" to t.id.toString(), "month" to YearMonth.from(month).toString()).forEachIndexed { i, (k, v) -> meta.value(i, 0, k); meta.value(i, 1, v) }
            meta.setVisibilityState(VisibilityState.HIDDEN)
        }
        return out.toByteArray()
    }

    private fun row(ws: Worksheet, r: Int, b: Int, bl: Block, col: (Int, Int) -> Int, totalRow: Int, cell: JsonObject?, entered: Long?) {
        fun at(block: Int, i: Int) = "${letter(col(block, i))}${r + 1}"
        val avgTotal = "\$${letter(col(b, 3))}\$${totalRow + 1}"
        if (cell != null) {
            cell.getValue("sales").jsonArray.forEachIndexed { i, v -> ws.value(r, col(b, i), v.jsonPrimitive.long) }
            ws.formula(r, col(b, 3), "AVERAGE(${at(b, 0)}:${at(b, 2)})")
            // The figure of the engine, not a formula: it carries the rounding remainder, so the routes add up to the territory target.
            cell.getValue("prefilled").jsonPrimitive.longOrNull?.let { ws.value(r, col(b, COL_PREFILLED), it) }
            entered?.let { ws.value(r, col(b, COL_EDITED), it) }
            cell.getValue("memos").jsonArray.forEachIndexed { i, v -> ws.value(r, col(b, 7 + i), v.jsonPrimitive.long) }
            ws.value(r, col(b, COL_MEMO), cell.getValue("memo_target").jsonPrimitive.long)
        } else {
            for (i in 0 until BLOCK) if (i != 4) {
                val parts = bl.parts.joinToString(",") { at(it, i) }
                ws.formula(r, col(b, i), "IF(COUNT($parts)=0,\"\",SUM($parts))")
            }
        }
        ws.formula(r, col(b, 4), "IF(N($avgTotal)=0,0,${at(b, 3)}/$avgTotal)")
        ws.style(r, col(b, 3)).format("0.00").set()
        ws.style(r, col(b, 4)).format("0.00%").set()
    }
}
