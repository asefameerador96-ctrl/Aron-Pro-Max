package com.aktcl.aron.backend.auth

import com.aktcl.aron.contract.Role
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Enrolment and device management PARKED (owner, 2026-12-05; platform `DeviceManagement`, docs/parked-enrolment-device-management.md): a field app
 * signs in with username and password alone on any phone. Every case here is the parked twin of a case in [LoginTest], which keeps proving the
 * same paths with the switch on (the stored settings are the strict ones on purpose: parked must win over them).
 */
class LoginParkedTest {
    private val strict = mapOf("cfg.device.require_enrolled" to JsonPrimitive(true), "cfg.auth.bind_otp_required" to JsonPrimitive(true))
    private val made = mutableListOf<AuthFixture>()
    private fun parked() = AuthFixture(strict, deviceManagement = false).also { made += it }

    @org.junit.jupiter.api.AfterEach
    fun closeFixtures() { made.forEach { it.close() }; made.clear() }

    @Test
    fun anUnknownPhoneSignsInWithThePasswordAloneAndIsRecorded() {
        val f = parked()
        val newPhone = UUID.randomUUID().toString()
        testApplication {
            application { f.application(this) }
            val r = client.login("sr334001", "correct horse 1", newPhone)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val b = json(r.bodyAsText())
            assertEquals("ok", b["status"]!!.jsonPrimitive.content)
            assertEquals(JsonNull, b["bind_token"])
            assertEquals(false, b["device_management"]!!.jsonPrimitive.boolean)
            // The phone is recorded (so the session and the sync have a device to name) and holds a refresh grant like any phone.
            assertTrue(b["refresh_token"] !is JsonNull && b["upload_refresh_token"] !is JsonNull, "a recorded phone gets its refresh grants")
            assertEquals(f.devices.findByUuid(newPhone)!!.id, b["device"]!!.jsonObject["device_id"]!!.jsonPrimitive.content.toLong())
            // The API serves it, and says the state.
            val me = client.get("/v1/me") { bearerAuth(b["access_token"]!!.jsonPrimitive.content); header("X-Device-Id", newPhone) }
            assertEquals(HttpStatusCode.OK, me.status, me.bodyAsText())
            assertEquals(false, json(me.bodyAsText())["device_management"]!!.jsonPrimitive.boolean)
        }
    }

    @Test
    fun aWrongPasswordRecordsNoPhoneAndCountsAsBefore() {
        val f = parked()
        val newPhone = UUID.randomUUID().toString()
        testApplication {
            application { f.application(this) }
            val r = client.login("sr334001", "wrong password", newPhone)
            assertEquals("ERR_AUTH_INVALID_CREDENTIALS", json(r.bodyAsText()).code)
            assertEquals(null, f.devices.findByUuid(newPhone), "an outsider cannot fill the device table")
            // Lockout is untouched by the switch: the tenth failure locks (cfg.auth.lockout_attempts).
            repeat(9) { client.login("sr334001", "wrong password", newPhone) }
            assertEquals("ERR_AUTH_ACCOUNT_LOCKED", json(client.login("sr334001", "correct horse 1", newPhone).bodyAsText()).code)
        }
    }

    @Test
    fun anUnboundUserGetsNoBindStepAndAChangedPhoneJustSignsIn() {
        val f = parked()
        f.unbindAll()
        val second = UUID.randomUUID().toString()
        testApplication {
            application { f.application(this) }
            val first = json(client.login("sr334001", "correct horse 1", f.srDevice).bodyAsText())
            assertEquals("ok", first["status"]!!.jsonPrimitive.content)
            assertEquals(JsonNull, first["bind_token"])
            val other = json(client.login("sr334001", "correct horse 1", second).bodyAsText())
            assertEquals("ok", other["status"]!!.jsonPrimitive.content)
            assertNotEquals(first["device"]!!.jsonObject["device_id"], other["device"]!!.jsonObject["device_id"])
        }
    }

    @Test
    fun aSuspendedOrRevokedPhoneIsNotRefusedAtLoginOrAtTheGuard() {
        val f = parked()
        val suspended = "8a1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c12"
        val revoked = "8a1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c13"
        f.addDevice(DeviceRecord(503, suspended, "suspended", "sr", null))
        f.addDevice(DeviceRecord(505, revoked, "revoked", "sr", null))
        testApplication {
            application { f.application(this) }
            for (phone in listOf(suspended, revoked)) {
                val b = json(client.login("sr334001", "correct horse 1", phone).bodyAsText())
                assertEquals("ok", b["status"]?.jsonPrimitive?.content, b.toString())
                val me = client.get("/v1/me") { bearerAuth(b["access_token"]!!.jsonPrimitive.content); header("X-Device-Id", phone) }
                assertEquals(HttpStatusCode.OK, me.status, me.bodyAsText())
            }
        }
    }

    @Test
    fun theRestOfTheLoginRulesHold() {
        val f = parked()
        f.addUser(f.user(1002, "sr334002", Role.SR, "disabled"))
        testApplication {
            application { f.application(this) }
            val phone = UUID.randomUUID().toString()
            // device_uuid is still required from an app client, a disabled user is still refused, an app still serves its own role only.
            assertEquals(HttpStatusCode.BadRequest, client.login("sr334001", "correct horse 1", null).status)
            assertEquals("ERR_AUTH_USER_DISABLED", json(client.login("sr334002", "correct horse 1", phone).bodyAsText()).code)
            assertEquals("ERR_FORBIDDEN", json(client.login("tso5012", "correct horse 1", phone, client = "app_sr").bodyAsText()).code)
            assertEquals(null, f.devices.findByUuid(phone), "a refused login records no phone")
        }
    }

    @Test
    fun withTheSwitchOnTheStrictSettingsRefuseAsTheyAlwaysDid() {
        val f = AuthFixture(strict).also { made += it }
        f.unbindAll()
        testApplication {
            application { f.application(this) }
            assertEquals("ERR_DEVICE_NOT_ENROLLED", json(client.login("sr334001", "correct horse 1", UUID.randomUUID().toString()).bodyAsText()).code)
            val b = json(client.login("sr334001", "correct horse 1", f.srDevice).bodyAsText())
            assertEquals("bind_required", b["status"]!!.jsonPrimitive.content)
            assertEquals(true, b["device_management"]!!.jsonPrimitive.boolean)
        }
    }
}
