package com.aktcl.aron.backend.auth

import com.aktcl.aron.contract.Role
import kotlinx.serialization.Serializable

// Mirrors of contract/openapi.yaml schemas (LoginRequest, LoginResponse, RefreshRequest, TokenPair, Jwks, Me, ...).
// Member names are the wire names. When shared:contract publishes these DTOs, this file is replaced by them.

private val USERNAME = Regex("^[A-Za-z][A-Za-z0-9._-]{2,39}$")
internal val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

@Serializable
data class LoginRequest(val username: String, val password: String, val client: String, val device_uuid: String? = null) {
    init {
        require(USERNAME.matches(username)) { "/username: pattern" }
        require(password.length in 1..128) { "/password: length" }
        require(client in setOf("app_sr", "app_amo", "app_tso", "web")) { "/client: enum" }
        require(device_uuid == null || UUID_V4.matches(device_uuid)) { "/device_uuid: pattern" }
    }
}

@Serializable
data class UserSummary(val user_id: Long, val username: String, val full_name: String, val role: Role, val designation: String?, val locale: String)

@Serializable
data class NodeRef(val type: String, val id: Long, val code: String? = null, val name: String? = null)

@Serializable
data class ScopeSummary(val scope_version: Long, val nodes: List<NodeRef>)

@Serializable
data class LoginDevice(val device_id: Long, val bind_ordinal: Int?, val memo_seq_block_size: Int)

@Serializable
data class LoginResponse(
    val status: String,
    val access_token: String?,
    val access_expires_at: String?,
    val refresh_token: String?,
    val refresh_expires_at: String?,
    val upload_refresh_token: String?,
    val bind_token: String?,
    val mfa_token: String?,
    val user: UserSummary,
    val scope: ScopeSummary?,
    val device: LoginDevice?,
    val config_version: Long,
    val server_time: String,
    val min_app_version_code: Int?,
    /** Web `password_change_required` only (R15): Bearer token for POST /v1/auth/change-password. */
    val password_change_token: String? = null,
    /** Contract 1.70.0: false while enrolment and device management are parked (the server switch, `ServerConfig.deviceManagement`); the apps then show no enrolment, bind or device-OTP step. */
    val device_management: Boolean = false,
)

@Serializable
data class RefreshRequest(val grant: String, val refresh_token: String? = null, val device_uuid: String? = null) {
    init {
        require(grant == "full" || grant == "upload") { "/grant: enum" }
        require(refresh_token == null || refresh_token.length in 43..64) { "/refresh_token: length" }
        require(device_uuid == null || UUID_V4.matches(device_uuid)) { "/device_uuid: pattern" }
    }
}

@Serializable
data class TokenPair(
    val access_token: String,
    val access_expires_at: String,
    val refresh_token: String?,
    val refresh_expires_at: String,
    val scope_version: Long,
    val server_time: String,
)

@Serializable
data class JwkEcPublic(val kty: String, val crv: String, val x: String, val y: String, val kid: String, val use: String, val alg: String)

@Serializable
data class Jwks(val keys: List<JwkEcPublic>)

@Serializable
data class Me(val user: UserSummary, val permissions: List<String>, val scope: ScopeSummary, val pii: Boolean, val mfa_enabled: Boolean, val menus: List<kotlinx.serialization.json.JsonElement>? = null,
    /** End of the caller's PII reveal window while [pii] is true, else null (D-AUTHZ-PII). */
    val pii_until: String? = null,
    /** D-ROLES-02: ADMIN its token's module grants, SUPERADMIN every module at `w`; absent for other roles and before the grants are deployed. */
    val modules: Map<String, String>? = null,
    /** D-ROLES-02: a BRAND user's brand node ids (its token's claim); absent for other roles. */
    val brands: List<Long>? = null,
    /** tso-manual B1 (D-TSO-MAN-22): the caller works the support desk (permission `support.ticket.manage`; an ADMIN also needs module `support` at `w`, R-W-09). */
    val support_desk: Boolean = false,
    /** Contract 1.70.0: false while enrolment and device management are parked; the portal then lists and serves none of their pages. */
    val device_management: Boolean = false,
)

/** POST /v1/auth/reauth (contract ReauthRequest; never logged): the password, and a TOTP code for an MFA user. */
@Serializable
data class ReauthRequest(val password: String, val code: String? = null) {
    init {
        require(password.length in 1..128) { "/password: length" }
        require(code == null || Regex("^[0-9]{6}$").matches(code)) { "/code: pattern" }
    }

    override fun toString() = "ReauthRequest(***)"
}

/** Contract ReauthResponse: a web access token whose `pii` claim holds until [pii_until]. */
@Serializable
data class ReauthResponse(val access_token: String, val access_expires_at: String, val pii_until: String)

/** POST /v1/auth/change-password (contract ChangePasswordRequest; never logged). */
@Serializable
data class ChangePasswordRequest(val current_password: String, val new_password: String) {
    init {
        require(current_password.length in 1..128) { "/current_password: length" }
        require(new_password.length in 8..128) { "/new_password: length" }
    }

    override fun toString() = "ChangePasswordRequest(***)"
}

/** POST /v1/auth/bind-device (contract BindDeviceRequest; the OTP is never logged). */
@Serializable
data class BindDeviceRequest(val device_uuid: String, val otp: String) {
    init {
        require(UUID_V4.matches(device_uuid)) { "/device_uuid: pattern" }
        require(Regex("^[0-9]{4,8}$").matches(otp)) { "/otp: pattern" }
    }

    override fun toString() = "BindDeviceRequest(device_uuid=$device_uuid, otp=***)"
}

/** POST /v1/auth/logout (contract LogoutRequest). */
@Serializable
data class LogoutRequest(val scope: String, val refresh_token: String? = null) {
    init {
        require(scope in setOf("session", "upload", "all")) { "/scope: enum" }
        require(refresh_token == null || refresh_token.length in 43..64) { "/refresh_token: length" }
    }

    override fun toString() = "LogoutRequest(scope=$scope)"
}
