package com.aktcl.aron.backend.masterdata.apsis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ApsisTargetAndProfileTest {
    private val prodEnv = mapOf("ARON_ENV" to "prod", "ARON_DB_URL" to "jdbc:postgresql://db.final.example:5432/aron?sslmode=require")
    private val devEnv = mapOf("ARON_ENV" to "dev", "ARON_DB_URL" to "jdbc:postgresql://db.test.example/aron")

    private fun refused(env: String?, host: String?, allowProd: Boolean = false, synthetic: Boolean = false, process: Map<String, String> = prodEnv): String =
        assertFailsWith<ApsisException> { ApsisTarget.resolve(env, host, allowProd, synthetic, process) }.message!!

    @Test
    fun theTargetMustBeNamedAndMustMatchTheProcessEnvironment() {
        assertTrue(refused(null, "db.final.example", true).contains("--env"))
        assertTrue(refused("prod", null, true).contains("--db-host"))
        assertTrue(refused("prod", "db.final.example", true, process = emptyMap()).contains("ARON_ENV"))
        assertTrue(refused("prod", "db.final.example", true, process = mapOf("ARON_ENV" to "prod")).contains("ARON_DB_URL"))
        assertTrue(refused("dev", "db.final.example", true, process = prodEnv).contains("does not match"))
        assertTrue(refused("prod", "other.host.example", true).contains("does not match the host"))
        assertTrue(refused("staging", "db.final.example", true).contains("dev or prod"))
    }

    @Test
    fun prodNeedsAllowProdAndTheTestAccountIsRefusedForTheRealDump() {
        assertTrue(refused("prod", "db.final.example", false).contains("--allow-prod"))
        val t = ApsisTarget.resolve("prod", "DB.final.example", true, false, prodEnv)
        assertEquals("prod", t.env); assertEquals("db.final.example", t.dbHost); assertTrue(!t.synthetic)
        assertTrue(refused("dev", "db.test.example", process = devEnv).contains("final account only"))
        assertTrue(ApsisTarget.resolve("dev", "db.test.example", false, true, devEnv).synthetic)
        assertTrue(refused("prod", "db.final.example", true, synthetic = true).contains("dev only"))
    }

    @Test
    fun itNeverRunsInsideCi() {
        assertTrue(refused("prod", "db.final.example", true, process = prodEnv + ("GITHUB_ACTIONS" to "true")).contains("CI"))
    }

    @Test
    fun theProfileNeverStagesAPasswordOrAPersonalColumn() {
        val forbidden = setOf("password", "web_password", "username", "fullname", "email", "contact_no", "contact_number", "nid", "tin", "trade_license", "trade_license_no",
            "owner_name", "address", "name", "display_name", "latitude", "longitude", "lat", "lon")
        for (t in ApsisProfile.loaded) {
            assertTrue(t.staged.none { it.name in forbidden }, "${t.name} stages a personal column: ${t.staged.map { it.name }.filter { it in forbidden }}")
            assertTrue(t.staged.any { it.name == "id" }, "${t.name} needs its id for the primary key and the checkpoints")
            assertEquals(t.cols.size, t.keep.size)
        }
        val ff = ApsisProfile.masterFieldForces
        assertEquals(listOf("id", "code", "dep_id", "user_type", "status", "deleted_at"), ff.staged.map { it.name })
        assertTrue(ff.cols.any { it.name == "password" && it.stagedAs == null } && ff.cols.any { it.name == "web_password" && it.stagedAs == null })
    }

    @Test
    fun everyOneOfTheTwentySixTablesIsEitherLoadedOrSkippedWithAReason() {
        assertEquals(26, ApsisProfile.allTables.size)
        assertEquals(26, ApsisProfile.allTables.toSet().size)
        assertTrue(ApsisProfile.skipped.values.all { it.isNotBlank() })
        assertTrue("trans_sales_by_outlet" in ApsisProfile.loaded.map { it.name } && "live_geo_data_by_outlets" in ApsisProfile.skipped)
    }

    @Test
    fun theProfileColumnCountsMatchTheStructureReport() {
        val expected = mapOf("master_dep" to 20, "master_routes" to 14, "master_sections" to 17, "master_field_forces" to 24, "master_outlets" to 20, "master_sku" to 21,
            "trans_sales_by_outlet" to 16, "trans_section_summary" to 19)
        ApsisProfile.loaded.forEach { assertEquals(expected.getValue(it.name), it.cols.size, it.name) }
    }
}
