package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.BootstrapAdmin
import com.aktcl.aron.backend.auth.PasswordImport
import com.aktcl.aron.backend.config.ConfigChangeItemIn
import com.aktcl.aron.backend.config.ConfigResolver
import com.aktcl.aron.backend.config.ConfigService
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Settings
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
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The sign-in of the final account as lane accounts-vendor leaves it (D-ACCOUNTS-VENDOR-01, -03, -04, -05), through the production wiring, with INVENTED
 * users and passwords: after the ops config step the generic `superadmin` signs in with username and password only, an SR signs in on an enrolled phone with
 * the password imported from the vendor system and is bound to it without a code, and the lockout and the per-phone cap still hold although many users share
 * one password (cross-check weak point 1).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VendorAccountsLoginTest {
    private lateinit var fresh: FreshDb
    private lateinit var wiring: Wiring

    // 2027-01-03 is a Sunday.
    private val clock = AronClock { Instant.parse("2027-01-03T04:00:00Z") }
    private val shared = "Kq8mvR2x"
    private val users = (1..40).map { "srshare%02d".format(it) }

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        // The ops config step first (the wall clock: the server reads config values that are in effect at the database's now()).
        val r = ConfigService(fresh.db, ConfigResolver(fresh.db, AronClock.SYSTEM), AronClock.SYSTEM)
            .applyByOps(OpsRunner.FINAL_CONFIG.map { (k, v) -> ConfigChangeItemIn(k, "global", 0, v) }, OpsRunner.FINAL_CONFIG_REASON, dryRun = false)
        assertEquals(3, r.changed)
        // Forty invented SRs who all have the same password today, imported as the ops run imports them.
        fresh.db.jdbi.useHandle<Exception> { h ->
            for (u in users) h.execute("INSERT INTO app.app_user (username, full_name, role, status) VALUES (?, 'Fake Shared SR', 'SR', 'active')", u)
        }
        val dir = Files.createTempDirectory("aron-val-")
        try {
            val f = dir.resolve("passwords.csv")
            Files.writeString(f, "username,password\n" + users.joinToString("") { "$it,$shared\n" })
            val token = PasswordImport(fresh.db).run(PasswordImport.Args(f)).token
            assertEquals(40, PasswordImport(fresh.db).run(PasswordImport.Args(f, apply = true, confirm = token)).applied)
        } finally {
            dir.toFile().deleteRecursively()
        }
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
    private suspend fun status(r: HttpResponse): String = json(r.bodyAsText())["status"]?.jsonPrimitive?.content.orEmpty()
    private suspend fun code(r: HttpResponse): String = json(r.bodyAsText())["code"]?.jsonPrimitive?.content.orEmpty()

    /** An enrolled, active phone that nobody is bound to. */
    private fun phone(): String {
        val uuid = java.util.UUID.randomUUID().toString()
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.createUpdate(
                """INSERT INTO app.device (device_uuid, flavour, app_package, status, device_owner, lockdown_level, public_key_jwk, public_key_thumbprint, app_signing_cert_sha256)
                   VALUES (CAST(:u AS uuid), 'sr', 'com.aktcl.aron.sr', 'active', true, 'dev', '{"kty":"none"}'::jsonb, :t, decode(repeat('ab', 32), 'hex'))""",
            ).bind("u", uuid).bind("t", "thumb-$uuid").execute()
        }
        return uuid
    }

    private suspend fun HttpClient.webLogin(name: String, password: String): HttpResponse = post("/v1/auth/login") {
        contentType(ContentType.Application.Json); setBody("""{"username":"$name","password":"$password","client":"web"}""")
    }

    private suspend fun HttpClient.phoneLogin(name: String, phone: String, password: String = shared): HttpResponse = post("/v1/auth/login") {
        contentType(ContentType.Application.Json); setBody("""{"username":"$name","password":"$password","client":"app_sr","device_uuid":"$phone"}""")
    }

    private fun bindings(name: String) = scalar(
        "SELECT coalesce(string_agg(b.bind_ordinal || ':' || b.bound_via, ',' ORDER BY b.bind_ordinal), 'none') FROM app.device_binding b " +
            "JOIN app.app_user u ON u.id = b.user_id WHERE u.username = '$name' AND b.status = 'active'",
    )

    @Test
    fun theGenericSuperadminSignsInWithUsernameAndPasswordOnly() = testApplication {
        application { aronApi(wiring) }
        val dir = Files.createTempDirectory("aron-val-")
        try {
            val out = dir.resolve("credentials.csv")
            BootstrapAdmin(fresh.db, clock = clock).run(BootstrapAdmin.Args(username = OpsRunner.SUPERADMIN_USERNAME, fullName = OpsRunner.SUPERADMIN_NAME, email = null, out = out))
            val pw = Files.readAllLines(out)[1].substringAfter(',')
            val first = client.webLogin("superadmin", pw)
            assertEquals(HttpStatusCode.OK, first.status, first.bodyAsText())
            val body = json(first.bodyAsText())
            assertEquals("password_change_required", body["status"]!!.jsonPrimitive.content)
            val change = client.post("/v1/auth/change-password") {
                bearerAuth(body["password_change_token"]!!.jsonPrimitive.content); contentType(ContentType.Application.Json)
                setBody("""{"current_password":"$pw","new_password":"Settled-Pass-42"}""")
            }
            assertEquals(HttpStatusCode.OK, change.status, change.bodyAsText())
            assertNotEquals("mfa_required", status(change), "no second factor after the ops config step")
            val login = client.webLogin("superadmin", "Settled-Pass-42")
            assertEquals(HttpStatusCode.OK, login.status, login.bodyAsText())
            assertEquals("ok", status(login), "username and password only")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun anSrSignsInWithTodaysPasswordAndIsBoundToThePhoneWithoutACode() = testApplication {
        application { aronApi(wiring) }
        val name = users[0]
        val first = phone()
        assertEquals("none", bindings(name))
        // A wrong password binds nothing.
        assertNotEquals(HttpStatusCode.OK, client.phoneLogin(name, first, "Not-the-password-1").status)
        assertEquals("none", bindings(name))
        val login = client.phoneLogin(name, first)
        assertEquals(HttpStatusCode.OK, login.status, login.bodyAsText())
        assertEquals("ok", status(login), "no forced change and no bind code")
        assertEquals("0:migration", bindings(name))
        // The same phone again keeps its ordinal; a second phone gets the next one.
        assertEquals(HttpStatusCode.OK, client.phoneLogin(name, first).status)
        assertEquals("0:migration", bindings(name))
        assertEquals(HttpStatusCode.OK, client.phoneLogin(name, phone()).status)
        assertEquals("0:migration,1:migration", bindings(name))
        assertEquals("0", scalar("SELECT count(*) FROM app.device_otp"))
    }

    @Test
    fun tenWrongPasswordsLockOneAccountOnOnePhoneAndNobodyWhoSharesThePassword() = testApplication {
        application { aronApi(wiring) }
        val victim = users[1]
        val p = phone()
        repeat(10) { assertNotEquals(HttpStatusCode.OK, client.phoneLogin(victim, p, "Guess-number-$it").status) }
        // Locked: now not even the right password is accepted on that phone.
        val locked = client.phoneLogin(victim, p)
        assertNotEquals(HttpStatusCode.OK, locked.status)
        assertEquals("ERR_AUTH_ACCOUNT_LOCKED", code(locked), locked.bodyAsText())
        assertEquals("none", bindings(victim))
        // A colleague with the very same password is not touched by it.
        val other = client.phoneLogin(users[2], phone())
        assertEquals(HttpStatusCode.OK, other.status, other.bodyAsText())
    }

    @Test
    fun onePhoneCannotTryASharedPasswordOnMoreThanThirtyAccountsInAQuarterOfAnHour() = testApplication {
        application { aronApi(wiring) }
        // The worst case of shared passwords: one phone walks the usernames with the common value. Thirty attempts per phone per 15 minutes, then it stops,
        // whatever the password is.
        val p = phone()
        val targets = users.drop(5).take(31)
        for (name in targets.take(30)) assertEquals(HttpStatusCode.OK, client.phoneLogin(name, p).status)
        val next = client.phoneLogin(targets[30], p)
        assertNotEquals(HttpStatusCode.OK, next.status, "the thirty-first attempt from one phone is refused although the password is right")
        assertEquals("none", bindings(targets[30]))
        assertTrue(shared !in next.bodyAsText())
    }
}
