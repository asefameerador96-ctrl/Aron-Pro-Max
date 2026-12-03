package com.aktcl.aron.backend.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * The switch `cfg.kpi.value_net_of_discount` (rows 45 and 58 of the Apsis gap list, D-MONEY-05; bool, default FALSE, global, editable in the admin portal): when ON, the VALUE the programme and KPI
 * figures count is what the SR's device showed at the sale, the line's gross LESS the offer discount priced on that line, instead of the gross alone (the vendor rule). When OFF (the default and the
 * state on every database until the owner turns it on) every figure is byte-identical to before this key existed; D-LOY-API-10 ("value is gross, the offer line is zero") is superseded ONLY on the switch-on path.
 *
 * The net of a line is `gross_mtk` minus the non-voided `app.memo_discount` rows of kind `offer` of that memo with that `line_no`. A MEMO-LEVEL offer (an Entire Memo offer, `line_no` NULL) belongs to no
 * line and no brand and is LEFT OUT of the line figures (the Astha report `astha` splits it pro rata by gross for its one cigarette-only total; the brand and SKU figures do not): the net is then
 * never below the truth for a brand, and a memo-level offer is stated, not guessed. Integer milli-taka throughout.
 */
object ValueNetOfDiscount {
    const val KEY = "cfg.kpi.value_net_of_discount"

    /** The stored value as the boolean it is: a stored `true`, else false (a malformed or absent value is OFF, the old behaviour). */
    fun valueOf(raw: String?): Boolean = runCatching { Json.parseToJsonElement(raw!!).jsonPrimitive.booleanOrNull }.getOrNull() ?: false

    /** The global switch valid at [at] (the cfg_value row, else the registry default of cfg_key, else OFF). */
    fun on(h: Handle, at: Instant = Instant.now()): Boolean = valueOf(
        h.createQuery(
            """
            SELECT coalesce((SELECT v.value FROM app.cfg_value v WHERE v.key = k.key AND v.scope_type = 'global' AND v.effective_from <= :at
                                AND (v.effective_to IS NULL OR v.effective_to > :at) ORDER BY v.effective_from DESC LIMIT 1), k.default_value)::text
              FROM app.cfg_key k WHERE k.key = :k
            """,
        ).bind("k", KEY).bind("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC)).mapTo(String::class.java).findOne().orElse(null),
    )

    /**
     * The SQL pieces of the switch for a query over `app.memo m` and `app.memo_line ml`: a LEFT JOIN of the per-line offer discount [join] (alias `od`) and the value expression [value]. Both are constants
     * (no user input); OFF gives no join and the plain gross, so the OFF query is the old one.
     */
    class Sql(val join: String, val value: String)

    fun sql(on: Boolean, memoAlias: String = "m", lineAlias: String = "ml"): Sql =
        if (!on) Sql("", "$lineAlias.gross_mtk")
        else Sql(
            """
            LEFT JOIN (SELECT d.memo_client_uuid, d.business_date, d.line_no, SUM(d.value_mtk)::bigint AS v
                         FROM app.memo_discount d WHERE d.kind = 'offer' AND d.voided_at IS NULL AND d.line_no IS NOT NULL GROUP BY 1, 2, 3) od
                   ON od.memo_client_uuid = $memoAlias.client_uuid AND od.business_date = $memoAlias.business_date AND od.line_no = $lineAlias.line_no
            """.trimIndent(),
            "($lineAlias.gross_mtk - coalesce(od.v, 0))",
        )
}
