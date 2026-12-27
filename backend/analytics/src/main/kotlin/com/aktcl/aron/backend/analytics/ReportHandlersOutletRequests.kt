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
    override val dynamicColumns: Boolean get() = true

    private val PLACES = listOf("wing" to "Wing", "division" to "Division", "territory" to "Territory", "house" to "House", "zone" to "Zone", "route" to "Route")
        .flatMap { (k, name) -> listOf(col("${k}_code", "$name Code", "string"), col(k, name, "string")) } + col("cluster", "Cluster", "string") + col("request_date", "Date", "date")

    /** One category asked for: the current portal's columns of that category (D-PORTAL-PARITY-13). All categories keep the common list. */
    override fun columns(ctx: ReportContext): List<ReportColumn> = when (ctx.query.request_type) {
        "new" -> PLACES + listOf(col("outlet_name", "Outlet Name", "string"), col("owner_name", "Owner Name", "string", pii = true), col("phone_no", "Phone Number", "string", pii = true)) + POINT + STATUS
        "close" -> PLACES + listOf(col("outlet_code", "Outlet Code", "string"), col("outlet_name", "Outlet Name", "string")) + POINT + STATUS
        "info" -> PLACES + listOf(
            col("outlet_code", "Outlet Code", "string"), col("outlet_name", "New Outlet Name", "string"), col("old_outlet_name", "Old Outlet Name", "string"),
            col("owner_name", "New Owner Name", "string", pii = true), col("old_owner_name", "Old Owner Name", "string", pii = true),
            col("phone_no", "New Phone Number", "string", pii = true), col("old_phone_no", "Old Phone Number", "string", pii = true),
        ) + STATUS
        else -> definition.columns
    }
    private val POINT get() = listOf(col("latitude", "Latitude", "decimal"), col("longitude", "Longitude", "decimal"))
    private val STATUS get() = col("status", "Status", "string")

    override fun spec(ctx: ReportContext): SqlSpec {
        val keys = columns(ctx)
        val all = allSpec(ctx, one = ctx.query.request_type != "all")
        return if (keys === definition.columns) all else SqlSpec("SELECT ${keys.joinToString { if (it.key == "status") "initcap(a.status) AS status" else "a.${it.key}" }} FROM (${all.sql}) a", all.binds)
    }

    private fun allSpec(ctx: ReportContext, one: Boolean): SqlSpec {
        // The value before an approved change: from the audit row the approval wrote on the outlet. An approved change without that row shows no old value, never the new one.
        // The audit row keeps only the members that changed: one the request did not name is as it was, one it named without changing it equals the proposal.
        fun old(member: String) = "CASE WHEN q.status <> 'approved' OR NOT jsonb_exists(q.proposed, '$member') THEN o.$member WHEN au.before IS NULL THEN NULL " +
            "WHEN jsonb_exists(au.before, '$member') THEN au.before ->> '$member' ELSE q.proposed ->> '$member' END"
        val extra = if (!one) "" else ", w.name AS wing, dv.name AS division, t.name AS territory, h.name AS house, z.name AS zone, rr.name AS route, " +
            "${old("name")} AS old_outlet_name, ${old("owner_name")} AS old_owner_name, ${old("contact_number")} AS old_phone_no"
        val audit = if (!one) "" else "LEFT JOIN LATERAL (SELECT l.before FROM app.audit_log l WHERE l.entity = 'outlet' AND l.action = 'update' AND l.entity_id = q.outlet_id::text AND q.status = 'approved' " +
            "AND l.at BETWEEN q.decided_at - interval '1 minute' AND q.decided_at + interval '1 minute' ORDER BY abs(extract(epoch FROM l.at - q.decided_at)), l.id LIMIT 1) au ON true"
        val zoneExpr = "coalesce(o.zone_id, rt.zone_id, pc.zone_id, ru.home_zone_id)"
        val where = "${ctx.dateClause("q.business_date")} AND ${ctx.zoneClause(zoneExpr)} AND ${ctx.routeClause("coalesce(q.route_id, o.route_id, -1)")} " +
            "AND (:rtype = 'all' OR q.request_type = :rtype) AND (:rstatus = 'all' OR q.status = :rstatus)"
        return SqlSpec(outletRequestSql(zoneExpr, extra, audit, where), mapOf("rtype" to ctx.query.request_type, "rstatus" to ctx.query.request_status))
    }
}

/**
 * `outlet-approval` (the current portal's Outlet Approval Panel, D-PORTAL-PARITY-13): the requests nobody has decided yet (pending or verified), of every date, read only. The people who
 * decide use `/v1/outlet-requests`. Same rows and scope as [OutletRequestsReport].
 */
object OutletApprovalReport : ReportHandler {
    override val roles: Set<Role> = REPORT_ROLES - Role.BRAND
    override val definition = definition(
        "outlet-approval", "Firefly Outlets Reports (Outlet Approval Panel)", "outlet", "undecided outlet request",
        listOf("wing" to "Wing", "division" to "Division", "territory" to "Territory", "house" to "House", "zone" to "Zone", "route" to "Route")
            .flatMap { (k, name) -> listOf(col(k, name, "string"), col("${k}_code", "$name Code", "string")) } + listOf(
            col("cluster", "Cluster", "string"), col("outlet_name", "Outlet Name", "string"), col("sub_channel", "Subchannel", "string"),
            col("created_at", "Created At", "string"), col("updated_at", "Updated At", "string"),
            col("owner_name", "Owner Name", "string", pii = true), col("phone_no", "Phone Number", "string", pii = true),
            col("latitude", "Latitude", "decimal"), col("longitude", "Longitude", "decimal"), col("status", "Status", "string"),
        ),
        listOf("geo", "request_type"), bn = "আউটলেট অনুমোদন তালিকা",
    )
    override val defaultSort: List<Pair<String, String>> = listOf("created_at" to "desc")

    override fun spec(ctx: ReportContext): SqlSpec {
        val zoneExpr = "coalesce(o.zone_id, rt.zone_id, pc.zone_id, ru.home_zone_id)"
        val extra = ", w.name AS wing, dv.name AS division, t.name AS territory, h.name AS house, z.name AS zone, rr.name AS route, sc.name AS sub_channel, " +
            "to_char(q.captured_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH24:MI') AS created_at, to_char(coalesce(q.status_changed_at, q.received_at) AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH24:MI') AS updated_at"
        val sub = "LEFT JOIN app.sub_channel sc ON sc.id = coalesce(CASE WHEN q.proposed ->> 'sub_channel_id' ~ '^[0-9]{1,18}${'$'}' THEN (q.proposed ->> 'sub_channel_id')::bigint END, o.sub_channel_id)"
        val where = "q.status IN ('pending', 'verified') AND ${ctx.zoneClause(zoneExpr)} AND ${ctx.routeClause("coalesce(q.route_id, o.route_id, -1)")} AND (:rtype = 'all' OR q.request_type = :rtype)"
        return SqlSpec("SELECT ${definition.columns.joinToString { if (it.key == "status") "initcap(a.status) AS status" else "a.${it.key}" }} FROM (${outletRequestSql(zoneExpr, extra, sub, where)}) a", mapOf("rtype" to ctx.query.request_type))
    }
}

/** One row per outlet request with its place, outlet and position. [extra]: more columns (starting with a comma); [joins]: what they need; [where]: the filter with the caller's scope. */
private fun outletRequestSql(zoneExpr: String, extra: String, joins: String, where: String): String =
    """
            SELECT q.business_date AS request_date, q.request_type AS request_type, q.status AS status,
                   w.code AS wing_code, dv.code AS division_code, t.code AS territory_code, h.code AS house_code, z.code AS zone_code, rr.code AS route_code, cl.name AS cluster,
                   coalesce(o.code, co.code) AS outlet_code, coalesce(CASE WHEN q.request_type = 'info' THEN q.proposed ->> 'name' END, o.name, co.name, q.proposed ->> 'name') AS outlet_name,
                   coalesce(q.proposed ->> 'owner_name', o.owner_name, co.owner_name) AS owner_name, coalesce(q.proposed ->> 'contact_number', o.contact_number, co.contact_number) AS phone_no,
                   coalesce(CASE WHEN q.proposed ->> 'lat' ~ '^-?[0-9]+(\.[0-9]+)?${'$'}' THEN (q.proposed ->> 'lat')::double precision END, q.fix_lat, o.lat, co.lat) AS latitude,
                   coalesce(CASE WHEN q.proposed ->> 'lng' ~ '^-?[0-9]+(\.[0-9]+)?${'$'}' THEN (q.proposed ->> 'lng')::double precision END, q.fix_lng, o.lng, co.lng) AS longitude,
                   to_char(q.decided_at AT TIME ZONE 'Asia/Dhaka', 'YYYY-MM-DD HH24:MI') AS decided_at$extra
              FROM app.outlet_change_request q
              LEFT JOIN app.outlet o ON o.id = q.outlet_id LEFT JOIN app.outlet co ON co.id = q.created_outlet_id LEFT JOIN app.route rt ON rt.id = q.route_id
              LEFT JOIN app.cluster pc ON pc.id = CASE WHEN q.proposed ->> 'cluster_id' ~ '^[0-9]{1,18}${'$'}' THEN (q.proposed ->> 'cluster_id')::bigint END
              LEFT JOIN app.app_user ru ON ru.id = q.user_id
              LEFT JOIN app.zone z ON z.id = $zoneExpr LEFT JOIN app.territory t ON t.id = z.territory_id LEFT JOIN app.division dv ON dv.id = t.division_id
              LEFT JOIN app.wing w ON w.id = dv.wing_id LEFT JOIN app.house h ON h.id = z.house_id
              LEFT JOIN app.route rr ON rr.id = coalesce(q.route_id, o.route_id, co.route_id)
              LEFT JOIN app.cluster cl ON cl.id = coalesce(pc.id, o.cluster_id, co.cluster_id)
              $joins
             WHERE q.voided_at IS NULL AND $where
    """
