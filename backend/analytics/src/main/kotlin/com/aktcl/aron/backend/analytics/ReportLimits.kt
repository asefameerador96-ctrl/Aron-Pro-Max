package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.contract.Role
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
 *  - [airFlagRule] `min_days` (an SR is flagged when the issue happened on at least [airFlagMinDays] days of the period) or `share_of_days` (on more than half of the days worked).
 *  - [airWorkingDaysOnly] true leaves non-working days out of the SR Efficiency sheets; false counts every calendar day, as the previous system does.
 *  - [geoLayout] `vendor`, `both` or `new` (Geo Fencing Progression columns).
 *  - [stdMemoSubtotals] zone, territory, division, wing and grand total rows in the STD Memo Excel file.
 */
class ReportSettings(
    val airFlagRule: String = "min_days", val airFlagMinDays: Int = 14, val airWorkingDaysOnly: Boolean = false,
    val geoLayout: String = "both", val stdMemoSubtotals: Boolean = true,
) {
    companion object {
        fun read(config: ServerConfig): ReportSettings = ReportSettings(
            airFlagRule = runCatching { config.string("cfg.report.air_flag_rule") }.getOrNull()?.takeIf { it == "min_days" || it == "share_of_days" } ?: "min_days",
            airFlagMinDays = runCatching { config.int("cfg.report.air_flag_min_days") }.getOrNull()?.takeIf { it in 1..31 } ?: 14,
            airWorkingDaysOnly = runCatching { config.bool("cfg.report.air_working_days_only") }.getOrDefault(false),
            geoLayout = runCatching { config.string("cfg.report.geo_progression_layout") }.getOrNull()?.takeIf { it in setOf("vendor", "both", "new") } ?: "both",
            stdMemoSubtotals = runCatching { config.bool("cfg.report.std_memo_subtotals") }.getOrDefault(true),
        )
    }
}
