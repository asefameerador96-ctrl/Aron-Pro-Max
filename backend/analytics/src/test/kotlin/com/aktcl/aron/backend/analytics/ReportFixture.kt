package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AccessTokenVerifier
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.PlatformContext
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachNode
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.platform.ScopeVersionLookup
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.backend.platform.installAronPlatform
import com.aktcl.aron.contract.Role
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.time.Instant
import java.time.LocalDate

/**
 * The seeded day (seed_day.sql, aggregated by the worker) behind the real report routes, with token-derived reach.
 * Users: 10 ANALYST (national), 11 TSO (zone 1 only), 12 AMO (zone 1), 13 ADMIN, 14 TSO (zone 2 only).
 */
abstract class ReportFixture {
    protected lateinit var fresh: FreshDb
    protected val day: LocalDate = LocalDate.parse("2026-10-04")
    protected var z1 = 0L
    protected var z2 = 0L
    protected val reaches = mutableMapOf<Long, Reach>()
    protected open val handlers: List<ReportHandler> = ReportHandlers.all
    /** Extra SQL run after the seed and before aggregation. */
    protected open val extraSql: String = ""
    /** Adds the bundle download and the check-in that make the seeded logged-in routes Successful Logins (login_extra.sql). A class that scripts its own attendance turns it off. */
    protected open val successfulLogin: Boolean = true

    /** Gives the seeded routes their download and check-in now and rebuilds the day (for a test of a class with [successfulLogin] off). */
    protected fun grantLogin() {
        fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(javaClass.classLoader.getResourceAsStream("login_extra.sql")!!.bufferedReader().readText()) } }
        AggregationWorker(fresh.db).also { w -> w.requestRebuild(day); w.runUntilIdle() }
    }
    /** Extra route groups mounted under /v1 next to the report routes. */
    protected open fun mount(r: io.ktor.server.routing.Route, clock: AronClock, reach: ReachResolver, guard: AuthGuardDeps) {}

    /**
     * V0403 seeds per-role export limits (D-REPORTS-PARITY-01). The classes written before it set their limits through [configOverrides] (the global value), so the
     * fixture closes the seeded role values and the global value decides, as it did; a class that tests the role values keeps them.
     */
    protected open val keepRoleLimits: Boolean = false

    /** Config values a test overrides on top of the registry defaults. */
    protected open val configOverrides: Map<String, JsonElement> = emptyMap()

    /** In-memory export store; tests read the files from here. */
    protected val storedExports = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    protected open val exportStore: ExportStore = object : ExportStore {
        override fun put(path: String, bytes: ByteArray) { storedExports[path] = bytes }
        override fun readUrl(path: String, expiresAt: Instant) = "https://exports.test/$path?se=$expiresAt"
    }
    protected lateinit var exports: ExportJobService
    protected val testClock = AronClock { Instant.parse("2026-10-04T12:00:00Z") }

    private val config = object : ServerConfig {
        private val d = RegistryDefaults()
        override fun value(key: String): JsonElement = configOverrides[key] ?: if (key == "cfg.api.rl.user_per_min") JsonPrimitive(5000) else d.value(key)
        override fun configVersion() = 1L
    }

    @BeforeEach
    fun fixtureSetUp() {
        fresh = FreshDb.create()
        fresh.dataSource.connection.use { c ->
            c.createStatement().use { it.execute(javaClass.classLoader.getResourceAsStream("seed_day.sql")!!.bufferedReader().readText()) }
            if (extraSql.isNotBlank()) c.createStatement().use { it.execute(extraSql) }
            if (successfulLogin) c.createStatement().use { it.execute(javaClass.classLoader.getResourceAsStream("login_extra.sql")!!.bufferedReader().readText()) }
            for (u in listOf("a1", "a2", "a4", "a5")) c.createStatement().use {
                it.execute("INSERT INTO app.domain_event (event_type, aggregate_type, aggregate_id, business_date, source_client_uuid) VALUES ('memo.created','memo','x','2026-10-04','00000000-0000-4000-8000-0000000000$u')")
            }
        }
        AggregationWorker(fresh.db).also { w -> fresh.db.jdbi.useHandle<Exception> { Aggregator.refreshDimensions(it) }; w.requestRebuild(day); w.runUntilIdle() }
        fresh.db.jdbi.useHandle<Exception> { h ->
            if (!keepRoleLimits) h.execute("UPDATE app.cfg_value SET effective_to = TIMESTAMPTZ '2026-01-02T00:00:00Z' WHERE scope_type = 'role' AND key IN ('cfg.ops.report_export_max_rows', 'cfg.pii.export_rows_per_day')")
            z1 = h.createQuery("SELECT id FROM app.zone WHERE code='Z1'").mapTo(Long::class.java).one(); z2 = h.createQuery("SELECT id FROM app.zone WHERE code='Z2'").mapTo(Long::class.java).one()
            for ((id, role) in listOf(10 to "ANALYST", 11 to "TSO", 12 to "AMO", 13 to "ADMIN", 14 to "TSO"))
                h.execute("INSERT INTO app.app_user (id, username, full_name, role, must_change_password) OVERRIDING SYSTEM VALUE VALUES ($id, 'user$id', 'User $id', '$role', false)")
        }
        reaches[10] = Reach(10, Role.ANALYST, day, true, emptySet(), emptySet(), false, emptyList())
        reaches[11] = Reach(11, Role.TSO, day, false, setOf(z1), emptySet(), false, listOf(ReachNode("zone", z1)))
        reaches[12] = Reach(12, Role.AMO, day, false, setOf(z1), emptySet(), false, listOf(ReachNode("zone", z1)))
        reaches[13] = Reach(13, Role.ADMIN, day, true, emptySet(), emptySet(), false, emptyList())
        reaches[14] = Reach(14, Role.TSO, day, false, setOf(z2), emptySet(), false, listOf(ReachNode("zone", z2)))
    }

    @AfterEach
    fun fixtureTearDown() = fresh.close()

    protected fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val clock = AronClock { Instant.parse("2026-10-04T12:00:00Z") }
        val reach = ReachResolver { uid, _, _, _ -> reaches.getValue(uid) }
        val engine = ReportEngine(fresh.db, config, clock, handlers)
        exports = ExportJobService(fresh.db, engine, reach, exportStore, clock)
        val deps = ReportDeps(fresh.db, engine, reach, TestTokens.guard(config), clock, exports, exports)
        application {
            installAronPlatform(PlatformContext(config = RegistryDefaults(), generation = { "6f1c2b0e-8d1a-4c5e-9f3a-2b7d4e6a8c10" }))
            routing { route("/v1") { reportRoutes(deps); mount(this, clock, reach, deps.guard) } }
        }
        block()
    }

    protected fun body(extra: String = "", format: String = "json", size: Int = 500) =
        """{"period":{"date":"2026-10-04"},"output":{"format":"$format","page_size":$size}$extra}"""

    protected suspend fun ApplicationTestBuilder.run(uid: Long, role: Role, key: String, json: String = body(), pii: Boolean = false): HttpResponse =
        client.post("/v1/reports/$key/query") { bearerAuth(TestTokens.web(uid, role, pii = pii)); contentType(ContentType.Application.Json); setBody(json) }

    /**
     * A page of a report with [PageSales] reads the sales of its own rows only: pages of ten, put together, must be the report that reads every sale (sorted on [salesColumn],
     * a sort that cannot be paged), cell for cell. Returns the rows in page order.
     */
    protected suspend fun ApplicationTestBuilder.pagesAreTheWholeReport(uid: Long, role: Role, key: String, from: String, to: String, salesColumn: String, extra: String = ""): List<JsonObject> {
        suspend fun get(size: Int, page: Int, sort: String = "") =
            run(uid, role, key, """{"period":{"from":"$from","to":"$to"},"output":{"format":"json","page_size":$size,"page":$page$sort}$extra}""").result()
        val whole = get(500, 1, ""","sort":[{"col":"$salesColumn","dir":"desc"}]""").rows().associateBy { it.str("outlet_code") }
        val rows = (1..(whole.size + 9) / 10).flatMap { p -> get(10, p).also { assertEquals(whole.size, it["total_rows"]!!.jsonPrimitive.content.toInt(), "$key page $p") }.rows() }
        assertEquals(get(500, 1).rows(), rows, "$key: the pages are the one large page, in order")
        assertEquals(whole.size, rows.map { it.str("outlet_code") }.toSet().size, "$key: no shop twice, none missing")
        for (r in rows) assertEquals(whole[r.str("outlet_code")], r, "$key ${r.str("outlet_code")}")
        return rows
    }

    /** [column] of [outlet] in October 2026 when only the sales of [keys] are read. */
    internal fun salesRead(handler: ReportHandler, column: String, outlet: String, keys: List<String>): Long {
        val query = Json.decodeFromString(ReportQuery.serializer(), """{"period":{"from":"2026-10-01","to":"2026-10-31"},"output":{"format":"json"}}""")
        val who = com.aktcl.aron.backend.platform.AronPrincipal(10, "user10", Role.ANALYST, 1, "aron-api", null, null, "web", emptyList(), false, emptyList(), "j", Instant.now())
        val ctx = ReportContext(query, LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31"), who, null, null, false).withPageKeys(keys)
        return fresh.db.jdbi.withHandle<Long, Exception> { h ->
            ctx.bind(h.createQuery("SELECT \"$column\" FROM (${handler.spec(ctx).sql}) r WHERE outlet_code = :o")).bind("o", outlet).mapTo(Long::class.java).one()
        }
    }

    /** Twelve more outlets N01 to N12 on route R1: with them the seed's O outlets are on the second page of ten. */
    protected fun twelveMoreOutlets() = fresh.db.jdbi.useHandle<Exception> { h ->
        h.execute("INSERT INTO app.outlet (code, name, owner_name, zone_id, route_id, cluster_id, channel) SELECT 'N' || lpad(n::text, 2, '0'), 'New ' || n, 'Owner', r.zone_id, r.id, " +
            "(SELECT id FROM app.cluster WHERE zone_id = r.zone_id), 'GT' FROM generate_series(1, 12) n JOIN app.route r ON r.code = 'R1'")
    }

    protected suspend fun HttpResponse.result(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    protected fun JsonObject.rows(): List<JsonObject> = this["rows"]!!.jsonArray.map { it.jsonObject }
    protected fun JsonObject.total(col: String): Long = this["totals"]!!.jsonObject[col]!!.jsonPrimitive.content.toDouble().toLong()
    protected fun JsonObject.str(col: String): String? = this[col]?.jsonPrimitive?.takeIf { it.content != "null" }?.content
    protected fun JsonObject.num(col: String): Double = this[col]!!.jsonPrimitive.content.toDouble()
    protected fun List<JsonObject>.by(col: String, v: String): JsonObject = single { it.str(col) == v }
}
