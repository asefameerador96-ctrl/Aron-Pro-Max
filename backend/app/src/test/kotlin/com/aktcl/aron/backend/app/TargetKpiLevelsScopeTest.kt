package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.Aggregator
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.jdbi.v3.core.Handle
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lane portal-target-kpi, one scope check per portal level (docs/34 s1) against the PRODUCTION routes `GET /v1/dashboards/targets` and
 * `GET /v1/dashboards/kpi` (not the mock): TSO, DMO, WM, NATIONAL, ADMIN, SUPERADMIN and BRAND each get the node and the figures of their own reach
 * and nothing else; a node of another division is refused 403 `ERR_OUT_OF_SCOPE`; the client sends only a level and a node id, never a scope list.
 * Targets are refused to BRAND (no brand-filtered target read); the KPI reads cut a BRAND user to its own brands (`app.user_brand_scope`).
 * Fixture: one route in the home division (MIR-SR-D, month allocation 1,000 mtk) and one in the mirrored division (LKX-SR-D, 7,000 mtk) for the Dhaka month of the world's clock.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TargetKpiLevelsScopeTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: ApiWorld
    private val month = ApiWorld.BUSINESS_DATE.take(7)
    private val brandUser = "qabrand1001"
    private var ownBrand = 0L
    private var otherBrand = 0L

    @BeforeAll
    fun setUp() {
        world = ApiWorld(repoRoot, mirrors = listOf(ApiWorld.OTHER))
        world.fresh.db.jdbi.useHandle<Exception> { h -> seed(h) }
    }

    @AfterAll
    fun tearDown() { world.close() }

    private fun seed(h: Handle) {
        // A second wing with its own division, territory, house, zone and route: no W-CEN caller (the WM) may reach it. It has no KPI rows.
        h.execute(
            """
            INSERT INTO app.wing (code, name, name_bn) VALUES ('W-XTS', 'Xts Wing', 'এক্স উইং');
            INSERT INTO app.division (code, name, name_bn, wing_id) SELECT 'D-XTS', 'Xts Division', 'এক্স বিভাগ', id FROM app.wing WHERE code = 'W-XTS';
            INSERT INTO app.territory (code, name, name_bn, division_id) SELECT 'T-XTS', 'Xts North', 'এক্স উত্তর', id FROM app.division WHERE code = 'D-XTS';
            INSERT INTO app.house (code, name, territory_id) SELECT 'H-XTS', 'Xts House', id FROM app.territory WHERE code = 'T-XTS';
            INSERT INTO app.zone (code, name, name_bn, territory_id, house_id, dep_name)
              SELECT 'Z-XTS', 'Xts', 'এক্স', t.id, hs.id, 'Xts DEP' FROM app.territory t, app.house hs WHERE t.code = 'T-XTS' AND hs.code = 'H-XTS';
            INSERT INTO app.route (code, name, display_label, zone_id, kind, visit_kind, visit_days_mask, sequence_no)
              SELECT 'XTS-SR-D', 'XTS-SR-D', 'Daily', z.id, 'sr', 'daily', 127, 1 FROM app.zone z WHERE z.code = 'Z-XTS';
            """.trimIndent(),
        )
        // An ADMIN whose grants do not include `reports` (the module of /v1/dashboards/**).
        h.execute(
            "INSERT INTO app.app_user (username, full_name, role, designation, employee_code, locale, home_zone_id, pilot, must_change_password, password_hash) " +
                "SELECT 'qaadminnr2', 'QA ADMIN', 'ADMIN', 'QA', 'QAADMINNR2', 'en', home_zone_id, true, false, password_hash FROM app.app_user WHERE username = 'admin1001'",
        )
        h.execute("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, reason) SELECT id, 'national', 0, DATE '2026-01-01', 'qa target kpi scope' FROM app.app_user WHERE username = 'qaadminnr2'")
        h.execute("INSERT INTO app.user_module_grant (user_id, module, access) SELECT id, 'users', 'r' FROM app.app_user WHERE username = 'qaadminnr2'")
        for ((u, role, node) in listOf(
            Triple("qawm1001", "WM", "'wing', (SELECT id FROM app.wing WHERE code = 'W-CEN')"),
            Triple("qanational1001", "NATIONAL", "'national', 0"),
            Triple(brandUser, "BRAND", "'national', 0"),
        )) {
            h.execute(
                "INSERT INTO app.app_user (username, full_name, role, designation, employee_code, locale, home_zone_id, pilot, must_change_password, password_hash) " +
                    "SELECT '$u', 'QA $role', '$role', 'QA', upper('$u'), 'en', home_zone_id, true, false, password_hash FROM app.app_user WHERE username = 'admin1001'",
            )
            h.execute("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, reason) SELECT id, $node, DATE '2026-01-01', 'qa target kpi scope' FROM app.app_user WHERE username = '$u'")
        }
        Aggregator.refreshDimensions(h)
        val brands = h.createQuery("SELECT DISTINCT b.id FROM app.product_node b WHERE b.level = 'brand' ORDER BY b.id LIMIT 2").mapTo(Long::class.java).list()
        check(brands.size == 2) { "the product seed needs two brands" }
        ownBrand = brands[0]; otherBrand = brands[1]
        val sku = h.createQuery("SELECT s.id FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id WHERE v.parent_id = $ownBrand ORDER BY s.id LIMIT 1").mapTo(Long::class.java).one()
        h.execute("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) SELECT '00000000-0000-4000-8000-00000000c001', decode(repeat('cd', 32), 'hex'), 4, id FROM app.app_user WHERE username = 'admin1001'")
        val b = "'00000000-0000-4000-8000-00000000c001'"
        for ((code, alloc) in listOf("MIR-SR-D" to 1000, "LKX-SR-D" to 7000)) {
            h.execute("INSERT INTO app.route_monthly_target (route_id, sku_id, month, qty_base, batch_uuid) SELECT id, $sku, DATE '$month-01', 1000, $b FROM app.route WHERE code = '$code'")
            h.execute("INSERT INTO app.route_kpi_month (route_id, month, kpi_alloc_mtk, cpr_target_bp, cpr_alloc_mtk, batch_uuid) SELECT id, DATE '$month-01', $alloc, 5000, 100, $b FROM app.route WHERE code = '$code'")
            for (br in listOf(ownBrand, otherBrand)) {
                h.execute("INSERT INTO app.route_brand_kpi_target (route_id, brand_id, month, memo_target, kpi_alloc_mtk, batch_uuid) SELECT id, $br, DATE '$month-01', 10, 500, $b FROM app.route WHERE code = '$code'")
            }
        }
        h.execute("INSERT INTO app.user_brand_scope (user_id, brand_id) SELECT id, $ownBrand FROM app.app_user WHERE username = '$brandUser'")
    }

    private suspend fun HttpClient.token(user: String): String = world.login(this, ApiWorld.Caller(user, "web", null)) ?: error("no token for $user")
    private suspend fun HttpClient.read(t: String, path: String): HttpResponse = get("/v1$path") { bearerAuth(t); header("X-App-Version", ApiWorld.APP_VERSION) }
    private suspend fun HttpResponse.obj(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun id(sql: String) = world.fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }
    private fun JsonObject.nodeType() = getValue("node").jsonObject.getValue("type").jsonPrimitive.content
    private fun JsonObject.alloc(): Long? = getValue("allocated_mtk").let { if (it is JsonNull) null else it.jsonPrimitive.long }

    private val top = mapOf("tso1001" to "territory", "dmo1001" to "division", "qawm1001" to "wing", "qanational1001" to "national", "admin1001" to "national", "superadmin1001" to "national")

    @Test
    fun everyPortalLevelGetsItsOwnTopNodeOnBothReads() = testApplication {
        application { aronApi(world.wiring) }
        for ((u, type) in top) {
            val t = client.token(u)
            val tg = client.read(t, "/dashboards/targets?month=$month"); assertEquals(HttpStatusCode.OK, tg.status, "$u targets: ${tg.bodyAsText().take(200)}")
            assertEquals(type, tg.obj().nodeType(), "$u targets node")
            val k = client.read(t, "/dashboards/kpi?month=$month"); assertEquals(HttpStatusCode.OK, k.status, "$u kpi: ${k.bodyAsText().take(200)}")
            assertEquals(type, k.obj().nodeType(), "$u kpi node")
        }
    }

    @Test
    fun theKpiFiguresAreOnlyTheCallersReach() = testApplication {
        application { aronApi(world.wiring) }
        // home territory and division callers: the home route only; the WM holds the wing both divisions share, and the national callers the whole country: both
        for (u in listOf("tso1001", "dmo1001")) {
            val o = client.read(client.token(u), "/dashboards/kpi?month=$month").obj()
            assertEquals(1000L, o.alloc(), "$u: month allocation of the home route only")
        }
        for (u in listOf("qawm1001", "qanational1001", "admin1001", "superadmin1001")) {
            val o = client.read(client.token(u), "/dashboards/kpi?month=$month").obj()
            assertEquals(8000L, o.alloc(), "$u: both divisions")
            assertTrue(o.getValue("children").jsonArray.size >= 1, "$u: wings listed")
        }
    }

    @Test
    fun aNodeOfAnotherDivisionIsRefusedOnBothReads() = testApplication {
        application { aronApi(world.wiring) }
        val otherTerritory = id("SELECT id FROM app.territory WHERE code = 'T-LKX'")
        val otherDivision = id("SELECT id FROM app.division WHERE code = 'D-LKX'")
        val otherZone = id("SELECT id FROM app.zone WHERE code = 'Z-LKX'")
        for ((u, q) in listOf("tso1001" to "territory&node_id=$otherTerritory", "tso1001" to "zone&node_id=$otherZone", "dmo1001" to "division&node_id=$otherDivision", "qawm1001" to "territory&node_id=$otherTerritory")) {
            val t = client.token(u)
            for (path in listOf("/dashboards/targets?month=$month&level=$q", "/dashboards/kpi?month=$month&level=$q")) {
                val r = client.read(t, path)
                // qawm1001 holds the wing of both divisions in the seed (a mirror shares the wing): its reach covers the mirror, so only the narrower levels are refused
                if (u == "qawm1001") assertEquals(HttpStatusCode.OK, r.status, "$u $path") else {
                    assertEquals(HttpStatusCode.Forbidden, r.status, "$u $path")
                    assertTrue(r.bodyAsText().contains("ERR_OUT_OF_SCOPE"), "$u $path: ${r.bodyAsText().take(200)}")
                }
            }
        }
    }

    @Test
    fun aBrandUserIsRefusedTargetsAndSeesOwnBrandsOnlyOnKpi() = testApplication {
        application { aronApi(world.wiring) }
        val t = client.token(brandUser)
        assertEquals(HttpStatusCode.Forbidden, client.read(t, "/dashboards/targets?month=$month").status)
        val r = client.read(t, "/dashboards/kpi?month=$month"); assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText().take(200))
        val o = r.obj()
        assertEquals(listOf(ownBrand), o.getValue("brands").jsonArray.map { it.jsonObject.getValue("brand_id").jsonPrimitive.long })
        assertEquals(null, o.alloc(), "no month allocation for a BRAND user")
        assertEquals(JsonNull, o["volume"])
        assertEquals(0, o.getValue("categories").jsonArray.size)
        assertFalse(o.toString().contains("\"brand_id\":$otherBrand,"), "another brand's row")
        // the other brand's memo target (2 routes x 10) is not in the BRAND user's total: own brand only
        assertEquals(20L, o.getValue("memo").jsonObject.getValue("target").jsonPrimitive.long)
    }

    @Test
    fun aWingManagerIsRefusedAnotherWingOnBothReads() = testApplication {
        application { aronApi(world.wiring) }
        val t = client.token("qawm1001")
        val xtsDivision = id("SELECT id FROM app.division WHERE code = 'D-XTS'")
        val xtsTerritory = id("SELECT id FROM app.territory WHERE code = 'T-XTS'")
        val xtsWing = id("SELECT id FROM app.wing WHERE code = 'W-XTS'")
        for (q in listOf("division&node_id=$xtsDivision", "territory&node_id=$xtsTerritory", "wing&node_id=$xtsWing")) {
            for (path in listOf("/dashboards/targets?month=$month&level=$q", "/dashboards/kpi?month=$month&level=$q")) {
                val r = client.read(t, path)
                assertEquals(HttpStatusCode.Forbidden, r.status, path)
                assertTrue(r.bodyAsText().contains("ERR_OUT_OF_SCOPE"), "$path: ${r.bodyAsText().take(200)}")
            }
        }
        // The WM's default node is its own wing, so the children are DIVISIONS (ids of another table than the wing id: compare type and id, never the bare id,
        // and the code/name too): none is the other wing's division, and the other wing's wing node is not the answer's node.
        val answer = client.read(t, "/dashboards/kpi?month=$month").obj()
        assertEquals("wing", answer.nodeType(), "the WM's top node is its wing")
        assertTrue(answer.getValue("node").jsonObject.getValue("id").jsonPrimitive.long != xtsWing, "the WM's node is the other wing")
        val kids = answer.getValue("children").jsonArray.map { it.jsonObject.getValue("node").jsonObject }
        assertTrue(kids.isNotEmpty() && kids.all { it.getValue("type").jsonPrimitive.content == "division" }, "children of a wing are divisions")
        assertFalse(kids.any { it.getValue("id").jsonPrimitive.long == xtsDivision }, "the WM's KPI children list the other wing's division")
        assertFalse(kids.any { (it["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "Xts Division" }, "the other wing's division by name")
    }

    @Test
    fun anAdminWithoutTheReportsGrantIsRefusedOnBothReads() = testApplication {
        application { aronApi(world.wiring) }
        val t = client.token("qaadminnr2")
        assertEquals(HttpStatusCode.Forbidden, client.read(t, "/dashboards/targets?month=$month").status)
        assertEquals(HttpStatusCode.Forbidden, client.read(t, "/dashboards/kpi?month=$month").status)
        // and the control: the ADMIN of the seed (no module claim restriction) reads
        assertEquals(HttpStatusCode.OK, client.read(client.token("admin1001"), "/dashboards/kpi?month=$month").status)
    }

    @Test
    fun aBrandUsersChildrenCarryOwnBrandsOnly() = testApplication {
        application { aronApi(world.wiring) }
        val o = client.read(client.token(brandUser), "/dashboards/kpi?month=$month").obj()
        val kids = o.getValue("children").jsonArray.map { it.jsonObject }
        assertTrue(kids.isNotEmpty())
        // own brand only: 10 memos per route and brand, two KPI routes, so 20 over the children and the top; the other brand's 20 is nowhere
        assertEquals(20L, kids.sumOf { it.getValue("memo").jsonObject.getValue("target").jsonPrimitive.long })
        for (k in kids) {
            assertEquals(JsonNull, k["volume"], "a child has no cigarette volume total for a BRAND user")
            assertEquals(null, k.getValue("allocated_mtk").let { if (it is JsonNull) null else it.jsonPrimitive.long }, "no month allocation for a BRAND user")
            assertEquals(null, k.getValue("cpr_alloc_mtk").let { if (it is JsonNull) null else it.jsonPrimitive.long })
        }
    }
}
