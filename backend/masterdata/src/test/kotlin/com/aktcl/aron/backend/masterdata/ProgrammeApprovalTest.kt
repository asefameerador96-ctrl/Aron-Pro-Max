package com.aktcl.aron.backend.masterdata

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * D-PROGRAMME-RULES-02 (T1): programme activation and gift catalogue changes through the approval engine, over HTTP with a real database.
 * Routes asserted: POST /v1/admin/programmes, PATCH /v1/admin/programmes/{id}, POST /v1/admin/programmes/{id}/status, POST /v1/admin/gifts,
 * PATCH /v1/admin/gifts/{id}, GET /v1/admin/gifts/{id}, PUT /v1/admin/approval-policies/{subject_type}, POST /v1/admin/approvals/{request_id}/decide.
 * The default (direct) policy keeps every write exactly as it was: that part is asserted first, with the old role rules.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProgrammeApprovalTest {
    private lateinit var env: BackendAdminEnv

    @BeforeAll fun setUp() { env = BackendAdminEnv() }
    @AfterAll fun tearDown() = env.close()

    private val why = "Reason long enough to pass"
    private fun uuid() = UUID.randomUUID().toString()
    private val dhaka = ZoneId.of("Asia/Dhaka")
    private val from: String get() = LocalDate.now(dhaka).plusDays(1).toString()   // wall-clock-ok: a test fixture date, the programme must start ahead of today
    private val to: String get() = LocalDate.now(dhaka).plusDays(30).toString()   // wall-clock-ok: a test fixture date
    private var seq = 0
    private fun code() = "ap_" + System.nanoTime().toString(36) + (seq++)

    private fun programmeBody(code: String = code(), u: String = uuid()) =
        """{"request_uuid":"$u","kind":"astha","code":"$code","name_en":"Programme $code","active_from":"$from","active_to":"$to","tiers":[],"qualifying":[],"scope":[],"change_reason":"$why"}"""

    private fun giftBody(programme: Long, code: String = code(), u: String = uuid(), cost: Int = 200) =
        """{"request_uuid":"$u","programme_id":$programme,"code":"$code","name_en":"Gift $code","points_cost":$cost,"tier_codes":[],"change_reason":"$why"}"""

    private suspend fun ApplicationTestBuilder.createProgramme(): Long {
        val r = sendA3(HttpMethod.Post, "/v1/admin/programmes", env.tok("superadmin1001"), programmeBody())
        assertEquals(HttpStatusCode.Created, r.status, r.bodyAsText())
        return r.objA3().strA3("programme_id").toLong()
    }

    private suspend fun ApplicationTestBuilder.etagOf(path: String, token: String): String = sendA3(HttpMethod.Get, path, token).headers["ETag"]!!

    private suspend fun ApplicationTestBuilder.putPolicy(type: String, mode: String) {
        val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$type", env.tok("superadmin1001")).objA3().strA3("latest_version").toInt()
        val body = if (mode == "direct") """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"$why"}"""
        else """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":[{"roles":["ADMIN","SUPERADMIN"]}],"change_reason":"$why"}"""
        val r = sendA3(HttpMethod.Put, "/v1/admin/approval-policies/$type", env.tok("superadmin1001"), body, mapOf("If-Match" to "\"$v\""))
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.status(token: String, id: Long, to: String, u: String = uuid()): HttpResponse =
        sendA3(HttpMethod.Post, "/v1/admin/programmes/$id/status", token, """{"request_uuid":"$u","to_status":"$to","reason":"$why"}""")

    private suspend fun ApplicationTestBuilder.decide(who: String, requestId: String, decision: String = "approve", comment: String? = null): HttpResponse =
        sendA3(HttpMethod.Post, "/v1/admin/approvals/$requestId/decide", env.tok(who), """{"decision_uuid":"${uuid()}","decision":"$decision"${if (comment != null) ""","comment":"$comment"""" else ""}}""")

    private fun programmeStatus(id: Long) = env.scalar("SELECT status FROM app.programme WHERE id = $id")!!

    @Test
    fun activationIsUnchangedWhileThePolicyIsDirectAndWaitsForApprovalWhenItIsMakerChecker() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        // Default (direct): an ADMIN is still refused, a SUPERADMIN activates at once (200, as before).
        val a = createProgramme()
        assertEquals(HttpStatusCode.Forbidden, status(admin, a, "active").status)
        val direct = status(sup, a, "active")
        assertEquals(HttpStatusCode.OK, direct.status, direct.bodyAsText()); assertEquals("active", direct.objA3().strA3("status"))
        assertEquals(0, env.count("SELECT count(*) FROM app.approval_request WHERE subject_type = 'programme_activation' AND subject_id = '$a'"), "a direct policy records no request")

        // Maker-checker: the ADMIN (maker) asks, nothing changes yet.
        putPolicy("programme_activation", "maker_checker")
        val b = createProgramme()
        val u = uuid()
        val asked = status(admin, b, "active", u)
        assertEquals(HttpStatusCode.Accepted, asked.status, asked.bodyAsText())
        val body = asked.objA3()
        assertEquals("pending_approval", body.strA3("status")); assertEquals("false", body.strA3("replayed"))
        val reqId = body.strA3("approval_request_id")
        assertEquals("draft", programmeStatus(b), "the programme stays a draft until approved")
        // The same request_uuid again is the same request (replayed), not a second one.
        val again = status(admin, b, "active", u)
        assertEquals(HttpStatusCode.Accepted, again.status); assertEquals("true", again.objA3().strA3("replayed")); assertEquals(reqId, again.objA3().strA3("approval_request_id"))
        assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE subject_type = 'programme_activation' AND subject_id = '$b'"))
        // The same uuid for a different move is a conflict.
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/programmes/$b/status", admin, """{"request_uuid":"$u","to_status":"active","reason":"$why but different"}""").status)
        // Separation of duties: the maker cannot approve their own request; a TSO (no reach over it) cannot even see it.
        assertEquals(HttpStatusCode.Conflict, decide("admin1001", reqId).status)
        assertEquals(HttpStatusCode.NotFound, decide("tso1001", reqId).status, "a request outside the caller view does not exist for them")
        assertEquals("draft", programmeStatus(b))
        // The checker approves: the programme is active, the journal names the maker, the audit names the approver and the request.
        val ok = decide("superadmin1001", reqId)
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals("active", programmeStatus(b))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT actor::text FROM app.programme_status_change WHERE programme_id = $b AND to_status = 'active'"))
        assertEquals(env.ids.getValue("superadmin1001").toString(), env.scalar("SELECT actor_user_id::text FROM app.audit_log WHERE entity = 'programme' AND entity_id = '$b' AND action = 'activate'"))
        // A retry of the original call after approval returns the programme (the stored first result), and records nothing more.
        val replay = status(admin, b, "active", u)
        assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText()); assertEquals("active", replay.objA3().strA3("status"))
        assertEquals(1, env.count("SELECT count(*) FROM app.programme_status_change WHERE programme_id = $b AND to_status = 'active'"))
        // Ending is not part of the subject: it stays a plain write.
        assertEquals(HttpStatusCode.OK, status(admin, b, "inactive").status)
        putPolicy("programme_activation", "direct")
    }

    @Test
    fun aDraftEditedAfterTheRequestCannotBeApprovedAndARejectionLeavesItADraft() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        putPolicy("programme_activation", "maker_checker")
        // Edited after the request: the approval is refused 409 and the programme stays a draft.
        val p = createProgramme()
        val reqId = status(admin, p, "active").also { assertEquals(HttpStatusCode.Accepted, it.status) }.objA3().strA3("approval_request_id")
        val tag = etagOf("/v1/admin/programmes/$p", sup)
        val patch = sendA3(HttpMethod.Patch, "/v1/admin/programmes/$p", sup, """{"request_uuid":"${uuid()}","name_en":"Renamed after the request","change_reason":"$why"}""", mapOf("If-Match" to tag))
        assertEquals(HttpStatusCode.OK, patch.status, patch.bodyAsText())
        val refused = decide("superadmin1001", reqId)
        assertEquals(HttpStatusCode.Conflict, refused.status, refused.bodyAsText())
        assertEquals("draft", programmeStatus(p))
        // Asking again supersedes the stale request and the new one can be approved.
        val second = status(admin, p, "active")
        assertEquals(HttpStatusCode.Accepted, second.status, second.bodyAsText())
        assertEquals("superseded", env.scalar("SELECT status FROM app.approval_request WHERE id = $reqId"))
        // A rejection (comment required) leaves the programme a draft.
        assertEquals(HttpStatusCode.OK, decide("superadmin1001", second.objA3().strA3("approval_request_id"), "reject", "Not this quarter, thank you").status)
        assertEquals("draft", programmeStatus(p))
        assertEquals(0, env.count("SELECT count(*) FROM app.programme_status_change WHERE programme_id = $p"))
        putPolicy("programme_activation", "direct")
    }

    @Test
    fun theGiftCatalogueIsSuperadminOnlyWhileDirectAndMakerCheckerWhenConfigured() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        val prog = createProgramme()
        // Direct (default): SUPERADMIN creates (201), an ADMIN is refused (403): the old rule.
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Post, "/v1/admin/gifts", admin, giftBody(prog)).status)
        val direct = sendA3(HttpMethod.Post, "/v1/admin/gifts", sup, giftBody(prog))
        assertEquals(HttpStatusCode.Created, direct.status, direct.bodyAsText())
        assertEquals(0, env.count("SELECT count(*) FROM app.approval_request WHERE subject_type = 'gift_change'"))

        putPolicy("gift_change", "maker_checker")
        // Create: the ADMIN asks (202), no gift row yet; the same uuid replays the same request.
        val gcode = code(); val u = uuid()
        val asked = sendA3(HttpMethod.Post, "/v1/admin/gifts", admin, giftBody(prog, gcode, u))
        assertEquals(HttpStatusCode.Accepted, asked.status, asked.bodyAsText())
        val reqId = asked.objA3().strA3("approval_request_id")
        assertEquals(0, env.count("SELECT count(*) FROM app.gift WHERE programme_id = $prog AND code = '$gcode'"))
        val replay = sendA3(HttpMethod.Post, "/v1/admin/gifts", admin, giftBody(prog, gcode, u))
        assertEquals(HttpStatusCode.Accepted, replay.status); assertEquals("true", replay.objA3().strA3("replayed"))
        // Another body under the same uuid is a conflict; a duplicate code is refused up front (409), not left to fail at approval.
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/gifts", admin, giftBody(prog, gcode, u, cost = 999)).status)
        // The maker cannot approve; the checker does: the gift exists with the maker in the journal and the approver in the audit.
        assertEquals(HttpStatusCode.Conflict, decide("admin1001", reqId).status)
        val ok = decide("superadmin1001", reqId)
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        val gid = env.scalar("SELECT id FROM app.gift WHERE programme_id = $prog AND code = '$gcode'")!!.toLong()
        assertEquals("200", env.scalar("SELECT points_cost::text FROM app.gift WHERE id = $gid"))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT actor::text FROM app.gift_change WHERE gift_id = $gid"))
        assertEquals(env.ids.getValue("superadmin1001").toString(), env.scalar("SELECT actor_user_id::text FROM app.audit_log WHERE entity = 'gift' AND entity_id = '$gid' AND action = 'create'"))
        // The retried call after approval is the stored first result (201 with the gift).
        val after = sendA3(HttpMethod.Post, "/v1/admin/gifts", admin, giftBody(prog, gcode, u))
        assertEquals(HttpStatusCode.Created, after.status, after.bodyAsText()); assertEquals(gid.toString(), after.objA3().strA3("gift_id"))
        assertEquals(1, env.count("SELECT count(*) FROM app.gift WHERE programme_id = $prog AND code = '$gcode'"))
        // A duplicate code of an existing gift is refused when asked.
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/gifts", admin, giftBody(prog, gcode)).status)

        // Update (points cost): 202 for exactly this version, the gift keeps its cost until approved.
        val tag = etagOf("/v1/admin/gifts/$gid", sup)
        val upd = sendA3(HttpMethod.Patch, "/v1/admin/gifts/$gid", admin, """{"request_uuid":"${uuid()}","points_cost":350,"change_reason":"$why"}""", mapOf("If-Match" to tag))
        assertEquals(HttpStatusCode.Accepted, upd.status, upd.bodyAsText())
        assertEquals("200", env.scalar("SELECT points_cost::text FROM app.gift WHERE id = $gid"))
        assertEquals(HttpStatusCode.OK, decide("superadmin1001", upd.objA3().strA3("approval_request_id")).status)
        assertEquals("350", env.scalar("SELECT points_cost::text FROM app.gift WHERE id = $gid"))
        // A stale If-Match is refused up front (412).
        assertEquals(HttpStatusCode.PreconditionFailed, sendA3(HttpMethod.Patch, "/v1/admin/gifts/$gid", admin, """{"request_uuid":"${uuid()}","points_cost":360,"change_reason":"$why"}""", mapOf("If-Match" to tag)).status)

        // A gift changed after the request makes the approval a 409 and leaves the gift as the later change made it.
        val tag2 = etagOf("/v1/admin/gifts/$gid", sup)
        val pending = sendA3(HttpMethod.Patch, "/v1/admin/gifts/$gid", admin, """{"request_uuid":"${uuid()}","points_cost":400,"change_reason":"$why"}""", mapOf("If-Match" to tag2))
        assertEquals(HttpStatusCode.Accepted, pending.status, pending.bodyAsText())
        putPolicy("gift_change", "direct")
        val direct2 = sendA3(HttpMethod.Patch, "/v1/admin/gifts/$gid", sup, """{"request_uuid":"${uuid()}","name_en":"Changed meanwhile","change_reason":"$why"}""", mapOf("If-Match" to tag2))
        assertEquals(HttpStatusCode.OK, direct2.status, direct2.bodyAsText())
        val stale = decide("superadmin1001", pending.objA3().strA3("approval_request_id"))
        assertEquals(HttpStatusCode.Conflict, stale.status, stale.bodyAsText())
        assertEquals("350", env.scalar("SELECT points_cost::text FROM app.gift WHERE id = $gid"))
        assertTrue(stale.bodyAsText().isNotEmpty())
    }

    @Test
    fun theWritesAreBoundToTheirRolesAndTheApprovalsToThePolicy() = env.app(approvals = true) {
        val prog = createProgramme()
        // Roles that never write programmes stay refused whatever the policy.
        putPolicy("programme_activation", "maker_checker"); putPolicy("gift_change", "maker_checker")
        for (who in listOf("tso1001", "dmo1001", "sr1001")) {
            assertEquals(HttpStatusCode.Forbidden, status(env.tok(who), prog, "active").status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Post, "/v1/admin/gifts", env.tok(who), giftBody(prog)).status, who)
        }
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Post, "/v1/admin/gifts", null, giftBody(prog)).status)
        // An unknown programme is 404 and a bad body 400, as before (the policy changes neither).
        assertEquals(HttpStatusCode.NotFound, status(env.tok("admin1001"), 987654321L, "active").status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Post, "/v1/admin/programmes/$prog/status", env.tok("admin1001"), """{"request_uuid":"nope","to_status":"active","reason":"$why"}""").status)
        // The two subject types are listed with their policy, direct until configured.
        putPolicy("programme_activation", "direct"); putPolicy("gift_change", "direct")
        val all = sendA3(HttpMethod.Get, "/v1/admin/approval-policies", env.tok("admin1001")).objA3().itemsA3().associateBy { it.strA3("subject_type") }
        assertEquals("direct", all.getValue("programme_activation").getValue("policy").jsonObject.strA3("mode"))
        assertEquals("direct", all.getValue("gift_change").getValue("policy").jsonObject.strA3("mode"))
    }

    /** A programme or gift decision is national: a DMO (or WM, TSO) named in the policy never sees or decides it, even with scope_rule off (the subjects report every zone). */
    @Test
    fun aNonNationalApproverNamedInThePolicyNeitherSeesNorDecidesAProgrammeOrGiftRequest() = env.app(approvals = true) {
        val admin = env.tok("admin1001")
        for (type in listOf("programme_activation", "gift_change")) {
            val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$type", env.tok("superadmin1001")).objA3().strA3("latest_version").toInt()
            val r = sendA3(HttpMethod.Put, "/v1/admin/approval-policies/$type", env.tok("superadmin1001"),
                """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":[{"roles":["DMO","SUPERADMIN"]}],"scope_rule":false,"change_reason":"$why"}""", mapOf("If-Match" to "\"$v\""))
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        }
        val prog = createProgramme()
        val asked = status(admin, prog, "active")
        assertEquals(HttpStatusCode.Accepted, asked.status, asked.bodyAsText())
        val reqA = asked.objA3().strA3("approval_request_id")
        assertEquals(HttpStatusCode.NotFound, decide("dmo1001", reqA).status, "a DMO does not see a national programme request")
        assertEquals("draft", programmeStatus(prog))
        // the gift subject reports the same zones (no gift_change request is recorded here: requests are append-only and another test asserts a direct policy records none)
        val zones = env.db.jdbi.withHandle<Set<Long>, Exception> { h -> GiftChangeSubject().scopeZones(h, "1", null) }
        assertTrue(zones.isNotEmpty() && zones.size == env.count("SELECT count(*) FROM app.zone"), "a gift change concerns every zone, so only a national reach covers it")
        assertEquals(zones, env.db.jdbi.withHandle<Set<Long>, Exception> { h -> ProgrammeActivationSubject().scopeZones(h, "1", null) })
        assertEquals(HttpStatusCode.OK, decide("superadmin1001", reqA).status)
        assertEquals("active", programmeStatus(prog))
        putPolicy("programme_activation", "direct"); putPolicy("gift_change", "direct")
    }
}
