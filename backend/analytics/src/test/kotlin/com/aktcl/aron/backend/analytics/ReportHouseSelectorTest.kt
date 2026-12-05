package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The House level of the report geography filter (contract 1.67.0, D-PORTAL-FAM-06): `geo.house` narrows a report to the zones the
 * selected houses serve, inside the caller's reach. A house outside the reach and an id that is no house answer the same 403.
 */
class ReportHouseSelectorTest : ReportFixture() {
    private suspend fun io.ktor.client.statement.HttpResponse.okResult(): kotlinx.serialization.json.JsonObject { assertEquals(HttpStatusCode.OK, status, "the report answered ${status}"); return result() }
    private suspend fun io.ktor.client.statement.HttpResponse.problemBody(): Pair<String?, String?> =
        kotlinx.serialization.json.Json.parseToJsonElement(this.bodyAsText()).let { it.jsonObject["code"]?.jsonPrimitive?.content to it.jsonObject["detail"]?.jsonPrimitive?.content }

    private fun exec(sql: String) = fresh.db.jdbi.useHandle<Exception> { it.execute(sql); Aggregator.refreshDimensions(it); DashboardSummaries.refreshDimensions(it) }
    private fun id(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { it.createQuery(sql).mapTo(Long::class.java).one() }

    private fun houses(): Triple<Long, Long, Long> {
        for (z in listOf("Z1", "Z2")) {
            exec("INSERT INTO app.house (code, name, territory_id) SELECT 'H-$z', 'House of $z', territory_id FROM app.zone WHERE code = '$z'")
            exec("UPDATE app.zone SET house_id = (SELECT id FROM app.house WHERE code = 'H-$z') WHERE code = '$z'")
        }
        exec("INSERT INTO app.house (code, name, territory_id) SELECT 'H-EMPTY', 'House with no zone', territory_id FROM app.zone WHERE code = 'Z1'")
        return Triple(id("SELECT id FROM app.house WHERE code = 'H-Z1'"), id("SELECT id FROM app.house WHERE code = 'H-Z2'"), id("SELECT id FROM app.house WHERE code = 'H-EMPTY'"))
    }

    @Test
    fun aHouseSelectorNarrowsTheReportToTheZonesTheHouseServes() = app {
        val (h1, h2, hEmpty) = houses()
        val all = run(10, Role.ANALYST, "route-std").okResult().rows()
        val one = run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[$h1]}""")).okResult().rows()
        val two = run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[$h2]}""")).okResult().rows()
        assertTrue(one.isNotEmpty() && two.isNotEmpty(), "each house serves a zone with routes")
        assertEquals(all.size, one.size + two.size, "the two houses split the routes between them")
        assertEquals(all.toSet(), (one + two).toSet())
        assertEquals(all, run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[$h1,$h2]}""")).okResult().rows(), "both houses: everything")
        // With a zone selected too, the two narrow each other.
        assertEquals(one, run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[$h1],"zone":[$z1]}""")).okResult().rows())
        assertEquals(0, run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[$h1],"zone":[$z2]}""")).okResult().rows().size, "a house and a zone it does not serve: no rows")
        assertEquals(0, run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[$hEmpty]}""")).okResult().rows().size, "a house with no zone: 200, no rows, never everything")
    }

    @Test
    fun aHouseOutsideTheReachAndAnUnknownIdAnswerTheSameRefusal() = app {
        val (h1, h2, hEmpty) = houses()
        val own = run(11, Role.TSO, "route-std", body(""","geo":{"house":[$h1]}"""))
        assertEquals(run(11, Role.TSO, "route-std").okResult().rows(), own.okResult().rows(), "the TSO's own house reads the TSO's own zone")
        val outOfReach = run(11, Role.TSO, "route-std", body(""","geo":{"house":[$h2]}"""))
        val unknown = run(11, Role.TSO, "route-std", body(""","geo":{"house":[999999]}"""))
        val noZone = run(11, Role.TSO, "route-std", body(""","geo":{"house":[$hEmpty]}"""))
        for (r in listOf(outOfReach, unknown, noZone)) assertEquals(HttpStatusCode.Forbidden, r.status)
        assertEquals(unknown.problemBody(), outOfReach.problemBody(), "a house out of reach and an unknown id answer alike")
        assertEquals(unknown.problemBody(), noZone.problemBody())
        assertEquals(HttpStatusCode.Forbidden, run(11, Role.TSO, "route-std", body(""","geo":{"house":[$h1,$h2]}""")).status, "each selected house is checked by itself")
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.ANALYST, "route-std", body(""","geo":{"house":[999999]}""")).status, "an id that is no house is refused")
    }
}
