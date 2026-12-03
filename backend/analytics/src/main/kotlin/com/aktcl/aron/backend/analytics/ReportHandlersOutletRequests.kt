package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role

/**
 * `outlet-requests` (vendor WEB-S-38 "SR Outlets Reports", D-OWNER-FOLLOW-APSIS-01, reconcile row 28): the outlet requests of the field by category (New, Close, Info Changes) and
 * date range, one row per request, with the request date, status, geography codes, route, cluster, outlet, owner and phone (personal data: columns only with the pii claim, as the
 * export log records), the proposed or fixed position and the time of the decision. The date is the request's business date; the request type and status filters narrow only.
 * The older `sr-outlets` (the outlets of a route) is unchanged. Scope is the request's own zone, the same expression `/v1/admin/outlet-requests` uses (the outlet's zone, else the
 * route's, else the proposed cluster's, else the requester's home zone), taken from the token's reach; the Brand User level has no outlet reports.
 */
object OutletRequestsReport : ReportHandler {
    override val roles: Set<Role> = REPORT_ROLES - Role.BRAND
    override val definition = definition(
        "outlet-requests", "SR Outlets Reports (Outlet Requests)", "outlet", "outlet request",
        listOf(
            col("request_date", "Request Date", "date"), col("request_type", "Request Type", "string"), col("status", "Status", "string"),
            col("wing_code", "Wing Code", "string"), col("division_code", "Division Code", "string"), col("territory_code", "Territory Code", "string"),
            col("house_code", "House Code", "string"), col("zone_code", "Zone Code", "string"), col("route_code", "Route Code", "string"), col("cluster", "Cluster", "string"),
            col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string"),
            col("owner_name", "Owner", "string", pii = true), col("phone_no", "Phone No", "string", pii = true),
            col("latitude", "Latitude", "decimal"), col("longitude", "Longitude", "decimal"), col("decided_at", "Decided At", "string"),
        ),
        listOf("period", "geo", "request_type", "request_status"), bn = "আউটলেট অনুরোধ",
    )

    override val defaultSort: List<Pair<String, String>> = listOf("request_date" to "desc")

    override fun spec(ctx: ReportContext): SqlSpec {
        val zoneExpr = "coalesce(o.zone_id, rt.zone_id, pc.zone_id, ru.home_zone_id)"
        return SqlSpec(
            """
            SELECT q.business_date AS request_date, q.request_type AS request_type, q.status AS status,
                   w.code AS wing_code, dv.code AS division_code, t.code AS territory_code, h.code AS house_code, z.code AS zone_code, rr.code AS route_code, cl.name AS cluster,
                   coalesce(o.code, co.code) AS outlet_code, coalesce(o.name, co.name, q.proposed ->> 'name') AS outlet_name,
                   coalesce(q.proposed ->> 'owner_name', o.owner_name, co.owner_name) AS owner_name, coalesce(q.proposed ->> 'contact_number', o.contact_number, co.contact_number) AS phone_no,
                   coalesce(CASE WHEN q.proposed ->> 'lat' ~ '^-?[0-9]+(\.[0-9]+)?${'$'}' THEN (q.proposed ->> 'lat')::double precision END, q.fix_lat, o.lat, co.lat) AS latitude,
                   coalesce(CASE WHEN q.proposed ->> 'lng' ~ '^-?[0-9]+(\.[0-9]+)?${'$'}' THEN (q.proposed ->> 'lng')::double precision END, q.fix_lng, o.lng, co.lng) AS longitude,
                   to_char(q.decided_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH24:MI') AS decided_at
              FROM app.outlet_change_request q
              LEFT JOIN app.outlet o ON o.id = q.outlet_id LEFT JOIN app.outlet co ON co.id = q.created_outlet_id LEFT JOIN app.route rt ON rt.id = q.route_id
              LEFT JOIN app.cluster pc ON pc.id = CASE WHEN q.proposed ->> 'cluster_id' ~ '^[0-9]{1,18}${'$'}' THEN (q.proposed ->> 'cluster_id')::bigint END
              LEFT JOIN app.app_user ru ON ru.id = q.user_id
              LEFT JOIN app.zone z ON z.id = $zoneExpr LEFT JOIN app.territory t ON t.id = z.territory_id LEFT JOIN app.division dv ON dv.id = t.division_id
              LEFT JOIN app.wing w ON w.id = dv.wing_id LEFT JOIN app.house h ON h.id = z.house_id
              LEFT JOIN app.route rr ON rr.id = coalesce(q.route_id, o.route_id, co.route_id)
              LEFT JOIN app.cluster cl ON cl.id = coalesce(pc.id, o.cluster_id, co.cluster_id)
             WHERE q.voided_at IS NULL AND ${ctx.dateClause("q.business_date")} AND ${ctx.zoneClause(zoneExpr)} AND ${ctx.routeClause("coalesce(q.route_id, o.route_id, -1)")}
               AND (:rtype = 'all' OR q.request_type = :rtype) AND (:rstatus = 'all' OR q.status = :rstatus)
            """,
            mapOf("rtype" to ctx.query.request_type, "rstatus" to ctx.query.request_status),
        )
    }
}
