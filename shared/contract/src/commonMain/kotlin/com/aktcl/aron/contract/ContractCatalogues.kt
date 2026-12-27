package com.aktcl.aron.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Wire catalogues mirrored from contract/openapi.yaml. ContractDriftTest checks every value against the YAML and
// SpecCrossCheckTest checks the HTTP statuses and ack outcomes against docs/24-build-spec.md (s3.4, s4.5).
// Lane: shared (contract). Add a value here in the same PR that adds it to the YAML.

/** Route-day state (docs/24 s4.9). */
@Serializable
enum class DayState(val wire: String) {
    @SerialName("not_started") NOT_STARTED("not_started"),
    @SerialName("logged_in") LOGGED_IN("logged_in"),
    @SerialName("in_field") IN_FIELD("in_field"),
    @SerialName("synced") SYNCED("synced"),
    @SerialName("submit_pending_rows") SUBMIT_PENDING_ROWS("submit_pending_rows"),
    @SerialName("sales_submitted") SALES_SUBMITTED("sales_submitted"),
    @SerialName("final_submitted") FINAL_SUBMITTED("final_submitted"),
}

/** Why a batch was sent (docs/24 s4.7). */
@Serializable
enum class SyncTrigger(val wire: String) {
    @SerialName("write_debounce") WRITE_DEBOUNCE("write_debounce"),
    @SerialName("foreground") FOREGROUND("foreground"),
    @SerialName("connectivity") CONNECTIVITY("connectivity"),
    @SerialName("workmanager_connectivity") WORKMANAGER_CONNECTIVITY("workmanager_connectivity"),
    @SerialName("periodic") PERIODIC("periodic"),
    @SerialName("manual") MANUAL("manual"),
    @SerialName("day_submit") DAY_SUBMIT("day_submit"),
    @SerialName("checkout") CHECKOUT("checkout"),
    @SerialName("resync") RESYNC("resync"),
    @SerialName("digest_resend") DIGEST_RESEND("digest_resend"),
    @SerialName("directive") DIRECTIVE("directive"),
}

/** Field app flavour; application id com.aktcl.aron.<wire> (docs/24 s2.1). */
@Serializable
enum class AppFlavour(val wire: String) {
    @SerialName("sr") SR("sr"),
    @SerialName("amo") AMO("amo"),
    @SerialName("tso") TSO("tso"),
}

/** Device-owner lockdown level (docs/24 s10.2). */
@Serializable
enum class LockdownLevel(val wire: String) {
    @SerialName("dev") DEV("dev"),
    @SerialName("prod") PROD("prod"),
}

/** Device life cycle (docs/24 s8.7). */
@Serializable
enum class DeviceState(val wire: String) {
    @SerialName("enrolled") ENROLLED("enrolled"),
    @SerialName("active") ACTIVE("active"),
    @SerialName("suspended") SUSPENDED("suspended"),
    @SerialName("revoked") REVOKED("revoked"),
    @SerialName("replaced") REPLACED("replaced"),
}

/** Geofence verdict (docs/24 s11.2). */
@Serializable
enum class GeoVerdict(val wire: String) {
    @SerialName("in_range") IN_RANGE("in_range"),
    @SerialName("out_of_range") OUT_OF_RANGE("out_of_range"),
    @SerialName("accuracy_too_low") ACCURACY_TOO_LOW("accuracy_too_low"),
    @SerialName("no_fix") NO_FIX("no_fix"),
    @SerialName("mocked") MOCKED("mocked"),
    @SerialName("no_outlet_location") NO_OUTLET_LOCATION("no_outlet_location"),
}

/** Why a location fix was taken (docs/24 s11.1). */
@Serializable
enum class FixPurpose(val wire: String) {
    @SerialName("attendance_in") ATTENDANCE_IN("attendance_in"),
    @SerialName("attendance_out") ATTENDANCE_OUT("attendance_out"),
    @SerialName("visit_open") VISIT_OPEN("visit_open"),
    @SerialName("force_sale") FORCE_SALE("force_sale"),
    @SerialName("outlet_capture") OUTLET_CAPTURE("outlet_capture"),
    @SerialName("outlet_verification") OUTLET_VERIFICATION("outlet_verification"),
    @SerialName("memo_edit") MEMO_EDIT("memo_edit"),
    @SerialName("memo_void") MEMO_VOID("memo_void"),
    @SerialName("due_collection") DUE_COLLECTION("due_collection"),
    @SerialName("refresh") REFRESH("refresh"),
    @SerialName("breadcrumb") BREADCRUMB("breadcrumb"),
    @SerialName("gift_photo") GIFT_PHOTO("gift_photo"),
    @SerialName("redemption") REDEMPTION("redemption"),
}

/** Risk-signal catalogue (docs/24 s11.4). The contract marks it x-extensible-enum: never decode wire data with this enum on a phone. */
@Serializable
enum class RiskSignalCode(val wire: String) {
    @SerialName("GEO_MOCK") GEO_MOCK("GEO_MOCK"),
    @SerialName("GEO_TELEPORT") GEO_TELEPORT("GEO_TELEPORT"),
    @SerialName("GEO_ZERO_JITTER") GEO_ZERO_JITTER("GEO_ZERO_JITTER"),
    @SerialName("GEO_PERFECT_ACCURACY") GEO_PERFECT_ACCURACY("GEO_PERFECT_ACCURACY"),
    @SerialName("GEO_SAME_POINT") GEO_SAME_POINT("GEO_SAME_POINT"),
    @SerialName("GEO_ROUTE_SINGLE_POINT") GEO_ROUTE_SINGLE_POINT("GEO_ROUTE_SINGLE_POINT"),
    @SerialName("GEO_STALE_FIX") GEO_STALE_FIX("GEO_STALE_FIX"),
    @SerialName("GEO_GNSS_INCONSISTENT") GEO_GNSS_INCONSISTENT("GEO_GNSS_INCONSISTENT"),
    @SerialName("GEO_GNSS_TIME_SKEW") GEO_GNSS_TIME_SKEW("GEO_GNSS_TIME_SKEW"),
    @SerialName("GEO_DEVICE_SERVER_MISMATCH") GEO_DEVICE_SERVER_MISMATCH("GEO_DEVICE_SERVER_MISMATCH"),
    @SerialName("GEO_SHORT_VISIT_GAPS") GEO_SHORT_VISIT_GAPS("GEO_SHORT_VISIT_GAPS"),
    @SerialName("DEVICE_NOT_OWNER") DEVICE_NOT_OWNER("DEVICE_NOT_OWNER"),
    @SerialName("DEVICE_INTEGRITY_FAIL") DEVICE_INTEGRITY_FAIL("DEVICE_INTEGRITY_FAIL"),
    @SerialName("DEVICE_DEBUG_ENABLED") DEVICE_DEBUG_ENABLED("DEVICE_DEBUG_ENABLED"),
    @SerialName("DEVICE_MOCK_APP_PRESENT") DEVICE_MOCK_APP_PRESENT("DEVICE_MOCK_APP_PRESENT"),
    @SerialName("DEVICE_POLICY_DRIFT") DEVICE_POLICY_DRIFT("DEVICE_POLICY_DRIFT"),
    @SerialName("CLOCK_SKEW") CLOCK_SKEW("CLOCK_SKEW"),
    @SerialName("GEO_OUT_OF_BOUNDS") GEO_OUT_OF_BOUNDS("GEO_OUT_OF_BOUNDS"),
    @SerialName("CONFIG_STAMP_REGRESS") CONFIG_STAMP_REGRESS("CONFIG_STAMP_REGRESS"),
    @SerialName("MEMO_DUPLICATE_SUSPECT") MEMO_DUPLICATE_SUSPECT("MEMO_DUPLICATE_SUSPECT"),
    @SerialName("CHECKOUT_WITHOUT_SUBMIT") CHECKOUT_WITHOUT_SUBMIT("CHECKOUT_WITHOUT_SUBMIT"),
}

/** Report registry (docs/24 s12.3). */
@Serializable
enum class ReportKey(val wire: String) {
    @SerialName("std-memo") STD_MEMO("std-memo"),
    @SerialName("sr-efficiency") SR_EFFICIENCY("sr-efficiency"),
    @SerialName("route-std") ROUTE_STD("route-std"),
    @SerialName("route-memo") ROUTE_MEMO("route-memo"),
    @SerialName("route-bsr-cpr") ROUTE_BSR_CPR("route-bsr-cpr"),
    @SerialName("data-entry-log") DATA_ENTRY_LOG("data-entry-log"),
    @SerialName("final-submit-log") FINAL_SUBMIT_LOG("final-submit-log"),
    @SerialName("final-submit-status") FINAL_SUBMIT_STATUS("final-submit-status"),
    @SerialName("by-outlet") BY_OUTLET("by-outlet"),
    @SerialName("by-outlet-by-day") BY_OUTLET_BY_DAY("by-outlet-by-day"),
    @SerialName("gigo") GIGO("gigo"),
    @SerialName("attendance") ATTENDANCE("attendance"),
    @SerialName("discount") DISCOUNT("discount"),
    @SerialName("online-offline") ONLINE_OFFLINE("online-offline"),
    @SerialName("tso-top-sheet") TSO_TOP_SHEET("tso-top-sheet"),
    @SerialName("daily-tracking") DAILY_TRACKING("daily-tracking"),
    @SerialName("sr-outlets") SR_OUTLETS("sr-outlets"),
    @SerialName("leaderboard") LEADERBOARD("leaderboard"),
    @SerialName("suspicious-location") SUSPICIOUS_LOCATION("suspicious-location"),
    @SerialName("sync-health") SYNC_HEALTH("sync-health"),
    @SerialName("ds-rrs") DS_RRS("ds-rrs"),
    @SerialName("dss") DSS("dss"),
    @SerialName("amo-call") AMO_CALL("amo-call"),
    @SerialName("dues-ageing") DUES_AGEING("dues-ageing"),
    @SerialName("settlement") SETTLEMENT("settlement"),
    @SerialName("qc-report") QC_REPORT("qc-report"),
    @SerialName("stock-summary") STOCK_SUMMARY("stock-summary"),
    @SerialName("memo-number-gaps") MEMO_NUMBER_GAPS("memo-number-gaps"),
    @SerialName("sales-summary") SALES_SUMMARY("sales-summary"),
    @SerialName("task-planner") TASK_PLANNER("task-planner"),
    @SerialName("by-route-geo-capture") BY_ROUTE_GEO_CAPTURE("by-route-geo-capture"),
    @SerialName("free-sample") FREE_SAMPLE("free-sample"),
    @SerialName("target-allocation") TARGET_ALLOCATION("target-allocation"),
    @SerialName("route-qc") ROUTE_QC("route-qc"),
    @SerialName("geofence-calibration") GEOFENCE_CALIBRATION("geofence-calibration"),
    @SerialName("astha") ASTHA("astha"),
    @SerialName("astha-gift-choice") ASTHA_GIFT_CHOICE("astha-gift-choice"),
    @SerialName("campaign-gift-redemption") CAMPAIGN_GIFT_REDEMPTION("campaign-gift-redemption"),
    @SerialName("diamond-league") DIAMOND_LEAGUE("diamond-league"),
    @SerialName("superstar-campaign") SUPERSTAR_CAMPAIGN("superstar-campaign"),
    @SerialName("retailer-list") RETAILER_LIST("retailer-list"),
    @SerialName("sku-list") SKU_LIST("sku-list"),
    // contract 1.10.0, lead ruling R-F-12 (TSO manual build)
    @SerialName("tso-visit-log") TSO_VISIT_LOG("tso-visit-log"),
    @SerialName("posm-survey") POSM_SURVEY("posm-survey"),
    // contract 1.41.0, lane reports-sales (docs/reports/02, 03, 07, 11)
    @SerialName("std-memo-by-route") STD_MEMO_BY_ROUTE("std-memo-by-route"),
    @SerialName("by-outlet-product") BY_OUTLET_PRODUCT("by-outlet-product"),
    @SerialName("cpr-bsr-by-route") CPR_BSR_BY_ROUTE("cpr-bsr-by-route"),
    @SerialName("online-offline-sales") ONLINE_OFFLINE_SALES("online-offline-sales"),
    @SerialName("online-offline-calls") ONLINE_OFFLINE_CALLS("online-offline-calls"),
    // contract 1.42.0, lane reports-geo (docs/reports/01, 10, 12)
    @SerialName("geo-fencing-progression") GEO_FENCING_PROGRESSION("geo-fencing-progression"),
    @SerialName("by-outlet-geo-capture") BY_OUTLET_GEO_CAPTURE("by-outlet-geo-capture"),
    @SerialName("by-outlet-zero-memo-reasoning") BY_OUTLET_ZERO_MEMO_REASONING("by-outlet-zero-memo-reasoning"),
    @SerialName("by-outlet-no-internet-memo") BY_OUTLET_NO_INTERNET_MEMO("by-outlet-no-internet-memo"),
    // contract 1.43.0, lane reports-sr: the vendor SR Efficiency (AIR) workbook, one key per sheet
    @SerialName("sr-air-summary") SR_AIR_SUMMARY("sr-air-summary"),
    @SerialName("sr-air-top-division") SR_AIR_TOP_DIVISION("sr-air-top-division"),
    @SerialName("sr-air-top-territory") SR_AIR_TOP_TERRITORY("sr-air-top-territory"),
    @SerialName("sr-air-top-zone") SR_AIR_TOP_ZONE("sr-air-top-zone"),
    @SerialName("sr-air-top-sr") SR_AIR_TOP_SR("sr-air-top-sr"),
    @SerialName("sr-air-raw") SR_AIR_RAW("sr-air-raw"),
    @SerialName("sr-air-first-call") SR_AIR_FIRST_CALL("sr-air-first-call"),
    @SerialName("sr-air-memo-one-sku") SR_AIR_MEMO_ONE_SKU("sr-air-memo-one-sku"),
    @SerialName("sr-air-memo-two-sku") SR_AIR_MEMO_TWO_SKU("sr-air-memo-two-sku"),
    @SerialName("sr-air-memo-no-blm") SR_AIR_MEMO_NO_BLM("sr-air-memo-no-blm"),
    @SerialName("sr-air-memo-no-internet") SR_AIR_MEMO_NO_INTERNET("sr-air-memo-no-internet"),
    @SerialName("sr-air-short-calls") SR_AIR_SHORT_CALLS("sr-air-short-calls"),
    @SerialName("sr-air-outside-geo") SR_AIR_OUTSIDE_GEO("sr-air-outside-geo"),
    // contract 1.43.0: the vendor Download and Upload Log (per route) and Final Submit Log (per zone)
    @SerialName("download-upload-log") DOWNLOAD_UPLOAD_LOG("download-upload-log"),
    @SerialName("final-submit-zone-log") FINAL_SUBMIT_ZONE_LOG("final-submit-zone-log"),
    // contract 1.44.0 (lane reports-master, docs/reports/09 and 00)
    @SerialName("promotion") PROMOTION("promotion"),
    @SerialName("product-guide") PRODUCT_GUIDE("product-guide"),
    @SerialName("product-master") PRODUCT_MASTER("product-master"),
    @SerialName("product-categories") PRODUCT_CATEGORIES("product-categories"),
    @SerialName("product-segments") PRODUCT_SEGMENTS("product-segments"),
    @SerialName("product-brands") PRODUCT_BRANDS("product-brands"),
    @SerialName("product-variants") PRODUCT_VARIANTS("product-variants"),
    @SerialName("product-tree") PRODUCT_TREE("product-tree"),
    @SerialName("product-price-types") PRODUCT_PRICE_TYPES("product-price-types"),
    @SerialName("product-data-issues") PRODUCT_DATA_ISSUES("product-data-issues"),
    // contract 1.49.0 (lane server-kpi-dashboard, vendor WEB-S-38 SR Outlets Reports)
    @SerialName("outlet-requests") OUTLET_REQUESTS("outlet-requests"),
    // contract 1.50.0 (lane web-portal-pages, WEB-S-23)
    @SerialName("dss-by-route") DSS_BY_ROUTE("dss-by-route"),
    // contract 1.66.0 (lane reports-parity-2): the SR Efficiency and the Online Offline reports as ONE xlsx file each (13 and 4 sheets)
    @SerialName("sr-efficiency-workbook") SR_EFFICIENCY_WORKBOOK("sr-efficiency-workbook"),
    @SerialName("online-offline-workbook") ONLINE_OFFLINE_WORKBOOK("online-offline-workbook"),
    // contract 1.68.0 (lane national-reports): the national portal pages
    @SerialName("report-pick-list") REPORT_PICK_LIST("report-pick-list"),
    @SerialName("trend-setter") TREND_SETTER("trend-setter"),
    @SerialName("maxim-trend-setter") MAXIM_TREND_SETTER("maxim-trend-setter"),
    @SerialName("superstar-reward") SUPERSTAR_REWARD("superstar-reward"),
    @SerialName("tri-max-reward") TRI_MAX_REWARD("tri-max-reward"),
    @SerialName("outlet-reach") OUTLET_REACH("outlet-reach"),
    @SerialName("match-box-lifting-star") MATCH_BOX_LIFTING_STAR("match-box-lifting-star"),
    @SerialName("unique-memo") UNIQUE_MEMO("unique-memo"),
    @SerialName("browse-retailer") BROWSE_RETAILER("browse-retailer"),
    // contract 1.71.0, lane portal-parity
    @SerialName("route-std-live") ROUTE_STD_LIVE("route-std-live"),
    // contract 1.75.0, lane portal-parity
    @SerialName("gigo-outlets") GIGO_OUTLETS("gigo-outlets"),
    @SerialName("gigo-summary") GIGO_SUMMARY("gigo-summary"),
    @SerialName("gigo-workbook") GIGO_WORKBOOK("gigo-workbook"),
    @SerialName("outlet-approval") OUTLET_APPROVAL("outlet-approval"),
    // contract 1.76.0, lane portal-parity
    @SerialName("tso-sr-daily") TSO_SR_DAILY("tso-sr-daily"),
    @SerialName("tso-sr-daily-missed") TSO_SR_DAILY_MISSED("tso-sr-daily-missed"),
    @SerialName("tso-sr-daily-workbook") TSO_SR_DAILY_WORKBOOK("tso-sr-daily-workbook"),
}

/** Kind of visit; AMO calls never count in the SR strike rate (docs/24 s12.4). */
@Serializable
enum class VisitKind(val wire: String) {
    @SerialName("sr_call") SR_CALL("sr_call"),
    @SerialName("amo_control_call") AMO_CONTROL_CALL("amo_control_call"),
    @SerialName("amo_joint_call") AMO_JOINT_CALL("amo_joint_call"),
    @SerialName("tso_visit") TSO_VISIT("tso_visit"),
    @SerialName("web_entry") WEB_ENTRY("web_entry"),
}

/** How a visit ended (docs/24 s4.2, D24-78). */
@Serializable
enum class VisitOutcome(val wire: String) {
    @SerialName("sold") SOLD("sold"),
    @SerialName("zero_sale_stock_ok") ZERO_SALE_STOCK_OK("zero_sale_stock_ok"),
    @SerialName("closed") CLOSED("closed"),
    @SerialName("owner_absent") OWNER_ABSENT("owner_absent"),
    @SerialName("refused") REFUSED("refused"),
    @SerialName("competitor_exclusive") COMPETITOR_EXCLUSIVE("competitor_exclusive"),
    @SerialName("not_reached") NOT_REACHED("not_reached"),
    @SerialName("abandoned") ABANDONED("abandoned"),
}

/** Stock ledger movement kind (docs/24 s12.5). */
@Serializable
enum class StockMovementKind(val wire: String) {
    @SerialName("issue") ISSUE("issue"),
    @SerialName("return") RETURN("return"),
    @SerialName("adjustment") ADJUSTMENT("adjustment"),
    @SerialName("damaged") DAMAGED("damaged"),
    @SerialName("short") SHORT("short"),
    @SerialName("qc_return") QC_RETURN("qc_return"),
}

/** Outlet change request type (docs/24 s12.2). */
@Serializable
enum class OutletRequestType(val wire: String) {
    @SerialName("new") NEW("new"),
    @SerialName("close") CLOSE("close"),
    @SerialName("info") INFO("info"),
    @SerialName("cluster") CLUSTER("cluster"),
    @SerialName("location") LOCATION("location"),
    @SerialName("route_add") ROUTE_ADD("route_add"),
    @SerialName("cluster_create") CLUSTER_CREATE("cluster_create"),
}

/** Business code lists (docs/24 s12.1). */
@Serializable
enum class CodeListKey(val wire: String) {
    @SerialName("force_reason") FORCE_REASON("force_reason"),
    @SerialName("edit_reason") EDIT_REASON("edit_reason"),
    @SerialName("void_reason") VOID_REASON("void_reason"),
    @SerialName("visit_outcome") VISIT_OUTCOME("visit_outcome"),
    @SerialName("skip_reason") SKIP_REASON("skip_reason"),
    @SerialName("day_exception_reason") DAY_EXCEPTION_REASON("day_exception_reason"),
    @SerialName("stock_variance_reason") STOCK_VARIANCE_REASON("stock_variance_reason"),
    @SerialName("task_type") TASK_TYPE("task_type"),
    @SerialName("leave_type") LEAVE_TYPE("leave_type"),
    @SerialName("feedback_category") FEEDBACK_CATEGORY("feedback_category"),
    @SerialName("qc_fault_type") QC_FAULT_TYPE("qc_fault_type"),
    @SerialName("payment_mode") PAYMENT_MODE("payment_mode"),
    @SerialName("outlet_close_reason") OUTLET_CLOSE_REASON("outlet_close_reason"),
    @SerialName("submit_void_reason") SUBMIT_VOID_REASON("submit_void_reason"),
    @SerialName("channel") CHANNEL("channel"),
    @SerialName("sub_channel") SUB_CHANNEL("sub_channel"),
    @SerialName("geo_class") GEO_CLASS("geo_class"),
    /** Contract 1.10.0 (D-TSO-MAN-19): the 31 Annex A issue types of a support ticket. */
    @SerialName("ticket_issue_type") TICKET_ISSUE_TYPE("ticket_issue_type"),
    /** Contract 1.10.0 (D-TSO-MAN-20): the resolution codes the support desk picks when it resolves a ticket. */
    @SerialName("ticket_resolution_code") TICKET_RESOLUTION_CODE("ticket_resolution_code"),
    /** Contract 1.14.0 (SRM-A-40): why an SR made a zero sale. */
    @SerialName("zero_sale_reason") ZERO_SALE_REASON("zero_sale_reason"),
    /** Contract 1.14.0 (SRM-A-27): why no outlet photo was taken at call start. */
    @SerialName("call_photo_skip") CALL_PHOTO_SKIP("call_photo_skip"),
    /** Contract 1.18.0 (D-MD-22): the six cluster types of the field, with Bangla labels. */
    @SerialName("cluster_type") CLUSTER_TYPE("cluster_type"),
}

/** Why a photo was taken (docs/24 s4.11). */
@Serializable
enum class MediaPurpose(val wire: String) {
    @SerialName("force_sale") FORCE_SALE("force_sale"),
    @SerialName("outlet_capture") OUTLET_CAPTURE("outlet_capture"),
    @SerialName("outlet_verification") OUTLET_VERIFICATION("outlet_verification"),
    @SerialName("survey") SURVEY("survey"),
    @SerialName("feedback") FEEDBACK("feedback"),
    @SerialName("support") SUPPORT("support"),
    @SerialName("gift_photo") GIFT_PHOTO("gift_photo"),
    /** Contract 1.14.0 (SRM-A-27): the outlet photo taken at call start. */
    @SerialName("outlet_call") OUTLET_CALL("outlet_call"),
}

/** Bundle sections that may be paged or delta-updated (docs/24 s4.10). */
@Serializable
enum class BundleSectionName(val wire: String) {
    @SerialName("outlets") OUTLETS("outlets"),
    @SerialName("open_memos") OPEN_MEMOS("open_memos"),
    @SerialName("prices") PRICES("prices"),
    @SerialName("offers") OFFERS("offers"),
    @SerialName("tasks") TASKS("tasks"),
    @SerialName("team") TEAM("team"),
    @SerialName("pending_outlet_requests") PENDING_OUTLET_REQUESTS("pending_outlet_requests"),
    @SerialName("programmes") PROGRAMMES("programmes"),
    @SerialName("content") CONTENT("content"),
}

/** Programme kind (docs/24 s4.14). */
@Serializable
enum class ProgrammeKind(val wire: String) {
    @SerialName("diamond_league") DIAMOND_LEAGUE("diamond_league"),
    @SerialName("astha") ASTHA("astha"),
    @SerialName("campaign") CAMPAIGN("campaign"),
    @SerialName("superstar") SUPERSTAR("superstar"),
}

/** Marketing content kind shown during a call (docs/24 s4.14). */
@Serializable
enum class ContentKind(val wire: String) {
    @SerialName("av") AV("av"),
    @SerialName("kv") KV("kv"),
}

/** Config scope level with its resolution precedence; the highest precedence wins (docs/24 s9.2). */
@Serializable
enum class ConfigScopeType(val wire: String, val precedence: Int) {
    @SerialName("global") GLOBAL("global", 0),
    @SerialName("role") ROLE("role", 10),
    @SerialName("wing") WING("wing", 30),
    @SerialName("division") DIVISION("division", 40),
    @SerialName("territory") TERRITORY("territory", 50),
    @SerialName("geo_class") GEO_CLASS("geo_class", 70),
    @SerialName("zone") ZONE("zone", 80),
    @SerialName("route") ROUTE("route", 90),
    @SerialName("outlet") OUTLET("outlet", 100),
    @SerialName("user") USER("user", 110),
    @SerialName("device") DEVICE("device", 120),
}

/** Outcome code of a rejected or quarantined record with its ack status and retryability (docs/24 s4.5); retryable is null for quarantined records. */
@Serializable
enum class RecordOutcomeCode(val wire: String, val status: AckStatus, val retryable: Boolean?) {
    @SerialName("scope_stale") SCOPE_STALE("scope_stale", AckStatus.REJECTED, true),
    @SerialName("config_version_unknown") CONFIG_VERSION_UNKNOWN("config_version_unknown", AckStatus.REJECTED, true),
    @SerialName("parent_missing") PARENT_MISSING("parent_missing", AckStatus.REJECTED, true),
    @SerialName("outlet_pending_approval") OUTLET_PENDING_APPROVAL("outlet_pending_approval", AckStatus.REJECTED, true),
    @SerialName("price_list_unknown") PRICE_LIST_UNKNOWN("price_list_unknown", AckStatus.REJECTED, true),
    @SerialName("schema_invalid") SCHEMA_INVALID("schema_invalid", AckStatus.REJECTED, false),
    @SerialName("unknown_record_type") UNKNOWN_RECORD_TYPE("unknown_record_type", AckStatus.REJECTED, false),
    @SerialName("unknown_sku") UNKNOWN_SKU("unknown_sku", AckStatus.REJECTED, false),
    @SerialName("unknown_outlet") UNKNOWN_OUTLET("unknown_outlet", AckStatus.REJECTED, false),
    @SerialName("unknown_route") UNKNOWN_ROUTE("unknown_route", AckStatus.REJECTED, false),
    @SerialName("arithmetic_mismatch") ARITHMETIC_MISMATCH("arithmetic_mismatch", AckStatus.QUARANTINED, null),
    @SerialName("memo_no_invalid") MEMO_NO_INVALID("memo_no_invalid", AckStatus.REJECTED, false),
    @SerialName("memo_no_duplicate") MEMO_NO_DUPLICATE("memo_no_duplicate", AckStatus.QUARANTINED, null),
    @SerialName("edit_not_allowed") EDIT_NOT_ALLOWED("edit_not_allowed", AckStatus.REJECTED, false),
    @SerialName("chain_too_deep") CHAIN_TOO_DEEP("chain_too_deep", AckStatus.REJECTED, false),
    @SerialName("voided_by_admin") VOIDED_BY_ADMIN("voided_by_admin", AckStatus.REJECTED, false),
    @SerialName("content_duplicate") CONTENT_DUPLICATE("content_duplicate", AckStatus.QUARANTINED, null),
    @SerialName("lines_exceed_max") LINES_EXCEED_MAX("lines_exceed_max", AckStatus.REJECTED, false),
    @SerialName("qty_invalid") QTY_INVALID("qty_invalid", AckStatus.REJECTED, false),
    @SerialName("price_invalid") PRICE_INVALID("price_invalid", AckStatus.REJECTED, false),
    @SerialName("attendance_duplicate") ATTENDANCE_DUPLICATE("attendance_duplicate", AckStatus.REJECTED, false),
    @SerialName("checkout_too_early") CHECKOUT_TOO_EARLY("checkout_too_early", AckStatus.QUARANTINED, null),
    @SerialName("server_error") SERVER_ERROR("server_error", AckStatus.REJECTED, true),
    @SerialName("payload_conflict") PAYLOAD_CONFLICT("payload_conflict", AckStatus.QUARANTINED, null),
    @SerialName("business_date_out_of_window") BUSINESS_DATE_OUT_OF_WINDOW("business_date_out_of_window", AckStatus.QUARANTINED, null),
    @SerialName("scope_out_of_reach") SCOPE_OUT_OF_REACH("scope_out_of_reach", AckStatus.QUARANTINED, null),
    @SerialName("no_assignment_on_date") NO_ASSIGNMENT_ON_DATE("no_assignment_on_date", AckStatus.QUARANTINED, null),
    @SerialName("device_integrity_failed") DEVICE_INTEGRITY_FAILED("device_integrity_failed", AckStatus.QUARANTINED, null),
    @SerialName("device_not_enrolled") DEVICE_NOT_ENROLLED("device_not_enrolled", AckStatus.QUARANTINED, null),
    @SerialName("user_disabled") USER_DISABLED("user_disabled", AckStatus.QUARANTINED, null),
    @SerialName("device_revoked") DEVICE_REVOKED("device_revoked", AckStatus.QUARANTINED, null),
    @SerialName("app_version_blocked") APP_VERSION_BLOCKED("app_version_blocked", AckStatus.QUARANTINED, null),
    @SerialName("after_month_close") AFTER_MONTH_CLOSE("after_month_close", AckStatus.QUARANTINED, null),
    @SerialName("unknown_gift") UNKNOWN_GIFT("unknown_gift", AckStatus.REJECTED, false),
    @SerialName("insufficient_points") INSUFFICIENT_POINTS("insufficient_points", AckStatus.REJECTED, false),
    @SerialName("gift_photo_exists") GIFT_PHOTO_EXISTS("gift_photo_exists", AckStatus.REJECTED, false),
    @SerialName("programme_inactive") PROGRAMME_INACTIVE("programme_inactive", AckStatus.QUARANTINED, null),
    /** Contract 1.10.0 (D-TSO-MAN-31): captured before its zone-day's Final Submit, arrived after it; counted when an ADMIN accepts it. */
    @SerialName("after_final_submit") AFTER_FINAL_SUBMIT("after_final_submit", AckStatus.QUARANTINED, null),
    /** Contract 1.10.0 (D-TSO-MAN-31): a memo, edit, void, return or collection captured at or after the zone-day's Final Submit. */
    @SerialName("day_final_submitted") DAY_FINAL_SUBMITTED("day_final_submitted", AckStatus.REJECTED, false),
    /** Contract 1.10.0 (D-TSO-MAN-20, 21): a ticket event the ticket's state does not allow, or on another user's ticket. */
    @SerialName("ticket_state_invalid") TICKET_STATE_INVALID("ticket_state_invalid", AckStatus.REJECTED, false),
    /** Contract 1.10.0 (D-TSO-MAN-19): a ticket whose issue type is not an active ticket_issue_type code on its business date. */
    @SerialName("issue_type_unknown") ISSUE_TYPE_UNKNOWN("issue_type_unknown", AckStatus.REJECTED, false),
    /** Contract 1.17.0: a gift choice that arrived after the hand-over photo locked the outlet's Astha gift (the phone shows the reason). */
    @SerialName("gift_locked") GIFT_LOCKED("gift_locked", AckStatus.REJECTED, false),
    /** Contract 1.17.0: the chosen gift is not for the outlet's tier. */
    @SerialName("gift_not_for_tier") GIFT_NOT_FOR_TIER("gift_not_for_tier", AckStatus.REJECTED, false),
    /** Contract 1.16.0: a `cluster_create` request whose name repeats a cluster of the zone or another open request of it; the detail names which, the SR uses that cluster instead. */
    @SerialName("cluster_name_exists") CLUSTER_NAME_EXISTS("cluster_name_exists", AckStatus.REJECTED, false),
    /** Contract 1.37.0 (D-GEOCALL-01): a visit booked as a force sale whose fix is beyond the outlet's outer limit (`cfg.geo.force_sale_max_distance_m`, default 1000 m); held for review. */
    @SerialName("force_sale_too_far") FORCE_SALE_TOO_FAR("force_sale_too_far", AckStatus.QUARANTINED, null),
}

/** Stable RFC 9457 problem code with its HTTP status (docs/24 s3.4). */
@Serializable
enum class ProblemCode(val wire: String, val httpStatus: Int) {
    @SerialName("ERR_VALIDATION") ERR_VALIDATION("ERR_VALIDATION", 400),
    @SerialName("ERR_MALFORMED_JSON") ERR_MALFORMED_JSON("ERR_MALFORMED_JSON", 400),
    @SerialName("ERR_UNSUPPORTED_SCHEMA_VERSION") ERR_UNSUPPORTED_SCHEMA_VERSION("ERR_UNSUPPORTED_SCHEMA_VERSION", 400),
    @SerialName("ERR_UNAUTHENTICATED") ERR_UNAUTHENTICATED("ERR_UNAUTHENTICATED", 401),
    @SerialName("ERR_TOKEN_EXPIRED") ERR_TOKEN_EXPIRED("ERR_TOKEN_EXPIRED", 401),
    @SerialName("ERR_SCOPE_CHANGED") ERR_SCOPE_CHANGED("ERR_SCOPE_CHANGED", 401),
    @SerialName("ERR_PASSWORD_CHANGED") ERR_PASSWORD_CHANGED("ERR_PASSWORD_CHANGED", 401),
    @SerialName("ERR_FORBIDDEN") ERR_FORBIDDEN("ERR_FORBIDDEN", 403),
    @SerialName("ERR_OUT_OF_SCOPE") ERR_OUT_OF_SCOPE("ERR_OUT_OF_SCOPE", 403),
    @SerialName("ERR_AUTHZ_ROLE_ABOVE_GRANT") ERR_AUTHZ_ROLE_ABOVE_GRANT("ERR_AUTHZ_ROLE_ABOVE_GRANT", 403),
    @SerialName("ERR_NOT_FOUND") ERR_NOT_FOUND("ERR_NOT_FOUND", 404),
    @SerialName("ERR_CONFLICT") ERR_CONFLICT("ERR_CONFLICT", 409),
    @SerialName("ERR_PRECONDITION_FAILED") ERR_PRECONDITION_FAILED("ERR_PRECONDITION_FAILED", 412),
    @SerialName("ERR_PAYLOAD_TOO_LARGE") ERR_PAYLOAD_TOO_LARGE("ERR_PAYLOAD_TOO_LARGE", 413),
    @SerialName("ERR_UNSUPPORTED_MEDIA_TYPE") ERR_UNSUPPORTED_MEDIA_TYPE("ERR_UNSUPPORTED_MEDIA_TYPE", 415),
    @SerialName("ERR_RATE_LIMITED") ERR_RATE_LIMITED("ERR_RATE_LIMITED", 429),
    @SerialName("ERR_INTERNAL") ERR_INTERNAL("ERR_INTERNAL", 500),
    @SerialName("ERR_SERVICE_UNAVAILABLE") ERR_SERVICE_UNAVAILABLE("ERR_SERVICE_UNAVAILABLE", 503),
    @SerialName("ERR_READ_ONLY_MODE") ERR_READ_ONLY_MODE("ERR_READ_ONLY_MODE", 503),
    @SerialName("ERR_AUTH_INVALID_CREDENTIALS") ERR_AUTH_INVALID_CREDENTIALS("ERR_AUTH_INVALID_CREDENTIALS", 401),
    @SerialName("ERR_AUTH_ACCOUNT_LOCKED") ERR_AUTH_ACCOUNT_LOCKED("ERR_AUTH_ACCOUNT_LOCKED", 403),
    @SerialName("ERR_AUTH_USER_DISABLED") ERR_AUTH_USER_DISABLED("ERR_AUTH_USER_DISABLED", 403),
    @SerialName("ERR_AUTH_PASSWORD_POLICY") ERR_AUTH_PASSWORD_POLICY("ERR_AUTH_PASSWORD_POLICY", 400),
    @SerialName("ERR_AUTH_PASSWORD_CHANGE_REQUIRED") ERR_AUTH_PASSWORD_CHANGE_REQUIRED("ERR_AUTH_PASSWORD_CHANGE_REQUIRED", 403),
    @SerialName("ERR_AUTH_REFRESH_INVALID") ERR_AUTH_REFRESH_INVALID("ERR_AUTH_REFRESH_INVALID", 401),
    @SerialName("ERR_AUTH_REFRESH_REUSED") ERR_AUTH_REFRESH_REUSED("ERR_AUTH_REFRESH_REUSED", 401),
    @SerialName("ERR_AUTH_MFA_INVALID") ERR_AUTH_MFA_INVALID("ERR_AUTH_MFA_INVALID", 401),
    @SerialName("ERR_AUTH_OTP_INVALID") ERR_AUTH_OTP_INVALID("ERR_AUTH_OTP_INVALID", 401),
    @SerialName("ERR_AUTH_OTP_EXPIRED") ERR_AUTH_OTP_EXPIRED("ERR_AUTH_OTP_EXPIRED", 401),
    @SerialName("ERR_AUTH_OTP_ATTEMPTS_EXCEEDED") ERR_AUTH_OTP_ATTEMPTS_EXCEEDED("ERR_AUTH_OTP_ATTEMPTS_EXCEEDED", 403),
    @SerialName("ERR_AUTH_BIND_LOCKED") ERR_AUTH_BIND_LOCKED("ERR_AUTH_BIND_LOCKED", 403),
    @SerialName("ERR_AUTH_PORTAL_NOT_ALLOWED") ERR_AUTH_PORTAL_NOT_ALLOWED("ERR_AUTH_PORTAL_NOT_ALLOWED", 403),
    @SerialName("ERR_DEVICE_NOT_ENROLLED") ERR_DEVICE_NOT_ENROLLED("ERR_DEVICE_NOT_ENROLLED", 403),
    @SerialName("ERR_DEVICE_UNBOUND") ERR_DEVICE_UNBOUND("ERR_DEVICE_UNBOUND", 403),
    @SerialName("ERR_DEVICE_SUSPENDED") ERR_DEVICE_SUSPENDED("ERR_DEVICE_SUSPENDED", 403),
    @SerialName("ERR_DEVICE_REVOKED") ERR_DEVICE_REVOKED("ERR_DEVICE_REVOKED", 403),
    @SerialName("ERR_DEVICE_INTEGRITY_FAILED") ERR_DEVICE_INTEGRITY_FAILED("ERR_DEVICE_INTEGRITY_FAILED", 403),
    @SerialName("ERR_DEVICE_PROOF_INVALID") ERR_DEVICE_PROOF_INVALID("ERR_DEVICE_PROOF_INVALID", 401),
    @SerialName("ERR_DEVICE_LIMIT_REACHED") ERR_DEVICE_LIMIT_REACHED("ERR_DEVICE_LIMIT_REACHED", 409),
    @SerialName("ERR_ENROLMENT_TOKEN_INVALID") ERR_ENROLMENT_TOKEN_INVALID("ERR_ENROLMENT_TOKEN_INVALID", 403),
    @SerialName("ERR_ENROLMENT_TOKEN_EXPIRED") ERR_ENROLMENT_TOKEN_EXPIRED("ERR_ENROLMENT_TOKEN_EXPIRED", 403),
    @SerialName("ERR_ENROLMENT_TOKEN_EXHAUSTED") ERR_ENROLMENT_TOKEN_EXHAUSTED("ERR_ENROLMENT_TOKEN_EXHAUSTED", 403),
    @SerialName("ERR_ENROLMENT_ATTESTATION_FAILED") ERR_ENROLMENT_ATTESTATION_FAILED("ERR_ENROLMENT_ATTESTATION_FAILED", 403),
    @SerialName("ERR_NONCE_INVALID") ERR_NONCE_INVALID("ERR_NONCE_INVALID", 400),
    @SerialName("ERR_APP_VERSION_UNSUPPORTED") ERR_APP_VERSION_UNSUPPORTED("ERR_APP_VERSION_UNSUPPORTED", 426),
    @SerialName("ERR_SYNC_BATCH_UUID_REUSED") ERR_SYNC_BATCH_UUID_REUSED("ERR_SYNC_BATCH_UUID_REUSED", 409),
    @SerialName("ERR_SYNC_BATCH_TOO_LARGE") ERR_SYNC_BATCH_TOO_LARGE("ERR_SYNC_BATCH_TOO_LARGE", 413),
    @SerialName("ERR_SYNC_DECOMPRESSION_LIMIT") ERR_SYNC_DECOMPRESSION_LIMIT("ERR_SYNC_DECOMPRESSION_LIMIT", 413),
    @SerialName("ERR_SYNC_HOLD") ERR_SYNC_HOLD("ERR_SYNC_HOLD", 429),
    @SerialName("ERR_BUNDLE_NEW_BUSINESS_DATE") ERR_BUNDLE_NEW_BUSINESS_DATE("ERR_BUNDLE_NEW_BUSINESS_DATE", 409),
    @SerialName("ERR_BUNDLE_CURSOR_EXPIRED") ERR_BUNDLE_CURSOR_EXPIRED("ERR_BUNDLE_CURSOR_EXPIRED", 410),
    @SerialName("ERR_BUNDLE_NOT_READY") ERR_BUNDLE_NOT_READY("ERR_BUNDLE_NOT_READY", 503),
    @SerialName("ERR_DAY_ALREADY_FINAL_SUBMITTED") ERR_DAY_ALREADY_FINAL_SUBMITTED("ERR_DAY_ALREADY_FINAL_SUBMITTED", 409),
    @SerialName("ERR_DAY_NOT_FINAL_SUBMITTED") ERR_DAY_NOT_FINAL_SUBMITTED("ERR_DAY_NOT_FINAL_SUBMITTED", 409),
    @SerialName("ERR_DAY_SUBMIT_VOID_NOT_ALLOWED") ERR_DAY_SUBMIT_VOID_NOT_ALLOWED("ERR_DAY_SUBMIT_VOID_NOT_ALLOWED", 409),
    @SerialName("ERR_DAY_DATA_VOID_NOT_ALLOWED") ERR_DAY_DATA_VOID_NOT_ALLOWED("ERR_DAY_DATA_VOID_NOT_ALLOWED", 409),
    @SerialName("ERR_CFG_UNKNOWN_KEY") ERR_CFG_UNKNOWN_KEY("ERR_CFG_UNKNOWN_KEY", 400),
    @SerialName("ERR_CFG_OUT_OF_BOUNDS") ERR_CFG_OUT_OF_BOUNDS("ERR_CFG_OUT_OF_BOUNDS", 400),
    @SerialName("ERR_CFG_SCOPE_NOT_ALLOWED") ERR_CFG_SCOPE_NOT_ALLOWED("ERR_CFG_SCOPE_NOT_ALLOWED", 400),
    @SerialName("ERR_CFG_DEPENDENCY") ERR_CFG_DEPENDENCY("ERR_CFG_DEPENDENCY", 400),
    @SerialName("ERR_CFG_SELF_APPROVAL") ERR_CFG_SELF_APPROVAL("ERR_CFG_SELF_APPROVAL", 409),
    @SerialName("ERR_CFG_REASON_REQUIRED") ERR_CFG_REASON_REQUIRED("ERR_CFG_REASON_REQUIRED", 400),
    @SerialName("ERR_CFG_FREEZE_WINDOW") ERR_CFG_FREEZE_WINDOW("ERR_CFG_FREEZE_WINDOW", 409),
    @SerialName("ERR_MASTER_DUPLICATE_CODE") ERR_MASTER_DUPLICATE_CODE("ERR_MASTER_DUPLICATE_CODE", 409),
    @SerialName("ERR_MASTER_EFFECTIVE_DATE_PAST") ERR_MASTER_EFFECTIVE_DATE_PAST("ERR_MASTER_EFFECTIVE_DATE_PAST", 400),
    @SerialName("ERR_MASTER_OVERLAP") ERR_MASTER_OVERLAP("ERR_MASTER_OVERLAP", 409),
    @SerialName("ERR_MASTER_IN_USE") ERR_MASTER_IN_USE("ERR_MASTER_IN_USE", 409),
    @SerialName("ERR_REQUEST_STATE") ERR_REQUEST_STATE("ERR_REQUEST_STATE", 409),
    @SerialName("ERR_SEPARATION_OF_DUTIES") ERR_SEPARATION_OF_DUTIES("ERR_SEPARATION_OF_DUTIES", 409),
    @SerialName("ERR_REPORT_INVALID_QUERY") ERR_REPORT_INVALID_QUERY("ERR_REPORT_INVALID_QUERY", 400),
    @SerialName("ERR_REPORT_TOO_LARGE") ERR_REPORT_TOO_LARGE("ERR_REPORT_TOO_LARGE", 413),
    @SerialName("ERR_PUSH_DISABLED") ERR_PUSH_DISABLED("ERR_PUSH_DISABLED", 409),
    @SerialName("ERR_ENTRY_WINDOW_CLOSED") ERR_ENTRY_WINDOW_CLOSED("ERR_ENTRY_WINDOW_CLOSED", 409),
    @SerialName("ERR_GIFT_CHOICE_LOCKED") ERR_GIFT_CHOICE_LOCKED("ERR_GIFT_CHOICE_LOCKED", 409),
    /** Contract 1.10.0 (D-TSO-MAN-20): a support-desk status change the ticket's state does not allow. */
    @SerialName("ERR_TICKET_TRANSITION_INVALID") ERR_TICKET_TRANSITION_INVALID("ERR_TICKET_TRANSITION_INVALID", 409),
    /** Contract 1.10.0 (D-TSO-MAN-21): a reply on a ticket that is no longer new or in_progress. */
    @SerialName("ERR_TICKET_COMMENTS_CLOSED") ERR_TICKET_COMMENTS_CLOSED("ERR_TICKET_COMMENTS_CLOSED", 409),
    /** Contract 1.10.0 (D-TSO-MAN-28): a Final Submit replay of a submit whose zone-day was reopened since. */
    @SerialName("ERR_DAY_FINAL_SUBMIT_REOPENED") ERR_DAY_FINAL_SUBMIT_REOPENED("ERR_DAY_FINAL_SUBMIT_REOPENED", 409),
}

/** Support ticket life cycle (contract 1.10.0, D-TSO-MAN-20). Open = NEW + IN_PROGRESS; no reopen. */
@Serializable
enum class SupportTicketStatus(val wire: String) {
    @SerialName("new") NEW("new"),
    @SerialName("in_progress") IN_PROGRESS("in_progress"),
    @SerialName("resolved") RESOLVED("resolved"),
    @SerialName("closed") CLOSED("closed"),
    @SerialName("cancelled") CANCELLED("cancelled"),
}

/** Support ticket priority (contract 1.10.0, D-TSO-MAN-19); labels P1 - Highest .. P4 - Low live in the localisation layer. */
@Serializable
enum class SupportTicketPriority(val wire: String) {
    @SerialName("p1") P1("p1"),
    @SerialName("p2") P2("p2"),
    @SerialName("p3") P3("p3"),
    @SerialName("p4") P4("p4"),
}

/** Kind of a support ticket thread entry (contract 1.10.0, D-TSO-MAN-20, 21). */
@Serializable
enum class SupportTicketEventKind(val wire: String) {
    @SerialName("created") CREATED("created"),
    @SerialName("comment") COMMENT("comment"),
    @SerialName("close_review") CLOSE_REVIEW("close_review"),
    @SerialName("status_change") STATUS_CHANGE("status_change"),
    @SerialName("resolution") RESOLUTION("resolution"),
    @SerialName("priority_change") PRIORITY_CHANGE("priority_change"),
    @SerialName("assign") ASSIGN("assign"),
}

/** Kind of a notification inbox row (contract 1.10.0, D-TSO-MAN-26). */
@Serializable
enum class NotificationKind(val wire: String) {
    @SerialName("ticket_updated") TICKET_UPDATED("ticket_updated"),
    @SerialName("leave_decided") LEAVE_DECIDED("leave_decided"),
    @SerialName("final_submit_auto") FINAL_SUBMIT_AUTO("final_submit_auto"),
}

/**
 * Module of an ADMIN user's grants (docs/34 s1, D-ROLES-02; `Me.modules`, `UserAccess.modules`). SUPPORT from contract
 * 1.10.0 (lead ruling R-F-11): the support ticket routes; the support-desk permission stays `support.ticket.manage`.
 */
@Serializable
enum class AdminModule(val wire: String) {
    @SerialName("masterdata") MASTERDATA("masterdata"),
    @SerialName("routes") ROUTES("routes"),
    @SerialName("outlets") OUTLETS("outlets"),
    @SerialName("products") PRODUCTS("products"),
    @SerialName("prices") PRICES("prices"),
    @SerialName("users") USERS("users"),
    @SerialName("targets") TARGETS("targets"),
    @SerialName("credentials") CREDENTIALS("credentials"),
    @SerialName("mdm") MDM("mdm"),
    @SerialName("reports") REPORTS("reports"),
    @SerialName("config") CONFIG("config"),
    @SerialName("data_entry") DATA_ENTRY("data_entry"),
    @SerialName("indent") INDENT("indent"),
    @SerialName("leaderboard") LEADERBOARD("leaderboard"),
    @SerialName("daily_tracking") DAILY_TRACKING("daily_tracking"),
    @SerialName("kpi") KPI("kpi"), // contract 1.63.0 (lane web-admin-2, V0393): the KPI portal, moved off `targets`
    @SerialName("support") SUPPORT("support"),
    @SerialName("discounts") DISCOUNTS("discounts"),
    @SerialName("loyalty") LOYALTY("loyalty"),
    @SerialName("approvals") APPROVALS("approvals"),
}
