package com.aktcl.aron.backend.analytics

/**
 * `retailer-list` (F-WEB-002): the outlets in the caller's reach, with the owner's name and phone as personal columns (masked without the pii claim).
 * Scope is the outlet's own zone and route; the active filter follows `active_status`.
 */
object RetailerListReport : ReportHandler {
    override val definition = definition(
        "retailer-list", "Retailer List", "outlet", "outlet",
        listOf(
            col("code", "Code", "string"), col("name", "Name", "string"), col("owner_name", "Owner", "string", pii = true), col("phone", "Phone", "string", pii = true),
            col("sub_channel", "Sub-channel", "string"), col("status", "Status", "string"), col("zone_name", "Zone", "string"), col("route_code", "Route", "string"),
            // Browse Retailer (WEB-S-04, D-WEBPORTAL-14): the vendor's further columns. NID, TIN and trade licence are held envelope-encrypted (nid_enc, V0049): a report cannot decrypt them, so they are not columns here (D-WEBPORTAL-14).
            col("zone_code", "Zone code", "string"), col("route_name", "Route name", "string"), col("cluster_type", "Cluster type", "string"), col("cluster", "Cluster", "string"),
            col("address", "Address", "string", pii = true), col("lat", "Latitude", "decimal"), col("lng", "Longitude", "decimal"),
        ),
        listOf("geo", "active_status"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT o.code, o.name, o.owner_name, o.contact_number AS phone, sc.name AS sub_channel, o.status, z.name AS zone_name, r.code AS route_code,
               z.code AS zone_code, r.name AS route_name, cl.cluster_type, cl.name AS cluster, o.address, coalesce(o.lat, o.provisional_lat) AS lat, coalesce(o.lng, o.provisional_lng) AS lng
          FROM app.outlet o JOIN app.zone z ON z.id = o.zone_id LEFT JOIN app.route r ON r.id = o.route_id LEFT JOIN app.sub_channel sc ON sc.id = o.sub_channel_id
          LEFT JOIN app.cluster cl ON cl.id = o.cluster_id
         WHERE ${ctx.zoneClause("o.zone_id")} AND ${ctx.routeClause("coalesce(o.route_id, -1)")}
           AND (:astatus = 'all' OR (:astatus = 'active' AND o.status = 'active') OR (:astatus = 'inactive' AND o.status <> 'active'))
        """,
        mapOf("astatus" to ctx.query.active_status),
    )
}

/**
 * `sku-list` (F-WEB-008): the catalogue with the prices valid at the end of the period. Retail is the outlet price, trade the distributor price; the trade
 * price is a personal-class column (the role's price types, docs/21), so it is masked without the pii claim. Money stays integer milli-taka per `per_base_qty` base units.
 */
object SkuListReport : ReportHandler {
    override val definition = definition(
        "sku-list", "SKU List", "sales", "sku",
        listOf(
            col("product", "Product Name", "string"), col("name", "SKU Name", "string"), col("short_name", "Short Name", "string"), col("pack_size", "Pack Size", "integer"),
            col("pack_type", "Pack Type", "string"), col("sort", "Sort", "integer"), col("retail_price_mtk", "Outlet price", "mtk", unit = "mtk"),
            col("cc_price_mtk", "C&c price", "mtk", unit = "mtk"), col("trade_price_mtk", "Distributor price", "mtk", pii = true, unit = "mtk"),
            col("code", "Code", "string"), col("category", "Category", "string"), col("base_unit", "Unit", "string"),
            col("per_base_qty", "Price per", "integer"), col("status", "Status", "string"),
        ),
        listOf("active_status"),
    )
    /** The catalogue's own order, as the current portal lists it (D-PORTAL-PARITY-07). */
    override val defaultSort: List<Pair<String, String>> get() = listOf("sort" to "asc")

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT coalesce(vn.name, s.name) AS product, s.name, s.short_name, s.base_per_pack AS pack_size, s.pack_type, s.sort, rp.amount_mtk AS retail_price_mtk, cp.amount_mtk AS cc_price_mtk,
               tp.amount_mtk AS trade_price_mtk, s.code, s.category_code AS category, s.base_unit, coalesce(rp.per_base_qty, tp.per_base_qty) AS per_base_qty, s.status
          FROM app.sku s LEFT JOIN app.product_node vn ON vn.id = s.variant_id
          LEFT JOIN app.sku_price cp ON cp.sku_id = s.id AND cp.price_type = 'cc' AND cp.valid_from <= :to AND (cp.valid_to IS NULL OR cp.valid_to > :to)
          LEFT JOIN app.sku_price rp ON rp.sku_id = s.id AND rp.price_type = 'outlet' AND rp.valid_from <= :to AND (rp.valid_to IS NULL OR rp.valid_to > :to)
          LEFT JOIN app.sku_price tp ON tp.sku_id = s.id AND tp.price_type = 'distributor' AND tp.valid_from <= :to AND (tp.valid_to IS NULL OR tp.valid_to > :to)
         WHERE (:astatus = 'all' OR (:astatus = 'active' AND s.status = 'active') OR (:astatus = 'inactive' AND s.status <> 'active'))
        """,
        mapOf("astatus" to ctx.query.active_status),
    )
}

/**
 * `geofence-calibration` (F-WEB-067): the distance histogram of in-period SR visits per geo class and territory, with the force-sale share
 * (docs/24 s12: the evidence for the radius an admin sets). Bands in metres; a visit without a distance is not counted. The smallest and
 * largest geofence radius the phones and the server applied to the row's visits (`app.visit` stamps; N-050 evidence) keep the grain.
 */
object GeofenceCalibrationReport : ReportHandler {
    override val definition = definition(
        "geofence-calibration", "Geofence Calibration", "geo", "distance band x geo class x territory",
        listOf(
            col("distance_band_m", "Distance band (m)", "string"), col("geo_class", "Geo class", "string"), col("territory", "Territory", "string"),
            col("visits", "Visits", "integer"), col("force_sale_share", "Force-sale share", "decimal", unit = "%"),
            col("radius_used_min_m", "Phone radius min (m)", "integer", unit = "m"), col("radius_used_max_m", "Phone radius max (m)", "integer", unit = "m"),
            col("server_radius_min_m", "Server radius min (m)", "integer", unit = "m"), col("server_radius_max_m", "Server radius max (m)", "integer", unit = "m"),
        ),
        listOf("period", "geo"),
    )

    override fun spec(ctx: ReportContext) = SqlSpec(
        """
        SELECT CASE WHEN v.distance_m < 25 THEN '000-025' WHEN v.distance_m < 50 THEN '025-050' WHEN v.distance_m < 100 THEN '050-100'
                    WHEN v.distance_m < 200 THEN '100-200' WHEN v.distance_m < 500 THEN '200-500' ELSE '500+' END AS distance_band_m,
               coalesce(o.geo_class, 'unclassified') AS geo_class, g.territory_name AS territory, count(*)::int AS visits,
               round(100.0 * count(*) FILTER (WHERE v.geo_action = 'force_sale') / count(*), 2) AS force_sale_share,
               min(av.radius_m_used) AS radius_used_min_m, max(av.radius_m_used) AS radius_used_max_m,
               min(av.server_radius_m) AS server_radius_min_m, max(av.server_radius_m) AS server_radius_max_m
          FROM dw.fact_visit v JOIN dw.dim_geo g ON g.route_id = v.route_id LEFT JOIN dw.dim_outlet o ON o.outlet_id = v.outlet_id
          LEFT JOIN app.visit av ON av.client_uuid = v.visit_client_uuid AND av.business_date = v.business_date
         WHERE ${ctx.dateClause("v.business_date")} AND v.visit_kind = 'sr_call' AND NOT v.voided AND v.distance_m IS NOT NULL
           AND ${ctx.zoneClause("g.zone_id")} AND ${ctx.placeClause("v.route_id")}
         GROUP BY 1, 2, 3
        """,
    )
}
