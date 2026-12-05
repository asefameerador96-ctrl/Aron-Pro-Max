package com.aktcl.aron.backend.platform

import com.aktcl.aron.contract.ProblemCode
import io.ktor.http.decodeURLPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.routing.Route
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingResolveContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Current scope_version of a user, or null when the user does not exist (docs/24 s8.4). Implemented by auth. */
fun interface ScopeVersionLookup {
    fun current(userId: Long): Long?

    /** True while the user still holds a temporary password (only change-password is allowed then). */
    fun mustChangePassword(userId: Long): Boolean = false

    /** `app.device.status` of a token's device (`did`), null when no such device; cached like the scope version. */
    fun deviceStatus(deviceId: Long): String? = "active"

    /**
     * Admin permissions granted to a role now (`app.role_grant_map`, e.g. `finance.backdate`; Q5), cached like the scope
     * version, so a grant or a revoke holds within seconds. Read per request, never carried in the token.
     */
    fun rolePermissions(role: String): Set<String> = emptySet()

    /** True once the portal grants are deployed (D-ROLES-02, [PortalGrants.live]): ADMIN calls are then judged by [AdminModules]. */
    fun portalGrantsLive(): Boolean = false
}

/** Dependencies of the bearer guard; one instance per application. */
class AuthGuardDeps(
    val verifier: AccessTokenVerifier,
    val scopeVersions: ScopeVersionLookup,
    val config: ServerConfig,
    clock: AronClock = AronClock.SYSTEM,
    /** Reveal audit rows (D-AUTHZ-PII); without it no request is ever served unmasked. */
    val piiReveals: PiiRevealLog? = null,
) {
    val perDevice = RateLimiter(config.int("cfg.api.rl.device_per_min"), 60, clock)
    val perUser = RateLimiter(config.int("cfg.api.rl.user_per_min"), 60, clock)
}

class AuthGuardConfig {
    lateinit var deps: AuthGuardDeps
    var audiences: Set<String> = setOf(Audience.API)
    /** `sync/batch` accepts an access token expired by at most 60 s (docs/24 s8.1). */
    var expiredGraceS: Long = 0
    /** A stale `sv` answers 401 ERR_SCOPE_CHANGED (s8.4); the upload grant is exempt so uploads never stall. */
    var checkScopeVersion: Boolean = true
    /** Only POST /v1/auth/change-password sets this: a temporary-password user may call nothing else (403). */
    var allowPasswordChangeRequired: Boolean = false
}

/**
 * Route guard: verifies the Bearer access token, binds phone calls to their device (`X-Device-Id` = `dvu`),
 * rejects a stale scope version, and applies the per-device (phones) or per-user (web) rate limit (s3.6).
 */
val AuthGuard = createRouteScopedPlugin("AronAuthGuard", ::AuthGuardConfig) {
    val cfg = pluginConfig
    onCall { call ->
        val authed = authenticate(call, cfg)
        // Masked until the reveal gate below, so a rate-limited call still logs who it was (checker N10).
        call.attributes.put(PrincipalKey, authed.copy(pii = false))
        val decision = if (authed.isPhone && authed.deviceUuid != null) cfg.deps.perDevice.tryAcquire("d:" + authed.deviceUuid)
        else cfg.deps.perUser.tryAcquire("u:" + authed.userId)
        if (!decision.allowed) throw decision.toProblem()
        // After the rate limit, so a refused call writes no reveal row (checker N2).
        call.attributes.put(PrincipalKey, revealGate(call, authed, cfg.deps))
    }
}

private fun authenticate(call: ApplicationCall, cfg: AuthGuardConfig): AronPrincipal {
    val header = call.request.headers["Authorization"] ?: throw ApiProblem(ProblemCode.ERR_UNAUTHENTICATED, "missing bearer token")
    if (!header.startsWith("Bearer ", ignoreCase = true)) throw ApiProblem(ProblemCode.ERR_UNAUTHENTICATED, "missing bearer token")
    val p = cfg.deps.verifier.verify(header.substring(7).trim(), cfg.audiences, cfg.expiredGraceS)
    // D-ROLES-02: the portal level is judged before anything else a handler might allow by an older deny-list.
    PortalLevels.check(p, call.request.httpMethod.value, call.request.path())
    if (p.deviceUuid != null && call.request.headers["X-Device-Id"]?.lowercase() != p.deviceUuid) {
        throw ApiProblem(ProblemCode.ERR_DEVICE_PROOF_INVALID, "X-Device-Id does not match the token")
    }
    if (cfg.checkScopeVersion) {
        val current = cfg.deps.scopeVersions.current(p.userId) ?: throw ApiProblem(ProblemCode.ERR_UNAUTHENTICATED, "unknown user")
        if (current > p.scopeVersion) throw ApiProblem(ProblemCode.ERR_SCOPE_CHANGED, "scope changed; refresh and fetch a full bundle")
        if (!cfg.allowPasswordChangeRequired && cfg.deps.scopeVersions.mustChangePassword(p.userId)) {
            throw ApiProblem(ProblemCode.ERR_AUTH_PASSWORD_CHANGE_REQUIRED, "change the temporary password first")
        }
        // AUD-SEC-01: a suspended or revoked phone loses API access within the gate cache (10 s), not at token expiry.
        // Only where the scope check runs: the upload paths (sync/batch, logout) keep taking captured rows.
        // Device management parked (ServerConfig.deviceManagement false): no phone is refused for its state; nobody can manage phones then.
        if (p.audience == Audience.API && p.deviceId != null && cfg.deps.config.deviceManagement) {
            when (cfg.deps.scopeVersions.deviceStatus(p.deviceId)) {
                "suspended" -> throw ApiProblem(ProblemCode.ERR_DEVICE_SUSPENDED, "this phone is suspended")
                "revoked", "replaced" -> throw ApiProblem(ProblemCode.ERR_DEVICE_REVOKED, "this phone is revoked")
                // A token's `did` existed when the token was issued: a missing row is a deleted phone, refused everywhere.
                null -> throw ApiProblem(ProblemCode.ERR_DEVICE_REVOKED, "unknown phone")
            }
        }
    }
    // Row 2: after the scope check, so a token minted before a grant change answers 401 ERR_SCOPE_CHANGED (refresh), not 403.
    AdminModules.check(p, call.request.httpMethod.value, call.request.path(), cfg.deps.scopeVersions.portalGrantsLive())
    requireMfaWhereNeeded(call, p, cfg.deps.config)
    // Q5: the role's current grants join whatever the token named (issued tokens name none), so p.permissions is live.
    if (p.audience != Audience.API) return p
    val granted = cfg.deps.scopeVersions.rolePermissions(p.role.wire)
    return if (granted.isEmpty()) p else p.copy(permissions = (p.permissions + granted).distinct())
}

/**
 * D-AUTHZ-PII: a token's `pii` (already limited to its `pii_until` window by the verifier) holds only for a web API
 * token whose role holds [PiiReveal.PERMISSION] now, and only once the request is in the audit log; otherwise the
 * request is served masked. GET /v1/me reports the window and serves no personal value, so it writes no row.
 */
private suspend fun revealGate(call: ApplicationCall, p: AronPrincipal, deps: AuthGuardDeps): AronPrincipal {
    if (!p.pii) return p
    val log = deps.piiReveals
    if (log == null || p.isPhone || p.audience != Audience.API || p.piiUntil == null) return p.copy(pii = false)
    if (PiiReveal.PERMISSION !in deps.scopeVersions.rolePermissions(p.role.wire)) return p.copy(pii = false)
    val path = call.request.path()
    if (path == "/v1/me") return p
    val written = runCatching {
        withContext(Dispatchers.IO) { log.read(p, call.request.httpMethod.value, path, call.attributes.getOrNull(RequestIdKey)) }
    }.isSuccess
    return if (written) p else p.copy(pii = false)
}

/**
 * AZ-1: `cfg.auth.mfa_required_roles` holds per request, not only at login and refresh. A web API token of a role in
 * the list whose `amr` lacks "mfa" (issued before the flag turned on) may still read, but every write and every read of
 * config, enrolment tokens or the audit log (it carries committed config values) answers 401 ERR_AUTH_MFA_INVALID: the web refresh refuses that family too (BC-89), so the
 * next step is a login with the code. Phones never carry the second factor (web only, s6.5) and the /v1/auth paths
 * (logout, change-password, MFA enrolment) stay open so the user can get out or finish the step.
 */
private fun requireMfaWhereNeeded(call: ApplicationCall, p: AronPrincipal, config: ServerConfig) {
    if (p.isPhone || p.audience != Audience.API || "mfa" in p.amr) return
    // Judge the path the router matches: decoded segments, empty ones dropped (`/v1/admin/%63onfig` is the config route).
    val segments = call.request.path().split('/').filter { it.isNotEmpty() }.map { seg -> runCatching<String> { seg.decodeURLPart() }.getOrDefault(seg) }
    val path = segments.joinToString("/", prefix = "/")
    if (path.startsWith("/v1/auth/") && segments.none { it == "." || it == ".." }) return
    val method = call.request.httpMethod.value
    val write = method != "GET" && method != "HEAD" && method != "OPTIONS"
    val sensitiveRead = path.startsWith("/v1/admin/config") || path.startsWith("/v1/admin/enrolment-tokens") || path.startsWith("/v1/admin/audit")
    if (!write && !sensitiveRead) return
    // A value that is not a list fails closed to the registry default, never open.
    val roles = (config.value("cfg.auth.mfa_required_roles") as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: listOf("ADMIN", "SUPERADMIN", "SUPPORT")
    if (p.role.wire in roles) throw ApiProblem(ProblemCode.ERR_AUTH_MFA_INVALID, "this action needs a sign-in with the second factor; sign in again")
}

val ApplicationCall.principal: AronPrincipal
    get() = attributes.getOrNull(PrincipalKey) ?: throw ApiProblem(ProblemCode.ERR_UNAUTHENTICATED)

/**
 * The transparent selector of a guarded subtree; the route inventory test finds guarded routes by it and reads
 * [guard], the guard's settings, so a widened guard (other audiences, no scope check, ...) is visible (AUD-SEC-08).
 */
class AuthenticatedRouteSelector(val guard: String = DEFAULT) : RouteSelector() {
    companion object {
        val DEFAULT: String = describe(AuthGuardConfig())

        fun describe(c: AuthGuardConfig): String =
            "aud=${c.audiences.sorted().joinToString(",")};grace=${c.expiredGraceS};sv=${c.checkScopeVersion};pwchange=${c.allowPasswordChangeRequired}"
    }

    override suspend fun evaluate(context: RoutingResolveContext, segmentIndex: Int) = RouteSelectorEvaluation.Transparent
    override fun toString() = "(aron-auth)"
}

/** Wraps [build] in a transparent child route guarded by [AuthGuard]. */
fun Route.authenticated(deps: AuthGuardDeps, configure: AuthGuardConfig.() -> Unit = {}, build: Route.() -> Unit): Route {
    val child = createChild(AuthenticatedRouteSelector(AuthenticatedRouteSelector.describe(AuthGuardConfig().apply(configure))))
    child.install(AuthGuard) { this.deps = deps; configure() }
    child.build()
    return child
}
