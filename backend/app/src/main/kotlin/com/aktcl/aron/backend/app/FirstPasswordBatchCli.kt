package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.FirstPasswordBatch
import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.AccountsTarget
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import com.aktcl.aron.contract.Role
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Command line of the bulk first-password batch (docs/runbooks/cutover.md step "first passwords"):
 *
 *   ./gradlew :backend:app:firstPasswords --args="--env dev --synthetic-rehearsal --db-host <host> --roles SR,AMO,TSO --pilot-only --dry-run"
 *   ./gradlew :backend:app:firstPasswords --args="--env dev --synthetic-rehearsal --db-host <host> --roles SR,AMO,TSO --pilot-only --out <path outside the repository>"
 *   (--territories T1,T2 restricts to the accounts whose home zone is in those territory codes: one wave; --limit N caps one run)
 *
 * The directory interface (D-REAL-ACCOUNTS-08, docs/reference/real-accounts.md), for every role except SUPERADMIN and TOP:
 *
 *   ... --roles SR,AMO,TSO,DMO,WM --split role --dry-run                                  (prints the counts and a confirm token)
 *   ... --roles SR,AMO,TSO,DMO,WM --split role --out-dir <new empty directory outside the repository> --confirm <token>
 *   (--split none|role|territory, default role: all.csv, <ROLE>.csv, or <ROLE>/<territory>.csv with <ROLE>/_unplaced.csv; --ttl-days N, default 30:
 *    the first password stops working after that; --reissue-expired issues new ones ONLY to accounts whose first password expired unused)
 *
 * The environment is the process environment (ARON_ENV, ARON_DB_URL, ARON_DB_USER, ARON_DB_PASSWORD from the operator's own shell or
 * Key Vault session; never arguments). `--env` and `--db-host` are required and must match it; nothing is assumed.
 * The target guard is [AccountsTarget], the same as the other account tools (D-REAL-ACCOUNTS-22): `prod` needs `--allow-prod`, `dev` (the test account,
 * invented users only) needs `--synthetic-rehearsal`, and the tool never runs inside CI.
 * Output on standard output is counts only. The plaintext goes to the `--out` file and nowhere else.
 */
fun main(args: Array<String>) {
    val out = System.out
    try {
        val o = parse(args)
        val target = AccountsTarget.resolve(o["env"], o["db-host"], o.containsKey("allow-prod"), o.containsKey("synthetic-rehearsal"), System.getenv())
        val dryRun = o.containsKey("dry-run")
        val roles = (o["roles"] ?: "SR,AMO,TSO").split(',').map { w -> Role.entries.firstOrNull { it.wire == w.trim().uppercase() } ?: throw FirstPasswordBatch.BatchException("unknown role '${w.trim()}'") }.toSet()
        val limit = o["limit"]?.let { it.toIntOrNull() ?: throw FirstPasswordBatch.BatchException("--limit must be a number") }
        val territories = o["territories"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()?.takeIf { it.isNotEmpty() }
            ?: if (o.containsKey("territories")) throw FirstPasswordBatch.BatchException("--territories needs at least one territory code") else null
        val outFile = o["out"]?.let { Path.of(it) }
        val outDir = o["out-dir"]?.let { Path.of(it) }
        if (outFile != null && outDir != null) throw FirstPasswordBatch.BatchException("give --out or --out-dir, not both")
        // The directory interface is used whenever one of its options is given; a plain dry run keeps the single-file behaviour.
        val directory = outDir != null || listOf("split", "ttl-days", "confirm", "reissue-expired").any { o.containsKey(it) }
        if (directory && outFile != null) throw FirstPasswordBatch.BatchException("--split, --ttl-days, --confirm and --reissue-expired go with --out-dir, not with --out")
        if (!dryRun && outFile == null && outDir == null) throw FirstPasswordBatch.BatchException("--out <file> or --out-dir <directory> is required unless --dry-run")
        val reason = o["reason"] ?: "cutover first-password batch"
        val ds = Database.pool(target.dbUrl, System.getenv("ARON_DB_USER"), System.getenv("ARON_DB_PASSWORD")?.takeIf { it.isNotBlank() }?.let(::Secret), 2, "aron-first-passwords")
        val report = ds.use {
            if (directory) {
                FirstPasswordBatch(Database(it)).issue(
                    FirstPasswordBatch.Request(
                        roles = roles, dryRun = dryRun, outDir = outDir, split = split(o["split"]),
                        ttlDays = o["ttl-days"]?.let { d -> d.toIntOrNull() ?: throw FirstPasswordBatch.BatchException("--ttl-days must be a number") } ?: FirstPasswordBatch.DEFAULT_TTL_DAYS,
                        pilotOnly = o.containsKey("pilot-only"), limit = limit, territoryCodes = territories, reissueExpired = o.containsKey("reissue-expired"),
                        confirm = o["confirm"], reason = reason,
                    ),
                )
            } else {
                FirstPasswordBatch(Database(it)).run(roles, o.containsKey("pilot-only"), limit, dryRun, outFile, reason, territories)
            }
        }
        out.println("environment: ${target.env}  database host: ${target.dbHost}  mode: ${if (dryRun) "DRY RUN (nothing changed, no file written)" else "issue"}")
        report.byRole.forEach { out.println("  ${it.role}: total ${it.total}, already have a password ${it.withPassword}, disabled ${it.disabled}, eligible ${it.eligible}") }
        out.println("eligible in total: ${report.eligible}; selected this run: ${report.selected}")
        if (dryRun && directory) out.println("confirm token: ${report.confirmToken}")
        if (!dryRun) {
            out.println("passwords issued: ${report.written}; left alone because they changed during the run: ${report.skippedChangedMeanwhile}")
            if (report.file != null) out.println("plaintext list written to the file you named (owner-only); keep it off the repository, chat and CI, and hand it over only as the runbook says")
            if (report.files.isNotEmpty() && report.file == null) out.println("plaintext files written: ${report.files.size}, under the directory you named (owner-only); keep them off the repository, chat and CI")
            if (report.expiresAt != null) out.println("the first passwords expire at: ${report.expiresAt}")
        }
    } catch (e: AccountsException) {
        System.err.println("refused: ${e.message}")
        exitProcess(2)
    } catch (e: FirstPasswordBatch.BatchException) {
        System.err.println("refused: ${e.message}")
        exitProcess(2)
    } catch (e: Throwable) {
        // Only the class: a driver message can carry bound arguments.
        System.err.println("failed: ${e.javaClass.simpleName}; nothing was committed")
        exitProcess(1)
    }
}

internal fun split(v: String?): FirstPasswordBatch.Split =
    if (v == null) FirstPasswordBatch.Split.ROLE else FirstPasswordBatch.Split.entries.firstOrNull { it.name.equals(v.trim(), true) } ?: throw FirstPasswordBatch.BatchException("--split must be none, role or territory")

internal fun firstPasswordOptions(args: Array<String>): Map<String, String> = parse(args)

private fun parse(args: Array<String>): Map<String, String> {
    val flags = setOf("dry-run", "pilot-only", "allow-prod", "synthetic-rehearsal", "reissue-expired")
    val values = setOf("env", "db-host", "roles", "limit", "out", "out-dir", "split", "ttl-days", "confirm", "reason", "territories")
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
