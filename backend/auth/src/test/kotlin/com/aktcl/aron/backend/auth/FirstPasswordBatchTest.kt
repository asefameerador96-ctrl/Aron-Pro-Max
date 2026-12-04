package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.contract.Role
import io.mockk.every
import io.mockk.spyk
import java.io.ByteArrayOutputStream
import java.io.PrintStream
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

    /** D-REAL-ACCOUNTS-08 changed this on purpose: portal roles are served now; SUPERADMIN (the bootstrap), TOP (retired) and an empty set are refused. */
    @Test
    fun superadminTopAndAnEmptySetAreRefused() = env().use { e ->
        for (bad in listOf(setOf(Role.SUPERADMIN), setOf(Role.SR, Role.TOP), emptySet())) {
            assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).run(bad, false, null, true, null, "test") }
            assertFailsWith<FirstPasswordBatch.BatchException> { FirstPasswordBatch(e.db).issue(FirstPasswordBatch.Request(roles = bad, dryRun = true)) }
        }
        assertEquals(1, FirstPasswordBatch(e.db).run(setOf(Role.DMO), false, null, true, null, "test").eligible, "a portal role is counted")
        assertEquals("<null>", hashOf(e, "dmofake1"))
    }

    // ---- the directory interface (D-REAL-ACCOUNTS-08) ---------------------------------------------------------------------------------------

    private val t0: Instant = Instant.parse("2027-01-10T04:00:00Z")
    private val all = setOf(Role.SR, Role.AMO, Role.TSO, Role.DMO)

    private fun batch(e: Env, at: Instant = t0) = FirstPasswordBatch(e.db, clock = AronClock { at })
    private fun outDir(e: Env, name: String = "out"): Path = Files.createDirectory(e.dir.resolve(name))

    /** Dry run, then the apply with the token the dry run named. */
    private fun issue(e: Env, req: FirstPasswordBatch.Request, at: Instant = t0): FirstPasswordBatch.Report {
        val token = batch(e, at).issue(req.copy(dryRun = true, outDir = null)).confirmToken
        return batch(e, at).issue(req.copy(confirm = token))
    }

    private fun cells(p: Path): List<List<String>> = Files.readAllLines(p).drop(1).filter { it.isNotBlank() }.map { it.split(',') }

    @Test
    fun everyRoleGetsItsOwnFileItsLengthAndAnExpiry() = env().use { e ->
        val dir = outDir(e)
        val r = issue(e, FirstPasswordBatch.Request(roles = all, dryRun = false, outDir = dir))
        assertEquals(6, r.written)
        assertEquals(listOf("AMO.csv", "DMO.csv", "SR.csv", "TSO.csv"), r.files.map { dir.relativize(it).toString() }.sorted())
        assertNull(r.file)
        assertEquals(t0.plusSeconds(30L * 86_400), r.expiresAt, "30 days by default")
        val hasher = PasswordHasher()
        for (f in r.files) {
            assertEquals("username,password,role,zone_code,territory_code", Files.readAllLines(f).first())
            if (Files.getFileStore(f).supportsFileAttributeView("posix")) assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)))
            for (c in cells(f)) {
                assertEquals(5, c.size)
                val field = c[2] in setOf("SR", "AMO", "TSO")
                assertEquals(if (field) FirstPasswordBatch.LENGTH else FirstPasswordBatch.PORTAL_LENGTH, c[1].length, "10 for SR, AMO and TSO, 14 for the portal roles")
                assertEquals(f.fileName.toString(), "${c[2]}.csv")
                assertTrue(hasher.verify(hashOf(e, c[0]), c[1]))
                assertEquals("true", e.scalar("SELECT must_change_password FROM app.app_user WHERE username = '${c[0]}'"))
                assertEquals(r.expiresAt, Instant.parse(e.scalar("SELECT to_char(temp_password_expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM app.app_user WHERE username = '${c[0]}'")))
            }
        }
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch' AND action = 'first_passwords.issue' AND after ->> 'issued' = '6'"))
        // The plaintext is in the files and nowhere else.
        val passwords = r.files.flatMap { cells(it) }.map { it[1] }
        for (pw in passwords) {
            assertFalse(pw in r.toString())
            assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log a WHERE a::text LIKE '%$pw%'"))
        }
    }

    @Test
    fun anApplyNeedsTheTokenOfTheDryRunItRepeats() = env().use { e ->
        val req = FirstPasswordBatch.Request(roles = all, dryRun = false, outDir = outDir(e))
        val dry = batch(e).issue(req.copy(dryRun = true, outDir = null))
        assertEquals(6, dry.eligible)
        assertEquals(64, dry.confirmToken?.length)
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(req) }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(req.copy(confirm = "0".repeat(64))) }
        // The token of another request (other roles, another split, another lifetime) is not the token of this one.
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(req.copy(roles = setOf(Role.SR), confirm = dry.confirmToken)) }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(req.copy(split = FirstPasswordBatch.Split.TERRITORY, confirm = dry.confirmToken)) }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(req.copy(ttlDays = 7, confirm = dry.confirmToken)) }
        // The accounts changed since the dry run: the operator must look again.
        e.sql("INSERT INTO app.app_user (username, full_name, role, status) VALUES ('srlate01', 'Fake Late SR', 'SR', 'active')")
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(req.copy(confirm = dry.confirmToken)) }
        assertEquals("7", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NULL AND status = 'active' AND role IN ('SR','AMO','TSO','DMO')"), "nothing was issued by a refused run")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'"))
        assertEquals(7, issue(e, req).written)
    }

    @Test
    fun aSplitByTerritoryPutsEveryAccountUnderItsRoleAndTerritory() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.wing (code, name) VALUES ('WX', 'Wing X');
            INSERT INTO app.division (code, name, wing_id) SELECT 'DX', 'Div X', id FROM app.wing WHERE code = 'WX';
            INSERT INTO app.territory (code, name, division_id) SELECT t.c, t.c, d.id FROM (VALUES ('TA'), ('TB')) t(c), app.division d WHERE d.code = 'DX';
            INSERT INTO app.zone (code, name, territory_id) SELECT z.c, z.c, t.id FROM (VALUES ('ZA', 'TA'), ('ZB', 'TB')) z(c, tc) JOIN app.territory t ON t.code = z.tc;
            UPDATE app.app_user SET home_zone_id = (SELECT id FROM app.zone WHERE code = 'ZA') WHERE username IN ('srfake01', 'amofake1');
            UPDATE app.app_user SET home_zone_id = (SELECT id FROM app.zone WHERE code = 'ZB') WHERE username = 'srfake02';
            INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from) SELECT u.id, 'territory', t.id, DATE '2027-01-01' FROM app.app_user u, app.territory t WHERE u.username = 'tsofake1' AND t.code = 'TB';
            """.trimIndent(),
        )
        val dir = outDir(e)
        val r = issue(e, FirstPasswordBatch.Request(roles = all, dryRun = false, outDir = dir, split = FirstPasswordBatch.Split.TERRITORY))
        val files = r.files.map { dir.relativize(it).toString().replace('\\', '/') }.sorted()
        assertEquals(listOf("AMO/TA.csv", "DMO/_unplaced.csv", "SR/TA.csv", "SR/TB.csv", "SR/_unplaced.csv", "TSO/TB.csv"), files)
        assertEquals(listOf(listOf("srfake01", "SR", "ZA", "TA")), cells(dir.resolve("SR/TA.csv")).map { listOf(it[0], it[2], it[3], it[4]) })
        assertEquals(listOf(listOf("tsofake1", "TSO", "", "TB")), cells(dir.resolve("TSO/TB.csv")).map { listOf(it[0], it[2], it[3], it[4]) }, "a TSO is placed by its one open territory scope")
        assertEquals(listOf("srfake03"), cells(dir.resolve("SR/_unplaced.csv")).map { it[0] })

        // A wave by territory now also finds the TSO of that territory.
        val wave = batch(e).issue(FirstPasswordBatch.Request(roles = all, dryRun = true, territoryCodes = setOf("TB")))
        assertEquals(0, wave.eligible, "everybody in TB has a password now")
        assertEquals(2, wave.byRole.sumOf { it.total }, "srfake02 and tsofake1 are the accounts of TB")
    }

    @Test
    fun aCodeThatIsNotAPlainWordNeverBecomesAPath() {
        assertEquals("TA-1_x", FirstPasswordBatch.safeCode("TA-1_x"))
        for (bad in listOf("../x", "a/b", "a\\b", "a b", "a,b", "=cmd", "", "x".repeat(61))) assertEquals("", FirstPasswordBatch.safeCode(bad))
        assertEquals("", FirstPasswordBatch.safeCode(null))
    }

    @Test
    fun theHookRunsBeforeTheCommitAndItsFailureRollsEverythingBack() = env().use { e ->
        val dir = outDir(e)
        var seen = emptyList<Path>()
        var committedWhenTheHookRan = "?"
        val r = issue(
            e,
            FirstPasswordBatch.Request(roles = all, dryRun = false, outDir = dir, afterFilesWritten = { files ->
                seen = files
                assertTrue(files.all { Files.size(it) > 0 }, "the files are on disk when the hook runs")
                // Another connection still sees no password: the transaction has not committed.
                committedWhenTheHookRan = e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NOT NULL AND username LIKE '%fake%'")
            }),
        )
        assertEquals(r.files, seen)
        assertEquals("0", committedWhenTheHookRan)
        assertEquals("6", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NOT NULL AND username LIKE '%fake%'"))

        // A failing hook (the upload did not work): nothing is committed and no password file survives.
        e.sql("UPDATE app.app_user SET password_hash = NULL, temp_password_expires_at = NULL WHERE username LIKE '%fake%'")
        val audits = e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'")
        val dir2 = outDir(e, "out2")
        val req = FirstPasswordBatch.Request(roles = all, dryRun = false, outDir = dir2, split = FirstPasswordBatch.Split.TERRITORY, afterFilesWritten = { throw IllegalStateException("upload failed") })
        assertFailsWith<IllegalStateException> { issue(e, req) }
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NOT NULL AND username LIKE '%fake%'"), "rolled back")
        assertEquals(audits, e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'"))
        assertEquals(0, Files.walk(dir2).use { s -> s.filter { Files.isRegularFile(it) }.count() }.toInt(), "the files are deleted")
        assertEquals(1, Files.walk(dir2).use { s -> s.count() }.toInt(), "and so are the role directories the run made")
    }

    @Test
    fun theOutputDirectoryMustExistBeEmptyAndOutsideAGitWorkingTree() = env().use { e ->
        val base = FirstPasswordBatch.Request(roles = all, dryRun = false)
        val token = batch(e).issue(base.copy(dryRun = true)).confirmToken
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(base.copy(confirm = token)) }                                        // no directory
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(base.copy(confirm = token, outDir = e.dir.resolve("missing"))) }
        val used = outDir(e, "used").also { Files.writeString(it.resolve("something.txt"), "x") }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(base.copy(confirm = token, outDir = used)) }
        val repo = Files.createDirectories(e.dir.resolve("clone/sub")).also { Files.createDirectory(e.dir.resolve("clone/.git")) }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(base.copy(confirm = token, outDir = repo)) }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(base.copy(dryRun = true, ttlDays = 0)) }
        assertFailsWith<FirstPasswordBatch.BatchException> { batch(e).issue(base.copy(dryRun = true, ttlDays = 91)) }
        assertEquals("6", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NULL AND status = 'active' AND role IN ('SR','AMO','TSO','DMO')"), "nothing changed")
    }

    @Test
    fun anExpiredFirstPasswordIsReissuedOnlyInTheReissueModeAndOnlyIfItWasNeverUsed() = env().use { e ->
        issue(e, FirstPasswordBatch.Request(roles = all, dryRun = false, outDir = outDir(e), ttlDays = 1))
        // srfake02 logged in and chose a password of its own before the expiry.
        e.sql("UPDATE app.app_user SET must_change_password = false, password_changed_at = now(), temp_password_expires_at = NULL WHERE username = 'srfake02'")
        val hashes = listOf("srfake01", "srfake02", "amofake1", "dmofake1", "srhaspw1").associateWith { hashOf(e, it) }
        val reissue = FirstPasswordBatch.Request(roles = all, dryRun = true, reissueExpired = true)

        // Before the expiry nothing is eligible, in either mode.
        assertEquals(0, batch(e, t0.plusSeconds(3600)).issue(reissue).eligible)
        // After it: the normal mode still finds nothing (every account has a password), the reissue mode finds the five unused ones.
        val later = t0.plusSeconds(2L * 86_400)
        assertEquals(0, batch(e, later).issue(reissue.copy(reissueExpired = false)).eligible)
        assertEquals(5, batch(e, later).issue(reissue).eligible)

        val dir = outDir(e, "again")
        val r = issue(e, reissue.copy(dryRun = false, outDir = dir, ttlDays = 3), at = later)
        assertEquals(5, r.written)
        assertEquals(later.plusSeconds(3L * 86_400), r.expiresAt)
        val hasher = PasswordHasher()
        for (c in r.files.flatMap { cells(it) }) {
            assertTrue(hasher.verify(hashOf(e, c[0]), c[1]), "the new password is the one in force")
            assertFalse(hashes[c[0]] == hashOf(e, c[0]))
        }
        assertEquals(hashes.getValue("srfake02"), hashOf(e, "srfake02"), "a password the user chose is never replaced")
        assertEquals(hashes.getValue("srhaspw1"), hashOf(e, "srhaspw1"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch' AND action = 'first_passwords.reissue' AND after ->> 'issued' = '5'"))
        assertEquals(0, batch(e, later).issue(reissue).eligible, "a second reissue finds nothing")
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
        // Never inside CI, whatever else matches (the same refusal as the other account tools).
        assertFailsWith<FirstPasswordBatch.BatchException> { BatchTarget.resolve("dev", "aron-dev-pg.postgres.database.azure.com", false, dev + ("GITHUB_ACTIONS" to "true")) }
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
