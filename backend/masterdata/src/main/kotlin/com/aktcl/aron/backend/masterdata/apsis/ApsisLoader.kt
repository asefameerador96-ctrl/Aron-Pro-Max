package com.aktcl.aron.backend.masterdata.apsis

import com.aktcl.aron.backend.platform.Database
import org.jdbi.v3.core.Handle
import org.postgresql.PGConnection
import java.io.InputStreamReader
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.sql.Connection
import java.sql.SQLException
import java.time.LocalDate
import java.util.UUID

/**
 * The loader of the vendor (Apsis) mysqldump into our database (docs/runbooks/apsis-load.md). It is run by the owner's operator in the FINAL account,
 * never by a lane, CI or the test account ([ApsisTarget]); the dump never enters the repository, a log or a session.
 *
 * Phases (each one resumable and idempotent):
 *  1. STAGE      stream each loaded table file into `apsis_stage` (COPY, about 200,000 rows per transaction, checkpoint per batch), the definition checked against
 *                [ApsisProfile] first, password and every personal column dropped at the door;
 *  2. CROSSWALK  vendor integer id -> deterministic uuid + our row (zone, route, field force, outlet, SKU) in `apsis_map.id_map`;
 *  3. HISTORY    staged sales -> `apsis_hist.sales_line` in base units, integer milli-taka, vendor business dates; unusable rows -> `apsis_hist.quarantine`;
 *  4. ROLLUP     `apsis_hist.sales_day` per month;
 *  5. RECONCILE  counts and sums per date and per table, staging against loaded plus quarantined.
 * Imported history is marked `data_origin = 'apsis_import'`, sits outside `app` and `dw`, and no app query reads it, so it cannot be mistaken for an app memo
 * or counted twice with one. Opening dues and Astha points are not in the dump and are never created.
 */
class ApsisLoader(private val db: Database, private val target: ApsisTarget.Target, private val o: ApsisOptions) {
    private val report = ApsisReport(o.dryRun, target.env, target.dbHost)

    /** Test hook: called after every committed staging batch with the table and the number of the last statement in it (a test throws here to simulate a crash). */
    internal var afterStageFlushForTests: ((String, Int) -> Unit)? = null
    private val masterTables = listOf(ApsisProfile.masterDep, ApsisProfile.masterRoutes, ApsisProfile.masterSections, ApsisProfile.masterFieldForces, ApsisProfile.masterOutlets, ApsisProfile.masterSku)

    fun run(): ApsisReport {
        ApsisProfile.loaded.forEach { report.tables += ApsisReport.TableLine(it.name, true, "") }
        ApsisProfile.skipped.forEach { (n, why) -> report.tables += ApsisReport.TableLine(n, false, why) }
        val lock = db.write.connection
        try {
            lock.autoCommit = true
            val got = lock.createStatement().use { st -> st.executeQuery("SELECT pg_try_advisory_lock($LOCK_KEY)").use { it.next() && it.getBoolean(1) } }
            if (!got) throw ApsisException("another Apsis load is running against this database (advisory lock $LOCK_KEY is held)")
            if (!o.dryRun) ensureInfrastructure()
            if (Phase.STAGE in o.phases) stage()
            val needsDb = o.phases.any { it != Phase.STAGE }
            if (needsDb) {
                if (o.dryRun) previewWithoutWriting() else {
                    if (Phase.CROSSWALK in o.phases) { requireStaged(masterTables); crosswalk() }
                    if (Phase.HISTORY in o.phases) { requireStaged(masterTables + ApsisProfile.salesByOutlet); history() }
                    if (Phase.ROLLUP in o.phases) rollup()
                    if (Phase.RECONCILE in o.phases) { requireStaged(listOf(ApsisProfile.salesByOutlet, ApsisProfile.sectionSummary)); reconcile() }
                    collectStats()
                }
            }
            o.reportFile?.let { writeReportFile(it) }
            return report
        } finally {
            runCatching { lock.createStatement().use { it.execute("SELECT pg_advisory_unlock($LOCK_KEY)") } }
            runCatching { lock.close() }
        }
    }

    // ---------------------------------------------------------------- infrastructure

    private fun ensureInfrastructure() {
        db.jdbi.useTransaction<Exception> { h ->
            requireMigration(h)
            exec(h, "CREATE SCHEMA IF NOT EXISTS ${ApsisSql.STAGE}")
            ApsisSql.functions.forEach { exec(h, it) }
            exec(h, ApsisSql.progressTable)
        }
    }

    private fun requireMigration(h: Handle) {
        val present = h.createQuery("SELECT to_regclass('apsis_hist.sales_line') IS NOT NULL AND to_regclass('apsis_map.id_map') IS NOT NULL").mapTo(Boolean::class.java).one()
        if (!present) throw ApsisException("the archive tables are missing: apply migration V0245 (apsis_history_archive) first")
    }

    private fun exec(h: Handle, sql: String) { h.connection.createStatement().use { it.execute(sql) } }

    private class Progress(val fingerprint: String, val stmts: Int, val rowsParsed: Long, val lastId: Long, val finished: Boolean)

    private fun progress(step: String): Progress? = db.jdbi.withHandle<Progress?, Exception> { h ->
        h.createQuery("SELECT fingerprint, stmts, rows_parsed, last_id, finished FROM apsis_stage.progress WHERE step = :s").bind("s", step)
            .map { rs, _ -> Progress(rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getLong(4), rs.getBoolean(5)) }.findOne().orElse(null)
    }

    private fun requireStaged(tables: List<ApsisProfile.Table>) {
        val missing = tables.filter { progress("stage:${it.name}")?.finished != true }.map { it.name }
        if (missing.isNotEmpty()) throw ApsisException("these tables are not staged yet: ${missing.joinToString(", ")}; run the stage phase first")
    }

    /** Size and a SHA-256 of the first 64 KB: enough to refuse a resume against another file without reading 16 GB twice. */
    private fun fingerprint(file: Path): String {
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file, StandardOpenOption.READ).use { s -> val buf = ByteArray(65536); val n = s.readNBytes(buf, 0, buf.size); md.update(buf, 0, n) }
        return Files.size(file).toString() + ":" + md.digest().joinToString("") { "%02x".format(it) }
    }

    /** The same input always gives the same run id, so an identical re-run rewrites identical rows. */
    private fun runId(): UUID {
        val fps = db.jdbi.withHandle<List<String>, Exception> { h -> h.createQuery("SELECT step || '=' || fingerprint FROM apsis_stage.progress WHERE step LIKE 'stage:%' ORDER BY step").mapTo(String::class.java).list() }
        return uuidOf(fps.joinToString("|") + "|" + o.signature())
    }

    private fun uuidOf(s: String): UUID {
        val hex = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20, 32))
    }

    // ---------------------------------------------------------------- phase 1: stage

    private fun stage() {
        for (t in ApsisProfile.loaded) {
            val file = o.dumpDir.resolve("${t.name}.sql")
            if (!Files.isRegularFile(file)) throw ApsisException("the file ${t.name}.sql is missing from the dump directory")
            stageTable(t, file)
        }
    }

    private fun stageTable(t: ApsisProfile.Table, file: Path) {
        val line = report.tables.first { it.name == t.name }
        val fp = fingerprint(file)
        val step = "stage:${t.name}"
        val prior = if (o.dryRun) null else progress(step)
        if (prior != null && prior.fingerprint != fp) throw ApsisException("the file ${t.name}.sql is not the file staged earlier; drop schema apsis_stage to stage again")
        if (prior?.finished == true) {
            line.parsedRows = prior.rowsParsed
            line.stagedRows = countStaged(t)
            return
        }
        InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8).use { src ->
            MysqlDumpReader(src).use { reader ->
                val def = reader.readDefinition() ?: throw ApsisException("${t.name}.sql holds no CREATE TABLE statement")
                verifyDefinition(t, def)
                if (!o.dryRun) db.jdbi.useTransaction<Exception> { h ->
                    exec(h, ApsisSql.stagingTable(t))
                    h.createUpdate("INSERT INTO apsis_stage.progress (step, fingerprint) VALUES (:s, :f) ON CONFLICT (step) DO NOTHING").bind("s", step).bind("f", fp).execute()
                }
                val skip = prior?.stmts ?: 0
                line.resumedFrom = skip
                val buf = StringBuilder(1 shl 20)
                var rowsInBatch = 0L
                var stmtsInBatch = 0
                var lastStmt = skip
                var parsed = prior?.rowsParsed ?: 0L
                fun flush() {
                    if (!o.dryRun && (stmtsInBatch > 0)) {
                        val text = buf.toString()
                        val rows = rowsInBatch
                        val n = lastStmt
                        db.jdbi.useTransaction<Exception> { h ->
                            if (rows > 0) copyIn(h, t, text)
                            h.createUpdate("UPDATE apsis_stage.progress SET stmts = :n, rows_parsed = rows_parsed + :r, updated_at = now() WHERE step = :s")
                                .bind("n", n).bind("r", rows).bind("s", step).execute()
                        }
                    }
                    parsed += rowsInBatch
                    val committedAt = lastStmt
                    val hadWork = stmtsInBatch > 0
                    buf.setLength(0); rowsInBatch = 0; stmtsInBatch = 0
                    if (hadWork && !o.dryRun) afterStageFlushForTests?.invoke(t.name, committedAt)
                }
                reader.readInserts(
                    t.cols.size, t.keep, skip,
                    onRow = { r -> if (!o.dryRun) appendCopyRow(buf, t, r); rowsInBatch++ },
                    onStatement = { n, _ -> lastStmt = n; stmtsInBatch++; line.statementsRead = n; if (stmtsInBatch >= o.batchStatements) flush() },
                )
                flush()
                if (!o.dryRun) db.jdbi.useHandle<Exception> { h -> h.createUpdate("UPDATE apsis_stage.progress SET finished = true, updated_at = now() WHERE step = :s").bind("s", step).execute() }
                line.parsedRows = parsed
                line.stagedRows = if (o.dryRun) 0 else countStaged(t)
            }
        }
    }

    private fun verifyDefinition(t: ApsisProfile.Table, d: MysqlDumpReader.Definition) {
        if (d.table != t.name) throw ApsisException("${t.name}.sql defines another table than its name says")
        if (d.columns.size != t.cols.size) throw ApsisException("table ${t.name}: the file has ${d.columns.size} columns, the profile has ${t.cols.size}")
        t.cols.forEachIndexed { i, c ->
            val (n, ty) = d.columns[i]
            if (n != c.name || ty != c.type) throw ApsisException("table ${t.name}: column ${i + 1} differs from the profile (expected ${c.name} ${c.type}); nothing was loaded")
        }
    }

    private fun appendCopyRow(sb: StringBuilder, t: ApsisProfile.Table, row: Array<String?>) {
        for (k in t.staged.indices) {
            if (k > 0) sb.append('\t')
            val v = row[k]
            if (v == null) { sb.append("\\N"); continue }
            if (t.staged[k].stagedAs == ApsisProfile.Kind.INT) { sb.append(v); continue }
            for (ch in v) when (ch) {
                '\\' -> sb.append("\\\\")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                else -> sb.append(ch)
            }
        }
        sb.append('\n')
    }

    private fun copyIn(h: Handle, t: ApsisProfile.Table, text: String) {
        val cols = t.staged.joinToString(", ") { "\"${it.name}\"" }
        try {
            h.connection.unwrap(PGConnection::class.java).copyAPI.copyIn("COPY ${ApsisSql.STAGE}.\"${t.name}\" ($cols) FROM STDIN", StringReader(text))
        } catch (e: SQLException) {
            throw ApsisException("table ${t.name}: " + if (e.sqlState == "23505") "the dump holds a duplicate primary key" else "a value does not fit its staged column type (SQLSTATE ${e.sqlState})")
        }
    }

    private fun countStaged(t: ApsisProfile.Table): Long = db.jdbi.withHandle<Long, Exception> { h -> h.createQuery("SELECT count(*) FROM ${ApsisSql.STAGE}.\"${t.name}\"").mapTo(Long::class.java).one() }

    // ---------------------------------------------------------------- phase 2: crosswalk

    private fun crosswalk() {
        val run = runId()
        db.jdbi.useTransaction<Exception> { h -> crosswalkIn(h, run) }
    }

    private fun crosswalkIn(h: Handle, run: UUID) {
        o.overridesFile?.let { report.overridesLoaded = loadOverrides(h, it) }
        ApsisSql.crosswalk.forEach { h.createUpdate(ApsisSql.crosswalkInsert(it)).bind("run", run).execute() }
    }

    /** `vendor_table,vendor_id,our_code` per line (header allowed): the operator's answer where no automatic rule can know. Replaces the previous list. */
    private fun loadOverrides(h: Handle, file: Path): Int {
        val allowed = ApsisSql.crosswalk.map { it.vendorTable }.toSet()
        val rows = ArrayList<Triple<String, Long, String>>()
        Files.readAllLines(file, StandardCharsets.UTF_8).forEachIndexed { i, raw ->
            val l = raw.trim()
            if (l.isEmpty() || l.startsWith("#") || (i == 0 && l.lowercase().startsWith("vendor_table"))) return@forEachIndexed
            val p = l.split(',').map { it.trim() }
            if (p.size != 3) throw ApsisException("overrides file, line ${i + 1}: expected vendor_table,vendor_id,our_code")
            val id = p[1].toLongOrNull() ?: throw ApsisException("overrides file, line ${i + 1}: vendor_id is not a number")
            if (p[0] !in allowed) throw ApsisException("overrides file, line ${i + 1}: unknown vendor table")
            if (p[2].isEmpty() || p[2].length > 64) throw ApsisException("overrides file, line ${i + 1}: our_code is empty or longer than 64")
            rows += Triple(p[0], id, p[2])
        }
        h.createUpdate("DELETE FROM apsis_map.override").execute()
        val b = h.prepareBatch("INSERT INTO apsis_map.override (vendor_table, vendor_id, our_code) VALUES (:t, :i, :c) ON CONFLICT (vendor_table, vendor_id) DO UPDATE SET our_code = EXCLUDED.our_code")
        rows.forEach { (t, i, c) -> b.bind("t", t).bind("i", i).bind("c", c).add() }
        if (rows.isNotEmpty()) b.execute()
        return rows.size
    }

    // ---------------------------------------------------------------- phase 3: history

    private fun checkHistoryPreconditions(h: Handle) {
        if (o.volumeUnit == null) throw ApsisException("--volume-unit base|pack is required: the dump does not say what the vendor's volume counts, and the loader does not guess")
        report.distinctSbu = h.createQuery("SELECT count(DISTINCT sbu_id) FROM ${ApsisSql.STAGE}.trans_sales_by_outlet").mapTo(Long::class.java).one()
        if (report.distinctSbu > 1 && o.sbuId == null) throw ApsisException("the staged sales carry ${report.distinctSbu} business units: name the one to load with --sbu <id>")
    }

    private fun history() {
        val run = runId()
        val sig = o.signature()
        db.jdbi.useTransaction<Exception> { h ->
            checkHistoryPreconditions(h)
            if (o.resetHistory) {
                exec(h, "TRUNCATE apsis_hist.sales_line, apsis_hist.sales_day, apsis_hist.quarantine")
                h.createUpdate("DELETE FROM apsis_stage.progress WHERE step = 'history'").execute()
                h.createUpdate("DELETE FROM apsis_hist.recon_day").execute()
            }
        }
        val prior = progress("history")
        val priorFp = prior?.fingerprint
        val pinAt = priorFp?.indexOf(PIN)?.takeIf { it >= 0 }
        val priorSig = if (priorFp != null && pinAt != null) priorFp.substring(0, pinAt) else priorFp
        if (prior != null && priorSig != sig) throw ApsisException("the history was loaded with other options (unit, date window, business unit or zone); add --reset-history to load it again")
        if (priorFp != null && pinAt != null) o.pinMaxDate(LocalDate.parse(priorFp.substring(pinAt + PIN.length)))
        val stored = sig + PIN + o.maxDate
        var last = if (prior == null || prior.finished) 0L else prior.lastId
        db.jdbi.useHandle<Exception> { h ->
            h.createUpdate("INSERT INTO apsis_stage.progress (step, fingerprint) VALUES ('history', :f) ON CONFLICT (step) DO NOTHING").bind("f", stored).execute()
            if (prior?.finished == true) h.createUpdate("UPDATE apsis_stage.progress SET finished = false, last_id = 0 WHERE step = 'history'").execute()
        }
        while (true) {
            val hi = db.jdbi.withHandle<Long?, Exception> { h ->
                h.createQuery("SELECT max(id) FROM (SELECT id FROM ${ApsisSql.STAGE}.trans_sales_by_outlet WHERE id > :last ORDER BY id LIMIT :n) x").bind("last", last).bind("n", o.batchRows).mapTo(Long::class.javaObjectType).one()
            } ?: break
            val lo = last
            db.jdbi.useTransaction<Exception> { h ->
                classifyBatch(h, lo, hi)
                writeBatch(h, lo, run)
                h.createUpdate("UPDATE apsis_stage.progress SET last_id = :hi, updated_at = now() WHERE step = 'history'").bind("hi", hi).execute()
            }
            last = hi
        }
        db.jdbi.useHandle<Exception> { h -> h.createUpdate("UPDATE apsis_stage.progress SET finished = true, updated_at = now() WHERE step = 'history'").execute() }
    }

    private fun classifyBatch(h: Handle, lo: Long, hi: Long) {
        exec(h, ApsisSql.BATCH_TABLE)
        h.createUpdate(ApsisSql.classify)
            .bind("lo", lo).bind("hi", hi)
            .bind("minDate", java.sql.Date.valueOf(o.minDate)).bind("maxDate", java.sql.Date.valueOf(o.maxDate))
            .bind("sbu", o.sbuId).bind("pack", o.volumeUnit == VolumeUnit.PACK).bind("tz", o.datetimeZone)
            .execute()
    }

    private fun writeBatch(h: Handle, lo: Long, run: UUID) {
        val months = h.createQuery("SELECT DISTINCT date_trunc('month', d)::date FROM _b WHERE reason IS NULL").mapTo(LocalDate::class.java).list()
        for (m in months) {
            val name = "sales_line_y%04dm%02d".format(m.year, m.monthValue)
            exec(h, "CREATE TABLE IF NOT EXISTS apsis_hist.$name PARTITION OF apsis_hist.sales_line FOR VALUES FROM ('$m') TO ('${m.plusMonths(1)}')")
        }
        val hi = h.createQuery("SELECT max(id) FROM _b").mapTo(Long::class.javaObjectType).one() ?: lo
        h.createUpdate(ApsisSql.deleteQuarantine).bind("lo", lo).bind("hi", hi).execute()
        h.createUpdate(ApsisSql.deleteLoaded).execute()
        h.createUpdate(ApsisSql.insertLoaded).bind("run", run).execute()
        h.createUpdate(ApsisSql.insertQuarantine).bind("run", run).execute()
    }

    // ---------------------------------------------------------------- phase 4 and 5

    private fun rollup() {
        val run = runId()
        val months = db.jdbi.withHandle<List<String>, Exception> { h ->
            h.createQuery("SELECT pg_get_expr(c.relpartbound, c.oid) FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid WHERE i.inhparent = 'apsis_hist.sales_line'::regclass ORDER BY 1").mapTo(String::class.java).list()
        }
        val re = Regex("'(\\d{4}-\\d{2}-\\d{2})'")
        for (b in months) {
            val (from, to) = re.findAll(b).map { LocalDate.parse(it.groupValues[1]) }.toList().let { it[0] to it[1] }
            db.jdbi.useTransaction<Exception> { h ->
                h.createUpdate("DELETE FROM apsis_hist.sales_day WHERE business_date >= :f AND business_date < :t").bind("f", java.sql.Date.valueOf(from)).bind("t", java.sql.Date.valueOf(to)).execute()
                h.createUpdate(ApsisSql.rollupMonth).bind("run", run).bind("from", java.sql.Date.valueOf(from)).bind("to", java.sql.Date.valueOf(to)).execute()
            }
        }
    }

    private fun reconcile() {
        val run = runId()
        db.jdbi.useTransaction<Exception> { h ->
            h.createUpdate("DELETE FROM apsis_hist.recon_day WHERE load_run = :r").bind("r", run).execute()
            h.createUpdate(ApsisSql.reconDay).bind("run", run).execute()
            h.createUpdate("DELETE FROM apsis_hist.recon_table WHERE load_run = :r").bind("r", run).execute()
            for (t in ApsisProfile.loaded) {
                val staged = h.createQuery("SELECT count(*) FROM ${ApsisSql.STAGE}.\"${t.name}\"").mapTo(Long::class.java).one()
                val parsed = h.createQuery("SELECT rows_parsed FROM apsis_stage.progress WHERE step = :s").bind("s", "stage:${t.name}").mapTo(Long::class.java).one()
                h.createUpdate("INSERT INTO apsis_hist.recon_table (load_run, vendor_table, parsed_rows, staged_rows, ok) VALUES (:r, :t, :p, :s, :ok)")
                    .bind("r", run).bind("t", t.name).bind("p", parsed).bind("s", staged).bind("ok", parsed == staged).execute()
            }
        }
        db.jdbi.useHandle<Exception> { h ->
            report.reconDays = h.createQuery("SELECT count(*) FROM apsis_hist.recon_day WHERE load_run = :r").bind("r", run).mapTo(Long::class.java).one()
            report.reconDaysOk = h.createQuery("SELECT count(*) FROM apsis_hist.recon_day WHERE load_run = :r AND ok").bind("r", run).mapTo(Long::class.java).one()
            report.reconSummaryDiffers = h.createQuery(
                "SELECT count(*) FROM apsis_hist.recon_day WHERE load_run = :r AND summary_volume IS NOT NULL AND (summary_volume <> staged_volume OR summary_gross_mtk IS DISTINCT FROM staged_gross_mtk)",
            ).bind("r", run).mapTo(Long::class.java).one()
            report.reconTables = ApsisProfile.loaded.size
            report.reconTablesOk = h.createQuery("SELECT count(*) FROM apsis_hist.recon_table WHERE load_run = :r AND ok").bind("r", run).mapTo(Int::class.java).one()
        }
    }

    // ---------------------------------------------------------------- report

    private fun collectStats() {
        db.jdbi.useHandle<Exception> { h ->
            if (Phase.CROSSWALK in o.phases) report.crosswalk += crosswalkStats(h)
            if (Phase.HISTORY in o.phases || Phase.RECONCILE in o.phases) {
                report.stagedSales = h.createQuery("SELECT count(*) FROM ${ApsisSql.STAGE}.trans_sales_by_outlet").mapTo(Long::class.java).one()
                report.loadedSales = h.createQuery("SELECT count(*) FROM apsis_hist.sales_line").mapTo(Long::class.java).one()
                h.createQuery("SELECT reason, count(*) FROM apsis_hist.quarantine WHERE vendor_table = 'trans_sales_by_outlet' GROUP BY reason ORDER BY reason")
                    .map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().forEach { (r, n) -> report.quarantinedByReason[r] = n }
                h.createQuery(
                    "SELECT count(*) FILTER (WHERE unresolved & 1 = 1), count(*) FILTER (WHERE unresolved & 2 = 2), count(*) FILTER (WHERE unresolved & 4 = 4), " +
                        "count(*) FILTER (WHERE price_mismatch), count(*) FILTER (WHERE sold_date_differs), count(*) FILTER (WHERE qty_base < 0) FROM apsis_hist.sales_line",
                ).map { rs, _ ->
                    report.unresolvedOutlet = rs.getLong(1); report.unresolvedRoute = rs.getLong(2); report.unresolvedUser = rs.getLong(3)
                    report.priceMismatch = rs.getLong(4); report.soldDateDiffers = rs.getLong(5); report.negativeVolume = rs.getLong(6)
                }.one()
                if (report.distinctSbu == 0L) report.distinctSbu = h.createQuery("SELECT count(DISTINCT sbu_id) FROM ${ApsisSql.STAGE}.trans_sales_by_outlet").mapTo(Long::class.java).one()
            }
            if (Phase.ROLLUP in o.phases) report.rollupRows = h.createQuery("SELECT count(*) FROM apsis_hist.sales_day").mapTo(Long::class.java).one()
        }
    }

    private fun crosswalkStats(h: Handle): List<ApsisReport.CrosswalkLine> = ApsisSql.crosswalk.map { r ->
        val basis = LinkedHashMap<String, Long>()
        h.createQuery("SELECT match_basis, count(*) FROM apsis_map.id_map WHERE vendor_table = :t GROUP BY match_basis ORDER BY match_basis").bind("t", r.vendorTable)
            .map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().forEach { (b, n) -> basis[b] = n }
        val matched = basis.filterKeys { it != "unmatched" }.values.sum()
        val total = basis.values.sum()
        val distinctOurs = h.createQuery("SELECT count(DISTINCT our_id) FROM apsis_map.id_map WHERE vendor_table = :t").bind("t", r.vendorTable).mapTo(Long::class.java).one()
        ApsisReport.CrosswalkLine(r.vendorTable, total, matched, total - matched, basis, matched - distinctOurs)
    }

    private fun writeReportFile(file: Path) {
        if (o.dryRun) return
        val lines = db.jdbi.withHandle<List<String>, Exception> { h ->
            h.createQuery("SELECT vendor_date, staged_rows, staged_volume, staged_gross_mtk, loaded_rows, loaded_volume, loaded_gross_mtk, quarantined_rows, quarantined_volume, quarantined_gross_mtk, ok FROM apsis_hist.recon_day WHERE load_run = :r ORDER BY vendor_date")
                .bind("r", runId()).map { rs, _ -> (1..11).joinToString(",") { rs.getString(it) } }.list()
        }
        Files.write(file, listOf("vendor_date,staged_rows,staged_volume,staged_gross_mtk,loaded_rows,loaded_volume,loaded_gross_mtk,quarantined_rows,quarantined_volume,quarantined_gross_mtk,ok") + lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)
    }

    // ---------------------------------------------------------------- dry run

    /**
     * Crosswalk and history classification inside one transaction that is rolled back, so the operator sees what would load and what would be quarantined
     * without a row written. Needs the masters and the sales staged by an earlier real stage phase; says so otherwise.
     */
    private fun previewWithoutWriting() {
        val staged = runCatching { ApsisProfile.loaded.all { progress("stage:${it.name}")?.finished == true } }.getOrDefault(false)
        if (!staged) { report.notes += "dry run: nothing is staged in the database yet, so the crosswalk and the history rules were not previewed"; return }
        if (Phase.HISTORY !in o.phases && Phase.CROSSWALK !in o.phases) return
        val counts = LinkedHashMap<String, Long>()
        var total = 0L
        var loadable = 0L
        db.jdbi.open().use { h ->
            h.begin()
            try {
                requireMigration(h)
                if (o.volumeUnit == null && Phase.HISTORY in o.phases) throw ApsisException("--volume-unit base|pack is required: the dump does not say what the vendor's volume counts, and the loader does not guess")
                crosswalkIn(h, UUID(0, 0))
                report.crosswalk += crosswalkStats(h)
                if (Phase.HISTORY in o.phases) {
                    checkHistoryPreconditions(h)
                    var last = 0L
                    while (true) {
                        val hi = h.createQuery("SELECT max(id) FROM (SELECT id FROM ${ApsisSql.STAGE}.trans_sales_by_outlet WHERE id > :last ORDER BY id LIMIT :n) x").bind("last", last).bind("n", o.batchRows).mapTo(Long::class.javaObjectType).one() ?: break
                        classifyBatch(h, last, hi)
                        h.createQuery("SELECT COALESCE(reason, '(loadable)'), count(*) FROM _b GROUP BY 1").map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().forEach { (r, n) ->
                            total += n
                            if (r == "(loadable)") loadable += n else counts.merge(r, n, Long::plus)
                        }
                        exec(h, "DROP TABLE _b")
                        last = hi
                    }
                }
            } finally { h.rollback() }
        }
        report.stagedSales = total
        report.loadedSales = loadable
        counts.forEach { (r, n) -> report.quarantinedByReason[r] = n }
        report.notes += "dry run: the figures above are what a load would do; the database was not changed"
    }

    companion object {
        /** Separates the options signature from the pinned default max date inside the history checkpoint fingerprint. */
        private const val PIN = "|pin="
        const val LOCK_KEY = 7204190077L
    }
}
