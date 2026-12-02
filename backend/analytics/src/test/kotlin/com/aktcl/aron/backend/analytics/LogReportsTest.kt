package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The vendor Download and Upload Log and Final Submit Log (docs/reports/05 and 06, lane reports-sr, contract 1.43.0) on SYNTHETIC data: the seeded day of [ReportFixture]
 * (2026-10-04; routes R1, R2 in zone 1, R3 in zone 2, every route-day downloaded once at 01:30Z = 07:30:00 Dhaka) with scripted uploads and submits, so every figure is hand-computed.
 * Uploads: R1 two Sales Submit presses (10:00Z and 12:00Z = 16:00:00 and 18:00:00), R2 one Web Entry save (11:00Z = 17:00:00), R3 one press (12:30Z) and one Web Entry save (13:00Z): both.
 * Extra routes: R4 (zone 1, planned, never downloaded), AMO1 (an AMO route of zone 1, planned, never downloaded), BR-Z2 (the dummy BR route of zone 2: no route-day at all).
 * Zones: Z1 never final-submitted, Z2 submitted by hand at 11:00Z, Z3 (no routes) submitted by the midnight job at 18:00Z, Z4 submitted at 05:00Z and then re-opened.
 */
class LogReportsTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask, route_class) SELECT 'R4', 'Route4', id, 'sr', 'daily', 127, 'normal' FROM app.zone WHERE code = 'Z1';
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask, route_class) SELECT 'AMO1', 'AmoRoute1', id, 'amo', 'daily', 127, 'normal' FROM app.zone WHERE code = 'Z1';
INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask, route_class) SELECT 'BR-Z2', 'BR Zone2', id, 'sr', 'daily', 127, 'dummy_br' FROM app.zone WHERE code = 'Z2';
INSERT INTO app.zone (code, name, territory_id) SELECT 'Z3', 'Zone3', id FROM app.territory;
INSERT INTO app.zone (code, name, territory_id) SELECT 'Z4', 'Zone4', id FROM app.territory;
INSERT INTO app.route_day_event (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, kind, scope, submit_cycle, device_counts, device_money)
  SELECT e.g, e.g, DATE '2026-10-04', u.id, r.id, e.at, 1, 'day_submit', 'route_day', 1, '{}'::jsonb, '{}'::jsonb
    FROM (SELECT gen_random_uuid() AS g, v.un, v.rc, v.at FROM (VALUES ('sr001', 'R1', TIMESTAMPTZ '2026-10-04 10:00Z'), ('sr001', 'R1', TIMESTAMPTZ '2026-10-04 12:00Z'),
                                                                     ('sr003', 'R3', TIMESTAMPTZ '2026-10-04 12:30Z')) v(un, rc, at)) e
    JOIN app.app_user u ON u.username = e.un JOIN app.route r ON r.code = e.rc;
INSERT INTO app.web_entry_route_day (client_uuid, route_id, business_date, successful_calls, target_outlets, entered_by, entered_at)
  SELECT gen_random_uuid(), r.id, DATE '2026-10-04', 1, 1, u.id, w.at
    FROM (VALUES ('R2', TIMESTAMPTZ '2026-10-04 11:00Z'), ('R3', TIMESTAMPTZ '2026-10-04 13:00Z')) w(rc, at) JOIN app.route r ON r.code = w.rc, app.app_user u WHERE u.username = 'sr001';
INSERT INTO app.final_submit (client_uuid, zone_id, business_date, submitted_by, submitted_at, via)
  SELECT gen_random_uuid(), z.id, DATE '2026-10-04', u.id, TIMESTAMPTZ '2026-10-04 11:00Z', 'web' FROM app.zone z, app.app_user u WHERE z.code = 'Z2' AND u.username = 'sr001';
INSERT INTO app.final_submit (client_uuid, zone_id, business_date, submitted_by, submitted_at, via)
  SELECT gen_random_uuid(), z.id, DATE '2026-10-04', NULL, TIMESTAMPTZ '2026-10-04 18:00Z', 'job' FROM app.zone z WHERE z.code = 'Z3';
INSERT INTO app.final_submit (client_uuid, zone_id, business_date, submitted_by, submitted_at, via, reopened_at, reopened_by, reopen_reason, reopen_client_uuid)
  SELECT gen_random_uuid(), z.id, DATE '2026-10-04', u.id, TIMESTAMPTZ '2026-10-04 05:00Z', 'web', TIMESTAMPTZ '2026-10-04 07:00Z', u.id, 'wrong figures', gen_random_uuid()
    FROM app.zone z, app.app_user u WHERE z.code = 'Z4' AND u.username = 'sr001';
    """.trimIndent()

    /** Planned route-days with no event (the login helper of the fixture gives every route-day of the seeded date a download, so these are added after it). */
    private fun addIdleRouteDays() = fresh.dataSource.connection.use { c ->
        c.createStatement().use {
            it.execute("INSERT INTO app.route_day (route_id, business_date, planned, state, target_outlets) SELECT r.id, DATE '2026-10-04', true, 'not_started', 0 FROM app.route r WHERE r.code IN ('R4', 'AMO1')")
        }
    }

    @Test
    fun downloadAndUploadLogHasTheSpecColumnsInOrder() {
        val cols = ReportHandlers.all.single { it.definition.report_key == "download-upload-log" }.definition.columns.map { it.label_en }
        assertEquals(
            listOf("WING CODE", "WING", "DIVISION CODE", "DIVISION", "TERRITORY CODE", "TERRITORY", "HOUSE CODE", "HOUSE", "ZONE CODE", "ZONE", "ROUTE CODE", "ROUTE",
                "DOWNLOAD MAX", "DOWNLOAD MIN", "DOWNLOAD COUNT", "DOWNLOAD SOURCE", "UPLOAD MAX", "UPLOAD MIN", "UPLOAD COUNT", "UPLOAD SOURCE", "ROUTE TYPE"),
            cols,
        )
        val z = ReportHandlers.all.single { it.definition.report_key == "final-submit-zone-log" }.definition.columns.map { it.label_en }
        assertEquals(listOf("WING CODE", "WING", "DIVISION CODE", "DIVISION", "TERRITORY CODE", "TERRITORY", "HOUSE CODE", "HOUSE", "ZONE CODE", "ZONE", "SUBMIT STATUS", "MAX TIME", "MIN TIME", "COUNT", "SUBMIT TYPE"), z)
        // Our earlier per-user and per-route reports keep their keys, now under clear names.
        assertEquals("Data Entry Log by User", ReportHandlers.all.single { it.definition.report_key == "data-entry-log" }.definition.title_en)
        assertEquals("Final Submit Log by Route", ReportHandlers.all.single { it.definition.report_key == "final-submit-log" }.definition.title_en)
    }

    @Test
    fun oneRowPerRouteWithDownloadUploadTimesCountsAndSources() = app {
        addIdleRouteDays()
        val rows = run(10, Role.ANALYST, "download-upload-log").result().rows()
        assertEquals(setOf("R1", "R2", "R3", "R4", "AMO1", "BR-Z2"), rows.map { it.str("route_code")!! }.toSet())
        assertEquals(6, rows.size)
        val r1 = rows.by("route_code", "R1")
        assertEquals("W1", r1.str("wing_code")); assertEquals("Z1", r1.str("zone_code")); assertEquals("Route1", r1.str("route"))
        assertEquals("07:30:00", r1.str("download_max")); assertEquals("07:30:00", r1.str("download_min")); assertEquals(1, r1.num("download_count").toInt()); assertEquals("app", r1.str("download_source"))
        assertEquals("18:00:00", r1.str("upload_max")); assertEquals("16:00:00", r1.str("upload_min")); assertEquals(2, r1.num("upload_count").toInt()); assertEquals("app", r1.str("upload_source")); assertEquals("SR", r1.str("route_type"))
        val r2 = rows.by("route_code", "R2")
        assertEquals(1, r2.num("upload_count").toInt()); assertEquals("webentry", r2.str("upload_source")); assertEquals("17:00:00", r2.str("upload_min")); assertEquals("17:00:00", r2.str("upload_max"))
        val r3 = rows.by("route_code", "R3")
        assertEquals(2, r3.num("upload_count").toInt()); assertEquals("app, webentry", r3.str("upload_source")); assertEquals("18:30:00", r3.str("upload_min")); assertEquals("19:00:00", r3.str("upload_max"))
        // Planned and silent: a row with no download and no upload (the Not Logged In fact), and the AMO route is in the list too.
        for (code in listOf("R4", "AMO1")) {
            val r = rows.by("route_code", code)
            assertEquals(0, r.num("download_count").toInt()); assertNull(r.str("download_source")); assertNull(r.str("download_max")); assertEquals(0, r.num("upload_count").toInt()); assertNull(r.str("upload_source"))
        }
        assertEquals("AMO", rows.by("route_code", "AMO1").str("route_type"))
        // The dummy BR route has no route-day and no download, and is listed.
        val br = rows.by("route_code", "BR-Z2")
        assertEquals("BR", br.str("route_type")); assertEquals(0, br.num("download_count").toInt())
    }

    @Test
    fun scopeAndTheDateEdge() = app {
        addIdleRouteDays()
        assertEquals(setOf("R1", "R2", "R4", "AMO1"), run(11, Role.TSO, "download-upload-log").result().rows().map { it.str("route_code")!! }.toSet())
        assertEquals(setOf("R3", "BR-Z2"), run(14, Role.TSO, "download-upload-log").result().rows().map { it.str("route_code")!! }.toSet())
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "download-upload-log", body(""","geo":{"zone":[$z2]}""")).status)
        // Another date: no route-day and no event, so only the dummy route is listed, with nothing in it.
        val next = run(10, Role.ANALYST, "download-upload-log", """{"period":{"date":"2026-10-05"},"output":{"format":"json","page_size":500}}""").result().rows()
        assertEquals(listOf("BR-Z2"), next.map { it.str("route_code")!! })
        assertEquals(0, next.single().num("upload_count").toInt())
        for (role in listOf(Role.BRAND, Role.AMO)) for (k in listOf("download-upload-log", "final-submit-zone-log")) assertEquals(HttpStatusCode.Forbidden, run(10, role, k).status, "$role $k")
    }

    @Test
    fun finalSubmitLogListsEveryActiveZoneWithStatusTimesCountAndType() = app {
        val rows = run(10, Role.ANALYST, "final-submit-zone-log").result().rows()
        assertEquals(listOf("Z1", "Z2", "Z3", "Z4"), rows.map { it.str("zone_code")!! })
        val z1 = rows.by("zone_code", "Z1")
        assertEquals("Not Done", z1.str("submit_status")); assertEquals(0, z1.num("submit_count").toInt()); assertNull(z1.str("max_time")); assertNull(z1.str("min_time")); assertNull(z1.str("submit_type"))
        val z2 = rows.by("zone_code", "Z2")
        assertEquals("Done", z2.str("submit_status")); assertEquals("17:00:00", z2.str("max_time")); assertEquals("17:00:00", z2.str("min_time")); assertEquals(1, z2.num("submit_count").toInt()); assertEquals("Manual", z2.str("submit_type"))
        val z3 = rows.by("zone_code", "Z3")   // a zone with no routes at all is listed; the midnight job closed it
        assertEquals("Done", z3.str("submit_status")); assertEquals("Auto", z3.str("submit_type")); assertEquals("00:00:00", z3.str("max_time"))
        val z4 = rows.by("zone_code", "Z4")   // submitted, then re-opened: not done again, and the history stays visible
        assertEquals("Not Done", z4.str("submit_status")); assertEquals("Re-opened", z4.str("submit_type")); assertEquals(1, z4.num("submit_count").toInt()); assertEquals("11:00:00", z4.str("min_time"))
    }

    @Test
    fun finalSubmitLogStatusFilterAndScope() = app {
        suspend fun zones(json: String, uid: Long = 10, role: Role = Role.ANALYST) = run(uid, role, "final-submit-zone-log", json)
        assertEquals(listOf("Z2", "Z3"), zones(body(""","submit_status":"done"""")).result().rows().map { it.str("zone_code")!! })
        assertEquals(listOf("Z1", "Z4"), zones(body(""","submit_status":"not_done"""")).result().rows().map { it.str("zone_code")!! })
        assertEquals(HttpStatusCode.BadRequest, zones(body(""","submit_status":"maybe"""")).status)
        // A TSO reads its own zone only; a zone outside the reach is refused, not narrowed.
        assertEquals(listOf("Z2"), zones(body(), 14, Role.TSO).result().rows().map { it.str("zone_code")!! })
        assertEquals(HttpStatusCode.Forbidden, zones(body(""","geo":{"zone":[$z2]}"""), 11, Role.TSO).status)
        // A date with no Final Submit: every zone is Not Done.
        val other = run(10, Role.ANALYST, "final-submit-zone-log", """{"period":{"date":"2026-10-05"},"output":{"format":"json","page_size":500}}""").result().rows()
        assertEquals(setOf("Not Done"), other.map { it.str("submit_status")!! }.toSet())
        val xlsx = run(10, Role.ANALYST, "download-upload-log", body(format = "xlsx"))
        assertEquals(HttpStatusCode.OK, xlsx.status)
        assertContentEquals(byteArrayOf('P'.code.toByte(), 'K'.code.toByte()), xlsx.bodyAsBytes().copyOfRange(0, 2))
    }
}
