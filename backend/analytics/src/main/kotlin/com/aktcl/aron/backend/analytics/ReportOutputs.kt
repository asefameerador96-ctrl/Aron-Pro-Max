package com.aktcl.aron.backend.analytics

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.dhatim.fastexcel.Workbook
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Base64

/** xlsx and print renderers of one report result. The rows are exactly the rows of the screen (same engine query, same masking). */
object ReportOutputs {
    /**
     * Formula-injection guard (docs/24 s12.3): a text cell that a spreadsheet would read as a formula (leading `=`, `+`, `-`,
     * `@`, tab or CR, also after blanks) is stored with a leading apostrophe-free quote character so it shows as text.
     */
    fun sanitize(s: String): String {
        if (s == "-") return s // a lone dash (the vendor's "no slab") is no formula
        val first = s.trimStart(' ').firstOrNull() ?: return s
        return if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r' || first == '\n') "'$s" else s
    }

    /** Row-at-a-time xlsx writer: the header and the Info sheet are written with the first row and on [close]; rows are never held. */
    /**
     * A fixed sheet layout a report asks for instead of the plain one (lane promo-engine-2: the vendor's Promotion Report). All positions are 0-based: the sheet is named
     * [sheet], [title] sits in B2 merged over B2:F3 (or over [titleSpan]; an empty title writes none), the header is on [headerRow] starting at [firstCol] and the rows
     * follow it. [fileName] is the download name. A header of more than one row ([headRows]) lists every heading as a [Span] in [heads] instead of the column labels.
     * [cells] are the fixed boxes beside the title. [body] draws the rows as the vendor's do (small, centred, boxed); a file of hundreds of thousands of rows leaves it off.
     * [fractionPct] writes a `pct` column as an Excel percentage.
     */
    class XlsxLayout(
        val sheet: String, val title: String, val headerRow: Int, val firstCol: Int, val fileName: String, val titleSpan: Span = Span(1, 1, 2, 5),
        val headRows: Int = 1, val heads: List<Span> = emptyList(), val cells: List<Triple<Int, Int, JsonPrimitive>> = emptyList(), val body: Boolean = false,
        val fractionPct: Boolean = false,
    )

    /** A block of cells of a sheet, 0-based and inclusive, merged when it is more than one cell. */
    class Span(val top: Int, val left: Int, val bottom: Int, val right: Int, val text: String = "")

    private const val HEAD_FILL = "DDDDDD"
    private const val FONT_SIZE = 8

    /** The heading look of the vendor's workbooks: bold, 8 pt, light grey, centred, wrapped, thin box (D-PORTAL-PARITY-20). */
    private fun headStyle(ws: org.dhatim.fastexcel.Worksheet, top: Int, left: Int, bottom: Int, right: Int) = ws.range(top, left, bottom, right).style()
        .bold().fontSize(FONT_SIZE).fillColor(HEAD_FILL).horizontalAlignment("center").verticalAlignment("center").wrapText(true).borderStyle("thin").set()

    private fun span(ws: org.dhatim.fastexcel.Worksheet, s: Span, text: String = s.text) {
        ws.value(s.top, s.left, sanitize(text))
        if (s.top != s.bottom || s.left != s.right) ws.range(s.top, s.left, s.bottom, s.right).merge()
        headStyle(ws, s.top, s.left, s.bottom, s.right)
    }

    private fun numberFormat(type: String, layout: XlsxLayout): String? = when (type) {
        "integer" -> "#,##0"
        "decimal", "mtk" -> "#,##0.00"
        "pct" -> if (layout.fractionPct) "#,##0.00%" else "#,##0.00"
        else -> null
    }

    /** One level of the subtotal rows: its word in the row text (`ZONE`), the column that identifies the unit and the column that names it. */
    class SubtotalLevel(val word: String, val idKey: String, val nameKey: String)

    /**
     * Subtotal rows of an xlsx export (D-REPORTS-PARITY-05, the vendor's STD Memo file): [levels] shallowest first (wing, division, territory, zone), [sumKeys] the summed
     * columns, [labelKey] the column that carries the row text. The rows must arrive ordered by the level columns.
     */
    class SubtotalSpec(val levels: List<SubtotalLevel>, val sumKeys: List<String>, val labelKey: String)

    /**
     * Running sums per level in constant memory. [before] returns the total rows that close the units the previous row belonged to and the next row leaves, deepest first
     * (`ZONE (NAME) TOTAL` directly after the zone's last row, then its territory's when that changes too, and so on); [end] closes every level and adds `GRAND TOTAL`.
     * A total row carries the text in [SubtotalSpec.labelKey], the sums, and nothing in the other cells.
     */
    class SubtotalRows(private val spec: SubtotalSpec) {
        private val sums = Array(spec.levels.size) { LongArray(spec.sumKeys.size) }
        private val grand = LongArray(spec.sumKeys.size)
        private var last: Map<String, JsonElement>? = null

        private fun text(row: Map<String, JsonElement>, key: String): String = (row[key] as? JsonPrimitive)?.takeIf { row[key] !is JsonNull }?.content.orEmpty()

        private fun total(label: String, values: LongArray): Map<String, JsonElement> = buildMap {
            put(spec.labelKey, JsonPrimitive(label))
            spec.sumKeys.forEachIndexed { i, k -> put(k, JsonPrimitive(values[i])) }
        }

        private fun closeFrom(level: Int, row: Map<String, JsonElement>): List<Map<String, JsonElement>> = (spec.levels.lastIndex downTo level).map { l ->
            val lv = spec.levels[l]
            total("${lv.word} (${text(row, lv.nameKey).uppercase()}) TOTAL", sums[l].copyOf()).also { sums[l].fill(0) }
        }

        fun before(row: Map<String, JsonElement>): List<Map<String, JsonElement>> {
            val prev = last
            val out = if (prev == null) emptyList() else {
                val changed = spec.levels.indexOfFirst { text(prev, it.idKey) != text(row, it.idKey) }
                if (changed < 0) emptyList() else closeFrom(changed, prev)
            }
            spec.sumKeys.forEachIndexed { i, k ->
                val v = (row[k] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
                for (s in sums) s[i] += v
                grand[i] += v
            }
            last = row
            return out
        }

        fun end(): List<Map<String, JsonElement>> = (last?.let { closeFrom(0, it) } ?: emptyList()) + total("GRAND TOTAL", grand.copyOf())
    }

    /** Rows between two flushes: fastexcel keeps every cell in memory until a flush, so the writer flushes as it goes and the heap holds at most this many rows. */
    private const val FLUSH_EVERY = 1000

    class XlsxWriter(
        out: OutputStream, private val def: ReportDefinition, private val columns: List<ReportColumn>, private val watermark: String, private val layout: XlsxLayout? = null,
        subtotals: SubtotalSpec? = null,
    ) : AutoCloseable {
        private val wb = Workbook(out, "Aron", "1.0")
        private val ws = wb.newWorksheet(layout?.sheet ?: "Report")
        private val r0 = (layout?.headerRow ?: 0) + (layout?.headRows ?: 1) - 1
        private val c0 = layout?.firstCol ?: 0
        private val totals = subtotals?.let { SubtotalRows(it) }
        private var n = 0
        private var line = 0

        init {
            if (layout != null && layout.title.isNotEmpty()) span(ws, layout.titleSpan, layout.title)
            layout?.cells?.forEach { (r, c, v) -> cell(ws, r, c, v, "integer"); headStyle(ws, r, c, r, c) }
            if (layout != null && layout.heads.isNotEmpty()) layout.heads.forEach { span(ws, it) }
            else if (columns.isNotEmpty()) {
                columns.forEachIndexed { c, col -> ws.value(r0, c0 + c, sanitize(col.label_en)) }
                headStyle(ws, r0, c0, r0, c0 + columns.lastIndex)
            }
        }

        private fun put(row: Map<String, JsonElement>) {
            line++
            columns.forEachIndexed { c, col ->
                cell(ws, r0 + line, c0 + c, row[col.key], col.type)
                if (layout?.body == true) {
                    val st = ws.style(r0 + line, c0 + c).fontSize(FONT_SIZE).horizontalAlignment("center").verticalAlignment("center").borderStyle("thin")
                    (numberFormat(col.type, layout)?.let { st.format(it) } ?: st).set()
                }
            }
            if (line % FLUSH_EVERY == 0) ws.flush()
        }

        fun row(row: Map<String, JsonElement>) {
            totals?.before(row)?.forEach { put(it) }
            n++
            put(row)
        }

        override fun close() {
            if (n > 0) totals?.end()?.forEach { put(it) }
            val info = wb.newWorksheet("Info")
            info.value(0, 0, sanitize(def.title_en)); info.value(1, 0, sanitize(watermark)); info.value(2, 0, "rows: $n")
            wb.close()
        }
    }

    /** Where one sheet of a workbook puts its table: the sheet [name], the 0-based [headerRow] and [firstCol], fixed text [cells] (row, column, text) and [footer] lines under the table. */
    class SheetLayout(val name: String, val headerRow: Int, val firstCol: Int, val cells: List<Triple<Int, Int, String>> = emptyList(), val footer: List<String> = emptyList(),
        /** Rows of text cells under the table, one empty row after it. */ val table: List<List<String>> = emptyList()) {
        fun plusCells(more: List<Triple<Int, Int, String>>) = SheetLayout(name, headerRow, firstCol, cells + more, footer, table)
    }

    /**
     * Several report sheets in one workbook (D-REPORTS-PARITY-06: the vendor's SR Efficiency and Online Offline files). Sheets are written one after the other, each
     * flushed every [FLUSH_EVERY] rows and finished before the next one starts, so the heap never holds a whole sheet; the `Info` sheet is last.
     */
    class WorkbookWriter(out: OutputStream, private val title: String, private val watermark: String) : AutoCloseable {
        private val wb = Workbook(out, "Aron", "1.0")
        private var total = 0

        fun sheet(layout: SheetLayout, columns: List<ReportColumn>, rows: ((Map<String, JsonElement>) -> Unit) -> Unit): Int {
            val ws = wb.newWorksheet(layout.name)
            for ((r, c, text) in layout.cells) ws.value(r, c, sanitize(text))
            columns.forEachIndexed { c, col -> ws.value(layout.headerRow, layout.firstCol + c, sanitize(col.label_en)) }
            if (columns.isNotEmpty()) headStyle(ws, layout.headerRow, layout.firstCol, layout.headerRow, layout.firstCol + columns.lastIndex)
            var n = 0
            rows { row ->
                n++
                columns.forEachIndexed { c, col -> cell(ws, layout.headerRow + n, layout.firstCol + c, row[col.key], col.type) }
                if (n % FLUSH_EVERY == 0) ws.flush()
            }
            layout.footer.forEachIndexed { i, text -> ws.value(layout.headerRow + n + 2 + i, layout.firstCol, sanitize(text)) }
            layout.table.forEachIndexed { i, row -> row.forEachIndexed { c, text -> ws.value(layout.headerRow + n + 2 + i, layout.firstCol + c, sanitize(text)) } }
            ws.finish()
            total += n
            return n
        }

        override fun close() {
            val info = wb.newWorksheet("Info")
            info.value(0, 0, sanitize(title)); info.value(1, 0, sanitize(watermark)); info.value(2, 0, "rows: $total")
            wb.close()
        }
    }

    fun xlsx(
        out: OutputStream, def: ReportDefinition, columns: List<ReportColumn>, rows: Iterator<Map<String, JsonElement>>, watermark: String, layout: XlsxLayout? = null,
        subtotals: SubtotalSpec? = null,
    ): Int {
        var n = 0
        XlsxWriter(out, def, columns, watermark, layout, subtotals).use { w -> while (rows.hasNext()) { w.row(rows.next()); n++ } }
        return n
    }

    private const val MAX_EXACT = 9_007_199_254_740_992L // 2^53

    internal fun cell(ws: org.dhatim.fastexcel.Worksheet, r: Int, c: Int, v: JsonElement?, type: String) {
        val p = v as? JsonPrimitive
        when {
            v == null || v is JsonNull || p == null -> Unit
            // Written into the sheet itself: a shared string stays in the heap until the workbook closes, and a national file has 739,000 outlets of distinct text.
            p.isString -> ws.inlineString(r, c, sanitize(p.content))
            p.content == "true" || p.content == "false" -> ws.value(r, c, p.content.toBoolean())
            // An xlsx number is a double: integers up to 2^53 stay numeric; a larger or non-integer value is written as text,
            // never through toDouble (QA-MNY-03: money is never a float).
            // Money is kept in thousandths of a taka and shown in taka, as on the screen: the decimal point is moved in the exact decimal text, never by a division of doubles.
            type == "mtk" -> taka(p.content).let { t -> if (t != null && p.content.toLong() in -MAX_EXACT..MAX_EXACT) ws.value(r, c, t) else ws.value(r, c, t?.toPlainString() ?: p.content) }
            type == "integer" -> p.content.toLongOrNull()?.takeIf { it in -MAX_EXACT..MAX_EXACT }?.let { ws.value(r, c, it) } ?: ws.value(r, c, p.content)
            else -> ws.value(r, c, p.content.toDouble())
        }
    }

    /** Milli-taka as taka, without trailing zeros; null when the text is not a whole number. */
    private fun taka(mtk: String): java.math.BigDecimal? = mtk.toLongOrNull()?.let { java.math.BigDecimal.valueOf(it, 3).stripTrailingZeros() }?.let { if (it.scale() < 0) it.setScale(0) else it }

    fun xlsxBytes(
        def: ReportDefinition, columns: List<ReportColumn>, rows: List<Map<String, JsonElement>>, watermark: String, layout: XlsxLayout? = null, subtotals: SubtotalSpec? = null,
    ): ByteArray = ByteArrayOutputStream().also { xlsx(it, def, columns, rows.iterator(), watermark, layout, subtotals) }.toByteArray()

    private fun esc(s: String) = buildString { for (ch in s) when (ch) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;"); else -> append(ch) } }

    private val log = LoggerFactory.getLogger("aron.analytics.report")

    /** Classpath location of the report header mark (generated by tools/brand/build_brand_assets.py, D-BRAND-01: never edit by hand). */
    internal const val MARK_RESOURCE = "brand/aron-mark-64.png"
    private const val MARK_MAX_BYTES = 32 * 1024   // the real file is 4.5 KB; anything bigger is not the mark and would bloat every report
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /**
     * The Aron mark as a `data:` URI for the print header. The web BFF serves the print view under `img-src data:`, so an embedded image is the
     * only kind that can load. Null when the resource is missing, unreadable, not a PNG or too big: a report never fails over its logo, it
     * prints without it (one warning in the log).
     */
    internal fun loadMarkDataUri(resource: String = MARK_RESOURCE, loader: ClassLoader? = ReportOutputs::class.java.classLoader): String? {
        val uri = try {
            loader?.getResourceAsStream(resource)?.use { it.readNBytes(MARK_MAX_BYTES + 1) }
                ?.takeIf { it.size in PNG_SIGNATURE.size..MARK_MAX_BYTES && it.copyOfRange(0, PNG_SIGNATURE.size).contentEquals(PNG_SIGNATURE) }
                ?.let { "data:image/png;base64," + Base64.getEncoder().encodeToString(it) }
        } catch (e: Exception) {
            log.warn("report header mark {} could not be read ({}); reports print without it", resource, e.javaClass.simpleName)
            return null
        }
        if (uri == null) log.warn("report header mark {} is missing or not a small PNG; reports print without it", resource)
        return uri
    }

    /** Read from the classpath once, on the first print render; never at render time after that. */
    internal val reportMark: String? by lazy { loadMarkDataUri() }

    /**
     * Server-rendered print view: A4-friendly table, Bangla title when present, watermark footer. Every value is HTML-escaped.
     * The title carries the Aron [mark] (a `data:` URI, decorative so alt is empty, a fixed 28 css px, on white paper) when there is one; without it the
     * title and the table are exactly as before. Only the print view carries it: the xlsx export stays unbranded.
     */
    fun printHtml(
        def: ReportDefinition, columns: List<ReportColumn>, rows: Iterator<Map<String, JsonElement>>, watermark: String, mark: String? = reportMark,
    ): Pair<String, Int> {
        var n = 0
        val sb = StringBuilder(8192)
        sb.append("<!doctype html><html lang=\"bn\"><head><meta charset=\"utf-8\"><title>").append(esc(def.title_en)).append("</title>")
            .append("<style>body{font-family:'Noto Sans Bengali','Noto Sans',sans-serif;font-size:11px}table{border-collapse:collapse;width:100%}")
            .append("th,td{border:1px solid #888;padding:2px 4px;text-align:left}td.n{text-align:right}th{background:#eee}@page{size:A4 landscape;margin:10mm}")
            .append("img.mark{width:28px;height:28px;vertical-align:middle;margin-right:8px}</style></head><body>")
            .append("<h2>")
        if (mark != null) sb.append("<img class=\"mark\" src=\"").append(esc(mark)).append("\" alt=\"\" width=\"28\" height=\"28\">")
        sb.append(esc(def.title_en)).append(def.title_bn?.let { " / " + esc(it) } ?: "").append("</h2><table><thead><tr>")
        for (c in columns) sb.append("<th>").append(esc(c.label_en)).append("</th>")
        sb.append("</tr></thead><tbody>")
        while (rows.hasNext()) {
            val row = rows.next(); n++
            sb.append("<tr>")
            for (c in columns) {
                val p = row[c.key] as? JsonPrimitive
                val numeric = p != null && !p.isString && p.content != "null" && p.content != "true" && p.content != "false"
                val text = if (p != null && numeric && c.type == "mtk") taka(p.content)?.toPlainString() ?: p.content else p?.content
                sb.append(if (numeric) "<td class=\"n\">" else "<td>").append(if (text == null || row[c.key] is JsonNull) "" else esc(text)).append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</tbody></table><p>").append(esc(watermark)).append(" &middot; rows: ").append(n).append("</p></body></html>")
        return sb.toString() to n
    }
}
