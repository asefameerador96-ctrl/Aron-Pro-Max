package com.aktcl.aron.db

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * V0393 and V0394 (lane web-admin, D-WEBADMIN-01..08): the role preset and admin profile tables with their CHECKs, the twelve seeded
 * presets under the owner's names, the one-writer invariant of the seeds, the `kpi` module carried over from `targets` with the same
 * access and a scope_version bump (so a token minted before the migration refreshes once), and the re-run safety of that carry-over.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RolePresetV0393Test {
    private lateinit var db: TestDatabase
    private val migration = File(System.getProperty("aron.migrations"), "V0393__role_presets_kpi_module.sql").readText()

    @BeforeAll
    fun setUp() {
        db = TestPostgres.createDatabase().migrated()
        db.connect().use { SeedLoader.load(it) }
    }

    @AfterAll
    fun tearDown() = db.close()

    private fun Connection.refused(sql: String): String {
        exec("SAVEPOINT r")
        val e = assertFailsWith<SQLException>(sql) { exec(sql) }
        exec("ROLLBACK TO SAVEPOINT r")
        return e.sqlState
    }

    private fun <T> tx(block: (Connection) -> T): T = db.connect().use { c ->
        c.autoCommit = false
        try { block(c) } finally { c.rollback(); c.autoCommit = true }
    }

    private fun Connection.admin(name: String): String = scalar("INSERT INTO app.app_user (username, full_name, role, locale) VALUES ('$name', 'RP $name', 'ADMIN', 'en') RETURNING id")!!

    @Test
    fun theTwelveSeededPresetsCarryTheOwnersNames() = tx { c ->
        assertEquals("12", c.scalar("SELECT count(*) FROM app.role_preset WHERE is_system AND status = 'active' AND version = 1"))
        val names = c.column("SELECT code || '=' || name_en FROM app.role_preset ORDER BY code")
        for (expected in listOf(
            "target_portal_owner=Target Portal Owner", "kpi_portal_owner=KPI Portal Owner", "promotion_portal_owner=Promotion Portal Owner",
            "loyalty_portal_owner=Loyalty Portal Owner", "master_data_owner=Master Data Owner", "user_manager=User Manager", "report_viewer=Report Viewer",
        )) assertTrue(expected in names, "$expected in $names")
        // Lead merge rule 1: never "configurator" in a label, key or description.
        assertEquals("0", c.scalar("SELECT count(*) FROM app.role_preset WHERE code ILIKE '%configurator%' OR name_en ILIKE '%configurator%' OR coalesce(description, '') ILIKE '%configurator%'"))
        assertEquals("0", c.scalar("SELECT count(*) FROM app.role_preset WHERE name_bn IS NULL OR description IS NULL"))
        // Every module a seed names is a module the grant table accepts, at r or w.
        val check = c.scalar("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'user_module_grant_module_check'")!!
        val pairs = c.column("SELECT m.key || ':' || (m.value #>> '{}') FROM app.role_preset p, jsonb_each(p.modules) m")
        assertTrue(pairs.isNotEmpty())
        for (p in pairs) {
            val (module, level) = p!!.split(':')
            assertTrue(check.contains("'$module'"), "module $module of a seeded preset is in the CHECK")
            assertTrue(level == "r" || level == "w", p)
        }
        // The User Manager creates field and supervisor logins up to wing scope and no head-office or admin login (owner question Q1 default).
        assertEquals("AMO,DMO,SR,TSO,WM|wing|", c.scalar(
            "SELECT (SELECT string_agg(r, ',' ORDER BY r) FROM unnest(creatable_roles) r) || '|' || scope_ceiling || '|' || coalesce(daily_create_limit::text, '') FROM app.role_preset WHERE code = 'user_manager'"))
        assertEquals("0", c.scalar("SELECT count(*) FROM app.role_preset WHERE code <> 'user_manager' AND cardinality(creatable_roles) > 0"))
        assertEquals("0", c.scalar("SELECT count(*) FROM app.role_preset WHERE cardinality(assignable_preset_codes) > 0"))
        // No profile is seeded: every existing ADMIN keeps the limits it had (spec rule P3).
        assertEquals("0", c.scalar("SELECT count(*) FROM app.user_admin_profile"))
    }

    /** Each write module is `w` in exactly one seeded preset; `approvals` in two: the Target Portal Owner gives the final target approval (lead merge rule 2). */
    @Test
    fun eachWriteModuleHasOneSeededWriter() = tx { c ->
        fun writers(module: String) = c.column("SELECT code FROM app.role_preset WHERE modules ->> '$module' = 'w' ORDER BY code")
        for (m in listOf("discounts", "targets", "kpi", "loyalty", "prices", "users", "credentials", "masterdata", "routes", "outlets", "products", "data_entry", "mdm", "config"))
            assertEquals(1, writers(m).size, "writers of $m: ${writers(m)}")
        assertEquals(listOf<String?>("approver", "target_portal_owner"), writers("approvals"))
        assertEquals(listOf<String?>("kpi_portal_owner"), writers("kpi"))
        assertEquals("r", c.scalar("SELECT modules ->> 'targets' FROM app.role_preset WHERE code = 'kpi_portal_owner'"), "the KPI Portal Owner reads targets and does not write them")
        assertEquals("0", c.scalar("SELECT count(*) FROM app.role_preset WHERE code = 'report_viewer' AND EXISTS (SELECT 1 FROM jsonb_each_text(modules) m WHERE m.value = 'w')"))
    }

    @Test
    fun theChecksOfBothTables() = tx { c ->
        fun preset(code: String, extra: String = "", vals: String = "") = "INSERT INTO app.role_preset (code, name_en$extra) VALUES ('$code', 'T'$vals)"
        c.exec(preset("t_ok_one"))
        assertEquals("23505", c.refused(preset("t_ok_one")))
        for (bad in listOf("Ab", "ab", "1abc", "has-dash", "UPPER_CASE")) assertEquals("23514", c.refused(preset(bad)), bad)
        assertEquals("23514", c.refused(preset("t_bad_role", ", creatable_roles", ", '{SUPERADMIN}'")))
        assertEquals("23514", c.refused(preset("t_bad_role2", ", creatable_roles", ", '{SUPPORT}'")))
        assertEquals("23514", c.refused(preset("t_bad_assign", ", assignable_preset_codes", ", '{user_manager}'")), "assignable presets need ADMIN among the creatable roles")
        c.exec(preset("t_delegate", ", creatable_roles, assignable_preset_codes", ", '{ADMIN,TSO}', '{user_manager}'"))
        assertEquals("23514", c.refused(preset("t_bad_ceiling", ", scope_ceiling", ", 'national'")))
        assertEquals("23514", c.refused(preset("t_bad_ceiling2", ", scope_ceiling", ", 'route'")))
        for (level in listOf("wing", "division", "territory", "house", "zone")) c.exec(preset("t_ceiling_$level", ", scope_ceiling", ", '$level'"))
        assertEquals("23514", c.refused(preset("t_bad_limit", ", daily_create_limit", ", 0")))
        assertEquals("23514", c.refused(preset("t_bad_modules", ", modules", ", '[]'::jsonb")))
        assertEquals("23514", c.refused(preset("t_bad_status", ", status", ", 'deleted'")))
        // Cross-check W-1: every ceiling level is a node type app.user_scope accepts (`house` since V0091), so a ceiling never names a level nobody can be given.
        val scopeCheck = c.scalar("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'user_scope_node_type_check' AND conrelid = 'app.user_scope'::regclass")!!
        for (level in listOf("wing", "division", "territory", "house", "zone")) assertTrue(scopeCheck.contains("'$level'"), "user_scope accepts $level: $scopeCheck")
        // The touch trigger moves the version forward on every change.
        c.exec("UPDATE app.role_preset SET name_en = 'T2' WHERE code = 't_ok_one'")
        assertEquals("2", c.scalar("SELECT version FROM app.role_preset WHERE code = 't_ok_one'"))

        val u = c.admin("rpprofile1")
        val presetId = c.scalar("SELECT id FROM app.role_preset WHERE code = 'user_manager'")
        c.exec("INSERT INTO app.user_admin_profile (user_id, preset_id, creatable_roles, scope_ceiling, daily_create_limit) VALUES ($u, $presetId, '{SR,AMO}', 'house', 5)")
        assertEquals("23505", c.refused("INSERT INTO app.user_admin_profile (user_id) VALUES ($u)"))
        assertEquals("23514", c.refused("UPDATE app.user_admin_profile SET creatable_roles = '{TOP}' WHERE user_id = $u"))
        assertEquals("23514", c.refused("UPDATE app.user_admin_profile SET assignable_preset_codes = '{report_viewer}' WHERE user_id = $u"))
        assertEquals("23514", c.refused("UPDATE app.user_admin_profile SET scope_ceiling = 'national' WHERE user_id = $u"))
        assertEquals("23514", c.refused("UPDATE app.user_admin_profile SET daily_create_limit = 100001 WHERE user_id = $u"))
        assertEquals("23503", c.refused("INSERT INTO app.user_admin_profile (user_id, preset_id) VALUES (${c.admin("rpprofile2")}, 99999999)"))
        // The API role reads, writes and deletes a profile (it is dropped when the user leaves the ADMIN role).
        c.exec("SET LOCAL ROLE api_rw")
        c.exec("UPDATE app.user_admin_profile SET customised = true WHERE user_id = $u")
        c.exec("DELETE FROM app.user_admin_profile WHERE user_id = $u")
        c.exec("UPDATE app.role_preset SET description = 'changed by the API role' WHERE code = 't_ok_one'")
        c.exec("RESET ROLE")
    }

    @Test
    fun theKpiModuleIsCarriedFromTargetsWithTheSameAccessAndTheTokenIsMadeStaleOnce() = tx { c ->
        assertEquals("true", c.scalar("SELECT convalidated::text FROM pg_constraint WHERE conname = 'user_module_grant_module_check'"))
        assertTrue(c.scalar("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'user_module_grant_module_check'")!!.contains("'kpi'"))
        assertTrue(c.scalar("SELECT col_description('app.user_module_grant'::regclass, (SELECT attnum FROM pg_attribute WHERE attrelid = 'app.user_module_grant'::regclass AND attname = 'module'))")!!.contains("kpi"))
        // The two statements of V0393 itself, read from the migration file.
        val bump = "UPDATE app.app_user u SET scope_version" + migration.substringAfter("UPDATE app.app_user u SET scope_version").substringBefore(";")
        val carry = "INSERT INTO app.user_module_grant (user_id, module, access)\nSELECT g.user_id, 'kpi'" + migration.substringAfter("SELECT g.user_id, 'kpi'").substringBefore(";")
        assertTrue(bump.contains("'targets'") && carry.contains("ON CONFLICT"), "the statements were found in the migration")
        val reader = c.admin("rpkpi1"); val writer = c.admin("rpkpi2"); val narrowed = c.admin("rpkpi3"); val none = c.admin("rpkpi4")
        c.exec("INSERT INTO app.user_module_grant (user_id, module, access) VALUES ($reader, 'targets', 'r'), ($writer, 'targets', 'w'), ($narrowed, 'targets', 'w'), ($narrowed, 'kpi', 'r'), ($none, 'prices', 'w')")
        fun sv(id: String) = c.scalar("SELECT scope_version FROM app.app_user WHERE id = $id")!!.toLong()
        fun kpi(id: String) = c.column("SELECT access FROM app.user_module_grant WHERE user_id = $id AND module = 'kpi'").singleOrNull()
        val before = listOf(reader, writer, narrowed, none).associateWith { sv(it) }
        c.exec(bump); c.exec(carry)
        assertEquals("r", kpi(reader), "r stays r"); assertEquals("w", kpi(writer), "w stays w")
        assertEquals("r", kpi(narrowed), "a kpi grant that exists is left as it is")
        assertEquals(null, kpi(none), "no targets grant, no kpi grant")
        assertEquals(before.getValue(reader) + 1, sv(reader)); assertEquals(before.getValue(writer) + 1, sv(writer))
        assertEquals(before.getValue(narrowed), sv(narrowed)); assertEquals(before.getValue(none), sv(none))
        // Re-run safe: nothing is bumped or inserted twice.
        c.exec(bump); c.exec(carry)
        assertEquals(before.getValue(reader) + 1, sv(reader)); assertEquals(before.getValue(writer) + 1, sv(writer))
        assertEquals("1", c.scalar("SELECT count(*) FROM app.user_module_grant WHERE user_id = $writer AND module = 'kpi'"))
        // The seeded admin (seed 01 and 07) holds kpi like every other module, and a made-up module is still refused.
        assertEquals("w", c.scalar("SELECT access FROM app.user_module_grant g JOIN app.app_user u ON u.id = g.user_id WHERE u.username = 'admin1001' AND g.module = 'kpi'"))
        assertEquals("23514", c.refused("INSERT INTO app.user_module_grant (user_id, module, access) VALUES ($none, 'kpis', 'r')"))
        assertFalse(migration.contains("configurator", ignoreCase = true))
    }
}
