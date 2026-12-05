package com.aktcl.aron.backend.auth

import com.aktcl.aron.contract.Role
import java.time.Instant

/** Credential view of an `app_user` row (docs/24 s12.1). */
data class UserRecord(
    val id: Long,
    val username: String,
    val fullName: String,
    val role: Role,
    /** `active`, `disabled` (anything but active refuses a full login). */
    val status: String,
    val locale: String,
    val designation: String?,
    val passwordHash: String?,
    val scopeVersion: Long,
    val mustChangePassword: Boolean,
    /** A confirmed TOTP enrolment (`app_user.mfa_enabled`): the web login asks for a code whatever the role. */
    val mfaEnabled: Boolean = false,
    /**
     * When the temporary password ([mustChangePassword]) stops working (`app_user.temp_password_expires_at`, V0353); null = no expiry (every account
     * that existed before V0353, and every account whose password the user chose).
     */
    val tempPasswordExpiresAt: Instant? = null,
)

/** Login view of a `device` row and the caller's binding to it (docs/24 s8.7). */
data class DeviceRecord(
    val id: Long,
    val uuid: String,
    val state: String,
    val flavour: String?,
    /** Device public key (JWK JSON) when enrolled; proofs are verified against it. */
    val publicKeyJwk: String?,
)

interface UserStore {
    /** Case-insensitive lookup. */
    fun findByUsername(username: String): UserRecord?
    fun findById(id: Long): UserRecord?
    /** Drops any per-replica cache of this user's gate (scope version, temporary password) after a change. */
    fun invalidate(userId: Long) {}
}

interface DeviceStore {
    fun findByUuid(uuid: String): DeviceRecord?
    /** The user's active binding ordinal on this device, or null when unbound. */
    fun bindOrdinal(userId: Long, deviceId: Long): Int?

    /**
     * Device management parked (`ServerConfig.deviceManagement` false): records the phone [uuid] of a login whose password matched, so the session,
     * the sync and the audit trail have a device row to name. The row has NO key and no enrolment token (thumbprint `parked:<uuid>`): it is a record of
     * the identifier, never a credential, and it counts as not enrolled once the switch is back on. An existing row is returned as it is. Null where
     * the store has no device table (the phone then signs in without a refresh grant, as an unknown phone always did).
     */
    fun registerParked(uuid: String, flavour: String, appVersion: String?): DeviceRecord? = null
}

enum class Grant(val wire: String) { FULL("full"), UPLOAD("upload") }

data class NewFamily(
    val userId: Long,
    val deviceId: Long?,
    val grant: Grant,
    val flavour: String,
    val createdAt: Instant,
    /** Absolute end of the family (full grant: 90 ± 15 days); null for the idle-only upload grant. */
    val absoluteExpiresAt: Instant?,
    /** How the login that opened the family authenticated (`amr`); every refresh of it carries the same (BC-89). */
    val amr: List<String> = listOf("pwd"),
)

data class FamilyView(
    val id: Long,
    val userId: Long,
    val deviceId: Long?,
    val grant: Grant,
    val flavour: String,
    val absoluteExpiresAt: Instant?,
    val revokedAt: Instant?,
    val revokeReason: String?,
    /** The family's amr; null when the store cannot know it (no `amr` column yet, BC-89). */
    val amr: List<String>? = listOf("pwd"),
)

data class TokenView(
    val hash: String,
    val family: FamilyView,
    val expiresAt: Instant,
    val usedAt: Instant?,
    val replacedByHash: String?,
)

/**
 * Persistence of refresh families and tokens (hashes only, docs/24 s8.1). [rotate] MUST be atomic: of two callers
 * presenting the same unused token, exactly one wins.
 */
interface RefreshStore {
    fun createFamily(family: NewFamily, tokenHash: String, tokenExpiresAt: Instant): Long
    fun findToken(hash: String): TokenView?
    /** Marks [hash] used at [at] and stores the child token; false when the token was already used. */
    fun rotate(hash: String, at: Instant, childHash: String, childExpiresAt: Instant): Boolean
    /** Revokes an open family; true when this call revoked it (false when it was already revoked or unknown). */
    fun revokeFamily(familyId: Long, at: Instant, reason: String): Boolean
    /** Revokes the user's open [grant] families on one phone (by device row or, before enrolment, by device_uuid). */
    fun revokeDeviceGrant(userId: Long, deviceId: Long?, deviceUuid: String?, grant: Grant, at: Instant, reason: String)
}

/** Failed-login counters and locks per lockout key (docs/24 s8.1). */
interface LockoutStore {
    fun lockedUntil(key: String, now: Instant): Instant?
    /** Records a failure; returns the number of failures inside the window ending now. */
    fun recordFailure(key: String, now: Instant, window: java.time.Duration): Int
    /** Locks [key]; the duration doubles with every lock since the last success (15, 30, 60 ... min). */
    fun lock(key: String, now: Instant, base: java.time.Duration): Instant
    fun reset(key: String)
}
