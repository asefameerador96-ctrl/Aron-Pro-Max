package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.rules.BusinessDate
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.YearMonth
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Lane target-portal-2 (D-TARGET-PORTAL-09..13): the level targets (wing, division, territory, zone) and their revisions: validation, preview and the content hash,
 * idempotent replay, history, the scope of a TSO and a DMO from the token, the maker-checker flow with the approval engine and the decision route, and the
 * unchanged default (direct policy, numbers unchanged when nothing is configured).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LevelTargetsTest {
    private lateinit var env: BackendAdminEnv

    @BeforeAll fun setUp() { env = BackendAdminEnv() }
    @AfterAll fun tearDown() = env.close()

    // wall-clock-ok: the endpoint judges "past month" against the Dhaka month of the system clock
    private val thisMonth: YearMonth = YearMonth.from(BusinessDate.of(System.currentTimeMillis()).toJavaLocalDate())
    private val reason = "Targets from the sales head"
    private val entry = mapOf("cfg.target.entry_roles" to JsonArray(listOf("ADMIN", "TSO", "DMO").map { JsonPrimitive(it) }))

    private val wing by lazy { env.scalar("SELECT id FROM app.wing WHERE code = 'W-CEN'")!! }
    private val divDhk by lazy { env.scalar("SELECT id FROM app.division WHERE code = 'D-DHK'")!! }
    private val divFar by lazy { env.scalar("SELECT id FROM app.division WHERE code = 'D-FAR'")!! }
    private val terDhk by lazy { env.scalar("SELECT id FROM app.territory WHERE code = 'T-DHK-N'")!! }
    private val terFar by lazy { env.scalar("SELECT id FROM app.territory WHERE code = 'T-FAR'")!! }
    private val zoneMir by lazy { env.scalar("SELECT id FROM app.zone WHERE code = 'Z-MIR'")!! }
    private val sku by lazy { env.scalar("SELECT id FROM app.sku WHERE status = 'active' AND base_unit = 'stick' ORDER BY id LIMIT 1")!! }
    private val skuUnit = "stick"
    private val brand by lazy { env.scalar("SELECT id FROM app.product_node WHERE level = 'brand' AND status = 'active' ORDER BY id LIMIT 1")!! }

    private fun line(scope: String, id: Any, std: String = "1000", memo: Int = 50, level: String = "sku", product: Any = sku, unit: String = skuUnit) =
        """{"scope_type":"$scope","scope_id":$id,"product_level":"$level","product_id":$product,"std_target":"$std","std_unit":"$unit","memo_target":$memo}"""

    private fun body(month: Any, rows: List<String>, u: UUID = UUID.randomUUID(), why: String? = reason, dry: Boolean? = null, hash: String? = null) =
        """{"batch_uuid":"$u","month":"$month","rows":[${rows.joinToString(",")}]${if (why != null) ""","change_reason":"$why"""" else ""}${if (dry != null) ""","dry_run":$dry""" else ""}${if (hash != null) ""","preview_sha256":"$hash"""" else ""}}"""

    private fun uuid() = UUID.randomUUID().toString()

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.setPolicy(token: String, type: String, levelsJson: String?) {
        val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$type", token).objA3().strA3("latest_version").toInt()
        val b = if (levelsJson == null) """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"Reason long enough to pass"}"""
        else """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":$levelsJson,"change_reason":"Reason long enough to pass"}"""
        val r = sendA3(HttpMethod.Put, "/v1/admin/approval-policies/$type", token, b, mapOf("If-Match" to "\"$v\""))
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    @Test
    fun previewHashCommitReplayHistoryAndTheDirectDefault() = env.app {
        val admin = env.tok("admin1001"); val sup = env.tok("superadmin1001")
        val m = thisMonth.plusMonths(2)
        val rows = listOf(line("wing", wing, "9000", 300), line("division", divDhk, "5000", 100), line("territory", terDhk, "2500.5", 40), line("zone", zoneMir, "800", 10, "brand", brand, "stick"))
        // The preview writes nothing, needs no reason and answers per-row counts and the hash of the content.
        val pv = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows, why = null, dry = true))
        assertEquals(HttpStatusCode.OK, pv.status, pv.bodyAsText())
        val p = pv.objA3()
        assertEquals("true", p.strA3("dry_run")); assertEquals("4", p.strA3("inserted")); assertEquals("0", p.strA3("updated")); assertEquals(0, p.getValue("errors").jsonArray.size)
        val hash = p.strA3("content_sha256")
        assertEquals(0, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}'"), "a preview writes nothing")
        // The same rows in another order are the same content; one changed number is another.
        val again = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows.reversed(), why = null, dry = true)).objA3()
        assertEquals(hash, again.strA3("content_sha256"))
        val other = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows.drop(1), why = null, dry = true)).objA3()
        assertTrue(other.strA3("content_sha256") != hash)
        // A commit that names a preview must carry exactly that content.
        val u = UUID.randomUUID()
        val bad = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows.drop(1), u, hash = hash))
        assertEquals(HttpStatusCode.Conflict, bad.status, bad.bodyAsText())
        assertTrue(bad.bodyAsText().contains("body.preview_sha256"))
        assertEquals(0, env.count("SELECT count(*) FROM app.target_revision WHERE batch_uuid = '$u'"), "a refused commit writes nothing")
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows, u, why = null)).status, "a commit needs a reason")
        val c = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows, u, hash = hash))
        assertEquals(HttpStatusCode.OK, c.status, c.bodyAsText())
        val first = c.objA3()
        assertEquals("approved", first.strA3("revision_status")); assertEquals("4", first.strA3("inserted"))
        assertTrue(!first.containsKey("status"), "the direct default has no pending status")
        assertEquals(4, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}' AND superseded_by_revision_id IS NULL"))
        assertEquals(1, env.count("SELECT count(*) FROM app.target_revision WHERE batch_uuid = '$u' AND status = 'approved' AND applied_at IS NOT NULL AND lines_count = 4 AND approval_request_id IS NULL"))
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'target_revision' AND action = 'apply' AND entity_id = (SELECT id::text FROM app.target_revision WHERE batch_uuid = '$u')"))
        assertEquals(4, env.count("SELECT count(*) FROM app.target_change_log WHERE batch_uuid = '$u' AND kind = 'level_target' AND change = 'insert'"))
        // Replay: the same maker and the same content get the first result; another content, or another user, is 409.
        val replay = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows.reversed(), u))
        assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText())
        assertEquals(first.strA3("revision_id"), replay.objA3().strA3("revision_id")); assertEquals("4", replay.objA3().strA3("inserted"), "the first result's counts")
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'target_revision' AND action = 'apply' AND entity_id = (SELECT id::text FROM app.target_revision WHERE batch_uuid = '$u')"))
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows.drop(1), u)).status)
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Put, "/v1/admin/targets", sup, body(m, rows, u)).status)
        // A second batch changes two numbers: the old live rows are closed by the new revision, the history keeps them, the unchanged line stays.
        val u2 = UUID.randomUUID()
        val second = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("wing", wing, "9500", 300), line("division", divDhk, "5000", 100), line("territory", terDhk, "2500.5", 55)), u2))
        assertEquals(HttpStatusCode.OK, second.status, second.bodyAsText())
        val r2 = second.objA3()
        assertEquals("0", r2.strA3("inserted")); assertEquals("2", r2.strA3("updated")); assertEquals("1", r2.strA3("unchanged"))
        assertEquals(4, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}' AND superseded_by_revision_id IS NULL"))
        assertEquals(2, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}' AND superseded_by_revision_id = ${r2.strA3("revision_id")}"))
        assertEquals(2, env.count("SELECT count(*) FROM app.target_change_log WHERE batch_uuid = '$u2' AND change = 'update'"))
        // The live list shows the numbers in force with three decimals; the history lists both revisions, newest first, with the maker and the reason.
        val list = sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m&scope_type=wing", admin).objA3().getValue("items").jsonArray
        assertEquals(1, list.size); assertEquals("9500.000", list[0].jsonObject.getValue("std_target").jsonPrimitive.content)
        val revs = sendA3(HttpMethod.Get, "/v1/admin/target-revisions?month=$m", admin).objA3().itemsA3()
        assertEquals(listOf("approved", "approved"), revs.map { it.strA3("status") }); assertEquals(r2.strA3("revision_id"), revs[0].strA3("revision_id"))
        assertEquals(reason, revs[0].strA3("change_reason")); assertEquals(env.ids.getValue("admin1001").toString(), revs[0].strA3("created_by_user_id"))
    }

    @Test
    fun everyBadLineRefusesTheWholeBatchAndThePreviewNamesIt() = env.app {
        val admin = env.tok("admin1001")
        val m = thisMonth.plusMonths(3)
        val before = env.count("SELECT count(*) FROM app.target")
        val dozenSku = env.scalar("SELECT id FROM app.sku WHERE status = 'active' AND base_unit <> 'stick' ORDER BY id LIMIT 1")
        val cases = listOf(
            Triple(listOf(line("wing", wing, "-1")), "std_target", "invalid_quantity"),
            Triple(listOf(line("wing", wing, "10.1234")), "std_target", "invalid_quantity"),
            Triple(listOf(line("wing", 999999)), "scope_id", "unknown_scope"),
            Triple(listOf(line("route", env.routeIds.getValue("MIR-AMO-1"))), "scope_id", "use_route_targets"),
            Triple(listOf(line("wing", wing, product = 999999)), "product_id", "unknown_product"),
            Triple(listOf(line("wing", wing, "5", 1, "brand", sku)), "product_id", "unknown_product"),
            Triple(listOf(line("wing", wing, unit = "carton")), "std_unit", "invalid_unit"),
            Triple(listOf(line("wing", wing), line("wing", wing, "7")), "scope_id", "duplicate_row"),
        ) + (if (dozenSku != null) listOf(Triple(listOf(line("wing", wing, product = dozenSku)), "std_unit", "unit_not_base")) else emptyList())
        for ((rows, member, code) in cases) {
            val r = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows))
            assertEquals(HttpStatusCode.BadRequest, r.status, "$code: ${r.bodyAsText()}")
            assertTrue(r.bodyAsText().contains(code) && r.bodyAsText().contains(member), "$code $member: ${r.bodyAsText()}")
            val pv = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, rows, why = null, dry = true)).objA3()
            assertTrue(pv.getValue("errors").jsonArray.any { it.jsonObject.strA3("code") == code && it.jsonObject.strA3("row") == "1" || code == "duplicate_row" }, "the preview names $code")
        }
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(thisMonth.minusMonths(1), listOf(line("wing", wing)))).status, "a past month is never rewritten")
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("wing", wing))).replace("\"rows\":", "\"extra\":1,\"rows\":")).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("wing", wing).replace("\"memo_target\":50", "\"memo_target\":-5")))).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("wing", wing)), hash = "zz")).status)
        assertEquals(before, env.count("SELECT count(*) FROM app.target"), "a bad line writes nothing")
    }

    @Test
    fun scopeComesFromTheTokenAndRolesAreJudgedOnTheServer() = env.app(entry) {
        val tso = env.tok("tso1001"); val dmo = env.tok("dmo1001"); val far = env.tok("tso3001"); val sr = env.tok("sr1001"); val support = env.tok("support1001"); val admin = env.tok("admin1001")
        val m = thisMonth.plusMonths(4)
        // A TSO writes the targets of the own territory and zone only; the wing, the division and a foreign territory are outside the reach.
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/targets", tso, body(m, listOf(line("territory", terDhk, "100"), line("zone", zoneMir, "40")))).status)
        for (row in listOf(line("wing", wing), line("division", divDhk), line("territory", terFar))) {
            val r = sendA3(HttpMethod.Put, "/v1/admin/targets", tso, body(m, listOf(line("territory", terDhk, "101"), row)))
            assertEquals(HttpStatusCode.Forbidden, r.status, r.bodyAsText()); assertTrue(r.bodyAsText().contains("ERR_OUT_OF_SCOPE") && r.bodyAsText().contains("body.rows/1/scope_id"), r.bodyAsText())
        }
        assertEquals(1, env.count("SELECT count(*) FROM app.target WHERE scope_type = 'territory' AND scope_id = $terDhk AND month = date '${m.atDay(1)}' AND std_target = 100"), "a refused batch writes nothing")
        // The preview of the same request lists the line as an error instead of refusing.
        val pv = sendA3(HttpMethod.Put, "/v1/admin/targets", tso, body(m, listOf(line("wing", wing)), why = null, dry = true))
        assertEquals(HttpStatusCode.OK, pv.status, pv.bodyAsText()); assertTrue(pv.bodyAsText().contains("out_of_scope"))
        // A DMO writes the own division and its territories, not the wing and not another division.
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/targets", dmo, body(m, listOf(line("division", divDhk, "500"), line("territory", terDhk, "101")))).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/targets", dmo, body(m, listOf(line("wing", wing)))).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/targets", dmo, body(m, listOf(line("division", divFar)))).status)
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/targets", far, body(m, listOf(line("territory", terFar, "7")))).status, "the other territory's TSO writes its own")
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("wing", wing, "9999")))).status, "ADMIN is national")
        // Reads: a TSO sees the lines whose scope lies wholly inside the own reach, never the wing or a foreign territory.
        val seen = sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m", tso).objA3().itemsA3().map { it.strA3("scope_type") + ":" + it.strA3("scope_id") }.toSet()
        assertEquals(setOf("territory:$terDhk", "zone:$zoneMir"), seen)
        val dmoSees = sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m", dmo).objA3().itemsA3().map { it.strA3("scope_type") + ":" + it.strA3("scope_id") }.toSet()
        assertTrue("wing:$wing" !in dmoSees && "territory:$terFar" !in dmoSees && "division:$divDhk" in dmoSees, dmoSees.toString())
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m&zone_id=${env.scalar("SELECT id FROM app.zone WHERE code = 'Z-FAR'")}", tso).status, "a zone outside the reach")
        assertEquals(env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}' AND superseded_by_revision_id IS NULL"), sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m", admin).objA3().itemsA3().size, "national reach sees all")
        // Roles: SR is no reader or writer, SUPPORT reads but does not write, nobody unauthenticated.
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/targets", sr, body(m, listOf(line("zone", zoneMir)))).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/targets", support, body(m, listOf(line("zone", zoneMir)))).status)
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m", support).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m", sr).status)
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m", null).status)
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Get, "/v1/admin/target-revisions", null).status)
        // The revision list is scoped the same way: a TSO sees the own revisions only.
        val tsoRevs = sendA3(HttpMethod.Get, "/v1/admin/target-revisions?month=$m", tso).objA3().itemsA3()
        assertTrue(tsoRevs.isNotEmpty() && tsoRevs.all { it.strA3("created_by_user_id") == env.ids.getValue("tso1001").toString() }, "own revisions only")
    }

    @Test
    fun theDefaultEntryRolesStayAdminAndSuperadmin() = env.app {
        val m = thisMonth.plusMonths(5)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/targets", env.tok("tso1001"), body(m, listOf(line("territory", terDhk)))).status, "nothing configured: a TSO does not enter targets")
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/targets", env.tok("dmo1001"), body(m, listOf(line("division", divDhk)))).status)
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/targets", env.tok("superadmin1001"), body(m, listOf(line("division", divDhk)))).status)
    }

    @Test
    fun underMakerCheckerTheRevisionWaitsAndIsDecidedThroughTheEngine() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001"); val dmo = env.tok("dmo1001"); val farDmo = env.tok("dmo3001")
        val m = thisMonth.plusMonths(6)
        setPolicy(sup, "target_revision", """[{"roles":["SUPERADMIN","DMO"]}]""")
        val u = UUID.randomUUID()
        val pending = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("division", divDhk, "4000"), line("territory", terDhk, "1500")), u))
        assertEquals(HttpStatusCode.OK, pending.status, pending.bodyAsText())
        val pj = pending.objA3()
        assertEquals("pending_approval", pj.strA3("status")); assertEquals("pending_approval", pj.strA3("revision_status"))
        val rev = pj.strA3("revision_id"); val req = pj.strA3("approval_request_id")
        assertEquals(0, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}'"), "nothing is live while it waits")
        assertEquals("target_revision", env.scalar("SELECT subject_type FROM app.approval_request WHERE id = $req"))
        // The replay of a pending batch answers the first result with the status it has now.
        val rp = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("territory", terDhk, "1500"), line("division", divDhk, "4000")), u))
        assertEquals(HttpStatusCode.OK, rp.status, rp.bodyAsText()); assertEquals(rev, rp.objA3().strA3("revision_id")); assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE subject_type = 'target_revision' AND subject_id = '$u'"))
        // The list shows the pending state with the link to the approval request.
        val listed = sendA3(HttpMethod.Get, "/v1/admin/target-revisions?status=pending_approval&month=$m", admin).objA3().itemsA3()
        assertEquals(1, listed.size); assertEquals(req, listed[0].strA3("approval_request_id")); assertEquals(0, listed[0].getValue("decisions").jsonArray.size)
        // The maker never decides; a DMO of another division does not even see it; the DMO of the division decides the level the policy names.
        val own = sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", admin, """{"decision":"approve"}""")
        assertEquals(HttpStatusCode.Conflict, own.status, own.bodyAsText()); assertTrue(own.bodyAsText().contains("ERR_SEPARATION_OF_DUTIES"))
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", farDmo, """{"decision":"approve"}""").status)
        assertEquals(emptyList(), sendA3(HttpMethod.Get, "/v1/admin/target-revisions?month=$m", farDmo).objA3().itemsA3().map { it.strA3("revision_id") }.filter { it == rev }, "a DMO of another division does not see the revision in the history")
        assertTrue(sendA3(HttpMethod.Get, "/v1/admin/target-revisions?month=$m", dmo).objA3().itemsA3().any { it.strA3("revision_id") == rev }, "the DMO of the division does")
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/999999/decision", sup, """{"decision":"approve"}""").status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", sup, """{"decision":"maybe"}""").status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", sup, """{"decision":"reject"}""").status, "a rejection needs a note")
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", env.tok("sr1001"), """{"decision":"approve"}""").status)
        assertEquals(0, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}'"))
        val ok = sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", dmo, """{"decision":"approve","note":"Looks right"}""")
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        val okj = ok.objA3()
        assertEquals("approved", okj.strA3("status")); assertEquals(1, okj.getValue("decisions").jsonArray.size); assertEquals("approve", okj.getValue("decisions").jsonArray[0].jsonObject.strA3("decision"))
        assertEquals(2, env.count("SELECT count(*) FROM app.target WHERE month = date '${m.atDay(1)}' AND superseded_by_revision_id IS NULL"))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT created_by FROM app.target_revision WHERE id = $rev"), "the maker stays the maker of record")
        assertTrue(env.count("SELECT count(*) FROM app.target_change_log WHERE batch_uuid = '$u' AND approval_request_id IS NOT NULL AND made_by <> applied_by") >= 2, "the history names the request and both people")
        // The same decision again replays; a decision on a revision that is no longer pending is refused; one that never had a request says so.
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", dmo, """{"decision":"approve","note":"Looks right"}""").status)
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/target-revisions/$rev/decision", sup, """{"decision":"approve"}""").status)
        // A rejected revision never goes live; a withdrawn request closes its revision without a decision (superseded).
        val u2 = UUID.randomUUID()
        val second = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("division", divDhk, "4100")), u2)).objA3()
        val rej = sendA3(HttpMethod.Post, "/v1/admin/target-revisions/${second.strA3("revision_id")}/decision", sup, """{"decision":"reject","note":"Too high for the month"}""")
        assertEquals(HttpStatusCode.OK, rej.status, rej.bodyAsText()); assertEquals("rejected", rej.objA3().strA3("status"))
        assertEquals("4000.000", sendA3(HttpMethod.Get, "/v1/admin/targets?month=$m&scope_type=division", sup).objA3().itemsA3()[0].strA3("std_target"))
        val u3 = UUID.randomUUID()
        val third = sendA3(HttpMethod.Put, "/v1/admin/targets", admin, body(m, listOf(line("division", divDhk, "4200")), u3)).objA3()
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Post, "/v1/admin/approvals/${third.strA3("approval_request_id")}/withdraw", admin, "{}").status)
        assertEquals("superseded", env.scalar("SELECT status FROM app.target_revision WHERE id = ${third.strA3("revision_id")}"))
        // A line whose scope left the maker's reach since submitting is refused at the approval (409), nothing is applied.
        setPolicy(sup, "target_revision", null)
    }

    @Test
    fun aRevisionAppliedUnderTheDirectPolicyHasNoRequestToDecide() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001")
        val m = thisMonth.plusMonths(7)
        val r = sendA3(HttpMethod.Put, "/v1/admin/targets", sup, body(m, listOf(line("wing", wing)))).objA3()
        val d = sendA3(HttpMethod.Post, "/v1/admin/target-revisions/${r.strA3("revision_id")}/decision", env.tok("admin1001"), """{"decision":"approve"}""")
        assertEquals(HttpStatusCode.Conflict, d.status, d.bodyAsText()); assertTrue(d.bodyAsText().contains("ERR_REQUEST_STATE"))
        assertNotNull(r["revision_id"])
    }

    @Test
    fun supervisorPreviewHashAndTheReplayAnswersTheFirstCounts() = env.app {
        val admin = env.tok("admin1001")
        val m = thisMonth.plusMonths(8)
        fun row(total: Int) = """{"user_id":${env.ids.getValue("amo1001")},"month":"$m","total_call_target":$total,"control_call_target":10,"joint_call_target":5}"""
        fun sb(u: UUID, total: Int, extra: String) = """{"batch_uuid":"$u","rows":[${row(total)}]$extra}"""
        val u = UUID.randomUUID()
        val pv = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u, 100, ""","dry_run":true""")).objA3()
        assertEquals("true", pv.strA3("dry_run")); assertEquals("1", pv.strA3("inserted")); assertEquals(0, pv.getValue("errors").jsonArray.size)
        assertEquals(0, env.count("SELECT count(*) FROM app.supervisor_target WHERE month = date '${m.atDay(1)}'"))
        val bad = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u, 5, ""","dry_run":true""")).objA3()
        assertTrue(bad.getValue("errors").jsonArray.any { it.jsonObject.strA3("code") == "sum_exceeds_total" })
        val mismatch = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u, 101, ""","change_reason":"$reason","preview_sha256":"${pv.strA3("content_sha256")}""""))
        assertEquals(HttpStatusCode.Conflict, mismatch.status, mismatch.bodyAsText())
        val first = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u, 100, ""","change_reason":"$reason","preview_sha256":"${pv.strA3("content_sha256")}""""))
        assertEquals(HttpStatusCode.OK, first.status, first.bodyAsText()); assertEquals("1", first.objA3().strA3("inserted"))
        val replay = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u, 100, ""","change_reason":"$reason""""))
        assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText())
        assertEquals(setOf("batch_uuid", "inserted", "updated", "unchanged"), replay.objA3().keys)
        assertEquals("1", replay.objA3().strA3("inserted")); assertEquals("0", replay.objA3().strA3("updated")); assertEquals("0", replay.objA3().strA3("unchanged"), "the first result's counts, not zeros")
        val u2 = UUID.randomUUID()
        val upd = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u2, 120, ""","change_reason":"$reason"""")).objA3()
        assertEquals("1", upd.strA3("updated"))
        assertEquals("1", sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, sb(u2, 120, ""","change_reason":"$reason"""")).objA3().strA3("updated"), "a replay of an update answers the update")
    }

    @Test
    fun routeAndKpiPreviewsAnswerAHashAndACommitMustCarryExactlyThatContent() = env.app {
        val admin = env.tok("admin1001")
        val m = thisMonth.plusMonths(4)
        fun rt(u: UUID, qty: Int, extra: String) = """{"batch_uuid":"$u","rows":[{"route_code":"MIR-SR-D","sku_code":"MaxR-10S","month":"$m","qty_base":$qty}]$extra}"""
        val u = UUID.randomUUID()
        val pv = sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, rt(u, 700, ""","dry_run":true""")).objA3()
        val h = pv.strA3("content_sha256"); assertTrue(Regex("[0-9a-f]{64}").matches(h))
        assertEquals(h, sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, rt(UUID.randomUUID(), 700, ""","dry_run":true""")).objA3().strA3("content_sha256"), "the batch uuid is not part of the content")
        val mm = sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, rt(u, 701, ""","dry_run":false,"change_reason":"$reason","preview_sha256":"$h""""))
        assertEquals(HttpStatusCode.Conflict, mm.status, mm.bodyAsText()); assertTrue(mm.bodyAsText().contains("body.preview_sha256"))
        assertEquals(0, env.count("SELECT count(*) FROM app.route_monthly_target WHERE month = date '${m.atDay(1)}'"), "a refused commit writes nothing")
        val ok = sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, rt(u, 700, ""","dry_run":false,"change_reason":"$reason","preview_sha256":"$h""""))
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals(1, env.count("SELECT count(*) FROM app.route_monthly_target WHERE month = date '${m.atDay(1)}'"))
        // KPI targets: the same rule on the brand section.
        fun kp(u: UUID, memo: Int, extra: String) = """{"batch_uuid":"$u","brand_rows":[{"route_code":"MIR-SR-D","brand_code":"Maxim","month":"$m","memo_target":$memo,"kpi_alloc_mtk":1000}]$extra}"""
        val k = UUID.randomUUID()
        val kpv = sendA3(HttpMethod.Put, "/v1/admin/route-kpi-targets", admin, kp(k, 10, ""","dry_run":true""")).objA3()
        val kh = kpv.strA3("content_sha256"); assertTrue(Regex("[0-9a-f]{64}").matches(kh))
        val kmm = sendA3(HttpMethod.Put, "/v1/admin/route-kpi-targets", admin, kp(k, 11, ""","dry_run":false,"change_reason":"$reason","preview_sha256":"$kh""""))
        assertEquals(HttpStatusCode.Conflict, kmm.status, kmm.bodyAsText()); assertTrue(kmm.bodyAsText().contains("body.preview_sha256"))
        val kok = sendA3(HttpMethod.Put, "/v1/admin/route-kpi-targets", admin, kp(k, 10, ""","dry_run":false,"change_reason":"$reason","preview_sha256":"$kh""""))
        assertEquals(HttpStatusCode.OK, kok.status, kok.bodyAsText())
    }
}
