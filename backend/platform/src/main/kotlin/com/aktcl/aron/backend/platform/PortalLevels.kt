package com.aktcl.aron.backend.platform

import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.decodeURLPart

/**
 * The owner's portal levels (docs/34 s1, D-ROLES-02), enforced in the guard before any handler runs, so a role that a
 * handler's older deny-list (`Role.entries - SR - ...`) never heard of cannot slip through it:
 * - SR and AMO have no portal login: no web token is ever minted for them (LoginService.complete, which every login,
 *   change-password, MFA and bind path ends in, and the web refresh refuse them with ERR_AUTH_PORTAL_NOT_ALLOWED).
 * - NATIONAL (TOP retired; TOP is treated the same until the migration moves its users) reads everything its
 *   handlers allow and writes nothing but its own session, error reports and report queries.
 * - BRAND may call only [BRAND_ROUTES]: its own session and the product-based reads that filter by its brands.
 * Everything else passes to the handler's own role and scope checks unchanged.
 */
object PortalLevels {
    val NO_PORTAL: Set<Role> = setOf(Role.SR, Role.AMO)

    /** National read-only levels: the retired TOP and its successor. */
    val NATIONAL_READ: Set<Role> = setOf(Role.TOP, Role.NATIONAL)

    /** One route pattern: METHOD and a path with `{x}` for one segment and a last segment of two stars for any tail (or none). */
    data class Pattern(val method: String, val path: String) {
        private val regex = Regex("^" + path.split('/').joinToString("/") { seg ->
            when {
                seg == "**" -> ".*"
                seg.startsWith("{") && seg.endsWith("}") -> "[^/]+"
                else -> Regex.escape(seg)
            }
        }.replace("/.*", "(/.*)?") + "$")

        fun matches(m: String, p: String): Boolean = (method == "*" || method == m) && regex.matches(p)
    }

    /**
     * Writes any portal role may make: its own session (logout, password, MFA, reveal), its own error reports and, lane X2
     * (lead ruling R-W-08), the read mark of its own bell inbox (the handler touches only the caller's rows, D-B1-04).
     */
    val OWN_SESSION: List<Pattern> = listOf(
        Pattern("POST", "/v1/auth/logout"), Pattern("POST", "/v1/auth/change-password"), Pattern("POST", "/v1/auth/mfa/enrol"),
        Pattern("POST", "/v1/auth/reauth"), Pattern("POST", "/v1/client-errors"),
        Pattern("POST", "/v1/me/notifications/read"),
    )

    /** R-W-08: the caller's own bell inbox read (`GET /v1/me/notifications`); a read, so only BRAND needs it listed. */
    private val OWN_INBOX_READ: Pattern = Pattern("GET", "/v1/me/notifications")

    /** The one field role each phone flavour serves (login refuses any other; a role change must not carry over). */
    val PHONE_ROLE: Map<String, Role> = mapOf("sr" to Role.SR, "amo" to Role.AMO, "tso" to Role.TSO)

    /** The Daily Tracking grid (and its Excel file) and the two leaderboards take their filter as a POST body too: reads, nothing is stored (seen on pre-prod 2026-12-30: the head office was refused both pages). */
    val TRACKING_READS: List<Pattern> = listOf(
        Pattern("POST", "/v1/dashboards/tracking/route-brand-grid"), Pattern("POST", "/v1/dashboards/tracking/route-brand-grid/xlsx"),
        Pattern("POST", "/v1/leaderboard/performance"), Pattern("POST", "/v1/leaderboard/by-product"),
    )

    /** NATIONAL's non-read calls besides [OWN_SESSION]: a report query is a read sent as POST (it may queue an export). */
    val NATIONAL_WRITES: List<Pattern> = OWN_SESSION + TRACKING_READS + Pattern("POST", "/v1/reports/{report_key}/query") +
        Pattern("POST", "/v1/dashboards/national/**") +   // the dashboard cards take their filter object as a POST body: reads
        Pattern("POST", "/v1/admin/approvals/{request_id}/decide") +   // portal-parity (D-TARGET-ENGINE-05): the National level of the target chain; the engine judges level and reach
        Pattern("POST", "/v1/admin/campaigns/simulate")   // the campaign preview is a read sent as POST (nothing is stored)

    /**
     * The national dashboard reads that carry a brand dimension; the cards without one (CPR, final submit, login, geo, FF Geo, maps) stay refused (docs/34 s1).
     * Lane X2 (R-W-08): By Segment Value Contribution (`segment-share`), which the service already cuts to the caller's brands.
     */
    private val BRAND_DASHBOARD: List<Pattern> = listOf(
        Pattern("POST", "/v1/dashboards/national/sales"), Pattern("POST", "/v1/dashboards/national/channel-calls"),
        Pattern("POST", "/v1/dashboards/national/channel-std"), Pattern("POST", "/v1/dashboards/national/breakdown"),
        Pattern("GET", "/v1/dashboards/national/filter-options"), Pattern("GET", "/v1/dashboards/national/freshness"),
        Pattern("POST", "/v1/dashboards/national/segment-share"),
        Pattern("GET", "/v1/dashboards/promotions"),   // S-PROMO1 (contract 1.30.0): the handler cuts every figure to the token's brands, the flag counts are null for BRAND
        // lane kpi-payout (contract 1.65.0, D-KPI-PAY-08): the handler refuses a BRAND user unless the month's plan says brand_visible, and then cuts the report to the components of the token's brands
        Pattern("GET", "/v1/dashboards/kpi-payout"), Pattern("GET", "/v1/dashboards/kpi-payout/months"), Pattern("GET", "/v1/dashboards/kpi-payout/xlsx"),
        Pattern("GET", "/v1/dashboards/kpi"),   // portal-target-kpi (contract 1.29.0): the handler cuts the brand rows to `app.user_brand_scope` (the token's `brands`)
        // lane reports-master (contract 1.44.0, docs/reports/09): the promotion report of the report engine cuts its rows to the caller's LIVE `app.user_brand_scope` in SQL (no brand row, no row), so it is
        // the one engine report a BRAND user may query; its export job is read back by id (an export is only ever visible to the user who made it). Every other report stays refused.
        Pattern("POST", "/v1/reports/promotion/query"), Pattern("GET", "/v1/report-exports/{export_id}"),
    )

    /**
     * The discount-programme reads (portal-discount-api, D-DISC-API-03, brief s6 pending Q9): a BRAND user lists and opens only the
     * programmes whose product scope touches its brands (the handler cuts the rows by `app.user_brand_scope`, not by the token).
     * No write: a BRAND user reads only.
     */
    private val DISCOUNT_READS: List<Pattern> = listOf(
        Pattern("GET", "/v1/admin/offers"), Pattern("GET", "/v1/admin/offers/{id}"), Pattern("GET", "/v1/admin/offers/{id}/versions"),
        // promo-portal: campaigns are cut by the caller's brands/places server-side; the preview is a read sent as POST
        Pattern("GET", "/v1/admin/campaigns"), Pattern("GET", "/v1/admin/campaigns/{id}"), Pattern("GET", "/v1/admin/campaigns/{id}/events"), Pattern("POST", "/v1/admin/campaigns/simulate"),
    )

    /**
     * The loyalty-programme reads (portal-loyalty-api, D-LOY-API-05, brief s3): a BRAND user lists and opens only the programmes and gifts whose
     * product scope touches its brands (the handler cuts the rows by `app.user_brand_scope`, not by the token). Enrolments are outlet data and
     * stay refused; no write.
     */
    private val LOYALTY_READS: List<Pattern> = listOf(
        Pattern("GET", "/v1/admin/programmes"), Pattern("GET", "/v1/admin/programmes/{id}"), Pattern("GET", "/v1/admin/programmes/{id}/versions"),
        Pattern("GET", "/v1/admin/gifts"), Pattern("GET", "/v1/admin/gifts/{id}"),
    )

    /** BRAND's whole surface (row 3 adds the brand-filtered reads as they are built); R-W-08 adds its own inbox (read and mark read). */
    val BRAND_ROUTES: List<Pattern> = OWN_SESSION + listOf(Pattern("GET", "/v1/me"), OWN_INBOX_READ) + BRAND_DASHBOARD + DISCOUNT_READS + LOYALTY_READS

    /** The path the router matches: decoded segments, empty ones dropped (the same normalisation as the MFA check). */
    fun normalise(rawPath: String): String? {
        val segments = rawPath.split('/').filter { it.isNotEmpty() }.map { seg -> runCatching<String> { seg.decodeURLPart() }.getOrDefault(seg) }
        if (segments.any { it == "." || it == ".." || '/' in it }) return null
        return segments.joinToString("/", prefix = "/")
    }

    /** Throws when [p] may not call [method] [rawPath] at its portal level. */
    fun check(p: AronPrincipal, method: String, rawPath: String) {
        if (p.isPhone) {
            // A phone token serves only its flavour's field role: after a role change (TSO to BRAND, SR to TSO, ...) a
            // token minted for the old app is refused here, so the new role's national reach never rides a phone token.
            // An upload token is minted with the flavour's role even after a role change (AuthModule refresh, checker round 2
            // B1-bis); one of any other role (minted before that fix) is refused; its rows wait on the phone until the next upload refresh.
            if (PHONE_ROLE[p.flavour] != p.role) {
                // 401 for the upload grant (checker row 2, N6): the app refreshes it at once and the new token carries the
                // field role; a 403 would stop its sync until the token expired.
                if (p.audience == Audience.UPLOAD) throw ApiProblem(ProblemCode.ERR_SCOPE_CHANGED, "refresh the upload grant")
                throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "this account cannot use this app")
            }
            return
        }
        val m = if (method == "HEAD") "GET" else method
        val read = m == "GET" || m == "OPTIONS"
        when (p.role) {
            Role.BRAND -> {
                val path = normalise(rawPath) ?: throw forbidden()
                if (BRAND_ROUTES.none { it.matches(m, path) }) throw forbidden()
            }
            in NATIONAL_READ -> if (!read) {
                val path = normalise(rawPath) ?: throw forbidden()
                if (NATIONAL_WRITES.none { it.matches(m, path) }) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "a national user reads only")
            }
            else -> Unit
        }
    }

    private fun forbidden() = ApiProblem(ProblemCode.ERR_FORBIDDEN, "not available at this portal level")
}
