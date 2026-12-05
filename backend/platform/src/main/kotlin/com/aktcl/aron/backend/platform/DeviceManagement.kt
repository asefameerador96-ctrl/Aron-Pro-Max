package com.aktcl.aron.backend.platform

import com.aktcl.aron.contract.ProblemCode
import io.ktor.http.decodeURLPart
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.path
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Enrolment and device management are PARKED (owner, 2026-12-05, D-OWNER-PARK-DEVICES-01): the code stays, ONE server switch
 * turns it off, and off is the default in every environment. The switch is the environment variable [ENV] (`1` = on) read by
 * [Settings.deviceManagement]; the server asks it only through [ServerConfig.deviceManagement].
 *
 * While parked:
 *  - the routes in [PARKED_PREFIXES] answer 404 `ERR_NOT_FOUND` (the ordinary problem format) before any other check;
 *  - `cfg.device.require_enrolled`, `cfg.device.require_integrity` and `cfg.auth.bind_otp_required` read as false whatever
 *    is stored ([ParkedDeviceConfig]), so no login, refresh, push registration or upload is refused or held for its phone;
 *  - a field app signs in with username and password on any phone: an unknown phone is recorded at login, a suspended or
 *    revoked phone is not refused, and no code is asked (backend:auth `LoginService`).
 *
 * Bringing it back: docs/parked-enrolment-device-management.md.
 */
object DeviceManagement {
    const val ENV = "ARON_DEVICE_MGMT_ENABLED"

    /** What the parked routes answer; one text, so a test and a client can tell "parked" from an unknown id. */
    const val PARKED_DETAIL = "enrolment and device management are switched off"

    /** Path prefixes under the API base path (a prefix matches itself and everything below it). `/devices/me/push-token` is NOT parked: push stays. */
    val PARKED_PREFIXES: List<String> = listOf(
        "/devices/enrol", "/devices/nonce", "/devices/me/policy", "/devices/me/status", "/devices/me/commands",
        "/admin/devices", "/admin/enrolment-tokens", "/admin/device-otps", "/supervisor/device-otps", "/admin/mdm",
        "/auth/bind-device",
    )

    /** Config keys that read as off while parked. */
    val FORCED_OFF: Set<String> = setOf("cfg.device.require_enrolled", "cfg.device.require_integrity", "cfg.auth.bind_otp_required")

    /** True when [path] (as received, with the API base path) is one of the parked routes. Judged on the path the router matches: decoded segments, empty ones dropped. */
    fun isParkedPath(path: String, basePath: String): Boolean {
        val segments = path.split('/').filter { it.isNotEmpty() }.map { seg -> runCatching<String> { seg.decodeURLPart() }.getOrDefault(seg) }
        val full = segments.joinToString("/", prefix = "/")
        val base = "/" + basePath.trim('/')
        if (full != base && !full.startsWith("$base/")) return false
        val rest = full.removePrefix(base)
        return PARKED_PREFIXES.any { rest == it || rest.startsWith("$it/") }
    }
}

/** [delegate] with the parked keys read as off and [deviceManagement] false. Nothing is written: the stored values come back with the switch. */
class ParkedDeviceConfig(private val delegate: ServerConfig) : ServerConfig {
    override fun value(key: String): JsonElement = if (key in DeviceManagement.FORCED_OFF) JsonPrimitive(false) else delegate.value(key)
    override fun configVersion(): Long = delegate.configVersion()
    override fun cachedConfigVersion(): Long = delegate.cachedConfigVersion()
    override val deviceManagement: Boolean get() = false
}

/** [this] as the server must read it for the switch: itself when device management is on, [ParkedDeviceConfig] when parked. */
fun ServerConfig.withDeviceManagement(enabled: Boolean): ServerConfig = if (enabled || !deviceManagement) this else ParkedDeviceConfig(this)

/** Parked: every parked route answers 404 before authentication, rate limits or any handler. Installed only when the switch is off. */
fun Application.installParkedDeviceRoutes(basePath: String) {
    intercept(ApplicationCallPipeline.Plugins) {
        if (DeviceManagement.isParkedPath(call.request.path(), basePath)) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, DeviceManagement.PARKED_DETAIL)
    }
}
