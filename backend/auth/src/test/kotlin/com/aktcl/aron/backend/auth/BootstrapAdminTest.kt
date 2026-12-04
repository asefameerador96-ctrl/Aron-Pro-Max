package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.FreshDb
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The first SUPERADMIN (D-REAL-ACCOUNTS-06) on a fresh, migrated database with an INVENTED person. */
class BootstrapAdminTest {
    private val t0: Instant = Instant.parse("2027-01-10T04:00:00Z")

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        val db get() = fresh.db
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun env() = Env(FreshDb.create(), Files.createTempDirectory("aron-boot-"))
    private fun boot(e: Env) = BootstrapAdmin(e.db, clock = AronClock { t0 })
    private fun args(e: Env, username: String = "owner.admin", out: Path? = e.dir.resolve("admin.csv"), dryRun: Boolean = false, hook: ((List<Path>) -> Unit)? = null) =
        BootstrapAdmin.Args(username = username, fullName = "Invented Owner", email = "owner@invented.example", out = out, dryRun = dryRun, afterFileWritten = hook)

    private fun users(e: Env) = e.scalar("SELECT count(*) FROM app.app_user")

    @Test
    fun itCreatesTheFirstSuperadminWithATemporaryPasswordThatMustBeChanged() = env().use { e ->
        val out = e.dir.resolve("admin.csv")
        val r = boot(e).run(args(e, out = out))
        assertFalse(r.dryRun)
        assertEquals(1, r.created)
        assertEquals(t0.plusSeconds(24 * 3600), r.expiresAt, "cfg.auth.temp_password_ttl_h: 24 hours")
        assertEquals(out, r.file)
        val lines = Files.readAllLines(out)
        assertEquals("username,password", lines[0])
        val user = lines[1].substringBefore(',')
        val pw = lines[1].substringAfter(',')
        assertEquals("owner.admin", user)
        assertEquals(BootstrapAdmin.LENGTH, pw.length)
        assertTrue(pw.all { it in FirstPasswordBatch.ALPHABET } && pw.any { it.isUpperCase() } && pw.any { it.isLowerCase() } && pw.any { it.isDigit() })
        if (Files.getFileStore(out).supportsFileAttributeView("posix")) assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(out)))
        assertTrue(PasswordHasher().verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'owner.admin'"), pw))
        assertEquals(
            "SUPERADMIN|active|true|false|true|true",
            e.scalar(
                "SELECT concat_ws('|', role, status, must_change_password::text, mfa_enabled::text, (password_changed_at IS NULL)::text, " +
                    "(temp_password_expires_at = TIMESTAMPTZ '${r.expiresAt}')::text) FROM app.app_user WHERE username = 'owner.admin'",
            ),
        )
        val id = e.scalar("SELECT id FROM app.app_user WHERE username = 'owner.admin'")
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'user.bootstrap_superadmin' AND via = 'job' AND entity = 'app_user' AND entity_id = '$id'"))
        // Neither the password nor the person is in the result or the audit row.
        val audit = e.scalar("SELECT string_agg(a::text, ' ') FROM app.audit_log a WHERE action = 'user.bootstrap_superadmin'")
        for (secret in listOf(pw, "Invented Owner", "owner@invented.example")) {
            assertFalse(secret in audit)
            assertFalse(secret in r.toString())
        }
        assertFalse(pw in e.scalar("SELECT u::text FROM app.app_user u WHERE username = 'owner.admin'"), "only the hash is stored")
    }

    @Test
    fun itRunsOnceAndThenRefusesForEver() = env().use { e ->
        boot(e).run(args(e))
        val n = users(e)
        assertFailsWith<FirstPasswordBatch.BatchException> { boot(e).run(args(e, username = "second.admin", out = e.dir.resolve("b.csv"))) }
        assertFailsWith<FirstPasswordBatch.BatchException> { boot(e).run(args(e, username = "second.admin", out = null, dryRun = true)) }
        // A disabled SUPERADMIN still counts: an old administrator is not replaced from a command line.
        e.sql("UPDATE app.app_user SET status = 'disabled', disabled_at = now() WHERE username = 'owner.admin'")
        assertFailsWith<FirstPasswordBatch.BatchException> { boot(e).run(args(e, username = "second.admin", out = e.dir.resolve("c.csv"))) }
        assertEquals(n, users(e))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'user.bootstrap_superadmin'"))
        for (f in listOf("b.csv", "c.csv")) assertFalse(Files.exists(e.dir.resolve(f)), "a refused run writes no file")
    }

    /** Even when no SUPERADMIN row is left, the audit row of the first bootstrap refuses a second one. */
    @Test
    fun anAuditRowOfAnEarlierBootstrapRefusesEvenWithoutAnAdministrator() = env().use { e ->
        e.db.jdbi.useTransaction<Exception> { h -> AuditLog.write(h, null, "app_user", "0", BootstrapAdmin.ACTION, null, null, "an earlier bootstrap", null, via = "job") }
        assertFailsWith<FirstPasswordBatch.BatchException> { boot(e).run(args(e)) }
        assertFailsWith<FirstPasswordBatch.BatchException> { boot(e).run(args(e, out = null, dryRun = true)) }
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'owner.admin'"))
        assertFalse(Files.exists(e.dir.resolve("admin.csv")))
    }

    @Test
    fun theBuiltInSystemAccountIsNotAnAdministratorAndADryRunChangesNothing() = env().use { e ->
        assertEquals("1", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'aron.system' AND role = 'SUPERADMIN'"), "the migrations make this disabled account")
        val n = users(e)
        val r = boot(e).run(args(e, out = null, dryRun = true))
        assertTrue(r.dryRun)
        assertEquals(1, r.created, "what an apply would create")
        assertNull(r.file)
        assertEquals(n, users(e))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'user.bootstrap_superadmin'"))
        assertEquals(1, boot(e).run(args(e)).created, "a dry run does not use up the one bootstrap")
    }

    @Test
    fun badInputIsRefusedBeforeAnythingIsWritten() = env().use { e ->
        val n = users(e)
        fun refused(a: BootstrapAdmin.Args) { assertFailsWith<FirstPasswordBatch.BatchException> { boot(e).run(a) } }
        for (u in listOf("ab", "1admin", "Owner.Admin", "owner admin", "owner,admin", "aron.system", "x".repeat(41))) refused(args(e, username = u))
        refused(args(e).copy(fullName = " "))
        refused(args(e).copy(fullName = "x".repeat(121)))
        refused(args(e).copy(email = "not-an-address"))
        refused(args(e).copy(ttlHours = 0))
        refused(args(e, out = null))                                                    // an apply needs a file
        refused(args(e, out = e.dir.resolve("missing/admin.csv")))
        Files.createDirectories(e.dir.resolve("clone/sub"))
        Files.createDirectory(e.dir.resolve("clone/.git"))
        refused(args(e, out = e.dir.resolve("clone/sub/admin.csv")))                    // inside a git working tree
        val existing = Files.writeString(e.dir.resolve("existing.csv"), "keep")
        refused(args(e, out = existing))                                                // never overwritten
        assertEquals("keep", Files.readString(existing))
        // A username that another account holds, in any letter case.
        e.sql("INSERT INTO app.app_user (username, full_name, role, status) VALUES ('Taken.Name', 'Somebody', 'DMO', 'active')")
        refused(args(e, username = "taken.name"))
        assertEquals((n.toInt() + 1).toString(), users(e))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'user.bootstrap_superadmin'"))
        assertFalse(Files.exists(e.dir.resolve("admin.csv")))
    }

    @Test
    fun theHookRunsBeforeTheCommitAndItsFailureLeavesNoAccountAndNoFile() = env().use { e ->
        val out = e.dir.resolve("admin.csv")
        assertFailsWith<IllegalStateException> { boot(e).run(args(e, out = out, hook = { throw IllegalStateException("upload failed") })) }
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'owner.admin'"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'user.bootstrap_superadmin'"))
        assertFalse(Files.exists(out), "a password that is not in force does not survive")

        var committedWhenTheHookRan = "?"
        var seen = emptyList<Path>()
        boot(e).run(args(e, out = out, hook = { files ->
            seen = files
            committedWhenTheHookRan = e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'owner.admin'")
        }))
        assertEquals(listOf(out), seen)
        assertEquals("0", committedWhenTheHookRan, "another connection does not see the account yet: the hook runs before the commit")
        assertEquals("1", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'owner.admin'"))
    }
}
