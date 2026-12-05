package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.PasswordHasher
import com.aktcl.aron.backend.masterdata.product.PackshotStore
import com.aktcl.aron.backend.masterdata.product.ProductLoader
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The in-VNet runner (D-REAL-ACCOUNTS-09) with in-memory blob containers and INVENTED people on a fresh database: what it accepts, what it prints, when it
 * uploads and what it leaves behind.
 */
class OpsRunnerTest {
    private val t0: Instant = Instant.parse("2027-01-10T04:00:00Z")
    private val shape = Regex("^ops: [a-z][a-z0-9_-]*( [a-z][a-z0-9_-]*=[A-Za-z0-9_.:+-]+)*$")
    private val execution = "ops-test-1"

    /** An invented nonce cell of the bootstrap file (32 hex characters, not a hash of anything). */
    private val nonce = "5e0f".repeat(8)

    /** The two containers in memory. */
    private class FakeBlobs : OpsBlobs {
        val input = HashMap<String, ByteArray>()
        val output = LinkedHashMap<String, ByteArray>()
        val downloads = ArrayList<String>()
        val deleted = ArrayList<String>()
        var beforeUpload: ((String) -> Unit)? = null
        var failDelete = false

        override fun download(name: String, to: Path, maxBytes: Long) {
            downloads += name
            val bytes = input[name] ?: throw NoSuchElementException("no such blob")
            if (bytes.size > maxBytes) throw OpsFailure("input_too_large")
            Files.write(to, bytes)
        }

        override fun upload(name: String, file: Path) {
            beforeUpload?.invoke(name)
            check(name !in output) { "a blob is never overwritten" }
            output[name] = Files.readAllBytes(file)
        }

        override fun delete(name: String) {
            if (failDelete) throw IllegalStateException("delete failed")
            output.remove(name)
            deleted += name
        }

        fun text(name: String) = String(output.getValue(name))
    }

    /** The media container in memory. */
    private class FakeMedia : PackshotStore {
        val blobs = LinkedHashMap<String, ByteArray>()
        var wanted = false
        override fun put(blobPath: String, bytes: ByteArray) { blobs[blobPath] = bytes }
        override fun read(blobPath: String, maxBytes: Long): ByteArray? = blobs[blobPath]
    }

    private class Env(val fresh: FreshDb, val work: Path) : AutoCloseable {
        val blobs = FakeBlobs()
        val media = FakeMedia()
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        override fun close() { fresh.close(); work.toFile().deleteRecursively() }
    }

    private fun env() = Env(FreshDb.create(), Files.createTempDirectory("aron-ops-"))

    /** A rehearsal on the test account: the target is stated by the "infrastructure" (EXPECT_*) and matches what the process is connected to. */
    private val target = mapOf(
        "ARON_ENV" to "dev", "ARON_DB_URL" to "jdbc:postgresql://db.invented.example:5432/aron", "ARON_OPS_EXPECT_ENV" to "dev",
        "ARON_OPS_EXPECT_DB_HOST" to "db.invented.example", "ARON_OPS_SYNTHETIC_REHEARSAL" to "true", "CONTAINER_APP_JOB_EXECUTION_NAME" to "ops-test-1",
    )

    private class Run(val exit: Int, val lines: List<String>) {
        fun value(prefix: String): String = lines.first { it.startsWith(prefix) }.substringAfter(prefix)
    }

    private fun run(e: Env, vars: Map<String, String>, clock: AronClock = AronClock { t0 }, budget: Duration = Duration.ofMinutes(15)): Run {
        val lines = ArrayList<String>()
        val exit = OpsRunner(target + vars, { e.blobs }, { lines += it }, e.work, { _, _ -> OpsDb(e.fresh.db) }, clock = clock, uploadBudget = budget, media = { e.media.wanted = true; e.media }).run()
        // Whatever happened: only lines of the fixed shape, the last one says how it ended, and nothing is left in the work directory.
        for (l in lines) assertTrue(shape.matches(l), "not an ops line of the fixed shape: $l")
        assertEquals("ops: done exit=$exit", lines.last())
        assertFalse(Files.exists(e.work.resolve("tmp/in")), "the downloaded input is deleted")
        assertFalse(Files.exists(e.work.resolve("tmp/out")), "the local outputs are deleted")
        return Run(exit, lines)
    }

    private fun assertNoValue(r: Run, vararg values: String) {
        val text = r.lines.joinToString("\n")
        for (v in values) assertFalse(text.contains(v, ignoreCase = true), "a value of the input or a password is in the output")
    }

    // ---- what it accepts ------------------------------------------------------------------------------------------------------------------------

    @Test
    fun theDeployedValueNoneAndAnUnknownCommandAreRefusedBeforeAnythingIsTouched() = env().use { e ->
        for ((command, code) in listOf("none" to "command_none", "" to "command_none", "drop-everything" to "bad_command", "master-load; rm -rf /" to "bad_command")) {
            val r = run(e, mapOf("ARON_OPS_COMMAND" to command, "ARON_OPS_MODE" to "apply"))
            assertEquals(2, r.exit)
            assertEquals(listOf("ops: refused code=$code", "ops: done exit=2"), r.lines)
        }
        assertEquals(2, run(e, mapOf("ARON_OPS_COMMAND" to "roster-load", "ARON_OPS_MODE" to "really")).exit)
        assertEquals(2, run(e, mapOf("ARON_OPS_COMMAND" to "roster-load")).exit)
        assertTrue(e.blobs.downloads.isEmpty() && e.blobs.output.isEmpty())
    }

    @Test
    fun onlyTheOneBlobOfTheCommandIsEverRead() = env().use { e ->
        e.blobs.input["roster.csv"] = "role,username\n".toByteArray()
        e.blobs.input["secrets.csv"] = "x".toByteArray()
        for (name in listOf("../secrets.csv", "secrets.csv", "master.csv", "roster.csv/../secrets.csv", "https://elsewhere.example/roster.csv")) {
            val r = run(e, mapOf("ARON_OPS_COMMAND" to "roster-load", "ARON_OPS_MODE" to "dry-run", "ARON_OPS_INPUT_BLOB" to name))
            assertEquals(2, r.exit)
            assertTrue("ops: refused code=bad_input_blob" in r.lines)
        }
        // first-passwords reads no blob at all.
        assertTrue("ops: refused code=bad_input_blob" in run(e, mapOf("ARON_OPS_COMMAND" to "first-passwords", "ARON_OPS_MODE" to "dry-run", "ARON_OPS_INPUT_BLOB" to "roster.csv")).lines)
        assertTrue(e.blobs.downloads.isEmpty(), "nothing was downloaded")
        // An execution name that could not be a blob folder is refused as well.
        assertEquals(2, run(e, mapOf("ARON_OPS_COMMAND" to "roster-load", "ARON_OPS_MODE" to "dry-run", "CONTAINER_APP_JOB_EXECUTION_NAME" to "../x")).exit)
    }

    @Test
    fun theTargetIsComparedWithWhatTheInfrastructureStatedAndNeverConfirmsItself() = env().use { e ->
        e.blobs.input["roster.csv"] = "role,username,display_name,scope_kind,scope_codes,status\n".toByteArray()
        val base = mapOf("ARON_OPS_COMMAND" to "roster-load", "ARON_OPS_MODE" to "dry-run")
        fun refused(vars: Map<String, String>, minus: String? = null) {
            val lines = ArrayList<String>()
            val all = (target + base + vars).let { if (minus == null) it else it - minus }
            val exit = OpsRunner(all, { e.blobs }, { lines += it }, e.work, { _, _ -> OpsDb(e.fresh.db) }, clock = AronClock { t0 }).run()
            assertEquals(2, exit, lines.toString())
            assertTrue(lines.any { it.startsWith("ops: refused code=") })
        }
        refused(mapOf("ARON_OPS_EXPECT_DB_HOST" to "another.invented.example"))          // connected to a database the infrastructure did not name
        refused(mapOf("ARON_OPS_EXPECT_ENV" to "prod", "ARON_OPS_ALLOW_PROD" to "true"))  // the process is dev
        refused(emptyMap(), minus = "ARON_OPS_EXPECT_ENV")                               // nothing stated: nothing assumed
        refused(emptyMap(), minus = "ARON_OPS_EXPECT_DB_HOST")
        refused(emptyMap(), minus = "ARON_OPS_SYNTHETIC_REHEARSAL")                      // the test account takes hand-made files only
        refused(mapOf("GITHUB_ACTIONS" to "true"))                                       // never inside CI
        refused(mapOf("ARON_OPS_SYNTHETIC_REHEARSAL" to "yes"))                          // a flag is true or false
        assertTrue(e.blobs.downloads.isEmpty(), "a refused target reads nothing")
        assertEquals(0, run(e, base).exit, "the stated target, matching: accepted")
    }

    // ---- bootstrap-admin ------------------------------------------------------------------------------------------------------------------------

    @Test
    fun theFirstAdministratorIsCreatedFromOneRowAndThePasswordIsUploadedBeforeTheCommit() = env().use { e ->
        val file = "username,full_name,email,nonce\nzzmarker.admin,\"Zzmarkername, Person\",zzmarker@invented.example,$nonce\n".toByteArray()
        e.blobs.input["bootstrap-admin.csv"] = file
        val base = mapOf("ARON_OPS_COMMAND" to "bootstrap-admin")
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: bootstrap-admin mode=dry-run would_create=1 would_reissue=0" in dry.lines)
        // Neither the hash nor the size of the one-row file is printed (a guess of the person could be confirmed with them), and the token is not that hash.
        val fileSha = java.security.MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
        assertFalse(dry.lines.any { it.startsWith("ops: input") }, dry.lines.toString())
        assertNoValue(dry, fileSha, nonce, "bytes=")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'zzmarker.admin'"))
        assertTrue(e.blobs.output.isEmpty())
        val token = dry.value("ops: confirm token=")

        // An apply without the token of the dry run, or with another one, is refused.
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to "0".repeat(64))).exit)
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'zzmarker.admin'"))

        var committedAtUpload = "?"
        e.blobs.beforeUpload = { committedAtUpload = e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'zzmarker.admin'") }
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: bootstrap-admin mode=applied created=1 reissued=0 files=1" in r.lines)
        assertFalse(r.lines.any { it.startsWith("ops: input") }, r.lines.toString())
        assertEquals("0", committedAtUpload, "the password file is in the container before the account is committed")
        assertEquals(listOf("$execution/bootstrap-admin/credentials.csv"), e.blobs.output.keys.toList())
        val row = e.blobs.text("$execution/bootstrap-admin/credentials.csv").lines()[1]
        assertEquals("zzmarker.admin", row.substringBefore(','))
        val pw = row.substringAfter(',')
        assertTrue(PasswordHasher().verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarker.admin'"), pw), "the uploaded password is the one in force")
        assertEquals("Zzmarkername, Person", e.scalar("SELECT full_name FROM app.app_user WHERE username = 'zzmarker.admin'"))
        assertTrue(e.blobs.deleted.isEmpty(), "a committed password file stays")
        for (x in listOf(dry, r)) assertNoValue(x, "zzmarker", "Person", "invented.example", pw, nonce, fileSha)

        // It runs once.
        val again = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(2, again.exit)
        assertEquals(1, e.blobs.output.size)
    }

    /** The way out when the first temporary password expired unused: the same file, the switch `reissue-expired`, its own token. */
    @Test
    fun anExpiredUnusedFirstAdministratorGetsANewPasswordThroughTheReissueSwitchOnly() = env().use { e ->
        e.blobs.input["bootstrap-admin.csv"] = "username,full_name,email,nonce\nzzmarker.admin,Zzmarkername Person,zzmarker@invented.example,$nonce\n".toByteArray()
        val base = mapOf("ARON_OPS_COMMAND" to "bootstrap-admin")
        val createToken = run(e, base + ("ARON_OPS_MODE" to "dry-run")).value("ops: confirm token=")
        assertEquals(0, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to createToken)).exit)
        val firstHash = e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarker.admin'")
        val reissue = base + ("ARON_OPS_REISSUE_EXPIRED" to "true")

        // Not expired yet: refused, in a dry run too.
        assertEquals(2, run(e, reissue + ("ARON_OPS_MODE" to "dry-run")).exit)
        val later = AronClock { t0.plusSeconds(25 * 3600) }
        val dry = run(e, reissue + ("ARON_OPS_MODE" to "dry-run"), later)
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: bootstrap-admin mode=dry-run would_create=0 would_reissue=1" in dry.lines)
        val token = dry.value("ops: confirm token=")
        assertFalse(token == createToken, "the token binds the mode")
        // The token of the create run does not confirm a reissue, and the token of the reissue does not confirm a create.
        assertEquals(2, run(e, reissue + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to createToken), later).exit)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token), later).exit)
        assertEquals(firstHash, e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarker.admin'"))

        val r = run(e, reissue + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token, "CONTAINER_APP_JOB_EXECUTION_NAME" to "ops-test-2"), later)
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: bootstrap-admin mode=applied created=0 reissued=1 files=1" in r.lines)
        val pw = e.blobs.text("ops-test-2/bootstrap-admin/credentials.csv").lines()[1].substringAfter(',')
        assertTrue(PasswordHasher().verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarker.admin'"), pw), "the uploaded password is the one in force")
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'user.bootstrap_superadmin.reissue' AND via = 'job'"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.app_user WHERE role = 'SUPERADMIN' AND username <> 'aron.system'"))
        for (x in listOf(dry, r)) assertNoValue(x, "zzmarker", "Person", "invented.example", pw, nonce)
        // The new one is not expired: a second reissue is refused.
        assertEquals(2, run(e, reissue + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token, "CONTAINER_APP_JOB_EXECUTION_NAME" to "ops-test-3"), later).exit)
    }

    @Test
    fun aBootstrapFileOfAnotherShapeIsRefused() = env().use { e ->
        val shapes = listOf(
            "", "username,full_name,email,nonce\n", "username,full_name,email,nonce\na.b,Name,x@y.example,$nonce\nc.d,Name,x@y.example,$nonce\n", "name,email\na.b,x@y.example\n",
            "username,full_name,email,nonce\na.b,\"Name,x@y.example,$nonce\n",
            "username,full_name,email\na.b,Name,x@y.example\n", // the file of before the nonce: no longer accepted
        )
        for (text in shapes) {
            e.blobs.input["bootstrap-admin.csv"] = text.toByteArray()
            val r = run(e, mapOf("ARON_OPS_COMMAND" to "bootstrap-admin", "ARON_OPS_MODE" to "dry-run"))
            assertEquals(2, r.exit)
            assertTrue("ops: refused code=bootstrap_file_shape" in r.lines, r.lines.toString())
        }
        // The nonce cell must be 32 to 64 hex characters: without it the confirm token could be computed from a guess of the person.
        for (bad in listOf("", "abc", "0".repeat(31), "z".repeat(32), "0".repeat(65))) {
            e.blobs.input["bootstrap-admin.csv"] = "username,full_name,email,nonce\na.b,Name,x@y.example,$bad\n".toByteArray()
            val r = run(e, mapOf("ARON_OPS_COMMAND" to "bootstrap-admin", "ARON_OPS_MODE" to "dry-run"))
            assertEquals(2, r.exit)
            assertTrue("ops: refused code=bootstrap_nonce_missing" in r.lines, r.lines.toString())
        }
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE role = 'SUPERADMIN' AND username <> 'aron.system'"))
    }

    // ---- first-passwords ------------------------------------------------------------------------------------------------------------------------

    private fun fakeUsers(e: Env) = e.sql(
        """
        INSERT INTO app.app_user (username, full_name, role, status) VALUES
          ('zzmarksr01', 'Zzmarkername One', 'SR', 'active'), ('zzmarksr02', 'Zzmarkername Two', 'SR', 'active'),
          ('zzmarkdmo1', 'Zzmarkername Three', 'DMO', 'active'), ('zzmarkwm1', 'Zzmarkername Four', 'WM', 'active');
        """.trimIndent(),
    )

    private fun withPassword(e: Env) = e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NOT NULL AND username LIKE 'zzmark%'")

    @Test
    fun firstPasswordsAreUploadedBeforeTheCommitAndOnlyCountsArePrinted() = env().use { e ->
        fakeUsers(e)
        val base = mapOf("ARON_OPS_COMMAND" to "first-passwords", "ARON_OPS_ROLES" to "SR,DMO,WM")
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: role name=SR total=2 with_password=0 disabled=0 eligible=2" in dry.lines)
        assertTrue("ops: selected count=4" in dry.lines)
        assertEquals("0", withPassword(e))
        val token = dry.value("ops: confirm token=")

        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit, "an apply needs the token of the dry run")
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token, "ARON_OPS_ROLES" to "SR")).exit, "the token of another request")
        assertEquals("0", withPassword(e))

        val seen = ArrayList<String>()
        e.blobs.beforeUpload = { name -> seen += name + "@" + withPassword(e) }
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: issued count=4 skipped=0 files=3" in r.lines)
        assertTrue(r.lines.any { it == "ops: expiry at=${t0.plusSeconds(30L * 86_400)}" })
        assertEquals(listOf("DMO.csv", "SR.csv", "WM.csv").map { "$execution/first-passwords/$it@0" }, seen, "every file is uploaded while nothing is committed yet")
        assertEquals("4", withPassword(e))
        val hasher = PasswordHasher()
        val passwords = ArrayList<String>()
        for (name in e.blobs.output.keys) for (line in e.blobs.text(name).lines().drop(1).filter { it.isNotBlank() }) {
            val c = line.split(',')
            passwords += c[1]
            assertTrue(hasher.verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = '${c[0]}'"), c[1]))
        }
        assertEquals(4, passwords.size)
        for (x in listOf(dry, r)) assertNoValue(x, "zzmark", *passwords.toTypedArray())
        assertTrue(e.blobs.deleted.isEmpty())
    }

    @Test
    fun aFailedUploadCommitsNothingAndRemovesWhatWasAlreadyUploaded() = env().use { e ->
        fakeUsers(e)
        val base = mapOf("ARON_OPS_COMMAND" to "first-passwords", "ARON_OPS_ROLES" to "SR,DMO,WM")
        val token = run(e, base + ("ARON_OPS_MODE" to "dry-run")).value("ops: confirm token=")
        var n = 0
        e.blobs.beforeUpload = { if (++n == 3) throw IllegalStateException("the container said no") }
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(1, r.exit)
        assertTrue("ops: failed class=IllegalStateException" in r.lines, r.lines.toString())
        assertTrue("ops: uploads-removed count=3 orphaned=0" in r.lines, r.lines.toString())
        assertEquals("0", withPassword(e), "nothing was committed")
        assertTrue(e.blobs.output.isEmpty(), "passwords that are not in force do not stay in the container")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_batch'"))

        // When even the removal fails, the run says how many blobs are left and ends as failed.
        n = 0
        e.blobs.failDelete = true
        val r2 = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(1, r2.exit)
        assertTrue("ops: uploads-removed count=0 orphaned=3" in r2.lines, r2.lines.toString())
        assertEquals("0", withPassword(e))
    }

    @Test
    fun theUploadsHaveATimeBudget() = env().use { e ->
        fakeUsers(e)
        val base = mapOf("ARON_OPS_COMMAND" to "first-passwords", "ARON_OPS_ROLES" to "SR,DMO,WM")
        val token = run(e, base + ("ARON_OPS_MODE" to "dry-run")).value("ops: confirm token=")
        val now = AtomicReference(t0)
        e.blobs.beforeUpload = { now.set(now.get().plus(Duration.ofMinutes(4))) }   // every upload takes four minutes
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token), clock = AronClock { now.get() }, budget = Duration.ofMinutes(5))
        assertEquals(1, r.exit)
        assertTrue("ops: failed code=upload_budget_exceeded" in r.lines, r.lines.toString())
        assertEquals("0", withPassword(e), "the transaction is rolled back, not left open")
        assertTrue(e.blobs.output.isEmpty())
    }

    // ---- roster-load and master-load ------------------------------------------------------------------------------------------------------------

    @Test
    fun aRosterIsJudgedAppliedAndReportedInCountsAndCodes() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.wing (code, name) VALUES ('OW1', 'Wing O1');
            INSERT INTO app.division (code, name, wing_id) SELECT 'OD1', 'Division O1', id FROM app.wing WHERE code = 'OW1';
            """.trimIndent(),
        )
        val header = "role,username,employee_code,display_name,scope_kind,scope_codes,brands,status,phone,email,locale"
        val base = mapOf("ARON_OPS_COMMAND" to "roster-load")
        // A row error: nothing applied, exit 2, the row list goes to the container and only the code and a count to the log.
        e.blobs.input["roster.csv"] = "$header\nDMO,zzmarkdmo,,Zzmarkername Person,division,OD9,,active,01799999999,zzmarker@invented.example,\n".toByteArray()
        val bad = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(2, bad.exit)
        assertTrue("ops: error code=scope_code_unknown count=1" in bad.lines, bad.lines.toString())
        assertEquals("row 1: scope_code_unknown", e.blobs.text("$execution/roster-load/errors.txt").trim())
        assertFalse(bad.lines.any { it.startsWith("ops: confirm") })
        assertNoValue(bad, "zzmark", "01799999999", "invented.example", "OD9")
        e.blobs.output.clear()

        e.blobs.input["roster.csv"] = "$header\nDMO,zzmarkdmo,,Zzmarkername Person,division,OD1,,active,01799999999,zzmarker@invented.example,\n".toByteArray()
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: role name=DMO created=1 updated=0 unchanged=0 scope_changed=1" in dry.lines, dry.lines.toString())
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'zzmarkdmo'"))
        val token = dry.value("ops: confirm token=")
        assertEquals(dry.value("ops: file sha256="), token)
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: roster-load mode=applied" in r.lines)
        assertEquals("1", e.scalar("SELECT count(*) FROM app.app_user u JOIN app.user_scope s ON s.user_id = u.id WHERE u.username = 'zzmarkdmo' AND s.node_type = 'division'"))
        for (x in listOf(dry, r)) assertNoValue(x, "zzmark", "01799999999", "invented.example")
        assertTrue(e.blobs.output.isEmpty(), "a clean roster leaves nothing in the container")
    }

    @Test
    fun theMasterLoadKeepsTheLoadersOwnRefusalOfTheTestAccount() = env().use { e ->
        e.blobs.input["master.csv"] = "Wing Code,Wing\nZZMARK,Zzmarkername\n".toByteArray()
        val r = run(e, mapOf("ARON_OPS_COMMAND" to "master-load", "ARON_OPS_MODE" to "dry-run"))
        assertEquals(1, r.exit, r.lines.toString())
        assertTrue(r.lines.any { it.startsWith("ops: failed code=the_master_data_loader_runs_only_in_the_final_account") }, r.lines.toString())
        assertNoValue(r, "zzmark")
        assertEquals(listOf("master.csv"), e.blobs.downloads)
        assertTrue(e.blobs.output.isEmpty())
    }

    // ---- the line format and the self check -----------------------------------------------------------------------------------------------------

    @Test
    fun aValueThatIsNotANumberAHashADateOrACodeIsNeverPrinted() {
        assertEquals("ops: issued count=4 at=2027-01-10T04:00:00Z", OpsRunner.line("issued", "count" to 4, "at" to t0))
        for (bad in listOf("Zzmarkername Person", "a b", "a,b", "a=b", "x@y.example", "\"quoted\"", "line\nbreak", "", "x".repeat(101), "নাম")) {
            assertEquals("ops: note value=invalid", OpsRunner.line("note", "value" to bad))
        }
        assertEquals("the_roster_header_lacks_the_column_status", OpsRunner.slug("the roster header lacks the column status"))
        assertEquals("unspecified", OpsRunner.slug(null))
        assertTrue(OpsRunner.slug("x".repeat(500)).length <= 80)
        assertTrue(shape.matches(OpsRunner.line("refused", "code" to OpsRunner.slug("--apply needs --confirm <the token the dry run printed>"))))
        assertEquals(listOf("a", "b, c", "d\"e"), OpsRunner.csvCells("a,\"b, c\",\"d\"\"e\""))
        assertEquals(null, OpsRunner.csvCells("a,\"b"))
    }

    // ---- the commands of lane accounts-vendor (D-ACCOUNTS-VENDOR-01 to -07) ----------------------------------------------------------------------

    @Test
    fun theGenericSuperadminIsCreatedWithoutAnyInputFile() = env().use { e ->
        val base = mapOf("ARON_OPS_COMMAND" to "bootstrap-superadmin")
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: bootstrap-superadmin mode=dry-run would_create=1 would_reissue=0" in dry.lines, dry.lines.toString())
        assertTrue(e.blobs.downloads.isEmpty(), "it reads no blob")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'superadmin'"))
        val token = dry.value("ops: confirm token=")
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "dry-run", "ARON_OPS_INPUT_BLOB" to "bootstrap-admin.csv")).exit)
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: bootstrap-superadmin mode=applied created=1 reissued=0 files=1" in r.lines, r.lines.toString())
        assertEquals(listOf("$execution/bootstrap-superadmin/credentials.csv"), e.blobs.output.keys.toList())
        val row = e.blobs.text("$execution/bootstrap-superadmin/credentials.csv").lines()[1]
        assertEquals("superadmin", row.substringBefore(','))
        val pw = row.substringAfter(',')
        assertEquals("SUPERADMIN|active|true", e.scalar("SELECT role || '|' || status || '|' || must_change_password::text FROM app.app_user WHERE username = 'superadmin'"))
        assertTrue(PasswordHasher().verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'superadmin'"), pw))
        assertNoValue(r, pw)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token)).exit, "it runs once")
    }

    private fun cfg(e: Env, key: String) =
        e.scalar("SELECT coalesce((SELECT value::text FROM app.cfg_value WHERE key = '$key' AND scope_type = 'global' ORDER BY id DESC LIMIT 1), '<default>')")

    @Test
    fun theDayOneSettingsAreOneAuditedConfigChangeAndASecondRunChangesNothing() = env().use { e ->
        val base = mapOf("ARON_OPS_COMMAND" to "final-config")
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: final-config mode=dry-run keys=3 changed=3 unchanged=0" in dry.lines, dry.lines.toString())
        assertEquals("<default>", cfg(e, "cfg.day.late_sync_after_final_policy"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.cfg_change"))
        val token = dry.value("ops: confirm token=")
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to "0".repeat(64))).exit)
        assertEquals("0", e.scalar("SELECT count(*) FROM app.cfg_change"))

        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: final-config mode=applied keys=3 changed=3 unchanged=0" in r.lines, r.lines.toString())
        // No second factor for any role, no bind code, and the zone-day is locked after Final Submit (G-12).
        assertEquals("[]", cfg(e, "cfg.auth.mfa_required_roles"))
        assertEquals("false", cfg(e, "cfg.auth.bind_otp_required"))
        assertEquals("\"reject\"", cfg(e, "cfg.day.late_sync_after_final_policy"))
        // One change by the system user, applied, with its audit rows.
        assertEquals("1", e.scalar("SELECT count(*) FROM app.cfg_change"))
        assertEquals("applied|aron.system", e.scalar("SELECT c.status || '|' || u.username FROM app.cfg_change c JOIN app.app_user u ON u.id = c.requested_by"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'cfg_change' AND action = 'ops_apply'"))

        // A second run: a new token (the config version moved), and nothing left to change.
        val dry2 = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertTrue("ops: final-config mode=dry-run keys=3 changed=0 unchanged=3" in dry2.lines, dry2.lines.toString())
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token)).exit, "the old token is of another config version")
        val again = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to dry2.value("ops: confirm token=")))
        assertEquals(0, again.exit, again.lines.toString())
        assertTrue("ops: final-config mode=applied keys=3 changed=0 unchanged=3" in again.lines, again.lines.toString())
        assertEquals("1", e.scalar("SELECT count(*) FROM app.cfg_change"))
    }

    @Test
    fun todaysPasswordsAreImportedAndOnlyCountsLeaveTheNetwork() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.app_user (username, full_name, role, status) VALUES
              ('zzmarksr1', 'Zzmarkername One', 'SR', 'active'), ('zzmarksr2', 'Zzmarkername Two', 'SR', 'active'), ('zzmarkamo', 'Zzmarkername Amo', 'AMO', 'active'),
              ('zzmarktso', 'Zzmarkername Tso', 'TSO', 'active');
            """.trimIndent(),
        )
        val file = "username,password\nzzmarksr1,Kq8mvR2x\nzzmarksr2,Kq8mvR2x\nzzmarkamo,\"Am,9x#Lp\"\nzzmarktso,Tz4nnW7q\nzzmarknobody,Tz4nnW7q\n".toByteArray()
        val fileSha = java.security.MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
        e.blobs.input["passwords.csv"] = file
        val base = mapOf("ARON_OPS_COMMAND" to "password-import")
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: password-import mode=dry-run" in dry.lines, dry.lines.toString())
        assertTrue("ops: rows read=5 eligible=3 applied=0" in dry.lines, dry.lines.toString())
        assertTrue("ops: count code=role_not_sr_amo rows=1" in dry.lines && "ops: count code=unknown_username rows=1" in dry.lines, dry.lines.toString())
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NOT NULL AND username LIKE 'zzmark%'"))
        val token = dry.value("ops: confirm token=")
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        val wrong = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to "0".repeat(64)))
        assertEquals(2, wrong.exit)
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NOT NULL AND username LIKE 'zzmark%'"))

        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: rows read=5 eligible=3 applied=3" in r.lines, r.lines.toString())
        assertTrue("ops: input-delete-due blobs=1" in r.lines, r.lines.toString())
        val hasher = PasswordHasher()
        assertTrue(hasher.verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarksr1'"), "Kq8mvR2x"))
        assertTrue(hasher.verify(e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarkamo'"), "Am,9x#Lp"))
        assertEquals("null", e.scalar("SELECT password_hash FROM app.app_user WHERE username = 'zzmarktso'"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username LIKE 'zzmark%' AND (must_change_password OR temp_password_expires_at IS NOT NULL) AND role <> 'TSO'"))
        // Nothing of the file but the confirm token leaves: no value, no username, no hash or size of the file, and nothing is written to the output container.
        for (x in listOf(dry, wrong, r)) {
            assertNoValue(x, "Kq8mvR2x", "9x#Lp", "Tz4nnW7q", "zzmark", fileSha, "bytes=")
            assertFalse(x.lines.any { it.startsWith("ops: input ") }, x.lines.toString())
        }
        assertTrue(e.blobs.output.isEmpty(), "the import writes no file")
    }

    @Test
    fun theVendorsGeofenceDistancesBecomeScopedConfigValues() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.wing (code, name) VALUES ('GW1', 'Wing G1');
            INSERT INTO app.division (code, name, wing_id) SELECT 'GD1', 'Division G1', id FROM app.wing WHERE code = 'GW1';
            INSERT INTO app.territory (code, name, division_id) SELECT c, 'Territory ' || c, d.id FROM app.division d, (VALUES ('GT1'), ('GT2')) v(c) WHERE d.code = 'GD1';
            """.trimIndent(),
        )
        val base = mapOf("ARON_OPS_COMMAND" to "geo-radius-load")
        for (bad in listOf("kind,code,radius\nterritory,GT1,50\n", "scope_kind,scope_code,radius_m\nzone,GT1,50\n", "scope_kind,scope_code,radius_m\nterritory,GT1,fifty\n")) {
            e.blobs.input["geo-radius.csv"] = bad.toByteArray()
            val r = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
            assertEquals(2, r.exit)
            assertTrue("ops: refused code=radius_file_shape" in r.lines, r.lines.toString())
        }
        e.blobs.input["geo-radius.csv"] = "scope_kind,scope_code,radius_m\nterritory,GT1,50\nterritory,GT2,100\nterritory,GT9,30\noutlet,ZZNOOUTLET,40\n".toByteArray()
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: rows read=4 unknown_code=2" in dry.lines, dry.lines.toString())
        assertTrue("ops: scope kind=territory rows=3 known=2" in dry.lines && "ops: scope kind=outlet rows=1 known=0" in dry.lines, dry.lines.toString())
        // A territory value is written even when it equals the global default: the vendor's distance stays if the default moves.
        assertTrue("ops: values changed=2 unchanged=0" in dry.lines, dry.lines.toString())
        assertEquals("0", e.scalar("SELECT count(*) FROM app.cfg_value WHERE key = 'cfg.geo.radius_m'"))
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to dry.value("ops: confirm token=")))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: values changed=2 unchanged=0" in r.lines, r.lines.toString())
        assertEquals("50", e.scalar("SELECT v.value::text FROM app.cfg_value v JOIN app.territory t ON t.id = v.scope_id WHERE v.key = 'cfg.geo.radius_m' AND v.scope_type = 'territory' AND t.code = 'GT1'"))
        assertEquals("2", e.scalar("SELECT count(*) FROM app.cfg_value WHERE key = 'cfg.geo.radius_m'"))
        // The same file again: nothing left to write.
        val dry2 = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertTrue("ops: values changed=0 unchanged=2" in dry2.lines, dry2.lines.toString())
        // A distance outside the registry's bounds is refused by the registry, as in the portal.
        e.blobs.input["geo-radius.csv"] = "scope_kind,scope_code,radius_m\nterritory,GT2,5\n".toByteArray()
        val low = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(2, low.exit, low.lines.toString())
        assertEquals("2", e.scalar("SELECT count(*) FROM app.cfg_value WHERE key = 'cfg.geo.radius_m'"))
    }

    @Test
    fun theProductLoadPrintsCountsOnlyAndNeedsItsTokenForApply() = env().use { e ->
        val base = mapOf("ARON_OPS_COMMAND" to "product-load")
        val header = "sku_code,short_name,category,segment,brand,variant,pack_size,pack_type,sort,status,outlet_price_mtk,cc_price_mtk,distributor_price_mtk,reporting_price_mtk"
        e.blobs.input["products.csv"] = "kind,code\nx,y\n".toByteArray()
        val bad = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(2, bad.exit, bad.lines.toString())
        e.blobs.input["products.csv"] = (
            "$header\nZQ-A20,ZQ-A20,Cigarette,Zq Mid,Zq Brand,Zq Variant,20,HLP,1,active,9200,9200,7935,9200\n" +
                "ZQ-X1,ZQ-X1,Gadget,Zq Mid,Zq Brand,Zq Variant,20,HLP,1,active,9200,,,\n"
            ).toByteArray()
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: rows read=2 rejected=1" in dry.lines, dry.lines.toString())
        assertTrue("ops: reject code=category_unknown rows=1" in dry.lines, dry.lines.toString())
        assertTrue("ops: entity name=sku created=1 updated=0 unchanged=0" in dry.lines, dry.lines.toString())
        assertTrue("ops: entity name=price created=4 updated=0 unchanged=0" in dry.lines, dry.lines.toString())
        assertNoValue(dry, "ZQ-A20", "Zq Brand", "Zq Mid")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.sku"))
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to "0".repeat(64))).exit)
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to dry.value("ops: confirm token=")))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: product-load mode=applied" in r.lines, r.lines.toString())
        assertTrue("ops: price-batches count=1" in r.lines, r.lines.toString())
        assertEquals("1", e.scalar("SELECT count(*) FROM app.sku"))
        assertEquals("4", e.scalar("SELECT count(*) FROM app.sku_price"))
        val again = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertTrue("ops: entity name=sku created=0 updated=0 unchanged=1" in again.lines, again.lines.toString())
        assertTrue("ops: price-batches count=0" in again.lines, again.lines.toString())
    }

    /** A structurally valid tiny JPEG (never decoded): JFIF header, frame header of 8 x 8, scan header, a few bytes, EOI. `seed` changes the bytes. */
    private fun tinyJpeg(seed: Int): ByteArray {
        val o = ByteArrayOutputStream()
        fun seg(marker: Int, payload: ByteArray) { o.write(0xFF); o.write(marker); o.write((payload.size + 2) shr 8); o.write((payload.size + 2) and 0xFF); o.write(payload) }
        o.write(0xFF); o.write(0xD8)
        seg(0xE0, byteArrayOf(74, 70, 73, 70, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0))
        seg(0xC0, byteArrayOf(8, 0, 8, 0, 8, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1))
        seg(0xDA, byteArrayOf(3, 1, 0, 2, 0x11, 3, 0x11, 0, 0x3F, 0))
        repeat(16) { o.write(((seed + it) % 200) + 1) }
        o.write(0xFF); o.write(0xD9)
        return o.toByteArray()
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val o = ByteArrayOutputStream()
        ZipOutputStream(o).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return o.toByteArray()
    }

    @Test
    fun thePackshotLoadPrintsCountsOnlyNeedsItsTokenAndASecondApplyIsUnchanged() = env().use { e ->
        val base = mapOf("ARON_OPS_COMMAND" to "packshot-load")
        // Invented SKUs, made the way the product load makes them.
        val csv = (listOf(ProductLoader.COLUMNS.joinToString(",")) +
            listOf("ZQ-P20,ZQ-P20,Cigarette,Zq Mid,Zq Brand,Zq Variant,20,HLP,1,active,9200,9200,7935,9200", "ZQ-P10,ZQ-P10,Cigarette,Zq Mid,Zq Brand,Zq Variant,10,HLP,2,active,9200,,7935,"))
            .joinToString("\n") + "\n"
        val products = Files.writeString(e.work.resolve("products.csv"), csv)
        val pl = ProductLoader(e.fresh.db, AronClock { t0 })
        pl.run(ProductLoader.Args(products, apply = true, confirm = pl.run(ProductLoader.Args(products)).token))

        // A zip with a path in it is refused whole, before anything is read, written or bound.
        e.blobs.input["packshots.zip"] = zipOf("ZQ-P20.jpg" to tinyJpeg(1), "../ZQ-P10.jpg" to tinyJpeg(2))
        val bad = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(2, bad.exit, bad.lines.toString())
        assertTrue("ops: refused code=packshots_zip_entry_name_is_a_path" in bad.lines, bad.lines.toString())
        // Not a zip at all.
        e.blobs.input["packshots.zip"] = "kind,code\nx,y\n".toByteArray()
        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "dry-run")).exit)

        e.blobs.input["packshots.zip"] = zipOf("ZQ-P20.jpg" to tinyJpeg(1), "ZQ-P10.jpg" to tinyJpeg(2), "ZQ-NOPE.jpg" to tinyJpeg(3), "readme.txt" to "x".toByteArray())
        val dry = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertEquals(0, dry.exit, dry.lines.toString())
        assertTrue("ops: packshot-load mode=dry-run" in dry.lines, dry.lines.toString())
        assertTrue("ops: entries read=4 matched=2 unknown_sku=1 rejected=1" in dry.lines, dry.lines.toString())
        assertTrue("ops: reject code=not_jpg_name entries=1" in dry.lines, dry.lines.toString())
        assertTrue("ops: images would_create=2 would_replace=0 unchanged=0" in dry.lines, dry.lines.toString())
        assertTrue("ops: assets new=2 existing=0" in dry.lines, dry.lines.toString())
        assertTrue(dry.lines.any { it.startsWith("ops: input sha256=") })
        assertNoValue(dry, "ZQ-P20", "ZQ-P10", "ZQ-NOPE", "readme", ".jpg", "packshots.zip")
        assertFalse(e.media.wanted, "a dry run never opens the media store")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.admin_asset"))

        assertEquals(2, run(e, base + ("ARON_OPS_MODE" to "apply")).exit)
        assertEquals(2, run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to "0".repeat(64))).exit)
        assertFalse(e.media.wanted)
        val token = dry.value("ops: confirm token=")
        val r = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to token))
        assertEquals(0, r.exit, r.lines.toString())
        assertTrue("ops: packshot-load mode=applied" in r.lines, r.lines.toString())
        assertTrue("ops: images created=2 replaced=0 unchanged=0" in r.lines, r.lines.toString())
        assertNoValue(r, "ZQ-P20", "ZQ-P10", "readme", ".jpg")
        assertEquals("2", e.scalar("SELECT count(*) FROM app.sku WHERE image_asset_id IS NOT NULL"))
        assertEquals("2", e.scalar("SELECT count(*) FROM app.admin_asset WHERE purpose = 'sku_image'"))
        assertEquals(2, e.media.blobs.size)
        assertTrue(e.media.blobs.keys.all { it.startsWith("assets/sku_image/") && it.endsWith(".jpg") })
        assertEquals("2", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'sku' AND via = 'job' AND after->>'image_asset_id' IS NOT NULL"))
        // Again: unchanged, and the same token still belongs to the same file.
        val again = run(e, base + ("ARON_OPS_MODE" to "dry-run"))
        assertTrue("ops: images would_create=0 would_replace=0 unchanged=2" in again.lines, again.lines.toString())
        val second = run(e, base + mapOf("ARON_OPS_MODE" to "apply", "ARON_OPS_CONFIRM" to again.value("ops: confirm token=")))
        assertEquals(0, second.exit, second.lines.toString())
        assertTrue("ops: images created=0 replaced=0 unchanged=2" in second.lines, second.lines.toString())
        assertEquals("2", e.scalar("SELECT count(*) FROM app.admin_asset"))
    }

    @Test
    fun theSelfCheckNeedsNoDatabaseAndNoBlob() {
        val work = Files.createTempDirectory("aron-ops-self-")
        try {
            val lines = ArrayList<String>()
            assertEquals(0, OpsRunner.selfCheck(work.resolve("work"), { lines += it }))
            assertEquals(listOf("ops: self-check commands=10 work_dir=writable", "ops: done exit=0"), lines)
            assertTrue(Files.isDirectory(work.resolve("work/tmp")), "the job's work directory is made at the start")
        } finally {
            work.toFile().deleteRecursively()
        }
    }
}
