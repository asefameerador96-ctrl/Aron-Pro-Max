package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.FirstPasswordBatch
import com.aktcl.aron.backend.masterdata.AccountsException
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The option parsing of the real-account command lines (no database): what is accepted, what is refused, and that a refusal never repeats a value. */
class AccountCliParseTest {
    private fun args(vararg a: String): Array<String> = arrayOf(*a)

    private fun withDir(block: (Path) -> Unit) {
        val dir = Files.createTempDirectory("aron-cli-")
        try { block(dir) } finally { dir.toFile().deleteRecursively() }
    }

    @Test
    fun flagsAndValuesAreParsedAndAnythingElseIsRefusedWithoutRepeatingIt() {
        val o = CliOptions.parse(args("--env", "prod", "--allow-prod", "--db-host", "db.invented.example", "--file", "x.csv", "--apply"), MASTER_LOAD_FLAGS, MASTER_LOAD_VALUES)
        assertEquals(mapOf("env" to "prod", "allow-prod" to "true", "db-host" to "db.invented.example", "file" to "x.csv", "apply" to "true"), o)
        for (bad in listOf(args("zzmarker"), args("--zzmarker"), args("--file"), args("--file", "--apply"), args("--apply", "zzmarker"), args("--env", "prod", "--username", "zzmarker"))) {
            val e = assertFailsWith<AccountsException> { CliOptions.parse(bad, MASTER_LOAD_FLAGS, MASTER_LOAD_VALUES) }
            assertFalse(e.message!!.contains("zzmarker"), "a refusal names the position or the option, never what was typed")
        }
        assertTrue(CliOptions.parse(args(), MASTER_LOAD_FLAGS, MASTER_LOAD_VALUES).isEmpty())
    }

    @Test
    fun masterLoadOptionsBecomeTheCommandsArguments() = withDir { dir ->
        val file = dir.resolve("master.csv").toString()
        val d = masterLoadArgs(mapOf("file" to file))
        assertFalse(d.apply)
        assertEquals(5_000, d.batchSize)
        assertEquals("archived", d.unassignedOutletStatus)
        assertNull(d.businessDate)
        assertFalse(d.coordinatesConfirmed || d.holdOutletsWithoutVisitPlan)
        val a = masterLoadArgs(
            CliOptions.parse(
                args(
                    "--file", file, "--apply", "--confirm", "abc", "--coordinates-confirmed", "--hold-outlets-without-visit-plan", "--unassigned-outlet-status", "active",
                    "--business-date", "2027-02-01", "--batch-size", "1000", "--run-id", "00000000-0000-4000-8000-000000000001", "--report-file", dir.resolve("r.txt").toString(),
                ),
                MASTER_LOAD_FLAGS, MASTER_LOAD_VALUES,
            ),
        )
        assertTrue(a.apply && a.coordinatesConfirmed && a.holdOutletsWithoutVisitPlan)
        assertEquals(listOf("abc", "active", "1000"), listOf(a.confirm, a.unassignedOutletStatus, a.batchSize.toString()))
        assertEquals(LocalDate.parse("2027-02-01"), a.businessDate)
        assertEquals("00000000-0000-4000-8000-000000000001", a.runId.toString())
        assertFailsWith<AccountsException> { masterLoadArgs(emptyMap()) }
        for ((k, v) in listOf("business-date" to "zzmarker", "batch-size" to "zzmarker", "run-id" to "zzmarker")) {
            val e = assertFailsWith<AccountsException> { masterLoadArgs(mapOf("file" to file, k to v)) }
            assertFalse(e.message!!.contains("zzmarker"))
        }
    }

    @Test
    fun inputsAndOutputsInsideAGitWorkingTreeAreRefused() = withDir { dir ->
        Files.createDirectories(dir.resolve("clone/data"))
        Files.createDirectory(dir.resolve("clone/.git"))
        val inside = dir.resolve("clone/data/zzmarker.csv").toString()
        val outside = dir.resolve("zzmarker.csv").toString()
        for (e in listOf(
            assertFailsWith<AccountsException> { masterLoadArgs(mapOf("file" to inside)) },
            assertFailsWith<AccountsException> { masterLoadArgs(mapOf("file" to outside, "report-file" to inside)) },
            assertFailsWith<AccountsException> { rosterLoadArgs(mapOf("file" to inside)) },
            assertFailsWith<AccountsException> { rosterLoadArgs(mapOf("file" to outside, "errors-file" to inside)) },
        )) assertFalse(e.message!!.contains("zzmarker"))
        assertEquals(outside, masterLoadArgs(mapOf("file" to outside)).file.toString())
    }

    @Test
    fun rosterLoadOptionsBecomeTheLoadersArguments() = withDir { dir ->
        val file = dir.resolve("roster.csv").toString()
        val d = rosterLoadArgs(mapOf("file" to file))
        assertFalse(d.apply)
        assertNull(d.validFrom)
        assertNull(d.errorsFile)
        val a = rosterLoadArgs(
            CliOptions.parse(args("--file", file, "--apply", "--confirm", "abc", "--valid-from", "2027-03-01", "--errors-file", dir.resolve("e.txt").toString()), ROSTER_LOAD_FLAGS, ROSTER_LOAD_VALUES),
        )
        assertTrue(a.apply)
        assertEquals("abc", a.confirm)
        assertEquals(LocalDate.parse("2027-03-01"), a.validFrom)
        assertFailsWith<AccountsException> { rosterLoadArgs(emptyMap()) }
        assertFailsWith<AccountsException> { rosterLoadArgs(mapOf("file" to file, "valid-from" to "soon")) }
        assertFailsWith<AccountsException> { CliOptions.parse(args("--file", file, "--business-date", "2027-03-01"), ROSTER_LOAD_FLAGS, ROSTER_LOAD_VALUES) }
    }

    @Test
    fun bootstrapAdminOptionsBecomeTheCommandsArguments() {
        val dry = bootstrapAdminArgs(CliOptions.parse(args("--username", "owner.admin", "--full-name", "Invented Owner", "--dry-run"), BOOTSTRAP_ADMIN_FLAGS, BOOTSTRAP_ADMIN_VALUES))
        assertTrue(dry.dryRun)
        assertNull(dry.out)
        assertNull(dry.email)
        assertEquals(listOf("owner.admin", "Invented Owner"), listOf(dry.username, dry.fullName))
        val a = bootstrapAdminArgs(mapOf("username" to "owner.admin", "full-name" to "Invented Owner", "email" to "owner@invented.example", "out" to "admin.csv"))
        assertFalse(a.dryRun)
        assertEquals("admin.csv", a.out.toString())
        assertFailsWith<AccountsException> { bootstrapAdminArgs(mapOf("username" to "owner.admin", "full-name" to "Invented Owner")) }       // an apply needs --out
        assertFailsWith<AccountsException> { bootstrapAdminArgs(mapOf("full-name" to "Invented Owner", "dry-run" to "true")) }
        assertFailsWith<AccountsException> { bootstrapAdminArgs(mapOf("username" to "owner.admin", "dry-run" to "true")) }
        // There is no way to pass a password or a role on the command line.
        for (extra in listOf("--password", "--role", "--ttl-hours")) {
            assertFailsWith<AccountsException> { CliOptions.parse(args("--username", "owner.admin", extra, "x"), BOOTSTRAP_ADMIN_FLAGS, BOOTSTRAP_ADMIN_VALUES) }
        }
        assertFalse(a.toString().contains("owner"), "the arguments do not print the person")
        assertFalse(a.reissue)
        // The reissue mode needs the username only (it changes neither the name nor the address).
        val re = bootstrapAdminArgs(CliOptions.parse(args("--username", "owner.admin", "--reissue-expired", "--out", "again.csv"), BOOTSTRAP_ADMIN_FLAGS, BOOTSTRAP_ADMIN_VALUES))
        assertTrue(re.reissue)
        assertEquals("again.csv", re.out.toString())
        assertFailsWith<AccountsException> { bootstrapAdminArgs(mapOf("reissue-expired" to "true", "dry-run" to "true")) }                  // the username is always required
    }

    @Test
    fun firstPasswordOptionsKnowTheDirectoryInterface() {
        val o = firstPasswordOptions(
            args("--env", "prod", "--allow-prod", "--db-host", "h", "--roles", "SR,DMO", "--out-dir", "d", "--split", "territory", "--ttl-days", "14", "--confirm", "abc", "--reissue-expired"),
        )
        assertEquals(listOf("d", "territory", "14", "abc", "true"), listOf(o["out-dir"], o["split"], o["ttl-days"], o["confirm"], o["reissue-expired"]))
        assertEquals(FirstPasswordBatch.Split.ROLE, split(null), "the default")
        assertEquals(FirstPasswordBatch.Split.NONE, split("none"))
        assertEquals(FirstPasswordBatch.Split.TERRITORY, split(" Territory "))
        assertFailsWith<FirstPasswordBatch.BatchException> { split("zone") }
        assertFailsWith<FirstPasswordBatch.BatchException> { firstPasswordOptions(args("--password", "x")) }
        // The same target options as the other account tools (AccountsTarget): dev needs the rehearsal statement.
        assertEquals("true", firstPasswordOptions(args("--env", "dev", "--synthetic-rehearsal", "--db-host", "h", "--dry-run"))["synthetic-rehearsal"])
        // The single-file interface keeps working as the cutover runbook wrote it.
        assertEquals("p.csv", firstPasswordOptions(args("--env", "dev", "--db-host", "h", "--roles", "SR,AMO,TSO", "--pilot-only", "--out", "p.csv"))["out"])
    }
}
