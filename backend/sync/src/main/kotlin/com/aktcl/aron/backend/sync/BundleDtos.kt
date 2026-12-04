package com.aktcl.aron.backend.sync

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * Wire shapes of GET /v1/sync/bundle (contract `Bundle` and its members, docs/24 s4.10). Member names are the
 * contract's snake_case names. Optional contract members that this build does not fill yet are not declared at all
 * (rather than sent as null where the schema forbids null): `my_outlet_requests`.
 */

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Bundle(
    val meta: BundleMeta,
    val user: BundleUser,
    val config: ResolvedConfig,
    val code_lists: List<CodeList>,
    val products: BundleProducts,
    val prices: List<SkuPrice>,
    /** Deferred (docs/27): always empty, the member stays. */
    val offers: List<JsonObject>,
    val calendar: CalendarSection,
    val templates: List<PrintTemplate>,
    val routes: List<RouteSnapshot>,
    val tasks: List<TaskDto>,
    val surveys: List<JsonObject>,
    val rubrics: List<JsonObject>,
    /** AMO and TSO team section (zone-wide data, F-AMO-044); null in this build. */
    val supervisor: JsonObject?,
    val reason_texts: Map<String, ReasonText>,
    /**
     * N-033: the `policy_version` that `GET /v1/devices/me/policy` renders now (the config version, `DevicePolicyRenderer`):
     * a phone whose stored policy is older fetches it at this sync (app-block list, kiosk, permissions).
     */
    val device_policy_version: Long,
    /** Deferred programmes (docs/27): null. */
    val programmes: JsonObject?,
    val content: List<JsonObject>,
    val tutorials: List<JsonObject>,
    /** Contract 1.16.0 (SRM-B-35/40, part B): the clusters a new shop or an outlet change may name, per route of the SR. SR only; empty for other roles. */
    val clusters: List<BundleCluster> = emptyList(),
    /** Contract 1.16.0 (SRM-A-29): previous sale day, ADS and SDLW per outlet (one entry each) with its SKUs, integer hundredths in BASE units. SR only. */
    val outlet_sku_stats: List<OutletSkuStat> = emptyList(),
    /** True when the SR holds more than 600 cluster rows and the list was cut (in route, name, id order). */
    val clusters_truncated: Boolean = false,
    /** True when more than 400 outlets have history and the list was cut (in outlet id order). */
    val outlet_sku_stats_truncated: Boolean = false,
    /**
     * Contract 1.57.0 (lane audience-rules, D5): for each `audience` scope node among the served offers, the outlets of the bundle's routes that are members of that audience version. SR only.
     * Null (and then LEFT OUT of the JSON, so every bundle without an audience offer keeps its content hash and `bundle_version`) when no served offer names an audience.
     */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val audiences: List<BundleAudience>? = null,
)

/** The members of one audience version among the outlets of the bundle's routes (`outlet_ids` ascending; empty when none of them is a member). */
@Serializable
data class BundleAudience(val audience_version_id: Long, val outlet_ids: List<Long>)

/** One cluster as seen on one route of the SR (`route_id` is a route of the bundle's own routes). */
@Serializable
data class BundleCluster(val cluster_id: Long, val name: String, val route_id: Long, val route_name: String)

/**
 * Sales history of one outlet in BASE units (sticks / pieces; the phone converts to packets with each SKU's pack_factor), one compact entry per outlet (contract 1.16.0).
 * [previous_day] is the outlet's most recent selling day before the bundle date within the last 30 calendar days. Each of [items] is the POSITIONAL integer quadruple
 * `[sku_delta, prev, ads, sdlw]`: items ascend by SKU id and `sku_delta` is the SKU id of the first item and, in every later item, the DIFFERENCE from the previous item's SKU id; `prev` = base-unit quantity of the SKU on previous_day; `ads` = quantity sold in the
 * 30 calendar days before the bundle date x 100 / the elapsed calendar days of that window (30, or the days since the outlet's first selling memo), integer hundredths of a base unit, rounded half up; `sdlw` = base-unit quantity on the same weekday last week (bundle date minus 7). A zero is written 0.
 * Positional arrays keep the section inside its budget on the 2 GB phones (docs/04).
 */
@Serializable
data class OutletSkuStat(val outlet_id: Long, val previous_day: String, val items: List<List<Long>>)

@Serializable
data class PagedSection(val section: String, val pages: Int, val rows: Int)

@Serializable
data class BundleMeta(
    val bundle_version: String,
    val valid_for_business_date: String,
    val generated_at: String,
    val server_time: String,
    val user_id: Long,
    val role: String,
    val config_version: Long,
    val schema_version: Int,
    val cursor: String,
    val is_prefetch: Boolean,
    val paged_sections: List<PagedSection>,
)

@Serializable
data class BundleUser(
    val user_id: Long,
    val username: String,
    val full_name: String,
    val role: String,
    val designation: String?,
    val locale: String,
    val bind_ordinal: Int,
    val memo_seq_block_size: Int,
    val zone_id: Long?,
    val territory_id: Long?,
    /** Contract 1.22.0 (N-9): the names of the user's OWN zone, territory, division and wing, once per bundle (the Astha shop-wise card shows them); null when the user has no zone. */
    val geography: BundleGeography? = null,
    /** Policy versions the user accepted (F-SYS-075): the phone seeds its consent flag and does not ask again. */
    val consents: List<BundleConsent> = emptyList(),
)

@Serializable
data class BundleGeoName(val id: Long, val code: String, val name: String, val name_bn: String?)

@Serializable
data class BundleGeography(val wing: BundleGeoName, val division: BundleGeoName, val territory: BundleGeoName, val zone: BundleGeoName)

@Serializable
data class BundleConsent(val policy_key: String, val policy_version: Int, val accepted_at: String)

@Serializable
data class ResolvedConfigValue(
    val key: String,
    val value: JsonElement,
    val scope_type: String,
    val scope_id: Long?,
    val effective_from: String?,
    val effective_to: String?,
    val config_version: Long?,
    val requires_ack: Boolean,
    val bounds: JsonObject?,
)

@Serializable
data class ResolvedConfig(val config_version: Long, val values: List<ResolvedConfigValue>, val scheduled: List<ResolvedConfigValue>)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CodeItem(
    /**
     * Contract CodeItem.id (docs/24 s14a R20): for the `sub_channel` list the id of the active `app.sub_channel` row the item stands for, so the AMO
     * new-shop and verification forms can send `sub_channel_id` (D-AMO-SUBCH-01). Left out of the JSON for every other list and for an item with no active row.
     */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val id: Long? = null,
    val code: String,
    val label_bn: String?,
    val label_en: String,
    val sort: Int,
    val attrs: JsonObject,
    val valid_from: String,
    val valid_to: String?,
)

@Serializable
data class CodeList(val list_key: String, val items: List<CodeItem>)

@Serializable
data class BundleProductNode(val id: Long, val level: String, val parent_id: Long?, val code: String?, val name: String, val name_bn: String?, val sort: Int)

@Serializable
data class SkuDto(
    val id: Long,
    val code: String,
    val variant_id: Long,
    val category_code: String,
    val name: String,
    val short_name: String,
    val name_bn: String?,
    val base_unit: String,
    val base_per_pack: Int,
    val entry_unit_default: String,
    val report_unit: String?,
    /** Decimal3 on the wire: a decimal string with up to three fraction digits. */
    val report_factor: String,
    val sort: Int,
    val status: String,
    val thumbnail_media_uuid: String?,
    val updated_at: String,
    val version: Int,
    /** The pack picture's admin asset (PARITY-SPEC s2.6): phones fetch it from GET /v1/sku-images/{id}; never a signed URL here. */
    val image_asset_id: String? = null,
)

@Serializable
data class BundleProducts(val nodes: List<BundleProductNode>, val skus: List<SkuDto>)

@Serializable
data class SkuPrice(
    val id: Long,
    val sku_id: Long,
    val price_type: String,
    val amount_mtk: Long,
    val per_base_qty: Int,
    val valid_from: String,
    val valid_to: String?,
)

@Serializable
data class Holiday(
    val id: Long,
    val date: String,
    val scope_type: String,
    val scope_id: Long,
    val kind: String,
    val selling_day: Boolean,
    val name_en: String,
    val name_bn: String?,
)

@Serializable
data class CalendarSection(val weekend_days: List<Int>, val entries: List<Holiday>)

@Serializable
data class PrintTemplate(val kind: String, val version: Int, val font_columns: Int, val template_json: String)

@Serializable
data class RouteDto(
    val id: Long,
    val code: String,
    val name: String,
    val display_label: String?,
    val zone_id: Long,
    val kind: String,
    val visit_kind: String?,
    val visit_days_mask: Int,
    val sequence_no: Int?,
    val status: String,
    val created_at: String,
    val updated_at: String,
    val version: Int,
)

@Serializable
data class BundleOutlet(
    val outlet_id: Long,
    val route_id: Long,
    val code: String,
    val name: String,
    val name_bn: String?,
    val name_sort_key: String,
    val owner_name: String,
    val contact_number: String?,
    val lat: Double?,
    val lng: Double?,
    val location_confirmed: Boolean,
    val provisional_lat: Double?,
    val provisional_lng: Double?,
    val cluster_id: Long,
    val cluster_name: String,
    val channel: String,
    val sub_channel_id: Long?,
    val geo_class: String?,
    val status: String,
    val price_type: String,
    val outlet_kind: String,
    val radius_m: Int,
    val max_accuracy_m: Int,
    /** Contract 1.37.0 (D-GEOCALL-01): the outer limit of a force sale at this outlet in metres (`cfg.geo.force_sale_max_distance_m` resolved per outlet, default 1000). Absent on an older server: the phone uses 1000. */
    val force_sale_max_m: Int? = null,
    val visit_sequence: Int?,
    val open_due_mtk: Long,
    val open_due_as_of: String?,
    /** Eligibility dots of the deferred programmes (docs/27): empty. */
    val programme_flags: List<String>,
    val pending_request: Boolean,
    /** Suggested-order hook (F-SYS-035): empty while cfg.sale.suggested_qty_enabled is false. */
    val suggested_qty: List<JsonObject>,
)

@Serializable
data class OpenMemo(
    val memo_client_uuid: String,
    val memo_no: String,
    val business_date: String,
    val outlet_id: Long,
    val net_mtk: Long,
    val due_mtk: Long,
)

@Serializable
data class RouteDayStateDto(
    val route_id: Long,
    val business_date: String,
    val state: String,
    val planned: Boolean,
    val submit_cycle: Int,
    val submit_voided: Boolean,
    val submit_count_mismatch: Boolean?,
    val logged_in_at: String?,
    val sales_submitted_at: String?,
    val final_submitted_at: String?,
)

@Serializable
data class RouteCalendarDto(
    val month: String,
    val working_days: Int,
    val elapsed_working_days_before_today: Int,
    val remaining_working_days_after_today: Int,
    val today_is_working: Boolean,
    val last_month_working_days: Int,
    val through_date: String,
    val as_of: String,
)

@Serializable
data class RouteSnapshot(
    val route_id: Long,
    val route_snapshot_version: Int,
    val route: RouteDto,
    val assignment_kind: String,
    val acting_for_user_id: Long?,
    val planned_today: Boolean,
    val target_outlets: Int,
    val outlets: List<BundleOutlet>,
    val open_memos: List<OpenMemo>,
    val sales_plan_sku_ids: List<Long>,
    /** N-2 (contract 1.22.0): the route's per-SKU monthly targets; empty in zone-wide (AMO, TSO) bundles. */
    val targets: List<JsonObject>,
    /** N-2: server month-to-date achievement through `through_date` (never today); empty in zone-wide bundles. */
    val achievement_mtd: List<JsonObject>,
    val day_state: RouteDayStateDto,
    /** N-2 (contract 1.22.0, optional): working-day numbers; absent in zone-wide bundles. */
    val calendar: RouteCalendarDto? = null,
    /** N-5 (contract 1.22.0, optional): brand-wise KPI; absent in zone-wide bundles. */
    val kpi: JsonObject? = null,
    /** N-8 (contract 1.22.0, optional): Match Box Lifting Star snapshot; absent when the route has no target for an active superstar programme. */
    val star: JsonObject? = null,
    /** N-3 (contract 1.22.0, optional): outlets of the route in an active campaign with target and achievement; absent when none. */
    val campaigns: List<JsonObject>? = null,
    /** True only when campaign outlets (over 150) or an outlet's campaign SKUs (over 20) were cut; absent otherwise (never silent). */
    val campaigns_truncated: Boolean? = null,
    /** Contract 1.27.0 (optional): `true` when the route's campaign OUTLET LIST was cut by the 150-outlet cap (outlets are missing), `null` otherwise (never false; the bundle JSON writes the null). `campaigns_truncated` stays the OR of every cut. */
    val campaigns_outlets_truncated: Boolean? = null,
    /** True only when `targets` or `achievement_mtd` had more than 500 rows and were cut (never silent); absent otherwise. */
    val targets_truncated: Boolean? = null,
    /** True only when the route had more than one active superstar programme with a target and only the lowest id is in `star`; absent otherwise. */
    val star_truncated: Boolean? = null,
    /**
     * Lane X2 (lead ruling R-W-06 (4), contract 1.10.0, D-X1-05): the route's SR on the bundle date, the one `GET /v1/routes`
     * names first among its SR assignees (a cover valid that date before the primary); null when the route is vacant. Sent
     * on every route entry of every bundle (the TSO's Assign Task reads it offline), so the shared schema means one thing.
     */
    val sr_user_id: Long? = null,
    /** The SR's full name (at most 120 characters); null with [sr_user_id] null. */
    val sr_name: String? = null,
)

@Serializable
data class TaskDto(
    val task_uuid: String,
    val task_type_code: String,
    val title: String,
    val description: String?,
    val assignee_user_id: Long,
    val assigned_by_user_id: Long,
    val route_id: Long?,
    val outlet_id: Long?,
    val due_date: String?,
    val status: String,
    val created_at: String,
    val resolved_at: String?,
    val resolution_note: String?,
    val source: String,
)

@Serializable
data class ReasonText(val bn: String, val en: String)
