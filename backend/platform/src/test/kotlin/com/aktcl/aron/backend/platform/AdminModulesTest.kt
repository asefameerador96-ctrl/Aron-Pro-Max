package com.aktcl.aron.backend.platform

import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** D-ROLES-02 row 2/6: role x module x access as a table (docs/34 s1); the gate of [AdminModules.check]. */
class AdminModulesTest {
    private fun p(role: Role, modules: Map<String, String>?, audience: String = Audience.API, flavour: String = "web") = AronPrincipal(
        1, "u", role, 1, audience, null, if (flavour == "web") null else "6f1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c10",
        flavour, emptyList(), false, listOf("pwd", "mfa"), "j", Instant.EPOCH, modules = modules,
    )

    private fun outcome(principal: AronPrincipal, method: String, path: String, live: Boolean = true): ProblemCode? =
        try { AdminModules.check(principal, method, path, live); null } catch (e: ApiProblem) { e.code }

    /** One read and one write route per module (a real route of the inventory). */
    private val samples: Map<String, Pair<String, String>> = mapOf(
        "masterdata" to ("GET /v1/admin/geo/zones" to "POST /v1/admin/calendar/holidays"),
        "routes" to ("GET /v1/admin/routes" to "PATCH /v1/admin/routes/7"),
        "outlets" to ("GET /v1/admin/outlets" to "POST /v1/admin/outlets/import"),
        "products" to ("GET /v1/admin/skus" to "PATCH /v1/admin/skus/3"),
        "prices" to ("GET /v1/admin/prices" to "POST /v1/admin/prices"),
        "users" to ("GET /v1/admin/users" to "PUT /v1/admin/users/9/access"),
        "targets" to ("GET /v1/admin/route-targets" to "PUT /v1/admin/route-targets"),
        "credentials" to ("GET /v1/admin/device-otps" to "POST /v1/admin/users/9/credentials"),
        "mdm" to ("GET /v1/admin/devices" to "POST /v1/admin/mdm/commands"),
        "reports" to ("GET /v1/dashboards/national" to "POST /v1/report-exports"),
        "config" to ("GET /v1/admin/config/keys" to "POST /v1/admin/config/changes"),
        "data_entry" to ("GET /v1/admin/quarantine" to "POST /v1/admin/data-entry"),
        "indent" to ("GET /v1/indent/requests" to "POST /v1/indent/requests"),
        "leaderboard" to ("GET /v1/leaderboard" to "POST /v1/leaderboard/refresh"),
        "daily_tracking" to ("GET /v1/dashboards/daily-tracking" to "POST /v1/tasks"),
        "discounts" to ("GET /v1/admin/offers" to "POST /v1/admin/offers/12/status"),
        "loyalty" to ("GET /v1/admin/programmes" to "POST /v1/admin/programmes/12/status"),
        "support" to ("GET /v1/support/tickets" to "PATCH /v1/support/tickets/6f1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c10"), // tso-manual B1
        "approvals" to ("GET /v1/admin/approvals" to "POST /v1/admin/approvals/12/decide"), // approval-core (contract 1.46.0)
        "kpi" to ("GET /v1/admin/kpi-defs" to "PUT /v1/admin/kpi-defs/volume_total"), // lane web-admin-2 (contract 1.63.0, V0393)
    )

    private fun split(s: String) = s.substringBefore(' ') to s.substringAfter(' ')

    @Test
    fun everyModuleHasASampleAndTheSampleMapsToIt() {
        assertEquals(AdminModules.ALL.toSet(), samples.keys)
        samples.forEach { (module, rw) ->
            listOf(rw.first, rw.second).forEach { s -> val (m, path) = split(s); assertEquals(module, AdminModules.moduleOf(m, path), s) }
        }
    }

    @Test
    fun theMatrix() {
        val forbidden = ProblemCode.ERR_FORBIDDEN
        for (module in AdminModules.ALL) {
            val (read, write) = samples.getValue(module)
            for (access in listOf(null, "r", "w")) {
                val grants = AdminModules.ALL.filter { it != module }.associateWith { "w" } + (access?.let { mapOf(module to it) } ?: emptyMap())
                val admin = p(Role.ADMIN, grants)
                val (rm, rp) = split(read); val (wm, wp) = split(write)
                assertEquals(if (access == null) forbidden else null, outcome(admin, rm, rp), "ADMIN $module=$access $read")
                assertEquals(if (access == "w") null else forbidden, outcome(admin, wm, wp), "ADMIN $module=$access $write")
                // SUPERADMIN holds every module whatever a (never minted) claim says; other roles are the handlers' business.
                for (role in Role.entries - Role.ADMIN) {
                    assertEquals(null, outcome(p(role, mapOf()), wm, wp), "$role $write")
                }
            }
        }
    }

    @Test
    fun beforeTheGrantsAreDeployedAdminKeepsTodaysReach() {
        assertEquals(null, outcome(p(Role.ADMIN, null), "POST", "/v1/admin/prices", live = false))
        assertEquals(null, outcome(p(Role.ADMIN, mapOf()), "POST", "/v1/admin/prices", live = false))
    }

    @Test
    fun aTokenWithoutTheClaimRefreshesOnceLive() {
        assertEquals(ProblemCode.ERR_SCOPE_CHANGED, outcome(p(Role.ADMIN, null), "GET", "/v1/admin/users"))
        // Own session even then: the claim check comes first, so the web refreshes before anything else.
        assertEquals(ProblemCode.ERR_SCOPE_CHANGED, outcome(p(Role.ADMIN, null), "GET", "/v1/me"))
    }

    @Test
    fun ownSessionNeedsNoModule() {
        val none = p(Role.ADMIN, mapOf())
        listOf("GET /v1/me", "POST /v1/auth/logout", "POST /v1/auth/change-password", "POST /v1/auth/reauth", "POST /v1/client-errors", "GET /v1/tutorials")
            .forEach { s -> val (m, path) = split(s); assertEquals(null, outcome(none, m, path), s) }
    }

    @Test
    fun theLoyaltyPathsBelongToTheLoyaltyModuleAndThePhonePathsStayOnTargets() {
        // Moved off `targets` by V0160 (D-LOY-API-04): programmes, their versions, status and enrolments, and gifts.
        for (path in listOf("/v1/admin/programmes", "/v1/admin/programmes/7", "/v1/admin/programmes/7/versions", "/v1/admin/programmes/7/status", "/v1/admin/programmes/7/enrolments", "/v1/admin/gifts", "/v1/admin/gifts/7"))
            for (m in listOf("GET", "POST", "PUT", "PATCH")) assertEquals("loyalty", AdminModules.moduleOf(m, path), "$m $path")
        // The field side (balances, Astha targets read and upload, gift choices) is loyalty too since push B2: nothing of loyalty stays on `targets`.
        for (path in listOf("/v1/programmes/loyalty/balances", "/v1/programmes/astha/targets", "/v1/programmes/astha/gift-choices")) assertEquals("loyalty", AdminModules.moduleOf("GET", path), path)
        assertEquals("loyalty", AdminModules.moduleOf("PUT", "/v1/programmes/astha/targets"))
        assertEquals("loyalty", AdminModules.moduleOf("PUT", "/v1/programmes/astha/gift-choices"))
        val targetsOnlyField = p(Role.ADMIN, mapOf("targets" to "w"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(targetsOnlyField, "PUT", "/v1/programmes/astha/targets"))
        assertEquals(null, outcome(p(Role.ADMIN, mapOf("loyalty" to "w")), "PUT", "/v1/programmes/astha/targets"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(p(Role.ADMIN, mapOf("loyalty" to "r")), "PUT", "/v1/programmes/astha/targets"))
        // A `targets` grant no longer opens the loyalty paths, and a `loyalty` grant does not open the target paths.
        val targetsOnly = p(Role.ADMIN, mapOf("targets" to "w"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(targetsOnly, "GET", "/v1/admin/programmes"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(targetsOnly, "GET", "/v1/admin/gifts/7"))
        val loyaltyOnly = p(Role.ADMIN, mapOf("loyalty" to "r"))
        assertEquals(null, outcome(loyaltyOnly, "GET", "/v1/admin/programmes/7/versions"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(loyaltyOnly, "POST", "/v1/admin/programmes/7/status"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(loyaltyOnly, "GET", "/v1/admin/route-targets"))
        assertEquals(null, outcome(p(Role.ADMIN, mapOf("loyalty" to "w")), "PUT", "/v1/admin/programmes/7/enrolments"))
    }

    @Test
    fun unmappedRoutesAreRefusedForAdmin() {
        val all = p(Role.ADMIN, AdminModules.ALL.associateWith { "w" })
        listOf("GET /v1/admin/brand-new-thing", "GET /v1/secret", "POST /v1/admin")
            .forEach { s -> val (m, path) = split(s); assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(all, m, path), s) }
        // Phone-side routes are left to their handlers (no module), even with no grant at all.
        listOf("GET /v1/sync/totals", "POST /v1/sync/batch", "POST /v1/devices/enrol")
            .forEach { s -> val (m, path) = split(s); assertEquals(null, outcome(p(Role.ADMIN, mapOf()), m, path), s) }
    }

    @Test
    fun readsAndReadPosts() {
        val readOnly = p(Role.ADMIN, AdminModules.ALL.associateWith { "r" })
        assertEquals(null, outcome(readOnly, "HEAD", "/v1/admin/users"))
        assertEquals(null, outcome(readOnly, "OPTIONS", "/v1/admin/users"))
        assertEquals(null, outcome(readOnly, "POST", "/v1/reports/sales-summary/query"))
        // Round 3 (N4): the national dashboard cards are POSTed filters, reads for reports:r.
        assertEquals(null, outcome(readOnly, "POST", "/v1/dashboards/national/sales"))
        assertEquals(null, outcome(readOnly, "POST", "/v1/dashboards/national/breakdown"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(p(Role.ADMIN, mapOf("users" to "w")), "POST", "/v1/dashboards/national/sales"))
        // Checker row 2 (N1): a price preview stores the batch it previews; it is a write.
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(readOnly, "POST", "/v1/admin/prices/preview"))
        for (m in listOf("POST", "PUT", "PATCH", "DELETE", "post")) assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(readOnly, m, "/v1/admin/users/4"), m)
        // A READ_POST shape on another path is a write.
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(readOnly, "POST", "/v1/reports/sales-summary/query/extra"))
    }

    @Test
    fun credentialsAreTheirOwnGrantNotUsers() {
        val usersOnly = p(Role.ADMIN, mapOf("users" to "w"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(usersOnly, "POST", "/v1/admin/users/9/credentials"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(usersOnly, "POST", "/v1/admin/users/9/credentials/reset"))
        assertEquals(null, outcome(usersOnly, "PATCH", "/v1/admin/users/9"))
        // Round 3 (N1, D-AUTHZ-ADMIN-CREDS-01): resetting another login hands the account over, so it needs users:w as well.
        val credentialsOnly = p(Role.ADMIN, mapOf("credentials" to "w"))
        val usersRead = p(Role.ADMIN, mapOf("credentials" to "w", "users" to "r"))
        val both = p(Role.ADMIN, mapOf("credentials" to "w", "users" to "w"))
        for (path in listOf("/v1/admin/users/9/credentials", "/v1/admin/users/9/credentials/reset", "/v1/admin/users/9/mfa/reset")) {
            assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(credentialsOnly, "POST", path), path)
            assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(usersRead, "POST", path), path)
            assertEquals(null, outcome(both, "POST", path), path)
        }
        assertEquals(null, outcome(credentialsOnly, "GET", "/v1/admin/device-otps"))
        val dailyOnly = p(Role.ADMIN, mapOf("daily_tracking" to "r"))
        assertEquals(null, outcome(dailyOnly, "GET", "/v1/dashboards/daily-tracking"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(dailyOnly, "GET", "/v1/dashboards/national"))
    }

    @Test
    fun pathTricksMatchTheRouterNotTheString() {
        val usersOnly = p(Role.ADMIN, mapOf("users" to "w"))
        // Encoded, doubled and trailing slashes normalise to the same route the router serves.
        listOf("/v1/admin/users/9/%63redentials", "/v1//admin/users/9/credentials", "/v1/admin/users/9/credentials/", "//v1/admin/users/9/credentials")
            .forEach { assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(usersOnly, "POST", it), it) }
        listOf("/v1/admin/users/../prices", "/v1/admin/users/%2e%2e/prices", "/v1/admin/users/a%2fb")
            .forEach { assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(usersOnly, "GET", it), it) }
    }

    @Test
    fun notJudgedOutsideAdminWebApiTokens() {
        val none = mapOf<String, String>()
        assertEquals(null, outcome(p(Role.ADMIN, none, audience = Audience.PWCHANGE), "POST", "/v1/auth/change-password"))
        assertEquals(null, outcome(p(Role.ADMIN, none, audience = Audience.MFA), "POST", "/v1/auth/mfa/verify"))
        assertEquals(null, outcome(p(Role.SUPERADMIN, null), "POST", "/v1/admin/users"))
        assertEquals(null, outcome(p(Role.DMO, null), "POST", "/v1/admin/users"))
        try { AdminModules.check(p(Role.ADMIN, none), "GET", "/v1/admin/users", true); fail("no grant") } catch (e: ApiProblem) { assertEquals("no access to module users", e.detail) }
    }

    /** Checker row 2 (B1): creating a user answers its temporary password, so it also needs the credentials module. */
    @Test
    fun creatingAUserAlsoNeedsCredentials() {
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(p(Role.ADMIN, mapOf("users" to "w")), "POST", "/v1/admin/users"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(p(Role.ADMIN, mapOf("users" to "w", "credentials" to "r")), "POST", "/v1/admin/users"))
        assertEquals(null, outcome(p(Role.ADMIN, mapOf("users" to "w", "credentials" to "w")), "POST", "/v1/admin/users"))
        assertEquals(null, outcome(p(Role.ADMIN, mapOf("users" to "w")), "PATCH", "/v1/admin/users/4"))
        assertEquals(null, outcome(p(Role.ADMIN, mapOf("users" to "r")), "GET", "/v1/admin/users"))
    }

    @Test
    fun antiSpoofingReviewsAndFieldPushesSitWithTheirModules() {
        assertEquals("daily_tracking", AdminModules.moduleOf("POST", "/v1/risk-signals/9/review"))
        assertEquals("mdm", AdminModules.moduleOf("POST", "/v1/admin/notifications"))
        assertEquals("mdm", AdminModules.moduleOf("POST", "/v1/support/pda-upload"))
        // tso-manual B1 (R-F-11): the ticket routes are the support desk's module, the PDA upload stays mdm.
        assertEquals("support", AdminModules.moduleOf("GET", "/v1/support/tickets"))
        assertEquals("support", AdminModules.moduleOf("GET", "/v1/support/tickets/summary"))
        assertEquals("support", AdminModules.moduleOf("POST", "/v1/support/tickets/6f1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c10/events"))
    }

    /**
     * Lane kpi-payout (contract 1.65.0, D-KPI-PAY-05): the SR KPI payout plan is configured only by a holder of module `kpi` (the KPI Portal Owner writes,
     * a `kpi:r` holder reads); the Target Portal Owner and every other portal owner are refused. The KPI Report is a dashboard read (module `reports`).
     */
    @Test
    fun onlyAKpiModuleHolderConfiguresTheKpiPayoutPlan() {
        val plans = listOf("GET /v1/admin/kpi-plans", "GET /v1/admin/kpi-plans/2027-06", "PUT /v1/admin/kpi-plans/2027-06", "POST /v1/admin/kpi-plans/2027-06/copy")
        val owner = p(Role.ADMIN, mapOf("kpi" to "w", "targets" to "r", "products" to "r", "approvals" to "r", "reports" to "r"))
        for (ok in plans + listOf("GET /v1/dashboards/kpi-payout", "GET /v1/dashboards/kpi-payout/months", "GET /v1/dashboards/kpi-payout/xlsx"))
            assertEquals(null, outcome(owner, ok.substringBefore(' '), ok.substringAfter(' ')), ok)
        val reader = p(Role.ADMIN, mapOf("kpi" to "r"))
        assertEquals(null, outcome(reader, "GET", "/v1/admin/kpi-plans/2027-06"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(reader, "PUT", "/v1/admin/kpi-plans/2027-06"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(reader, "POST", "/v1/admin/kpi-plans/2027-06/copy"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(reader, "GET", "/v1/dashboards/kpi-payout"), "the report needs the reports module")
        for (other in listOf(mapOf("targets" to "w", "approvals" to "w", "reports" to "r"), mapOf("discounts" to "w", "reports" to "r"), mapOf("users" to "w", "config" to "w")))
            for (no in plans) assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(p(Role.ADMIN, other), no.substringBefore(' '), no.substringAfter(' ')), "$other $no")
        assertEquals(null, outcome(p(Role.SUPERADMIN, null), "PUT", "/v1/admin/kpi-plans/2027-06"))
    }

    /**
     * Lane web-admin-2 (owner ruling 3 of 2026-12-04, D-WEBADMIN-01/02): the grants of the seeded portal-owner presets (V0393) as the gate judges them.
     * A Promotion Portal Owner configures promotions, campaigns and audiences and cannot reach targets, the KPI portal, users, role presets or
     * credentials; a KPI Portal Owner writes KPI definitions and only reads targets; a Target Portal Owner writes targets and not KPI definitions.
     */
    @Test
    fun aPortalOwnerIsHeldToItsOwnPortal() {
        val promotion = p(Role.ADMIN, mapOf("discounts" to "w", "approvals" to "r", "products" to "r", "masterdata" to "r", "reports" to "r"))
        for (ok in listOf("GET /v1/admin/offers", "POST /v1/admin/offers", "PUT /v1/admin/campaigns/7", "PUT /v1/admin/audiences/gold", "PUT /v1/admin/offer-groups/g1", "GET /v1/admin/approvals", "GET /v1/admin/skus"))
            assertEquals(null, outcome(promotion, ok.substringBefore(' '), ok.substringAfter(' ')), ok)
        for (no in listOf(
            "GET /v1/admin/targets", "PUT /v1/admin/route-targets", "GET /v1/admin/territory-target-sets", "PUT /v1/admin/route-kpi-targets",
            "GET /v1/admin/kpi-defs", "PUT /v1/admin/kpi-defs/volume_total", "GET /v1/admin/kpi-measures",
            "GET /v1/admin/users", "POST /v1/admin/users", "PUT /v1/admin/users/9/access", "PUT /v1/admin/users/9/scope", "POST /v1/admin/users/9/credentials",
            "GET /v1/admin/role-presets", "POST /v1/admin/role-presets", "PUT /v1/admin/role-presets/user_manager", "GET /v1/admin/role-presets/user_manager/users",
            "GET /v1/admin/programmes", "GET /v1/admin/prices", "GET /v1/admin/config/values", "POST /v1/admin/approvals/12/decide", "PATCH /v1/admin/skus/3",
        )) assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(promotion, no.substringBefore(' '), no.substringAfter(' ')), no)

        val kpi = p(Role.ADMIN, mapOf("kpi" to "w", "targets" to "r", "products" to "r", "approvals" to "r", "reports" to "r"))
        assertEquals(null, outcome(kpi, "PUT", "/v1/admin/kpi-defs/volume_total"))
        assertEquals(null, outcome(kpi, "GET", "/v1/admin/route-targets"))
        for (no in listOf("PUT /v1/admin/route-targets", "PUT /v1/admin/territory-target-sets", "GET /v1/admin/offers", "GET /v1/admin/users", "GET /v1/admin/role-presets"))
            assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(kpi, no.substringBefore(' '), no.substringAfter(' ')), no)

        val target = p(Role.ADMIN, mapOf("targets" to "w", "approvals" to "w", "routes" to "r", "products" to "r", "masterdata" to "r", "reports" to "r"))
        assertEquals(null, outcome(target, "PUT", "/v1/admin/route-targets"))
        assertEquals(null, outcome(target, "POST", "/v1/admin/approvals/12/decide"))
        for (no in listOf("GET /v1/admin/kpi-defs", "PUT /v1/admin/kpi-defs/volume_total", "GET /v1/admin/offers", "GET /v1/admin/users", "POST /v1/admin/users"))
            assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(target, no.substringBefore(' '), no.substringAfter(' ')), no)

        // A token minted before V0393 carries no `kpi`: the KPI routes are refused (fail closed) until the refresh; a holder of `targets` was given
        // `kpi` by the migration and its scope version was bumped, so its old token answers 401 ERR_SCOPE_CHANGED first (ModuleGrantsTest).
        val old = p(Role.ADMIN, mapOf("targets" to "w"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(old, "GET", "/v1/admin/kpi-defs"))
        // A role preset is read with users:r and written by nobody but the Super Admin's handler; users:w passes the gate only.
        assertEquals(null, outcome(p(Role.ADMIN, mapOf("users" to "r")), "GET", "/v1/admin/role-presets"))
        assertEquals(ProblemCode.ERR_FORBIDDEN, outcome(p(Role.ADMIN, mapOf("users" to "r")), "POST", "/v1/admin/role-presets"))
    }
}
