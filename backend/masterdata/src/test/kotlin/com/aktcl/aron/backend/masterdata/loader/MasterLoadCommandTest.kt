package com.aktcl.aron.backend.masterdata.loader

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Settings
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The command around the master-data loader (D-REAL-ACCOUNTS-03) on SYNTHETIC rows only: dry run by default, apply only with the token of exactly this file and
 * these options, counts only on the way out, one audit row for a real run.
 */
class MasterLoadCommandTest {
    private val devSettings = Settings.load(mapOf("ARON_ROLE" to "migrate", "ARON_ENV" to "dev"))
    private val day: LocalDate = LocalDate.parse("2027-02-01")

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        fun count(sql: String): Int = fresh.db.jdbi.withHandle<Int, Exception> { h -> h.createQuery("SELECT count(*)::int FROM $sql").mapTo(Int::class.javaObjectType).one() }
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun env() = Env(FreshDb.create(), Files.createTempDirectory("aron-mlc-"))

    private fun file(e: Env, rows: Int = 300, seed: Long = 11): Path {
        val (csv, _) = SyntheticMaster.csv(rows, seed = seed)
        return Files.writeString(e.dir.resolve("master-$seed-$rows.csv"), csv)
    }

    /** The command with the loader's synthetic-data switch: the only way it runs outside the final account, and only tests of this module can set it. */
    private fun command(e: Env) = MasterLoadCommand(e.fresh.db, devSettings).also { c -> c.optionsForTests = { o -> o.forTests() } }

    @Test
    fun aDryRunWritesNothingAndPrintsTheToken() = env().use { e ->
        val f = file(e)
        val r = command(e).run(MasterLoadCommand.Args(file = f, businessDate = day))
        assertTrue(r.dryRun)
        assertTrue(r.report.rowsRead > 0)
        assertEquals(0, e.count("app.outlet"))
        assertEquals(0, e.count("app.audit_log WHERE action = 'master_load.run'"), "a dry run writes no audit row")
        assertEquals(64, r.token.length)
        assertTrue(r.render().contains("confirm token: ${r.token}"))
        assertTrue(r.render().contains("DRY RUN"))
    }

    @Test
    fun applyNeedsTheTokenOfThisFileAndTheseOptions() = env().use { e ->
        val f = file(e)
        val token = command(e).run(MasterLoadCommand.Args(file = f, businessDate = day)).token
        // No token, a wrong token, no business date.
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, apply = true, businessDate = day)) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, apply = true, confirm = "0".repeat(64), businessDate = day)) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, apply = true, confirm = token)) }
        // The token of another option set, another date or another file is not the token of this run.
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, apply = true, confirm = token, businessDate = day, coordinatesConfirmed = true)) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, apply = true, confirm = token, businessDate = day.plusDays(1))) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, apply = true, confirm = token, businessDate = day, batchSize = 1_000)) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = file(e, seed = 12), apply = true, confirm = token, businessDate = day)) }
        assertEquals(0, e.count("app.outlet"), "nothing was written by a refused run")

        val r = command(e).run(MasterLoadCommand.Args(file = f, apply = true, confirm = token.uppercase(), businessDate = day))
        assertFalse(r.dryRun)
        assertTrue(e.count("app.outlet") > 0)
        assertEquals(1, e.count("app.audit_log WHERE entity = 'master_load' AND action = 'master_load.run' AND via = 'job' AND entity_id = '${r.runId}'"))
        assertEquals(1, e.count("app.audit_log WHERE action = 'master_load.run' AND after ->> 'file_sha256' = '${r.fileSha256}' AND (after ->> 'rows_read')::bigint = ${r.report.rowsRead}"))
        assertFalse(r.render().contains("confirm token"), "only a dry run prints the token")
    }

    @Test
    fun theOutputIsCountsOnlyAndTheSamplesGoToTheReportFile() = env().use { e ->
        val f = file(e, rows = 400, seed = 5)
        val report = e.dir.resolve("report.txt")
        val r = command(e).run(MasterLoadCommand.Args(file = f, businessDate = day, reportFile = report))
        val csv = Files.readString(f)
        val out = r.render()
        // No cell of the file that is longer than a count can appear in the output: names, codes, phone numbers.
        val cells = csv.lines().drop(1).flatMap { it.split(',') }.map { it.trim() }.filter { it.length >= 6 && !it.all { c -> c.isDigit() || c == '.' || c == '-' || c == ':' || c == ' ' } }.toSet()
        assertTrue(cells.size > 100, "the fixture has names and codes")
        for (c in cells) assertFalse(out.contains(c), "the output carries a value of the file")
        assertFalse(Regex("(^|[^0-9])01[3-9][0-9]{8}([^0-9]|$)").containsMatchIn(out), "the output carries a phone number")
        assertTrue(Files.exists(report), "the loader's full report goes to the file the operator named")
        // The report file is never overwritten.
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, businessDate = day, reportFile = report)) }
        assertEquals(0, e.count("app.outlet"))
    }

    @Test
    fun badArgumentsAreRefusedBeforeTheFileIsRead() = env().use { e ->
        val f = file(e)
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = e.dir.resolve("missing.csv"), businessDate = day)) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, businessDate = day, batchSize = 10)) }
        assertFailsWith<AccountsException> { command(e).run(MasterLoadCommand.Args(file = f, businessDate = day, unassignedOutletStatus = "deleted")) }
        assertEquals(0, e.count("app.outlet"))
    }

    @Test
    fun withoutTheTestSwitchTheLoaderStillRefusesTheTestAccount() = env().use { e ->
        val f = file(e)
        // No CLI can set the synthetic switch: the command as the CLIs build it runs in the final account only.
        assertFailsWith<LoaderException> { MasterLoadCommand(e.fresh.db, devSettings).run(MasterLoadCommand.Args(file = f, businessDate = day)) }
        assertEquals(0, e.count("app.outlet"))
    }

    @Test
    fun theTokenIsStableForTheSameFileAndOptions() {
        val o = LoadOptions(batchSize = 5_000, businessDate = day)
        val sha = "a".repeat(64)
        assertEquals(MasterLoadCommand.token(sha, o), MasterLoadCommand.token(sha, LoadOptions(batchSize = 5_000, businessDate = day)))
        assertFalse(MasterLoadCommand.token(sha, o) == MasterLoadCommand.token("b".repeat(64), o))
    }
}
