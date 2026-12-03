package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.auth.PasswordHasher
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.Settings
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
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
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Reconcile row 25 (verify only, D-WEBPORTAL-01): a TSO's `PUT /v1/admin/sales-plans/{zone_id}` reaches the SR's bundle as
 * `routes[].sales_plan_sku_ids` (BundleService), which the phone's SalesPlanFilter (lane sr-app-day-flow, D-SR-DAYFLOW-08) honours.
 * Through the production wiring, on the same fixed Sunday as BundleAcceptanceTest.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SalesPlanBundleTest {
    private lateinit var fresh: FreshDb
    private lateinit var wiring: Wiring
    private val password = "throwaway-" + System.nanoTime()
    private val devPhone = "00000000-0000-4000-8000-000000000001"
    private val clock = AronClock { Instant.parse("2027-01-03T02:00:00Z") }

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c ->
            seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } }
        }
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.createUpdate("UPDATE app.app_user SET password_hash = :h WHERE pilot").bind("h", PasswordHasher().hash(password)).execute()
            h.execute(
                "INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT max(config_version) + 1, 'change', (SELECT id FROM app.app_user WHERE username = 'aron.system'), 'test min version' FROM app.cfg_version",
            )
            h.execute(
                "INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, reason) SELECT 'cfg.release.min_version_code', 'global', 0, '{\"sr\": 5, \"amo\": 1, \"tso\": 1}'::jsonb, TIMESTAMPTZ '${ApiWorld.CFG_FROM}', max(config_version), 'test' FROM app.cfg_version",
            )
            h.execute("INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, reason) SELECT 'cfg.auth.mfa_required_roles', 'global', 0, '[]'::jsonb, '2026-01-01T00:00:00Z', max(config_version), 'test' FROM app.cfg_version")
        }
        val key = File.createTempFile("aron-jwt", ".pem").apply {
            deleteOnExit()
            val k = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().private
            writeText("-----BEGIN " + "PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(k.encoded) + "\n-----END PRIVATE KEY-----\n")
        }
        wiring = Wiring.production(Settings.load(mapOf("ARON_ROLE" to "api", "ARON_DB_URL" to fresh.url, "ARON_JWT_SIGNING_KEY_FILE" to key.absolutePath)), clock)
    }

    @AfterAll
    fun tearDown() { wiring.database?.close(); fresh.close() }

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun ids(sql: String): List<Long> = fresh.db.jdbi.withHandle<List<Long>, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).list() }

    private suspend fun HttpClient.login(user: String, client: String): String {
        val extra = if (client == "app_sr") ""","device_uuid":"$devPhone"""" else ""
        val r = post("/v1/auth/login") {
            contentType(ContentType.Application.Json); header("X-App-Version", "1.0.9+9")
            setBody("""{"username":"$user","password":"$password","client":"$client"$extra}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return json(r.bodyAsText())["access_token"]!!.jsonPrimitive.content
    }

    private suspend fun HttpClient.planIds(srToken: String): Set<List<Long>> {
        val r = get("/v1/sync/bundle") { bearerAuth(srToken); header("X-Device-Id", devPhone); header("X-App-Version", "1.0.9+9"); header(HttpHeaders.AcceptEncoding, "gzip") }
        assertEquals(HttpStatusCode.OK, r.status)
        val b = json(GZIPInputStream(r.bodyAsBytes().inputStream()).readBytes().toString(Charsets.UTF_8))
        return b["routes"]!!.jsonArray.map { rt -> rt.jsonObject["sales_plan_sku_ids"]!!.jsonArray.map { it.jsonPrimitive.content.toLong() }.sorted() }.toSet()
    }

    @Test
    fun aPlanSavedByTheTsoReachesTheBundleOfTheZonesSr() = testApplication {
        application { aronApi(wiring) }
        val zone = ids("SELECT id FROM app.zone WHERE code = 'Z-MIR'").single()
        val skus = ids("SELECT id FROM app.sku WHERE status = 'active' ORDER BY id LIMIT 2")
        val before = client.planIds(client.login("sr1001", "app_sr"))
        assert(before.single().size > 2) { "the seed plan lists every priced SKU" }
        val tso = client.login("tso1001", "web")
        val put = client.put("/v1/admin/sales-plans/$zone") {
            bearerAuth(tso); contentType(ContentType.Application.Json)
            setBody("""{"valid_from":"2027-01-03","sku_ids":[${skus.joinToString(",")}],"change_reason":"Only two SKUs sell in this zone"}""")
        }
        assertEquals(HttpStatusCode.OK, put.status, put.bodyAsText())
        // The bundle is rebuilt on the next download (a new ETag is not needed: the content changed) and carries exactly the ticked SKUs.
        assertEquals(setOf(skus.sorted()), client.planIds(client.login("sr1001", "app_sr")))
    }
}
