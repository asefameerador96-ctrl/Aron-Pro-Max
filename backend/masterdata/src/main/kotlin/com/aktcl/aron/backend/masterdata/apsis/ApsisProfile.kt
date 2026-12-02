package com.aktcl.aron.backend.masterdata.apsis

/**
 * What the loader knows about the vendor dump, from `docs/reference/apsis-dump-structure-2026-12.md` (structure only: names and types, no value).
 *
 * Two rules make the loader safe by construction:
 *  - A table file is read only if its `CREATE TABLE` matches the profile column for column (names, order, base types). INSERT statements carry no column
 *    list, so a changed column order would load wrongly; the loader refuses instead (`ApsisException`).
 *  - Only the columns marked as staged are ever kept. Everything else, in particular `password`, `web_password`, names, phones, NIDs, TINs and
 *    addresses, is consumed by the reader and dropped: it is never put in a row object, never copied to the database, never logged.
 */
object ApsisProfile {
    enum class Kind { INT, TEXT }

    /** [stagedAs] null = the column is read past and dropped. */
    class Col(val name: String, val type: String, val stagedAs: Kind?)

    class Table(val name: String, val cols: List<Col>) {
        val staged: List<Col> = cols.filter { it.stagedAs != null }
        val keep: BooleanArray = BooleanArray(cols.size) { cols[it].stagedAs != null }
        val keptIndexes: List<Int> = cols.indices.filter { keep[it] }
        fun stagedDdl(): String =
            staged.joinToString(", ") { "\"${it.name}\" ${if (it.stagedAs == Kind.INT) "bigint" else "text"}" } + ", PRIMARY KEY (id)"
    }

    /** `name:type` per column in dump order; a trailing `>i` stages it as an integer, `>t` as text, nothing drops it. */
    private fun table(name: String, spec: String): Table = Table(
        name,
        spec.split(',').map { it.trim() }.map { c ->
            val staged = when { c.endsWith(">i") -> Kind.INT; c.endsWith(">t") -> Kind.TEXT; else -> null }
            val (n, t) = c.removeSuffix(">i").removeSuffix(">t").split(':')
            Col(n, t, staged)
        },
    )

    val masterDep = table(
        "master_dep",
        "id:int>i, code:int>i, sbu_id:json, parent_location_id:int, name:varchar, display_name:varchar, tin:varchar, address:text, email:varchar, contact_no:varchar, " +
            "trade_license_no:varchar, sales_date:date, stock_start_date:date, skus:json, sort:int, status:int>i, created_by:int, updated_by:int, created_at:timestamp, updated_at:timestamp",
    )
    val masterRoutes = table(
        "master_routes",
        "id:int>i, code:int>i, sbu_id:json, dep_id:int>i, type:int, slug:varchar>t, status:int>i, is_multi_route_active:int, strike:tinyint, sort:float, created_by:int, " +
            "updated_by:int, created_at:timestamp, updated_at:timestamp",
    )
    val masterSections = table(
        "master_sections",
        "id:int>i, code:int>i, sbu_id:json, dep_id:int>i, section_code:varchar>t, section_config_id:int, route_id:int>i, strike:int, effective_startdate:date, " +
            "effective_enddate:date, is_pda:tinyint, sort:int, status:int>i, created_by:int, updated_by:int, created_at:timestamp, updated_at:timestamp",
    )
    /** The password columns (`password`, `web_password`) and every personal column are NOT staged: dropped at the door. */
    val masterFieldForces = table(
        "master_field_forces",
        "id:int>i, code:int>i, sbu_id:json, dep_id:int>i, fullname:varchar, email:varchar, password:varchar, web_password:varchar, username:varchar, contact_no:varchar, " +
            "nid:bigint, visiting_frequency:enum, user_type:int>i, sync_enable:tinyint, otp_enable:tinyint, data_backup_enable:tinyint, can_fetch_apps:tinyint, " +
            "sim_binding_enable:tinyint, status:tinyint>i, created_by:int, created_at:timestamp, updated_by:int, updated_at:timestamp, deleted_at:timestamp>t",
    )
    val masterOutlets = table(
        "master_outlets",
        "id:int>i, name:varchar, owner_name:varchar, contact_number:varchar, address:varchar, nid:varchar, tin:varchar, trade_license:varchar, outlet_code:varchar>t, " +
            "platform_code:varchar, platform_type:varchar, cluster_type:int, cluster_id:int, price_group:int, manufacturer_id:int, status:tinyint>i, created_at:timestamp, " +
            "created_by:int, updated_at:datetime, updated_by:int",
    )
    val masterSku = table(
        "master_sku",
        "id:int>i, sbu_id:int>i, type:int, parent_id:int, name:varchar, short_name:varchar>t, description:varchar, color_code:varchar, material_code:varchar>t, sort:float, " +
            "pack_type:int, pack_size:int>i, sales_enable:tinyint>i, report_enable:tinyint, shipment_enable:tinyint, oneview_enable:tinyint, status:tinyint>i, created_by:int, " +
            "updated_by:int, created_at:timestamp, updated_at:timestamp",
    )
    val salesByOutlet = table(
        "trans_sales_by_outlet",
        "id:bigint>i, sbu_id:int>i, dep_id:int>i, ff_id:int>i, section_id:int>i, section_code:varchar>t, outlet_id:int>i, outlet_code:varchar>t, sku_id:int>i, volume:int>i, " +
            "unit_price:double>t, total_price:double>t, date:date>t, sales_datetime:datetime>t, created_at:timestamp>t, updated_at:timestamp",
    )
    val sectionSummary = table(
        "trans_section_summary",
        "id:int>i, sbu_id:int>i, dep_id:int>i, ff_id:varchar>t, section_id:int>i, date:date>t, target_outlet:int>i, visited:int>i, is_multi_routing:tinyint, total_volume:int>i, " +
            "total_value:double>t, successfull_call:int>i, sales_type:varchar, total_geo_validation:int, apps_version:varchar, created_by:int, created_at:timestamp, " +
            "updated_by:int, updated_at:timestamp",
    )

    /** Loaded tables in load order: masters first (crosswalk input), then the facts. */
    val loaded: List<Table> = listOf(masterDep, masterRoutes, masterSections, masterFieldForces, masterOutlets, masterSku, salesByOutlet, sectionSummary)

    /** Tables of the dump that are NOT loaded, and why (the structure profile lists 26; the runbook repeats this table). */
    val skipped: Map<String, String> = linkedMapOf(
        "live_geo_data_by_outlets" to "visit positions, not sales: history of visits is a later slice; 89 M rows of coordinates (personal location data) the sales history does not need",
        "master_ff_attendance_records" to "attendance with coordinates, not sales; later slice",
        "master_locations" to "our wing, division and territory come from the owner's master-data workbook (A1); a sales row carries dep_id, which resolves to a zone directly",
        "master_dep_location_mapping" to "same: the geography above a zone is ours, not re-derived from the vendor",
        "master_ff_route_mapping" to "a sales row carries its own ff_id; route assignment history is ours (A1)",
        "master_geo_config" to "outlet coordinates and radii: the workbook and the app own them; coordinates are personal location data",
        "master_outlet_classifications" to "channel and class meanings live in master_category (codes unconfirmed); outlets are resolved by code against our masters",
        "master_outlet_section_mapping" to "no dates on the row; a sales row carries its own section_id",
        "master_category" to "only the key to the classification codes above",
        "master_clusters" to "clusters are ours (A1)",
        "master_product_classifications" to "the product tree is ours; a sales row carries sku_id",
        "master_price_group" to "price groups are ours (five fixed types)",
        "master_price_list" to "prices are ours; the sales row carries the price actually charged",
        "master_promotion" to "discount and promotion programmes are deferred (docs/27)",
        "trans_by_outlet_promotion_data" to "discount and promotion programmes are deferred (docs/27); no memo id, no SKU on the row",
        "master_sr_targe_configuration" to "target programme deferred (docs/27)",
        "master_sr_target_scope" to "target programme deferred (docs/27)",
        "master_section_configuration" to "the visit-day pattern of a route is ours (A1)",
    )

    /** All 26 file names the structure profile lists, so the report can say loaded or skipped for every one. */
    val allTables: List<String> = loaded.map { it.name } + skipped.keys
}
