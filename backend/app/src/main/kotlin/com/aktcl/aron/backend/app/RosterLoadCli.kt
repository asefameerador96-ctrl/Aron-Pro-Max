package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.AccountsTarget
import com.aktcl.aron.backend.masterdata.roster.RosterLoader
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import java.nio.file.Path
import java.time.LocalDate
import kotlin.system.exitProcess

/**
 * Command line of the roster load: the supervisor and portal accounts with their server-side scope (docs/reference/real-accounts.md). Run by the owner's operator
 * in the final account, never by a lane or CI:
 *
 *   ./gradlew :backend:app:rosterLoad --args="--env prod --allow-prod --db-host <host> --file <roster.csv>"                         (dry run, prints the file hash)
 *   ./gradlew :backend:app:rosterLoad --args="--env prod --allow-prod --db-host <host> --file <roster.csv> --apply --confirm <file sha256>"
 *
 * Options: --valid-from <date, today (Dhaka) or later> for the scope rows, --errors-file <new file outside the repository; lines `row N: code`>.
 *
 * The database comes from the process environment, never from arguments ([AccountsTarget]). Standard output is counts and our own codes only. Exit code 0 done,
 * 2 refused (also when the file has row errors: nothing is applied then), 1 failed.
 */
fun main(args: Array<String>) {
    val out = System.out
    try {
        val o = CliOptions.parse(args, ROSTER_LOAD_FLAGS, ROSTER_LOAD_VALUES)
        val target = AccountsTarget.resolve(o["env"], o["db-host"], o.containsKey("allow-prod"), o.containsKey("synthetic-rehearsal"), System.getenv())
        val a = rosterLoadArgs(o)
        val ds = Database.pool(target.dbUrl, System.getenv("ARON_DB_USER"), System.getenv("ARON_DB_PASSWORD")?.takeIf { it.isNotBlank() }?.let(::Secret), 2, "aron-roster-load", connectionTimeoutMs = 30_000)
        val result = ds.use { RosterLoader(Database(it)).run(a) }
        out.print(result.render())
        if (result.rowErrors > 0) exitProcess(2)
    } catch (e: AccountsException) {
        System.err.println("refused: ${e.message}")
        exitProcess(2)
    } catch (e: Throwable) {
        // Only the class: a driver message can carry bound arguments.
        System.err.println("failed: ${e.javaClass.simpleName}; nothing was committed")
        exitProcess(1)
    }
}

internal val ROSTER_LOAD_FLAGS = CliOptions.TARGET_FLAGS + setOf("apply")
internal val ROSTER_LOAD_VALUES = CliOptions.TARGET_VALUES + setOf("file", "confirm", "valid-from", "errors-file")

/** The options as the loader's arguments. A refusal names the option, never its value. */
internal fun rosterLoadArgs(o: Map<String, String>): RosterLoader.Args {
    val file = Path.of(o["file"] ?: throw AccountsException("--file <roster.csv> is required"))
    if (AccountsTarget.insideGitTree(file)) throw AccountsException("--file must be outside any git working tree (the repository is public)")
    val errors = o["errors-file"]?.let { Path.of(it) }
    if (errors != null && AccountsTarget.insideGitTree(errors)) throw AccountsException("--errors-file must be outside any git working tree (the repository is public)")
    return RosterLoader.Args(
        file = file,
        apply = o.containsKey("apply"),
        confirm = o["confirm"],
        validFrom = o["valid-from"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw AccountsException("--valid-from must be a date like 2027-01-31") },
        errorsFile = errors,
    )
}
