package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.BootstrapAdmin
import com.aktcl.aron.backend.auth.FirstPasswordBatch
import com.aktcl.aron.backend.auth.PasswordHasher
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Settings
import com.aktcl.aron.contract.Role
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * V0353 (D-REAL-ACCOUNTS-07) through the production wiring: a temporary password stops working at `app_user.temp_password_expires_at`, on the web path and
 * on the phone path alike, and is refused exactly like a wrong password. A null expiry (every account that existed before V0353) never expires. Changing the
 * password clears the expiry. The accounts the first-password batch and the SUPERADMIN bootstrap make carry one.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TempPasswordExpiryTest {
    private lateinit var fresh: FreshDb
    private lateinit var wiring: Wiring
    private val base: Instant = Instant.parse("2027-01-03T04:00:00Z")
    private val now = AtomicReference(base)
    private val clock = AronClock { now.get() }
    private val hasher = PasswordHasher()
    private val seq = AtomicInteger(0)
    private val temp = "Temp-pass-0001"

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val key = File.createTempFile("aron-jwt", ".pem").apply {
            deleteOnExit()
            val k = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().private
            writeText("-----BEGIN " + "PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(k.encoded) + "\n-----END PRIVATE KEY-----\n")
        }
        wiring = Wiring.production(Settings.load(mapOf("ARON_ROLE" to "api", "ARON_DB_URL" to fresh.url, "ARON_JWT_SIGNING_KEY_FILE" to key.absolutePath)), clock)
    }

    @AfterAll
    fun tearDown() { wiring.database?.close(); fresh.close() }

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun scalar(sql: String): String = fresh.db.jdbi.withHandle<String, Exception> { h -> h.createQuery(sql).mapTo(String::class.java).one() }

    /** A user with a temporary password that expires at [expires] (null: no expiry, as every account from before V0353). */
    private fun user(role: String, expires: Instant?, mustChange: Boolean = true): Pair<Long, String> {
        val name = role.lowercase() + "x" + seq.incrementAndGet()
        val id = fresh.db.jdbi.withHandle<Long, Exception> { h ->
            h.createQuery(
                "INSERT INTO app.app_user (username, full_name, role, password_hash, must_change_password, temp_password_expires_at, password_changed_at) " +
                    "VALUES (:u, 'Test', :r, :p, :m, :e, :at) RETURNING id",
            ).bind("u", name).bind("r", role).bind("p", hasher.hash(temp)).bind("m", mustChange).bind("e", expires?.let { OffsetDateTime.ofInstant(it, ZoneOffset.UTC) })
                // A temporary password was never changed; a settled one was chosen three days ago.
                .bind("at", if (mustChange) null else OffsetDateTime.ofInstant(base.minus(Duration.ofDays(3)), ZoneOffset.UTC))
                .mapTo(Long::class.java).one()
        }
        return id to name
    }

    private suspend fun HttpClient.webLogin(name: String, password: String = temp): HttpResponse = post("/v1/auth/login") {
        contentType(ContentType.Application.Json); setBody("""{"username":"$name","password":"$password","client":"web"}""")
    }

    private fun boundPhone(userId: Long): String {
        val uuid = java.util.UUID.randomUUID().toString()
        fresh.db.jdbi.useHandle<Exception> { h ->
            val did = h.createQuery(
                """INSERT INTO app.device (device_uuid, flavour, app_package, status, device_owner, lockdown_level, public_key_jwk, public_key_thumbprint, app_signing_cert_sha256)
                   VALUES (CAST(:u AS uuid), 'sr', 'com.aktcl.aron.sr', 'active', true, 'dev', '{"kty":"none"}'::jsonb, :t, decode(repeat('ab', 32), 'hex')) RETURNING id""",
            ).bind("u", uuid).bind("t", "thumb-$uuid").mapTo(Long::class.java).one()
            h.execute("INSERT INTO app.device_binding (device_id, user_id, bind_ordinal) VALUES ($did, $userId, 0)")
        }
        return uuid
    }

    private suspend fun HttpClient.phoneLogin(name: String, phone: String, password: String = temp): HttpResponse = post("/v1/auth/login") {
        contentType(ContentType.Application.Json); setBody("""{"username":"$name","password":"$password","client":"app_sr","device_uuid":"$phone"}""")
    }

    /** Runs [block] with the clock moved to [at], then puts it back: the class shares one clock. */
    private suspend fun <T> at(at: Instant, block: suspend () -> T): T {
        now.set(at)
        try { return block() } finally { now.set(base) }
    }

    private suspend fun code(r: HttpResponse): String = json(r.bodyAsText())["code"]?.jsonPrimitive?.content.orEmpty()

    @Test
    fun aWebTemporaryPasswordWorksUntilItsExpiryAndIsThenRefusedLikeAWrongPassword() = testApplication {
        application { aronApi(wiring) }
        val expires = base.plus(Duration.ofHours(24))
        val (_, name) = user("DMO", expires)
        val before = client.webLogin(name)
        assertEquals(HttpStatusCode.OK, before.status, before.bodyAsText())
        assertEquals("password_change_required", json(before.bodyAsText())["status"]!!.jsonPrimitive.content)
        // One second before the expiry it still works; at the expiry it does not.
        assertEquals(HttpStatusCode.OK, at(expires.minusSeconds(1)) { client.webLogin(name) }.status)
        val wrong = client.webLogin(name, "Not-the-password-1")
        val expired = at(expires) { client.webLogin(name) }
        assertNotEquals(HttpStatusCode.OK, expired.status)
        assertEquals(wrong.status, expired.status, "the same answer as a wrong password")
        assertEquals(code(wrong), code(expired))
        assertTrue(temp !in expired.bodyAsText())
        assertNotEquals(HttpStatusCode.OK, at(expires.plus(Duration.ofDays(40))) { client.webLogin(name) }.status, "and it stays refused")
    }

    @Test
    fun aPhoneTemporaryPasswordExpiresTheSameWay() = testApplication {
        application { aronApi(wiring) }
        val expires = base.plus(Duration.ofDays(30))
        val (id, name) = user("SR", expires)
        val phone = boundPhone(id)
        val before = client.phoneLogin(name, phone)
        assertEquals(HttpStatusCode.OK, before.status, before.bodyAsText())
        val wrong = client.phoneLogin(name, phone, "Not-the-password-1")
        val expired = at(expires.plusSeconds(1)) { client.phoneLogin(name, phone) }
        assertNotEquals(HttpStatusCode.OK, expired.status)
        assertEquals(wrong.status, expired.status, "the same answer as a wrong password")
        assertEquals(code(wrong), code(expired))
    }

    @Test
    fun aNullExpiryNeverExpiresAndASettledPasswordIgnoresAStaleExpiry() = testApplication {
        application { aronApi(wiring) }
        // Every account that existed before V0353 has no expiry: nothing changes for it.
        val (_, old) = user("WM", null)
        assertEquals(HttpStatusCode.OK, at(base.plus(Duration.ofDays(400))) { client.webLogin(old) }.status)
        // The expiry belongs to the TEMPORARY password only: a password the user chose is not judged by it.
        val (_, settled) = user("WM", base.minusSeconds(60), mustChange = false)
        val r = client.webLogin(settled)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    @Test
    fun changingThePasswordClearsTheExpiry() = testApplication {
        application { aronApi(wiring) }
        val (id, name) = user("WM", base.plus(Duration.ofHours(24)))
        val token = json(client.webLogin(name).bodyAsText())["password_change_token"]!!.jsonPrimitive.content
        val c = client.post("/v1/auth/change-password") {
            bearerAuth(token); contentType(ContentType.Application.Json)
            setBody("""{"current_password":"$temp","new_password":"Settled-Pass-42"}""")
        }
        assertEquals(HttpStatusCode.OK, c.status, c.bodyAsText())
        assertEquals("true", scalar("SELECT (temp_password_expires_at IS NULL AND NOT must_change_password)::text FROM app.app_user WHERE id = $id"))
        // Long after the old expiry the chosen password still works.
        assertEquals(HttpStatusCode.OK, at(base.plus(Duration.ofDays(60))) { client.webLogin(name, "Settled-Pass-42") }.status)
    }

    @Test
    fun theBootstrapAdministratorLogsInOnceMustChangeAndLosesTheTemporaryPasswordAfter24Hours() = testApplication {
        application { aronApi(wiring) }
        val dir = Files.createTempDirectory("aron-tpe-")
        try {
            val out = dir.resolve("admin.csv")
            val r = BootstrapAdmin(fresh.db, clock = clock).run(BootstrapAdmin.Args(username = "first.admin", fullName = "Invented Owner", email = null, out = out))
            val pw = Files.readAllLines(out)[1].substringAfter(',')
            val login = client.webLogin("first.admin", pw)
            assertEquals(HttpStatusCode.OK, login.status, login.bodyAsText())
            assertEquals("password_change_required", json(login.bodyAsText())["status"]!!.jsonPrimitive.content, "nothing works before the password is changed")
            assertEquals(base.plus(Duration.ofHours(24)), r.expiresAt)
            assertNotEquals(HttpStatusCode.OK, at(base.plus(Duration.ofHours(24))) { client.webLogin("first.admin", pw) }.status)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aFirstPasswordOfTheBatchExpiresAfterItsDaysAndTheReissueGivesAWorkingOne() = testApplication {
        application { aronApi(wiring) }
        val dir = Files.createTempDirectory("aron-tpe-")
        try {
            val name = "dmobatch" + seq.incrementAndGet()
            fresh.db.jdbi.useHandle<Exception> { h -> h.execute("INSERT INTO app.app_user (username, full_name, role, status, pilot) VALUES ('$name', 'Test', 'DMO', 'active', true)") }
            val request = FirstPasswordBatch.Request(roles = setOf(Role.DMO), dryRun = true, pilotOnly = true, ttlDays = 2)
            val first = Files.createDirectory(dir.resolve("first"))
            val token = FirstPasswordBatch(fresh.db, clock = clock).issue(request).confirmToken
            val issued = FirstPasswordBatch(fresh.db, clock = clock).issue(request.copy(dryRun = false, outDir = first, confirm = token))
            val pw = Files.readAllLines(issued.files.single()).first { it.startsWith("$name,") }.split(',')[1]
            assertEquals(HttpStatusCode.OK, client.webLogin(name, pw).status)
            val after = base.plus(Duration.ofDays(2)).plusSeconds(1)
            assertNotEquals(HttpStatusCode.OK, at(after) { client.webLogin(name, pw) }.status, "the first password is dead after its days")

            // The explicit reissue mode gives the stranded account a new first password.
            val again = Files.createDirectory(dir.resolve("again"))
            val later = AronClock { after }
            val reissue = request.copy(reissueExpired = true)
            val token2 = FirstPasswordBatch(fresh.db, clock = later).issue(reissue).confirmToken
            val re = FirstPasswordBatch(fresh.db, clock = later).issue(reissue.copy(dryRun = false, outDir = again, confirm = token2))
            val pw2 = Files.readAllLines(re.files.single()).first { it.startsWith("$name,") }.split(',')[1]
            assertNotEquals(pw, pw2)
            val ok = at(after.plusSeconds(60)) { client.webLogin(name, pw2) }
            assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
            assertEquals("password_change_required", json(ok.bodyAsText())["status"]!!.jsonPrimitive.content)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
