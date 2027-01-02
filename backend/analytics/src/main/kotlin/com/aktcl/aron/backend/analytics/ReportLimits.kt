package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Report limits read for the caller's role (lane reports-parity-2, V0403, D-REPORTS-PARITY-01): the role's value that is effective now (closed rows and
 * future-dated ones respected), else the global value of the server config, else the registry default. The SQL is the one of
 * [com.aktcl.aron.backend.platform.PiiReadBudget.limit] with the key as a bind.
 */
internal object ReportLimits {
    fun int(h: Handle, config: ServerConfig, key: String, role: Role, now: Instant, fallback: Int): Int =
        h.createQuery(
            """
            SELECT (v.value #>> '{}')::int FROM app.cfg_value v JOIN app.role_def r ON r.ordinal = v.scope_id
             WHERE v.key = :key AND v.scope_type = 'role' AND r.role = :role
               AND v.effective_from <= :now AND (v.effective_to IS NULL OR v.effective_to > :now)
             ORDER BY v.effective_from DESC, v.config_version DESC LIMIT 1
            """,
        ).bind("key", key).bind("role", role.wire).bind("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)).mapTo(Int::class.java).findOne().orElse(null)
            ?: runCatching { config.int(key) }.getOrDefault(fallback)
}

/**
 * The `cfg.report.*` settings of one run (V0403), read once per request; a key the server config does not carry yet reads its registry default.
 *  - [airFlagRule] `min_days` (SR sheet: the issue happened on at least [airFlagMinDays] days of the period; Summary and unit sheets: SR-days with the issue / working days) or `share_of_days` (on more than half of the days worked).
 *  - [airWorkingDaysOnly] true leaves non-working days out of the SR Efficiency sheets; false counts every calendar day, as the previous system does.
 *  - [airFirstCallCutoff] (HH:mm, Dhaka), [airShortCallSeconds], [airOutsideGeoCalls], [airGradeAMax], [airGradeBMax]: the cut-offs and grade bands of the SR Efficiency sheets (V0430).
 *  - [noBlmRule] `listed_territories` (memos without bidi, lighter or match count only in the territories whose code is in [noBlmTerritories]; an empty list = everywhere) or `all_territories` (V0439).
 *  - [geoLayout] `vendor`, `both` or `new` (Geo Fencing Progression columns).
 *  - [geoCountRule] `any_location` (every completed call with a real position counts as captured, as the previous system counts) or `in_radius` (only a call inside the shop's radius) (V0435).
 *  - [valueNetOfDiscount] `cfg.kpi.value_net_of_discount`: the Astha value is the list-price value of the sales (false, the default and the previous system) or that less the offers given.
 *  - [stdMemoSubtotals] zone, territory, division, wing and grand total rows in the STD Memo Excel file.
 */
class ReportSettings(
    val airFlagRule: String = "min_days", val airFlagMinDays: Int = 14, val airWorkingDaysOnly: Boolean = false,
    val geoLayout: String = "both", val stdMemoSubtotals: Boolean = true,
    val airFirstCallCutoff: String = "10:00", val airShortCallSeconds: Int = 180, val airOutsideGeoCalls: Int = 10, val airGradeAMax: Int = 20, val airGradeBMax: Int = 40,
    val geoCountRule: String = "any_location", val valueNetOfDiscount: Boolean = false,
    val noBlmRule: String = "listed_territories", val noBlmTerritories: List<String> = emptyList(),
) {
    /** The condition of a captured call on `dw.v_visit` [alias], see [geoCountRule]. A mocked position never counts. */
    fun capturedClause(alias: String): String =
        if (geoCountRule == "in_radius") "$alias.within_fence" else "NOT coalesce($alias.is_mock, false) AND ($alias.within_fence OR coalesce($alias.server_verdict, $alias.device_verdict) = 'out_of_range' OR coalesce($alias.server_distance_m, $alias.distance_m) IS NOT NULL)"

    /** `10 AM`, or `09:30 AM` when the cut-off is not a full hour. */
    val cutoffLabel: String get() = java.time.LocalTime.parse(airFirstCallCutoff).format(java.time.format.DateTimeFormatter.ofPattern(if (airFirstCallCutoff.endsWith(":00")) "h a" else "h:mm a", java.util.Locale.ENGLISH))

    /** `3 Min`, or `150 Sec` when it is not a full minute. */
    val shortCallLabel: String get() = if (airShortCallSeconds % 60 == 0) "${airShortCallSeconds / 60} Min" else "$airShortCallSeconds Sec"

    companion object {
        private val CODE = Regex("[A-Za-z0-9_-]{1,40}")
        private val TIME = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

        fun read(config: ServerConfig): ReportSettings = ReportSettings(
            airFlagRule = runCatching { config.string("cfg.report.air_flag_rule") }.getOrNull()?.takeIf { it == "min_days" || it == "share_of_days" } ?: "min_days",
            airFlagMinDays = runCatching { config.int("cfg.report.air_flag_min_days") }.getOrNull()?.takeIf { it in 1..31 } ?: 14,
            airWorkingDaysOnly = runCatching { config.bool("cfg.report.air_working_days_only") }.getOrDefault(false),
            airFirstCallCutoff = runCatching { config.string("cfg.report.air_first_call_cutoff") }.getOrNull()?.takeIf { TIME.matches(it) } ?: "10:00",
            airShortCallSeconds = runCatching { config.int("cfg.report.air_short_call_seconds") }.getOrNull()?.takeIf { it in 10..1800 } ?: 180,
            airOutsideGeoCalls = runCatching { config.int("cfg.report.air_outside_geo_calls") }.getOrNull()?.takeIf { it in 0..200 } ?: 10,
            airGradeAMax = runCatching { config.int("cfg.report.air_grade_a_max_pct") }.getOrNull()?.takeIf { it in 0..100 } ?: 20,
            airGradeBMax = runCatching { config.int("cfg.report.air_grade_b_max_pct") }.getOrNull()?.takeIf { it in 0..100 } ?: 40,
            noBlmRule = runCatching { config.string("cfg.report.no_blm_rule") }.getOrNull()?.takeIf { it == "listed_territories" || it == "all_territories" } ?: "listed_territories",
            noBlmTerritories = runCatching { (config.value("cfg.report.no_blm_territories") as JsonArray).map { it.jsonPrimitive.content } }.getOrDefault(emptyList()).filter { CODE.matches(it) }.distinct(),
            geoLayout = runCatching { config.string("cfg.report.geo_progression_layout") }.getOrNull()?.takeIf { it in setOf("vendor", "both", "new") } ?: "both",
            geoCountRule = runCatching { config.string("cfg.report.geo_count_rule") }.getOrNull()?.takeIf { it == "any_location" || it == "in_radius" } ?: "any_location",
            valueNetOfDiscount = runCatching { config.bool("cfg.kpi.value_net_of_discount") }.getOrDefault(false),
            stdMemoSubtotals = runCatching { config.bool("cfg.report.std_memo_subtotals") }.getOrDefault(true),
        )
    }
}
