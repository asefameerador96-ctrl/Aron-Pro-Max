package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.BootstrapAdmin
import com.aktcl.aron.backend.auth.FirstPasswordBatch
import com.aktcl.aron.backend.auth.PasswordImport
import com.aktcl.aron.backend.config.ConfigChangeItemIn
import com.aktcl.aron.backend.config.ConfigResolver
import com.aktcl.aron.backend.config.ConfigService
import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.AccountsTarget
import com.aktcl.aron.backend.masterdata.loader.LoaderException
import com.aktcl.aron.backend.masterdata.loader.MasterLoadCommand
import com.aktcl.aron.backend.masterdata.product.PackshotLoader
import com.aktcl.aron.backend.masterdata.product.PackshotStore
import com.aktcl.aron.backend.masterdata.product.ProductLoader
import com.aktcl.aron.backend.masterdata.roster.RosterLoader
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Secret
import com.aktcl.aron.backend.platform.Settings
import com.aktcl.aron.contract.Role
import com.azure.core.util.Context
import com.azure.identity.DefaultAzureCredentialBuilder
import com.azure.storage.blob.BlobContainerClient
import com.azure.storage.blob.BlobContainerClientBuilder
import com.azure.storage.blob.models.BlobRequestConditions
import com.azure.storage.blob.options.BlobDownloadToFileOptions
import com.azure.storage.blob.options.BlobUploadFromFileOptions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import kotlin.system.exitProcess

/**
 * The in-VNet entry of the real-account commands (D-REAL-ACCOUNTS-09, docs/reference/real-accounts.md): the Container Apps job of the final account starts this
 * class, the owner approves the run in GitHub, and the only thing that leaves the network is the list of `ops:` lines below.
 *
 * It reads ONLY the process environment:
 *  - `ARON_OPS_COMMAND` = `bootstrap-admin` | `bootstrap-superadmin` | `final-config` | `master-load` | `roster-load` | `geo-radius-load` |
 *    `product-load` | `packshot-load` | `password-import` | `first-passwords` (`packshot-load` binds the SKU pack pictures of `packshots.zip` ([PackshotLoader]; the
 *    job's identity writes the media container, D-PACKSHOT-OPS-01); `product-load` loads the product tree, the SKUs and their current prices from `products.csv`
 *    ([ProductLoader]); `ARON_OPS_BUSINESS_DATE` is the day the prices take effect) (`none`, the value the job is deployed with, exits 2). The four added by lane accounts-vendor
 *    (D-ACCOUNTS-VENDOR-01 to -06): `bootstrap-superadmin` makes the generic first administrator `superadmin` and reads no file; `final-config` writes the
 *    day-one settings of the final account ([FINAL_CONFIG]); `geo-radius-load` writes the vendor's geofence distances (`geo-radius.csv`); `password-import`
 *    hashes and stores the passwords the SR and AMO users have today (`passwords.csv`, [PasswordImport]), with `ARON_OPS_REPLACE_UNUSED` for a fresher file;
 *  - `ARON_OPS_MODE` = `dry-run` | `apply`;
 *  - `ARON_OPS_INPUT_BLOB`: empty, or exactly the one name the command reads (`bootstrap-admin.csv`, `master.csv`, `roster.csv`); nothing else is accepted;
 *  - `ARON_OPS_CONFIRM`, `ARON_OPS_ROLES`, `ARON_OPS_SPLIT`, `ARON_OPS_TERRITORIES`, `ARON_OPS_PILOT_ONLY`, `ARON_OPS_COORDINATES_CONFIRMED`,
 *    `ARON_OPS_HOLD_NO_VISIT_PLAN`, `ARON_OPS_BUSINESS_DATE`, `ARON_OPS_RUN_ID`, and the optional `ARON_OPS_VALID_FROM`, `ARON_OPS_TTL_DAYS`,
 *    `ARON_OPS_REISSUE_EXPIRED` (first-passwords, and bootstrap-admin: the reissue mode of [BootstrapAdmin]), `ARON_OPS_LIMIT`;
 *  - the target, stated by the infrastructure and compared with what the process is really connected to ([AccountsTarget]): `ARON_OPS_EXPECT_ENV` and
 *    `ARON_OPS_EXPECT_DB_HOST` (plain values from Bicep) against `ARON_ENV` and the host of `ARON_DB_URL` (from Key Vault), plus `ARON_OPS_ALLOW_PROD` and
 *    `ARON_OPS_SYNTHETIC_REHEARSAL`. The check is not self-confirming: the two sides come from different places;
 *  - the blob containers `ARON_OPS_INPUT_URL` and `ARON_OPS_OUTPUT_URL`, reached with the job's managed identity (`AZURE_CLIENT_ID`).
 *
 * What it guarantees (OpsRunnerTest):
 *  - every line it prints starts with `ops: ` and is a fixed template filled with integers, hex hashes, dates, instants, role names and codes of OURS; a value
 *    that is not of that shape is printed as `invalid`. No message of an exception is printed: a refusal is a code, a failure is a class name;
 *  - the input is downloaded to the work directory, the commands run in this process, and outputs go to `<execution>/<command>/...` in the output container.
 *    Password files are uploaded through the commands' pre-commit hook, so an account never gets a password that is not in the container; if the command then
 *    fails, the uploaded password blobs are deleted again (or the count that could not be deleted is printed and the exit code is 1);
 *  - the work directory is emptied at the end, whatever happened; the last line is `ops: done exit=<code>` (0 done, 2 refused, 1 failed).
 */
class OpsRunner(
    private val env: Map<String, String>,
    blobs: () -> OpsBlobs,
    private val emitLine: (String) -> Unit,
    private val workDir: Path = Path.of("/work"),
    private val openDb: (AccountsTarget.Target, Map<String, String>) -> OpsDb = ::opsPool,
    private val settings: (Map<String, String>) -> Settings = { Settings.load(it + ("ARON_ROLE" to "migrate")) },
    private val clock: AronClock = AronClock.SYSTEM,
    private val uploadBudget: Duration = Duration.ofMinutes(15),
    /** The media container pack pictures are written to (apply of `packshot-load` only; built on first use). */
    private val media: () -> PackshotStore = { azureMediaStore(env) },
) {
    private val store: OpsBlobs by lazy(blobs)
    private val passwordBlobs = ArrayList<String>()
    private val tmp: Path = workDir.resolve("tmp")
    private val inDir: Path = tmp.resolve("in")
    private val outDir: Path = tmp.resolve("out")
    private var execution = "unknown"

    fun run(): Int {
        val code = try {
            execute()
        } catch (e: OpsRefusal) {
            emit("refused", "code" to e.code); 2
        } catch (e: AccountsException) {
            emit("refused", "code" to slug(e.message)); 2
        } catch (e: FirstPasswordBatch.BatchException) {
            emit("refused", "code" to slug(e.message)); 2
        } catch (e: OpsFailure) {
            emit("failed", "code" to e.code); 1
        } catch (e: LoaderException) {
            emit("failed", "code" to slug(e.message)); 1
        } catch (e: ApiProblem) {
            // A config value the registry refuses (unknown key, scope level, bounds): the code is ours, the message is never printed.
            emit("refused", "code" to slug(e.code.name)); 2
        } catch (e: Throwable) {
            emit("failed", "class" to e.javaClass.simpleName); 1
        }
        var exit = code
        // A password blob whose transaction did not commit holds passwords that are not in force: it must not stay.
        if (passwordBlobs.isNotEmpty()) {
            val left = passwordBlobs.count { name -> runCatching { store.delete(name) }.isFailure }
            emit("uploads-removed", "count" to (passwordBlobs.size - left), "orphaned" to left)
            if (left > 0) exit = 1
            passwordBlobs.clear()
        }
        val leftLocal = listOf(inDir, outDir).count { !wipe(it) }
        if (leftLocal > 0) { emit("local-cleanup", "failed" to leftLocal); if (exit == 0) exit = 1 }
        emit("done", "exit" to exit)
        return exit
    }

    private fun execute(): Int {
        val command = env["ARON_OPS_COMMAND"]?.trim().orEmpty()
        if (command !in COMMANDS) throw OpsRefusal(if (command == "none" || command.isEmpty()) "command_none" else "bad_command")
        val mode = env["ARON_OPS_MODE"]?.trim().orEmpty()
        if (mode !in setOf("dry-run", "apply")) throw OpsRefusal("bad_mode")
        val apply = mode == "apply"
        emit("start", "command" to command, "mode" to mode)
        val expected = INPUT_OF[command]
        val named = env["ARON_OPS_INPUT_BLOB"]?.trim().orEmpty()
        if (named.isNotEmpty() && named != expected) throw OpsRefusal("bad_input_blob")
        execution = (env["CONTAINER_APP_JOB_EXECUTION_NAME"]?.trim()?.takeIf { it.isNotEmpty() } ?: "local-${clock.now().epochSecond}")
        if (!EXECUTION.matches(execution)) throw OpsRefusal("bad_execution_name")
        val target = AccountsTarget.resolve(env["ARON_OPS_EXPECT_ENV"], env["ARON_OPS_EXPECT_DB_HOST"], flag("ARON_OPS_ALLOW_PROD"), flag("ARON_OPS_SYNTHETIC_REHEARSAL"), env)
        emit("target", "env" to target.env, "synthetic" to target.synthetic)

        Files.createDirectories(tmp)
        if (!wipe(inDir) || !wipe(outDir)) throw OpsFailure("work_dir_not_clean")
        Files.createDirectories(inDir)
        Files.createDirectories(outDir)
        val input = expected?.let { name ->
            val to = inDir.resolve(name)
            try {
                store.download(name, to, MAX_INPUT_BYTES.getValue(command))
            } catch (e: OpsFailure) {
                throw e
            } catch (e: Throwable) {
                throw OpsFailure("input_download_failed")
            }
            if (!Files.isRegularFile(to)) throw OpsFailure("input_download_failed")
            // The hash and the size of the one-row bootstrap file are NOT printed: the row is a username, a name and an address, so an unsalted hash in a
            // public log would let anyone confirm a guess of the first administrator offline.
            // Nor are they printed for the passwords file: nothing derived from it but the confirm token leaves the network.
            if (command != "bootstrap-admin" && command != "password-import") emit("input", "sha256" to MasterLoadCommand.sha256(to), "bytes" to Files.size(to))
            to
        }
        openDb(target, env).use { odb ->
            when (command) {
                "bootstrap-admin" -> bootstrapAdmin(odb.db, input!!, apply)
                "bootstrap-superadmin" -> bootstrapSuperadmin(odb.db, apply)
                "final-config" -> finalConfig(odb.db, apply)
                "master-load" -> masterLoad(odb.db, input!!, apply)
                "roster-load" -> return rosterLoad(odb.db, input!!, apply)
                "geo-radius-load" -> geoRadiusLoad(odb.db, input!!, apply)
                "product-load" -> productLoad(odb.db, input!!, apply)
                "packshot-load" -> packshotLoad(odb.db, input!!, apply)
                "password-import" -> passwordImport(odb.db, input!!, apply)
                else -> firstPasswords(odb.db, apply)
            }
        }
        return 0
    }

    // ---- the commands ------------------------------------------------------------------------------------------------------------------------

    private fun bootstrapAdmin(db: Database, input: Path, apply: Boolean) {
        val row = oneRow(input)
        val reissue = flag("ARON_OPS_REISSUE_EXPIRED")
        // D-REAL-ACCOUNTS-21: the token binds the mode and the whole file. The file carries a random nonce cell, so the token says nothing about the person in it.
        bootstrap(db, "bootstrap-admin", row[0], row[1], row[2].ifBlank { null }, bootstrapToken(MasterLoadCommand.sha256(input), reissue), apply, reissue)
    }

    /**
     * D-ACCOUNTS-VENDOR-05 (owner, 2026-12-04): the first administrator is the generic account `superadmin`, no person's name, no e-mail address and no input
     * file. The confirm token is a fixed value per mode (nothing personal is in it); it only keeps an apply from being typed without its dry run.
     */
    private fun bootstrapSuperadmin(db: Database, apply: Boolean) {
        val reissue = flag("ARON_OPS_REISSUE_EXPIRED")
        bootstrap(db, "bootstrap-superadmin", SUPERADMIN_USERNAME, SUPERADMIN_NAME, null, bootstrapToken(sha256Text("aron-generic-superadmin-v1"), reissue), apply, reissue)
    }

    private fun bootstrap(db: Database, key: String, username: String, fullName: String, email: String?, sha: String, apply: Boolean, reissue: Boolean) {
        if (apply && env["ARON_OPS_CONFIRM"]?.trim()?.lowercase() != sha) throw OpsRefusal("confirm_mismatch")
        val file = outDir.resolve("credentials.csv")
        val r = BootstrapAdmin(db, clock = clock).run(
            BootstrapAdmin.Args(
                username = username, fullName = fullName, email = email, out = if (apply) file else null, dryRun = !apply,
                afterFileWritten = { files -> uploadPasswords(key, files) }, reissue = reissue,
            ),
        )
        passwordBlobs.clear() // committed: the uploaded file is the one in force
        if (r.dryRun) {
            emit(key, "mode" to "dry-run", "would_create" to r.created, "would_reissue" to r.reissued)
            emit("confirm", "token" to sha)
        } else {
            emit(key, "mode" to "applied", "created" to r.created, "reissued" to r.reissued, "files" to 1)
        }
        emit("expiry", "at" to (r.expiresAt?.toString() ?: "none"))
    }

    /**
     * D-ACCOUNTS-VENDOR-03 and -06: the day-one settings of the final account ([FINAL_CONFIG]) as ONE audited config change. A dry run prints the number of
     * keys that would change and a confirm token (the list and the config version it was judged against); a second apply changes nothing.
     */
    private fun finalConfig(db: Database, apply: Boolean) {
        val service = ConfigService(db, ConfigResolver(db, clock), clock)
        val items = FINAL_CONFIG.map { (k, v) -> ConfigChangeItemIn(k, "global", 0, v) }
        val token = sha256Text("aron-final-config-v1|" + FINAL_CONFIG.joinToString(";") { (k, v) -> "$k=$v" } + "|" + service.currentVersion())
        if (apply && env["ARON_OPS_CONFIRM"]?.trim()?.lowercase() != token) throw OpsRefusal("confirm_mismatch")
        val r = service.applyByOps(items, FINAL_CONFIG_REASON, dryRun = !apply)
        emit("final-config", "mode" to if (apply) "applied" else "dry-run", "keys" to items.size, "changed" to r.changed, "unchanged" to r.unchanged)
        emit("config-version", "value" to (r.version ?: service.currentVersion()))
        if (!apply) emit("confirm", "token" to token)
    }

    /**
     * The geofence distances of the vendor system (`geo-radius.csv` of the laptop tool: `scope_kind,scope_code,radius_m`, territory rows and outlet rows) as
     * values of `cfg.geo.radius_m` at territory and outlet scope, validated against the registry's bounds, in ONE config change. A code that is not in the
     * database is counted, not fatal; a row of another shape refuses the file.
     */
    private fun geoRadiusLoad(db: Database, input: Path, apply: Boolean) {
        val lines = Files.readAllLines(input, StandardCharsets.UTF_8).map { it.removePrefix("\uFEFF").trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines[0].lowercase() != "scope_kind,scope_code,radius_m") throw OpsRefusal("radius_file_shape")
        if (lines.size - 1 > MAX_RADIUS_ROWS) throw OpsRefusal("radius_file_too_long")
        val rows = lines.drop(1).map { l ->
            val c = csvCells(l)?.map { it.trim() } ?: throw OpsRefusal("radius_file_shape")
            val radius = c.getOrNull(2)?.toIntOrNull()
            if (c.size != 3 || c[0] !in setOf("territory", "outlet") || c[1].isEmpty() || radius == null) throw OpsRefusal("radius_file_shape")
            Triple(c[0], c[1], radius)
        }
        if (rows.groupBy { it.first to it.second }.any { it.value.size > 1 }) throw OpsRefusal("radius_file_duplicate")
        val ids = HashMap<Pair<String, String>, Long>()
        db.jdbi.useHandle<Exception> { h ->
            for ((kind, table) in listOf("territory" to "app.territory", "outlet" to "app.outlet")) {
                for (part in rows.filter { it.first == kind }.map { it.second }.chunked(1000)) {
                    h.createQuery("SELECT code, min(id) FROM $table WHERE code = ANY(:c) GROUP BY code HAVING count(*) = 1").bindArray("c", String::class.java, part)
                        .map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().forEach { (code, id) -> ids[kind to code] = id }
                }
            }
        }
        val items = rows.mapNotNull { (kind, code, radius) -> ids[kind to code]?.let { ConfigChangeItemIn("cfg.geo.radius_m", kind, it, JsonPrimitive(radius)) } }
        val service = ConfigService(db, ConfigResolver(db, clock), clock)
        val token = sha256Text("aron-geo-radius-v1|" + MasterLoadCommand.sha256(input) + "|" + service.currentVersion())
        if (apply && env["ARON_OPS_CONFIRM"]?.trim()?.lowercase() != token) throw OpsRefusal("confirm_mismatch")
        val r = if (items.isEmpty()) null else service.applyByOps(items, "geofence distances of the vendor system (ops run, D-ACCOUNTS-VENDOR-07)", dryRun = !apply)
        emit("geo-radius-load", "mode" to if (apply) "applied" else "dry-run")
        emit("rows", "read" to rows.size, "unknown_code" to (rows.size - items.size))
        for (kind in listOf("territory", "outlet")) emit("scope", "kind" to kind, "rows" to rows.count { it.first == kind }, "known" to items.count { it.scope_type == kind })
        emit("values", "changed" to (r?.changed ?: 0), "unchanged" to (r?.unchanged ?: 0))
        emit("config-version", "value" to (r?.version ?: service.currentVersion()))
        if (!apply) emit("confirm", "token" to token)
    }

    /**
     * The product tree, the SKUs and their current prices from `products.csv` ([ProductLoader]). Rows with a problem are rejected one by one and counted by code;
     * no value of the file is printed. The confirm token binds the file and the business date.
     */
    private fun productLoad(db: Database, input: Path, apply: Boolean) {
        val r = ProductLoader(db, clock).run(
            ProductLoader.Args(file = input, apply = apply, confirm = env["ARON_OPS_CONFIRM"]?.trim()?.takeIf { it.isNotEmpty() }, businessDate = date("ARON_OPS_BUSINESS_DATE")),
        )
        emit("product-load", "mode" to if (r.dryRun) "dry-run" else "applied")
        emit("business-date", "value" to r.businessDate)
        emit("rows", "read" to r.rows, "rejected" to r.rowsRejected)
        r.rejects.forEach { (k, n) -> emit("reject", "code" to k, "rows" to n) }
        r.entities.forEach { (k, c) -> emit("entity", "name" to k, "created" to c.created, "updated" to c.updated, "unchanged" to c.unchanged) }
        emit("price-batches", "count" to r.priceBatches)
        r.notes.forEach { (k, n) -> emit("note", "code" to k, "count" to n) }
        if (r.dryRun) emit("confirm", "token" to r.token)
    }

    /**
     * The SKU pack pictures of `packshots.zip` ([PackshotLoader]). Entries with a problem are rejected one by one and counted by code; a zip that is hostile or
     * over the caps is refused whole. Only counts are printed: no file name, no SKU code, no byte. The confirm token binds the file's SHA-256.
     */
    private fun packshotLoad(db: Database, input: Path, apply: Boolean) {
        val r = PackshotLoader(db, media).run(PackshotLoader.Args(file = input, apply = apply, confirm = env["ARON_OPS_CONFIRM"]?.trim()?.takeIf { it.isNotEmpty() }))
        emit("packshot-load", "mode" to if (r.dryRun) "dry-run" else "applied")
        emit("entries", "read" to r.entries, "matched" to r.matched, "unknown_sku" to r.unknownSku, "rejected" to r.rejected)
        r.rejects.forEach { (k, n) -> emit("reject", "code" to k, "entries" to n) }
        if (r.dryRun) emit("images", "would_create" to r.created, "would_replace" to r.replaced, "unchanged" to r.unchanged)
        else emit("images", "created" to r.created, "replaced" to r.replaced, "unchanged" to r.unchanged)
        emit("assets", "new" to r.assetsNew, "existing" to r.assetsExisting)
        if (r.dryRun) emit("confirm", "token" to r.token)
    }

    /**
     * D-ACCOUNTS-VENDOR-01: the passwords the SR and AMO users have today, hashed here before they reach the database ([PasswordImport]). Only counts are
     * printed. After an apply the owner deletes `passwords.csv` from the input container (the job's identity can only read there): the runbook's next step.
     */
    private fun passwordImport(db: Database, input: Path, apply: Boolean) {
        val r = PasswordImport(db).run(
            PasswordImport.Args(file = input, apply = apply, confirm = env["ARON_OPS_CONFIRM"]?.trim()?.takeIf { it.isNotEmpty() }, replaceUnused = flag("ARON_OPS_REPLACE_UNUSED")),
        )
        emit("password-import", "mode" to if (r.dryRun) "dry-run" else "applied")
        emit("rows", "read" to r.rows, "eligible" to r.eligible, "applied" to r.applied)
        r.counts.forEach { (k, n) -> emit("count", "code" to k, "rows" to n) }
        if (r.dryRun) emit("confirm", "token" to r.token) else emit("input-delete-due", "blobs" to 1)
    }

    private fun masterLoad(db: Database, input: Path, apply: Boolean) {
        val report = outDir.resolve("master-report.txt")
        val r = MasterLoadCommand(db, settings(env)).run(
            MasterLoadCommand.Args(
                file = input, apply = apply, confirm = env["ARON_OPS_CONFIRM"]?.trim()?.takeIf { it.isNotEmpty() },
                coordinatesConfirmed = flag("ARON_OPS_COORDINATES_CONFIRMED"), holdOutletsWithoutVisitPlan = flag("ARON_OPS_HOLD_NO_VISIT_PLAN"),
                businessDate = date("ARON_OPS_BUSINESS_DATE"),
                runId = env["ARON_OPS_RUN_ID"]?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() ?: throw OpsRefusal("bad_run_id") },
                reportFile = report,
            ),
        )
        emit("master-load", "mode" to if (r.dryRun) "dry-run" else "applied")
        emit("file", "sha256" to r.fileSha256)
        emit("business-date", "value" to r.businessDate)
        emit("run-id", "value" to r.runId)
        emit("rows", "read" to r.report.rowsRead, "unreadable" to r.report.rowsUnreadable)
        emit("batches", "applied" to r.report.batchesApplied, "skipped" to r.report.batchesSkipped, "steps_skipped" to r.report.stepsSkipped)
        r.report.entities.forEach { (k, c) ->
            emit("entity", "name" to k, "created" to c.created, "updated" to c.updated, "unchanged" to c.unchanged, "held" to c.held, "error" to c.error, "total" to c.total)
        }
        r.report.issues.forEach { (k, n) -> emit("issue", "code" to k, "count" to n) }
        // The report holds sample codes (rep ids, outlet codes): it goes to the output container, never to the log.
        if (Files.isRegularFile(report)) { uploadPlain("master-load/report.txt", report); emit("uploaded", "files" to 1) }
        if (r.dryRun) emit("confirm", "token" to r.token)
    }

    private fun rosterLoad(db: Database, input: Path, apply: Boolean): Int {
        val errors = outDir.resolve("roster-errors.txt")
        val r = RosterLoader(db, clock).run(
            RosterLoader.Args(file = input, apply = apply, confirm = env["ARON_OPS_CONFIRM"]?.trim()?.takeIf { it.isNotEmpty() }, validFrom = date("ARON_OPS_VALID_FROM"), errorsFile = errors),
        )
        emit("roster-load", "mode" to when { r.rowErrors > 0 -> "not-applied"; r.dryRun -> "dry-run"; else -> "applied" })
        emit("file", "sha256" to r.fileSha256)
        emit("valid-from", "value" to r.validFrom)
        emit("rows", "read" to r.rows, "errors" to r.rowErrors)
        r.errors.forEach { (k, n) -> emit("error", "code" to k, "count" to n) }
        r.byRole.forEach { (k, c) -> emit("role", "name" to k, "created" to c.created, "updated" to c.updated, "unchanged" to c.unchanged, "scope_changed" to c.scopeChanged) }
        r.notes.forEach { (k, n) -> emit("note", "code" to k, "count" to n) }
        // `row N: code` lines: no value of the roster, but they belong with the roster, not in the log.
        if (Files.isRegularFile(errors)) { uploadPlain("roster-load/errors.txt", errors); emit("uploaded", "files" to 1) }
        if (r.rowErrors > 0) return 2
        if (r.dryRun) emit("confirm", "token" to r.fileSha256)
        return 0
    }

    private fun firstPasswords(db: Database, apply: Boolean) {
        val roles = env["ARON_OPS_ROLES"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.map { w -> Role.entries.firstOrNull { it.wire == w.uppercase() } ?: throw OpsRefusal("bad_roles") }?.toSet().orEmpty()
        if (roles.isEmpty()) throw OpsRefusal("bad_roles")
        val split = env["ARON_OPS_SPLIT"]?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { v -> FirstPasswordBatch.Split.entries.firstOrNull { it.name.equals(v, true) } ?: throw OpsRefusal("bad_split") } ?: FirstPasswordBatch.Split.ROLE
        val territories = env["ARON_OPS_TERRITORIES"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()?.takeIf { it.isNotEmpty() }
        if (territories != null && territories.any { FirstPasswordBatch.safeCode(it).isEmpty() }) throw OpsRefusal("bad_territories")
        val dir = outDir.resolve("first-passwords")
        Files.createDirectories(dir)
        val r = FirstPasswordBatch(db, clock = clock).issue(
            FirstPasswordBatch.Request(
                roles = roles, dryRun = !apply, outDir = if (apply) dir else null, split = split, ttlDays = int("ARON_OPS_TTL_DAYS") ?: FirstPasswordBatch.DEFAULT_TTL_DAYS,
                pilotOnly = flag("ARON_OPS_PILOT_ONLY"), limit = int("ARON_OPS_LIMIT"), territoryCodes = territories, reissueExpired = flag("ARON_OPS_REISSUE_EXPIRED"),
                confirm = env["ARON_OPS_CONFIRM"]?.trim()?.takeIf { it.isNotEmpty() }, reason = "first-password batch (ops run)",
                afterFilesWritten = { files -> uploadPasswords("first-passwords", files, dir) },
            ),
        )
        passwordBlobs.clear() // committed: the uploaded files are the ones in force
        emit("first-passwords", "mode" to if (r.dryRun) "dry-run" else "applied")
        r.byRole.forEach { c -> emit("role", "name" to c.role, "total" to c.total, "with_password" to c.withPassword, "disabled" to c.disabled, "eligible" to c.eligible) }
        emit("selected", "count" to r.selected)
        if (r.dryRun) {
            emit("confirm", "token" to (r.confirmToken ?: "none"))
        } else {
            emit("issued", "count" to r.written, "skipped" to r.skippedChangedMeanwhile, "files" to r.files.size)
            emit("expiry", "at" to (r.expiresAt?.toString() ?: "none"))
        }
    }

    // ---- blobs and files ---------------------------------------------------------------------------------------------------------------------

    /** The pre-commit hook of the password commands: every file is in the output container before the transaction commits, inside a bounded time. */
    private fun uploadPasswords(prefix: String, files: List<Path>, base: Path = outDir) {
        val deadline = clock.now().plus(uploadBudget)
        for (f in files) {
            if (clock.now().isAfter(deadline)) throw OpsFailure("upload_budget_exceeded")
            val rel = base.toAbsolutePath().normalize().relativize(f.toAbsolutePath().normalize()).joinToString("/") { it.toString() }
            val name = "$execution/$prefix/$rel"
            if (!BLOB_NAME.matches(name) || name.split('/').any { it == ".." || it.isEmpty() }) throw OpsFailure("bad_output_name")
            passwordBlobs += name // listed before the upload: a half-made blob is removed too
            store.upload(name, f)
        }
    }

    private fun uploadPlain(rel: String, file: Path) {
        try {
            store.upload("$execution/$rel", file)
        } catch (e: Throwable) {
            throw OpsFailure("output_upload_failed")
        }
    }

    /**
     * The one data row of `bootstrap-admin.csv`: header `username,full_name,email,nonce`, then exactly one line. The nonce is 32 to 64 random hex characters
     * the owner makes for this file; it is never stored or printed, it only makes the confirm token unguessable from the person's data.
     */
    private fun oneRow(file: Path): List<String> {
        if (Files.size(file) > 4096) throw OpsRefusal("bootstrap_file_shape")
        val lines = Files.readAllLines(file, StandardCharsets.UTF_8).map { it.removePrefix("\uFEFF").trim() }.filter { it.isNotEmpty() }
        if (lines.size != 2 || lines[0].lowercase().replace(" ", "") != "username,full_name,email,nonce") throw OpsRefusal("bootstrap_file_shape")
        val cells = csvCells(lines[1]) ?: throw OpsRefusal("bootstrap_file_shape")
        if (cells.size != 4) throw OpsRefusal("bootstrap_file_shape")
        if (!NONCE.matches(cells[3].trim())) throw OpsRefusal("bootstrap_nonce_missing")
        return cells.map { it.trim() }
    }

    private fun flag(name: String): Boolean = when (env[name]?.trim()?.lowercase().orEmpty()) {
        "", "false" -> false
        "true" -> true
        else -> throw OpsRefusal("bad_flag")
    }

    private fun int(name: String): Int? = env[name]?.trim()?.takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: throw OpsRefusal("bad_number") }
    private fun date(name: String): LocalDate? = env[name]?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: throw OpsRefusal("bad_date") }

    private fun emit(key: String, vararg kv: Pair<String, Any>) = emitLine(line(key, *kv))

    companion object {
        val COMMANDS = setOf("bootstrap-admin", "bootstrap-superadmin", "final-config", "master-load", "roster-load", "geo-radius-load", "product-load", "packshot-load", "password-import", "first-passwords")

        /** The ONE blob each command reads; `first-passwords`, `bootstrap-superadmin` and `final-config` read none. */
        val INPUT_OF = mapOf(
            "bootstrap-admin" to "bootstrap-admin.csv", "master-load" to "master.csv", "roster-load" to "roster.csv", "geo-radius-load" to "geo-radius.csv",
            "product-load" to "products.csv", "packshot-load" to "packshots.zip", "password-import" to "passwords.csv",
        )
        private val MAX_INPUT_BYTES = mapOf(
            "bootstrap-admin" to 4096L, "master-load" to 1024L * 1024 * 1024, "roster-load" to 32L * 1024 * 1024, "geo-radius-load" to 8L * 1024 * 1024,
            "product-load" to 4L * 1024 * 1024, "packshot-load" to PackshotLoader.MAX_ZIP_BYTES, "password-import" to PasswordImport.MAX_BYTES,
        )
        private const val MAX_RADIUS_ROWS = 20_000

        /** D-ACCOUNTS-VENDOR-05: the generic first administrator. */
        const val SUPERADMIN_USERNAME = "superadmin"
        const val SUPERADMIN_NAME = "Super Admin"

        /**
         * The day-one settings of the final account (owner, 2026-12-04), all at global scope:
         *  - "stop all the phone verification or 2fa etc.": no web second factor for any role (`cfg.auth.mfa_required_roles` empty) and no device-bind code for
         *    SR and AMO (`cfg.auth.bind_otp_required` false), until the owner says otherwise (D-ACCOUNTS-VENDOR-03);
         *  - G-12, "do what the current system does": after Final Submit the zone-day is locked (`cfg.day.late_sync_after_final_policy` = `reject`), which
         *    reverses the decision of 2026-11-04 (D-ACCOUNTS-VENDOR-06).
         * Configuration, not a code fork: the portal's config editor sets any of them back.
         */
        val FINAL_CONFIG: List<Pair<String, JsonElement>> = listOf(
            "cfg.auth.mfa_required_roles" to JsonArray(emptyList()),
            "cfg.auth.bind_otp_required" to JsonPrimitive(false),
            "cfg.day.late_sync_after_final_policy" to JsonPrimitive("reject"),
        )
        const val FINAL_CONFIG_REASON = "final-account day-one settings, owner 2026-12-04: no second factor, no bind code, zone-day locked after Final Submit (ops run)"

        fun sha256Text(text: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
        private val EXECUTION = Regex("^[A-Za-z0-9-]{1,100}$")
        private val BLOB_NAME = Regex("^[A-Za-z0-9_./-]{1,300}$")
        private val VALUE = Regex("^[A-Za-z0-9_.:+-]{1,100}$")
        private val KEY = Regex("^[a-z][a-z0-9_-]{0,40}$")
        private val NONCE = Regex("^[0-9a-fA-F]{32,64}$")

        /** The confirm token of bootstrap-admin: the mode and the hash of the file (which holds a random nonce), hashed once more. */
        fun bootstrapToken(fileSha256: String, reissue: Boolean): String {
            val text = "aron-bootstrap-admin-v1|${if (reissue) "reissue" else "create"}|$fileSha256"
            return java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        /** One output line: `ops: <key> name=value ...`. A value that is not a number, a hash, a date, an instant or a short code is printed as `invalid`. */
        fun line(key: String, vararg kv: Pair<String, Any>): String {
            require(KEY.matches(key)) { "ops key" }
            return "ops: $key" + kv.joinToString("") { (k, v) -> require(KEY.matches(k)) { "ops field" }; " $k=${value(v)}" }
        }

        fun value(v: Any): String = v.toString().let { if (VALUE.matches(it)) it else "invalid" }

        /** A refusal or loader message (fixed text of ours) as a code: lower-case words joined by `_`, at most 80 characters. */
        fun slug(message: String?): String =
            message.orEmpty().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(80).trim('_').ifEmpty { "unspecified" }

        /** Cells of one CSV line; `"` quotes a cell and `""` is a quote inside it. Null when the quoting is broken. */
        fun csvCells(line: String): List<String>? {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var quoted = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    c == ',' && !quoted -> { out += sb.toString(); sb.setLength(0) }
                    else -> sb.append(c)
                }
                i++
            }
            if (quoted) return null
            out += sb.toString()
            return out
        }

        /** Deletes a directory tree; true when nothing of it is left. */
        fun wipe(dir: Path): Boolean {
            if (!Files.exists(dir)) return true
            runCatching { Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder<Path>()).forEach { p -> runCatching { Files.deleteIfExists(p) } } } }
            return !Files.exists(dir)
        }

        /**
         * What the image smoke runs with the job's exact command and `--self-check`: the work directory can be created and written, and the command classes
         * load. It touches no database and no blob.
         */
        fun selfCheck(workDir: Path, emitLine: (String) -> Unit): Int {
            val code = try {
                val tmp = workDir.resolve("tmp")
                Files.createDirectories(tmp)
                val probe = Files.createTempFile(tmp, "self-check", ".txt")
                Files.writeString(probe, "ok")
                Files.delete(probe)
                listOf(MasterLoadCommand::class, RosterLoader::class, ProductLoader::class, PackshotLoader::class, BootstrapAdmin::class, FirstPasswordBatch::class, PasswordImport::class, ConfigService::class, AzureOpsBlobs::class)
                    .forEach { it.java.name }
                emitLine(line("self-check", "commands" to COMMANDS.size, "work_dir" to "writable"))
                0
            } catch (e: Throwable) {
                emitLine(line("failed", "class" to e.javaClass.simpleName))
                1
            }
            emitLine(line("done", "exit" to code))
            return code
        }

        /** Nothing but the `ops:` lines may reach the console: the root logger is switched off and java.util.logging loses its handlers. */
        fun silenceLogging() {
            runCatching {
                val ctx = org.slf4j.LoggerFactory.getILoggerFactory() as? ch.qos.logback.classic.LoggerContext
                ctx?.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)?.level = ch.qos.logback.classic.Level.OFF
            }
            runCatching { java.util.logging.LogManager.getLogManager().reset() }
        }
    }
}

/** Refused before anything was changed: exit code 2. [code] is a fixed word of ours. */
class OpsRefusal(val code: String) : RuntimeException(code, null, false, false)

/** Stopped by the runner itself: exit code 1. [code] is a fixed word of ours. */
class OpsFailure(val code: String) : RuntimeException(code, null, false, false)

/** The database of one run and how to let go of it. */
class OpsDb(val db: Database, private val closer: () -> Unit = {}) : AutoCloseable {
    override fun close() = closer()
}

/** The production database of a run: a small pool on the target's URL, credentials from `ARON_DB_USER` and `ARON_DB_PASSWORD` or inside the URL. */
fun opsPool(target: AccountsTarget.Target, env: Map<String, String>): OpsDb {
    val ds = Database.pool(target.dbUrl, env["ARON_DB_USER"], env["ARON_DB_PASSWORD"]?.takeIf { it.isNotBlank() }?.let(::Secret), 3, "aron-ops", connectionTimeoutMs = 30_000)
    return OpsDb(Database(ds)) { ds.close() }
}

/** The two containers of a run: the input one is read, the output one is written. Blob names are checked by [OpsRunner], not here. */
interface OpsBlobs {
    /** Downloads the input blob [name] to the new file [to]; refuses one larger than [maxBytes]. */
    fun download(name: String, to: Path, maxBytes: Long)

    /** Uploads [file] as the NEW output blob [name]; an existing blob is never overwritten. */
    fun upload(name: String, file: Path)

    /** Deletes the output blob [name] if it exists. */
    fun delete(name: String)
}

/**
 * The media container of the API's storage account with the job's managed identity (role Storage Blob Data Contributor on that container, infra/apps.bicep):
 * `ARON_BLOB_ACCOUNT` and `ARON_BLOB_CONTAINER_MEDIA` come from the deployment, the same variables the API reads. The writes and reads are the API's own ([AzureBlobSasIssuer]).
 */
fun azureMediaStore(env: Map<String, String>): PackshotStore {
    val az = AzureBlobSasIssuer.fromEnvironment(env = { env[it] }) ?: throw OpsFailure("media_store_missing")
    return object : PackshotStore {
        override fun put(blobPath: String, bytes: ByteArray) = az.putBytes(blobPath, bytes)
        override fun read(blobPath: String, maxBytes: Long): ByteArray? = az.readBytes(blobPath, maxBytes)
    }
}

/** [OpsBlobs] on Azure Blob Storage with the job's managed identity (no key, no SAS). Every call has a time limit. */
class AzureOpsBlobs(private val input: BlobContainerClient, private val output: BlobContainerClient) : OpsBlobs {
    override fun download(name: String, to: Path, maxBytes: Long) {
        val blob = input.getBlobClient(name)
        if (blob.properties.blobSize > maxBytes) throw OpsFailure("input_too_large")
        blob.downloadToFileWithResponse(BlobDownloadToFileOptions(to.toString()), Duration.ofMinutes(10), Context.NONE)
    }

    override fun upload(name: String, file: Path) {
        val options = BlobUploadFromFileOptions(file.toString()).setRequestConditions(BlobRequestConditions().setIfNoneMatch("*"))
        output.getBlobClient(name).uploadFromFileWithResponse(options, Duration.ofSeconds(60), Context.NONE)
    }

    override fun delete(name: String) {
        output.getBlobClient(name).deleteIfExistsWithResponse(null, null, Duration.ofSeconds(30), Context.NONE)
    }

    companion object {
        fun fromEnvironment(env: Map<String, String>): AzureOpsBlobs {
            fun container(variable: String): BlobContainerClient {
                val url = env[variable]?.trim().orEmpty()
                if (!url.startsWith("https://")) throw OpsFailure("blob_url_missing")
                // DefaultAzureCredential reads AZURE_CLIENT_ID itself: the job's user-assigned identity.
                return BlobContainerClientBuilder().endpoint(url).credential(DefaultAzureCredentialBuilder().build()).buildClient()
            }
            return AzureOpsBlobs(container("ARON_OPS_INPUT_URL"), container("ARON_OPS_OUTPUT_URL"))
        }
    }
}

/**
 * Entry of the job: `java -cp ... com.aktcl.aron.backend.app.OpsRunnerKt` (optionally `--self-check`). Standard output and standard error of everything else
 * in the process are discarded; only the runner's own lines are printed.
 */
fun main(args: Array<String>) {
    val out = System.out
    val nothing = PrintStream(OutputStream.nullOutputStream())
    System.setOut(nothing)
    System.setErr(nothing)
    val emitOut: (String) -> Unit = { s -> synchronized(out) { out.println(s); out.flush() } }
    Thread.setDefaultUncaughtExceptionHandler { _, e -> emitOut(OpsRunner.line("failed", "class" to e.javaClass.simpleName)) }
    OpsRunner.silenceLogging()
    val env = System.getenv()
    val work = Path.of(env["ARON_OPS_WORK_DIR"]?.takeIf { it.isNotBlank() } ?: "/work")
    val code = try {
        if (args.contains("--self-check")) OpsRunner.selfCheck(work, emitOut) else OpsRunner(env, { AzureOpsBlobs.fromEnvironment(env) }, emitOut, work).run()
    } catch (e: Throwable) {
        emitOut(OpsRunner.line("failed", "class" to e.javaClass.simpleName))
        1
    }
    out.flush()
    exitProcess(code)
}
