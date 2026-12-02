package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.contract.Role
import io.mockk.every
import io.mockk.spyk
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The bulk first-password batch (D-OWNER-CREDENTIALS-01/-02) on a fresh, migrated database with FAKE users only. The environment
 * guard [BatchTarget] is pure and tested below without a database.
 */
class FirstPasswordBatchTest {
    private val roles = setOf(Role.SR, Role.AMO, Role.TSO)

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        val db get() = fresh.db
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    /** Five eligible fake accounts (two SR, one pilot; one AMO; one TSO; plus a third SR), and the ones the batch must leave alone. */
    private fun env(): Env {
        val e = Env(FreshDb.create(), Files.createTempDirectory("aron-fpb-"))
        e.sql(
            """
            INSERT INTO app.app_user (username, full_name, role, status, pilot) VALUES
              ('srfake01', 'Fake SR One', 'SR', 'active', true),
              ('srfake02', 'Fake SR Two', 'SR', 'active', false),
              ('srfake03', 'Fake SR Three', 'SR', 'active', false),
              ('amofake1', 'Fake AMO', 'AMO', 'active', true),
              ('tsofake1', 'Fake TSO', 'TSO', 'active', true),
              ('srdisab1', 'Fake Disabled SR', 'SR', 'disabled', false),
              ('dmofake1', 'Fake DMO', 'DMO', 'active', false);
            INSERT INTO app.app_user (username, full_name, role, status, pilot, password_hash, must_change_password, password_changed_at)
              VALUES ('srhaspw1', 'Fake SR With Password', 'SR', 'active', false, '${PasswordHasher().hash("Already-Set-Pass9")}', false, now());
            """.trimIndent(),
        )
        return e
    }

    private fun readFile(p: Path): List<Pair<String, String>> = Files.readAllLines(p).drop(1).filter { it.isNotBlank() }.map { l -> l.substringBefore(',') to l.substringAfter(',') }
    private fun hashOf(e: Env, user: String) = e.scalar("SELECT coalesce(password_hash, '<null>') FROM app.app_user WHERE username = '$user'")

    @Test
    fun aDryRunCountsAndChangesNothing() = env().use { e ->
        val before = e.scalar("SELECT md5(string_agg(coalesce(password_hash, '') || must_change_password::text, ',' ORDER BY id)) FROM app.app_user")
        val r = FirstPasswordBatch(e.db).run(roles, pilotOnly = false, limit = null, dryRun = true, outFile = null, reason = "test")
        assertTrue(r.dryRun)
        assertEquals(5, r.eligible, "srfake01..03, amofake1, tsofake1")
        assertEquals(5, r.selected)
        assertEquals(0, r.written)
        assertNull(r.file)
        val sr = r.byRole.single { it.role == "SR" }
        assertEquals(listOf(5, 1, 1, 3), listOf(sr.total, sr.withPassword, sr.disabled, sr.eligible), "SR: 3 eligible + 1 with password + 1 disabled")
        assertEquals(before, e.scalar("SELECT md5(string_agg(coalesce(password_hash, '') || must_change_password::text, ',' ORDER BY id)) FROM app.app_user"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'"))
    }

    @Test
    fun itIssuesOneOneTimePasswordPerEligibleFieldAccountAndTouchesNothingElse() = env().use { e ->
        val out = e.dir.resolve("passwords.csv")
        val untouched = listOf("srdisab1", "dmofake1", "srhaspw1").associateWith { hashOf(e, it) }
        val r = FirstPasswordBatch(e.db).run(roles, pilotOnly = false, limit = null, dryRun = false, outFile = out, reason = "test")
        assertEquals(5, r.written)
        assertEquals(0, r.skippedChangedMeanwhile)
        val rows = readFile(out)
        assertEquals(setOf("srfake01", "srfake02", "srfake03", "amofake1", "tsofake1"), rows.map { it.first }.toSet())
        assertEquals(5, rows.map { it.second }.toSet().size, "every account has its own password")
        val hasher = PasswordHasher()
        for ((user, pw) in rows) {
            assertEquals(FirstPasswordBatch.LENGTH, pw.length)
            assertTrue(pw.all { it in FirstPasswordBatch.ALPHABET }, "no look-alike characters")
            assertTrue(pw.any { it.isUpperCase() } && pw.any { it.isLowerCase() } && pw.any { it.isDigit() })
            assertTrue(hasher.verify(hashOf(e, user), pw), "the stored hash verifies the issued password")
            assertEquals("true", e.scalar("SELECT must_change_password FROM app.app_user WHERE username = '$user'"), "the one-time password must be changed at first login")
            assertEquals("true", e.scalar("SELECT (password_changed_at IS NULL) FROM app.app_user WHERE username = '$user'"))
        }
        untouched.forEach { (u, h) -> assertEquals(h, hashOf(e, u), "$u is left alone") }
        assertEquals("false", e.scalar("SELECT must_change_password FROM app.app_user WHERE username = 'srhaspw1'"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch' AND action = 'first_passwords.issue'"))
    }

    @Test
    fun thePlaintextIsInTheFileAndNowhereElse() = env().use { e ->
        val out = e.dir.resolve("passwords.csv")
        val captured = ByteArrayOutputStream(); val prevOut = System.out; val prevErr = System.err
        val r = try {
            System.setOut(PrintStream(captured)); System.setErr(PrintStream(captured))
            FirstPasswordBatch(e.db).run(roles, pilotOnly = false, limit = null, dryRun = false, outFile = out, reason = "test")
        } finally { System.setOut(prevOut); System.setErr(prevErr) }
        val passwords = readFile(out).map { it.second }
        assertEquals(5, passwords.size)
        val seen = captured.toString() + r.toString()
        for (pw in passwords) {
            assertFalse(pw in seen, "not in the report, stdout or stderr")
            assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log a WHERE a::text LIKE '%$pw%'"), "not in the audit log")
            assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user u WHERE u::text LIKE '%$pw%'"), "not in any column of the user row (only its hash)")
        }
    }

    @Test
    fun theFileIsNewAndOwnerOnly() = env().use { e ->
        val out = e.dir.resolve("passwords.csv")
        FirstPasswordBatch(e.db).run(roles, false, null, false, out, "test")
        if (Files.getFileStore(out).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(out)))
        }
        // It is never overwritten, and the refusal comes before anything is hashed or changed.
        e.sql("UPDATE app.app_user SET password_hash = NULL, must_change_password = true WHERE username = 'srfake01'")
        val bytes = Files.readAllBytes(out)
        assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).run(roles, false, null, false, out, "test") }
        assertTrue(bytes.contentEquals(Files.readAllBytes(out)))
        assertEquals("<null>", hashOf(e, "srfake01"))
    }

    @Test
    fun aSecondRunFindsNothingAndRegeneratesNothing() = env().use { e ->
        FirstPasswordBatch(e.db).run(roles, false, null, false, e.dir.resolve("one.csv"), "test")
        val hashes = listOf("srfake01", "srfake02", "amofake1").associateWith { hashOf(e, it) }
        val second = e.dir.resolve("two.csv")
        val r = FirstPasswordBatch(e.db).run(roles, false, null, false, second, "test")
        assertEquals(0, r.eligible)
        assertEquals(0, r.written)
        assertFalse(Files.exists(second), "no file when there is nothing to issue")
        hashes.forEach { (u, h) -> assertEquals(h, hashOf(e, u)) }
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'"))
    }

    @Test
    fun pilotOnlyAndLimitNarrowTheRun() = env().use { e ->
        val pilot = FirstPasswordBatch(e.db).run(roles, pilotOnly = true, limit = null, dryRun = true, outFile = null, reason = "test")
        assertEquals(3, pilot.eligible, "srfake01, amofake1, tsofake1 are the pilot accounts")
        val r = FirstPasswordBatch(e.db).run(setOf(Role.SR), pilotOnly = false, limit = 2, dryRun = false, outFile = e.dir.resolve("some.csv"), reason = "test")
        assertEquals(3, r.eligible)
        assertEquals(2, r.selected)
        assertEquals(2, r.written)
        assertEquals("1", e.scalar("SELECT count(*) FROM app.app_user WHERE role = 'SR' AND password_hash IS NULL AND status = 'active'"), "one SR is left for the next run")
        assertEquals("<null>", hashOf(e, "amofake1"), "roles not selected are untouched")
    }

    @Test
    fun aWaveIsOneOrMoreTerritoriesAndAnAccountWithNoHomeZoneIsLeftOut() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.wing (code, name) VALUES ('WX', 'Wing X');
            INSERT INTO app.division (code, name, wing_id) SELECT 'DX', 'Div X', id FROM app.wing WHERE code = 'WX';
            INSERT INTO app.territory (code, name, division_id) SELECT t.c, t.c, d.id FROM (VALUES ('TA'), ('TB')) t(c), app.division d WHERE d.code = 'DX';
            INSERT INTO app.zone (code, name, territory_id) SELECT z.c, z.c, t.id FROM (VALUES ('ZA', 'TA'), ('ZB', 'TB')) z(c, tc) JOIN app.territory t ON t.code = z.tc;
            UPDATE app.app_user SET home_zone_id = (SELECT id FROM app.zone WHERE code = 'ZA') WHERE username IN ('srfake01', 'amofake1');
            UPDATE app.app_user SET home_zone_id = (SELECT id FROM app.zone WHERE code = 'ZB') WHERE username = 'srfake02';
            """.trimIndent(),
        )
        val wave1 = FirstPasswordBatch(e.db).run(roles, false, null, true, null, "test", territoryCodes = setOf("TA"))
        assertEquals(2, wave1.eligible, "srfake01 and amofake1 are in TA")
        val out = e.dir.resolve("wave1.csv")
        FirstPasswordBatch(e.db).run(roles, false, null, false, out, "test", territoryCodes = setOf("TA"))
        assertEquals(setOf("srfake01", "amofake1"), readFile(out).map { it.first }.toSet())
        assertEquals("<null>", hashOf(e, "srfake02"), "another territory waits for its own wave")
        assertEquals("<null>", hashOf(e, "srfake03"), "no home zone: left out")
        assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).run(roles, false, null, true, null, "test", territoryCodes = emptySet()) }
    }

    @Test
    fun portalRolesAreRefused() = env().use { e ->
        for (bad in listOf(setOf(Role.DMO), setOf(Role.SR, Role.ADMIN), emptySet())) {
            assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).run(bad, false, null, true, null, "test") }
        }
        assertEquals("<null>", hashOf(e, "dmofake1"))
    }

    @Test
    fun theOutputMustBeOutsideAGitWorkingTreeAndInAnExistingDirectory() = env().use { e ->
        val repo = Files.createDirectories(e.dir.resolve("clone/sub"))
        Files.createDirectory(e.dir.resolve("clone/.git"))
        assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).run(roles, false, null, false, repo.resolve("p.csv"), "test") }
        assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).run(roles, false, null, false, e.dir.resolve("missing/p.csv"), "test") }
        assertFailsWith<IllegalArgumentException> { FirstPasswordBatch(e.db).run(roles, false, null, false, null, "test") }
        assertEquals("5", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NULL AND status = 'active' AND role IN ('SR','AMO','TSO')"), "nothing changed")
    }

    @Test
    fun ifTheFileCannotBeWrittenNothingIsCommitted() = env().use { e ->
        val sub = Files.createDirectory(e.dir.resolve("gone"))
        val out = sub.resolve("p.csv")
        // The directory disappears after the guard passed and while the passwords are hashed: the file write then fails.
        val hasher = spyk(PasswordHasher())
        every { hasher.hash(any()) } answers { sub.toFile().deleteRecursively(); callOriginal() }
        assertFailsWith<Exception> { FirstPasswordBatch(e.db, hasher).run(roles, false, null, false, out, "test") }
        assertEquals("5", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NULL AND status = 'active' AND role IN ('SR','AMO','TSO')"), "no hash was committed")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'"))
        assertFalse(Files.exists(out))
    }

    // ---- the environment guard (no database) ------------------------------------------------------------------------

    private val dev = mapOf("ARON_ENV" to "dev", "ARON_DB_URL" to "jdbc:postgresql://aron-dev-pg.postgres.database.azure.com:5432/aron?sslmode=require")

    @Test
    fun theTargetMustBeNamedTwiceAndMatchTheProcessEnvironment() {
        val ok = BatchTarget.resolve("dev", "aron-dev-pg.postgres.database.azure.com", false, dev)
        assertEquals("dev", ok.env)
        assertEquals("aron-dev-pg.postgres.database.azure.com", ok.dbHost)
        fun refused(env: String?, host: String?, prodOk: Boolean, process: Map<String, String>) =
            assertFailsWith<FirstPasswordBatch.BatchException> { BatchTarget.resolve(env, host, prodOk, process) }
        refused(null, "aron-dev-pg.postgres.database.azure.com", false, dev)               // no --env
        refused("dev", null, false, dev)                                                   // no --db-host
        refused("", "x", false, dev)
        refused("staging", "aron-dev-pg.postgres.database.azure.com", false, dev)          // not an environment of this system
        refused("prod", "aron-dev-pg.postgres.database.azure.com", true, dev)              // --env prod against a dev process
        refused("dev", "aron-dev-pg.postgres.database.azure.com", false, dev - "ARON_ENV") // the server's default "dev" is not assumed
        refused("dev", "aron-dev-pg.postgres.database.azure.com", false, dev - "ARON_DB_URL") // no localhost fallback
        refused("dev", "some-other-host", false, dev)                                      // another database server
        refused("dev", "localhost", false, dev + ("ARON_DB_URL" to "jdbc:mysql://localhost/aron"))
    }

    @Test
    fun prodNeedsAnExplicitAllow() {
        val prod = mapOf("ARON_ENV" to "prod", "ARON_DB_URL" to "jdbc:postgresql://final-pg.example:5432/aron")
        assertFailsWith<FirstPasswordBatch.BatchException> { BatchTarget.resolve("prod", "final-pg.example", false, prod) }
        assertEquals("prod", BatchTarget.resolve("PROD", "FINAL-PG.example", true, prod).env)
    }

    @Test
    fun theHostIsReadFromAJdbcUrl() {
        assertEquals("h.example", BatchTarget.hostOf("jdbc:postgresql://h.example/aron"))
        assertEquals("h.example", BatchTarget.hostOf("jdbc:postgresql://h.example:6432/aron?sslmode=require"))
        assertEquals("h.example", BatchTarget.hostOf("jdbc:postgresql://user:pw@h.example/aron"))
        assertEquals("h.example", BatchTarget.hostOf("jdbc:postgresql://h.example?ssl=true"))
        assertNull(BatchTarget.hostOf("postgres://h.example/aron"))
        assertNull(BatchTarget.hostOf(""))
    }
}
