package com.aktcl.aron.backend.masterdata.roster

import com.aktcl.aron.backend.masterdata.AccountsException
import java.io.BufferedReader
import java.io.Reader

/**
 * Reader of the supervisor and portal roster (docs/reference/real-accounts.md s3): UTF-8 CSV, a header row is required, an unknown column is refused. The file
 * is personal data (names, phones): nothing of it reaches a message, a log line or the audit row; an error names a position and a code only.
 */
object RosterCsv {
    val COLUMNS = listOf("role", "username", "employee_code", "display_name", "scope_kind", "scope_codes", "brands", "status", "phone", "email", "locale")
    val REQUIRED = setOf("role", "username", "display_name", "scope_kind", "scope_codes", "status")
    const val MAX_ROWS = 20_000

    /** One data row: [no] is its 1-based position among the data rows (the header is not a data row). */
    class Row(val no: Int, private val cells: List<String>, private val index: Map<String, Int>, expectedCells: Int) {
        /** False for a record with more or fewer cells than the header. */
        val wellFormed: Boolean = cells.size == expectedCells
        operator fun get(column: String): String = index[column]?.let { cells.getOrNull(it) }?.trim().orEmpty()
        override fun toString(): String = "Row($no)"
    }

    fun parse(reader: Reader): List<Row> {
        val r = BufferedReader(reader, 1 shl 16)
        val header = readRecord(r)?.map { it.trim().removePrefix("\uFEFF").trim().lowercase() } ?: throw AccountsException("the roster file is empty")
        header.forEachIndexed { i, h -> if (h !in COLUMNS) throw AccountsException("the roster header has an unknown column at position ${i + 1}; the columns are ${COLUMNS.joinToString(", ")}") }
        if (header.toSet().size != header.size) throw AccountsException("the roster header names a column twice")
        (REQUIRED - header.toSet()).firstOrNull()?.let { throw AccountsException("the roster header lacks the column $it") }
        val index = header.mapIndexed { i, h -> h to i }.toMap()
        val rows = ArrayList<Row>()
        while (true) {
            val cells = readRecord(r) ?: break
            if (cells.all { it.isBlank() }) continue
            if (rows.size >= MAX_ROWS) throw AccountsException("the roster has more than $MAX_ROWS rows")
            rows += Row(rows.size + 1, cells, index, header.size)
        }
        return rows
    }

    /** One CSV record (quoted fields, doubled quotes, embedded commas and line breaks, CRLF); null at the end of the file. */
    private fun readRecord(r: BufferedReader): List<String>? {
        val out = ArrayList<String>(12)
        val cell = StringBuilder()
        var quoted = false
        var any = false
        while (true) {
            val c = r.read()
            if (c < 0) return if (any || out.isNotEmpty() || cell.isNotEmpty()) out.also { it.add(cell.toString()) } else null
            any = true
            val ch = c.toChar()
            when {
                quoted && ch == '"' -> {
                    r.mark(1)
                    val n = r.read()
                    if (n >= 0 && n.toChar() == '"') cell.append('"') else { quoted = false; if (n >= 0) r.reset() }
                }
                quoted -> cell.append(ch)
                ch == '"' && cell.isEmpty() -> quoted = true
                ch == ',' -> { out.add(cell.toString()); cell.setLength(0) }
                ch == '\r' -> Unit
                ch == '\n' -> { out.add(cell.toString()); return out }
                else -> cell.append(ch)
            }
        }
    }
}
