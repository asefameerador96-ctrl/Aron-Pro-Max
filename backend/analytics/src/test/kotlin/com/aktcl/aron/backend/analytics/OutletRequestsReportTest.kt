package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `outlet-requests` (vendor WEB-S-38 SR Outlets Reports, reconcile row 28) on SYNTHETIC data: the seeded day of [ReportFixture] plus four outlet requests:
 *   N1  new outlet, sr001, route R1 (zone Z1), pending, 2026-10-04, proposed owner and phone and a position
 *   C1  close of O1 (zone Z1), sr001, approved by sr002 on 2026-10-04, request date 2026-10-03
 *   I1  info change of O5 (zone Z2), sr003, pending, 2026-10-04
 *   OLD new outlet of sr001 on 2026-09-01 (outside the period)
 */
class OutletRequestsReportTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, status)
  SELECT '00000000-0000-4000-8000-0000000c0001', '00000000-0000-4000-8000-0000000c0001', DATE '2026-10-04', u.id, r.id, TIMESTAMPTZ '2026-10-04 05:00Z', 1, 'new', NULL,
         '{"name":"New Shop","owner_name":"Karim Uddin","contact_number":"01712345678","lat":23.78,"lng":90.41}'::jsonb, 'pending'
    FROM app.app_user u, app.route r WHERE u.username = 'sr001' AND r.code = 'R1';
INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, status, decided_by, decided_at, status_changed_at)
  SELECT '00000000-0000-4000-8000-0000000c0002', '00000000-0000-4000-8000-0000000c0002', DATE '2026-10-03', u.id, r.id, TIMESTAMPTZ '2026-10-03 05:00Z', 1, 'close', o.id,
         '{"close_reason_code":"shut"}'::jsonb, 'pending', NULL, NULL, NULL
    FROM app.app_user u, app.route r, app.outlet o WHERE u.username = 'sr001' AND r.code = 'R1' AND o.code = 'O1';
INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, status)
  SELECT '00000000-0000-4000-8000-0000000c0003', '00000000-0000-4000-8000-0000000c0003', DATE '2026-10-04', u.id, r.id, TIMESTAMPTZ '2026-10-04 06:00Z', 1, 'info', o.id,
         '{"owner_name":"Rahim Mia"}'::jsonb, 'pending'
    FROM app.app_user u, app.route r, app.outlet o WHERE u.username = 'sr003' AND r.code = 'R3' AND o.code = 'O5';
INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, status)
  SELECT '00000000-0000-4000-8000-0000000c0004', '00000000-0000-4000-8000-0000000c0004', DATE '2026-09-01', u.id, r.id, TIMESTAMPTZ '2026-09-01 05:00Z', 1, 'new', NULL,
         '{"name":"Old Shop","owner_name":"Old Owner","contact_number":"01812345678"}'::jsonb, 'pending'
    FROM app.app_user u, app.route r WHERE u.username = 'sr001' AND r.code = 'R1';
UPDATE app.outlet_change_request SET status = 'verified', status_changed_at = now(), verified_by = (SELECT id FROM app.app_user WHERE username = 'sr002'), verified_at = now()
 WHERE client_uuid = '00000000-0000-4000-8000-0000000c0002';
UPDATE app.outlet_change_request SET status = 'approved', status_changed_at = now(), decided_by = (SELECT id FROM app.app_user WHERE username = 'sr003'), decided_at = TIMESTAMPTZ '2026-10-04 09:30Z'
 WHERE client_uuid = '00000000-0000-4000-8000-0000000c0002';
    """.trimIndent()

    private fun q(extra: String = "", from: String = "2026-10-01", to: String = "2026-10-04") =
        """{"period":{"from":"$from","to":"$to"},"output":{"format":"json","page_size":500}$extra}"""

    private fun types(r: kotlinx.serialization.json.JsonObject) = r.rows().map { it.str("request_type")!! }.sorted()

    @Test
    fun listsTheRequestsOfThePeriodWithoutPersonalColumnsAndMasksThemWithoutTheClaim() = app {
        val r = run(10, Role.ANALYST, "outlet-requests", q()).result()
        assertEquals(listOf("close", "info", "new"), types(r), "the September request is outside the period")
        val keys = r["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertFalse("owner_name" in keys); assertFalse("phone_no" in keys)
        assertTrue(r.rows().all { "owner_name" !in it && "phone_no" !in it })
        assertEquals(listOf("request_date", "request_type", "status", "wing_code", "division_code", "territory_code", "house_code", "zone_code", "route_code", "cluster", "outlet_code", "outlet_name", "latitude", "longitude", "decided_at"), keys)
        val n = r.rows().single { it.str("request_type") == "new" }
        assertEquals("2026-10-04", n.str("request_date")); assertEquals("pending", n.str("status")); assertEquals("R1", n.str("route_code")); assertEquals("Z1", n.str("zone_code"))
        assertEquals("New Shop", n.str("outlet_name")); assertNull(n.str("outlet_code")); assertEquals(23.78, n.num("latitude")); assertNull(n.str("decided_at"))
        val c = r.rows().single { it.str("request_type") == "close" }
        assertEquals("O1", c.str("outlet_code")); assertEquals("approved", c.str("status")); assertEquals("2026-10-03", c.str("request_date")); assertEquals("2026-10-04 15:30", c.str("decided_at"))
        // with the claim the owner and phone are there
        val p = run(10, Role.ANALYST, "outlet-requests", q(), pii = true).result()
        val pn = p.rows().single { it.str("request_type") == "new" }
        assertEquals("Karim Uddin", pn.str("owner_name")); assertEquals("01712345678", pn.str("phone_no"))
        assertEquals("Rahim Mia", p.rows().single { it.str("request_type") == "info" }.str("owner_name"), "the proposed owner of an info change")
    }

    private fun one(sql: String): String = fresh.db.jdbi.withHandle<String, Exception> { it.createQuery(sql).mapTo(String::class.java).one() }

    /** D-PORTAL-PARITY-13: one category has the current portal's columns; an info change shows new and old values, the old ones of an approved change from its audit row. */
    @Test
    fun oneCategoryHasItsOwnColumnsAndAnInfoChangeItsOldValues() = app {
        suspend fun keys(type: String, pii: Boolean = true) = run(10, Role.ANALYST, "outlet-requests", q(""","request_type":"$type""""), pii = pii).result()["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }
        assertEquals(listOf("cluster", "request_date", "outlet_name", "owner_name", "phone_no", "latitude", "longitude", "status"), keys("new").drop(12))
        assertEquals(listOf("cluster", "request_date", "outlet_code", "outlet_name", "latitude", "longitude", "status"), keys("close").drop(12))
        assertEquals(listOf("cluster", "request_date", "outlet_code", "outlet_name", "old_outlet_name", "owner_name", "old_owner_name", "phone_no", "old_phone_no", "status"), keys("info").drop(12))
        assertEquals(listOf("cluster", "request_date", "outlet_code", "outlet_name", "old_outlet_name", "status"), keys("info", pii = false).drop(12), "no owner and no phone, old or new, without the claim")
        suspend fun info() = run(10, Role.ANALYST, "outlet-requests", q(""","request_type":"info""""), pii = true).result().rows().single()
        val before = info()
        assertEquals("Rahim Mia", before.str("owner_name")); assertEquals(one("SELECT owner_name FROM app.outlet WHERE code = 'O5'"), before.str("old_owner_name")); assertEquals("Pending", before.str("status"))
        // approved, no audit row: the old value is unknown, not the new one
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.outlet_change_request SET status = 'verified', status_changed_at = now(), verified_by = (SELECT id FROM app.app_user WHERE username = 'sr002'), verified_at = now() WHERE client_uuid = '00000000-0000-4000-8000-0000000c0003'")
            h.execute("UPDATE app.outlet_change_request SET status = 'approved', status_changed_at = now(), decided_by = (SELECT id FROM app.app_user WHERE username = 'sr002'), decided_at = now() WHERE client_uuid = '00000000-0000-4000-8000-0000000c0003'")
        }
        val gone = info()
        assertEquals("Approved", gone.str("status")); assertNull(gone.str("old_owner_name")); assertEquals(gone.str("outlet_name"), gone.str("old_outlet_name"), "the request named no new name")
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.audit_log (via, entity, entity_id, action, before) SELECT 'api', 'outlet', id::text, 'update', '{\"owner_name\":\"Mia Before\"}'::jsonb FROM app.outlet WHERE code = 'O5'")
        }
        assertEquals("Mia Before", info().str("old_owner_name"))
    }

    /** The Outlet Approval Panel: undecided requests of every date, inside the caller's reach. */
    @Test
    fun theApprovalListHasTheUndecidedRequestsOfEveryDate() = app {
        val body = """{"period":{},"output":{"format":"json","page_size":500}}"""
        val r = run(10, Role.ANALYST, "outlet-approval", body, pii = true).result()
        assertEquals(listOf("wing", "wing_code", "division", "division_code"), r["columns"]!!.jsonArray.map { it.jsonObject["key"]!!.jsonPrimitive.content }.take(4))
        assertEquals(listOf("New Shop", "Old Shop", one("SELECT name FROM app.outlet WHERE code = 'O5'")).sorted(), r.rows().map { it.str("outlet_name")!! }.sorted(), "the approved close is decided")
        assertTrue(r.rows().all { it.str("status") == "Pending" })
        assertEquals(listOf("New Shop", "Old Shop"), run(11, Role.TSO, "outlet-approval", body).result().rows().map { it.str("outlet_name")!! }.sorted(), "zone 1 only")
        assertTrue(run(10, Role.ANALYST, "outlet-approval", body).result().rows().all { "owner_name" !in it && "phone_no" !in it })
        assertEquals(HttpStatusCode.Forbidden, run(16, Role.BRAND, "outlet-approval", body).status)
    }

    @Test
    fun theCategoryStatusAndDateFiltersNarrowTheList() = app {
        suspend fun names(type: String) = run(10, Role.ANALYST, "outlet-requests", q(""","request_type":"$type"""")).result().rows().map { it.str("outlet_name")!! }
        assertEquals(listOf("New Shop"), names("new"))
        assertEquals(listOf(one("SELECT name FROM app.outlet WHERE code = 'O1'")), names("close"))
        assertEquals(listOf(one("SELECT name FROM app.outlet WHERE code = 'O5'")), names("info"))
        assertEquals(listOf("info", "new"), types(run(10, Role.ANALYST, "outlet-requests", q(""","request_status":"pending"""")).result()))
        assertEquals(listOf("close"), types(run(10, Role.ANALYST, "outlet-requests", q(""","request_status":"approved"""")).result()))
        assertEquals(listOf("Old Shop"), run(10, Role.ANALYST, "outlet-requests", q(""","request_type":"new"""", from = "2026-09-01", to = "2026-09-30")).result().rows().map { it.str("outlet_name")!! })
        assertEquals(listOf("close", "new"), types(run(10, Role.ANALYST, "outlet-requests", q(from = "2026-10-03", to = "2026-10-04"), pii = false).result()).filter { it != "info" })
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "outlet-requests", q(""","request_type":"cluster"""")).status)
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "outlet-requests", q(""","request_status":"done"""")).status)
    }

    @Test
    fun theReportReadsOnlyTheZonesOfTheCallersReachAndRefusesTheBrandUser() = app {
        assertEquals(listOf("close", "new"), types(run(11, Role.TSO, "outlet-requests", q()).result()), "the TSO of zone 1 does not see the request of zone 2")
        assertEquals(listOf("info"), types(run(14, Role.TSO, "outlet-requests", q()).result()))
        reaches[16] = Reach(16, Role.BRAND, day, true, emptySet(), emptySet(), false, emptyList())
        assertEquals(HttpStatusCode.Forbidden, run(16, Role.BRAND, "outlet-requests", q()).status)
        // a zone selector outside the reach is refused, never silently dropped
        assertEquals(HttpStatusCode.Forbidden, run(14, Role.TSO, "outlet-requests", q(""","geo":{"zone":[$z1]}""")).status)
    }

    @Test
    fun anExportIsLoggedWithWhetherPersonalDataWasIncluded() = app {
        val x = """{"period":{"from":"2026-10-01","to":"2026-10-04"},"output":{"format":"xlsx","page_size":500}}"""
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "outlet-requests", x).status)
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "outlet-requests", x, pii = true).status)
        val logged = fresh.db.jdbi.withHandle<List<Pair<Boolean, Long>>, Exception> { h ->
            h.createQuery("SELECT pii_included, row_count FROM app.report_export WHERE report_key = 'outlet-requests' ORDER BY created_at, pii_included")
                .map { rs, _ -> rs.getBoolean(1) to rs.getLong(2) }.list()
        }
        assertEquals(listOf(false to 3L, true to 3L), logged.sortedBy { it.first }, "one log row per export; the personal data flag only on the run with the claim")
    }
}
