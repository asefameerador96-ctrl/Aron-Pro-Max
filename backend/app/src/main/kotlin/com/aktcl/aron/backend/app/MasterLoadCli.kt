package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.AccountsTarget
import com.aktcl.aron.backend.masterdata.loader.LoaderException
import com.aktcl.aron.backend.masterdata.loader.MasterLoadCommand
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import com.aktcl.aron.backend.platform.Settings
import java.nio.file.Path
import java.time.LocalDate
import java.util.UUID
import kotlin.system.exitProcess

/**
 * Command line of the master-data load (docs/reference/real-accounts.md, docs/reference/master-data-loader.md). Run by the owner's operator in the final account,
 * never by a lane or CI:
 *
 *   ./gradlew :backend:app:masterLoad --args="--env prod --allow-prod --db-host <host> --file <master.csv>"                       (dry run, prints the confirm token)
 *   ./gradlew :backend:app:masterLoad --args="--env prod --allow-prod --db-host <host> --file <master.csv> --apply --confirm <token> --business-date <date>"
 *
 * Options: --coordinates-confirmed, --hold-outlets-without-visit-plan, --unassigned-outlet-status archived|active, --batch-size N (5000), --run-id <uuid>,
 * --report-file <new file outside the repository; it holds sample codes>.
 *
 * The database comes from the process environment (ARON_ENV, ARON_DB_URL, ARON_DB_USER, ARON_DB_PASSWORD), never from arguments; `--env` and `--db-host` must
 * match it ([AccountsTarget]). Standard output is counts only. Exit code 0 done, 2 refused, 1 failed.
 */
fun main(args: Array<String>) {
    val out = System.out
    try {
        val o = CliOptions.parse(args, MASTER_LOAD_FLAGS, MASTER_LOAD_VALUES)
        val target = AccountsTarget.resolve(o["env"], o["db-host"], o.containsKey("allow-prod"), o.containsKey("synthetic-rehearsal"), System.getenv())
        val a = masterLoadArgs(o)
        val settings = Settings.load(System.getenv() + ("ARON_ROLE" to "migrate"))
        val ds = Database.pool(target.dbUrl, System.getenv("ARON_DB_USER"), System.getenv("ARON_DB_PASSWORD")?.takeIf { it.isNotBlank() }?.let(::Secret), 3, "aron-master-load", connectionTimeoutMs = 30_000)
        val result = ds.use { MasterLoadCommand(Database(it), settings).run(a) }
        out.print(result.render())
    } catch (e: AccountsException) {
        System.err.println("refused: ${e.message}")
        exitProcess(2)
    } catch (e: LoaderException) {
        // The loader's own message: a step, a count or a code of ours; it never carries a value of the file.
        System.err.println("failed: ${e.message}")
        exitProcess(1)
    } catch (e: Throwable) {
        // Only the class: a driver message can carry bound arguments.
        System.err.println("failed: ${e.javaClass.simpleName}; a load that stopped can be resumed with the same command")
        exitProcess(1)
    }
}

internal val MASTER_LOAD_FLAGS = CliOptions.TARGET_FLAGS + setOf("apply", "coordinates-confirmed", "hold-outlets-without-visit-plan")
internal val MASTER_LOAD_VALUES = CliOptions.TARGET_VALUES + setOf("file", "confirm", "unassigned-outlet-status", "business-date", "batch-size", "run-id", "report-file")

/** The options as the command's arguments. A refusal names the option, never its value. */
internal fun masterLoadArgs(o: Map<String, String>): MasterLoadCommand.Args {
    val file = Path.of(o["file"] ?: throw AccountsException("--file <master.csv> is required"))
    if (AccountsTarget.insideGitTree(file)) throw AccountsException("--file must be outside any git working tree (the repository is public)")
    val report = o["report-file"]?.let { Path.of(it) }
    if (report != null && AccountsTarget.insideGitTree(report)) throw AccountsException("--report-file must be outside any git working tree (the repository is public)")
    return MasterLoadCommand.Args(
        file = file,
        apply = o.containsKey("apply"),
        confirm = o["confirm"],
        coordinatesConfirmed = o.containsKey("coordinates-confirmed"),
        holdOutletsWithoutVisitPlan = o.containsKey("hold-outlets-without-visit-plan"),
        unassignedOutletStatus = o["unassigned-outlet-status"] ?: "archived",
        businessDate = o["business-date"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw AccountsException("--business-date must be a date like 2027-01-31") },
        batchSize = o["batch-size"]?.let { it.toIntOrNull() ?: throw AccountsException("--batch-size must be a number") } ?: 5_000,
        runId = o["run-id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() ?: throw AccountsException("--run-id must be a UUID") },
        reportFile = report,
    )
}
