package com.aktcl.aron.backend.masterdata.roster

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.Role
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The roster load (D-REAL-ACCOUNTS-04) on a fresh database with INVENTED people only: supervisor and portal accounts with their server-side scope.
 * Geography of the tests: wing RW1 > division RD1 > territories RT1 (zones RZ1, RZ2) and RT2 (zone RZ3); wing RW2 > division RD2 > territory RT3 (zone RZ4).
 */
class RosterLoaderTest {
    private val t0: Instant = Instant.parse("2027-03-01T04:00:00Z")
    private val day0: LocalDate = LocalDate.parse("2027-03-01")

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        val db get() = fresh.db
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        fun id(table: String, code: String): Long = scalar("SELECT id FROM app.$table WHERE code = '$code'").toLong()
        fun user(username: String): Long = scalar("SELECT id FROM app.app_user WHERE username = '$username'").toLong()
        var n = 0
        fun file(text: String): Path = Files.writeString(dir.resolve("roster-${n++}.csv"), text)
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun env(): Env {
        val e = Env(FreshDb.create(), Files.createTempDirectory("aron-roster-"))
        e.sql(
            """
            INSERT INTO app.wing (code, name) VALUES ('RW1', 'Wing R1'), ('RW2', 'Wing R2');
            INSERT INTO app.division (code, name, wing_id) SELECT d.c, d.c, w.id FROM (VALUES ('RD1', 'RW1'), ('RD2', 'RW2')) d(c, wc) JOIN app.wing w ON w.code = d.wc;
            INSERT INTO app.territory (code, name, division_id) SELECT t.c, t.c, d.id FROM (VALUES ('RT1', 'RD1'), ('RT2', 'RD1'), ('RT3', 'RD2')) t(c, dc) JOIN app.division d ON d.code = t.dc;
            INSERT INTO app.zone (code, name, territory_id) SELECT z.c, z.c, t.id FROM (VALUES ('RZ1', 'RT1'), ('RZ2', 'RT1'), ('RZ3', 'RT2'), ('RZ4', 'RT3')) z(c, tc) JOIN app.territory t ON t.code = z.tc;
            INSERT INTO app.product_node (level, code, name) VALUES ('category', 'RCAT', 'Roster test category');
            INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'segment', id, 'RSEG', 'Roster test segment' FROM app.product_node WHERE level = 'category' AND code = 'RCAT';
            INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'brand', p.id, b.c, 'Roster test brand ' || b.c FROM app.product_node p, (VALUES ('RB1'), ('RB2')) b(c) WHERE p.level = 'segment' AND p.code = 'RSEG';
            """.trimIndent(),
        )
        return e
    }

    private val header = RosterCsv.COLUMNS.joinToString(",")

    private fun row(
        role: String, username: String, name: String = "Invented $username", kind: String = "", codes: String = "", brands: String = "", status: String = "active",
        phone: String = "", email: String = "", locale: String = "", emp: String = "",
    ) = listOf(role, username, emp, name, kind, codes, brands, status, phone, email, locale).joinToString(",")

    private fun csv(vararg rows: String) = (listOf(header) + rows).joinToString("\n") + "\n"

    /** One account of every roster role. */
    private fun full() = csv(
        row("AMO", "amoinv01", kind = "zone", codes = "RZ1", phone = "01711000001", emp = "E-1"),
        row("TSO", "tsoRT1", kind = "territory", codes = "RT1"),
        row("DMO", "dmoRD1", kind = "division", codes = "RD1", email = "dmo@invented.example"),
        row("WM", "wmRW1", kind = "wing", codes = "RW1"),
        row("NATIONAL", "national01"),
        row("BRAND", "brand01", kind = "national", brands = "RB1;RB2"),
        row("ADMIN", "admin01"),
        row("ANALYST", "analyst01"),
        row("SUPPORT", "support01"),
    )

    private fun loader(e: Env, at: Instant = t0) = RosterLoader(e.db, AronClock { at })
    private fun apply(e: Env, text: String, at: Instant = t0, validFrom: LocalDate? = null): RosterLoader.Result {
        val f = e.file(text)
        val dry = loader(e, at).run(RosterLoader.Args(f, validFrom = validFrom))
        assertEquals(0, dry.rowErrors, dry.render())
        return loader(e, at).run(RosterLoader.Args(f, apply = true, confirm = dry.fileSha256, validFrom = validFrom))
    }

    private fun reach(e: Env, username: String, role: Role, date: LocalDate): Reach {
        val sv = e.scalar("SELECT scope_version FROM app.app_user WHERE username = '$username'").toLong()
        return SqlReachResolver(e.db, GeoRepository(e.db)).reach(e.user(username), role, sv, date)
    }

    private fun fingerprint(e: Env) = e.scalar(
        "SELECT md5(string_agg(concat_ws('|', id, username, full_name, role, status, coalesce(password_hash, '-'), must_change_password, mfa_enabled, scope_version, version, " +
            "coalesce(home_zone_id, 0), coalesce(phone, '-'), coalesce(email, '-'), coalesce(employee_code, '-')), ';' ORDER BY id)) FROM app.app_user",
    ) + "/" + e.scalar("SELECT coalesce(md5(string_agg(concat_ws('|', id, user_id, node_type, node_id, valid_from, coalesce(valid_to::text, '-')), ';' ORDER BY id)), 'none') FROM app.user_scope") +
        "/" + e.scalar("SELECT coalesce(md5(string_agg(concat_ws('|', user_id, brand_id), ';' ORDER BY user_id, brand_id)), 'none') FROM app.user_brand_scope")

    // ---- dry run, confirm, apply ----------------------------------------------------------------------------------------------------------------

    @Test
    fun aDryRunChangesNothingAndApplyNeedsTheHashOfTheFile() = env().use { e ->
        val f = e.file(full())
        val before = fingerprint(e)
        val dry = loader(e).run(RosterLoader.Args(f))
        assertTrue(dry.dryRun)
        assertFalse(dry.applied)
        assertEquals(9, dry.rows)
        assertEquals(0, dry.rowErrors)
        assertEquals(1, dry.byRole.getValue("AMO").created)
        assertTrue(dry.render().contains("confirm token: ${dry.fileSha256}"))
        assertEquals(before, fingerprint(e), "a dry run changes no row")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity IN ('roster', 'user_scope', 'user_access')"))

        assertFailsWith<AccountsException> { loader(e).run(RosterLoader.Args(f, apply = true)) }
        assertFailsWith<AccountsException> { loader(e).run(RosterLoader.Args(f, apply = true, confirm = "0".repeat(64))) }
        assertFailsWith<AccountsException> { loader(e).run(RosterLoader.Args(f, validFrom = day0.minusDays(1))) }
        assertEquals(before, fingerprint(e))

        val r = loader(e).run(RosterLoader.Args(f, apply = true, confirm = dry.fileSha256))
        assertTrue(r.applied)
        assertEquals(9, r.byRole.values.sumOf { it.created })
        val ours = "'amoinv01','tsort1','dmord1','wmrw1','national01','brand01','admin01','analyst01','support01'"
        assertEquals("9", e.scalar("SELECT count(*) FROM app.app_user WHERE username IN ($ours)"))
        // No account can log in until the first-password batch gives it a password.
        assertEquals("9", e.scalar("SELECT count(*) FROM app.app_user WHERE password_hash IS NULL AND must_change_password AND NOT mfa_enabled AND username IN ($ours)"))
        assertEquals(e.id("zone", "RZ1").toString(), e.scalar("SELECT home_zone_id FROM app.app_user WHERE username = 'amoinv01'"))
        assertEquals("bn", e.scalar("SELECT locale FROM app.app_user WHERE username = 'amoinv01'"))
        assertEquals("en", e.scalar("SELECT locale FROM app.app_user WHERE username = 'dmord1'"))
        // Scope rows: one per placed supervisor, none for the national levels.
        assertEquals("4", e.scalar("SELECT count(*) FROM app.user_scope s JOIN app.app_user u ON u.id = s.user_id WHERE u.username IN ($ours)"))
        assertEquals("zone", e.scalar("SELECT node_type FROM app.user_scope WHERE user_id = ${e.user("amoinv01")} AND node_id = ${e.id("zone", "RZ1")} AND valid_from = DATE '$day0' AND valid_to IS NULL"))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.user_scope s JOIN app.app_user u ON u.id = s.user_id WHERE u.role IN ('NATIONAL','BRAND','ADMIN','ANALYST','SUPPORT')"))
        assertEquals("2", e.scalar("SELECT count(*) FROM app.user_brand_scope WHERE user_id = ${e.user("brand01")}"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'roster' AND action = 'roster.load' AND via = 'job' AND entity_id = '${r.fileSha256}'"))
        assertEquals("4", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_scope' AND action = 'put'"))
        assertEquals("1", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_access' AND action = 'set_brands'"))
    }

    @Test
    fun aSecondRunOfTheSameFileChangesNothing() = env().use { e ->
        apply(e, full())
        val before = fingerprint(e)
        val audits = e.scalar("SELECT count(*) FROM app.audit_log WHERE entity IN ('user_scope', 'user_access')")
        val again = apply(e, full())
        assertEquals(0, again.byRole.values.sumOf { it.created + it.updated + it.scopeChanged })
        assertEquals(9, again.byRole.values.sumOf { it.unchanged })
        assertEquals(before, fingerprint(e), "no row, no version and no scope version moved")
        assertEquals(audits, e.scalar("SELECT count(*) FROM app.audit_log WHERE entity IN ('user_scope', 'user_access')"))
    }

    // ---- the reach every level ends up with -----------------------------------------------------------------------------------------------------

    @Test
    fun theReachOfEveryLevelComesFromTheLoadedScope() = env().use { e ->
        apply(e, full())
        val z = listOf("RZ1", "RZ2", "RZ3", "RZ4").associateWith { e.id("zone", it) }
        val amo = reach(e, "amoinv01", Role.AMO, day0)
        assertFalse(amo.national)
        assertEquals(setOf(z.getValue("RZ1")), amo.zoneIds)
        val tso = reach(e, "tsort1", Role.TSO, day0)
        assertEquals(setOf(z.getValue("RZ1"), z.getValue("RZ2")), tso.zoneIds)
        val dmo = reach(e, "dmord1", Role.DMO, day0)
        assertFalse(dmo.national)
        assertEquals(setOf(z.getValue("RZ1"), z.getValue("RZ2"), z.getValue("RZ3")), dmo.zoneIds)
        val wm = reach(e, "wmrw1", Role.WM, day0)
        assertFalse(wm.national)
        assertEquals(setOf(z.getValue("RZ1"), z.getValue("RZ2"), z.getValue("RZ3")), wm.zoneIds, "wing RW1 only: RZ4 is in RW2")
        for ((u, role) in listOf("national01" to Role.NATIONAL, "brand01" to Role.BRAND, "admin01" to Role.ADMIN, "analyst01" to Role.ANALYST, "support01" to Role.SUPPORT)) {
            assertTrue(reach(e, u, role, day0).national, "$role is national by role, with no scope row")
        }
        // Nobody reaches anything before the date the scope starts.
        assertTrue(reach(e, "tsort1", Role.TSO, day0.minusDays(1)).zoneIds.isEmpty())
    }

    @Test
    fun aScopeChangeIsEffectiveDatedAndEndsTheOldTokens() = env().use { e ->
        apply(e, csv(row("TSO", "tsomove", kind = "territory", codes = "RT1"), row("BRAND", "brandmove", brands = "RB1")))
        val sv = e.scalar("SELECT scope_version FROM app.app_user WHERE username = 'tsomove'").toLong()
        val bsv = e.scalar("SELECT scope_version FROM app.app_user WHERE username = 'brandmove'").toLong()
        val later = t0.plusSeconds(10L * 86_400)
        val day10 = day0.plusDays(10)
        val r = apply(e, csv(row("TSO", "tsomove", kind = "territory", codes = "RT2"), row("BRAND", "brandmove", brands = "RB2")), at = later)
        assertEquals(1, r.byRole.getValue("TSO").scopeChanged)
        assertEquals(1, r.byRole.getValue("TSO").updated)
        assertEquals(1, r.byRole.getValue("BRAND").scopeChanged)
        val u = e.user("tsomove")
        assertEquals("$day10", e.scalar("SELECT valid_to FROM app.user_scope WHERE user_id = $u AND node_id = ${e.id("territory", "RT1")}"), "the old node is closed, not deleted")
        assertEquals("$day10", e.scalar("SELECT valid_from FROM app.user_scope WHERE user_id = $u AND node_id = ${e.id("territory", "RT2")} AND valid_to IS NULL"))
        assertTrue(e.scalar("SELECT scope_version FROM app.app_user WHERE id = $u").toLong() > sv, "the scope version is bumped: tokens that carry the old scope die")
        assertTrue(e.scalar("SELECT scope_version FROM app.app_user WHERE username = 'brandmove'").toLong() > bsv)
        assertEquals("2", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'user_scope' AND entity_id = '$u'"))
        assertEquals(e.id("product_node", "RB2").toString(), e.scalar("SELECT string_agg(brand_id::text, ',') FROM app.user_brand_scope WHERE user_id = ${e.user("brandmove")}"))
        // History is kept: the day before the change the old territory, from the change on the new one.
        assertEquals(setOf(e.id("zone", "RZ1"), e.id("zone", "RZ2")), reach(e, "tsomove", Role.TSO, day10.minusDays(1)).zoneIds)
        assertEquals(setOf(e.id("zone", "RZ3")), reach(e, "tsomove", Role.TSO, day10).zoneIds)

        // A later start can be named; a row planned for the future is replaced by the next load.
        val future = day10.plusDays(5)
        apply(e, csv(row("TSO", "tsomove", kind = "territory", codes = "RT3")), at = later, validFrom = future)
        assertEquals(setOf(e.id("zone", "RZ3")), reach(e, "tsomove", Role.TSO, future.minusDays(1)).zoneIds)
        assertEquals(setOf(e.id("zone", "RZ4")), reach(e, "tsomove", Role.TSO, future).zoneIds)
        apply(e, csv(row("TSO", "tsomove", kind = "territory", codes = "RT2")), at = later)
        assertEquals(setOf(e.id("zone", "RZ3")), reach(e, "tsomove", Role.TSO, future.plusDays(30)).zoneIds, "the planned move to RT3 is gone")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.user_scope WHERE user_id = $u AND node_id = ${e.id("territory", "RT3")}"))
    }

    // ---- what an existing account keeps ---------------------------------------------------------------------------------------------------------

    @Test
    fun anExistingAccountKeepsItsPasswordMfaRoleAndStatus() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.app_user (username, full_name, role, status, password_hash, must_change_password, mfa_enabled, password_changed_at, phone, email)
              VALUES ('dmokeep', 'Old Name', 'DMO', 'active', 'not-a-real-hash', false, true, now(), '01711000009', 'old@invented.example'),
                     ('wmoff', 'Disabled Manager', 'WM', 'disabled', NULL, true, false, NULL, NULL, NULL);
            """.trimIndent(),
        )
        val secrets = { e.scalar("SELECT md5(string_agg(concat_ws('|', username, role, status, coalesce(password_hash, '-'), must_change_password, mfa_enabled, coalesce(password_changed_at::text, '-')), ';' ORDER BY id)) FROM app.app_user") }
        val before = secrets()
        val r = apply(e, csv(row("DMO", "dmokeep", name = "New Name", kind = "division", codes = "RD1"), row("WM", "wmoff", name = "Disabled Manager", kind = "wing", codes = "RW2")))
        assertEquals(1, r.byRole.getValue("DMO").updated)
        assertEquals(before, secrets(), "password, MFA, role and status are never touched")
        assertEquals("New Name", e.scalar("SELECT full_name FROM app.app_user WHERE username = 'dmokeep'"))
        assertEquals("01711000009", e.scalar("SELECT phone FROM app.app_user WHERE username = 'dmokeep'"), "an empty cell keeps the stored value")
        assertEquals("old@invented.example", e.scalar("SELECT email FROM app.app_user WHERE username = 'dmokeep'"))
        assertEquals("disabled", e.scalar("SELECT status FROM app.app_user WHERE username = 'wmoff'"), "the file says active; the status of an existing account is left alone")
        assertEquals(1, r.notes["status_differs_left_alone"])
    }

    @Test
    fun anAccountOfAnotherRoleIsNeverOverwritten() = env().use { e ->
        e.sql("INSERT INTO app.app_user (username, full_name, role, status) VALUES ('tsoreal1', 'A TSO', 'TSO', 'active'), ('srx001', 'An SR', 'SR', 'active')")
        val before = fingerprint(e)
        val f = e.file(csv(row("DMO", "tsoreal1", kind = "division", codes = "RD1"), row("AMO", "srx001", kind = "zone", codes = "RZ1"), row("WM", "wmfine", kind = "wing", codes = "RW1")))
        val dry = loader(e).run(RosterLoader.Args(f))
        assertEquals(mapOf("role_conflict" to 1, "username_is_sr" to 1), dry.errors.toMap())
        val r = loader(e).run(RosterLoader.Args(f, apply = true, confirm = dry.fileSha256))
        assertFalse(r.applied)
        assertEquals(before, fingerprint(e), "all or nothing: the good row is not applied either")
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE entity = 'roster'"))
        assertTrue(r.render().contains("NOT APPLIED"))
    }

    // ---- every row error ------------------------------------------------------------------------------------------------------------------------

    @Test
    fun everyRowErrorHasItsCodeAndOneErrorStopsTheWholeFile() = env().use { e ->
        e.sql(
            """
            INSERT INTO app.app_user (username, full_name, role, status, employee_code) VALUES
              ('tsoreal1', 'A TSO', 'TSO', 'active', 'E-TAKEN'), ('srx001', 'An SR', 'SR', 'active', NULL), ('dmoactive', 'A DMO', 'DMO', 'active', NULL);
            """.trimIndent(),
        )
        val before = fingerprint(e)
        val cases = listOf(
            "cells" to "DMO,dmoshort,x",
            "bad_role" to row("SR", "srnew01", kind = "zone", codes = "RZ1"),
            "bad_role" to row("SUPERADMIN", "root01"),
            "bad_username" to row("DMO", "1dmo", kind = "division", codes = "RD1"),
            "bad_username" to row("AMO", "amo.dot1", kind = "zone", codes = "RZ1"),
            "bad_username" to row("ADMIN", "aron.system"),
            "username_needs_app_release" to row("AMO", "am1", kind = "zone", codes = "RZ1"),
            "duplicate_username_in_file" to row("DMO", "dmotwice", kind = "division", codes = "RD1"),
            "duplicate_username_in_file" to row("DMO", "DmoTwice", kind = "division", codes = "RD2"),
            "username_is_sr" to row("AMO", "srx001", kind = "zone", codes = "RZ1"),
            "role_conflict" to row("DMO", "tsoreal1", kind = "division", codes = "RD1"),
            "bad_name" to row("DMO", "dmonameless", name = "", kind = "division", codes = "RD1"),
            "bad_phone" to row("DMO", "dmophone", kind = "division", codes = "RD1", phone = "12345"),
            "bad_status" to row("DMO", "dmostatus", kind = "division", codes = "RD1", status = "retired"),
            "disable_in_portal" to row("DMO", "dmoactive", kind = "division", codes = "RD1", status = "disabled"),
            "employee_code_taken" to row("DMO", "dmocode", kind = "division", codes = "RD1", emp = "E-TAKEN"),
            "scope_kind_mismatch" to row("DMO", "dmokind", kind = "territory", codes = "RT1"),
            "scope_kind_mismatch" to row("TSO", "tsonokind", codes = "RT1"),
            "scope_count" to row("AMO", "amotwo01", kind = "zone", codes = "RZ1;RZ2"),
            "scope_count" to row("TSO", "tsonone", kind = "territory"),
            "scope_count" to row("NATIONAL", "nationalx", kind = "national", codes = "RW1"),
            "scope_code_unknown" to row("TSO", "tsounknown", kind = "territory", codes = "RT9"),
            "scope_code_unknown" to row("DMO", "dmowrongkind", kind = "division", codes = "RT1"),
            "brands_not_applicable" to row("DMO", "dmobrand", kind = "division", codes = "RD1", brands = "RB1"),
            "brand_unknown" to row("BRAND", "brandnone"),
            "brand_unknown" to row("BRAND", "brandbad", brands = "RB9"),
        )
        val good = row("WM", "wmfine", kind = "wing", codes = "RW1")
        val f = e.file(csv(*(cases.map { it.second } + good).toTypedArray()))
        val errorsFile = e.dir.resolve("errors.txt")
        val dry = loader(e).run(RosterLoader.Args(f, errorsFile = errorsFile))
        assertEquals(cases.groupingBy { it.first }.eachCount().toSortedMap(), dry.errors.toSortedMap(), dry.render())
        assertEquals(cases.size, dry.rowErrors)
        assertFalse(dry.render().contains("confirm token"), "a file with row errors gets no token")
        // The errors file: one line per bad row, the row number and OUR code, nothing of the row.
        val lines = Files.readAllLines(errorsFile)
        assertEquals(cases.mapIndexed { i, c -> "row ${i + 1}: ${c.first}" }, lines)
        // Applying it anyway (the hash is public knowledge to the operator) changes nothing.
        val r = loader(e).run(RosterLoader.Args(f, apply = true, confirm = dry.fileSha256))
        assertFalse(r.applied)
        assertEquals(before, fingerprint(e))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.app_user WHERE username = 'wmfine'"))
        // The errors file is never overwritten.
        assertFailsWith<AccountsException> { loader(e).run(RosterLoader.Args(f, errorsFile = errorsFile)) }
        assertEquals(before, fingerprint(e))
    }

    @Test
    fun theHeaderIsCheckedBeforeAnyRow() {
        assertFailsWith<AccountsException> { RosterCsv.parse(StringReader("")) }
        assertFailsWith<AccountsException> { RosterCsv.parse(StringReader("role,username,display_name,scope_kind,scope_codes,status,password\n")) }
        assertFailsWith<AccountsException> { RosterCsv.parse(StringReader("role,username,display_name,scope_kind,scope_codes\n")) }
        assertFailsWith<AccountsException> { RosterCsv.parse(StringReader("role,role,username,display_name,scope_kind,scope_codes,status\n")) }
        val rows = RosterCsv.parse(StringReader("\uFEFFRole, Username ,display_name,scope_kind,scope_codes,status\nDMO,dmo1,\"Name, With Comma\",division,RD1,active\n\n"))
        assertEquals(1, rows.size)
        assertEquals("Name, With Comma", rows[0]["display_name"])
        assertEquals("", rows[0]["phone"], "an optional column that is not in the file reads as empty")
    }

    // ---- counts the owner should look at --------------------------------------------------------------------------------------------------------

    @Test
    fun theNotesCountGapsWithoutStoppingTheLoad() = env().use { e ->
        val r = apply(
            e,
            csv(
                row("AMO", "amoinv01", kind = "zone", codes = "RZ1"), row("AMO", "amoinv02", kind = "zone", codes = "RZ1"),
                row("TSO", "tsort1", kind = "territory", codes = "RT1"),
            ),
        )
        assertTrue(r.applied)
        assertEquals(1, r.notes["zone_has_two_amos"])
        assertEquals(e.scalar("SELECT count(*) - 1 FROM app.zone WHERE status = 'active'").toInt(), r.notes["zone_without_amo"], "every active zone but RZ1 has no AMO in this roster")
        assertEquals(e.scalar("SELECT count(*) - 1 FROM app.territory WHERE status = 'active'").toInt(), r.notes["territory_without_tso"], "every active territory but RT1")
    }

    // ---- nothing of the file leaves it ----------------------------------------------------------------------------------------------------------

    @Test
    fun noValueOfTheFileReachesTheOutputTheErrorsFileOrTheAuditLog() = env().use { e ->
        val markers = listOf("Zzmarkername", "01799999999", "zzmarker@invented.example", "ZZ-EMP-MARKER", "zzmarkeruser")
        val good = csv(
            row("DMO", "zzmarkeruser", name = "Zzmarkername Person", kind = "division", codes = "RD1", phone = "01799999999", email = "zzmarker@invented.example", emp = "ZZ-EMP-MARKER"),
        )
        val bad = csv(
            row("DMO", "zzmarkeruser", name = "Zzmarkername Person", kind = "division", codes = "RD9", phone = "01799999999", email = "zzmarker@invented.example", emp = "ZZ-EMP-MARKER"),
            "DMO,zzmarkeruser,Zzmarkername",
        )
        val errorsFile = e.dir.resolve("errors.txt")
        val texts = ArrayList<String>()
        texts += loader(e).run(RosterLoader.Args(e.file(bad), errorsFile = errorsFile)).render()
        texts += Files.readString(errorsFile)
        texts += apply(e, good).render()
        texts += runCatching { loader(e).run(RosterLoader.Args(e.file(good), apply = true, confirm = "f".repeat(64))) }.exceptionOrNull()?.let { it.message + it.stackTraceToString() }.orEmpty()
        texts += e.scalar("SELECT coalesce(string_agg(a::text, ' '), '') FROM app.audit_log a WHERE entity IN ('roster', 'user_scope', 'user_access')")
        for (t in texts) for (m in markers) assertFalse(t.contains(m, ignoreCase = true), "a value of the file leaked: $m")
        assertEquals("Zzmarkername Person", e.scalar("SELECT full_name FROM app.app_user WHERE username = 'zzmarkeruser'"), "the values are in the account rows, where they belong")
    }
}
