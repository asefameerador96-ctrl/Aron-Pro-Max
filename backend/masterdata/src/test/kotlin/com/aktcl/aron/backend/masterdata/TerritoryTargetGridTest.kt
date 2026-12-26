package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.DayOfWeek
import java.time.YearMonth
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Lane portal-parity (D-TARGET-ENGINE-01..05, contract 1.73.0): the prepared grid of a territory and month, the submission that names it, the memo targets the last
 * approval writes, the delete before any approval and the revise request through DMO, Wing Manager and National.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TerritoryTargetGridTest {
    private lateinit var env: BackendAdminEnv

    @BeforeAll fun setUp() {
        env = BackendAdminEnv()
        for ((user, role, node) in listOf(Triple("wm1001", "WM", "wing"), Triple("nat1001", "NATIONAL", "national"))) {
            env.exec("INSERT INTO app.app_user (username, full_name, role, locale, home_zone_id, pilot, must_change_password) SELECT '$user', 'Test $role', '$role', 'en', z.id, true, false FROM app.zone z WHERE z.code = 'Z-MIR'")
            env.exec("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from) SELECT u.id, '$node', ${if (node == "wing") "w.id" else "0"}, date '2026-01-01' FROM app.app_user u, app.wing w WHERE u.username = '$user' AND w.code = 'W-CEN'")
        }
    }
    @AfterAll fun tearDown() = env.close()

    // wall-clock-ok: the endpoint judges "past month" against the Dhaka month of the system clock
    private val thisMonth: YearMonth = YearMonth.from(BusinessDate.of(System.currentTimeMillis()).toJavaLocalDate())
    private val base = "/v1/admin/territory-target-sets"
    private val ter by lazy { env.scalar("SELECT id FROM app.territory WHERE code = 'T-DHK-N'")!! }
    private val variant by lazy { env.scalar("SELECT variant_id FROM app.sku WHERE code = 'MaxR-10S'")!! }

    private fun user(name: String, role: Role) = TestTokens.web(env.scalar("SELECT id FROM app.app_user WHERE username = '$name'")!!.toLong(), role)
    private fun wm() = user("wm1001", Role.WM)
    private fun national() = user("nat1001", Role.NATIONAL)

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) {
        val cfg = env.config()
        val reach = SqlReachResolver(env.db, GeoRepository(env.db))
        env.app(approvals = true, extraSubjects = listOf(TerritoryTargetSetSubject(AronClock.SYSTEM, cfg, reach), TerritoryTargetReviseSubject(AronClock.SYSTEM, cfg, reach)), block = block)
    }

    private suspend fun ApplicationTestBuilder.grid(m: YearMonth, token: String = env.tok("tso1001")): JsonObject =
        sendA3(HttpMethod.Get, "$base/grid?territory_id=$ter&month=$m", token).also { assertEquals(HttpStatusCode.OK, it.status, it.bodyAsText()) }.objA3()

    private fun JsonObject.routes() = getValue("routes").jsonArray.map { it.jsonObject }
    private fun JsonObject.route(code: String) = routes().first { it.strA3("code") == code }
    private fun JsonObject.cell(v: String) = getValue("cells").jsonArray.map { it.jsonObject }.first { it.strA3("variant_id") == v }

    /** Every route of the grid with [qty] of [variant] on MIR-SR-D and 0 elsewhere, less the routes in [without]. */
    private fun body(g: JsonObject, m: YearMonth, qty: Long, dry: Boolean = false, without: Set<String> = emptySet(), hash: String = g.strA3("grid_sha256")): String {
        val rows = g.routes().map { it.strA3("code") }.filter { it !in without }.joinToString(",") { """{"route_code":"$it","variant_id":$variant,"qty_base":${if (it == "MIR-SR-D") qty else 0}}""" }
        return """{"batch_uuid":"${UUID.randomUUID()}","territory_id":$ter,"month":"$m","dry_run":$dry,"grid_sha256":"$hash","rows":[$rows]}"""
    }

    private suspend fun ApplicationTestBuilder.put(b: String, token: String = env.tok("tso1001")): HttpResponse = sendA3(HttpMethod.Put, base, token, b)
    private suspend fun ApplicationTestBuilder.approve(req: String, vararg tokens: String) {
        for (t in tokens) sendA3(HttpMethod.Post, "/v1/admin/approvals/$req/decide", t, """{"decision_uuid":"${UUID.randomUUID()}","decision":"approve"}""").let { assertEquals(HttpStatusCode.OK, it.status, it.bodyAsText()) }
    }
    private suspend fun ApplicationTestBuilder.listed(m: YearMonth, token: String = env.tok("tso1001")): JsonObject =
        sendA3(HttpMethod.Get, "$base?month=$m", token).objA3().itemsA3().first { it.getValue("territory").jsonObject.strA3("id") == ter }

    /** Sales and memos of one route and the variant, on the first day of [m] that is not a Friday. */
    private fun sold(route: String, m: YearMonth, qty: Long, memos: Int) {
        val day = generateSequence(m.atDay(1)) { it.plusDays(1) }.first { it.dayOfWeek != DayOfWeek.FRIDAY }
        env.exec("INSERT INTO dw.agg_daily_route_variant (business_date, route_id, variant_id, memo_count, sold_qty_base) SELECT date '$day', id, $variant, $memos, $qty FROM app.route WHERE code = '$route'")
    }

    @Test
    fun theGridIsPreparedFromThreeMonthsAndTheRoutesAddUpToTheTerritoryTarget() = app {
        val m = thisMonth.plusMonths(9)
        listOf(100L to 10, 200L to 20, 300L to 30).forEachIndexed { i, (q, n) -> sold("MIR-SR-D", m.minusMonths(3L - i), q, n) }
        for (i in 1L..3L) sold("MIR-SR-3F", m.minusMonths(i), 100, 10)
        val first = grid(m)
        assertEquals(listOf(3L, 2L, 1L).map { m.minusMonths(it).toString() }, first.getValue("months").jsonArray.map { it.jsonPrimitive.content })
        val d = first.route("MIR-SR-D").cell(variant)
        assertEquals(listOf(100L, 200L, 300L), d.getValue("sales").jsonArray.map { it.jsonPrimitive.long })
        assertEquals(0, java.math.BigDecimal(200).compareTo(java.math.BigDecimal(d.strA3("avg"))), "the mean of 100, 200 and 300"); assertEquals("0.666667", d.strA3("cont")); assertEquals(JsonNull, d.getValue("prefilled"), "no target of the level above yet")
        assertEquals("33", d.strA3("memo_target"), "highest month 30 plus 10 per cent")
        assertEquals("0", first.route("MIR-SR-2F").cell(variant).strA3("memo_target"), "no memo history, no memo target")
        assertEquals(first.strA3("grid_sha256"), grid(m).strA3("grid_sha256"), "the same day answers the same grid")

        // The level above sets 1,000: the grid is prepared again and the routes add up to it exactly.
        env.exec("INSERT INTO app.target_set (month) VALUES (date '${m.atDay(1)}')")
        env.exec("INSERT INTO app.target_revision (target_set_id, revision_no, batch_uuid) SELECT id, 1, '${UUID.randomUUID()}' FROM app.target_set WHERE month = date '${m.atDay(1)}'")
        env.exec(
            "INSERT INTO app.target (target_set_id, revision_id, month, scope_type, scope_id, product_level, product_id, std_target, std_unit, memo_target) SELECT s.id, r.id, s.month, 'territory', $ter, 'variant', $variant, 1000, " +
                "(SELECT base_unit FROM app.sku WHERE code = 'MaxR-10S'), 0 FROM app.target_set s JOIN app.target_revision r ON r.target_set_id = s.id WHERE s.month = date '${m.atDay(1)}'",
        )
        val g = grid(m)
        assertTrue(g.strA3("grid_sha256") != first.strA3("grid_sha256"))
        assertEquals(1000L, g.routes().sumOf { it.cell(variant).getValue("prefilled").jsonPrimitive.long })
        assertEquals("667", g.route("MIR-SR-D").cell(variant).strA3("prefilled")); assertEquals("333", g.route("MIR-SR-3F").cell(variant).strA3("prefilled"))

        // GET /v1/admin/territory-target-sets/grid: the reach is judged on the server.
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base/grid?territory_id=$ter&month=$m", env.tok("tso3001")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base/grid?territory_id=$ter&month=$m", env.tok("dmo3001")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "$base/grid?territory_id=$ter&month=$m", env.tok("sr1001")).status)
        assertEquals(g.strA3("grid_sha256"), grid(m, national()).strA3("grid_sha256"))
    }

    @Test
    fun aSubmissionNamesItsGridAndTheLastApprovalWritesTheMemoTargets() = app {
        val m = thisMonth.plusMonths(14)
        for (i in 1L..3L) sold("MIR-SR-D", m.minusMonths(i), 500, 40)
        val g = grid(m)
        val short = put(body(g, m, 900, dry = true, without = setOf("MIR-SR-3F"))).objA3().getValue("errors").jsonArray.map { it.jsonObject }
        assertTrue(short.any { it.strA3("row") == "0" && it.strA3("code") == "missing_route" && it.strA3("route_code") == "MIR-SR-3F" }, short.toString())
        val refused = put(body(g, m, 900, without = setOf("MIR-SR-3F")))
        assertEquals(HttpStatusCode.BadRequest, refused.status); assertTrue(refused.bodyAsText().contains("missing_route"))
        val stale = put(body(g, m, 900, hash = "0".repeat(64)))
        assertEquals(HttpStatusCode.Conflict, stale.status, stale.bodyAsText()); assertTrue(stale.bodyAsText().contains("unknown_grid"))

        val c = put(body(g, m, 900))
        assertEquals(HttpStatusCode.OK, c.status, c.bodyAsText())
        val held = grid(m, env.tok("dmo1001")).getValue("set").jsonObject
        assertEquals("pending_approval", held.strA3("status")); assertEquals("900", held.getValue("lines").jsonArray.single().jsonObject.strA3("qty_base"))
        val memo = "SELECT memo_target FROM app.route_variant_memo_target t JOIN app.route r ON r.id = t.route_id WHERE r.code = 'MIR-SR-D' AND t.variant_id = $variant AND t.month = date '${m.atDay(1)}'"
        assertEquals(null, env.scalar(memo), "nothing is live before the last approval")
        approve(c.objA3().strA3("approval_request_id"), env.tok("dmo1001"), wm(), national())
        assertEquals(g.route("MIR-SR-D").cell(variant).strA3("memo_target"), env.scalar(memo))
        assertEquals("approved", listed(m).strA3("status"))
    }

    @Test
    fun aPendingTargetIsDeletedByItsMakerUntilALevelApproves() = app {
        val m = thisMonth.plusMonths(19)
        val g = grid(m)
        val one = put(body(g, m, 700)).objA3().strA3("set_id")
        assertEquals("true", listed(m).strA3("can_delete")); assertEquals("false", listed(m, env.tok("dmo1001")).strA3("can_delete"))
        // DELETE /v1/admin/territory-target-sets/{set_id}: another territory's TSO gets 404, a DMO 403; the maker deletes, and a repeat is a replay.
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Delete, "$base/$one", env.tok("tso3001")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Delete, "$base/$one", env.tok("dmo1001")).status)
        val del = sendA3(HttpMethod.Delete, "$base/$one", env.tok("tso1001"))
        assertEquals(HttpStatusCode.OK, del.status, del.bodyAsText()); assertEquals("false", del.objA3().strA3("replayed"))
        assertEquals("true", sendA3(HttpMethod.Delete, "$base/$one", env.tok("tso1001")).objA3().strA3("replayed"))
        assertEquals(JsonNull, grid(m).getValue("set"))
        val two = put(body(g, m, 800)).objA3()
        approve(two.strA3("approval_request_id"), env.tok("dmo1001"))
        val late = sendA3(HttpMethod.Delete, "$base/${two.strA3("set_id")}", env.tok("tso1001"))
        assertEquals(HttpStatusCode.Conflict, late.status, late.bodyAsText())
        val over = put(body(g, m, 801))
        assertEquals(HttpStatusCode.Conflict, over.status); assertTrue(over.bodyAsText().contains("approval_started"))
        assertEquals("false", listed(m).strA3("can_delete"))
    }

    @Test
    fun anApprovedTargetIsRevisedThroughThreeLevelsThenDeletedAndEnteredAgain() = app {
        val m = thisMonth.plusMonths(24)
        val tso = env.tok("tso1001"); val dmo = env.tok("dmo1001")
        val g = grid(m)
        val c = put(body(g, m, 600)).objA3(); val set = c.strA3("set_id")
        suspend fun revise(token: String, u: UUID = UUID.randomUUID()) = sendA3(HttpMethod.Post, "$base/$set/revise", token, """{"request_uuid":"$u"}""")
        suspend fun revisions(token: String) = sendA3(HttpMethod.Get, "$base/revisions", token).objA3().itemsA3().filter { it.strA3("set_id") == set }
        assertEquals(HttpStatusCode.Conflict, revise(tso).status, "a pending target is deleted, not revised")
        approve(c.strA3("approval_request_id"), dmo, wm(), national())
        assertEquals("true", listed(m).strA3("can_revise"))
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Delete, "$base/$set", tso).status, "not before the revise request is approved")
        assertEquals(HttpStatusCode.NotFound, revise(env.tok("tso3001")).status); assertEquals(HttpStatusCode.Forbidden, revise(dmo).status)
        val u = UUID.randomUUID()
        val asked = revise(tso, u)
        assertEquals(HttpStatusCode.OK, asked.status, asked.bodyAsText())
        assertEquals("true", revise(tso, u).objA3().strA3("replayed")); assertEquals(HttpStatusCode.Conflict, revise(tso).status, "one open request at a time")
        val req = asked.objA3().strA3("approval_request_id")
        // GET /v1/admin/territory-target-sets/revisions: the DMO of the division decides first; the far DMO does not see it.
        assertEquals("true", revisions(dmo).single().strA3("can_decide")); assertEquals("false", revisions(wm()).single().strA3("can_decide")); assertTrue(revisions(env.tok("dmo3001")).isEmpty())
        approve(req, dmo)
        assertEquals("1", revisions(wm()).single().strA3("approved_level")); assertEquals("false", listed(m).strA3("can_delete_target"))
        approve(req, wm(), national())
        assertEquals("true", listed(m).strA3("can_delete_target")); assertEquals("approved", listed(m).strA3("revise_status"))
        val live = "SELECT sum(t.qty_base)::text FROM app.route_monthly_target t JOIN app.route r ON r.id = t.route_id WHERE r.code = 'MIR-SR-D' AND t.month = date '${m.atDay(1)}'"
        assertEquals("600", env.scalar(live))
        val del = sendA3(HttpMethod.Delete, "$base/$set", tso)
        assertEquals(HttpStatusCode.OK, del.status, del.bodyAsText())
        assertEquals("0", env.scalar(live), "the deleted target is no target")
        assertEquals("closed", env.scalar("SELECT status FROM app.territory_target_revise WHERE set_id = $set"))
        val again = put(body(g, m, 650))
        assertEquals(HttpStatusCode.OK, again.status, again.bodyAsText())
        assertEquals("2", env.scalar("SELECT revision_no FROM app.territory_target_set WHERE id = ${again.objA3().strA3("set_id")}"))
    }
}
