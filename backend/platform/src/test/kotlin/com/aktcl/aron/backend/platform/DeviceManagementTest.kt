package com.aktcl.aron.backend.platform

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The one switch of enrolment and device management (docs/parked-enrolment-device-management.md): its default, its config view, its route list. */
class DeviceManagementTest {
    private val base = mapOf("ARON_ROLE" to "worker")

    @Test
    fun theSwitchIsOffUnlessTheVariableIsExactlyOne() {
        assertFalse(Settings.load(base + (DeviceManagement.ENV to "0")).deviceManagement)
        assertFalse(Settings.load(base + (DeviceManagement.ENV to "true")).deviceManagement)
        assertFalse(Settings.load(base + (DeviceManagement.ENV to "off")).deviceManagement)
        assertTrue(Settings.load(base + (DeviceManagement.ENV to "1")).deviceManagement)
        assertTrue(Settings.load(base + (DeviceManagement.ENV to " 1 ")).deviceManagement)
        assertEquals("ARON_DEVICE_MGMT_ENABLED", DeviceManagement.ENV)
    }

    @Test
    fun parkedReadsTheDeviceGatesAsOffAndLeavesEveryOtherKey() {
        val stored = RegistryDefaults(ServerEnv.PROD, mapOf("cfg.device.require_integrity" to JsonPrimitive(true)))
        assertTrue(stored.deviceManagement)
        assertTrue(stored.bool("cfg.device.require_enrolled") && stored.bool("cfg.auth.bind_otp_required"))
        assertSame(stored, stored.withDeviceManagement(true))
        val parked = stored.withDeviceManagement(false)
        assertFalse(parked.deviceManagement)
        for (k in DeviceManagement.FORCED_OFF) assertFalse(parked.bool(k), k)
        assertEquals(stored.int("cfg.auth.lockout_attempts"), parked.int("cfg.auth.lockout_attempts"))
        assertEquals(stored.value("cfg.auth.mfa_required_roles"), parked.value("cfg.auth.mfa_required_roles"))
        assertEquals(stored.configVersion(), parked.configVersion())
        // Parked stays parked however it is wrapped again.
        assertFalse(parked.withDeviceManagement(true).deviceManagement)
    }

    @Test
    fun theParkedRoutesAreTheDeviceOnesAndNothingElse() {
        fun parked(p: String) = DeviceManagement.isParkedPath(p, "/v1")
        for (p in listOf(
            "/v1/devices/enrol", "/v1/devices/nonce", "/v1/devices/me/policy", "/v1/devices/me/status", "/v1/devices/me/commands", "/v1/devices/me/commands/7/ack",
            "/v1/admin/devices", "/v1/admin/devices/12", "/v1/admin/devices/12/replace", "/v1/admin/devices/12/lab-exemption", "/v1/admin/enrolment-tokens",
            "/v1/admin/enrolment-tokens/3/revoke", "/v1/admin/device-otps", "/v1/supervisor/device-otps", "/v1/admin/mdm/devices", "/v1/admin/mdm/policies/4",
            "/v1/auth/bind-device", "/v1//admin//devices/", "/v1/admin/%64evices",
        )) assertTrue(parked(p), p)
        for (p in listOf(
            "/v1/devices/me/push-token", "/v1/auth/login", "/v1/auth/mfa/enrol", "/v1/admin/programmes/5/enrolments", "/v1/admin/devices-report", "/v1/me",
            "/v1/admin/device-otps-export", "/admin/devices", "/v2/admin/devices", "/v1/health",
        )) assertFalse(parked(p), p)
    }
}
