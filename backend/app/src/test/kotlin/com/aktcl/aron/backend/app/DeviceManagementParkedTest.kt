package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.PasswordHasher
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.DeviceManagement
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Settings
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Enrolment and device management PARKED, through the production wiring with the switch off as every deployed environment runs
 * (`ARON_DEVICE_MGMT_ENABLED` unset or not `1`; docs/parked-enrolment-device-management.md). The same database serves a second wiring with the
 * switch ON, so each parked answer has its twin: what is refused or asked with the switch on is exactly what parked leaves out.
 * BindDeviceTest, DeviceGateTest, the device, OTP and MDM suites keep proving the parked code itself (the suite runs with the switch on).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeviceManagementParkedTest {
    private lateinit var fresh: FreshDb
    private lateinit var parked: Wiring
    private lateinit var live: Wiring
    private val now = AtomicReference(Instant.parse("2027-01-03T04:00:00Z"))
    private val clock = AronClock { now.get() }
    private val password = "field pass 2027"
    private val seq = AtomicInteger(0)

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val key = File.createTempFile("aron-jwt", ".pem").apply {
            deleteOnExit()
            val k = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().private
            writeText("-----BEGIN " + "PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(k.encoded) + "\n-----END PRIVATE KEY-----\n")
        }
        val env = mapOf("ARON_ROLE" to "api", "ARON_DB_URL" to fresh.url, "ARON_JWT_SIGNING_KEY_FILE" to key.absolutePath)
        parked = Wiring.production(Settings.load(env + (DeviceManagement.ENV to "0")), clock)
        live = Wiring.production(Settings.load(env + (DeviceManagement.ENV to "1")), clock)
    }

    @AfterAll
    fun tearDown() {
        for (w in listOf(parked, live)) { runCatching { w.securityStore?.close() }; w.database?.close() }
        fresh.close()
    }

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun count(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }
    private suspend fun HttpResponse.code() = json(bodyAsText())["code"]?.jsonPrimitive?.content

    /** A new user of [role] with no phone at all. */
    private fun user(role: String): String {
        val name = role.lowercase() + "park" + seq.incrementAndGet()
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.createUpdate("INSERT INTO app.app_user (username, full_name, role, password_hash, must_change_password) VALUES (:n, 'Parked User', :r, :p, false)")
                .bind("n", name).bind("r", role).bind("p", PasswordHasher().hash(password)).execute()
        }
        return name
    }

    private suspend fun HttpClient.login(username: String, phone: String, client: String = "app_sr", pw: String = password): HttpResponse = post("/v1/auth/login") {
        contentType(ContentType.Application.Json); header("X-App-Version", "1.0.9+9")
        setBody("""{"username":"$username","password":"$pw","client":"$client","device_uuid":"$phone"}""")
    }

    @Test
    fun theSwitchIsReadOncePerWiring() {
        assertEquals(false, parked.config.deviceManagement)
        assertEquals(true, live.config.deviceManagement)
    }

    @Test
    fun srAmoAndTsoSignInOnAnyPhoneWithThePasswordAlone() = testApplication {
        application { aronApi(parked) }
        for ((role, app) in listOf("SR" to "app_sr", "AMO" to "app_amo", "TSO" to "app_tso")) {
            val name = user(role)
            val phone = UUID.randomUUID().toString()
            val r = client.login(name, phone, app)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val b = json(r.bodyAsText())
            assertEquals("ok", b["status"]!!.jsonPrimitive.content, role)
            assertEquals(JsonNull, b["bind_token"], role)
            assertEquals(false, b["device_management"]!!.jsonPrimitive.boolean)
            assertTrue(b["refresh_token"] !is JsonNull && b["upload_refresh_token"] !is JsonNull, "$role: the recorded phone holds its refresh grants")
            // The phone is recorded without a key or a token, and no code was created for anyone.
            assertEquals(1, count("SELECT count(*) FROM app.device WHERE device_uuid = '$phone' AND flavour = '${role.lowercase()}' AND status = 'active' AND enrolment_token_id IS NULL AND public_key_thumbprint = 'parked:$phone'"))
            assertEquals(0, count("SELECT count(*) FROM app.device_otp o JOIN app.app_user u ON u.id = o.user_id WHERE u.username = '$name'"))
            val access = b["access_token"]!!.jsonPrimitive.content
            // The session works: the API serves it, the refresh grant rotates without a device proof, a push token registers.
            val me = client.get("/v1/me") { bearerAuth(access); header("X-Device-Id", phone) }
            assertEquals(HttpStatusCode.OK, me.status, me.bodyAsText())
            assertEquals(false, json(me.bodyAsText())["device_management"]!!.jsonPrimitive.boolean)
            val refreshed = client.post("/v1/auth/refresh") {
                contentType(ContentType.Application.Json); header("X-Device-Id", phone); header("X-App-Version", "1.0.9+9")
                setBody("""{"grant":"full","refresh_token":"${b["refresh_token"]!!.jsonPrimitive.content}","device_uuid":"$phone"}""")
            }
            assertEquals(HttpStatusCode.OK, refreshed.status, refreshed.bodyAsText())
            val push = client.put("/v1/devices/me/push-token") {
                bearerAuth(access); header("X-Device-Id", phone); contentType(ContentType.Application.Json)
                setBody("""{"provider":"fcm","token":"${"t".repeat(120)}","app_flavour":"${role.lowercase()}"}""")
            }
            assertEquals(HttpStatusCode.NoContent, push.status, push.bodyAsText())
        }
    }

    @Test
    fun aRepWhoChangesPhoneJustSignsInHoweverManyPhonesCameBefore() = testApplication {
        application { aronApi(parked) }
        val name = user("SR")
        val ordinals = ArrayList<Int>()
        val phones = List(6) { UUID.randomUUID().toString() }
        for (phone in phones) {
            now.updateAndGet { it.plusSeconds(60) }
            val r = client.login(name, phone)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val b = json(r.bodyAsText())
            assertEquals("ok", b["status"]!!.jsonPrimitive.content)
            ordinals += b["device"]!!.jsonObject["bind_ordinal"]!!.jsonPrimitive.int
        }
        // Four ordinals, then the phone bound longest ago gives way: nobody is ever told the phone list is full.
        assertEquals(listOf(0, 1, 2, 3, 0, 1), ordinals)
        assertEquals(4, count("SELECT count(*) FROM app.device_binding b JOIN app.app_user u ON u.id = b.user_id WHERE u.username = '$name' AND b.status = 'active'"))
        assertEquals(2, count("SELECT count(*) FROM app.device_binding b JOIN app.app_user u ON u.id = b.user_id WHERE u.username = '$name' AND b.status = 'revoked' AND b.unbound_at IS NOT NULL"))
        // The first phone still signs in (it takes the oldest slot in its turn): a phone is never locked out.
        assertEquals("ok", json(client.login(name, phones[0]).bodyAsText())["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPhoneSuspendedOrRevokedBeforeParkingIsNotRefused() = testApplication {
        application { aronApi(parked) }
        for (state in listOf("suspended", "revoked")) {
            val name = user("SR")
            val phone = UUID.randomUUID().toString()
            assertEquals(HttpStatusCode.OK, client.login(name, phone).status)
            fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.device SET status = '$state' WHERE device_uuid = '$phone'") }
            now.updateAndGet { it.plusSeconds(60) }   // past the guard's device-state cache
            val b = json(client.login(name, phone).bodyAsText())
            assertEquals("ok", b["status"]?.jsonPrimitive?.content, "$state: $b")
            val me = client.get("/v1/me") { bearerAuth(b["access_token"]!!.jsonPrimitive.content); header("X-Device-Id", phone) }
            assertEquals(HttpStatusCode.OK, me.status, "$state: " + me.bodyAsText())
            // Nothing rewrote the row: the state comes back with the switch.
            assertEquals(1, count("SELECT count(*) FROM app.device WHERE device_uuid = '$phone' AND status = '$state'"))
        }
    }

    @Test
    fun passwordRulesAndLockoutAreUntouched() = testApplication {
        application { aronApi(parked) }
        val name = user("SR")
        val phone = UUID.randomUUID().toString()
        val wrong = client.login(name, phone, pw = "not the password")
        assertEquals(HttpStatusCode.Unauthorized, wrong.status)
        assertEquals("ERR_AUTH_INVALID_CREDENTIALS", wrong.code())
        assertEquals(0, count("SELECT count(*) FROM app.device WHERE device_uuid = '$phone'"), "a wrong password records no phone")
        // A temporary password still has to be changed: the login answers password_change_required, with no refresh grant.
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.app_user SET must_change_password = true WHERE username = '$name'") }
        now.updateAndGet { it.plusSeconds(60) }
        val temp = json(client.login(name, phone).bodyAsText())
        assertEquals("password_change_required", temp["status"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, temp["refresh_token"])
        // A web role still cannot use a field app, and an SR still has no portal login.
        assertEquals("ERR_FORBIDDEN", client.login(user("TSO"), UUID.randomUUID().toString(), "app_sr").code())
        val web = client.post("/v1/auth/login") { contentType(ContentType.Application.Json); setBody("""{"username":"${user("SR")}","password":"$password","client":"web"}""") }
        assertEquals("ERR_AUTH_PORTAL_NOT_ALLOWED", web.code())
    }

    @Test
    fun everyParkedRouteAnswersNotFoundInTheProblemFormatBeforeAnyOtherCheck() = testApplication {
        application { aronApi(parked) }
        val gets = listOf(
            "/v1/admin/devices", "/v1/admin/devices/1", "/v1/admin/devices/1/status-history", "/v1/admin/devices/1/directives", "/v1/admin/enrolment-tokens",
            "/v1/admin/device-otps", "/v1/supervisor/device-otps", "/v1/admin/mdm/devices", "/v1/admin/mdm/devices/1", "/v1/admin/mdm/policies", "/v1/admin/mdm/alerts",
            "/v1/admin/mdm/activity", "/v1/admin/mdm/enrolment-tokens", "/v1/devices/me/policy", "/v1/devices/me/commands",
        )
        val posts = listOf(
            "/v1/devices/enrol", "/v1/devices/nonce", "/v1/devices/me/status", "/v1/devices/me/commands/1/ack", "/v1/auth/bind-device", "/v1/admin/enrolment-tokens",
            "/v1/admin/enrolment-tokens/1/revoke", "/v1/admin/device-otps", "/v1/admin/devices/1/state", "/v1/admin/devices/1/replace", "/v1/admin/mdm/devices/1/commands",
        )
        for (path in gets + posts) {
            val r = if (path in gets) client.get(path) else client.post(path) { contentType(ContentType.Application.Json); setBody("{}") }
            assertEquals(HttpStatusCode.NotFound, r.status, path)
            val body = json(r.bodyAsText())
            assertEquals("ERR_NOT_FOUND", body["code"]!!.jsonPrimitive.content, path)
            assertEquals(404, body["status"]!!.jsonPrimitive.int, path)
            assertEquals(DeviceManagement.PARKED_DETAIL, body["detail"]!!.jsonPrimitive.content, path)
            assertTrue(r.headers["Content-Type"].orEmpty().startsWith("application/problem+json"), path)
        }
        // What is NOT parked still answers as itself: the push token route asks for a token, the login validates.
        assertEquals(HttpStatusCode.Unauthorized, client.put("/v1/devices/me/push-token") { contentType(ContentType.Application.Json); setBody("{}") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/me").status)
    }

    @Test
    fun withTheSwitchOnTheSameRoutesAndTheSameLoginBehaveAsBefore() = testApplication {
        application { aronApi(live) }
        // The routes are served again: an unauthenticated caller is asked for a token (401), not told 404.
        for (path in listOf("/v1/admin/devices", "/v1/admin/enrolment-tokens", "/v1/admin/device-otps", "/v1/supervisor/device-otps", "/v1/admin/mdm/devices")) {
            assertEquals(HttpStatusCode.Unauthorized, client.get(path).status, path)
        }
        // An enrolment with an unknown token is judged by the enrolment code again.
        val enrol = client.post("/v1/devices/enrol") { contentType(ContentType.Application.Json); setBody("{}") }
        assertTrue(enrol.status != HttpStatusCode.NotFound, "enrol is served: ${enrol.status}")
        // A phone recorded while parked, with a user bound without a code, still signs in; a NEW phone of an unbound user is asked for the code again.
        val name = user("SR")
        val seen = UUID.randomUUID().toString()
        assertEquals("ok", json(parkedLogin(name, seen))["status"]!!.jsonPrimitive.content)
        val again = json(client.login(name, seen).bodyAsText())
        assertEquals("ok", again["status"]!!.jsonPrimitive.content)
        assertEquals(true, again["device_management"]!!.jsonPrimitive.boolean)
        // An unknown phone is judged by the stored gate again: refused "not enrolled" where cfg.device.require_enrolled holds (the registry
        // default), a session with no refresh grant where the database turned the gate off. Either way nothing is recorded for it.
        val unknown = UUID.randomUUID().toString()
        val r = client.login(name, unknown)
        if (live.config.bool("cfg.device.require_enrolled")) {
            assertEquals(HttpStatusCode.Forbidden, r.status, r.bodyAsText())
            assertEquals("ERR_DEVICE_NOT_ENROLLED", r.code())
        } else {
            assertEquals(JsonNull, json(r.bodyAsText())["refresh_token"])
        }
        assertEquals(0, count("SELECT count(*) FROM app.device WHERE device_uuid = '$unknown'"))
    }

    /** One login against the parked wiring, in its own application. */
    private fun parkedLogin(name: String, phone: String): String {
        var body = ""
        testApplication {
            application { aronApi(parked) }
            body = client.login(name, phone).bodyAsText()
        }
        return body
    }
}
