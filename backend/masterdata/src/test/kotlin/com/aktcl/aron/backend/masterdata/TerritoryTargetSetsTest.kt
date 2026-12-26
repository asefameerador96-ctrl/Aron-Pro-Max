package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.YearMonth
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lane targets-parity (owner ruling 2 of 2026-12-04, D-TARGET-SET-01..): the territory target set. The workbook of the grid, the upload preview and commit, the chain DMO, Wing Manager, Target Portal Owner through the approval engine with the scope judged on the
 * server (a TSO cannot upload another territory, a DMO cannot approve another division), the rejection that returns the set to the TSO, the apply into
 * app.route_monthly_target and the Target Allocation Report with its status cells. Routes: GET and PUT /v1/admin/territory-target-sets,
 * GET /v1/admin/territory-target-sets/template, GET /v1/admin/territory-target-sets/allocation-report.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TerritoryTargetSetsTest {
    private lateinit var env: BackendAdminEnv

    @BeforeAll fun setUp() {
        env = BackendAdminEnv()
        // The Wing Manager of the seeded wing, a second head-office ADMIN who holds the approvals write but not the targets write, and a route in the far territory with its SR.
        env.exec("INSERT INTO app.app_user (username, full_name, role, locale, home_zone_id, pilot, must_change_password) SELECT 'wm1001', 'Test Wing Manager', 'WM', 'en', z.id, true, false FROM app.zone z WHERE z.code = 'Z-MIR'")
        env.exec("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from) SELECT u.id, 'wing', w.id, date '2026-01-01' FROM app.app_user u, app.wing w WHERE u.username = 'wm1001' AND w.code = 'W-CEN'")
        env.exec("INSERT INTO app.app_user (username, full_name, role, locale, home_zone_id, pilot, must_change_password) SELECT 'admin1002', 'Approvals only admin', 'ADMIN', 'en', z.id, true, false FROM app.zone z WHERE z.code = 'Z-MIR'")
        env.exec("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from) SELECT u.id, 'national', 0, date '2026-01-01' FROM app.app_user u WHERE u.username = 'admin1002'")
        env.exec("INSERT INTO app.user_module_grant (user_id, module, access) SELECT u.id, 'approvals', 'w' FROM app.app_user u WHERE u.username = 'admin1002'")
    }
    @AfterAll fun tearDown() = env.close()

    // wall-clock-ok: the endpoint judges "past month" against the Dhaka month of the system clock
    private val thisMonth: YearMonth = YearMonth.from(BusinessDate.of(System.currentTimeMillis()).toJavaLocalDate())
    private val reason = "Route wise target of the territory"
    private val base = "/v1/admin/territory-target-sets"
    private val statusCell = Regex("^approved \\(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2} (AM|PM)\\)$")

    private val terDhk by lazy { env.scalar("SELECT id FROM app.territory WHERE code = 'T-DHK-N'")!! }
    private val terFar by lazy { env.scalar("SELECT id FROM app.territory WHERE code = 'T-FAR'")!! }
    private val variant by lazy { env.scalar("SELECT variant_id FROM app.sku WHERE code = 'MaxR-10S'")!! }
    private val carrier by lazy { env.scalar("SELECT id FROM app.sku WHERE variant_id = $variant ORDER BY (status = 'active') DESC, id LIMIT 1")!! }
    private val otherVariant by lazy { env.scalar("SELECT s.variant_id FROM app.sku s WHERE s.status = 'active' AND s.variant_id <> $variant ORDER BY s.variant_id LIMIT 1")!! }

    private fun wm() = TestTokens.web(env.scalar("SELECT id FROM app.app_user WHERE username = 'wm1001'")!!.toLong(), Role.WM)
    private fun admin2() = TestTokens.web(env.scalar("SELECT id FROM app.app_user WHERE username = 'admin1002'")!!.toLong(), Role.ADMIN)

    private fun row(route: String, variantId: Any, qty: Long) = """{"route_code":"$route","variant_id":$variantId,"qty_base":$qty}"""
    private fun body(territory: Any, month: Any, rows: List<String>, dry: Boolean, u: UUID = UUID.randomUUID(), why: String? = reason, hash: String? = null) =
        """{"batch_uuid":"$u","territory_id":$territory,"month":"$month","dry_run":$dry,"rows":[${rows.joinToString(",")}]${if (why != null) ""","change_reason":"$why"""" else ""}${if (hash != null) ""","preview_sha256":"$hash"""" else ""}}"""

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) {
        val cfg = env.config()
        env.app(approvals = true, extraSubjects = listOf(TerritoryTargetSetSubject(AronClock.SYSTEM, cfg, SqlReachResolver(env.db, GeoRepository(env.db)))), block = block)
    }

    private suspend fun ApplicationTestBuilder.put(b: String, user: String = "tso1001"): HttpResponse = sendA3(HttpMethod.Put, base, env.tok(user), b)
    private suspend fun ApplicationTestBuilder.decide(req: String, token: String, decision: String, comment: String? = null): HttpResponse =
        sendA3(HttpMethod.Post, "/v1/admin/approvals/$req/decide", token, """{"decision_uuid":"${UUID.randomUUID()}","decision":"$decision"${if (comment != null) ""","comment":"$comment"""" else ""}}""")
    private suspend fun ApplicationTestBuilder.listed(token: String, month: YearMonth, territory: String = terDhk): JsonObject? =
        sendA3(HttpMethod.Get, "$base?month=$month", token).objA3().itemsA3().firstOrNull { it.getValue("territory").jsonObject.strA3("id") == territory }

    /** Every XML part of a workbook as one text (sheet cells, formulas and shared strings). */
    private fun xlsxText(bytes: ByteArray): String = buildString {
        // Read through the central directory (ZipFile): the streaming writer puts Zip64 data descriptors after each part, which ZipInputStream misreads.
        val f = java.io.File.createTempFile("territory-target", ".xlsx")
        try {
            f.writeBytes(bytes)
            java.util.zip.ZipFile(f).use { z -> z.entries().asSequence().filter { it.name.endsWith(".xml") }.forEach { e -> append(String(z.getInputStream(e).use { it.readBytes() }, Charsets.UTF_8)) } }
        } finally {
            f.delete()
        }
    }

    private fun monthTargets(m: YearMonth): Map<Pair<String, String>, Long> = env.db.jdbi.withHandle<Map<Pair<String, String>, Long>, Exception> { h ->
        h.createQuery("SELECT r.code, t.sku_id, t.qty_base FROM app.route_monthly_target t JOIN app.route r ON r.id = t.route_id WHERE t.month = date '${m.atDay(1)}'")
            .map { rs, _ -> (rs.getString(1) to rs.getLong(2).toString()) to rs.getLong(3) }.list().toMap()
    }

    @Test
    fun theWorkbookHasTheCurrentPortalsLayoutAndItsFormulas() = app {
        val m = thisMonth.plusMonths(3)
        val r = sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", env.tok("tso1001"))
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertTrue(r.headers["Content-Type"]!!.startsWith("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        val xml = xlsxText(r.readRawBytes())
        for (h in TargetGridXlsx.FIXED + listOf("Configuration Name :", "Criteria : ", "Grouping : ", "VARIANT", "Avg", "Cont", "Edited By TSO")) assertTrue(xml.contains(h), "header $h")
        assertTrue(xml.contains(TargetGridXlsx.SHEET) && xml.contains(TargetGridXlsx.META_SHEET) && xml.contains("state=\"hidden\""), "the sheet of the current portal and the hidden sheet of the grid")
        assertTrue(xml.contains("MIR-SR-D") && xml.contains("MIR-SR-3F"), "the routes of the territory")
        assertFalse(xml.contains("FAR-SR-1") || xml.contains("OTH-SR-1") || xml.contains("MIR-AMO-1"), "no route of another territory and no AMO route")
        assertTrue(xml.contains("<f>AVERAGE(K12:M12)</f>"), "the average of the first route is a formula over its three months")
        assertTrue(xml.contains("Territory - Dhaka North  - Route Wise Target of -  ${m.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}-${m.year}"), "the configuration name")
        val hash = env.scalar("SELECT content_sha256 FROM app.territory_target_grid WHERE territory_id = $terDhk AND month = date '${m.atDay(1)}' ORDER BY id DESC LIMIT 1")!!
        assertTrue(xml.contains(hash), "the hidden sheet names the grid the figures belong to")
        // Scope: the TSO and the DMO of another division do not get the workbook of this territory; the DMO of the division and the Wing Manager do.
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", env.tok("tso3001")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", env.tok("dmo3001")).status)
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", env.tok("dmo1001")).status)
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", wm()).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", env.tok("sr1001")).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "$base/template?month=$m", env.tok("tso1001")).status)
    }

    @Test
    fun aTsoCannotUploadAnotherTerritoryAndEveryRowIsJudged() = app {
        val m = thisMonth.plusMonths(4)
        val rows = listOf(row("MIR-SR-D", variant, 1000), row("MIR-SR-3F", variant, 500))
        // PUT /v1/admin/territory-target-sets: the TSO of the far territory can neither preview nor commit Dhaka North; the reach is the server's, never the body's.
        for (dry in listOf(true, false)) {
            val r = put(body(terDhk, m, rows, dry), "tso3001")
            assertEquals(HttpStatusCode.Forbidden, r.status, r.bodyAsText()); assertTrue(r.bodyAsText().contains("ERR_OUT_OF_SCOPE"))
        }
        // A DMO, a Wing Manager and an SR do not submit sets at all.
        assertEquals(HttpStatusCode.Forbidden, put(body(terDhk, m, rows, true), "dmo1001").status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, base, wm(), body(terDhk, m, rows, true)).status)
        assertEquals(HttpStatusCode.Forbidden, put(body(terDhk, m, rows, true), "sr1001").status)
        // His own territory with a route of another territory, an AMO route, an unknown variant, a bad quantity and a duplicate: every row is reported, nothing is written.
        val bad = listOf(row("MIR-SR-D", variant, 1000), row("FAR-SR-1", variant, 5), row("MIR-AMO-1", variant, 5), row("MIR-SR-3F", 999999999, 5), row("MIR-SR-3F", variant, -1).replace("-1", "1.5"), row("MIR-SR-D", variant, 7))
        val pv = put(body(terDhk, m, bad, true, why = null))
        assertEquals(HttpStatusCode.OK, pv.status, pv.bodyAsText())
        val codes = pv.objA3().getValue("errors").jsonArray.map { it.jsonObject }.associate { it.strA3("row").toInt() to it.strA3("code") }
        assertEquals(mapOf(2 to "route_not_in_territory", 3 to "not_selling_route", 4 to "unknown_variant", 5 to "invalid_quantity", 6 to "duplicate_row"), codes)
        val refused = put(body(terDhk, m, bad, false))
        assertEquals(HttpStatusCode.BadRequest, refused.status, refused.bodyAsText()); assertTrue(refused.bodyAsText().contains("route_not_in_territory"))
        assertEquals(0, env.count("SELECT count(*) FROM app.territory_target_set WHERE month = date '${m.atDay(1)}'"))
        // A month that has passed, a set of zeros and a commit with a reason that is too short are refused.
        assertEquals(HttpStatusCode.BadRequest, put(body(terDhk, thisMonth.minusMonths(1), rows, false)).status)
        val zeros = put(body(terDhk, m, listOf(row("MIR-SR-D", variant, 0)), false))
        assertEquals(HttpStatusCode.BadRequest, zeros.status, zeros.bodyAsText()); assertTrue(zeros.bodyAsText().contains("empty_set"))
        assertEquals(HttpStatusCode.BadRequest, put(body(terDhk, m, rows, false, why = "too short")).status)
        assertEquals(0, env.count("SELECT count(*) FROM app.territory_target_set WHERE month = date '${m.atDay(1)}'"))
        // Contract 1.67.0 (lane portal-familiarity): a submission needs no written reason; the standard line is stored on the set and on its approval request.
        val plain = put(body(terDhk, m, rows, false, why = null))
        assertEquals(HttpStatusCode.OK, plain.status, plain.bodyAsText())
        assertEquals(SET_DEFAULT_REASON, env.scalar("SELECT change_reason FROM app.territory_target_set WHERE id = ${plain.objA3().strA3("set_id")}"))
        assertEquals(SET_DEFAULT_REASON, env.scalar("SELECT reason FROM app.approval_request WHERE id = ${plain.objA3().strA3("approval_request_id")}"))
        // The list of GET /v1/admin/territory-target-sets is cut to the reach: the far TSO sees his territory only, the DMO of Dhaka no far territory.
        val far = sendA3(HttpMethod.Get, "$base?month=$m", env.tok("tso3001")).objA3().itemsA3().map { it.getValue("territory").jsonObject.strA3("code") }
        assertEquals(listOf("T-FAR"), far)
        val dhk = sendA3(HttpMethod.Get, "$base?month=$m", env.tok("dmo1001")).objA3().itemsA3().map { it.getValue("territory").jsonObject.strA3("code") }
        assertTrue("T-DHK-N" in dhk && "T-FAR" !in dhk, dhk.toString())
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base?month=$m", env.tok("sr1001")).status)
    }

    @Test
    fun previewCommitReplayAndOnePendingSetPerTerritoryMonth() = app {
        val m = thisMonth.plusMonths(5)
        val rows = listOf(row("MIR-SR-D", variant, 1000), row("MIR-SR-3F", variant, 500), row("MIR-SR-2F", variant, 0))
        val pv = put(body(terDhk, m, rows, true, why = null)).objA3()
        assertEquals("true", pv.strA3("dry_run")); assertEquals("3", pv.strA3("rows")); assertEquals("2", pv.strA3("lines")); assertEquals("1500", pv.strA3("total_qty_base")); assertEquals(0, pv.getValue("errors").jsonArray.size)
        val hash = pv.strA3("content_sha256")
        assertEquals(0, env.count("SELECT count(*) FROM app.territory_target_set WHERE month = date '${m.atDay(1)}'"), "a preview writes nothing")
        val u = UUID.randomUUID()
        val changed = put(body(terDhk, m, rows.dropLast(1), false, u, hash = hash))
        assertEquals(HttpStatusCode.Conflict, changed.status, changed.bodyAsText()); assertTrue(changed.bodyAsText().contains("body.preview_sha256"))
        val c = put(body(terDhk, m, rows, false, u, hash = hash))
        assertEquals(HttpStatusCode.OK, c.status, c.bodyAsText())
        val cj = c.objA3()
        assertEquals("pending_approval", cj.strA3("status")); assertEquals("false", cj.strA3("replayed"))
        val set = cj.strA3("set_id"); val req = cj.strA3("approval_request_id")
        assertEquals("territory_target_set|$terDhk:$m|0|3", env.scalar("SELECT subject_type || '|' || subject_id || '|' || policy_version || '|' || levels_required FROM app.approval_request WHERE id = $req"))
        assertEquals("Territory - Dhaka North  - Route Wise Target of -  ${m.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}-${m.year}", env.scalar("SELECT name FROM app.territory_target_set WHERE id = $set"))
        assertEquals(0, monthTargets(m).size, "nothing is live while the set waits")
        // The same submission again answers the stored set; the same uuid with other content is a conflict.
        val rp = put(body(terDhk, m, rows, false, u, hash = hash)).objA3()
        assertEquals("true", rp.strA3("replayed")); assertEquals(set, rp.strA3("set_id"))
        assertEquals(HttpStatusCode.Conflict, put(body(terDhk, m, rows.dropLast(1), false, u)).status)
        // A new submission of the same TSO supersedes his pending one: one pending set per territory and month, the next revision.
        val again = put(body(terDhk, m, listOf(row("MIR-SR-D", variant, 1200)), false)).objA3()
        assertEquals("superseded|pending_approval", env.scalar("SELECT string_agg(status, '|' ORDER BY revision_no) FROM app.territory_target_set WHERE territory_id = $terDhk AND month = date '${m.atDay(1)}'"))
        assertEquals("2", env.scalar("SELECT revision_no FROM app.territory_target_set WHERE id = ${again.strA3("set_id")}"))
        // The Target Portal Owner may not override the TSO's pending set with his own.
        val other = put(body(terDhk, m, rows, false), "admin1001")
        assertEquals(HttpStatusCode.Conflict, other.status, other.bodyAsText())
        // The downloaded workbook now carries what was submitted under Edited By TSO.
        val xml = xlsxText(sendA3(HttpMethod.Get, "$base/template?territory_id=$terDhk&month=$m", env.tok("dmo1001")).readRawBytes())
        assertTrue(xml.contains("<v>1200</v>"), "the pending target is in the workbook the approver downloads")
    }

    @Test
    fun theChainIsDmoThenWingManagerThenTheTargetPortalOwnerAndADmoCannotApproveAnotherDivision() = app {
        val m = thisMonth.plusMonths(6)
        val tso = env.tok("tso1001"); val dmo = env.tok("dmo1001"); val farDmo = env.tok("dmo3001"); val admin = env.tok("admin1001")
        // A SKU-level target the territory already has for the month (another variant): the set is a full snapshot, so the approval zeroes it.
        val ub = UUID.randomUUID()
        val oldSku = env.scalar("SELECT id FROM app.sku WHERE variant_id = $otherVariant ORDER BY id LIMIT 1")!!
        env.exec("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) SELECT '$ub', decode(repeat('cd', 32), 'hex'), 1, id FROM app.app_user WHERE username = 'admin1001'")
        env.exec("INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid) SELECT r.id, $oldSku, date '${m.atDay(1)}', 77, '$ub' FROM app.route r WHERE r.code = 'MIR-SR-2F'")
        val c = put(body(terDhk, m, listOf(row("MIR-SR-D", variant, 12000), row("MIR-SR-3F", variant, 800)), false))
        assertEquals(HttpStatusCode.OK, c.status, c.bodyAsText())
        val req = c.objA3().strA3("approval_request_id"); val set = c.objA3().strA3("set_id")
        val waiting = listed(tso, m)!!
        assertEquals("pending_approval", waiting.strA3("status")); assertEquals("pending", waiting.strA3("dmo_status")); assertEquals("pending", waiting.strA3("wm_status")); assertEquals("pending", waiting.strA3("national_status"))
        assertEquals("Uploaded", waiting.strA3("upload_status")); assertEquals("false", waiting.strA3("can_decide"), "the maker never decides")
        // POST /v1/admin/approvals/{request_id}/decide: the maker is refused; the DMO of another division does not even see the request (404) nor the territory in his list.
        val own = decide(req, tso, "approve")
        assertEquals(HttpStatusCode.Conflict, own.status, own.bodyAsText()); assertTrue(own.bodyAsText().contains("ERR_SEPARATION_OF_DUTIES"))
        assertEquals(HttpStatusCode.NotFound, decide(req, farDmo, "approve").status, "a DMO cannot approve another division")
        assertEquals(null, listed(farDmo, m))
        assertEquals("pending", env.scalar("SELECT status FROM app.approval_request WHERE id = $req"))
        // The order is fixed: the Wing Manager and the Target Portal Owner cannot take the DMO's step.
        assertEquals(HttpStatusCode.Forbidden, decide(req, wm(), "approve").status)
        assertEquals(HttpStatusCode.Forbidden, decide(req, admin, "approve").status)
        assertEquals("true", listed(dmo, m)!!.strA3("can_decide"))
        assertEquals(HttpStatusCode.OK, decide(req, dmo, "approve", "Checked with the territory").status)
        val afterDmo = listed(tso, m)!!
        assertTrue(statusCell.matches(afterDmo.strA3("dmo_status")), afterDmo.strA3("dmo_status")); assertEquals("pending", afterDmo.strA3("wm_status")); assertEquals("2", afterDmo.strA3("current_level"))
        assertEquals(HttpStatusCode.Forbidden, decide(req, admin, "approve").status)
        assertEquals(HttpStatusCode.OK, decide(req, wm(), "approve").status)
        assertEquals(0, env.count("SELECT count(*) FROM app.route_monthly_target t JOIN app.route r ON r.id = t.route_id WHERE t.month = date '${m.atDay(1)}' AND r.code = 'MIR-SR-D'"), "nothing is live before the final approval")
        // The final step is the Target Portal Owner's: an ADMIN with the approvals write but without the targets write is refused and nothing changes.
        val notOwner = decide(req, admin2(), "approve")
        assertEquals(HttpStatusCode.Forbidden, notOwner.status, notOwner.bodyAsText())
        assertEquals("pending|3", env.scalar("SELECT status || '|' || current_level FROM app.approval_request WHERE id = $req"))
        val fin = decide(req, admin, "approve")
        assertEquals(HttpStatusCode.OK, fin.status, fin.bodyAsText())
        // The approved set feeds the table the dashboards and the apps read: the variant target on the variant's carrier SKU, the unnamed old row zeroed.
        val live = monthTargets(m)
        assertEquals(12000L, live["MIR-SR-D" to carrier]); assertEquals(800L, live["MIR-SR-3F" to carrier]); assertEquals(0L, live["MIR-SR-2F" to oldSku])
        assertEquals("approved", env.scalar("SELECT status FROM app.territory_target_set WHERE id = $set AND applied_at IS NOT NULL"))
        assertEquals(env.ids.getValue("tso1001").toString(), env.scalar("SELECT DISTINCT updated_by FROM app.route_monthly_target WHERE batch_uuid = (SELECT batch_uuid FROM app.territory_target_set WHERE id = $set)"), "the maker stays the maker of record")
        assertEquals(3, env.count("SELECT count(*) FROM app.target_change_log WHERE approval_request_id = $req AND kind = 'route_volume' AND made_by <> applied_by"))
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'territory_target_set' AND entity_id = '$set'"))
        val done = listed(tso, m)!!
        assertEquals("approved", done.strA3("status"))
        for (k in listOf("dmo_status", "wm_status", "national_status")) assertTrue(statusCell.matches(done.strA3(k)), "$k = ${done.strA3(k)}")
        // GET /v1/admin/territory-target-sets/allocation-report: the ten columns, the name, the status cells and Uploaded; a far DMO gets his own division only.
        val rep = sendA3(HttpMethod.Get, "$base/allocation-report?month=$m", dmo)
        assertEquals(HttpStatusCode.OK, rep.status, rep.bodyAsText())
        val xml = xlsxText(rep.readRawBytes())
        for (h in TerritoryTargetSheet.REPORT_HEADERS) assertTrue(xml.contains(h), "column $h")
        assertTrue(xml.contains(done.strA3("target_name")) && xml.contains(done.strA3("national_status")) && xml.contains("Uploaded") && xml.contains("Not Uploaded"), "the approved territory and the one without a set")
        val farXml = xlsxText(sendA3(HttpMethod.Get, "$base/allocation-report?month=$m", farDmo).readRawBytes())
        assertTrue(farXml.contains("Far territory") && !farXml.contains("Dhaka North"), "the report is cut to the caller's division")
        // A date range takes every month it touches; `territory_ids` narrows the rows inside the reach and never widens it.
        val two = xlsxText(sendA3(HttpMethod.Get, "$base/allocation-report?from=${m.minusMonths(1).atDay(1)}&to=${m.atEndOfMonth()}&territory_ids=$terDhk", dmo).readRawBytes())
        assertTrue(two.contains("Target Allocation Report (${m.minusMonths(1).atDay(1)} To ${m.atEndOfMonth()})") && two.contains("Not Uploaded") && two.contains(done.strA3("target_name")), "the title and both months")
        assertTrue(!xlsxText(sendA3(HttpMethod.Get, "$base/allocation-report?month=$m&territory_ids=$terDhk", farDmo).readRawBytes()).contains("Dhaka North"), "a territory outside the reach stays outside")
        for (q in listOf("from=${m.atDay(1)}", "from=${m.atDay(2)}&to=${m.atDay(1)}", "from=${m.minusMonths(12).atDay(1)}&to=${m.atDay(1)}", "territory_ids=x")) assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "$base/allocation-report?$q", dmo).status, q)
        // An approved target is not replaced by a new submission: it is revised and deleted first (TerritoryTargetGridTest).
        val next = put(body(terDhk, m, listOf(row("MIR-SR-D", variant, 13000)), false))
        assertEquals(HttpStatusCode.Conflict, next.status, next.bodyAsText()); assertTrue(next.bodyAsText().contains("revise_required"))
        assertEquals("approved", env.scalar("SELECT string_agg(status, '|' ORDER BY revision_no) FROM app.territory_target_set WHERE territory_id = $terDhk AND month = date '${m.atDay(1)}'"))
        assertEquals(12000L, monthTargets(m)["MIR-SR-D" to carrier])
    }

    @Test
    fun aRejectionReturnsTheSetToTheTsoWithTheReason() = app {
        val m = thisMonth.plusMonths(7)
        val tso = env.tok("tso1001")
        val c = put(body(terDhk, m, listOf(row("MIR-SR-D", variant, 900)), false)).objA3()
        val req = c.strA3("approval_request_id")
        assertEquals(HttpStatusCode.OK, decide(req, env.tok("dmo1001"), "approve").status)
        assertEquals(HttpStatusCode.BadRequest, decide(req, wm(), "reject").status, "a rejection needs a reason")
        val rej = decide(req, wm(), "reject", "Mirpur 10 is too low against last month")
        assertEquals(HttpStatusCode.OK, rej.status, rej.bodyAsText())
        val row = listed(tso, m)!!
        assertEquals("rejected", row.strA3("status")); assertEquals("Mirpur 10 is too low against last month", row.strA3("reject_reason"))
        assertTrue(statusCell.matches(row.strA3("dmo_status"))); assertTrue(row.strA3("wm_status").startsWith("rejected (")); assertEquals("-", row.strA3("national_status"))
        assertEquals("true", row.strA3("can_submit"))
        assertEquals(0, monthTargets(m).size, "a rejected set never goes live")
        assertEquals(HttpStatusCode.Conflict, decide(req, env.tok("admin1001"), "approve").status)
        // The TSO corrects and submits again: the next revision waits at the DMO.
        val again = put(body(terDhk, m, listOf(row("MIR-SR-D", variant, 1100)), false))
        assertEquals(HttpStatusCode.OK, again.status, again.bodyAsText())
        assertEquals("rejected|pending_approval", env.scalar("SELECT string_agg(status, '|' ORDER BY revision_no) FROM app.territory_target_set WHERE territory_id = $terDhk AND month = date '${m.atDay(1)}'"))
        assertEquals("pending", listed(tso, m)!!.strA3("dmo_status"))
        // The far territory has no Wing-level gap: its own DMO and the same Wing Manager form its chain; the Dhaka DMO cannot decide it.
        val far = sendA3(HttpMethod.Put, base, env.tok("tso3001"), body(terFar, m, listOf(row("FAR-SR-1", variant, 300)), false))
        assertEquals(HttpStatusCode.OK, far.status, far.bodyAsText())
        assertEquals(HttpStatusCode.NotFound, decide(far.objA3().strA3("approval_request_id"), env.tok("dmo1001"), "approve").status)
        assertEquals(HttpStatusCode.OK, decide(far.objA3().strA3("approval_request_id"), env.tok("dmo3001"), "approve").status)
    }
}
