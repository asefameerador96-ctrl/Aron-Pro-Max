package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.BatchTarget
import com.aktcl.aron.backend.auth.FirstPasswordBatch
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import com.aktcl.aron.contract.Role
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Command line of the bulk first-password batch (docs/runbooks/cutover.md step "first passwords"):
 *
 *   ./gradlew :backend:app:firstPasswords --args="--env dev --db-host <host> --roles SR,AMO,TSO --pilot-only --dry-run"
 *   ./gradlew :backend:app:firstPasswords --args="--env dev --db-host <host> --roles SR,AMO,TSO --pilot-only --out <path outside the repository>"
 *   (--territories T1,T2 restricts to the accounts whose home zone is in those territory codes: one wave; --limit N caps one run)
 *
 * The environment is the process environment (ARON_ENV, ARON_DB_URL, ARON_DB_USER, ARON_DB_PASSWORD from the operator's own shell or
 * Key Vault session; never arguments). `--env` and `--db-host` are required and must match it ([BatchTarget]); nothing is assumed.
 * Output on standard output is counts only. The plaintext goes to the `--out` file and nowhere else.
 */
fun main(args: Array<String>) {
    val out = System.out
    try {
        val o = parse(args)
        val target = BatchTarget.resolve(o["env"], o["db-host"], o.containsKey("allow-prod"), System.getenv())
        val dryRun = o.containsKey("dry-run")
        val roles = (o["roles"] ?: "SR,AMO,TSO").split(',').map { w -> Role.entries.firstOrNull { it.wire == w.trim().uppercase() } ?: throw FirstPasswordBatch.BatchException("unknown role '${w.trim()}'") }.toSet()
        val limit = o["limit"]?.let { it.toIntOrNull() ?: throw FirstPasswordBatch.BatchException("--limit must be a number") }
        val territories = o["territories"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()?.takeIf { it.isNotEmpty() }
            ?: if (o.containsKey("territories")) throw FirstPasswordBatch.BatchException("--territories needs at least one territory code") else null
        val outFile = o["out"]?.let { Path.of(it) }
        if (!dryRun && outFile == null) throw FirstPasswordBatch.BatchException("--out <file> is required unless --dry-run")
        val ds = Database.pool(target.dbUrl, System.getenv("ARON_DB_USER"), System.getenv("ARON_DB_PASSWORD")?.takeIf { it.isNotBlank() }?.let(::Secret), 2, "aron-first-passwords")
        val report = ds.use {
            FirstPasswordBatch(Database(it)).run(roles, o.containsKey("pilot-only"), limit, dryRun, outFile, o["reason"] ?: "cutover first-password batch", territories)
        }
        out.println("environment: ${target.env}  database host: ${target.dbHost}  mode: ${if (dryRun) "DRY RUN (nothing changed, no file written)" else "issue"}")
        report.byRole.forEach { out.println("  ${it.role}: total ${it.total}, already have a password ${it.withPassword}, disabled ${it.disabled}, eligible ${it.eligible}") }
        out.println("eligible in total: ${report.eligible}; selected this run: ${report.selected}")
        if (!dryRun) {
            out.println("passwords issued: ${report.written}; left alone because they changed during the run: ${report.skippedChangedMeanwhile}")
            if (report.file != null) out.println("plaintext list written to the file you named (owner-only); keep it off the repository, chat and CI, and hand it over only as the runbook says")
        }
    } catch (e: FirstPasswordBatch.BatchException) {
        System.err.println("refused: ${e.message}")
        exitProcess(2)
    } catch (e: Throwable) {
        // Only the class: a driver message can carry bound arguments.
        System.err.println("failed: ${e.javaClass.simpleName}; nothing was committed")
        exitProcess(1)
    }
}

private fun parse(args: Array<String>): Map<String, String> {
    val flags = setOf("dry-run", "pilot-only", "allow-prod")
    val values = setOf("env", "db-host", "roles", "limit", "out", "reason", "territories")
    val m = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) throw FirstPasswordBatch.BatchException("unexpected argument '$a'")
        val k = a.removePrefix("--")
        when (k) {
            in flags -> m[k] = "true"
            in values -> { m[k] = args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } ?: throw FirstPasswordBatch.BatchException("--$k needs a value"); i++ }
            else -> throw FirstPasswordBatch.BatchException("unknown option --$k")
        }
        i++
    }
    return m
}
