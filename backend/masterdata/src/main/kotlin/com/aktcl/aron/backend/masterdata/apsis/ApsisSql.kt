package com.aktcl.aron.backend.masterdata.apsis

/**
 * The SQL of the Apsis load. Plain JDBC statements (functions, DDL) and JDBI statements with named binds (`:name`); no value of the dump is ever
 * concatenated into SQL, only column names from [ApsisProfile] and the fixed table names below.
 */
internal object ApsisSql {
    const val STAGE = "apsis_stage"

    /** Executed with plain JDBC (the regular expressions contain characters a named-parameter parser would misread). */
    val functions: List<String> = listOf(
        // A deterministic uuid from a name: the first 128 bits of the SHA-256 of the text (not an RFC 4122 uuid). The same text always gives the same value.
        """CREATE OR REPLACE FUNCTION $STAGE.det_uuid(t text) RETURNS uuid LANGUAGE sql IMMUTABLE AS ${'$'}${'$'}
             SELECT substr(encode(sha256(convert_to(t, 'UTF8')), 'hex'), 1, 32)::uuid
           ${'$'}${'$'}""",
        // A date text is valid only if it is a real calendar date: '0000-00-00', '2023-02-30' and '2023-13-01' give NULL, never an error.
        """CREATE OR REPLACE FUNCTION $STAGE.safe_date(t text) RETURNS date LANGUAGE sql IMMUTABLE AS ${'$'}${'$'}
             SELECT CASE WHEN t ~ '^[1-9][0-9]{3}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])${'$'}'
                         THEN (CASE WHEN substr(t, 9, 2)::int <= extract(day FROM (date_trunc('month', (substr(t, 1, 7) || '-01')::timestamp) + interval '1 month' - interval '1 day'))::int
                                    THEN t::date END)
                    END
           ${'$'}${'$'}""",
        """CREATE OR REPLACE FUNCTION $STAGE.safe_ts(t text) RETURNS timestamp LANGUAGE sql IMMUTABLE AS ${'$'}${'$'}
             SELECT CASE WHEN t ~ '^[1-9][0-9]{3}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01]) ([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](\.[0-9]{1,6})?${'$'}'
                          AND $STAGE.safe_date(substr(t, 1, 10)) IS NOT NULL
                         THEN t::timestamp END
           ${'$'}${'$'}""",
        // A decimal text (plain or with an exponent, as mysqldump writes a DOUBLE) below 1e12, else NULL.
        """CREATE OR REPLACE FUNCTION $STAGE.safe_num(t text) RETURNS numeric LANGUAGE sql IMMUTABLE AS ${'$'}${'$'}
             SELECT CASE WHEN t ~ '^-?[0-9]{1,20}(\.[0-9]{1,20})?([eE][-+]?[0-9]{1,2})?${'$'}'
                         THEN (CASE WHEN abs(t::numeric) < 1000000000000 THEN t::numeric END) END
           ${'$'}${'$'}""",
        // The ONE definition of a line's value in integer milli-taka: round(total_price x 1000); a missing total falls back to volume x unit_price.
        """CREATE OR REPLACE FUNCTION $STAGE.gross_mtk(total text, unit text, vol bigint) RETURNS bigint LANGUAGE sql IMMUTABLE AS ${'$'}${'$'}
             SELECT CASE WHEN $STAGE.safe_num(total) IS NOT NULL THEN round($STAGE.safe_num(total) * 1000)::bigint
                         WHEN $STAGE.safe_num(unit) IS NOT NULL AND vol IS NOT NULL THEN round($STAGE.safe_num(unit) * vol * 1000)::bigint END
           ${'$'}${'$'}""",
    )

    val progressTable = """
        CREATE TABLE IF NOT EXISTS $STAGE.progress (
          step        text PRIMARY KEY,
          fingerprint text NOT NULL,
          stmts       int NOT NULL DEFAULT 0,
          rows_parsed bigint NOT NULL DEFAULT 0,
          last_id     bigint NOT NULL DEFAULT 0,
          finished    boolean NOT NULL DEFAULT false,
          updated_at  timestamptz NOT NULL DEFAULT now()
        )""".trimIndent()

    fun stagingTable(t: ApsisProfile.Table) = "CREATE TABLE IF NOT EXISTS $STAGE.\"${t.name}\" (${t.stagedDdl()})"

    /** (vendor table, our table, the column an operator override names, the vendor-side FROM, the match rules in order: basis to boolean-expression on `o`). */
    class Rule(val vendorTable: String, val tag: String, val ours: String, val overrideCol: String, val from: String, val matches: List<Pair<String, String>>)

    val crosswalk: List<Rule> = listOf(
        Rule("master_dep", "dep", "app.zone", "code", "$STAGE.master_dep v", listOf("code" to "o.code = v.code::text")),
        Rule(
            "master_sections", "section", "app.route", "code", "$STAGE.master_sections v LEFT JOIN $STAGE.master_routes r ON r.id = v.route_id",
            listOf("route_slug" to "o.code = r.slug", "route_code" to "o.code = r.code::text", "section_code" to "o.code = v.section_code"),
        ),
        Rule("master_field_forces", "ff", "app.app_user", "username", "$STAGE.master_field_forces v", listOf("employee_code" to "o.employee_code = v.code::text")),
        Rule("master_outlets", "outlet", "app.outlet", "code", "$STAGE.master_outlets v", listOf("outlet_code" to "o.code = v.outlet_code")),
        Rule("master_sku", "sku", "app.sku", "code", "$STAGE.master_sku v", listOf("material_code" to "o.code = v.material_code", "short_name" to "o.code = v.short_name")),
    )

    /** Match order: the operator's override, then our own external_ref ('apsis:<tag>:<vendor id>'), then the rules above. First hit wins; no hit = `unmatched`. */
    fun crosswalkInsert(r: Rule): String {
        val rules = r.matches.mapIndexed { i, (basis, expr) -> "SELECT o.id, '$basis' AS basis, ${i + 3} AS pr FROM ${r.ours} o WHERE $expr" }
        val union = (
            listOf(
                "SELECT o.id, 'override' AS basis, 1 AS pr FROM ${r.ours} o JOIN apsis_map.override ov ON ov.vendor_table = '${r.vendorTable}' AND ov.vendor_id = v.id AND o.${r.overrideCol} = ov.our_code",
                "SELECT o.id, 'external_ref' AS basis, 2 AS pr FROM ${r.ours} o WHERE o.external_ref = 'apsis:${r.tag}:' || v.id",
            ) + rules
            ).joinToString("\n         UNION ALL ")
        return """
            INSERT INTO apsis_map.id_map (vendor_table, vendor_id, row_uuid, our_id, match_basis, load_run)
            SELECT '${r.vendorTable}', v.id, $STAGE.det_uuid('apsis:${r.vendorTable}:' || v.id), m.id, COALESCE(m.basis, 'unmatched'), :run
              FROM ${r.from}
              LEFT JOIN LATERAL (
                SELECT x.id, x.basis FROM (
                  $union
                ) x ORDER BY x.pr LIMIT 1
              ) m ON true
            ON CONFLICT (vendor_table, vendor_id) DO UPDATE
              SET our_id = EXCLUDED.our_id, match_basis = EXCLUDED.match_basis, load_run = EXCLUDED.load_run""".trimIndent()
    }

    const val BATCH_TABLE = """
        CREATE TEMP TABLE _b (
          id bigint, d_raw text, d date, reason text, zone_id bigint, route_id bigint, outlet_id bigint, sku_id bigint, user_id bigint, unresolved smallint,
          dep_id bigint, section_id bigint, ff_id bigint, vendor_outlet_id bigint, vendor_sku_id bigint, outlet_code text, volume bigint, qty_base bigint,
          unit_price_mtk bigint, gross bigint, price_mismatch boolean, sold_at timestamptz, sold_date_differs boolean
        ) ON COMMIT DROP"""

    /** Classifies one id range of staged sales into `_b`. Binds: lo, hi, minDate, maxDate, sbu (nullable), pack (boolean), tz. */
    val classify = """
        INSERT INTO _b
        SELECT s.id, s.d_raw, s.d,
               CASE WHEN s.d IS NULL THEN 'bad_date'
                    WHEN s.d < :minDate OR s.d > :maxDate THEN 'date_out_of_window'
                    WHEN CAST(:sbu AS bigint) IS NOT NULL AND s.sbu_id IS DISTINCT FROM CAST(:sbu AS bigint) THEN 'other_sbu'
                    WHEN s.gross IS NULL THEN 'bad_amount'
                    WHEN zm.vendor_id IS NULL THEN 'orphan_dep'
                    WHEN zm.our_id IS NULL THEN 'unmapped_dep'
                    WHEN km.vendor_id IS NULL THEN 'orphan_sku'
                    WHEN km.our_id IS NULL THEN 'unmapped_sku'
               END,
               zm.our_id, sm.our_id, om.our_id, km.our_id, um.our_id,
               ((CASE WHEN om.our_id IS NULL THEN 1 ELSE 0 END) | (CASE WHEN sm.our_id IS NULL THEN 2 ELSE 0 END) | (CASE WHEN um.our_id IS NULL THEN 4 ELSE 0 END))::smallint,
               s.dep_id, s.section_id, s.ff_id, s.outlet_id, s.sku_id, s.outlet_code, s.volume,
               CASE WHEN CAST(:pack AS boolean) THEN s.volume * k.base_per_pack ELSE s.volume END,
               round(s.up * 1000)::bigint, s.gross,
               (s.up IS NOT NULL AND abs(s.gross - round(s.up * s.volume * 1000)) > 1),
               (s.ts_local AT TIME ZONE CAST(:tz AS text)),
               (s.ts_local IS NOT NULL AND s.d IS NOT NULL AND s.ts_local::date <> s.d)
          FROM (SELECT t.id, t.sbu_id, t.dep_id, t.ff_id, t.section_id, t.outlet_id, t.outlet_code, t.sku_id, t.volume, t."date" AS d_raw,
                       apsis_stage.safe_date(t."date") AS d, apsis_stage.safe_ts(t.sales_datetime) AS ts_local,
                       apsis_stage.safe_num(t.unit_price) AS up, apsis_stage.gross_mtk(t.total_price, t.unit_price, t.volume) AS gross
                  FROM apsis_stage.trans_sales_by_outlet t WHERE t.id > :lo AND t.id <= :hi) s
          LEFT JOIN apsis_map.id_map zm ON zm.vendor_table = 'master_dep' AND zm.vendor_id = s.dep_id
          LEFT JOIN apsis_map.id_map sm ON sm.vendor_table = 'master_sections' AND sm.vendor_id = s.section_id
          LEFT JOIN apsis_map.id_map om ON om.vendor_table = 'master_outlets' AND om.vendor_id = s.outlet_id
          LEFT JOIN apsis_map.id_map km ON km.vendor_table = 'master_sku' AND km.vendor_id = s.sku_id
          LEFT JOIN apsis_map.id_map um ON um.vendor_table = 'master_field_forces' AND um.vendor_id = s.ff_id
          LEFT JOIN app.sku k ON k.id = km.our_id""".trimIndent()

    val insertLoaded = """
        INSERT INTO apsis_hist.sales_line (business_date, vendor_id, row_uuid, zone_id, route_id, outlet_id, sku_id, user_id, unresolved, vendor_dep_id, vendor_section_id,
               vendor_ff_id, vendor_outlet_id, vendor_sku_id, outlet_code, volume_vendor, qty_base, unit_price_mtk, gross_mtk, price_mismatch, sold_at, sold_date_differs, load_run)
        SELECT d, id, apsis_stage.det_uuid('apsis:trans_sales_by_outlet:' || id), zone_id, route_id, outlet_id, sku_id, user_id, unresolved, dep_id, section_id,
               ff_id, vendor_outlet_id, vendor_sku_id, outlet_code, volume, qty_base, unit_price_mtk, gross, price_mismatch, sold_at, sold_date_differs, :run
          FROM _b WHERE reason IS NULL""".trimIndent()

    val insertQuarantine = """
        INSERT INTO apsis_hist.quarantine (vendor_table, vendor_id, reason, vendor_date, volume, gross_mtk, load_run)
        SELECT 'trans_sales_by_outlet', id, reason, d_raw, volume, COALESCE(gross, 0), :run FROM _b WHERE reason IS NOT NULL""".trimIndent()

    /** A re-run replaces what it loaded before for the same ids (the crosswalk may have improved): delete, then insert, in one transaction per batch. */
    val deleteQuarantine = "DELETE FROM apsis_hist.quarantine WHERE vendor_table = 'trans_sales_by_outlet' AND vendor_id > :lo AND vendor_id <= :hi"
    val deleteLoaded = "DELETE FROM apsis_hist.sales_line l USING _b b WHERE b.d IS NOT NULL AND l.business_date = b.d AND l.vendor_id = b.id"

    val rollupMonth = """
        INSERT INTO apsis_hist.sales_day (business_date, zone_id, route_id, sku_id, lines, outlets, qty_base, gross_mtk, load_run)
        SELECT business_date, zone_id, route_id, sku_id, count(*), count(DISTINCT vendor_outlet_id), sum(qty_base), sum(gross_mtk), :run
          FROM apsis_hist.sales_line WHERE business_date >= :from AND business_date < :to
         GROUP BY business_date, zone_id, route_id, sku_id""".trimIndent()

    val reconDay = """
        INSERT INTO apsis_hist.recon_day (load_run, vendor_date, staged_rows, staged_volume, staged_gross_mtk, loaded_rows, loaded_volume, loaded_gross_mtk,
               quarantined_rows, quarantined_volume, quarantined_gross_mtk, summary_volume, summary_gross_mtk, ok)
        SELECT :run, k, COALESCE(st.r, 0), COALESCE(st.v, 0), COALESCE(st.g, 0), COALESCE(ld.r, 0), COALESCE(ld.v, 0), COALESCE(ld.g, 0),
               COALESCE(qu.r, 0), COALESCE(qu.v, 0), COALESCE(qu.g, 0), sm.v, sm.g,
               (COALESCE(st.r, 0) = COALESCE(ld.r, 0) + COALESCE(qu.r, 0) AND COALESCE(st.v, 0) = COALESCE(ld.v, 0) + COALESCE(qu.v, 0)
                AND COALESCE(st.g, 0) = COALESCE(ld.g, 0) + COALESCE(qu.g, 0))
          FROM (SELECT COALESCE(k, '(null)') AS k FROM (SELECT "date" AS k FROM apsis_stage.trans_sales_by_outlet
                  UNION SELECT business_date::text FROM apsis_hist.sales_line
                  UNION SELECT vendor_date FROM apsis_hist.quarantine WHERE vendor_table = 'trans_sales_by_outlet') u) keys(k)
          LEFT JOIN (SELECT COALESCE("date", '(null)') AS k, count(*) AS r, sum(volume)::bigint AS v,
                            sum(COALESCE(apsis_stage.gross_mtk(total_price, unit_price, volume), 0))::bigint AS g
                       FROM apsis_stage.trans_sales_by_outlet GROUP BY 1) st USING (k)
          LEFT JOIN (SELECT business_date::text AS k, count(*) AS r, sum(volume_vendor)::bigint AS v, sum(gross_mtk)::bigint AS g FROM apsis_hist.sales_line GROUP BY 1) ld USING (k)
          LEFT JOIN (SELECT COALESCE(vendor_date, '(null)') AS k, count(*) AS r, sum(volume)::bigint AS v, sum(gross_mtk)::bigint AS g
                       FROM apsis_hist.quarantine WHERE vendor_table = 'trans_sales_by_outlet' GROUP BY 1) qu USING (k)
          LEFT JOIN (SELECT COALESCE("date", '(null)') AS k, sum(total_volume)::bigint AS v, sum(round(apsis_stage.safe_num(total_value) * 1000))::bigint AS g
                       FROM apsis_stage.trans_section_summary GROUP BY 1) sm USING (k)""".trimIndent()
}
