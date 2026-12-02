package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.platform.AsthaQuarter
import com.aktcl.aron.backend.sync.BundleProgrammes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Item 38 (D-OWNER-FOLLOW-APSIS-01; AMO manual s20, screenshots 67 to 70): the AMO's read-only Astha tile. The bundle's programmes section carries the Astha target rows of EVERY route of
 * the AMO's zone, picked on the server from the token's reach (BundleProgrammes.asthaTargets unchanged); the online `GET /v1/programmes/astha/targets` serves the AMO with the quarter only.
 * An SR's bundle keeps its own routes only, and the AMO of another zone never sees these rows.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class AmoAsthaTileTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: TsoWorld
    private lateinit var today: LocalDate
    private lateinit var amo: TsoPhone
    private lateinit var lkxAmo: TsoPhone
    private lateinit var sr: TsoPhone
    private var routeD = 0L
    private var route3F = 0L
    private var lkxRoute = 0L
    private var outletD = 0L
    private var outlet3F = 0L
    private var outletLkx = 0L
    private var programme = 0L
    private var amoId = 0L
    private var mirZone = 0L

    @BeforeAll
    fun setUp() {
        world = TsoWorld(repoRoot, mirrors = listOf("LKX"))
        with(world) {
            today = today()
            amo = phone("amo1001", "amo"); lkxAmo = phone("lkxamo1001", "amo"); sr = phone("sr1001", "sr")
            amoId = amo.userId
            routeD = one("SELECT id FROM app.route WHERE code = 'MIR-SR-D'")
            route3F = one("SELECT id FROM app.route WHERE code = 'MIR-SR-3F'")
            mirZone = one("SELECT zone_id FROM app.route WHERE id = $routeD")
            lkxRoute = one("SELECT id FROM app.route WHERE code LIKE 'LKX-SR-%' ORDER BY id LIMIT 1")
            outletD = one("SELECT id FROM app.outlet WHERE route_id = $routeD AND status = 'active' ORDER BY id LIMIT 1")
            outlet3F = one("SELECT id FROM app.outlet WHERE route_id = $route3F AND status = 'active' ORDER BY id LIMIT 1")
            outletLkx = one("SELECT id FROM app.outlet WHERE route_id = $lkxRoute AND status = 'active' ORDER BY id LIMIT 1")
            val first = today.withDayOfMonth(1)
            programme = one("INSERT INTO app.programme (kind, code, name_en, active_from, active_to, status) VALUES ('astha', 'ASTHA-AMO', 'Astha AMO test', DATE '${today.minusDays(40)}', DATE '${today.plusDays(40)}', 'active') RETURNING id")
            for ((o, r) in listOf(outletD to routeD, outlet3F to route3F, outletLkx to lkxRoute)) {
                exec("INSERT INTO app.programme_enrolment (programme_id, outlet_id, tier_code, valid_from) VALUES ($programme, $o, 'gold', DATE '${today.minusDays(30)}')")
                exec("INSERT INTO app.astha_target (programme_id, month, route_id, outlet_id, brand_id, std_target, memo_target) VALUES ($programme, DATE '$first', $r, $o, NULL, 0, 7)")
            }
        }
    }

    @AfterAll fun tearDown() = world.close()

    private fun json(s: String): JsonObject = kotlinx.serialization.json.Json.parseToJsonElement(s).jsonObject

    private fun JsonObject.str(k: String) = this[k]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }

    private fun rowsOf(bundle: JsonObject): List<JsonObject> = bundle["programmes"]!!.jsonObject["astha_targets"]!!.jsonArray.map { it.jsonObject }

    @Test
    @Order(1)   // the cap test adds a big route to the zone, so it runs last
    fun theAmoBundleCarriesTheAsthaRowsOfEveryRouteOfTheZoneAndNothingOfAnotherZone() = world.withApi {
        with(world) {
            val r = getAs(amo, "/v1/sync/bundle")
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val rows = rowsOf(json(r.bodyAsText()))
            val routes = rows.mapNotNull { it.str("route_id")?.toLong() }.toSet()
            assertTrue(routeD in routes && route3F in routes, "the zone's routes, each with its own row: $routes")
            assertTrue(lkxRoute !in routes, "a route of another zone never travels")
            assertTrue(rows.none { it.str("outlet_id") == outletLkx.toString() })
            assertTrue(rows.any { it.str("outlet_id") == outletD.toString() && it.str("memo_target") == "7" }, "the memo target of the route's shop, as the server sends it")
            assertEquals("false", json(r.bodyAsText())["programmes"]!!.jsonObject["astha_truncated"]!!.toString())
        }
    }

    @Test
    @Order(2)   // the cap test adds a big route to the zone, so it runs last
    fun theLkxAmoGetsItsOwnZoneAndNotTheMirpurRows() = world.withApi {
        with(world) {
            val rows = rowsOf(json(getAs(lkxAmo, "/v1/sync/bundle").bodyAsText()))
            val routes = rows.mapNotNull { it.str("route_id")?.toLong() }.toSet()
            assertTrue(lkxRoute in routes, "the LKX AMO's own zone: $routes")
            assertTrue(routeD !in routes && route3F !in routes, "the Mirpur routes are outside the LKX AMO's reach")
        }
    }

    @Test
    @Order(3)   // the cap test adds a big route to the zone, so it runs last
    fun anSrBundleKeepsItsOwnRoutesOnly() = world.withApi {
        with(world) {
            val routes = rowsOf(json(getAs(sr, "/v1/sync/bundle").bodyAsText())).mapNotNull { it.str("route_id")?.toLong() }.toSet()
            val own = longs("SELECT route_id FROM app.route_assignment WHERE user_id = ${sr.userId} AND kind = 'primary' AND valid_from <= DATE '$today' AND (valid_to IS NULL OR valid_to > DATE '$today')").toSet()
            assertTrue(own.isNotEmpty() && routes.isNotEmpty(), "fixture: the SR has routes with Astha rows")
            assertTrue(own.containsAll(routes) && lkxRoute !in routes, "an SR's rows are those of the SR's own routes only: rows $routes, own $own")
        }
    }

    @Test
    @Order(4)   // the cap test adds a big route to the zone, so it runs last
    fun theOnlineReadServesTheAmoWithTheQuarterOnlyAndRefusesARouteOutsideTheReach() = world.withApi {
        with(world) {
            val quarter = AsthaQuarter.of(today, 1).label
            val r = getAs(amo, "/v1/programmes/astha/targets?quarter=$quarter")
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val items = json(r.bodyAsText())["items"]!!.jsonArray.map { it.jsonObject }
            val routes = items.mapNotNull { it.str("route_id")?.toLong() }.toSet()
            assertTrue(routeD in routes && route3F in routes && lkxRoute !in routes, "the token's reach: $routes")
            // scope leak: a route or zone of another division is refused, whatever the phone asks
            assertEquals(HttpStatusCode.Forbidden, getAs(amo, "/v1/programmes/astha/targets?quarter=$quarter&route_id=$lkxRoute").status)
            assertEquals(HttpStatusCode.OK, getAs(lkxAmo, "/v1/programmes/astha/targets?quarter=$quarter&route_id=$lkxRoute").status)
            assertEquals(HttpStatusCode.Forbidden, getAs(lkxAmo, "/v1/programmes/astha/targets?quarter=$quarter&route_id=$routeD").status)
            // a quarter with nothing in it: an empty list, not an error
            val empty = getAs(amo, "/v1/programmes/astha/targets?quarter=${AsthaQuarter.of(today.plusYears(3), 1).label}")
            assertEquals(HttpStatusCode.OK, empty.status)
            assertEquals(0, json(empty.bodyAsText())["items"]!!.jsonArray.size)
        }
    }

    @Test
    @Order(5)   // the cap test adds a big route to the zone, so it runs last
    fun noRoutesGiveNoRowsAndMoreThanTheCapIsCutLoudly() {
        val amoReach = com.aktcl.aron.backend.platform.Reach(amoId, com.aktcl.aron.contract.Role.AMO, today, false, setOf(mirZone), emptySet(), false, emptyList())
        val flags = BundleProgrammes.Flags(true, true, true)
        val outlets = setOf(outletD, outlet3F)
        // the AMO's bundle with no zone routes (nothing in reach): the section has no Astha rows and says nothing is cut
        val none = world.fresh.db.jdbi.withHandle<JsonObject?, Exception> { h -> BundleProgrammes.section(h, amoReach, emptyList(), outlets, today, flags, 1) }
        assertNotNull(none)
        assertEquals(0, none["astha_targets"]!!.jsonArray.size)
        assertEquals("false", none["astha_truncated"]!!.toString())
        // more rows than MAX_ASTHA_ROWS on one new route of the zone: the cap holds and the month is named
        with(world) {
            val first = today.withDayOfMonth(1)
            exec("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask, sequence_no) VALUES ('AMO-ASTHA-CAP', 'Cap route', $mirZone, 'sr', 'daily', 127, 99)")
            val cap = one("SELECT id FROM app.route WHERE code = 'AMO-ASTHA-CAP'")
            val n = BundleProgrammes.MAX_ASTHA_ROWS + 50
            exec(
                """
                INSERT INTO app.outlet (code, name, owner_name, address, zone_id, route_id, cluster_id, channel, geo_class, lat, lng, location_basis, location_confirmed, location_accuracy_m, outlet_kind, price_type, visit_sequence)
                SELECT format('AAC-%s', g), format('Cap %s', g), 'Owner', 'Road', o.zone_id, $cap, o.cluster_id, o.channel, o.geo_class, o.lat, o.lng, o.location_basis, true, 8, 'retail', 'outlet', NULL
                  FROM generate_series(1, $n) g, (SELECT * FROM app.outlet WHERE id = $outletD) o
                """.trimIndent(),
            )
            exec("INSERT INTO app.programme_enrolment (programme_id, outlet_id, tier_code, valid_from) SELECT $programme, id, 'gold', DATE '${today.minusDays(30)}' FROM app.outlet WHERE route_id = $cap")
            exec("INSERT INTO app.astha_target (programme_id, month, route_id, outlet_id, brand_id, std_target, memo_target) SELECT $programme, DATE '$first', $cap, id, NULL, 0, 1 FROM app.outlet WHERE route_id = $cap")
            val capOutlets = longs("SELECT id FROM app.outlet WHERE route_id = $cap")
            val sec = world.fresh.db.jdbi.withHandle<JsonObject?, Exception> { h -> BundleProgrammes.section(h, amoReach, listOf(cap), capOutlets.toSet(), today, flags, 1) }
            assertNotNull(sec)
            assertEquals(BundleProgrammes.MAX_ASTHA_ROWS, sec["astha_targets"]!!.jsonArray.size)
            assertEquals("true", sec["astha_truncated"]!!.toString())
            assertEquals(listOf(first.toString().substring(0, 7)), sec["astha_truncated_months"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
    }
}
