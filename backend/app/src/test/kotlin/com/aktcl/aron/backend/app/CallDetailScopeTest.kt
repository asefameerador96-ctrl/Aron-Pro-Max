package com.aktcl.aron.backend.app

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Contract 1.40.0 (D-CALLDETAIL-01) over HTTP, through the production wiring and the db seed: the portal call detail (`GET /v1/supervisor/calls/{visit_uuid}`)
 * and the server flags on the outlet request queue (`flags`, `?flag=provisional_base`). The scope rule is the point: a reviewer reads a call only inside the
 * reach its token resolves to, a call outside it is the same 404 as an unknown uuid, the BRAND level has no call data at all, and nothing in the query widens it.
 * Expected answers are computed here from SQL on the geography, independently of the reach resolver.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CallDetailScopeTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: ApiWorld
    private val day = ApiWorld.BUSINESS_DATE
    private val homeForce = UUID.randomUUID().toString()
    private val homePlain = UUID.randomUUID().toString()
    private val otherCall = UUID.randomUUID().toString()
    private val homeRequest = UUID.randomUUID().toString()
    private val otherRequest = UUID.randomUUID().toString()
    private val plainRequest = UUID.randomUUID().toString()

    @BeforeAll
    fun setUp() {
        world = ApiWorld(repoRoot, mirrors = listOf(ApiWorld.OTHER))
        world.fresh.db.jdbi.useHandle<Exception> { h ->
            // The levels db/seed lacks: a WM over W-CEN, a NATIONAL and a BRAND user (the brand scope itself does not matter: the call has no brand dimension).
            for ((u, role, node) in listOf(
                Triple("qawm1001", "WM", "'wing', (SELECT id FROM app.wing WHERE code = 'W-CEN')"),
                Triple("qanational1001", "NATIONAL", "'national', 0"),
                Triple("qabrand1001", "BRAND", "'national', 0"),
            )) {
                h.execute(
                    "INSERT INTO app.app_user (username, full_name, role, designation, employee_code, locale, home_zone_id, pilot, must_change_password, password_hash) " +
                        "SELECT '$u', 'QA $role', '$role', 'QA', upper('$u'), 'en', home_zone_id, true, false, password_hash FROM app.app_user WHERE username = 'admin1001'",
                )
                h.execute("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from, reason) SELECT id, $node, DATE '2026-01-01', 'qa call detail scope' FROM app.app_user WHERE username = '$u'")
            }
            fun visit(uuid: String, userId: Long, routeId: Long, outletId: Long, verdict: String, dist: Double, action: String, cols: String = "", vals: String = "") {
                h.execute("SET session_replication_role = replica")
                try {
                    h.execute(
                        """INSERT INTO app.visit (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, visit_kind, outlet_id, opened_at, sequence_no, planned,
                                                  verdict, distance_m, radius_m_used, max_accuracy_m_used, location_basis, geo_action, fix_status, fix_lat, fix_lng, fix_accuracy_m, fix_is_mock$cols)
                           VALUES ('$uuid'::uuid, '$uuid'::uuid, DATE '$day', $userId, $routeId, TIMESTAMPTZ '${day}T04:00:00Z', 0, 'sr_call', $outletId, TIMESTAMPTZ '${day}T04:00:00Z', 1, true,
                                   '$verdict', $dist, 100, 100, 'master', '$action', 'ok', 23.81, 90.37, 12.0, false$vals)""",
                    )
                } finally { h.execute("SET session_replication_role = origin") }
            }
            val homeUser = world.ids.getValue("users"); val homeRoute = world.ids.getValue("routes"); val homeOutlet = world.ids.getValue("outlets")
            visit(homeForce, homeUser, homeRoute, homeOutlet, "out_of_range", 1500.0, "force_sale",
                ", force_reason_code, call_connection", """, 'wrong_place', '{"net_type":"cellular","online":true,"signal_dbm":-87,"printer_connected":true}'::jsonb""")
            visit(homePlain, homeUser, homeRoute, homeOutlet, "in_range", 38.4, "sale_allowed", "")
            visit(otherCall, world.otherIds.getValue("users"), world.otherIds.getValue("routes"), world.otherIds.getValue("outlets"), "in_range", 20.0, "sale_allowed", "")
            // Outlet requests: a flagged location request at home, one in the other territory, and an unflagged one at home.
            fun request(uuid: String, userId: Long, outletId: Long, type: String) = h.execute(
                "INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, note) " +
                    "SELECT '$uuid', '$uuid', DATE '$day', $userId, o.route_id, TIMESTAMPTZ '${day}T03:00:00Z', 0, '$type', o.id, '{\"lat\":23.8,\"lng\":90.4}'::jsonb, 'qa call detail' FROM app.outlet o WHERE o.id = $outletId",
            )
            request(homeRequest, homeUser, homeOutlet, "location")
            request(otherRequest, world.otherIds.getValue("users"), world.otherIds.getValue("outlets"), "location")
            request(plainRequest, homeUser, homeOutlet, "info")
            for (u in listOf(homeRequest, otherRequest)) {
                h.execute("INSERT INTO app.outlet_request_event (request_uuid, event, actor_user_id, via, business_date, at, note) VALUES ('$u', 'flag_provisional_base', NULL, 'job', DATE '$day', TIMESTAMPTZ '${day}T03:00:01Z', 'lat=23.8,lng=90.4')")
            }
        }
    }

    @AfterAll
    fun tearDown() { world.close() }

    private suspend fun HttpClient.token(user: String): String = world.login(this, ApiWorld.Caller(user, "web", null)) ?: error("no token for $user")
    private suspend fun HttpClient.read(t: String, path: String): HttpResponse = get("/v1$path") { bearerAuth(t); header("X-App-Version", ApiWorld.APP_VERSION) }
    private suspend fun HttpResponse.obj(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    private fun wingOf(zoneCode: String): Long? = world.fresh.db.jdbi.withHandle<Long?, Exception> { h ->
        h.createQuery("SELECT d.wing_id FROM app.zone z JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE z.code = :z").bind("z", zoneCode).mapTo(Long::class.java).findOne().orElse(null)
    }
    private fun wingId(code: String): Long? = world.fresh.db.jdbi.withHandle<Long?, Exception> { h -> h.createQuery("SELECT id FROM app.wing WHERE code = :c").bind("c", code).mapTo(Long::class.java).findOne().orElse(null) }

    @Test
    fun theReviewersOfTheTerritoryReadTheCallWithItsForceSaleAndConnectionFacts() = testApplication {
        application { aronApi(world.wiring) }
        for (u in listOf("tso1001", "dmo1001", "qawm1001", "qanational1001", "superadmin1001")) {
            val r = client.read(client.token(u), "/supervisor/calls/$homeForce")
            assertEquals(HttpStatusCode.OK, r.status, "$u: ${r.bodyAsText().take(300)}")
            val o = r.obj()
            assertEquals(homeForce, o.getValue("visit_uuid").jsonPrimitive.content, u)
            assertEquals("force_sale", o.getValue("geo_action").jsonPrimitive.content, u)
            assertEquals(1500.0, o.getValue("distance_m").jsonPrimitive.content.toDouble(), u)
            assertEquals("true", o.getValue("force_sale").jsonPrimitive.content, u)
            assertEquals(20_000_000, o.getValue("force_sale_max_m").jsonPrimitive.content.toInt(), "$u: the shipped default limit (lifted by V0423)")
            assertEquals("false", o.getValue("beyond_force_limit").jsonPrimitive.content, "$u: 1500 m is within the lifted default limit")
            assertEquals("wrong_place", o.getValue("force_reason_code").jsonPrimitive.content, u)
            val conn = o.getValue("connection").jsonObject
            assertEquals("cellular", conn.getValue("net_type").jsonPrimitive.content, u)
            assertEquals("-87", conn.getValue("signal_dbm").jsonPrimitive.content, u)
            assertEquals("true", conn.getValue("printer_connected").jsonPrimitive.content, u)
        }
        val plain = client.read(client.token("tso1001"), "/supervisor/calls/$homePlain").obj()
        assertEquals("false", plain.getValue("force_sale").jsonPrimitive.content)
        assertEquals("false", plain.getValue("beyond_force_limit").jsonPrimitive.content)
        assertEquals("null", plain.getValue("connection").toString(), "an older phone sent no connection facts")
    }

    @Test
    fun aCallOutsideTheReachIsTheSame404AsAnUnknownCallAndNothingInTheRequestWidensIt() = testApplication {
        application { aronApi(world.wiring) }
        val unknown = UUID.randomUUID().toString()
        for (u in listOf("tso1001", "dmo1001")) {
            val t = client.token(u)
            val far = client.read(t, "/supervisor/calls/$otherCall")
            val none = client.read(t, "/supervisor/calls/$unknown")
            assertEquals(HttpStatusCode.NotFound, far.status, "$u: another territory's call")
            assertEquals(HttpStatusCode.NotFound, none.status, "$u: an unknown call")
            assertEquals(far.obj().getValue("code").jsonPrimitive.content, none.obj().getValue("code").jsonPrimitive.content, "$u: the two answers cannot be told apart")
            // a refusal echoes the asked path in its problem `instance`; it carries nothing of the call itself
            assertFalse(far.bodyAsText().contains("outlet_name") || far.bodyAsText().contains("user_name"), "$u: the refusal carries no call fact")
            // crafted query values never widen a reach that comes from the token
            for (q in listOf("?zone_id=${world.otherIds.getValue("zones")}", "?route_id=${world.otherIds.getValue("routes")}", "?scope=national")) {
                assertEquals(HttpStatusCode.NotFound, client.read(t, "/supervisor/calls/$otherCall$q").status, "$u $q")
            }
        }
        val wmReadsOther = wingOf("Z-${ApiWorld.OTHER}") == wingId("W-CEN")
        assertEquals(if (wmReadsOther) HttpStatusCode.OK else HttpStatusCode.NotFound, client.read(client.token("qawm1001"), "/supervisor/calls/$otherCall").status, "the WM reads a division of its wing only")
        for (u in listOf("qanational1001", "superadmin1001")) assertEquals(HttpStatusCode.OK, client.read(client.token(u), "/supervisor/calls/$otherCall").status, "$u reads every territory")
    }

    @Test
    fun aBrandUserHasNoCallDataAndAMalformedUuidIsA400() = testApplication {
        application { aronApi(world.wiring) }
        val brand = client.token("qabrand1001")
        for (c in listOf(homeForce, homePlain, otherCall)) assertEquals(HttpStatusCode.Forbidden, client.read(brand, "/supervisor/calls/$c").status, "BRAND: $c")
        assertEquals(HttpStatusCode.BadRequest, client.read(client.token("tso1001"), "/supervisor/calls/not-a-uuid").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/supervisor/calls/$homeForce") { header("X-App-Version", ApiWorld.APP_VERSION) }.status)
    }

    @Test
    fun theOutletRequestQueueMarksAndFiltersTheProvisionalBaseInsideTheReachOnly() = testApplication {
        application { aronApi(world.wiring) }
        val tso = client.token("tso1001")
        val all = client.read(tso, "/outlet-requests?limit=500").obj().getValue("items").jsonArray.map { it.jsonObject }.associateBy { it.getValue("request_uuid").jsonPrimitive.content }
        assertTrue(homeRequest in all && plainRequest in all, "both requests of the territory are listed")
        assertFalse(otherRequest in all, "the other territory's request is not")
        assertEquals(listOf("provisional_base"), all.getValue(homeRequest)["flags"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(all.getValue(plainRequest)["flags"]?.jsonArray.orEmpty().isEmpty(), "an unflagged request carries no flag")
        val flagged = client.read(tso, "/outlet-requests?flag=provisional_base&limit=500").obj().getValue("items").jsonArray.map { it.jsonObject.getValue("request_uuid").jsonPrimitive.content }
        assertEquals(listOf(homeRequest), flagged.filter { it in setOf(homeRequest, plainRequest, otherRequest) }, "the filter keeps the flagged request of the reach only")
        assertEquals(HttpStatusCode.BadRequest, client.read(tso, "/outlet-requests?flag=bogus").status)
        val sup = client.read(client.token("superadmin1001"), "/outlet-requests?flag=provisional_base&limit=500").obj().getValue("items").jsonArray.map { it.jsonObject.getValue("request_uuid").jsonPrimitive.content }
        assertTrue(homeRequest in sup && otherRequest in sup && plainRequest !in sup, "a national level sees the flagged request of every territory")
    }
}
