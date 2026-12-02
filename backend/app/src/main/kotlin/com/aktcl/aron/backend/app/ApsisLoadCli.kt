package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.apsis.ApsisException
import com.aktcl.aron.backend.masterdata.apsis.ApsisLoader
import com.aktcl.aron.backend.masterdata.apsis.ApsisOptions
import com.aktcl.aron.backend.masterdata.apsis.ApsisTarget
import com.aktcl.aron.backend.masterdata.apsis.Phase
import com.aktcl.aron.backend.masterdata.apsis.VolumeUnit
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.system.exitProcess

/**
 * Command line of the Apsis dump loader (docs/runbooks/apsis-load.md). Run by the owner's operator in the final account, never by a lane or CI:
 *
 *   ./gradlew :backend:app:apsisLoad --args="--env prod --allow-prod --db-host <host> --dump-dir <dir> --dry-run"
 *   ./gradlew :backend:app:apsisLoad --args="--env prod --allow-prod --db-host <host> --dump-dir <dir> --volume-unit base|pack [--sbu N] [--overrides file]"
 *
 * The database comes from the process environment (ARON_ENV, ARON_DB_URL, ARON_DB_USER, ARON_DB_PASSWORD), never from arguments; `--env` and `--db-host`
 * must match it ([ApsisTarget]). Standard output is counts only. Errors name a table, a position or a count, never a value of the dump.
 */
fun main(args: Array<String>) {
    val out = System.out
    try {
        val a = parse(args)
        val target = ApsisTarget.resolve(a["env"], a["db-host"], a.containsKey("allow-prod"), a.containsKey("synthetic-rehearsal"), System.getenv())
        val dir = Path.of(a["dump-dir"] ?: throw ApsisException("--dump-dir <directory of the 26 .sql files> is required"))
        if (!Files.isDirectory(dir)) throw ApsisException("--dump-dir is not a directory")
        val inRepo = generateSequence(dir.toAbsolutePath().normalize().let { runCatching { it.toRealPath() }.getOrDefault(it) }) { it.parent }.any { Files.exists(it.resolve(".git")) }
        if (inRepo) throw ApsisException("the dump directory must be outside any git working tree (the repository is public)")
        val phases = a["phases"]?.split(',')?.map { p -> Phase.entries.firstOrNull { it.name.equals(p.trim(), true) } ?: throw ApsisException("unknown phase '${p.trim()}'") }?.toSet() ?: Phase.entries.toSet()
        val unit = a["volume-unit"]?.let { v -> VolumeUnit.entries.firstOrNull { it.name.equals(v, true) } ?: throw ApsisException("--volume-unit must be base or pack") }
        val defaults = ApsisOptions(dir)
        val opts = ApsisOptions(
            dumpDir = dir,
            dryRun = a.containsKey("dry-run"),
            volumeUnit = unit,
            minDate = a["min-date"]?.let(LocalDate::parse) ?: defaults.minDate,
            maxDate = a["max-date"]?.let(LocalDate::parse) ?: defaults.maxDate,
            sbuId = a["sbu"]?.let { it.toLongOrNull() ?: throw ApsisException("--sbu must be a number") },
            datetimeZone = a["datetime-zone"] ?: defaults.datetimeZone,
            overridesFile = a["overrides"]?.let { Path.of(it) },
            phases = phases,
            batchStatements = a["batch-statements"]?.let { it.toIntOrNull() ?: throw ApsisException("--batch-statements must be a number") } ?: defaults.batchStatements,
            batchRows = a["batch-rows"]?.let { it.toIntOrNull() ?: throw ApsisException("--batch-rows must be a number") } ?: defaults.batchRows,
            resetHistory = a.containsKey("reset-history"),
            reportFile = a["report-file"]?.let { Path.of(it) },
        )
        val ds = Database.pool(target.dbUrl, System.getenv("ARON_DB_USER"), System.getenv("ARON_DB_PASSWORD")?.takeIf { it.isNotBlank() }?.let(::Secret), 3, "aron-apsis-load", connectionTimeoutMs = 30_000)
        val report = ds.use { ApsisLoader(Database(it), target, opts).run() }
        out.print(report.render())
        if (!opts.dryRun && Phase.RECONCILE in phases && !report.reconciled) {
            System.err.println("the reconciliation shows a difference: see the counts above and apsis_hist.recon_day; do not start a wave on this load")
            exitProcess(3)
        }
    } catch (e: ApsisException) {
        System.err.println("refused: ${e.message}")
        exitProcess(2)
    } catch (e: IllegalArgumentException) {
        System.err.println("refused: an option is not valid (${e.javaClass.simpleName})")
        exitProcess(2)
    } catch (e: Throwable) {
        // Only the class: a driver message can carry bound arguments, and a parser message could carry a piece of the dump.
        System.err.println("failed: ${e.javaClass.simpleName}; the load can be resumed by running the same command again")
        exitProcess(1)
    }
}

private fun parse(args: Array<String>): Map<String, String> {
    val flags = setOf("dry-run", "allow-prod", "synthetic-rehearsal", "reset-history")
    val values = setOf("env", "db-host", "dump-dir", "volume-unit", "min-date", "max-date", "sbu", "datetime-zone", "overrides", "phases", "batch-statements", "batch-rows", "report-file")
    val m = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) throw ApsisException("unexpected argument '$a'")
        val k = a.removePrefix("--")
        when (k) {
            in flags -> m[k] = "true"
            in values -> { m[k] = args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } ?: throw ApsisException("--$k needs a value"); i++ }
            else -> throw ApsisException("unknown option --$k")
        }
        i++
    }
    return m
}
