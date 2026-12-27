package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.analytics.Aggregator
import com.aktcl.aron.backend.analytics.KpiEngineService
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The explanation of an SR's KPI (D-KPI-ENGINE-08) over HTTP, through the production wiring: the TSO of the SR's zone reads it, the TSO of another territory gets the same 404 as
 * for an SR that does not exist, and a caller without a token gets 401. The figures themselves are in KpiEngineFlowTest.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KpiExplainScopeTest {
    private lateinit var world: ApiWorld
    private val month = LocalDate.parse("2026-12-01")
    private var sr = 0L

    @BeforeAll
    fun setUp() {
        world = ApiWorld(File(System.getProperty("aron.repoRoot") ?: "../.."), mirrors = listOf(ApiWorld.OTHER))
        val db = world.fresh.db
        db.jdbi.useHandle<Exception> { h -> check(h.createQuery("SELECT app.seed_kpi_engine_plan(:m)").bind("m", month).mapTo(Boolean::class.java).one()) }
        db.jdbi.useHandle<Exception> { h -> Aggregator.refreshDimensions(h) } // the worker fills the geography the scope check reads
        KpiEngineService(db, world.clock).also { it.prepare(month); it.calculate(month, month.plusDays(30)) }
        sr = db.jdbi.withHandle<Long, Exception> { h ->
            h.createQuery("SELECT min(p.user_id) FROM app.kpi_prepared_sr p JOIN app.zone z ON z.id = p.zone_id WHERE z.code = 'Z-MIR'").mapTo(Long::class.java).one()
        }
        assertTrue(sr > 0, "an SR of Z-MIR is prepared")
    }

    @AfterAll
    fun tearDown() { world.close() }

    private suspend fun HttpClient.explain(user: String, id: Long) = get("/v1/dashboards/kpi-payout/srs/$id?month=2026-12") {
        bearerAuth(world.login(this@explain, ApiWorld.Caller(user, "web", null)) ?: error("no token for $user"))
        header("X-App-Version", ApiWorld.APP_VERSION)
    }

    @Test
    fun onlyACallerWhoseReachHasTheSrReadsTheExplanation() = testApplication {
        application { aronApi(world.wiring) }
        val own = client.explain("tso1001", sr)
        assertEquals(HttpStatusCode.OK, own.status, own.bodyAsText().take(300))
        assertTrue(Json.parseToJsonElement(own.bodyAsText()).jsonObject.getValue("lines").jsonArray.isNotEmpty())
        assertEquals(HttpStatusCode.OK, client.explain("superadmin1001", sr).status)
        assertEquals(HttpStatusCode.NotFound, client.explain("lkxtso1001", sr).status, "the TSO of another territory")
        assertEquals(HttpStatusCode.NotFound, client.explain("tso1001", 999_999_999L).status, "an SR that does not exist")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/dashboards/kpi-payout/srs/$sr?month=2026-12").status)
    }
}
