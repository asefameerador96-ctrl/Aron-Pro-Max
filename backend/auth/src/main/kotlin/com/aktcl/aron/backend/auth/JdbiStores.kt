package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AdminModules
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.PortalGrants
import com.aktcl.aron.backend.platform.ScopeVersionLookup
import com.aktcl.aron.contract.Role
import org.jdbi.v3.core.Handle
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

// SQL of backend:auth against the db lane's tables (V0002: app_user, refresh_family, refresh_token, auth_lockout).
// Bind parameters only (docs/24 s2.5).

internal fun ResultSet.instant(col: String): Instant? = getObject(col, OffsetDateTime::class.java)?.toInstant()
internal fun Instant.odt(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)
private val HEX = HexFormat.of()

/** `app_user` reads, plus a short per-replica cache of `scope_version` for the bearer guard. */
class JdbiUserStore(private val db: Database, private val clock: AronClock = AronClock.SYSTEM, private val svCacheMs: Long = 10_000) :
    UserStore, ScopeVersionLookup, PortalGrants {
    private val cols = "id, username, full_name, role, status, locale, designation, password_hash, scope_version, must_change_password, mfa_enabled, temp_password_expires_at"

    private fun map(rs: ResultSet) = UserRecord(
        id = rs.getLong("id"), username = rs.getString("username"), fullName = rs.getString("full_name"),
        role = Role.valueOf(rs.getString("role")), status = rs.getString("status"), locale = rs.getString("locale"),
        designation = rs.getString("designation"), passwordHash = rs.getString("password_hash"),
        scopeVersion = rs.getLong("scope_version"), mustChangePassword = rs.getBoolean("must_change_password"),
        mfaEnabled = rs.getBoolean("mfa_enabled"), tempPasswordExpiresAt = rs.instant("temp_password_expires_at"),
    )

    override fun findByUsername(username: String): UserRecord? = db.jdbi.withHandle<UserRecord?, Exception> { h ->
        h.createQuery("SELECT $cols FROM app.app_user WHERE lower(username) = lower(:u)").bind("u", username)
            .map { rs, _ -> map(rs) }.findOne().orElse(null)
    }

    override fun findById(id: Long): UserRecord? = db.jdbi.withHandle<UserRecord?, Exception> { h ->
        h.createQuery("SELECT $cols FROM app.app_user WHERE id = :id").bind("id", id).map { rs, _ -> map(rs) }.findOne().orElse(null)
    }

    private data class Gate(val sv: Long?, val mustChange: Boolean, val at: Long)
    private val gateCache = ConcurrentHashMap<Long, Gate>()

    private fun gate(userId: Long): Gate {
        val now = clock.now().toEpochMilli()
        gateCache[userId]?.let { if (now - it.at < svCacheMs) return it }
        val g = db.jdbi.withHandle<Gate, Exception> { h ->
            h.createQuery("SELECT scope_version, must_change_password FROM app.app_user WHERE id = :id").bind("id", userId)
                .map { rs, _ -> Gate(rs.getLong(1), rs.getBoolean(2), now) }.findOne().orElse(Gate(null, false, now))
        }
        if (gateCache.size > 100_000) gateCache.clear()
        gateCache[userId] = g
        return g
    }

    override fun current(userId: Long): Long? = gate(userId).sv

    override fun mustChangePassword(userId: Long): Boolean = gate(userId).mustChange

    override fun invalidate(userId: Long) { gateCache.remove(userId) }

    private data class DeviceGate(val status: String?, val at: Long)
    private val deviceCache = ConcurrentHashMap<Long, DeviceGate>()

    override fun deviceStatus(deviceId: Long): String? {
        val now = clock.now().toEpochMilli()
        deviceCache[deviceId]?.let { if (now - it.at < svCacheMs) return it.status }
        val status = db.jdbi.withHandle<String?, Exception> { h ->
            h.createQuery("SELECT status FROM app.device WHERE id = :id").bind("id", deviceId).mapTo(String::class.java).findOne().orElse(null)
        }
        if (deviceCache.size > 100_000) deviceCache.clear()
        deviceCache[deviceId] = DeviceGate(status, now)
        return status
    }

    private data class Grants(val permissions: Set<String>, val at: Long)
    private val grantCache = ConcurrentHashMap<String, Grants>()

    /** `app.role_grant_map` rows of the role, cached for [svCacheMs] (Q5: a grant or revoke holds within seconds). */
    override fun rolePermissions(role: String): Set<String> {
        val now = clock.now().toEpochMilli()
        grantCache[role]?.let { if (now - it.at < svCacheMs) return it.permissions }
        val perms = db.jdbi.withHandle<Set<String>, Exception> { h ->
            h.createQuery("SELECT permission FROM app.role_grant_map WHERE role = :r").bind("r", role).mapTo(String::class.java).list().toSet()
        }
        grantCache[role] = Grants(perms, now)
        return perms
    }
    /**
     * D-ROLES-02: whether db's grant tables exist (docs/requests/db-backend-authz-roles.md B, C). Once true it stays true;
     * while false it is probed again at most once a minute, so a replica that started before the migration still turns
     * the gate on (checker row 2, N2).
     */
    @Volatile private var grantsLiveSeen = false
    @Volatile private var grantsProbedAt = Long.MIN_VALUE

    private val grantsLive: Boolean get() {
        if (grantsLiveSeen) return true
        val now = clock.now().toEpochMilli()
        if (grantsProbedAt != Long.MIN_VALUE && now - grantsProbedAt < 60_000) return false
        grantsProbedAt = now
        val found = db.jdbi.withHandle<Boolean, Exception> { h ->
            h.createQuery("SELECT to_regclass('app.user_module_grant') IS NOT NULL AND to_regclass('app.user_brand_scope') IS NOT NULL")
                .mapTo(Boolean::class.java).one()
        }
        // One-way latch (round 2, N-b): a slower probe that saw the schema before the migration never turns it off again.
        if (found) grantsLiveSeen = true
        return found
    }

    override fun live(): Boolean = grantsLive

    override fun portalGrantsLive(): Boolean = grantsLive

    override fun modules(userId: Long): Map<String, String> = db.jdbi.withHandle<Map<String, String>, Exception> { h ->
        h.createQuery("SELECT module, access FROM app.user_module_grant WHERE user_id = :u ORDER BY module").bind("u", userId)
            .map { rs, _ -> rs.getString(1) to rs.getString(2) }.list()
            .filter { (m, a) -> m in AdminModules.ALL && (a == "r" || a == "w") }.toMap()
    }

    override fun brands(userId: Long): List<Long> = db.jdbi.withHandle<List<Long>, Exception> { h ->
        h.createQuery("SELECT brand_id FROM app.user_brand_scope WHERE user_id = :u ORDER BY brand_id").bind("u", userId).mapTo(Long::class.java).list()
    }

    /**
     * D-AUTHZ-GEO-CLAIM-01: the scope rows valid on [onDate] by level, plus the routes assigned to the user on that date; the
     * national levels of ReachCalculator (by role, or a `national` row) are `{"national": []}`. Keep [GEO_NATIONAL_ROLES] in
     * step with ReachCalculator's national roles; the claim is informational, reach is still resolved on the server.
     */
    override fun geo(userId: Long, role: Role, onDate: LocalDate): Map<String, List<Long>> {
        if (role in GEO_NATIONAL_ROLES) return mapOf("national" to emptyList())
        val valid = "valid_from <= :d AND (valid_to IS NULL OR valid_to > :d)"
        val rows = db.jdbi.withHandle<List<Pair<String, Long>>, Exception> { h ->
            h.createQuery("SELECT node_type, node_id FROM app.user_scope WHERE user_id = :u AND $valid UNION SELECT 'route', route_id FROM app.route_assignment WHERE user_id = :u AND $valid")
                .bind("u", userId).bind("d", onDate).map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list()
        }
        if (rows.any { it.first == "national" }) return mapOf("national" to emptyList())
        return rows.groupBy({ it.first }, { it.second }).mapValues { (_, ids) -> ids.distinct().sorted() }.toSortedMap()
    }
}

/** Refresh families and hashed tokens; rotation is atomic (the unused-token update and the child insert commit together). */
class JdbiRefreshStore(private val db: Database) : RefreshStore {
    /**
     * Whether app.refresh_family has the `amr` column (BC-89, docs/requests/backend-core-refresh-family-amr.md). Until
     * the db lane ships it, families are stored without it and every refresh says ["pwd"], as before. Looked up once
     * per process: the migration runs before the API restarts on a deploy.
     */
    private val hasAmr: Boolean by lazy {
        db.jdbi.withHandle<Boolean, Exception> { h ->
            h.createQuery("SELECT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'app' AND table_name = 'refresh_family' AND column_name = 'amr')")
                .mapTo(Boolean::class.java).one()
        }
    }

    override fun createFamily(family: NewFamily, tokenHash: String, tokenExpiresAt: Instant): Long = db.jdbi.inTransaction<Long, Exception> { h ->
        // The upload grant has no absolute end (idle only); the column is NOT NULL, so it carries a far horizon.
        val absolute = family.absoluteExpiresAt ?: family.createdAt.plus(Duration.ofDays(UPLOAD_HORIZON_DAYS))
        val amrCol = if (hasAmr) ", amr" else ""
        val amrVal = if (hasAmr) ", :amr" else ""
        val q = h.createQuery(
            """INSERT INTO app.refresh_family (user_id, device_id, client, grant_kind, created_at, sliding_expires_at, absolute_expires_at$amrCol)
               VALUES (:u, :d, :c, :g, :at, :sl, :abs$amrVal) RETURNING id""",
        ).bind("u", family.userId).bind("d", family.deviceId).bind("c", clientOf(family.flavour)).bind("g", family.grant.wire)
            .bind("at", family.createdAt.odt()).bind("sl", tokenExpiresAt.odt()).bind("abs", absolute.odt())
        if (hasAmr) q.bindArray("amr", String::class.java, family.amr)
        val id = q.mapTo(Long::class.java).one()
        insertToken(h, id, tokenHash, family.createdAt, tokenExpiresAt)
        id
    }

    private fun insertToken(h: Handle, familyId: Long, hash: String, at: Instant, expires: Instant): Long =
        h.createQuery("INSERT INTO app.refresh_token (family_id, token_sha256, created_at, expires_at) VALUES (:f, :h, :at, :e) RETURNING id")
            .bind("f", familyId).bind("h", HEX.parseHex(hash)).bind("at", at.odt()).bind("e", expires.odt()).mapTo(Long::class.java).one()

    override fun findToken(hash: String): TokenView? = db.jdbi.withHandle<TokenView?, Exception> { h ->
        h.createQuery(
            """SELECT t.expires_at, t.used_at, encode(c.token_sha256, 'hex') AS child,
                      f.id AS fid, f.user_id, f.device_id, f.client, f.grant_kind, f.absolute_expires_at, f.revoked_at, f.revoke_reason,
                      ${if (hasAmr) "f.amr" else "NULL::text[] AS amr"}
               FROM app.refresh_token t
               JOIN app.refresh_family f ON f.id = t.family_id
               LEFT JOIN app.refresh_token c ON c.id = t.replaced_by_id
               WHERE t.token_sha256 = :h""",
        ).bind("h", HEX.parseHex(hash)).map { rs, _ ->
            val grant = if (rs.getString("grant_kind") == "upload") Grant.UPLOAD else Grant.FULL
            val abs = rs.instant("absolute_expires_at")
            TokenView(
                hash = hash,
                family = FamilyView(
                    id = rs.getLong("fid"), userId = rs.getLong("user_id"), deviceId = rs.getObject("device_id") as Long?,
                    grant = grant, flavour = flavourOf(rs.getString("client")),
                    absoluteExpiresAt = if (grant == Grant.UPLOAD) null else abs,
                    revokedAt = rs.instant("revoked_at"), revokeReason = rs.getString("revoke_reason"),
                    amr = if (hasAmr) amrOf(rs.getArray("amr")) else null,
                ),
                expiresAt = rs.instant("expires_at")!!, usedAt = rs.instant("used_at"), replacedByHash = rs.getString("child"),
            )
        }.findOne().orElse(null)
    }

    override fun rotate(hash: String, at: Instant, childHash: String, childExpiresAt: Instant): Boolean = try {
        db.jdbi.inTransaction<Boolean, Exception> { h ->
            val familyId = h.createQuery("SELECT family_id FROM app.refresh_token WHERE token_sha256 = :h AND used_at IS NULL FOR UPDATE")
                .bind("h", HEX.parseHex(hash)).mapTo(Long::class.java).findOne().orElse(null) ?: return@inTransaction false
            val child = insertToken(h, familyId, childHash, at, childExpiresAt)
            h.createUpdate("UPDATE app.refresh_token SET used_at = :at, replaced_by_id = :c WHERE token_sha256 = :h")
                .bind("at", at.odt()).bind("c", child).bind("h", HEX.parseHex(hash)).execute()
            h.createUpdate("UPDATE app.refresh_family SET last_used_at = :at, sliding_expires_at = :sl WHERE id = :f")
                .bind("at", at.odt()).bind("sl", childExpiresAt.odt()).bind("f", familyId).execute()
            true
        }
    } catch (e: org.jdbi.v3.core.statement.UnableToExecuteStatementException) {
        // A concurrent rotation of the same token won (unique child hash): the caller applies the replay rule.
        if ((e.cause as? java.sql.SQLException)?.sqlState == "23505") false else throw e
    }

    override fun revokeFamily(familyId: Long, at: Instant, reason: String): Boolean =
        db.jdbi.withHandle<Boolean, Exception> { h ->
            h.createUpdate("UPDATE app.refresh_family SET revoked_at = :at, revoke_reason = :r WHERE id = :f AND revoked_at IS NULL")
                .bind("at", at.odt()).bind("r", reason).bind("f", familyId).execute() == 1
        }

    override fun revokeDeviceGrant(userId: Long, deviceId: Long?, deviceUuid: String?, grant: Grant, at: Instant, reason: String) {
        if (deviceId == null && deviceUuid == null) return
        db.jdbi.useHandle<Exception> { h ->
            h.createUpdate(
                """
                UPDATE app.refresh_family SET revoked_at = :at, revoke_reason = :r
                WHERE user_id = :u AND grant_kind = :g AND revoked_at IS NULL
                  AND (device_id = CAST(:d AS bigint) OR device_uuid = CAST(:du AS uuid))
                """.trimIndent(),
            ).bind("at", at.odt()).bind("r", reason).bind("u", userId).bind("g", grant.wire).bind("d", deviceId).bind("du", deviceUuid).execute()
        }
    }

    companion object {
        const val UPLOAD_HORIZON_DAYS = 3650L
        fun clientOf(flavour: String) = if (flavour == "web") "web" else "app_$flavour"
        fun flavourOf(client: String) = client.removePrefix("app_")
        /** The stored amr, known methods only and in the token's order; a family without one says ["pwd"]. */
        fun amrOf(a: java.sql.Array?): List<String> {
            val stored = (a?.array as Array<*>?)?.map { it.toString() }.orEmpty()
            return if ("mfa" in stored) listOf("pwd", "mfa") else listOf("pwd")
        }
    }
}

/** Lockout counters in `app.auth_lockout`, shared by every replica (fixed window from `window_started_at`). */
class JdbiLockoutStore(private val db: Database) : LockoutStore {
    override fun lockedUntil(key: String, now: Instant): Instant? = db.jdbi.withHandle<Instant?, Exception> { h ->
        h.createQuery("SELECT locked_until FROM app.auth_lockout WHERE lock_key = :k AND locked_until > :now")
            .bind("k", key).bind("now", now.odt()).map { rs, _ -> rs.instant("locked_until") }.findOne().orElse(null)
    }

    override fun recordFailure(key: String, now: Instant, window: Duration): Int = db.jdbi.withHandle<Int, Exception> { h ->
        // Keeps the table bounded (AUD-SEC-02): rows idle for a day and not locked are dropped, a few per failure.
        h.createUpdate(
            """DELETE FROM app.auth_lockout WHERE lock_key IN (SELECT lock_key FROM app.auth_lockout
                 WHERE updated_at < :idle AND (locked_until IS NULL OR locked_until <= :now) LIMIT 20)""",
        ).bind("idle", now.minus(Duration.ofDays(1)).odt()).bind("now", now.odt()).execute()
        h.createQuery(
            """INSERT INTO app.auth_lockout AS l (lock_key, failures, window_started_at, updated_at) VALUES (:k, 1, :now, :now)
               ON CONFLICT (lock_key) DO UPDATE SET
                 failures = CASE WHEN l.window_started_at <= :start THEN 1 ELSE l.failures + 1 END,
                 window_started_at = CASE WHEN l.window_started_at <= :start THEN :now ELSE l.window_started_at END,
                 updated_at = :now
               RETURNING failures""",
        ).bind("k", key).bind("now", now.odt()).bind("start", now.minus(window).odt()).mapTo(Int::class.java).one()
    }

    override fun lock(key: String, now: Instant, base: Duration): Instant = db.jdbi.withHandle<Instant, Exception> { h ->
        h.createQuery(
            """UPDATE app.auth_lockout SET
                 locked_until = :now + make_interval(secs => least(:base * power(2, least(lock_count, 10)), 7200)),
                 lock_count = lock_count + 1, failures = 0, updated_at = :now
               WHERE lock_key = :k AND (locked_until IS NULL OR locked_until <= :now) RETURNING locked_until""",
        ).bind("k", key).bind("now", now.odt()).bind("base", base.seconds.toDouble()).map { rs, _ -> rs.instant("locked_until")!! }.findOne()
            .orElseGet { lockedUntil(key, now) ?: now }
    }

    override fun reset(key: String) {
        db.jdbi.useHandle<Exception> { h -> h.createUpdate("DELETE FROM app.auth_lockout WHERE lock_key = :k").bind("k", key).execute() }
    }
}

private val PARKED_APP_VERSION = Regex("^[0-9]{1,3}[.][0-9]{1,3}[.][0-9]{1,3}[+][0-9]{1,10}$")

/** Enrolled phones (`app.device`, V0010) and their active bindings (`app.device_binding`). */
class JdbiDeviceStore(private val db: Database) : DeviceStore {
    override fun findByUuid(uuid: String): DeviceRecord? = db.jdbi.withHandle<DeviceRecord?, Exception> { h ->
        h.createQuery("SELECT id, device_uuid::text, status, flavour, public_key_jwk::text FROM app.device WHERE device_uuid = CAST(:u AS uuid)")
            .bind("u", uuid).map { rs, _ -> DeviceRecord(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)) }
            .findOne().orElse(null)
    }

    override fun bindOrdinal(userId: Long, deviceId: Long): Int? = db.jdbi.withHandle<Int?, Exception> { h ->
        h.createQuery("SELECT bind_ordinal FROM app.device_binding WHERE user_id = :u AND device_id = :d AND status = 'active'")
            .bind("u", userId).bind("d", deviceId).mapTo(Int::class.javaObjectType).findOne().orElse(null)
    }

    override fun registerParked(uuid: String, flavour: String, appVersion: String?): DeviceRecord? {
        val id = runCatching { java.util.UUID.fromString(uuid) }.getOrNull() ?: return null
        if (flavour !in setOf("sr", "amo", "tso")) return null
        val version = appVersion?.takeIf { PARKED_APP_VERSION.matches(it) }
        db.jdbi.useHandle<Exception> { h ->
            // The placeholder key is not a point of P-256, so it parses to no key: nothing can be proved with it and nothing is asked of it while parked.
            h.createUpdate(
                """
                INSERT INTO app.device (device_uuid, flavour, app_package, status, device_owner, lockdown_level, trust_level, public_key_jwk, public_key_thumbprint,
                                        attestation_summary, app_signing_cert_sha256, app_version, last_contact_at)
                VALUES (:u, :f, :pkg, 'active', false, 'dev', 'normal', CAST(:jwk AS jsonb), :thumb, CAST(:att AS jsonb), decode(repeat('00', 32), 'hex'), :ver, now())
                ON CONFLICT (device_uuid) DO NOTHING
                """,
            ).bind("u", id).bind("f", flavour).bind("pkg", "com.aktcl.aron.$flavour")
                .bind("jwk", """{"kty": "EC", "crv": "P-256", "x": "parked-no-key", "y": "parked-no-key"}""").bind("thumb", "parked:$id")
                .bind("att", """{"parked": true}""").bind("ver", version).execute()
        }
        return findByUuid(id.toString())
    }
}

/** No phone known (tests and tools without device tables); `cfg.device.require_enrolled` decides the rest. */
object NoDevices : DeviceStore {
    override fun findByUuid(uuid: String): DeviceRecord? = null
    override fun bindOrdinal(userId: Long, deviceId: Long): Int? = null
}

/** The levels whose reach is national by role (ReachCalculator.nationalRoles, backend:masterdata): their `geo` claim is `{"national": []}`. */
internal val GEO_NATIONAL_ROLES = setOf(Role.TOP, Role.NATIONAL, Role.BRAND, Role.ANALYST, Role.SUPPORT, Role.ADMIN, Role.SUPERADMIN)
