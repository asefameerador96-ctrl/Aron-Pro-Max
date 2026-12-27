package com.aktcl.aron.backend.analytics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Contract `ReportColumn`. `pii` columns are masked (null) unless the caller's token carries the `pii` claim. */
@Serializable
data class ReportColumn(val key: String, val label_en: String, val label_bn: String? = null, val type: String, val unit: String? = null, val pii: Boolean = false)

/** Contract `ReportDefinition` (docs/24 s12.3). */
@Serializable
data class ReportDefinition(
    val report_key: String, val title_en: String, val title_bn: String? = null, val area: String, val grain: String, val formats: List<String>,
    val columns: List<ReportColumn>, val filters: List<String>, val columns_known: Boolean = true,
)

@Serializable
data class ReportDefinitionList(val items: List<ReportDefinition>)

@Serializable
data class ReportResult(
    val report_key: String, val as_of: String, val columns: List<ReportColumn>, val rows: List<Map<String, JsonElement>>,
    val totals: Map<String, JsonElement>? = null, val page: Int, val page_size: Int, val total_rows: Int,
)

@Serializable
data class ExportJob(
    val export_id: String, val report_key: String, val status: String, val row_count: Int? = null, val created_at: String,
    val download_url: String? = null, val expires_at: String? = null, val error: String? = null,
)

@Serializable
data class ExportLogEntry(
    val export_id: String, val report_key: String, val user_id: Long, val username: String? = null, val format: String, val filters: Map<String, JsonElement> = emptyMap(),
    val rows: Int, val pii_included: Boolean, val created_at: String,
)

@Serializable
data class ExportLogPage(val items: List<ExportLogEntry>, val next_cursor: String? = null)

// ---- the request (contract ReportQuery; additionalProperties false everywhere, so a stray scope member is ERR_VALIDATION) ----

@Serializable
data class PeriodDto(val from: String? = null, val to: String? = null, val date: String? = null, val month: String? = null)

@Serializable
data class GeoDto(
    val wing: List<Long> = emptyList(), val division: List<Long> = emptyList(), val territory: List<Long> = emptyList(),
    val zone: List<Long> = emptyList(), val route: List<Long> = emptyList(),
    /** Distribution houses (contract 1.67.0): the level between territory and zone in the portal filter. */
    val house: List<Long> = emptyList(),
)

@Serializable
data class CriteriaDto(val op: String, val value: Double)

@Serializable
data class SortDto(val col: String, val dir: String)

@Serializable
data class OutputDto(val format: String, val page: Int = 1, val page_size: Int = 50, val sort: List<SortDto> = emptyList())

@Serializable
data class ReportQuery(
    val period: PeriodDto,
    val output: OutputDto,
    val date_grouping: String = "total",
    val location: String? = null,
    /** Contract 1.59.0 (`promotion` report): one offer id, the vendor's single-select Promotion filter. */
    val promotion: Long? = null,
    /** Contract 1.68.0 (lane national-reports): one programme by `app.programme.id` (the Campaign List / Program List / Promotion pick-list of the campaign reports). */
    val programme: Long? = null,
    /** Contract 1.68.0: the list the `report-pick-list` report returns (category, promotion, or a programme family). */
    val pick_list: String? = null,
    /** Contract 1.68.0: a header search per column (Browse Retailer): output column key to text, matched as a case-insensitive substring; at most 30 entries. */
    val column_filters: Map<String, String> = emptyMap(),
    val geo: GeoDto? = null,
    val category: List<Long> = emptyList(),
    val product_type: String? = null,
    val products: List<Long> = emptyList(),
    val active_status: String = "all",
    val sub_channels: List<Long> = emptyList(),
    val field_force_type: String = "all",
    /** Contract 1.43.0: all | done | not_done (the Final Submit status filter of `final-submit-log`). */
    val submit_status: String = "all",
    /** Contract 1.49.0: all | new | close | info (the category of `outlet-requests`, vendor New / Close / Info Changes). */
    val request_type: String = "all",
    /** Contract 1.49.0: all | pending | verified | approved | rejected | lapsed | discarded (the status filter of `outlet-requests`). */
    val request_status: String = "all",
    /** Contract 1.50.0: all | market | warehouse (the QC Type of `qc-report` and `route-qc`; it filters the app and the web QC alike). */
    val qc_source: String = "all",
    /** Contract 1.51.0: all | yes | no (the Gift Status filter of `astha-gift-choice`: an outlet with a chosen gift, or none yet). */
    val gift_status: String = "all",
    val std_criteria: CriteriaDto? = null,
    val memo_criteria: CriteriaDto? = null,
    val outlet_code: String? = null,
    /** Contract 1.72.0 (std-memo-by-route): std_memo (both columns per product), std or memo. */
    val std_memo_type: String = "std_memo",
    /** Contract 1.76.0 (std-memo-by-route): total, or one row more per channel or sub channel of the outlets. */
    val classification: String = "total",
    /** Contract 1.48.0 (amo-call): detail (one row per call, the default) or summary (AMO x day or month). */
    val report_type: String = "detail",
    /** Contract 1.48.0 (amo-call summary): the grouping of the summary, by date or by month. */
    val report_by: String = "date",
    /** Contract 1.48.0 (amo-call): one AMO; checked on the server against the caller's reach. */
    val user_id: Long? = null,
)
