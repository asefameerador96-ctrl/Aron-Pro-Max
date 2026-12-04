package com.aktcl.aron.backend.masterdata.loader

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.Settings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * The command around [MasterDataLoader] (D-REAL-ACCOUNTS-03): what `masterLoad` and the in-VNet runner call. It adds three things and changes nothing of the loader:
 *  - **dry run by default, apply only with a token.** A dry run prints a confirm token: SHA-256 over the SHA-256 of the file bytes and every bound option. `apply` is
 *    refused without the token of exactly this file and these options, so what is applied is what the dry run counted;
 *  - **counts only.** [Result.lines] carries the entity table and the issue counts WITHOUT the loader's sample codes (rep ids, outlet codes): the samples go only to
 *    the report file the operator names;
 *  - **an audit row** `master_load.run` (via `job`) for a real run: the counts, the file hash and the token.
 * The loader's own guard stays: it runs in the final account (process settings) only. The synthetic-data switch is not reachable from here.
 */
class MasterLoadCommand(private val db: Database, private val settings: Settings) {
    class Args(
        val file: Path,
        val apply: Boolean = false,
        val confirm: String? = null,
        val coordinatesConfirmed: Boolean = false,
        val holdOutletsWithoutVisitPlan: Boolean = false,
        val unassignedOutletStatus: String = "archived",
        /** Required with [apply] (it makes a resume deterministic); a dry run without it uses today's Dhaka date and prints it. */
        val businessDate: LocalDate? = null,
        val batchSize: Int = 5_000,
        val runId: UUID? = null,
        val reportFile: Path? = null,
    )

    class Result(val dryRun: Boolean, val fileSha256: String, val token: String, val businessDate: LocalDate, val runId: UUID, val report: LoadReport) {
        /** Counts and OUR issue codes only: no sample code, no value of the file. */
        fun lines(): List<String> = buildList {
            add("master load: ${if (dryRun) "DRY RUN (nothing was written)" else "applied"}")
            add("file sha256: $fileSha256")
            add("business date: $businessDate")
            add("run id: $runId")
            add("rows read: ${report.rowsRead}, unreadable: ${report.rowsUnreadable}")
            add("batches applied: ${report.batchesApplied}, skipped: ${report.batchesSkipped}, steps skipped: ${report.stepsSkipped}")
            report.entities.forEach { (k, c) -> add("$k: created ${c.created}, updated ${c.updated}, unchanged ${c.unchanged}, held ${c.held}, error ${c.error}, total ${c.total}") }
            report.issues.forEach { (k, n) -> add("issue $k: $n") }
            if (dryRun) add("confirm token: $token")
        }

        fun render(): String = lines().joinToString("\n", postfix = "\n")
    }

    /** Test seam, internal to this module: the loader's own tests switches (synthetic data) for a throwaway database. No CLI can reach it. */
    internal var optionsForTests: ((LoadOptions) -> LoadOptions)? = null

    fun run(a: Args): Result {
        fun refuse(msg: String): Nothing = throw AccountsException(msg)
        if (!Files.isRegularFile(a.file)) refuse("--file is not a file")
        if (a.batchSize !in 100..50_000) refuse("--batch-size must be between 100 and 50000")
        if (a.unassignedOutletStatus !in setOf("archived", "active")) refuse("--unassigned-outlet-status must be archived or active")
        if (a.apply && a.businessDate == null) refuse("--business-date is required with --apply (the date the dry run printed)")
        if (a.apply && a.confirm.isNullOrBlank()) refuse("--apply needs --confirm <the token the dry run printed>")
        if (a.reportFile != null && Files.exists(a.reportFile)) refuse("the report file already exists; it is never overwritten")
        val businessDate = a.businessDate ?: LocalDate.now(ZoneId.of("Asia/Dhaka"))
        val fileSha = sha256(a.file)
        val runId = a.runId ?: UUID.randomUUID()
        val base = LoadOptions(
            batchSize = a.batchSize, coordinatesConfirmed = a.coordinatesConfirmed, storeOutletsWithoutVisitPlan = !a.holdOutletsWithoutVisitPlan,
            unassignedOutletStatus = a.unassignedOutletStatus, businessDate = businessDate, dryRun = !a.apply, runId = runId,
        )
        val token = token(fileSha, base)
        if (a.apply && !MessageDigest.isEqual(token.toByteArray(), a.confirm!!.trim().lowercase().toByteArray())) {
            refuse("--confirm does not match this file and these options: run the dry run again and use its token; nothing was changed")
        }
        val options = optionsForTests?.invoke(base) ?: base
        val report = MasterDataLoader(db, settings, options).load { Files.newBufferedReader(a.file, StandardCharsets.UTF_8) }
        if (a.apply) {
            db.jdbi.useTransaction<Exception> { h ->
                AuditLog.write(
                    h, null, "master_load", runId.toString(), "master_load.run", null,
                    JsonObject(
                        mapOf(
                            "file_sha256" to JsonPrimitive(fileSha), "token" to JsonPrimitive(token), "business_date" to JsonPrimitive(businessDate.toString()),
                            "rows_read" to JsonPrimitive(report.rowsRead), "rows_unreadable" to JsonPrimitive(report.rowsUnreadable),
                            "entities" to JsonObject(report.entities.mapValues { (_, c) ->
                                JsonObject(mapOf(
                                    "created" to JsonPrimitive(c.created), "updated" to JsonPrimitive(c.updated), "unchanged" to JsonPrimitive(c.unchanged),
                                    "held" to JsonPrimitive(c.held), "error" to JsonPrimitive(c.error),
                                ))
                            }),
                            "issues" to JsonObject(report.issues.mapValues { JsonPrimitive(it.value) }),
                        ),
                    ),
                    "master-data load", null, via = "job",
                )
            }
        }
        a.reportFile?.let { Files.writeString(it, report.text(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW) }
        return Result(!a.apply, fileSha, token, businessDate, runId, report)
    }

    companion object {
        /** The token binds the file and every option that changes what a run writes (the run id is not one of them: a resume keeps its token). */
        internal fun token(fileSha256: String, o: LoadOptions): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("aron-master-load-v1\n".toByteArray())
            md.update(fileSha256.toByteArray()); md.update(10)
            listOf(
                "batchSize" to o.batchSize.toString(), "coordinatesConfirmed" to o.coordinatesConfirmed.toString(),
                "storeOutletsWithoutVisitPlan" to o.storeOutletsWithoutVisitPlan.toString(), "unassignedOutletStatus" to o.unassignedOutletStatus,
                "businessDate" to o.businessDate.toString(),
            ).forEach { (k, v) -> md.update("$k=$v\n".toByteArray()) }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256(file: Path): String {
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { s ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
