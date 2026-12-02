package com.aktcl.aron.backend.masterdata.apsis

import java.io.BufferedReader
import java.io.Reader

/** A refusal of the loader. The message holds table names, positions and counts, never a value read from the dump. */
class ApsisException(message: String) : RuntimeException(message)

/**
 * Streaming reader of ONE `mysqldump` table file (extended INSERTs, no column list; `docs/reference/apsis-dump-structure-2026-12.md`).
 *
 * It keeps no more than one statement (about 1 MB) in memory, so a 16 GB file reads in constant memory. For every tuple it hands the caller ONLY the
 * columns the profile stages: the other values (passwords, names, phones ...) are consumed by the lexer and discarded, never materialised in a string.
 */
class MysqlDumpReader(source: Reader) : AutoCloseable {
    private val lines = BufferedReader(source, 1 shl 16)
    private var pendingLine: String? = null

    class Definition(val table: String, val columns: List<Pair<String, String>>)

    override fun close() = lines.close()

    private fun nextLine(): String? { val p = pendingLine; if (p != null) { pendingLine = null; return p }; return lines.readLine() }

    /** Reads up to and including the first `CREATE TABLE` and returns its columns in order (name, lower-case base type), or null at the end of the file. */
    fun readDefinition(): Definition? {
        while (true) {
            val line = nextLine() ?: return null
            if (!line.startsWith("CREATE TABLE `")) continue
            val table = line.substring("CREATE TABLE `".length).substringBefore('`')
            val cols = ArrayList<Pair<String, String>>()
            while (true) {
                val l = nextLine() ?: throw ApsisException("table $table: the CREATE TABLE statement ends before its closing line")
                if (l.startsWith(")")) break
                val t = l.trimStart()
                if (!t.startsWith("`")) continue                        // PRIMARY KEY, KEY, UNIQUE KEY, CONSTRAINT lines
                val name = t.substring(1).substringBefore('`')
                cols += name to baseType(t.substring(name.length + 2).trimStart())
            }
            return Definition(table, cols)
        }
    }

    /** `int`, `varchar(50)`, `decimal(10,2)`, `enum('a','b')`, `bigint unsigned`, `double(16,4)` -> `int`, `varchar`, `decimal`, `enum`, `bigint`, `double`. */
    private fun baseType(rest: String): String {
        var i = 0
        while (i < rest.length && (rest[i].isLetterOrDigit() || rest[i] == '_')) i++
        return rest.substring(0, i).lowercase()
    }

    /**
     * Calls [onStatement] after every INSERT statement of the file in file order with the number of the statement (1-based) and passes each tuple to
     * [onRow] as the KEPT columns only (the array is reused: copy what you need). The first [skipStatements] statements are read past without lexing
     * their tuples (a resumed run). [keep] has one flag per column of the definition; a tuple with another cell count is a refusal.
     */
    fun readInserts(columnCount: Int, keep: BooleanArray, skipStatements: Int, onRow: (Array<String?>) -> Unit, onStatement: (Int, Long) -> Unit) {
        require(keep.size == columnCount)
        val keptCount = keep.count { it }
        val row = arrayOfNulls<String>(keptCount)
        var n = 0
        while (true) {
            val first = nextLine() ?: return
            if (!first.startsWith("INSERT INTO `")) continue
            val stmt = assemble(first)
            n++
            if (n <= skipStatements) continue
            val rows = lexTuples(stmt, columnCount, keep, row, onRow)
            onStatement(n, rows)
        }
    }

    /** An INSERT is normally one physical line (mysqldump escapes line breaks); join following lines only while a string literal is still open. */
    private fun assemble(first: String): String {
        var open = scanOpen(first, false)
        if (!open) return first
        val sb = StringBuilder(first)
        while (open) {
            val l = nextLine() ?: throw ApsisException("an INSERT statement ends inside a string literal")
            sb.append('\n').append(l)
            open = scanOpen(l, true)
        }
        return sb.toString()
    }

    private fun scanOpen(s: String, startOpen: Boolean): Boolean {
        var open = startOpen
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (open) { if (c == '\\') i++ else if (c == '\'') open = false } else if (c == '\'') open = true
            i++
        }
        return open
    }

    private fun lexTuples(s: String, columns: Int, keep: BooleanArray, row: Array<String?>, onRow: (Array<String?>) -> Unit): Long {
        var i = s.indexOf(" VALUES ")
        if (i < 0) throw ApsisException("an INSERT statement has no VALUES list")
        i += " VALUES ".length
        var rows = 0L
        val n = s.length
        while (i < n) {
            while (i < n && (s[i] == ' ' || s[i] == ',' || s[i] == '\n')) i++
            if (i >= n || s[i] == ';') break
            if (s[i] != '(') throw ApsisException("a tuple does not start with '(' at row ${rows + 1} of a statement")
            i++
            var col = 0
            var k = 0
            while (true) {
                if (col >= columns) throw ApsisException("a tuple has more than $columns cells: the file does not match the profile")
                val kept = keep[col]
                i = if (kept) readValue(s, i, row, k) else skipValue(s, i)
                if (kept) k++
                col++
                while (i < n && s[i] == ' ') i++
                if (i >= n) throw ApsisException("a tuple is not closed")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ')') { i++; break }
                throw ApsisException("unexpected character after a value at cell $col")
            }
            if (col != columns) throw ApsisException("a tuple has $col cells, the profile says $columns")
            onRow(row)
            rows++
        }
        return rows
    }

    /** Parses one value into [out][k] (null for SQL NULL) and returns the index after it. */
    private fun readValue(s: String, start: Int, out: Array<String?>, k: Int): Int {
        var i = start
        if (s[i] == '_') {                                           // `_binary 'x'` / `_utf8mb4 'x'`: skip the introducer, the string follows
            while (i < s.length && s[i] != ' ') i++
            while (i < s.length && s[i] == ' ') i++
        }
        val c = s[i]
        if (c == '\'') {
            val sb = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) throw ApsisException("a string literal is not closed")
                val ch = s[i]
                if (ch == '\\') {
                    i++
                    if (i >= s.length) throw ApsisException("a string literal ends with a backslash")
                    when (val e = s[i]) {
                        '0' -> {}                                   // NUL cannot be stored in PostgreSQL text: dropped
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'Z' -> sb.append('\u001a')
                        else -> sb.append(e)                       // an escaped quote, backslash or any other character stands for itself
                    }
                    i++
                } else if (ch == '\'') {
                    if (i + 1 < s.length && s[i + 1] == '\'') { sb.append('\''); i += 2 } else { i++; break }
                } else { sb.append(ch); i++ }
            }
            out[k] = sb.toString()
            return i
        }
        val e = tokenEnd(s, i)
        val tok = s.substring(i, e)
        out[k] = if (tok == "NULL") null else tok
        return e
    }

    /** Skips one value without building its text. */
    private fun skipValue(s: String, start: Int): Int {
        var i = start
        if (s[i] == '\'') {
            i++
            while (true) {
                if (i >= s.length) throw ApsisException("a string literal is not closed")
                val ch = s[i]
                if (ch == '\\') i += 2
                else if (ch == '\'') { if (i + 1 < s.length && s[i + 1] == '\'') i += 2 else return i + 1 }
                else i++
            }
        }
        return tokenEnd(s, i)
    }

    /** A bare token (number, NULL, hex literal, `_binary` prefix handled by the caller's data: mysqldump writes them as plain tokens or strings). */
    private fun tokenEnd(s: String, start: Int): Int {
        var i = start
        // `_binary 'x'` / `_utf8mb4 'x'` introducers: treated as a prefix word, then the string follows.
        if (s[i] == '_') {
            while (i < s.length && s[i] != ' ') i++
            while (i < s.length && s[i] == ' ') i++
            if (i < s.length && s[i] == '\'') return skipValue(s, i)
            throw ApsisException("a character-set introducer is not followed by a string")
        }
        while (i < s.length && s[i] != ',' && s[i] != ')') i++
        if (i == start) throw ApsisException("an empty value")
        return i
    }
}
