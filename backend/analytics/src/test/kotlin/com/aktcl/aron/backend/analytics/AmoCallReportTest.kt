package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * WEB-S-37 AMO Call Report (D-AMO-CALLREPORT-01, contract 1.48.0): the detail rows stay as they were, the summary groups AMO x day or AMO x month, and the AMO picker
 * (`user_id`) is checked on the server against the caller's reach. Zone 1 = routes R1 and R2, zone 2 = R3; amo001 is scoped to zone 1, amo002 to zone 2.
 */
class AmoCallReportTest : ReportFixture() {
    override val extraSql = """
INSERT INTO app.app_user (username, full_name, role, must_change_password) VALUES ('amo001', 'AMO One', 'AMO', false), ('amo002', 'AMO Two', 'AMO', false);
INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from) SELECT u.id, 'zone', z.id, DATE '2026-01-01' FROM app.app_user u JOIN app.zone z ON (u.username = 'amo001' AND z.code = 'Z1') OR (u.username = 'amo002' AND z.code = 'Z2');
SELECT pg_temp.visit('00000000-0000-4000-8000-0000000000c9', 'amo001', 'R1', 'O1', 1, TIMESTAMPTZ '2026-10-04 09:00Z', 'in_range', 'sale_allowed', false, 'closed');
SELECT pg_temp.visit('00000000-0000-4000-8000-0000000000ca', 'amo001', 'R1', 'O2', 2, TIMESTAMPTZ '2026-10-04 10:00Z', 'in_range', 'sale_allowed', false, 'closed');
SELECT pg_temp.visit('00000000-0000-4000-8000-0000000000cb', 'amo002', 'R3', 'O5', 1, TIMESTAMPTZ '2026-10-04 09:30Z', 'in_range', 'sale_allowed', false, 'closed');
ALTER TABLE app.visit DISABLE TRIGGER USER;
UPDATE app.visit SET visit_kind = 'amo_control_call', planned = false WHERE client_uuid IN ('00000000-0000-4000-8000-0000000000c9', '00000000-0000-4000-8000-0000000000cb');
UPDATE app.visit SET visit_kind = 'amo_joint_call', planned = false WHERE client_uuid = '00000000-0000-4000-8000-0000000000ca';
ALTER TABLE app.visit ENABLE TRIGGER USER;
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000d1', '00000000-0000-4000-8000-0000000000c9', 'amo001', 'R1', 'O1', 'amo001-261004-001', TIMESTAMPTZ '2026-10-04 09:10Z', 1000, 1000, 1, 'active');
SELECT pg_temp.memo('00000000-0000-4000-8000-0000000000d2', '00000000-0000-4000-8000-0000000000ca', 'amo001', 'R1', 'O2', 'amo001-261004-002', TIMESTAMPTZ '2026-10-04 10:10Z', 1000, 1000, 1, 'voided');
    """.trimIndent()

    private fun uid(name: String) = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery("SELECT id FROM app.app_user WHERE username = '$name'").mapTo(Long::class.java).one() }

    /** A second day of amo001 (a control call at O1 on 2026-10-20), written straight to the fact table so the month grouping has two days to merge. */
    private fun laterDay() = fresh.db.jdbi.useHandle<Exception> {
        it.execute(
            """
            INSERT INTO dw.fact_visit (business_date, visit_client_uuid, user_id, route_id, zone_id, outlet_id, visit_kind, opened_at, device_verdict, geo_action, planned, last_event_id)
            SELECT DATE '2026-10-20', gen_random_uuid(), u.id, r.id, r.zone_id, o.id, 'amo_control_call', TIMESTAMPTZ '2026-10-20 05:00Z', 'in_range', 'sale_allowed', false, 1
              FROM app.app_user u, app.route r, app.outlet o WHERE u.username = 'amo001' AND r.code = 'R1' AND o.code = 'O1'
            """,
        )
    }

    private fun sumBody(by: String = "date", extra: String = "", period: String = """"period":{"date":"2026-10-04"}""") =
        """{$period,"output":{"format":"json","page_size":500},"report_type":"summary","report_by":"$by"$extra}"""

    private val detailColumns = listOf("business_date", "amo", "route_code", "outlet_code", "outlet_name", "visit_kind", "opened_at", "assessed_sr", "total_score", "max_score", "score_pct")

    @Test
    fun detailStaysTheDefaultAndExplicitDetailIsTheSameAnswer() = app {
        val plain = run(10, Role.ANALYST, "amo-call").result()
        assertEquals(detailColumns, plain["columns"]!!.let { c -> (c as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonObject)["key"].toString().trim('"') } })
        assertEquals(3, plain.rows().size)
        assertEquals(setOf("amo_control_call", "amo_joint_call"), plain.rows().map { it.str("visit_kind")!! }.toSet())
        val explicit = run(10, Role.ANALYST, "amo-call", body(""","report_type":"detail","report_by":"month"""")).result()
        assertEquals(plain.rows(), explicit.rows())   // report_by is ignored by detail
        assertEquals(plain["columns"], explicit["columns"])
    }

    @Test
    fun summaryByDateCountsControlJointSalesAndDistinctOutlets() = app {
        val r = run(10, Role.ANALYST, "amo-call", sumBody()).result()
        assertEquals(listOf("user_id", "amo", "period", "control_calls", "joint_calls", "sales_calls", "total_calls", "outlets_covered"), (r["columns"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonObject)["key"].toString().trim('"') })
        assertEquals(2, r.rows().size)
        val a = r.rows().by("amo", "amo001")
        assertEquals("2026-10-04", a.str("period")); assertEquals(1, a.num("control_calls").toInt()); assertEquals(1, a.num("joint_calls").toInt())
        assertEquals(1, a.num("sales_calls").toInt())   // the voided memo on the joint call does not make it a sales call
        assertEquals(2, a.num("total_calls").toInt()); assertEquals(2, a.num("outlets_covered").toInt()); assertEquals(uid("amo001").toDouble(), a.num("user_id"))
        val b = r.rows().by("amo", "amo002")
        assertEquals(1, b.num("control_calls").toInt()); assertEquals(0, b.num("joint_calls").toInt()); assertEquals(0, b.num("sales_calls").toInt()); assertEquals(1, b.num("outlets_covered").toInt())
        assertEquals(3, r.total("total_calls")); assertEquals(1, r.total("sales_calls"))
    }

    @Test
    fun summaryByMonthMergesDaysAndByDateKeepsThemApart() = app {
        laterDay()
        val m = run(10, Role.ANALYST, "amo-call", sumBody("month", period = """"period":{"month":"2026-10"}""")).result()
        val a = m.rows().by("amo", "amo001")
        assertEquals("2026-10", a.str("period")); assertEquals(2, a.num("control_calls").toInt()); assertEquals(1, a.num("joint_calls").toInt()); assertEquals(3, a.num("total_calls").toInt())
        assertEquals(2, a.num("outlets_covered").toInt())   // O1 twice and O2 once: two distinct outlets across the month
        assertEquals(2, m.rows().size)
        val d = run(10, Role.ANALYST, "amo-call", sumBody("date", period = """"period":{"month":"2026-10"}""")).result()
        assertEquals(setOf("2026-10-04", "2026-10-20"), d.rows().filter { it.str("amo") == "amo001" }.map { it.str("period")!! }.toSet())
        assertEquals(3, d.rows().size)
    }

    @Test
    fun amoFilterNarrowsToOneAmo() = app {
        val only = run(10, Role.ANALYST, "amo-call", sumBody(extra = ""","user_id":${uid("amo002")}""")).result()
        assertEquals(listOf("amo002"), only.rows().map { it.str("amo")!! })
        val detail = run(10, Role.ANALYST, "amo-call", body(""","user_id":${uid("amo001")}""")).result()
        assertEquals(setOf("amo001"), detail.rows().map { it.str("amo")!! }.toSet()); assertEquals(2, detail.rows().size)
        assertEquals(0, run(10, Role.ANALYST, "amo-call", sumBody(extra = ""","field_force_type":"sr"""")).result().rows().size)
    }

    @Test
    fun pickerIsCheckedAgainstTheCallersReach() = app {
        // TSO of zone 1: sees amo001 only; amo002 (zone 2), a non-AMO and an unknown id are the same 403, in detail and in summary.
        assertEquals(listOf("amo001"), run(11, Role.TSO, "amo-call", sumBody()).result().rows().map { it.str("amo")!! })
        assertEquals(HttpStatusCode.OK, run(11, Role.TSO, "amo-call", sumBody(extra = ""","user_id":${uid("amo001")}""")).status)
        for (id in listOf(uid("amo002"), uid("sr001"), 999_999L)) {
            assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "amo-call", sumBody(extra = ""","user_id":$id""")).status, "summary $id")
            assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "amo-call", body(""","user_id":$id""")).status, "detail $id")
        }
        // TSO of zone 2 mirrors it; no rows of another territory leak without the filter either.
        assertEquals(listOf("amo002"), run(14, Role.TSO, "amo-call", sumBody()).result().rows().map { it.str("amo")!! })
        assertEquals(HttpStatusCode.Forbidden, run(14, Role.TSO, "amo-call", sumBody(extra = ""","user_id":${uid("amo001")}""")).status)
        // A national caller may pick any AMO, but a non-AMO user is still refused.
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "amo-call", sumBody(extra = ""","user_id":${uid("amo002")}""")).status)
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.ANALYST, "amo-call", sumBody(extra = ""","user_id":${uid("sr001")}""")).status)
        // A geography selector outside the reach is still refused as before.
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "amo-call", sumBody(extra = ""","geo":{"zone":[$z2]}""")).status)
    }

    @Test
    fun invalidParametersAreRefused() = app {
        val out = """"output":{"format":"json","page_size":50}"""
        for (extra in listOf(""""report_type":"weekly"""", """"report_by":"year"""", """"user_id":0""")) {
            val r = run(10, Role.ANALYST, "amo-call", """{"period":{"date":"2026-10-04"},$out,$extra}""")
            assertEquals(HttpStatusCode.BadRequest, r.status, extra); assertTrue(r.bodyAsText().contains("ERR_REPORT_INVALID_QUERY"), extra)
        }
    }

    @Test
    fun exportOfTheSummaryIsLoggedAndCarriesNoPersonalData() = app {
        assertEquals(HttpStatusCode.OK, run(10, Role.ANALYST, "amo-call", sumBody().replace("\"format\":\"json\"", "\"format\":\"xlsx\"")).status)
        val log = fresh.db.jdbi.withHandle<List<String>, Exception> { it.createQuery("SELECT report_key || '|' || row_count || '|' || (filters->>'report_type') FROM app.report_export").mapTo(String::class.java).list() }
        assertEquals(listOf("amo-call|2|summary"), log)
        val r = run(10, Role.ANALYST, "amo-call", sumBody(), pii = true).result()
        val cols = (r["columns"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonObject) }
        assertFalse(cols.any { it["pii"]?.toString() == "true" || it["key"].toString().contains("phone") || it["key"].toString().contains("mobile") })
    }
}
