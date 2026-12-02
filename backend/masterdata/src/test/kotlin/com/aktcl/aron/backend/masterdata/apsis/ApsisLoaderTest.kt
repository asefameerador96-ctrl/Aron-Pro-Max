package com.aktcl.aron.backend.masterdata.apsis

import com.aktcl.aron.backend.platform.FreshDb
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The Apsis loader on SYNTHETIC mysqldump files and a throwaway database (the migrated schema, our own masters inserted by the test). The vendor's dump, its
 * rows and its totals are never used: every id, code, date and amount below is invented.
 */
class ApsisLoaderTest {
    private lateinit var fresh: FreshDb
    private lateinit var dir: Path

    private fun withEnv(block: () -> Unit) {
        fresh = FreshDb.create()
        dir = Files.createTempDirectory("apsis-synth")
        try { block() } finally { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun exec(sql: String) { fresh.db.jdbi.useHandle<Exception> { h -> h.execute(sql) } }
    private fun str(sql: String): String? = fresh.db.jdbi.withHandle<String?, Exception> { h -> h.createQuery(sql).mapTo(String::class.java).findOne().orElse(null) }
    private fun long(sql: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }

    /** Our masters: two zones, one route, two outlets, two SKUs (20 and 10 sticks a pack) and one SR. Codes follow the loader's documented match rules. */
    private fun seedMasters() {
        exec("INSERT INTO app.wing (code, name) VALUES ('W1', 'Wing')")
        exec("INSERT INTO app.division (code, name, wing_id) SELECT 'D1', 'Div', id FROM app.wing WHERE code = 'W1'")
        exec("INSERT INTO app.territory (code, name, division_id) SELECT 'T1', 'Terr', id FROM app.division WHERE code = 'D1'")
        exec("INSERT INTO app.zone (code, name, territory_id) SELECT '101', 'Zone A', id FROM app.territory WHERE code = 'T1'")
        exec("INSERT INTO app.zone (code, name, territory_id) SELECT '102', 'Zone B', id FROM app.territory WHERE code = 'T1'")
        exec("INSERT INTO app.cluster (zone_id, name) SELECT id, 'C' FROM app.zone WHERE code = '101'")
        exec("INSERT INTO app.route (code, name, zone_id, kind, visit_days_mask) SELECT 'RT-1', 'Route 1', id, 'sr', 127 FROM app.zone WHERE code = '101'")
        for (c in listOf("OUT-1", "OUT-2")) exec("INSERT INTO app.outlet (code, name, owner_name, zone_id, cluster_id, channel) SELECT '$c', 'Shop', 'Owner', z.id, c.id, 'GT' FROM app.zone z JOIN app.cluster c ON c.zone_id = z.id WHERE z.code = '101'")
        exec("INSERT INTO app.product_node (level, code, name) VALUES ('category', 'CAT', 'Cat')")
        exec("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'segment', id, 'SEG', 'Seg' FROM app.product_node WHERE code = 'CAT'")
        exec("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'brand', id, 'BR', 'Brand' FROM app.product_node WHERE code = 'SEG'")
        exec("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'variant', id, 'VAR', 'Variant' FROM app.product_node WHERE code = 'BR'")
        for ((code, pack) in listOf("SKU-A" to 20, "SKU-B" to 10)) exec(
            "INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default) SELECT '$code', id, 'cigarette', '$code', '$code', 'stick', $pack, 'pack' FROM app.product_node WHERE code = 'VAR'",
        )
        exec("INSERT INTO app.app_user (username, full_name, role, employee_code, home_zone_id) SELECT 'srone', 'SR One', 'SR', '5001', id FROM app.zone WHERE code = '101'")
    }

    private fun sale(
        id: Long, date: String?, dep: Int = 1, ff: Int = 50, section: Int = 100, outlet: Int = 1000, outletCode: String = "OUT-1", sku: Int = 5, vol: Int = 10,
        up: String? = "7.935", total: String? = "79.35", dt: String? = "auto", sbu: Int = 1,
    ): Map<String, Any?> = mapOf(
        "id" to id, "sbu_id" to sbu, "dep_id" to dep, "ff_id" to ff, "section_id" to section, "section_code" to "1-10-100", "outlet_id" to outlet, "outlet_code" to outletCode,
        "sku_id" to sku, "volume" to vol, "unit_price" to up, "total_price" to total, "date" to date, "sales_datetime" to (if (dt == "auto") date?.let { "$it 12:00:00" } else dt), "created_at" to "2026-03-31 20:00:00",
    )

    /** The scenario of the tests: 16 sales rows, 7 loadable and 9 quarantined for 7 different reasons (see [expectedQuarantine]). */
    private fun salesRows(): List<Map<String, Any?>> = listOf(
        sale(1, "2026-03-31", dt = "2026-03-31 23:59:59"),                                              // loadable, all resolved, 10 x 7.935 = 79.35
        sale(2, "2026-04-01", dt = "2026-03-31 23:30:00"),                                              // business date 04-01, sale time 03-31 local: kept as the vendor has it
        sale(3, "0000-00-00"),                                                                          // zero date
        sale(4, "2023-02-30"),                                                                          // impossible date
        sale(5, "1999-12-31"),                                                                          // before the window
        sale(6, "2099-01-01"),                                                                          // after the window
        sale(7, "2026-04-02", dep = 3),                                                                 // the vendor zone exists, ours does not: unmapped
        sale(8, "2026-04-02", dep = 77),                                                                // no such vendor zone: orphan
        sale(9, "2026-04-02", sku = 7),                                                                 // vendor SKU with no SKU of ours
        sale(10, "2026-04-02", sku = 88),                                                               // no such vendor SKU
        sale(11, "2026-04-02", section = 101, outlet = 1002, outletCode = "GH'OST", ff = 51),           // loadable, outlet, route and field force unresolved (flags 1+2+4)
        sale(12, "2026-04-03", vol = 3, up = "10", total = "31.0"),                                     // total differs from volume x unit price
        sale(13, "2026-04-04", vol = 4, up = "2.5", total = null),                                      // missing total: volume x unit price
        sale(14, "2026-04-05", vol = 1, up = "0.0012", total = "1.2e-3"),                               // exponent notation
        sale(15, "2026-04-06", vol = -2, up = "7.935", total = "-15.87"),                               // negative quantity
        sale(16, "2026-04-06", total = "abc", up = null),                                               // no usable amount
    )
    private val expectedQuarantine = mapOf("bad_amount" to 1L, "bad_date" to 2L, "date_out_of_window" to 2L, "orphan_dep" to 1L, "orphan_sku" to 1L, "unmapped_dep" to 1L, "unmapped_sku" to 1L)

    private fun writeDump(sales: List<Map<String, Any?>> = salesRows(), perStatement: Int = 1000, field: ((List<ApsisProfile.Col>) -> List<ApsisProfile.Col>)? = null) {
        val p = ApsisProfile
        SyntheticDump.write(dir, p.masterDep, listOf(mapOf("id" to 1, "code" to 101, "status" to 1), mapOf("id" to 2, "code" to 102, "status" to 1), mapOf("id" to 3, "code" to 999, "status" to 1)))
        SyntheticDump.write(dir, p.masterRoutes, listOf(mapOf("id" to 10, "code" to 7, "dep_id" to 1, "slug" to "RT-1", "status" to 1)))
        SyntheticDump.write(dir, p.masterSections, listOf(
            mapOf("id" to 100, "code" to 1, "dep_id" to 1, "section_code" to "1-10-100", "route_id" to 10, "status" to 1),
            mapOf("id" to 101, "code" to 2, "dep_id" to 1, "section_code" to "1-11-101", "route_id" to 11, "status" to 1),
        ))
        SyntheticDump.write(dir, p.masterFieldForces, listOf(mapOf("id" to 50, "code" to 5001, "dep_id" to 1, "user_type" to 41, "status" to 1, "deleted_at" to null)), definitionOverride = field)
        SyntheticDump.write(dir, p.masterOutlets, listOf(
            mapOf("id" to 1000, "outlet_code" to "OUT-1", "status" to 1), mapOf("id" to 1001, "outlet_code" to "OUT-2", "status" to 1), mapOf("id" to 1002, "outlet_code" to "GH'OST", "status" to 1),
        ))
        SyntheticDump.write(dir, p.masterSku, listOf(
            mapOf("id" to 5, "sbu_id" to 1, "short_name" to "A", "material_code" to "SKU-A", "pack_size" to 20, "sales_enable" to 1, "status" to 1),
            mapOf("id" to 6, "sbu_id" to 1, "short_name" to "B", "material_code" to "SKU-B", "pack_size" to 10, "sales_enable" to 1, "status" to 1),
            mapOf("id" to 7, "sbu_id" to 1, "short_name" to "NOPE", "material_code" to "NOPE", "pack_size" to 5, "sales_enable" to 1, "status" to 1),
        ))
        SyntheticDump.write(dir, p.salesByOutlet, sales, perStatement)
        SyntheticDump.write(dir, p.sectionSummary, listOf(
            mapOf("id" to 1, "sbu_id" to 1, "dep_id" to 1, "ff_id" to "50", "section_id" to 100, "date" to "2026-03-31", "target_outlet" to 5, "visited" to 4, "total_volume" to 10, "total_value" to "79.35", "successfull_call" to 3),
            mapOf("id" to 2, "sbu_id" to 1, "dep_id" to 1, "ff_id" to "50", "section_id" to 100, "date" to "2026-04-01", "target_outlet" to 5, "visited" to 4, "total_volume" to 99, "total_value" to "1.0", "successfull_call" to 3),
        ))
    }

    private fun options(
        unit: VolumeUnit? = VolumeUnit.BASE, dry: Boolean = false, reset: Boolean = false, sbu: Long? = null, overrides: Path? = null, phases: Set<Phase> = Phase.entries.toSet(),
        batchStatements: Int = 25, batchRows: Int = 200_000,
    ) = ApsisOptions(
        dumpDir = dir, dryRun = dry, volumeUnit = unit, minDate = LocalDate.of(2019, 1, 1), maxDate = LocalDate.of(2026, 12, 31), sbuId = sbu, overridesFile = overrides,
        phases = phases, resetHistory = reset, batchStatements = batchStatements, batchRows = batchRows,
    )

    private fun loader(o: ApsisOptions) = ApsisLoader(fresh.db, ApsisTarget.forSyntheticTests(fresh.url), o)
    private fun load(o: ApsisOptions = options()): ApsisReport = loader(o).run()

    private fun snapshot(): String = str(
        "SELECT string_agg(x, E'\\n' ORDER BY x) FROM (" +
            "SELECT 'S ' || row_to_json(s)::text AS x FROM apsis_hist.sales_line s UNION ALL SELECT 'Q ' || row_to_json(q)::text FROM apsis_hist.quarantine q " +
            "UNION ALL SELECT 'M ' || row_to_json(m)::text FROM apsis_map.id_map m UNION ALL SELECT 'D ' || row_to_json(d)::text FROM apsis_hist.sales_day d " +
            "UNION ALL SELECT 'R ' || row_to_json(r)::text FROM apsis_hist.recon_day r UNION ALL SELECT 'T ' || row_to_json(t)::text FROM apsis_hist.recon_table t) u",
    ) ?: ""

    private fun nameUuid(s: String): UUID {
        val h = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        return UUID.fromString("${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20, 32)}")
    }

    // ------------------------------------------------------------------------------------------------------------------------------------------

    @Test
    fun loadsTheScenarioQuarantinesWhatItMustAndReconciles() = withEnv {
        seedMasters(); writeDump()
        val r = load()
        assertEquals(16, r.stagedSales)
        assertEquals(7, r.loadedSales)
        assertEquals(expectedQuarantine, r.quarantinedByReason.toMap())
        assertEquals(9, r.quarantinedTotal)
        assertEquals(1, r.unresolvedOutlet); assertEquals(1, r.unresolvedRoute); assertEquals(1, r.unresolvedUser)
        assertEquals(1, r.priceMismatch); assertEquals(1, r.soldDateDiffers); assertEquals(1, r.negativeVolume)
        assertTrue(r.reconciled, "every date: staged = loaded + quarantined in rows, volume and money")
        assertEquals(1, r.reconSummaryDiffers, "the vendor's own section summary differs on one date; informational")
        assertEquals(8, r.reconTablesOk)
        // Nothing is dropped silently: the loaded and quarantined rows together are exactly the staged rows.
        assertEquals(16, long("SELECT (SELECT count(*) FROM apsis_hist.sales_line) + (SELECT count(*) FROM apsis_hist.quarantine)"))
        assertEquals(26, r.tables.size)
        assertEquals(8, r.tables.count { it.loaded })
    }

    @Test
    fun moneyIsIntegerMilliTakaQuantitiesAreBaseUnitsAndDatesAreTheVendorBusinessDates() = withEnv {
        seedMasters(); writeDump(); load()
        assertEquals("79350", str("SELECT gross_mtk::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        assertEquals("7935", str("SELECT unit_price_mtk::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        assertEquals("31000", str("SELECT gross_mtk::text FROM apsis_hist.sales_line WHERE vendor_id = 12"))
        assertEquals("true", str("SELECT price_mismatch::text FROM apsis_hist.sales_line WHERE vendor_id = 12"))
        assertEquals("10000", str("SELECT gross_mtk::text FROM apsis_hist.sales_line WHERE vendor_id = 13"), "a missing total falls back to volume x unit price")
        assertEquals("1", str("SELECT gross_mtk::text FROM apsis_hist.sales_line WHERE vendor_id = 14"), "1.2e-3 Tk = 1.2 milli-taka rounds to 1")
        assertEquals("-15870", str("SELECT gross_mtk::text FROM apsis_hist.sales_line WHERE vendor_id = 15"))
        assertEquals("false", str("SELECT price_mismatch::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        // Date edges: the vendor `date` is the business date, never recomputed from the 20:00 UTC created_at (which is 02:00 the next day in Dhaka) or from sales_datetime.
        assertEquals("2026-03-31", str("SELECT business_date::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        assertEquals("2026-04-01", str("SELECT business_date::text FROM apsis_hist.sales_line WHERE vendor_id = 2"))
        assertEquals("true", str("SELECT sold_date_differs::text FROM apsis_hist.sales_line WHERE vendor_id = 2"))
        assertEquals("false", str("SELECT sold_date_differs::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        // sales_datetime is read as Asia/Dhaka wall clock (UTC+6): 23:30 local = 17:30 UTC.
        assertEquals("2026-03-31 17:30:00", str("SELECT to_char(sold_at AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS') FROM apsis_hist.sales_line WHERE vendor_id = 2"))
        // The month partitions exist for the months that hold rows, and the default (none) never receives a row.
        assertEquals("2", str("SELECT count(*)::text FROM pg_inherits WHERE inhparent = 'apsis_hist.sales_line'::regclass"))
    }

    @Test
    fun everyLoadedRowIsMarkedAsImportedHistoryAndCarriesADeterministicUuid() = withEnv {
        seedMasters(); writeDump(); load()
        assertEquals("0", str("SELECT count(*)::text FROM apsis_hist.sales_line WHERE data_origin <> 'apsis_import'"))
        assertEquals("0", str("SELECT count(*)::text FROM apsis_hist.sales_day WHERE data_origin <> 'apsis_import'"))
        assertEquals(nameUuid("apsis:trans_sales_by_outlet:1").toString(), str("SELECT row_uuid::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        assertEquals(nameUuid("apsis:master_outlets:1000").toString(), str("SELECT row_uuid::text FROM apsis_map.id_map WHERE vendor_table = 'master_outlets' AND vendor_id = 1000"))
        // Nothing of the history is in app or dw: no memo, no due, no point, no stock row came from the dump.
        assertEquals("0", str("SELECT count(*)::text FROM app.memo"))
        assertEquals("0", str("SELECT count(*)::text FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname IN ('app','dw') AND c.relname LIKE '%apsis%'"))
    }

    @Test
    fun theCrosswalkMatchesByCodeAndKeepsUnmatchedAndOrphanRowsCounted() = withEnv {
        seedMasters(); writeDump()
        val r = load()
        val cw = r.crosswalk.associateBy { it.vendorTable }
        assertEquals(3, cw.getValue("master_dep").vendorRows); assertEquals(2, cw.getValue("master_dep").matched); assertEquals(1, cw.getValue("master_dep").unmatched)
        assertEquals(1, cw.getValue("master_sections").matched, "only the section whose vendor route exists and whose route code is ours")
        assertEquals(2, cw.getValue("master_outlets").matched)
        assertEquals(2, cw.getValue("master_sku").matched)
        assertEquals(1, cw.getValue("master_field_forces").matched)
        assertEquals("route_slug", str("SELECT match_basis FROM apsis_map.id_map WHERE vendor_table = 'master_sections' AND vendor_id = 100"))
        assertEquals("unmatched", str("SELECT match_basis FROM apsis_map.id_map WHERE vendor_table = 'master_dep' AND vendor_id = 3"))
        assertEquals("0", str("SELECT count(*)::text FROM apsis_map.id_map WHERE vendor_table = 'master_sections' AND vendor_id = 101 AND our_id IS NOT NULL"))
    }

    @Test
    fun anExternalRefAndAnOperatorOverrideBeatTheCodeRulesAndChangeWhatLoads() = withEnv {
        seedMasters(); writeDump()
        exec("UPDATE app.zone SET external_ref = 'apsis:dep:3' WHERE code = '102'")     // vendor zone 3 is our zone 102 by our own record
        val file = dir.resolve("overrides.csv")
        Files.writeString(file, "vendor_table,vendor_id,our_code\nmaster_sku,7,SKU-B\n# a comment\n")
        val r = load(options(overrides = file))
        assertEquals(1, r.overridesLoaded)
        assertEquals("external_ref", str("SELECT match_basis FROM apsis_map.id_map WHERE vendor_table = 'master_dep' AND vendor_id = 3"))
        assertEquals("override", str("SELECT match_basis FROM apsis_map.id_map WHERE vendor_table = 'master_sku' AND vendor_id = 7"))
        // Rows 7 (zone 3) and 9 (SKU 7) are now loadable; the others stay quarantined.
        assertEquals(9, r.loadedSales)
        assertEquals(mapOf("bad_amount" to 1L, "bad_date" to 2L, "date_out_of_window" to 2L, "orphan_dep" to 1L, "orphan_sku" to 1L), r.quarantinedByReason.toMap())
        assertTrue(r.reconciled)
    }

    @Test
    fun thePackUnitMultipliesByOurBasePerPackAndAChangedUnitNeedsAReset() = withEnv {
        seedMasters(); writeDump()
        load(options(unit = VolumeUnit.PACK))
        assertEquals("200", str("SELECT qty_base::text FROM apsis_hist.sales_line WHERE vendor_id = 1"), "10 packs of 20 sticks")
        assertEquals("10", str("SELECT volume_vendor::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        val e = assertFailsWith<ApsisException> { load(options(unit = VolumeUnit.BASE)) }
        assertTrue(e.message!!.contains("--reset-history"))
        assertEquals("200", str("SELECT qty_base::text FROM apsis_hist.sales_line WHERE vendor_id = 1"), "a refused run changed nothing")
        load(options(unit = VolumeUnit.BASE, reset = true))
        assertEquals("10", str("SELECT qty_base::text FROM apsis_hist.sales_line WHERE vendor_id = 1"))
        assertEquals("7", str("SELECT count(*)::text FROM apsis_hist.sales_line"))
    }

    @Test
    fun aHistoryStartedWithTheDefaultMaxDateResumesOnAnotherDayAndKeepsItsWindow() = withEnv {
        seedMasters(); writeDump()
        fun opts(max: LocalDate? = null) = ApsisOptions(dumpDir = dir, volumeUnit = VolumeUnit.BASE, minDate = LocalDate.of(2019, 1, 1), maxDate = max)
        val first = opts()
        assertTrue(first.signature().contains("max=auto"), "the default window is not part of the signature")
        load(first)
        val stored = str("SELECT fingerprint FROM apsis_stage.progress WHERE step = 'history'")!!
        assertTrue(stored.endsWith("|pin=${first.maxDate}"))
        // The next Dhaka day: the run that wrote the checkpoint used an earlier default, and is not finished.
        val before = LocalDate.of(2026, 12, 31)
        exec("UPDATE apsis_stage.progress SET fingerprint = '${first.signature()}|pin=$before', finished = false, last_id = 0 WHERE step = 'history'")
        val second = opts()
        val r = load(second)
        assertEquals(before, second.maxDate, "the resume reuses the pinned window")
        assertTrue(r.loadedSales > 0)
        // An explicit window that differs is still a change of options.
        val e = assertFailsWith<ApsisException> { load(opts(LocalDate.of(2026, 12, 31))) }
        assertTrue(e.message!!.contains("--reset-history"))
    }

    @Test
    fun theUnitMustBeStatedAndSeveralBusinessUnitsMustBeNamed() = withEnv {
        seedMasters(); writeDump(salesRows() + sale(17, "2026-04-07", sbu = 2))
        val noUnit = assertFailsWith<ApsisException> { load(options(unit = null)) }
        assertTrue(noUnit.message!!.contains("--volume-unit"))
        val noSbu = assertFailsWith<ApsisException> { load(options()) }
        assertTrue(noSbu.message!!.contains("--sbu"))
        val r = load(options(sbu = 1))
        assertEquals(1L, r.quarantinedByReason["other_sbu"])
        assertEquals(7, r.loadedSales)
        assertTrue(r.reconciled)
    }

    @Test
    fun aRerunOfTheSameInputChangesNothing() = withEnv {
        seedMasters(); writeDump(perStatement = 5)
        load()
        val first = snapshot()
        assertTrue(first.isNotBlank())
        val again = load()
        assertEquals(first, snapshot(), "same dump, same options, same masters: every row of every table is identical")
        assertEquals(7, again.loadedSales); assertEquals(9, again.quarantinedTotal)
        val third = load(options(phases = setOf(Phase.CROSSWALK, Phase.HISTORY, Phase.ROLLUP, Phase.RECONCILE)))
        assertEquals(first, snapshot())
        assertTrue(third.reconciled)
    }

    @Test
    fun aKilledStageResumesFromItsCheckpointAndEndsWithTheSameStagedRows() = withEnv {
        seedMasters(); writeDump(perStatement = 3)
        val clean = load(options(batchStatements = 1)); val cleanSnapshot = snapshot()
        // Start over on a second database, crash after the second committed statement of the sales table, resume.
        fresh.close(); fresh = FreshDb.create(); seedMasters()
        var crashes = 0
        val first = loader(options(batchStatements = 1, phases = setOf(Phase.STAGE)))
        first.afterStageFlushForTests = { table, stmt -> if (table == "trans_sales_by_outlet" && stmt == 2) { crashes++; throw IllegalStateException("simulated kill") } }
        assertFailsWith<IllegalStateException> { first.run() }
        assertEquals(1, crashes)
        assertEquals("false", str("SELECT finished::text FROM apsis_stage.progress WHERE step = 'stage:trans_sales_by_outlet'"))
        assertEquals("2", str("SELECT stmts::text FROM apsis_stage.progress WHERE step = 'stage:trans_sales_by_outlet'"))
        assertEquals("6", str("SELECT count(*)::text FROM apsis_stage.trans_sales_by_outlet"), "two statements of three rows were committed, no row twice")
        val resumed = load(options(batchStatements = 1))
        assertEquals(2, resumed.tables.first { it.name == "trans_sales_by_outlet" }.resumedFrom)
        assertEquals(snapshotOf(clean), snapshotOf(resumed))
        assertEquals(cleanSnapshot, snapshot())
        assertEquals("16", str("SELECT count(*)::text FROM apsis_stage.trans_sales_by_outlet"))
    }

    private fun snapshotOf(r: ApsisReport) =
        r.render().lines().filter { !it.startsWith("environment") }.joinToString("\n") { it.replace(Regex(" \\(resumed after statement \\d+\\)"), "") }

    @Test
    fun passwordsAndEveryPersonalColumnNeverReachTheDatabase() = withEnv {
        seedMasters(); writeDump(); load()
        val tables = fresh.db.jdbi.withHandle<List<String>, Exception> { h ->
            h.createQuery("SELECT n.nspname || '.' || c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname IN ('apsis_stage','apsis_map','apsis_hist') AND c.relkind IN ('r','p')").mapTo(String::class.java).list()
        }
        assertTrue(tables.size > 8)
        for (t in tables) assertEquals(0, long("SELECT count(*) FROM $t x WHERE x::text LIKE '%${SyntheticDump.MARKER}%'"), "$t holds a value of a dropped column")
        val cols = fresh.db.jdbi.withHandle<List<String>, Exception> { h ->
            h.createQuery("SELECT column_name FROM information_schema.columns WHERE table_schema = 'apsis_stage'").mapTo(String::class.java).list()
        }
        assertTrue(cols.none { it.contains("password") || it == "nid" || it == "fullname" || it == "username" || it == "contact_no" || it == "email" })
        assertEquals(1, long("SELECT count(*) FROM apsis_stage.master_field_forces"), "the field-force row itself is staged, without its credentials")
    }

    @Test
    fun aDumpWhoseDefinitionDiffersFromTheProfileIsRefusedBeforeAnyRowIsLoaded() = withEnv {
        seedMasters()
        writeDump(field = { cols -> cols.toMutableList().also { val a = it[6]; it[6] = ApsisProfile.Col("web_password", a.type, null); it[7] = ApsisProfile.Col("password", a.type, null) } })
        val e = assertFailsWith<ApsisException> { load() }
        assertTrue(e.message!!.contains("master_field_forces") && e.message!!.contains("differs from the profile"))
        assertEquals("0", str("SELECT count(*)::text FROM apsis_stage.progress WHERE step = 'stage:master_field_forces'"))
    }

    @Test
    fun aDuplicatePrimaryKeyInTheDumpIsRefusedNotMerged() = withEnv {
        seedMasters(); writeDump(salesRows() + sale(1, "2026-03-31"))
        val e = assertFailsWith<ApsisException> { load() }
        assertTrue(e.message!!.contains("duplicate primary key") && e.message!!.contains("trans_sales_by_outlet"))
        assertEquals("0", str("SELECT count(*)::text FROM apsis_hist.sales_line"))
    }

    @Test
    fun aDryRunWritesNothingAndReportsWhatALoadWouldDo() = withEnv {
        seedMasters(); writeDump()
        val staged = load(options(phases = setOf(Phase.STAGE)))
        assertEquals(16, staged.tables.first { it.name == "trans_sales_by_outlet" }.stagedRows)
        val before = long("SELECT (SELECT count(*) FROM apsis_map.id_map) + (SELECT count(*) FROM apsis_hist.sales_line) + (SELECT count(*) FROM apsis_hist.quarantine) + (SELECT count(*) FROM apsis_stage.progress)")
        val dry = load(options(dry = true))
        assertEquals(16, dry.stagedSales); assertEquals(7, dry.loadedSales)
        assertEquals(expectedQuarantine, dry.quarantinedByReason.toMap())
        assertEquals(before, long("SELECT (SELECT count(*) FROM apsis_map.id_map) + (SELECT count(*) FROM apsis_hist.sales_line) + (SELECT count(*) FROM apsis_hist.quarantine) + (SELECT count(*) FROM apsis_stage.progress)"))
        assertEquals("0", str("SELECT count(*)::text FROM apsis_map.id_map"))
        assertTrue(dry.render().contains("DRY RUN"))
    }

    @Test
    fun aDryRunOnAnEmptyDatabaseParsesTheFilesAndStagesNothing() = withEnv {
        seedMasters(); writeDump()
        val dry = load(options(dry = true))
        assertEquals(16, dry.tables.first { it.name == "trans_sales_by_outlet" }.parsedRows)
        assertTrue(dry.notes.any { it.contains("nothing is staged") })
        assertEquals("false", str("SELECT (to_regclass('apsis_stage.progress') IS NOT NULL)::text"))
    }

    @Test
    fun theReportCarriesCountsOnlyAndNoDueOrPoint() = withEnv {
        seedMasters(); writeDump(); val text = load().render()
        assertTrue(text.contains("nothing is read or loaded"))
        for (leak in listOf("79.35", "79350", "OUT-1", "GH'OST", SyntheticDump.MARKER, "SKU-A", "5001")) assertTrue(!text.contains(leak), "the report must not print '$leak'")
        assertNotEquals(0, text.length)
    }

    @Test
    fun theDailyAggregateIsRebuiltFromTheLinesPerMonth() = withEnv {
        seedMasters(); writeDump(); load()
        assertEquals("1|10|79350", str("SELECT lines || '|' || qty_base || '|' || gross_mtk FROM apsis_hist.sales_day WHERE business_date = '2026-03-31'"))
        assertEquals("7", str("SELECT sum(lines)::text FROM apsis_hist.sales_day"))
        assertEquals(long("SELECT sum(gross_mtk) FROM apsis_hist.sales_line"), long("SELECT sum(gross_mtk) FROM apsis_hist.sales_day"))
    }

    @Test
    fun theLoaderRefusesToRunTwiceAtOnce() = withEnv {
        seedMasters(); writeDump()
        fresh.dataSource.connection.use { c ->
            c.createStatement().use { it.execute("SELECT pg_advisory_lock(${ApsisLoader.LOCK_KEY})") }
            val e = assertFailsWith<ApsisException> { load() }
            assertTrue(e.message!!.contains("another Apsis load"))
        }
    }
}
