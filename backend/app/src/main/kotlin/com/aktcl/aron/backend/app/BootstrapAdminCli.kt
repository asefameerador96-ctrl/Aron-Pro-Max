package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.BootstrapAdmin
import com.aktcl.aron.backend.auth.FirstPasswordBatch
import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.AccountsTarget
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Command line that creates the FIRST SUPERADMIN of an environment (docs/reference/real-accounts.md). Run once by the owner's operator in the final account:
 *
 *   ./gradlew :backend:app:bootstrapAdmin --args="--env prod --allow-prod --db-host <host> --username <name> --full-name <name> --email <address> --dry-run"
 *   ./gradlew :backend:app:bootstrapAdmin --args="--env prod --allow-prod --db-host <host> --username <name> --full-name <name> --email <address> --out <new file outside the repository>"
 *
 *   ./gradlew :backend:app:bootstrapAdmin --args="--env prod --allow-prod --db-host <host> --username <name> --reissue-expired --out <new file outside the repository>"
 *   (the one way out when the first temporary password expired unused: a new one for that same account, and only while it never logged in; add --dry-run first)
 *
 * It refuses when any SUPERADMIN other than the built-in system account exists. The temporary password goes to the `--out` file only (owner-only), must be
 * changed at the first login and stops working after 24 hours. Standard output: `created 1` and the expiry. Exit code 0 done, 2 refused, 1 failed.
 */
fun main(args: Array<String>) {
    val out = System.out
    try {
        val o = CliOptions.parse(args, BOOTSTRAP_ADMIN_FLAGS, BOOTSTRAP_ADMIN_VALUES)
        val target = AccountsTarget.resolve(o["env"], o["db-host"], o.containsKey("allow-prod"), o.containsKey("synthetic-rehearsal"), System.getenv())
        val a = bootstrapAdminArgs(o)
        val ds = Database.pool(target.dbUrl, System.getenv("ARON_DB_USER"), System.getenv("ARON_DB_PASSWORD")?.takeIf { it.isNotBlank() }?.let(::Secret), 2, "aron-bootstrap-admin", connectionTimeoutMs = 30_000)
        val result = ds.use { BootstrapAdmin(Database(it)).run(a) }
        out.println(
            when {
                result.dryRun && a.reissue -> "dry run: would reissue 1 (nothing was changed, no file written)"
                result.dryRun -> "dry run: would create 1 (nothing was changed, no file written)"
                a.reissue -> "reissued ${result.reissued}"
                else -> "created ${result.created}"
            },
        )
        out.println("temporary password expires at: ${result.expiresAt}")
        if (!result.dryRun) out.println("the temporary password is in the file you named (owner-only); hand it over as the runbook says and delete the file")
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

internal val BOOTSTRAP_ADMIN_FLAGS = CliOptions.TARGET_FLAGS + setOf("dry-run", "reissue-expired")
internal val BOOTSTRAP_ADMIN_VALUES = CliOptions.TARGET_VALUES + setOf("username", "full-name", "email", "out")

/** The options as the command's arguments. A refusal names the option, never its value. */
internal fun bootstrapAdminArgs(o: Map<String, String>): BootstrapAdmin.Args {
    val dryRun = o.containsKey("dry-run")
    val out = o["out"]?.let { Path.of(it) }
    val reissue = o.containsKey("reissue-expired")
    if (!dryRun && out == null) throw AccountsException("--out <file> is required unless --dry-run")
    return BootstrapAdmin.Args(
        username = o["username"] ?: throw AccountsException("--username is required"),
        fullName = o["full-name"] ?: if (reissue) "" else throw AccountsException("--full-name is required"),
        email = o["email"],
        out = out,
        dryRun = dryRun,
        reissue = reissue,
    )
}
