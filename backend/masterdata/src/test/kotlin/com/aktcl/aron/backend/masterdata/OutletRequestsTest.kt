package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.contract.Role
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * F-API-055 (BC-84): outlet change requests through their life cycle on the seeded database. Reach (an SR sees only
 * its own; another territory gets 404), the role of each step, separation of duties, idempotent repeats by state, and
 * the approval applied to the outlet master (new outlet with a code and a confirmed pin, close, a large move that only
 * the TSO approves).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OutletRequestsTest {
    private lateinit var env: AdminEnv

    @BeforeAll fun setUp() { env = AdminEnv() }
    @AfterAll fun tearDown() = env.close()

    private fun t(user: String, role: Role) = env.token(user, role)
    private val sr get() = t("sr1001", Role.SR)
    private val amo get() = t("amo1001", Role.AMO)
    private val tso get() = t("tso1001", Role.TSO)
    private val dmo get() = t("dmo1001", Role.DMO)
    private val admin get() = t("admin1001", Role.ADMIN)

    private fun id(sql: String) = env.sql(sql)!!.toLong()
    private val route get() = id("SELECT id FROM app.route WHERE code = 'MIR-SR-D'")
    private val cluster get() = id("SELECT cluster_id FROM app.outlet WHERE route_id = $route ORDER BY id LIMIT 1")
    private val sub get() = id("SELECT id FROM app.sub_channel WHERE code = 'GT-TEA'")

    /** An app request as ingest stores it (outlet_change_request record of sr1001). */
    private fun appRequest(type: String, outletId: Long?, proposed: String, ageDays: Int = 0, mock: Boolean = false): UUID {
        val u = UUID.randomUUID()
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            h.createUpdate(
                """
                INSERT INTO app.outlet_change_request (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, request_type, outlet_id, proposed, fix_status, fix_lat, fix_lng, fix_accuracy_m, fix_is_mock)
                VALUES (:u, :u, current_date, (SELECT id FROM app.app_user WHERE username = 'sr1001'), :r, now() - make_interval(days => :age), 1, :t, :o, CAST(:p AS jsonb), 'ok', 23.81, 90.41, 12, :mock)
                """.trimIndent(),
            ).bind("age", ageDays).bind("mock", mock).bind("u", u).bind("r", route).bind("t", type).bind("o", outletId).bind("p", proposed).execute()
        }
        return u
    }

    @Test
    fun aNewOutletRequestIsVerifiedThenApprovedIntoTheMasterOnce() = env.app {
        val u = appRequest("new", null, """{"name":"Request Store","owner_name":"Rahim Uddin","contact_number":"01712345679","cluster_id":$cluster,"sub_channel_id":$sub,"lat":23.8111,"lng":90.4111}""")
        val list = sendA1(HttpMethod.Get, "/outlet-requests?status=pending", amo).objA1().itemsA1()
        assertTrue(list.any { it.strA1("request_uuid") == u.toString() }, "the AMO of the zone sees it")
        assertTrue(sendA1(HttpMethod.Get, "/outlet-requests", t("sr2001", Role.SR)).objA1().itemsA1().isEmpty(), "another SR sees none")
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Get, "/outlet-requests/$u", t("tso2001", Role.TSO)).status, "another territory: 404")

        val approve = """{"change_reason":"Verified on site by the AMO"}"""
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, approve).code(), "pending cannot be approved")
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", sr, """{"sub_channel_id":$sub}""").status)
        val v = sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub,"geo_class":"Urban","note":"Seen open"}""")
        assertEquals(HttpStatusCode.OK, v.status, v.objA1().toString())
        assertEquals("verified", v.objA1().strA1("status")); assertEquals("web", v.objA1().strA1("verified_via"))
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub}""").status, "a repeat by the verifier is the same answer")
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", amo, approve).status, "the AMO does not approve")

        val a = sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, approve)
        assertEquals(HttpStatusCode.OK, a.status, a.objA1().toString())
        val outlet = a.objA1().lng("resulting_outlet_id")
        assertEquals("approved", a.objA1().strA1("status"))
        val code = env.sql("SELECT code FROM app.outlet WHERE id = $outlet")!!
        val zoneCode = env.sql("SELECT z.code FROM app.zone z JOIN app.outlet o ON o.zone_id = z.id WHERE o.id = $outlet")!!.replace(Regex("[^0-9A-Za-z]"), "-")
        assertTrue(Regex("^${Regex.escape(zoneCode)}-[0-9]{3,}$").matches(code), "F-ADM-037 code rule, got $code")
        // The next code of the zone follows the highest taken suffix, and an approved outlet never changes its code.
        val zoneId = env.sql("SELECT zone_id FROM app.outlet WHERE id = $outlet")!!.toLong()
        val nextCode = env.db.fresh.db.jdbi.inTransaction<String, Exception> { h -> nextOutletCode(h, zoneId) }
        assertEquals((code.substringAfterLast('-').toInt() + 1).toString().padStart(3, '0'), nextCode.substringAfterLast('-'))
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Patch, "/admin/outlets/$outlet", env.token("admin1001", Role.ADMIN), """{"code":"OTHER-1"}""", ifMatch = env.sql("SELECT version FROM app.outlet WHERE id = $outlet")!!).status)
        assertEquals(code, env.sql("SELECT code FROM app.outlet WHERE id = $outlet"))
        assertEquals("true|$route|Urban", env.sql("SELECT location_confirmed || '|' || route_id || '|' || geo_class FROM app.outlet WHERE id = $outlet"))
        assertEquals(listOf("requested", "verified", "approved"), a.objA1().arr("events").map { (it as kotlinx.serialization.json.JsonObject).strA1("event") })
        assertEquals(1, env.audit("outlet", outlet, "create"))
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, approve).status, "a repeat by the approver")
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", admin, approve).code(), "decided: another approver gets 409")
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", dmo, """{"reason":"Changed my mind about it"}""").code())
        assertEquals(1L, env.count("SELECT count(*) FROM app.outlet WHERE name = 'Request Store'"), "applied once")
    }

    @Test
    fun aWebCloseRequestIsIdempotentByUuidAndRejectedWithAReason() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id DESC LIMIT 1")
        val u = UUID.randomUUID()
        val body = """{"request_uuid":"$u","request_type":"close","outlet_id":$outlet,"proposed":{"close_reason_code":"shop_shut"}}"""
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests", amo, body).status, "TSO and DMO raise web requests")
        val c = sendA1(HttpMethod.Post, "/outlet-requests", tso, body)
        assertEquals(HttpStatusCode.Created, c.status, c.objA1().toString())
        assertEquals(HttpStatusCode.Created, sendA1(HttpMethod.Post, "/outlet-requests", tso, body).status, "the same uuid again: the stored request")
        assertEquals(1L, env.count("SELECT count(*) FROM app.outlet_change_request WHERE client_uuid = '$u'"))
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests", tso, body.replace("\"close\"", "\"cluster\"").replace("\"close_reason_code\":\"shop_shut\"", "\"cluster_id\":$cluster")).code())
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Post, "/outlet-requests", tso, body.replace("$u", UUID.randomUUID().toString()).replace("close_reason_code", "nid")).status)
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests", t("tso2001", Role.TSO), body.replace("$u", UUID.randomUUID().toString())).status, "outlet outside reach")

        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub}""").objA1().strA1("status"))
        assertEquals("ERR_SEPARATION_OF_DUTIES", sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", tso, """{"change_reason":"Closing as asked by me"}""").code(), "the requester cannot decide")
        val r = sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", dmo, """{"reason":"The shop is open again"}""")
        assertEquals("rejected", r.objA1().strA1("status")); assertEquals("The shop is open again", r.objA1().strA1("rejection_reason"))
        assertEquals("active", env.sql("SELECT status FROM app.outlet WHERE id = $outlet"), "a rejected close changes nothing")
    }

    /** Replay first: the TSO's retry of its own web request answers it after the outlet moved out of the TSO's reach (not 404). */
    @Test
    fun aWebRequestReplayAnswersAfterTheOutletLeavesTheReach() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id DESC OFFSET 1 LIMIT 1")
        val u = UUID.randomUUID()
        val body = """{"request_uuid":"$u","request_type":"info","outlet_id":$outlet,"proposed":{"name":"Renamed Store"}}"""
        val c = sendA1(HttpMethod.Post, "/outlet-requests", tso, body)
        assertEquals(HttpStatusCode.Created, c.status, c.objA1().toString())
        val home = env.sql("SELECT zone_id FROM app.outlet WHERE id = $outlet")!!
        env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET zone_id = (SELECT id FROM app.zone WHERE code <> 'Z-MIR' ORDER BY id LIMIT 1) WHERE id = $outlet") }
        try {
            val r = sendA1(HttpMethod.Post, "/outlet-requests", tso, body)
            assertEquals(HttpStatusCode.Created, r.status, r.objA1().toString())
            assertEquals(u.toString(), r.objA1().strA1("request_uuid"))
            assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests", tso, body.replace("$u", UUID.randomUUID().toString())).status, "a new request there is refused")
        } finally {
            env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET zone_id = $home WHERE id = $outlet") }
        }
    }

    /**
     * Reconcile rows 53, 68, 93 (D-WEBPORTAL-10, supersedes D-111): the TSO of the territory verifies and decides new, close and info requests, a location
     * update is verified by the AMO and approved by the TSO at any distance, Reject is only on a verified request, and the requester never decides.
     */
    @Test
    fun theTsoVerifiesAndDecidesInOwnTerritoryAndLocationNeedsAmoThenTso() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id LIMIT 1 OFFSET 3")
        val other = t("tso2001", Role.TSO)
        val u = appRequest("close", outlet, """{"close_reason_code":"shop_shut"}""")
        val verify = """{"sub_channel_id":$sub}"""
        // Out of the territory: 404 on every step, nothing moves.
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", other, verify).status)
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", other, """{"change_reason":"Not my territory at all"}""").status)
        assertEquals("pending", env.sql("SELECT status FROM app.outlet_change_request WHERE client_uuid = '$u'"))
        // Reject (and Approve) are only on a verified request: from pending both are 409, even for the TSO and the DMO.
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", tso, """{"reason":"Reject straight from pending"}""").code())
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", dmo, """{"reason":"Reject straight from pending"}""").code())
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", tso, """{"change_reason":"Approve straight from pending"}""").code())
        // The AMO can no longer reject at all (it verifies); the TSO verifies in own territory, a repeat is the same answer, and the same TSO decides.
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", amo, """{"reason":"The AMO does not decide"}""").status)
        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", tso, verify).objA1().strA1("status"))
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", tso, verify).status)
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", other, """{"reason":"Not my territory at all"}""").status)
        val r = sendA1(HttpMethod.Post, "/outlet-requests/$u/reject", tso, """{"reason":"The shop is still trading"}""")
        assertEquals("rejected", r.objA1().strA1("status"), r.objA1().toString())
        assertEquals("active", env.sql("SELECT status FROM app.outlet WHERE id = $outlet"))
        // The same TSO verifies and approves an info request in one go; a verifier who is not the TSO still cannot decide what it verified.
        val u2 = appRequest("info", outlet, """{"owner_name":"Karim Mia"}""")
        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u2/verify", tso, verify).objA1().strA1("status"))
        val a = sendA1(HttpMethod.Post, "/outlet-requests/$u2/approve", tso, """{"change_reason":"Owner confirmed on the call"}""")
        assertEquals(HttpStatusCode.OK, a.status, a.objA1().toString())
        assertEquals("Karim Mia", env.sql("SELECT owner_name FROM app.outlet WHERE id = $outlet"))
        // The AMO verifies but never decides; outside the TSO's own two roles the verifier cannot decide either (an admin who verified).
        val u3 = appRequest("info", outlet, """{"owner_name":"Rahim Mia"}""")
        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u3/verify", amo, verify).objA1().strA1("status"))
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u3/approve", amo, """{"change_reason":"The AMO approving its own check"}""").status)
        val u3b = appRequest("info", outlet, """{"owner_name":"Rahim Mia"}""")
        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u3b/verify", admin, verify).objA1().strA1("status"))
        assertEquals("ERR_SEPARATION_OF_DUTIES", sendA1(HttpMethod.Post, "/outlet-requests/$u3b/approve", admin, """{"change_reason":"An admin approving its own check"}""").code())
        // A base location update: the TSO cannot verify it (the AMO does), the DMO cannot approve it, the TSO approves even a small move.
        env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET lat = 23.8100, lng = 90.4100 WHERE id = $outlet") }
        val u4 = appRequest("location", outlet, """{"lat":23.81003,"lng":90.41003}""")
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u4/verify", tso, verify).status)
        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u4/verify", amo, verify).objA1().strA1("status"))
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u4/approve", dmo, """{"change_reason":"The DMO does not approve a base"}""").status)
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u4/reject", dmo, """{"reason":"The DMO does not decide a base"}""").status)
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Post, "/outlet-requests/$u4/approve", other, """{"change_reason":"Not my territory at all"}""").status)
        assertEquals(true, sendA1(HttpMethod.Get, "/outlet-requests/$u4", tso).objA1().getValue("requires_tso").toString().toBoolean(), "every location request needs the TSO")
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/outlet-requests/$u4/approve", tso, """{"change_reason":"Base moved by three metres"}""").status)
    }

    @Test
    fun aLargeMoveOfAConfirmedPinIsApprovedByTheTsoAndTheVerifierCannotDecide() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' AND location_confirmed ORDER BY id LIMIT 1")
        env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET lat = 23.8055, lng = 90.4100 WHERE id = $outlet") }
        // about 500 m north, at the request's own fix: above the TSO alert (300 m), within the Update Base move cap (1000 m)
        val u = appRequest("location", outlet, """{"lat":23.8100,"lng":90.4100}""")
        val v = sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub}""").objA1()
        assertEquals(true, v.getValue("requires_tso").toString().toBoolean()); assertTrue(v.getValue("moved_m").toString().toDouble() in 300.0..1000.0)
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, """{"change_reason":"Pin moved after a visit"}""").status)
        val a = sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", tso, """{"change_reason":"Pin moved after a visit"}""")
        assertEquals(HttpStatusCode.OK, a.status, a.objA1().toString())
        assertEquals("23.81|true", env.sql("SELECT lat || '|' || location_confirmed FROM app.outlet WHERE id = $outlet"))

        // An admin who verified a request cannot also approve it.
        val u2 = appRequest("cluster", outlet, """{"cluster_id":$cluster}""")
        assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u2/verify", admin, """{"sub_channel_id":$sub}""").objA1().strA1("status"))
        assertEquals("ERR_SEPARATION_OF_DUTIES", sendA1(HttpMethod.Post, "/outlet-requests/$u2/approve", admin, """{"change_reason":"Approving my own check"}""").code())
        assertNotNull(sendA1(HttpMethod.Get, "/outlet-requests/$u2", sr).objA1().strA1("request_uuid"), "the requester reads its own request")
    }

    /** docs/requests/android-amo-update-base-server-guards.md: the server enforces the Update Base limits when a location change is approved. */
    @Test
    fun updateBaseLimitsAreEnforcedOnApproval() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id DESC LIMIT 1")
        env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET lat = 23.8095, lng = 90.4100, location_confirmed = false WHERE id = $outlet") }
        suspend fun tryApprove(u: UUID): io.ktor.client.statement.HttpResponse {
            assertEquals("verified", sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub}""").objA1().strA1("status"))
            // D-WEBPORTAL-10: a base location update is approved by the TSO of the territory (the DMO no longer approves it).
            return sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", tso, """{"change_reason":"Update Base checked on site"}""")
        }
        suspend fun guardOf(u: UUID): String {
            val r = tryApprove(u)
            assertEquals(HttpStatusCode.Conflict, r.status, r.objA1().toString())
            return r.objA1()["context"]!!.let { it as kotlinx.serialization.json.JsonObject }.strA1("guard")!!
        }
        // A mocked request fix never moves the outlet.
        assertEquals("mocked_fix", guardOf(appRequest("location", outlet, """{"lat":23.8100,"lng":90.4100}""", mock = true)))
        // The chosen point about 220 m from where the AMO stood (limit 100 m).
        assertEquals("update_base_distance", guardOf(appRequest("location", outlet, """{"lat":23.8120,"lng":90.4100}""")))
        // A move of about 1.5 km from the stored point (limit 1000 m), the point at the fix.
        env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET lat = 23.7965 WHERE id = $outlet") }
        assertEquals("update_base_move", guardOf(appRequest("location", outlet, """{"lat":23.8100,"lng":90.4100}""")))
        env.db.fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.outlet SET lat = 23.8095 WHERE id = $outlet") }
        assertEquals("23.8095", env.sql("SELECT lat FROM app.outlet WHERE id = $outlet"))                   // nothing above moved it
        // Within every limit: applied once; a second change of the same outlet in the month is refused.
        val ok = tryApprove(appRequest("location", outlet, """{"lat":23.8100,"lng":90.4100}"""))
        assertEquals(HttpStatusCode.OK, ok.status, ok.objA1().toString())
        assertEquals("23.81", env.sql("SELECT lat FROM app.outlet WHERE id = $outlet"))
        assertEquals("update_base_monthly_cap", guardOf(appRequest("location", outlet, """{"lat":23.8101,"lng":90.4100}""")))
    }

    @Test
    fun approvingACloseClosesTheOutletOnceAndThePhoneNumberNeedsThePiiClaim() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id DESC OFFSET 1 LIMIT 1")
        val u = UUID.randomUUID()
        assertEquals(HttpStatusCode.Created, sendA1(HttpMethod.Post, "/outlet-requests", tso, """{"request_uuid":"$u","request_type":"close","outlet_id":$outlet,"proposed":{"close_reason_code":"owner_moved"}}""").status)
        sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub}""")
        val approve = """{"change_reason":"The owner moved away last week"}"""
        val a = sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, approve)
        assertEquals(HttpStatusCode.OK, a.status, a.objA1().toString())
        assertEquals("closed|true", env.sql("SELECT status || '|' || (closed_at IS NOT NULL) FROM app.outlet WHERE id = $outlet"))
        assertEquals(outlet, a.objA1().lng("resulting_outlet_id"))
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, approve).status)
        assertEquals(1, env.audit("outlet", outlet, "update"), "applied once")

        // An info request with a phone number: the requester and a pii reader see it, an AMO without the claim does not.
        val other = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id LIMIT 1")
        val u2 = UUID.randomUUID()
        assertEquals(HttpStatusCode.Created, sendA1(HttpMethod.Post, "/outlet-requests", tso, """{"request_uuid":"$u2","request_type":"info","outlet_id":$other,"proposed":{"owner_name":"New Owner","contact_number":"01812345678"}}""").status)
        assertEquals(null, sendA1(HttpMethod.Get, "/outlet-requests/$u2", amo).objA1().getValue("proposed").let { (it as kotlinx.serialization.json.JsonObject).strA1("contact_number") })
        assertEquals("01812345678", sendA1(HttpMethod.Get, "/outlet-requests/$u2", tso).objA1().getValue("proposed").let { (it as kotlinx.serialization.json.JsonObject).strA1("contact_number") })
        assertEquals("01812345678", sendA1(HttpMethod.Get, "/outlet-requests/$u2", env.token("amo1001", Role.AMO, pii = true)).objA1().getValue("proposed").let { (it as kotlinx.serialization.json.JsonObject).strA1("contact_number") })
        assertEquals("ERR_CONFLICT", sendA1(HttpMethod.Post, "/outlet-requests", tso, """{"request_uuid":"$u2","request_type":"info","outlet_id":$other,"proposed":{"owner_name":"Another Owner"}}""").code(), "same uuid, other content")
    }

    /** N-044: an approved cluster request moves the outlet, writes placement history, and yesterday's memo keeps its cluster. */
    @Test
    fun anApprovedClusterRequestLeavesYesterdaysMemoInTheOldCluster() = env.app {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route AND status = 'active' ORDER BY id OFFSET 2 LIMIT 1")
        val old = id("SELECT cluster_id FROM app.outlet WHERE id = $outlet")
        val target = id("SELECT c.id FROM app.cluster c JOIN app.outlet o ON o.zone_id = c.zone_id WHERE o.id = $outlet AND c.id <> $old ORDER BY c.id LIMIT 1")
        val memo = UUID.randomUUID()
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            h.createUpdate(
                """
                INSERT INTO app.memo (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, visit_client_uuid, outlet_id, memo_no,
                                      memo_kind, committed_at, price_list_date, price_type, gross_mtk, offer_discount_mtk, drp_discount_mtk, qc_deduction_mtk, round_adj_mtk,
                                      net_mtk, paid_mtk, due_mtk, is_credit, line_count, discount_line_count, qc_line_count, status)
                SELECT :m, :m, :d, u.id, :r, now() - interval '1 day', 1, gen_random_uuid(), :o, 'sr1001-' || to_char(:d, 'YYMMDD') || '-901',
                       'zero_sale', now() - interval '1 day', :d, 'outlet', 0, 0, 0, 0, 0, 0, 0, 0, false, 0, 0, 0, 'active'
                  FROM app.app_user u WHERE u.username = 'sr1001'
                """.trimIndent(),
            ).bind("m", memo).bind("d", env.today.minusDays(1)).bind("r", route).bind("o", outlet).execute()
        }
        assertEquals(old, id("SELECT cluster_id FROM app.memo WHERE client_uuid = '$memo'"), "the memo froze its cluster at capture")

        val u = appRequest("cluster", outlet, """{"cluster_id":$target}""")
        sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub}""")
        val a = sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, """{"change_reason":"The outlet belongs to the next cluster"}""")
        assertEquals(HttpStatusCode.OK, a.status, a.objA1().toString())
        assertEquals(target, id("SELECT cluster_id FROM app.outlet WHERE id = $outlet"), "the outlet's current cluster changed")
        assertEquals("$target", env.sql("SELECT cluster_id::text FROM app.outlet_placement_history WHERE outlet_id = $outlet AND valid_to IS NULL"), "a new open history row")
        assertEquals(old, id("SELECT cluster_id FROM app.memo WHERE client_uuid = '$memo'"), "yesterday's memo stays in the old cluster")
    }

    @Test
    fun theAmoAppVerificationRecordMovesAPendingRequestOnce() {
        val u = appRequest("cluster", id("SELECT id FROM app.outlet WHERE route_id = $route ORDER BY id LIMIT 1"), """{"cluster_id":$cluster}""")
        fun rec(user: String, decision: String) = com.aktcl.aron.backend.platform.IngestRecord(
            "outlet_request_verification", UUID.randomUUID().toString(), java.time.LocalDate.now(), // wall-clock-ok: the date is not read by the handler
            kotlinx.serialization.json.buildJsonObject { put("captured_at", kotlinx.serialization.json.JsonPrimitive("2027-01-03T04:00:00.000Z")) },
            kotlinx.serialization.json.buildJsonObject { put("request_uuid", kotlinx.serialization.json.JsonPrimitive(u.toString())); put("decision", kotlinx.serialization.json.JsonPrimitive(decision)) },
            env.db.ids.getValue(user), Role.AMO, 1, UUID.randomUUID().toString(), java.time.Instant.parse("2027-01-03T04:00:00Z"),
        )
        val hd = OutletRequestVerificationHandler()
        fun status() = env.sql("SELECT status || '|' || coalesce(verified_by::text, '-') FROM app.outlet_change_request WHERE client_uuid = '$u'")
        env.db.fresh.db.jdbi.useHandle<Exception> { h -> hd.afterStored(h, rec("sr1001", "verified"), null) }
        assertEquals("pending|-", status(), "the requester cannot verify its own request")
        env.db.fresh.db.jdbi.useHandle<Exception> { h -> hd.afterStored(h, rec("amo1001", "verified"), null) }
        assertEquals("verified|${env.db.ids.getValue("amo1001")}", status())
        env.db.fresh.db.jdbi.useHandle<Exception> { h -> hd.afterStored(h, rec("amo1001", "discarded"), null) }
        assertEquals("verified|${env.db.ids.getValue("amo1001")}", status(), "only a pending request moves")

        // BC-84: an AMO whose reach does not hold the request's zone is quarantined scope_out_of_reach.
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.app_user (username, full_name, role, locale, home_zone_id, pilot, must_change_password) SELECT 'amo2001', 'Other AMO', 'AMO', 'bn', z.id, true, false FROM app.zone z WHERE z.code = 'Z-OTHER'")
            h.execute("INSERT INTO app.user_scope (user_id, node_type, node_id, valid_from) SELECT u.id, 'zone', z.id, DATE '2026-01-01' FROM app.app_user u, app.zone z WHERE u.username = 'amo2001' AND z.code = 'Z-OTHER'")
        }
        val geo = GeoRepository(env.db.fresh.db)
        val scoped = OutletRequestVerificationHandler(SqlReachResolver(env.db.fresh.db, geo))
        fun recOf(user: String) = rec("amo1001", "verified").copy(userId = env.db.fresh.db.jdbi.withHandle<Long, Exception> { h ->
            h.createQuery("SELECT id FROM app.app_user WHERE username = :u").bind("u", user).mapTo(Long::class.java).one()
        }, businessDate = java.time.LocalDate.parse("2027-01-03"))
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            assertEquals(com.aktcl.aron.contract.RecordOutcomeCode.SCOPE_OUT_OF_REACH, scoped.check(h, recOf("amo2001"))?.code)
            assertEquals(null, scoped.check(h, recOf("amo1001")), "the zone's AMO is in reach")
        }
    }

    /** BC-84: pending and verified requests lapse 30 days after capture, once, with a `lapsed` event; decided ones never. */
    @Test
    fun undecidedRequestsLapseAfterThirtyDays() {
        val outlet = id("SELECT id FROM app.outlet WHERE route_id = $route ORDER BY id LIMIT 1")
        val old = appRequest("close", outlet, """{"close_reason_code":"shop_closed"}""", ageDays = 31)
        val oldVerified = appRequest("close", outlet, """{"close_reason_code":"shop_closed"}""", ageDays = 31)
        val oldDecided = appRequest("close", outlet, """{"close_reason_code":"shop_closed"}""", ageDays = 31)
        val young = appRequest("close", outlet, """{"close_reason_code":"shop_closed"}""", ageDays = 29)
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("UPDATE app.outlet_change_request SET status = 'verified' WHERE client_uuid = '$oldVerified'")
            h.execute("UPDATE app.outlet_change_request SET status = 'discarded' WHERE client_uuid = '$oldDecided'")
        }
        val job = OutletRequestLapseJob(env.db.fresh.db)
        assertTrue(job.runOnce() >= 2)
        fun st(u: UUID) = env.sql("SELECT status FROM app.outlet_change_request WHERE client_uuid = '$u'")
        assertEquals(listOf("lapsed", "lapsed", "discarded", "pending"), listOf(st(old), st(oldVerified), st(oldDecided), st(young)))
        assertEquals(0, job.runOnce(), "idempotent")
        assertEquals("1", env.sql("SELECT count(*) FROM app.outlet_request_event WHERE request_uuid = '$old' AND event = 'lapsed' AND via = 'job'"))
    }

    /**
     * BC-84: another AMO's offline `verified` record that reached an already verified request stays stored but is no
     * step of the trail, and its classification never overrides the real verifier's at approval.
     */
    @Test
    fun aNoOpVerificationIsNotInTheTrailAndDoesNotClassify() = env.app {
        val u = appRequest("new", null, """{"name":"Noop Store","owner_name":"Karim Mia","contact_number":"01712345670","cluster_id":$cluster,"sub_channel_id":$sub,"lat":23.8112,"lng":90.4112}""")
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/outlet-requests/$u/verify", amo, """{"sub_channel_id":$sub,"geo_class":"Urban"}""").status)
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("INSERT INTO app.app_user (username, full_name, role, locale, pilot, must_change_password) SELECT 'amo3003', 'Late AMO', 'AMO', 'bn', true, false WHERE NOT EXISTS (SELECT 1 FROM app.app_user WHERE username = 'amo3003')")
            h.execute(
                "INSERT INTO app.outlet_request_event (client_uuid, family_uuid, config_version, request_uuid, event, actor_user_id, via, business_date, at, geo_class) " +
                    "SELECT g, g, 1, CAST('$u' AS uuid), 'verified', id, 'device', current_date, now() + interval '1 minute', 'Rural' FROM app.app_user, gen_random_uuid() g WHERE username = 'amo3003'",
            )
        }
        val trail = sendA1(HttpMethod.Get, "/outlet-requests/$u", dmo).objA1().arr("events").map { (it as kotlinx.serialization.json.JsonObject).strA1("event") }
        assertEquals(listOf("requested", "verified"), trail, "the late no-op verification is not a step")
        val a = sendA1(HttpMethod.Post, "/outlet-requests/$u/approve", dmo, """{"change_reason":"Verified on site by the AMO"}""")
        assertEquals(HttpStatusCode.OK, a.status, a.objA1().toString())
        assertEquals("Urban", env.sql("SELECT geo_class FROM app.outlet WHERE id = ${a.objA1().lng("resulting_outlet_id")}"), "the real verifier's class")
    }

    /** BC-84: request_fix is the contract GeoFix rebuilt from the request's own app.geo_fix row; radio needs pii or the requester. */
    @Test
    fun theRequestFixIsRebuiltFromItsGeoFixRow() = env.app {
        val u = appRequest("new", null, """{"name":"Fix Store","cluster_id":$cluster,"sub_channel_id":$sub,"lat":23.8111,"lng":90.4111}""")
        suspend fun fixOf(token: String) = sendA1(HttpMethod.Get, "/outlet-requests/$u", token).objA1()["request_fix"] ?: kotlinx.serialization.json.JsonNull
        assertEquals(kotlinx.serialization.json.JsonNull, fixOf(amo), "no geo_fix row: null")
        env.db.fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute(
                """
                INSERT INTO app.geo_fix (business_date, source_type, source_client_uuid, slot, user_id, route_id, captured_at, purpose, fix_status, lat, lng, accuracy_m,
                    provider, fix_time, fix_age_ms, request_priority, is_mock, reused, refresh_count, gnss, radio, device_owner, dev_options_enabled, adb_enabled, auto_time_enabled, mock_app_present)
                SELECT business_date, 'outlet_change_request', client_uuid, 'fix', user_id, route_id, captured_at, 'outlet_capture', 'ok', 23.81, 90.41, 12.5,
                    'fused', captured_at, 900, 'balanced', false, false, 1, '{"window_ms":5000,"satellites_visible":11,"satellites_used":7,"constellations_used":["GPS"],"extra":1}',
                    '{"cells":[{"mcc":470,"mnc":1,"tac":7,"ci":9,"serving":true,"x":1}],"wifi_hashes":["0123456789abcdef","bad"],"x":2}', true, false, false, true, false
                FROM app.outlet_change_request WHERE client_uuid = ?
                """.trimIndent(), u,
            )
        }
        val f = fixOf(amo) as kotlinx.serialization.json.JsonObject
        assertEquals("outlet_capture|ok|fused|balanced", listOf("purpose", "fix_status", "provider", "request_priority").joinToString("|") { f.strA1(it)!! })
        assertEquals("23.81|90.41|12.5|900|1", listOf("lat", "lng", "accuracy_m", "fix_age_ms", "refresh_count").joinToString("|") { f.getValue(it).toString() })
        assertEquals("false|false", f.getValue("is_mock").toString() + "|" + f.getValue("reused"))
        assertEquals("7", (f.getValue("gnss") as kotlinx.serialization.json.JsonObject).getValue("satellites_used").toString())
        assertEquals("""{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false,"integrity_ref":null}""", f.getValue("device").toString())
        assertNotNull(f.strA1("fix_time"))
        assertEquals(kotlinx.serialization.json.JsonNull, f["radio"], "an AMO without the pii claim gets no radio environment")
        assertEquals(null, (f.getValue("gnss") as kotlinx.serialization.json.JsonObject)["extra"], "gnss is cut to its schema")
        val expectRadio = json("""{"cells":[{"mcc":470,"mnc":1,"tac":7,"ci":9,"serving":true}],"wifi_hashes":["0123456789abcdef"]}""")
        assertEquals(expectRadio, (fixOf(sr) as kotlinx.serialization.json.JsonObject)["radio"], "the requester sees its own radio, cut to its schema")
        assertEquals(expectRadio, (fixOf(env.token("amo1001", Role.AMO, pii = true)) as kotlinx.serialization.json.JsonObject)["radio"], "a pii reader sees it")

        env.db.fresh.db.jdbi.useHandle<Exception> { h -> h.execute("UPDATE app.geo_fix SET voided_at = now() WHERE source_client_uuid = ?", u) }
        assertEquals(kotlinx.serialization.json.JsonNull, fixOf(amo), "a voided fix is not shown")
    }
}
