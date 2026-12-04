package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.audience.AudienceMeasures
import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Lane audience-rules (contract 1.57.0): the audience admin over HTTP with a real database. Routes asserted here: GET /v1/admin/audience-measures, GET /v1/admin/audiences,
 * POST /v1/admin/audiences/preview, GET and PUT /v1/admin/audiences/{key}, GET /v1/admin/audiences/{key}/versions/{version}/members: the role matrix, the whitelist of the tree,
 * If-Match, idempotency by request_uuid, the reads of a version with its frozen run, the timeout mapping and the approval flow.
 */
class AdminAudiencesTest {
    private lateinit var env: BackendAdminEnv

    // One database per test: the tests write immutable versions and set an approval policy.
    @BeforeEach fun setUp() { env = BackendAdminEnv() }
    @AfterEach fun tearDown() = env.close()

    private fun uuid() = UUID.randomUUID().toString()
    private val reasonText = "Reason long enough to pass"
    private fun brand() = env.scalar("SELECT min(id) FROM app.product_node WHERE level = 'brand'")!!.toLong()

    private fun leaf(id: Long = brand(), measure: String = "brand_qty", mode: String = "every_month", threshold: Int = 1) = """{"measure":"$measure","ids":[$id],"mode":"$mode","threshold":$threshold}"""
    private fun tree(vararg leaves: String = arrayOf(leaf())) = """{"op":"all","items":[${leaves.joinToString(",")}]}"""
    private fun body(u: String = uuid(), labelEn: String = "Loyal buyers", tree: String = tree(), lookback: Int = 3, extra: String = "") =
        """{"request_uuid":"$u","label_en":"$labelEn","label_bn":"বিশ্বস্ত ক্রেতা","tree":$tree,"lookback_months":$lookback,"change_reason":"$reasonText"$extra}"""

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.put(key: String, json: String, who: String = "admin1001", ifMatch: Int = 0) =
        sendA3(HttpMethod.Put, "/v1/admin/audiences/$key", env.tok(who), json, mapOf("If-Match" to "\"$ifMatch\""))

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.expect(status: HttpStatusCode, key: String, json: String, ifMatch: Int = 0, field: String? = null, code: String? = null) {
        val r = put(key, json, ifMatch = ifMatch)
        val text = r.bodyAsText()
        assertEquals(status, r.status, text)
        if (field != null) {
            val errors = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject["errors"]?.jsonArray.orEmpty().map { it.jsonObject }
            assertTrue(errors.any { it.strA3("pointer") == field && (code == null || it.strA3("code") == code) }, "expected $field/$code in $text")
        }
    }

    @Test
    fun onlyAdminAndSuperadminReachTheAudienceScreens() = env.app {
        val preview = """{"tree":${tree()},"lookback_months":1}"""
        // The geography-scoped and field roles are refused on every route: the members and their volumes are national data and are not reach-filtered.
        val refused = listOf("support1001", "tso1001", "dmo1001", "sr1001", "amo1001").map { it to env.tok(it) } + ("wing manager" to TestTokens.web(env.ids.getValue("dmo1001"), Role.WM))
        for ((who, token) in refused) {
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/audience-measures", token).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/audiences", token).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Post, "/v1/admin/audiences/preview", token, preview).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/audiences/va_roles", token).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/audiences/va_roles", token, body(), mapOf("If-Match" to "\"0\"")).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/audiences/va_roles/versions/1/members", token).status, who)
        }
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Get, "/v1/admin/audiences", null).status)
        assertEquals(0, env.count("SELECT count(*) FROM app.audience_def"))
        for (who in listOf("admin1001", "superadmin1001")) {
            assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "/v1/admin/audiences", env.tok(who)).status, who)
            val p = sendA3(HttpMethod.Post, "/v1/admin/audiences/preview", env.tok(who), preview)
            assertEquals(HttpStatusCode.OK, p.status, p.bodyAsText())
        }
        // The catalogue is the fixed whitelist the form offers.
        val cat = sendA3(HttpMethod.Get, "/v1/admin/audience-measures", env.tok("admin1001")).objA3()
        assertEquals(AudienceMeasures.CATALOGUE.map { it.code }, cat.getValue("measures").jsonArray.map { it.strA3("code") })
        assertEquals("4", cat.strA3("max_leaves")); assertEquals("6", cat.strA3("max_lookback_months"))
    }

    @Test
    fun aVersionIsWrittenOnceWithIfMatchReplayAndTheWhitelistAndIsReadWithItsFrozenRun() = env.app {
        val admin = env.tok("admin1001")
        // Shape and whitelist: nothing is written by a refused request.
        expect(HttpStatusCode.BadRequest, "Bad-Key", body())
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/audiences/va_im", admin, body()).status, "If-Match is required")
        expect(HttpStatusCode.BadRequest, "va_a", body(extra = ""","sql":"1=1""""), field = "body.sql", code = "unknown_member")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree(leaf(measure = "sql_expression"))), field = "body.tree.items[0].measure", code = "unknown_measure")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree(leaf(mode = "average"))), field = "body.tree.items[0].mode", code = "unsupported_mode")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree(leaf(threshold = 0))), field = "body.tree.items[0].threshold", code = "invalid_value")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree().replace("\"all\"", "\"any\"")), field = "body.tree.op", code = "unsupported_op")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree(leaf(), leaf(), leaf(), leaf(), leaf())), field = "body.tree.items", code = "length")
        expect(HttpStatusCode.BadRequest, "va_a", body(lookback = 7), field = "body.lookback_months", code = "out_of_range")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree(leaf(id = 987_654_321L))), field = "body.tree.items[0].ids", code = "unknown_brand")
        expect(HttpStatusCode.BadRequest, "va_a", body(tree = tree(leaf(id = 987_654_321L, measure = "sku_qty"))), field = "body.tree.items[0].ids", code = "unknown_sku")
        expect(HttpStatusCode.PreconditionFailed, "va_a", body(), ifMatch = 3)
        assertEquals(0, env.count("SELECT count(*) FROM app.audience_def"))

        // Create: version 1, audited; the run is the worker's, so there is none yet.
        val u = uuid(); val json = body(u = u)
        val r = put("va_a", json)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val made = r.objA3()
        assertEquals("committed", made.strA3("status")); assertEquals("false", made.strA3("replayed")); assertEquals("1", made.strA3("version"))
        val v1 = made.strA3("audience_version_id").toLong()
        // A retry is the same answer and writes nothing; other content under the same uuid is refused; a stale base is 412.
        val again = put("va_a", json).objA3()
        assertEquals("true", again.strA3("replayed")); assertEquals(v1, again.strA3("audience_version_id").toLong())
        expect(HttpStatusCode.Conflict, "va_a", body(u = u, lookback = 2))
        expect(HttpStatusCode.PreconditionFailed, "va_a", body())
        val second = put("va_a", body(labelEn = "Loyal buyers, six months", lookback = 6), ifMatch = 1).objA3()
        assertEquals("2", second.strA3("version"))
        assertEquals(2, env.count("SELECT count(*) FROM app.audience_def_version v JOIN app.audience_def d ON d.id = v.audience_def_id WHERE d.def_key = 'va_a'"))
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'audience_def' AND entity_id = 'va_a' AND action = 'create'"))
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'audience_def' AND entity_id = 'va_a' AND action = 'revise'"))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT created_by FROM app.audience_def_version WHERE id = $v1"))

        // Reads: the detail carries every version, newest first, and the ETag; the list carries the latest version, or the one version_id names.
        val one = sendA3(HttpMethod.Get, "/v1/admin/audiences/va_a", admin)
        assertEquals("\"2\"", one.headers["ETag"])
        val versions = one.objA3().getValue("versions").jsonArray.map { it.jsonObject }
        assertEquals(listOf("2", "1"), versions.map { it.strA3("version") }); assertTrue(versions.all { it["run"] is JsonNull })
        val item = sendA3(HttpMethod.Get, "/v1/admin/audiences", admin).objA3().itemsA3().single()
        assertEquals("va_a", item.strA3("key")); assertEquals("2", item.strA3("latest_version")); assertEquals("6", item.getValue("version").strA3("lookback_months"))
        assertEquals("1", sendA3(HttpMethod.Get, "/v1/admin/audiences?version_id=$v1", admin).objA3().itemsA3().single().getValue("version").strA3("version"))
        assertTrue(sendA3(HttpMethod.Get, "/v1/admin/audiences?version_id=987654321", admin).objA3().itemsA3().isEmpty())
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Get, "/v1/admin/audiences/no_such_audience", admin).status)

        // Members: an empty page before the run; the frozen outlets with their evidence after it; an unknown version is 404.
        assertTrue(sendA3(HttpMethod.Get, "/v1/admin/audiences/va_a/versions/1/members", admin).objA3().itemsA3().isEmpty())
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Get, "/v1/admin/audiences/va_a/versions/9/members", admin).status)
        val outlet = env.scalar("SELECT min(id) FROM app.outlet")!!.toLong()
        env.exec(
            "INSERT INTO app.audience_run (audience_version_id, as_of_month, window_from, window_to, status, member_count, evaluated_outlets, members_sha256) " +
                "SELECT $v1, m, CAST(m - interval '3 months' AS date), m, 'complete', 1, 1, sha256(''::bytea) FROM (SELECT CAST(date_trunc('month', now()) AS date) AS m) x",
        )
        env.exec("INSERT INTO app.audience_member (run_id, outlet_id, evidence) SELECT id, $outlet, '{\"n\":3,\"leaves\":[{\"i\":0,\"months\":[5,6,7],\"total\":18}]}'::jsonb FROM app.audience_run WHERE audience_version_id = $v1")
        val member = sendA3(HttpMethod.Get, "/v1/admin/audiences/va_a/versions/1/members", admin).objA3().itemsA3().single()
        assertEquals(outlet, member.strA3("outlet_id").toLong()); assertEquals("18", member.getValue("evidence").jsonObject.getValue("leaves").jsonArray.single().strA3("total"))
        val run = sendA3(HttpMethod.Get, "/v1/admin/audiences/va_a", admin).objA3().getValue("versions").jsonArray.map { it.jsonObject }.single { it.strA3("version") == "1" }.getValue("run")
        assertEquals("complete", run.strA3("status")); assertEquals("1", run.strA3("member_count")); assertTrue(run.strA3("as_of_month").endsWith("-01"))

        // Preview: read-only, nothing stored, the same whitelist.
        val p = sendA3(HttpMethod.Post, "/v1/admin/audiences/preview", admin, """{"tree":${tree()},"lookback_months":2}""").objA3()
        assertEquals("0", p.strA3("member_count")); assertTrue(p.strA3("evaluated_outlets").toInt() > 0); assertTrue(p.strA3("as_of_month").endsWith("-01")); assertTrue(p.getValue("sample").jsonArray.isEmpty())
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Post, "/v1/admin/audiences/preview", admin, """{"tree":${tree()},"lookback_months":2,"label_en":"x"}""").status)
        assertEquals(2, env.count("SELECT count(*) FROM app.audience_def_version"))
    }

    @Test
    fun aCancelledEvaluationIsAFieldErrorAndEveryOtherFailurePassesThrough() {
        val p = assertFailsWith<ApiProblem> { audienceTimed<Unit> { throw RuntimeException("wrapped", java.sql.SQLException("canceling statement due to statement timeout", "57014")) } }
        assertEquals(listOf("body.tree" to "preview_timeout"), p.errors.map { it.pointer to it.code })
        assertFailsWith<IllegalStateException> { audienceTimed<Unit> { throw IllegalStateException("other") } }
        assertEquals(7, audienceTimed { 7 })
    }

    @Test
    fun underAMakerCheckerPolicyTheVersionWaitsForTheCheckerAndIsWrittenByTheFinalApproval() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        val v0 = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$AUDIENCE_SUBJECT", sup).objA3().strA3("latest_version").toInt()
        val pol = sendA3(
            HttpMethod.Put, "/v1/admin/approval-policies/$AUDIENCE_SUBJECT", sup,
            """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":[{"roles":["SUPERADMIN","DMO"]}],"change_reason":"$reasonText"}""", mapOf("If-Match" to "\"$v0\""),
        )
        assertEquals(HttpStatusCode.OK, pol.status, pol.bodyAsText())
        val u = uuid(); val json = body(u = u)
        val r = put("va_appr", json)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val o = r.objA3()
        assertEquals("pending_approval", o.strA3("status")); assertTrue(o["version"] is JsonNull); assertTrue(o["audience_version_id"] is JsonNull)
        val reqId = o.strA3("approval_request_id")
        assertEquals(0, env.count("SELECT count(*) FROM app.audience_def WHERE def_key = 'va_appr'"), "nothing is written before the final approval")
        // A retry is the same request; the detail carries the summary the checker reads; the maker cannot decide their own request.
        assertEquals(reqId, put("va_appr", json).objA3().strA3("approval_request_id")); assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE request_uuid = '$u'"))
        val summary = sendA3(HttpMethod.Get, "/v1/admin/approvals/$reqId", sup).objA3().getValue("summary")
        assertEquals("1", summary.strA3("leaf_count")); assertEquals("3", summary.strA3("lookback_months")); assertEquals("0", summary.strA3("member_count_at_submit"))
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/approvals/$reqId/decide", admin, """{"decision_uuid":"${uuid()}","decision":"approve"}""").status)
        // The checker approves: the version is written in the same transaction, attributed to the maker and linked to the request.
        val ok = sendA3(HttpMethod.Post, "/v1/admin/approvals/$reqId/decide", sup, """{"decision_uuid":"${uuid()}","decision":"approve"}""")
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText()); assertEquals("approved", ok.objA3().strA3("status"))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT v.created_by FROM app.audience_def_version v JOIN app.audience_def d ON d.id = v.audience_def_id WHERE d.def_key = 'va_appr'"))
        assertEquals(reqId, env.scalar("SELECT v.approval_request_id FROM app.audience_def_version v JOIN app.audience_def d ON d.id = v.audience_def_id WHERE d.def_key = 'va_appr'"))
        // After the commit a replay of the same PUT answers the stored version, not a second one.
        val replay = put("va_appr", json).objA3()
        assertEquals("committed", replay.strA3("status")); assertEquals("true", replay.strA3("replayed")); assertEquals("1", replay.strA3("version"))
        assertEquals(1, env.count("SELECT count(*) FROM app.audience_def_version"))
    }
}
