package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.approval.ApprovalRequestView
import com.aktcl.aron.backend.platform.approval.ApprovalSubject
import com.aktcl.aron.backend.platform.approval.PreparedSubmission
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.YearMonth
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * D-APPROVAL-CORE-01..04 (T1): the maker-checker approval engine over HTTP with a real database: policies (versioned, deadlock guard),
 * requests (idempotent, superseded, withdrawn), decisions (separation of duties, role, scope, level order, idempotent, concurrent,
 * apply rollback), and the reference subject (route x SKU target commit) in both modes. Routes asserted here: GET and PUT
 * /v1/admin/approval-policies/{subject_type}, GET /v1/admin/approval-policies, GET and POST /v1/admin/approvals,
 * GET /v1/admin/approvals/{request_id}, POST /v1/admin/approvals/{request_id}/decide and POST /v1/admin/approvals/{request_id}/withdraw.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApprovalApiTest {
    private lateinit var env: BackendAdminEnv

    /** A subject with no module behind it: the payload names zones (codes), a value, and whether apply must fail. */
    private class ThingSubject : ApprovalSubject {
        override val type = "test_thing"
        val applied = CopyOnWriteArrayList<String>()
        val rejected = CopyOnWriteArrayList<String>()
        override fun prepareSubmit(h: Handle, actor: AronPrincipal, subjectId: String, subjectVersion: Int?, body: JsonObject?) =
            PreparedSubmission(body ?: JsonObject(emptyMap()), (body?.get("value_mtk") as? JsonPrimitive)?.content?.toLongOrNull())
        override fun summarize(h: Handle, subjectId: String, payload: JsonElement?) = JsonObject(mapOf("subject" to JsonPrimitive(subjectId)))
        override fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> {
            val codes = ((payload as? JsonObject)?.get("zones") as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
            if (codes.isEmpty()) return emptySet()
            return h.createQuery("SELECT id FROM app.zone WHERE code = ANY(:c)").bindArray("c", String::class.java, codes).mapTo(Long::class.java).list().toSet()
        }
        override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {
            // A write inside the engine's transaction, so a failure after it proves the rollback.
            h.execute("INSERT INTO app.code_list_item (list_key, code, label_en) VALUES ('leave_type', ?, 'x')", "appr_" + request.subjectId.replace('-', '_'))
            if ((request.payload as? JsonObject)?.get("fail")?.jsonPrimitive?.content == "true") error("apply failed on purpose")
            applied += request.subjectId
        }
        override fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) { rejected += request.subjectId }
    }

    private val thing = ThingSubject()

    @BeforeAll fun setUp() { env = BackendAdminEnv() }
    @AfterAll fun tearDown() = env.close()

    private fun uuid() = UUID.randomUUID().toString()
    private val reasonText = "Reason long enough to pass"

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.putPolicy(type: String, body: String, token: String = env.tok("superadmin1001"), ifMatch: Int? = null): io.ktor.client.statement.HttpResponse {
        val v = ifMatch ?: sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$type", token).objA3().strA3("latest_version").toInt()
        return sendA3(HttpMethod.Put, "/v1/admin/approval-policies/$type", token, body, mapOf("If-Match" to "\"$v\""))
    }

    private fun policyBody(levels: String, extra: String = "", u: String = uuid()) = """{"request_uuid":"$u","mode":"maker_checker","levels":$levels$extra,"change_reason":"$reasonText"}"""
    private val twoLevels = """[{"roles":["TSO","DMO"]},{"roles":["SUPERADMIN","ADMIN"]}]"""
    private val oneLevel = """[{"roles":["TSO","DMO"]}]"""

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.submit(maker: String, subject: String, extraPayload: String = "", u: String = uuid(), type: String = "test_thing") =
        sendA3(HttpMethod.Post, "/v1/admin/approvals", env.tok(maker), """{"request_uuid":"$u","subject_type":"$type","subject_id":"$subject","reason":"$reasonText","payload":{"k":"v"$extraPayload}}""")

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.decide(who: String, id: String, decision: String = "approve", u: String = uuid(), comment: String? = null, ifMatch: String? = null) =
        sendA3(
            HttpMethod.Post, "/v1/admin/approvals/$id/decide", env.tok(who),
            """{"decision_uuid":"$u","decision":"$decision"${if (comment != null) ""","comment":"$comment"""" else ""}}""", if (ifMatch != null) mapOf("If-Match" to ifMatch) else emptyMap(),
        )

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.setPolicy(levels: String, extra: String = "") {
        val r = putPolicy("test_thing", policyBody(levels, extra))
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.setDirect() {
        val r = putPolicy("test_thing", """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"$reasonText"}""")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    @Test
    fun policiesAreSuperadminOnlyVersionedIdempotentAndDeadlockGuarded() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        // A registered type without a stored policy is direct at version 0; later tests leave a direct version behind.
        val all = sendA3(HttpMethod.Get, "/v1/admin/approval-policies", admin).objA3().itemsA3()
        val def = all.single { it.strA3("subject_type") == "test_thing" }
        assertEquals("direct", def.getValue("policy").strA3("mode"), "every test leaves its subject direct")
        assertTrue(all.any { it.strA3("subject_type") == "route_target_commit" })
        // Only a SUPERADMIN saves; an ADMIN with the module is refused; a TSO reads but cannot save either.
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/approval-policies/test_thing", admin, policyBody(twoLevels), mapOf("If-Match" to "\"0\"")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/approval-policies/test_thing", env.tok("tso1001"), policyBody(twoLevels), mapOf("If-Match" to "\"0\"")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/approval-policies", env.tok("sr1001")).status)
        // If-Match is required and a stale one is 412; an unknown subject type is 404.
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/approval-policies/test_thing", sup, policyBody(twoLevels)).status)
        assertEquals(HttpStatusCode.PreconditionFailed, sendA3(HttpMethod.Put, "/v1/admin/approval-policies/test_thing", sup, policyBody(twoLevels), mapOf("If-Match" to "\"5\"")).status)
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Put, "/v1/admin/approval-policies/no_such_type", sup, policyBody(twoLevels), mapOf("If-Match" to "\"0\"")).status)
        // The deadlock guard: a level only one person can decide is refused (SUPERADMIN alone is one person)...
        val dead = putPolicy("test_thing", policyBody("""[{"roles":["SUPERADMIN"]}]"""))
        assertEquals(HttpStatusCode.BadRequest, dead.status, dead.bodyAsText())
        assertEquals("approver_deadlock", dead.objA3().getValue("errors").jsonArray.first().jsonObject.strA3("code"))
        // ...unless a fallback approver is named.
        val before = env.count("SELECT count(*) FROM app.approval_policy_version WHERE subject_type = 'test_thing'")
        val withFallback = putPolicy("test_thing", policyBody("""[{"roles":["SUPERADMIN"]}]""", ""","fallback_user_id":${env.ids.getValue("admin1001")}"""))
        assertEquals(HttpStatusCode.OK, withFallback.status, withFallback.bodyAsText())
        assertEquals(before + 1, env.count("SELECT count(*) FROM app.approval_policy_version WHERE subject_type = 'test_thing'"))
        // A save is idempotent by request_uuid: the same body again is the stored version, other content under the same uuid is 409.
        val u = uuid()
        val first = putPolicy("test_thing", policyBody(twoLevels, "", u)); assertEquals(HttpStatusCode.OK, first.status, first.bodyAsText())
        val v = first.objA3().strA3("latest_version")
        val replay = sendA3(HttpMethod.Put, "/v1/admin/approval-policies/test_thing", sup, policyBody(twoLevels, "", u), mapOf("If-Match" to "\"${v.toInt() - 1}\""))
        assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText()); assertEquals("true", replay.objA3().strA3("replayed")); assertEquals(v, replay.objA3().strA3("latest_version"))
        assertEquals(HttpStatusCode.Conflict, putPolicy("test_thing", policyBody(oneLevel, "", u), ifMatch = v.toInt()).status)
        // The history keeps every version; the audit trail has one entry per saved version.
        val detail = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/test_thing", sup)
        assertEquals(v, detail.headers["ETag"]!!.trim('"')); assertEquals(minOf(v.toInt(), 20), detail.objA3().getValue("history").jsonArray.size, "newest 20 versions")
        assertEquals(v.toInt(), env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'approval_policy' AND entity_id = 'test_thing' AND action = 'put'"))
        // The effective date can be set ahead (a future version does not apply before its date) and never behind.
        assertEquals(HttpStatusCode.BadRequest, putPolicy("test_thing", policyBody(twoLevels, ""","effective_from":"2020-01-01"""")).status)
        setDirect()
    }

    @Test
    fun theDefaultIsDirectAndTheGenericSubmitCreatesNothing() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setDirect()
        val n = env.count("SELECT count(*) FROM app.approval_request")
        val r = submit("tso1001", "direct-1")
        assertEquals(HttpStatusCode.Conflict, r.status, r.bodyAsText()); assertEquals("ERR_REQUEST_STATE", r.objA3().strA3("code"))
        assertEquals(n, env.count("SELECT count(*) FROM app.approval_request"))
    }

    @Test
    fun selfApprovalIsRefusedAndTheWrongRoleOrLevelCannotDecide() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(twoLevels)
        val made = submit("tso1001", "self-1"); assertEquals(HttpStatusCode.Created, made.status, made.bodyAsText())
        val id = made.objA3().strA3("request_id")
        // The maker decides nothing, not even the level of their own role (409 separation of duties).
        val self = decide("tso1001", id); assertEquals(HttpStatusCode.Conflict, self.status); assertEquals("ERR_SEPARATION_OF_DUTIES", self.objA3().strA3("code"))
        // A role the level does not name is refused (403) although it can see the request.
        assertEquals(HttpStatusCode.Forbidden, decide("superadmin1001", id).status, "SUPERADMIN decides level 2, not level 1")
        assertEquals(HttpStatusCode.Forbidden, decide("support1001", id).status)
        assertEquals(HttpStatusCode.Forbidden, decide("sr1001", id).status)
        assertEquals(0, env.count("SELECT count(*) FROM app.approval_decision WHERE request_id = $id"))
        // A rejection needs a comment of 10 to 500 characters.
        assertEquals(HttpStatusCode.BadRequest, decide("dmo1001", id, "reject").status)
        assertEquals(HttpStatusCode.BadRequest, decide("dmo1001", id, "reject", comment = "no").status)
        // The database refuses the maker's own decision even if the service were bypassed.
        val ex = assertFailsWith<Exception> { env.exec("INSERT INTO app.approval_decision (request_id, level, decision, decision_uuid, decided_by, decider_role, business_date) VALUES ($id, 1, 'approve', '${uuid()}', ${env.ids.getValue("tso1001")}, 'TSO', current_date)") }
        assertTrue(ex.message.orEmpty().contains("maker"), ex.message)
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Post, "/v1/admin/approvals/$id/withdraw", env.tok("tso1001"), "{}").status)
        setDirect()
    }

    @Test
    fun twoLevelsDecideInOrderOnePersonSignsOnceAndTheLastApprovalApplies() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(twoLevels)
        val id = submit("admin1001", "two-1").objA3().strA3("request_id")
        assertEquals("1", sendA3(HttpMethod.Get, "/v1/admin/approvals/$id", env.tok("tso1001")).objA3().strA3("current_level"))
        val l1 = decide("tso1001", id); assertEquals(HttpStatusCode.OK, l1.status, l1.bodyAsText())
        assertEquals("pending", l1.objA3().strA3("status")); assertEquals("2", l1.objA3().strA3("current_level")); assertFalse(thing.applied.contains("two-1"))
        // The same person cannot sign again, nor can a level-1 role take level 2.
        assertEquals("ERR_SEPARATION_OF_DUTIES", decide("tso1001", id).objA3().strA3("code"))
        assertEquals(HttpStatusCode.Forbidden, decide("dmo1001", id).status)
        val l2 = decide("superadmin1001", id); assertEquals(HttpStatusCode.OK, l2.status, l2.bodyAsText())
        val done = l2.objA3()
        assertEquals("approved", done.strA3("status")); assertEquals("true", done.strA3("applied")); assertEquals(listOf("two-1"), thing.applied.filter { it == "two-1" })
        assertEquals(listOf("submitted", "approved_level", "approved_level", "applied"), done.getValue("timeline").jsonArray.map { it.jsonObject.strA3("kind") })
        assertEquals(2, env.count("SELECT count(*) FROM app.approval_decision WHERE request_id = $id"))
        // A closed request is final: nobody decides or withdraws it, and the table refuses edits.
        assertEquals("ERR_REQUEST_STATE", decide("dmo1001", id).objA3().strA3("code"))
        assertFailsWith<Exception> { env.exec("UPDATE app.approval_request SET status = 'pending' WHERE id = $id") }
        assertFailsWith<Exception> { env.exec("UPDATE app.approval_decision SET comment = 'x' WHERE request_id = $id") }
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'approval_request' AND entity_id = '$id' AND action = 'submit'"))
        assertEquals(2, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'approval_request' AND entity_id = '$id' AND action = 'approve'"))
        setDirect()
    }

    @Test
    fun valueBandsLetASmallRequestNeedOnlyTheFirstLevel() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(twoLevels, ""","value_bands":[{"up_to_mtk":1000,"levels":1}]""")
        val small = submit("admin1001", "band-small", ""","value_mtk":500""").objA3()
        assertEquals("1", small.strA3("levels_required"))
        val big = submit("admin1001", "band-big", ""","value_mtk":5000""").objA3()
        assertEquals("2", big.strA3("levels_required"))
        assertEquals("approved", decide("tso1001", small.strA3("request_id")).objA3().strA3("status"))
        assertEquals("pending", decide("tso1001", big.strA3("request_id")).objA3().strA3("status"))
        setDirect()
    }

    @Test
    fun submitAndDecideAreIdempotentByTheirUuids() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(oneLevel)
        val u = uuid()
        val a = submit("admin1001", "idem-1", "", u); val b = submit("admin1001", "idem-1", "", u)
        assertEquals(HttpStatusCode.Created, a.status); assertEquals(HttpStatusCode.Created, b.status)
        val id = a.objA3().strA3("request_id"); assertEquals(id, b.objA3().strA3("request_id"))
        assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE request_uuid = '$u'"))
        assertEquals(HttpStatusCode.Conflict, submit("admin1001", "idem-2", "", u).status, "the uuid of another request")
        assertEquals(HttpStatusCode.Conflict, submit("admin1001", "idem-1", ""","x":1""", u).status, "other content under the same uuid")
        val d = uuid()
        val one = decide("tso1001", id, u = d); val two = decide("tso1001", id, u = d)
        assertEquals(HttpStatusCode.OK, one.status, one.bodyAsText()); assertEquals(HttpStatusCode.OK, two.status, two.bodyAsText())
        assertEquals(1, env.count("SELECT count(*) FROM app.approval_decision WHERE decision_uuid = '$d'")); assertEquals(1, thing.applied.count { it == "idem-1" })
        val other = submit("admin1001", "idem-3").objA3().strA3("request_id")
        assertEquals(HttpStatusCode.Conflict, decide("tso1001", other, u = d).status, "a decision uuid is for one decision")
        setDirect()
    }

    @Test
    fun twoSimultaneousDecisionsOneWins() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(oneLevel)
        repeat(3) { n ->
            val id = submit("admin1001", "race-$n").objA3().strA3("request_id")
            val codes = coroutineScope {
                listOf("tso1001", "dmo1001").map { who -> async(Dispatchers.Default) { decide(who, id, if (who == "tso1001") "approve" else "reject", comment = "Rejected by the second checker").status } }.awaitAll()
            }
            assertEquals(1, codes.count { it == HttpStatusCode.OK }, "exactly one decision wins: $codes")
            assertTrue(codes.any { it == HttpStatusCode.Conflict }, "the other is refused: $codes")
            assertEquals(1, env.count("SELECT count(*) FROM app.approval_decision WHERE request_id = $id"))
            assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE id = $id AND status IN ('approved', 'rejected')"))
        }
        // A stale If-Match is 412, a current one passes.
        val id = submit("admin1001", "race-etag").objA3().strA3("request_id")
        assertEquals(HttpStatusCode.PreconditionFailed, decide("tso1001", id, ifMatch = "\"99\"").status)
        assertEquals(HttpStatusCode.OK, decide("tso1001", id, ifMatch = "\"1\"").status)
        setDirect()
    }

    @Test
    fun aPolicyChangeDoesNotAlterARequestAlreadyInFlight() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(twoLevels)
        val id = submit("admin1001", "flight-1").objA3().strA3("request_id")
        setDirect()
        setPolicy("""[{"roles":["WM","DMO"]}]""")
        val r = sendA3(HttpMethod.Get, "/v1/admin/approvals/$id", env.tok("superadmin1001")).objA3()
        assertEquals("2", r.strA3("levels_required")); assertEquals(listOf("TSO", "DMO"), r.getValue("policy").jsonObject.getValue("levels").jsonArray[0].jsonObject.getValue("roles").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(HttpStatusCode.OK, decide("tso1001", id).status, "the old level-1 roles still decide it")
        assertEquals("approved", decide("superadmin1001", id).objA3().strA3("status"))
        // A new request meets the new policy.
        assertEquals("1", submit("admin1001", "flight-2").objA3().strA3("levels_required"))
        setDirect()
    }

    @Test
    fun anApplyFailureRollsTheWholeDecisionBack() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(oneLevel)
        val id = submit("admin1001", "boom-1", ""","fail":"true"""").objA3().strA3("request_id")
        val r = decide("tso1001", id)
        assertEquals(HttpStatusCode.InternalServerError, r.status, r.bodyAsText())
        assertEquals(0, env.count("SELECT count(*) FROM app.approval_decision WHERE request_id = $id"), "no decision survives a failed apply")
        assertEquals(0, env.count("SELECT count(*) FROM app.code_list_item WHERE list_key = 'leave_type' AND code = 'appr_boom_1'"), "the subject's own write rolled back with it")
        assertEquals("pending", env.scalar("SELECT status FROM app.approval_request WHERE id = $id")); assertEquals(0, thing.applied.count { it == "boom-1" })
        // It can still be rejected, which calls the subject's hook.
        assertEquals("rejected", decide("dmo1001", id, "reject", comment = "Cannot apply this one, resubmit").objA3().strA3("status"))
        assertTrue(thing.rejected.contains("boom-1"))
        setDirect()
    }

    @Test
    fun withdrawSupersedeAndOnePendingRequestPerSubject() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(oneLevel)
        val a = submit("admin1001", "one-1").objA3().strA3("request_id")
        // Another maker cannot override a colleague's pending request.
        assertEquals(HttpStatusCode.Conflict, submit("superadmin1001", "one-1").status)
        // The same maker's newer request supersedes the older one.
        val b = submit("admin1001", "one-1", ""","k2":2""").objA3().strA3("request_id")
        assertTrue(a != b)
        assertEquals("superseded", sendA3(HttpMethod.Get, "/v1/admin/approvals/$a", env.tok("admin1001")).objA3().strA3("status"))
        assertEquals("ERR_REQUEST_STATE", decide("tso1001", a).objA3().strA3("code"))
        // Only the maker withdraws; a repeat answers the stored result; a decision after it is refused.
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Post, "/v1/admin/approvals/$b/withdraw", env.tok("superadmin1001"), "{}").status)
        val w = sendA3(HttpMethod.Post, "/v1/admin/approvals/$b/withdraw", env.tok("admin1001"), """{"comment":"Not needed any more"}""")
        assertEquals(HttpStatusCode.OK, w.status, w.bodyAsText()); assertEquals("withdrawn", w.objA3().strA3("status"))
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Post, "/v1/admin/approvals/$b/withdraw", env.tok("admin1001"), "{}").status)
        assertEquals("ERR_REQUEST_STATE", decide("tso1001", b).objA3().strA3("code"))
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Get, "/v1/admin/approvals/999999", env.tok("superadmin1001")).status)
        setDirect()
    }

    @Test
    fun scopeIsJudgedOnTheServerFromTheApproversReach() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(twoLevels, ""","scope_rule":true""")
        val id = submit("admin1001", "scope-1", ""","zones":["Z-MIR"]""").objA3().strA3("request_id")
        suspend fun inbox(who: String) = sendA3(HttpMethod.Get, "/v1/admin/approvals?view=inbox", env.tok(who)).objA3().itemsA3().map { it.strA3("request_id") }
        assertTrue(id in inbox("tso1001")); assertTrue(id in inbox("dmo1001"))
        assertFalse(id in inbox("tso3001"), "a TSO of another territory has no such inbox item"); assertFalse(id in inbox("dmo3001"))
        // Out of reach is the same 404 as an unknown id, for a read and a decision alike.
        for (who in listOf("tso3001", "dmo3001")) {
            assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Get, "/v1/admin/approvals/$id", env.tok(who)).status, who)
            assertEquals(HttpStatusCode.NotFound, decide(who, id).status, who)
        }
        assertEquals(0, env.count("SELECT count(*) FROM app.approval_decision WHERE request_id = $id"))
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "/v1/admin/approvals/$id", env.tok("dmo1001")).status)
        // The maker sees their own; "mine" lists it and "all" is scoped too.
        assertTrue(id in sendA3(HttpMethod.Get, "/v1/admin/approvals?view=mine", env.tok("admin1001")).objA3().itemsA3().map { it.strA3("request_id") })
        assertFalse(id in sendA3(HttpMethod.Get, "/v1/admin/approvals?view=all", env.tok("tso3001")).objA3().itemsA3().map { it.strA3("request_id") })
        assertTrue(id in sendA3(HttpMethod.Get, "/v1/admin/approvals?view=all", env.tok("dmo1001")).objA3().itemsA3().map { it.strA3("request_id") })
        // The client cannot widen it: unknown members and bad query values are 400.
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "/v1/admin/approvals?view=bogus", env.tok("tso1001")).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "/v1/admin/approvals?status=bogus", env.tok("tso1001")).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Post, "/v1/admin/approvals/$id/decide", env.tok("dmo1001"), """{"decision_uuid":"${uuid()}","decision":"approve","zone_ids":[1]}""").status)
        setDirect()
    }

    @Test
    fun reachIsEnforcedEvenWhenThePolicyLeavesScopeRuleOff() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(twoLevels)
        val id = submit("admin1001", "scope-default-1", ""","zones":["Z-MIR"]""").objA3().strA3("request_id")
        suspend fun ids(who: String, view: String) = sendA3(HttpMethod.Get, "/v1/admin/approvals?view=$view", env.tok(who)).objA3().itemsA3().map { it.strA3("request_id") }
        assertTrue(id in ids("tso1001", "inbox"))
        for (who in listOf("tso3001", "dmo3001")) {
            assertFalse(id in ids(who, "inbox"), who); assertFalse(id in ids(who, "all"), who)
            assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Get, "/v1/admin/approvals/$id", env.tok(who)).status, who)
            assertEquals(HttpStatusCode.NotFound, decide(who, id).status, who)
        }
        assertEquals(0, env.count("SELECT count(*) FROM app.approval_decision WHERE request_id = $id"))
        setDirect()
    }

    private fun monthAhead() = YearMonth.now().plusMonths(3)

    @Test
    fun theReferenceSubjectRouteTargetCommitWaitsForApprovalThenCommitsLikeToday() = env.app(approvals = true, extraSubjects = emptyList()) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        val m = monthAhead()
        val batch = uuid()
        val rows = """[{"route_code":"MIR-SR-D","sku_code":"MaxR-10S","month":"$m","qty_base":700},{"route_code":"MIR-SR-3F","sku_code":"MaxR-10S","month":"$m","qty_base":300}]"""
        val body = """{"batch_uuid":"$batch","rows":$rows,"dry_run":false,"change_reason":"$reasonText"}"""
        // Direct policy (the default): committed at once, same result as always, no request.
        val directBatch = uuid()
        val direct = sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, """{"batch_uuid":"$directBatch","rows":[{"route_code":"MIR-SR-D","sku_code":"MaxR-20S","month":"${m.plusMonths(1)}","qty_base":11}],"dry_run":false,"change_reason":"$reasonText"}""")
        assertEquals(HttpStatusCode.OK, direct.status, direct.bodyAsText()); assertEquals(setOf("batch_uuid", "rows", "replayed"), direct.objA3().keys)
        assertEquals(1, env.count("SELECT count(*) FROM app.route_monthly_target WHERE batch_uuid = '$directBatch'"))
        // Maker-checker: the same call answers pending_approval and writes no target.
        val pol = putPolicy("route_target_commit", policyBody("""[{"roles":["SUPERADMIN","DMO"]}]"""), sup); assertEquals(HttpStatusCode.OK, pol.status, pol.bodyAsText())
        val pending = sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, body)
        assertEquals(HttpStatusCode.OK, pending.status, pending.bodyAsText())
        val p = pending.objA3(); assertEquals("pending_approval", p.strA3("status")); assertEquals("2", p.strA3("rows"))
        val reqId = p.strA3("approval_request_id"); assertEquals(batch.toString(), p.strA3("approval_request_uuid"))
        assertEquals(0, env.count("SELECT count(*) FROM app.route_monthly_target WHERE batch_uuid = '$batch'")); assertEquals(0, env.count("SELECT count(*) FROM app.route_target_batch WHERE batch_uuid = '$batch'"))
        // A retry of the same PUT is the same request, not a second one.
        assertEquals(reqId, sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, body).objA3().strA3("approval_request_id"))
        assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE request_uuid = '$batch'"))
        val detail = sendA3(HttpMethod.Get, "/v1/admin/approvals/$reqId", sup).objA3()
        assertEquals("1000", detail.getValue("summary").strA3("total_qty_base")); assertEquals("2", detail.getValue("summary").strA3("routes"))
        // The maker cannot approve their own batch; a checker can, and the commit then happens in the same transaction.
        assertEquals(HttpStatusCode.Conflict, decide("admin1001", reqId).status)
        val ok = decide("superadmin1001", reqId); assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals("approved", ok.objA3().strA3("status"))
        assertEquals(2, env.count("SELECT count(*) FROM app.route_monthly_target WHERE batch_uuid = '$batch'")); assertEquals(1000, env.count("SELECT sum(qty_base) FROM app.route_monthly_target WHERE batch_uuid = '$batch'"))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT committed_by FROM app.route_target_batch WHERE batch_uuid = '$batch'"), "the maker stays the committer of record")
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'route_target' AND entity_id = '$batch' AND action = 'upload'"))
        // After the commit a replay of the PUT answers the stored commit.
        assertEquals("true", sendA3(HttpMethod.Put, "/v1/admin/route-targets", admin, body).objA3().strA3("replayed"))
        // Back to direct for the other tests.
        assertEquals(HttpStatusCode.OK, putPolicy("route_target_commit", """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"$reasonText"}""", sup).status)
    }

    @Test
    fun theStoredPolicyAndRequestRowsAreProtectedInTheDatabase() = env.app(approvals = true, extraSubjects = listOf(thing)) {
        setPolicy(oneLevel)
        val id = submit("admin1001", "db-1").objA3().strA3("request_id")
        // Content of a request never changes; policy versions are append-only; decisions cannot be deleted.
        assertFailsWith<Exception> { env.exec("UPDATE app.approval_request SET payload = '{}'::jsonb WHERE id = $id") }
        assertFailsWith<Exception> { env.exec("UPDATE app.approval_policy_version SET mode = 'direct' WHERE subject_type = 'test_thing'") }
        assertFailsWith<Exception> { env.exec("DELETE FROM app.approval_policy_version WHERE subject_type = 'test_thing'") }
        assertFailsWith<Exception> { env.exec("INSERT INTO app.approval_request (request_uuid, subject_type, subject_id, payload, payload_hash, summary, maker_user_id, maker_role, reason, policy_version, policy, levels_required, current_level, business_date) VALUES ('${uuid()}', 'test_thing', 'x', '{}', 'h', '{}', 1, 'ADMIN', '$reasonText', 1, '{}', 1, 1, current_date) ".replace("'test_thing', 'x'", "'Bad Type', 'x'")) }
        assertEquals(HttpStatusCode.OK, decide("tso1001", id).status)
        setDirect()
    }
}
