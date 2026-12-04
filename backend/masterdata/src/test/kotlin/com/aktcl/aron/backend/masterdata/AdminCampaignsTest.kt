package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.MemoLine
import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.Instant
import java.util.Date
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Campaign and promotion configuration portal (lane promo-portal; D-OWNER-CONFIG-PORTALS-01; contract 1.53.0): /v1/admin/campaigns. A campaign groups offers under a name, a period, a
 * geography/channel scope and a product set; it is published through the approval engine (`campaign_publish`) or, under the default direct policy, by a SUPERADMIN who is not a maker;
 * it can be paused, resumed, ended early and cloned; every change is on an append-only history; caps and budgets are stored and never enforced; the preview runs the SAME shared rules module
 * as the phone and the server re-check. Every handler is covered for scope, the approval flow, idempotency and the unchanged default behaviour of offers that belong to no campaign.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminCampaignsTest {
    private lateinit var env: BackendAdminEnv
    private lateinit var uid: Map<String, Long>
    private val fx = HashMap<String, Long>()

    private fun sql(q: String) = env.exec(q)
    private fun scalar(q: String): String = env.scalar(q) ?: error("no row for: $q")
    private fun count(q: String) = scalar(q).toInt()

    private val today get() = scalar("SELECT ((now() AT TIME ZONE 'Asia/Dhaka')::date)::text")
    private fun plus(days: Int) = scalar("SELECT ((now() AT TIME ZONE 'Asia/Dhaka')::date + $days)::text")

    private val why = "Agreed in the trade marketing committee"
    private fun uuid() = UUID.randomUUID().toString()
    private val seq = java.util.concurrent.atomic.AtomicInteger()
    private fun ccode() = "CMP-" + seq.incrementAndGet() + "-" + uuid().take(4)
    private fun ocode() = "COF-" + seq.incrementAndGet() + "-" + uuid().take(4)

    @BeforeAll
    fun setUp() {
        env = BackendAdminEnv()
        listOf(
            "super2001" to "SUPERADMIN", "super2002" to "SUPERADMIN", "admin2001" to "ADMIN", "admin2002" to "ADMIN", "admin2003" to "ADMIN", "nat2001" to "NATIONAL",
            "brand2001" to "BRAND", "brand2002" to "BRAND", "brand2003" to "BRAND",
        ).forEach { (u, r) -> sql("INSERT INTO app.app_user (username, full_name, role, locale, pilot, must_change_password) VALUES ('$u', '$u', '$r', 'en', true, false)") }
        uid = env.db.jdbi.withHandle<Map<String, Long>, Exception> { h -> h.createQuery("SELECT username, id FROM app.app_user").map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap() }
        fx["zMir"] = scalar("SELECT id FROM app.zone WHERE code = 'Z-MIR'").toLong()
        fx["zOther"] = scalar("SELECT id FROM app.zone WHERE code = 'Z-OTHER'").toLong()
        fx["zFar"] = scalar("SELECT id FROM app.zone WHERE code = 'Z-FAR'").toLong()
        fx["dDhk"] = scalar("SELECT t.division_id FROM app.zone z JOIN app.territory t ON t.id = z.territory_id WHERE z.code = 'Z-MIR'").toLong()
        fx["tMir"] = scalar("SELECT territory_id FROM app.zone WHERE code = 'Z-MIR'").toLong()
        sql("INSERT INTO app.sub_channel (channel, code, name) VALUES ('GT', 'SC-CAMP', 'Campaign sub channel')")
        fx["sub"] = scalar("SELECT id FROM app.sub_channel WHERE code = 'SC-CAMP'").toLong()
        sql("INSERT INTO app.product_node (level, code, name) VALUES ('category', 'C-CMP', 'Campaign category')")
        sql("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'segment', id, 'S-CMP', 'Campaign segment' FROM app.product_node WHERE code = 'C-CMP'")
        for (b in listOf("1", "2")) {
            sql("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'brand', id, 'B-CMP$b', 'Campaign brand $b' FROM app.product_node WHERE code = 'S-CMP'")
            sql("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'variant', id, 'V-CMP$b', 'Campaign variant $b' FROM app.product_node WHERE code = 'B-CMP$b'")
            sql("INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default, report_unit) SELECT 'SKU-CMP$b', id, 'cigarette', 'Sku $b', 'S$b', 'stick', 20, 'stick', 'stick' FROM app.product_node WHERE code = 'V-CMP$b'")
            fx["b$b"] = scalar("SELECT id FROM app.product_node WHERE code = 'B-CMP$b'").toLong()
            fx["s$b"] = scalar("SELECT id FROM app.sku WHERE code = 'SKU-CMP$b'").toLong()
            sql("INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from) VALUES (${fx["s$b"]}, 'outlet', ${if (b == "1") 20000 else 30000}, 1, DATE '2020-01-01')")
        }
        sql("INSERT INTO app.user_brand_scope (user_id, brand_id) VALUES (${uid.getValue("brand2001")}, ${fx["b1"]}), (${uid.getValue("brand2003")}, ${fx["b2"]})")
        fx["outletMir"] = scalar("SELECT id FROM app.outlet WHERE zone_id = ${fx["zMir"]} ORDER BY id LIMIT 1").toLong()
        fx["outletOther"] = scalar("SELECT id FROM app.outlet WHERE code = 'X-Z-OTHER'").toLong()
    }

    @AfterAll
    fun tearDown() = env.close()

    // ------------------------------------------------------------------------------------------------ plumbing

    private fun tok(user: String, role: Role, modules: Map<String, String>? = null): String {
        // wall-clock-ok: token validity window against the app guard, which verifies with the system clock
        val now = Instant.now()
        val b = JWTClaimsSet.Builder().issuer("aron").audience("aron-api").subject(uid.getValue(user).toString()).claim("uname", user)
            .claim("role", role.wire).claim("sv", 1L).claim("flv", "web").claim("perm", emptyList<String>()).claim("pii", false)
            .claim("amr", if (role.wire in listOf("ADMIN", "SUPERADMIN", "SUPPORT")) listOf("pwd", "mfa") else listOf("pwd"))
            .issueTime(Date.from(now)).notBeforeTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(900))).jwtID(UUID.randomUUID().toString())
        if (modules != null) b.claim("modules", modules)
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES256).keyID("t").build(), b.build()).apply { sign(TestTokens.keys.signer) }.serialize()
    }

    private val super1 get() = env.tok("superadmin1001")
    private val super2 get() = tok("super2001", Role.SUPERADMIN)
    private val super3 get() = tok("super2002", Role.SUPERADMIN)
    private val adminW get() = tok("admin2001", Role.ADMIN, mapOf("discounts" to "w"))
    private val adminR get() = tok("admin2002", Role.ADMIN, mapOf("discounts" to "r"))
    private val adminNone get() = tok("admin2003", Role.ADMIN, mapOf("prices" to "w"))

    private suspend fun ApplicationTestBuilder.call(method: HttpMethod, path: String, token: String, body: String? = null, ifMatch: Int? = null) = send(method, path, token, body, ifMatch)

    private suspend fun HttpResponse.errorCode(): String = obj()["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("code")?.jsonPrimitive?.content ?: ""
    private suspend fun HttpResponse.pointer(): String = obj()["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("pointer")?.jsonPrimitive?.content ?: ""
    private suspend fun HttpResponse.expect(status: HttpStatusCode, code: String? = null) {
        val text = bodyAsText()
        assertEquals(status, this.status, text)
        if (code != null) assertEquals(code, obj().getValue("code").jsonPrimitive.content, text)
    }

    private fun q(level: String, id: Long) = """{"product_level":"$level","product_id":$id}"""
    private fun s(type: String, id: Long) = """{"node_type":"$type","node_id":$id}"""

    private fun offerBody(code: String = ocode(), type: String = "pct_discount", discount: String = "\"discount_bp\":500", qualifying: String = "[${q("sku", fx["s1"]!!)}]", scope: String = "[${s("zone", fx["zMir"]!!)}]",
                          from: String = plus(1), to: String = plus(30)) =
        """{"request_uuid":"${uuid()}","code":"$code","group_code":"CAMP-1","offer_type":"$type","level":"line","title_en":"Title $code","valid_from":"$from","valid_to":"$to",$discount,"qualifying":$qualifying,"scope":$scope,"stacking":"exclusive","change_reason":"$why"}"""

    private suspend fun ApplicationTestBuilder.offer(body: String = offerBody(), token: String = super1): Long {
        val r = call(HttpMethod.Post, "/v1/admin/offers", token, body)
        assertEquals(HttpStatusCode.Created, r.status, r.bodyAsText())
        return r.obj().getValue("id").jsonPrimitive.content.toLong()
    }

    private fun campBody(code: String = ccode(), request: String = uuid(), scope: String = "[${s("zone", fx["zMir"]!!)}]", products: String = "[]", offers: List<Long> = emptyList(), from: String = today, to: String = plus(40),
                         limits: String? = null, extra: String = "") =
        """{"request_uuid":"$request","code":"$code","name_en":"Campaign $code","name_bn":"ক্যাম্পেইন","valid_from":"$from","valid_to":"$to","scope":$scope,"products":$products,"offer_ids":[${offers.joinToString(",")}]""" +
            (limits?.let { ""","limits":$it""" } ?: "") + ""","change_reason":"$why"$extra}"""

    private suspend fun ApplicationTestBuilder.campaign(token: String = super1, body: String = campBody()): JsonObject {
        val r = call(HttpMethod.Post, "/v1/admin/campaigns", token, body)
        assertEquals(HttpStatusCode.Created, r.status, r.bodyAsText())
        return r.obj()
    }

    private fun JsonObject.cid() = getValue("id").jsonPrimitive.content.toLong()
    private fun JsonObject.ver() = getValue("version").jsonPrimitive.content.toInt()
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.offerIds() = getValue("offers").jsonArray.map { it.jsonObject.getValue("offer_id").jsonPrimitive.content.toLong() }

    private fun transition(kind: String, reason: String = why, request: String = uuid()) = """{"request_uuid":"$request","reason":"$reason"}"""

    private suspend fun ApplicationTestBuilder.putPolicy(body: String): HttpResponse {
        val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/campaign_publish", super1).objA3().strA3("latest_version").toInt()
        return sendA3(HttpMethod.Put, "/v1/admin/approval-policies/campaign_publish", super1, body, mapOf("If-Match" to "\"$v\""))
    }

    private suspend fun ApplicationTestBuilder.makerChecker() {
        val r = putPolicy("""{"request_uuid":"${uuid()}","mode":"maker_checker","levels":[{"roles":["SUPERADMIN","ADMIN"]}],"change_reason":"$why enforced"}""")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.direct() {
        val r = putPolicy("""{"request_uuid":"${uuid()}","mode":"direct","change_reason":"$why again"}""")
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
    }

    // ------------------------------------------------------------------------------------------------ create, edit, replay

    @Test
    fun aCampaignIsCreatedEditedAndEveryRetryIsIdempotent() = env.app(approvals = true) {
        val o1 = offer(); val o2 = offer()
        val code = ccode(); val request = uuid()
        val body = campBody(code, request, offers = listOf(o1, o2))
        val first = call(HttpMethod.Post, "/v1/admin/campaigns", adminW, body)
        first.expect(HttpStatusCode.Created)
        assertTrue(first.headers["ETag"]!!.matches(Regex("^\"[0-9]+\"$")))
        val c = first.obj(); val id = c.cid()
        assertEquals("draft", c.str("status")); assertEquals("draft", c.str("phase")); assertEquals(1, c.ver()); assertEquals(code, c.str("code"))
        assertEquals(listOf(o1, o2), c.offerIds())
        assertEquals("false", c.getValue("limits").jsonObject.str("enforced"))
        assertEquals(1, count("SELECT count(*) FROM app.campaign WHERE code = '$code'"))
        assertEquals(2, count("SELECT count(*) FROM app.campaign_offer WHERE campaign_id = $id AND released_at IS NULL"))
        assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = $id AND event = 'create'"))
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'campaign' AND entity_id = '$id' AND action = 'create'"))
        // a retry with the same uuid and body is the first answer; nothing is written twice
        val replay = call(HttpMethod.Post, "/v1/admin/campaigns", adminW, body)
        replay.expect(HttpStatusCode.Created); assertEquals(id, replay.obj().cid())
        assertEquals(1, count("SELECT count(*) FROM app.campaign WHERE code = '$code'"))
        assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = $id"))
        // the same uuid for other content is 409; the same code under a new uuid is 409 too
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody(ccode(), request)).expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody(code)).expect(HttpStatusCode.Conflict, "ERR_MASTER_DUPLICATE_CODE")
        // validation: a member that is not known, a bad date, a reason that is too short, no reason, a bad uuid
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody().replace("\"name_en\"", "\"nom\"")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody(from = plus(5), to = plus(2))).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody().replace(why, "short")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody(request = "not-a-uuid")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns", adminW, campBody(scope = "[${s("zone", 999_999)}]")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        // read
        call(HttpMethod.Get, "/v1/admin/campaigns/$id", adminR).also { it.expect(HttpStatusCode.OK); assertEquals(1, it.obj().ver()) }
        call(HttpMethod.Get, "/v1/admin/campaigns/999999", adminR).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/campaigns/0", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        // edit: If-Match is required, a stale one is 412, nothing to change and unknown members are 400, the replay answers the first result
        val patch = uuid()
        val edit = """{"request_uuid":"$patch","name_en":"Renamed campaign","change_reason":"$why"}"""
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, edit).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, edit, 7).expect(HttpStatusCode.PreconditionFailed, "ERR_PRECONDITION_FAILED")
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, edit, 1).also { it.expect(HttpStatusCode.OK); assertEquals(2, it.obj().ver()); assertEquals("Renamed campaign", it.obj().str("name_en")) }
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, edit, 1).also { it.expect(HttpStatusCode.OK); assertEquals(2, it.obj().ver()) }
        assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = $id AND event = 'edit'"))
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, """{"request_uuid":"${uuid()}","name_en":"Renamed campaign","change_reason":"$why"}""", 2).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, """{"request_uuid":"${uuid()}","status":"approved","change_reason":"$why"}""", 2).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, """{"request_uuid":"${uuid()}","change_reason":"$why"}""", 2).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        // dropping an offer releases it; it can join another campaign
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, """{"request_uuid":"${uuid()}","offer_ids":[$o1],"change_reason":"$why"}""", 2).also { it.expect(HttpStatusCode.OK); assertEquals(listOf(o1), it.obj().offerIds()) }
        campaign(body = campBody(offers = listOf(o2)))
        // the history is newest first and carries every step
        val events = call(HttpMethod.Get, "/v1/admin/campaigns/$id/events", adminR)
        events.expect(HttpStatusCode.OK)
        assertEquals(listOf("edit", "edit", "create"), events.obj().itemsA3().map { it.strA3("event") })
        assertFalse(events.bodyAsText().contains("request_fingerprint"))
        // the list shows it, filtered by status
        assertTrue(call(HttpMethod.Get, "/v1/admin/campaigns?status=draft&limit=500", adminR).obj().itemsA3().any { it.strA3("code") == code })
        call(HttpMethod.Get, "/v1/admin/campaigns?status=bogus", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        // the event rows are append-only
        assertFailsWith<Exception> { sql("UPDATE app.campaign_event SET reason = 'changed afterwards' WHERE campaign_id = $id") }
        assertFailsWith<Exception> { sql("DELETE FROM app.campaign_event WHERE campaign_id = $id") }
    }

    // ------------------------------------------------------------------------------------------------ composition rules

    @Test
    fun anOfferMustFitTheCampaignPeriodScopeChannelAndProducts() = env.app(approvals = true) {
        suspend fun refused(body: String, code: String, status: HttpStatusCode = HttpStatusCode.BadRequest) {
            val r = call(HttpMethod.Post, "/v1/admin/campaigns", super1, body)
            r.expect(status)
            assertEquals(code, r.errorCode(), "pointer ${r.pointer()}")
        }
        // period
        val late = offer(offerBody(from = plus(1), to = plus(60)))
        refused(campBody(offers = listOf(late)), "offer_outside_campaign_period")
        // scope: another zone, and no scope at all, both fall outside a campaign of Z-MIR; a campaign with no geography accepts any
        val inOther = offer(offerBody(scope = "[${s("zone", fx["zOther"]!!)}]"))
        val noScope = offer(offerBody(scope = "[]"))
        refused(campBody(offers = listOf(inOther)), "offer_outside_campaign_scope")
        refused(campBody(offers = listOf(noScope)), "offer_outside_campaign_scope")
        campaign(body = campBody(scope = "[]", offers = listOf(inOther, noScope)))
        // a division-level offer reaches more zones than the campaign's zone; a territory that holds only that zone is inside it
        val terr = offer(offerBody(scope = "[${s("division", fx["dDhk"]!!)}]"))
        campaign(body = campBody(offers = listOf(offer(offerBody(scope = "[${s("territory", fx["tMir"]!!)}]")))))
        refused(campBody(offers = listOf(terr)), "offer_outside_campaign_scope")
        // channel
        val sub = offer(offerBody(scope = "[${s("zone", fx["zMir"]!!)},${s("sub_channel", fx["sub"]!!)}]"))
        val noSub = offer(offerBody())
        refused(campBody(scope = "[${s("zone", fx["zMir"]!!)},${s("sub_channel", fx["sub"]!!)}]", offers = listOf(noSub)), "offer_outside_campaign_channel")
        campaign(body = campBody(scope = "[${s("zone", fx["zMir"]!!)},${s("sub_channel", fx["sub"]!!)}]", offers = listOf(sub)))
        // products: another brand and "every product" fall outside a brand-1 campaign; the sku of brand 1 is inside
        val sku2 = offer(offerBody(qualifying = "[${q("sku", fx["s2"]!!)}]"))
        val allProducts = offer(offerBody(qualifying = "[]"))
        val sku1 = offer(offerBody())
        refused(campBody(products = "[${q("brand", fx["b1"]!!)}]", offers = listOf(sku2)), "offer_outside_campaign_products")
        refused(campBody(products = "[${q("brand", fx["b1"]!!)}]", offers = listOf(allProducts)), "offer_outside_campaign_products")
        campaign(body = campBody(products = "[${q("brand", fx["b1"]!!)}]", offers = listOf(sku1)))
        // an offer that is not a draft, one that is in another campaign, one that does not exist, a duplicate id
        val active = offer(); call(HttpMethod.Post, "/v1/admin/offers/$active/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
        refused(campBody(offers = listOf(active)), "offer_not_draft")
        val shared = offer(); campaign(body = campBody(offers = listOf(shared)))
        refused(campBody(offers = listOf(shared)), "offer_in_another_campaign")
        refused(campBody(offers = listOf(987_654)), "offer_not_found")
        refused(campBody().replace("\"offer_ids\":[]", "\"offer_ids\":[$sku1,$sku1]"), "duplicate")
        // publish: no offers, and a period that is over
        val empty = campaign(body = campBody())
        call(HttpMethod.Post, "/v1/admin/campaigns/${empty.cid()}/submit", super2, transition("submit")).also { it.expect(HttpStatusCode.BadRequest); assertEquals("no_offers", it.errorCode()) }
        val past = offer(offerBody(from = plus(-10), to = plus(-5)))
        val over = campaign(body = campBody(from = plus(-10), to = plus(-5), offers = listOf(past)))
        call(HttpMethod.Post, "/v1/admin/campaigns/${over.cid()}/submit", super2, transition("submit")).also { it.expect(HttpStatusCode.BadRequest); assertEquals("campaign_period_past", it.errorCode()) }
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $past"))
    }

    // ------------------------------------------------------------------------------------------------ the direct policy and the lifecycle

    @Test
    fun underTheDirectPolicyASuperAdminWhoIsNotAMakerPublishesThenPauseResumeAndEndEarly() = env.app(approvals = true) {
        val o1 = offer(); val o2 = offer(offerBody(qualifying = "[${q("sku", fx["s2"]!!)}]"))
        val c = campaign(adminW, campBody(offers = listOf(o1, o2)))
        val id = c.cid()
        // the maker (who made the offers and the campaign) is refused, and so is an ADMIN, even with the module; the refusal is audited
        val submit = uuid()
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", super1, transition("submit", request = submit)).also { it.expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN"); assertEquals("maker_is_checker", it.errorCode()) }
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", adminW, transition("submit")).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'campaign' AND entity_id = '$id' AND action = 'publish_refused'"))
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $o1"))
        // another SUPERADMIN publishes: the campaign is approved and its offers active, each on the offers' own trail
        val ok = call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", super2, transition("submit", request = submit), 1)
        ok.expect(HttpStatusCode.OK)
        val live = ok.obj()
        assertEquals("approved", live.str("status")); assertEquals("live", live.str("phase")); assertEquals(2, live.ver())
        assertEquals(listOf("active", "active"), live.getValue("offers").jsonArray.map { it.jsonObject.str("status") })
        assertEquals(2, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id IN ($o1, $o2) AND to_status = 'active' AND actor = ${uid.getValue("super2001")}"))
        assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = $id AND event = 'publish'"))
        // the same uuid again is the first answer and changes nothing
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", super2, transition("submit", request = submit), 1).also { it.expect(HttpStatusCode.OK); assertEquals(2, it.obj().ver()) }
        assertEquals(2, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id IN ($o1, $o2) AND to_status = 'active'"))
        // a campaign that is not a draft cannot be edited or published again; its offers are managed by it
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, """{"request_uuid":"${uuid()}","name_en":"Late rename","change_reason":"$why"}""", 2).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", super2, transition("submit")).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        call(HttpMethod.Post, "/v1/admin/offers/$o1/status", super2, """{"request_uuid":"${uuid()}","to_status":"inactive","reason":"$why"}""").also { it.expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE"); assertEquals("managed_by_campaign", it.errorCode()) }
        assertEquals("active", scalar("SELECT status FROM app.offer WHERE id = $o1"))
        // pause: the offers keep their status (the phone bundle leaves them out); a stale If-Match is 412; a retry answers the first result
        val pause = uuid()
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/pause", super2, transition("pause", request = pause), 1).expect(HttpStatusCode.PreconditionFailed, "ERR_PRECONDITION_FAILED")
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/pause", adminR, transition("pause")).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/pause", adminW, transition("pause", request = pause), 2).also { it.expect(HttpStatusCode.OK); assertEquals("paused", it.obj().str("status")); assertEquals("paused", it.obj().str("phase")); assertEquals(3, it.obj().ver()) }
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/pause", adminW, transition("pause", request = pause), 2).also { it.expect(HttpStatusCode.OK); assertEquals(3, it.obj().ver()) }
        assertEquals(1, count("SELECT count(*) FROM app.campaign_pause WHERE campaign_id = $id AND resumed_on IS NULL"))
        assertEquals(listOf("active", "active"), scalar("SELECT string_agg(status, ',' ORDER BY id) FROM app.offer WHERE id IN ($o1, $o2)").split(","))
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/pause", adminW, transition("pause")).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        // resume closes the pause; pausing again opens a second one
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/resume", adminW, transition("resume")).also { it.expect(HttpStatusCode.OK); assertEquals("live", it.obj().str("phase")) }
        assertEquals(0, count("SELECT count(*) FROM app.campaign_pause WHERE campaign_id = $id AND resumed_on IS NULL"))
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/resume", adminW, transition("resume")).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/pause", adminW, transition("pause")).expect(HttpStatusCode.OK)
        // end early: from paused too; its offers go inactive on their own trail and the pause is closed
        val end = uuid()
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/end", adminW, transition("end", "short", end)).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/end", adminW, transition("end", request = end)).also { it.expect(HttpStatusCode.OK); assertEquals("ended", it.obj().str("status")); assertEquals("ended", it.obj().str("phase")) }
        assertEquals(listOf("inactive", "inactive"), scalar("SELECT string_agg(status, ',' ORDER BY id) FROM app.offer WHERE id IN ($o1, $o2)").split(","))
        assertEquals(2, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id IN ($o1, $o2) AND to_status = 'inactive'"))
        assertEquals(0, count("SELECT count(*) FROM app.campaign_pause WHERE campaign_id = $id AND resumed_on IS NULL"))
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/end", adminW, transition("end", request = end)).also { it.expect(HttpStatusCode.OK); assertEquals("ended", it.obj().str("status")) }
        call(HttpMethod.Post, "/v1/admin/campaigns/$id/end", adminW, transition("end")).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        assertEquals(2, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id IN ($o1, $o2) AND to_status = 'inactive'"))
        // the history keeps every step in order
        val ev = call(HttpMethod.Get, "/v1/admin/campaigns/$id/events?limit=50", adminR).obj().itemsA3().map { it.strA3("event") }.reversed()
        assertEquals(listOf("create", "publish", "pause", "resume", "pause", "end"), ev)
        // a draft campaign is discarded, not ended: its draft offers are released
        val d1 = offer(); val draft = campaign(body = campBody(offers = listOf(d1)))
        call(HttpMethod.Post, "/v1/admin/campaigns/${draft.cid()}/end", adminW, transition("end")).also { it.expect(HttpStatusCode.OK); assertEquals("ended", it.obj().str("status")) }
        assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = ${draft.cid()} AND event = 'discard'"))
        assertEquals(0, count("SELECT count(*) FROM app.campaign_offer WHERE campaign_id = ${draft.cid()} AND released_at IS NULL"))
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $d1"))
        call(HttpMethod.Get, "/v1/admin/offers/$d1", super1).expect(HttpStatusCode.OK)
    }

    @Test
    fun anOfferOfNoCampaignStillBehavesExactlyAsBefore() = env.app(approvals = true) {
        // the default is unchanged: made by one SUPERADMIN, activated by another, ended by an ADMIN with the module, edited while a draft
        val o = offer()
        call(HttpMethod.Post, "/v1/admin/offers/$o/status", super1, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        call(HttpMethod.Post, "/v1/admin/offers/$o/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
        call(HttpMethod.Post, "/v1/admin/offers/$o/status", adminW, """{"request_uuid":"${uuid()}","to_status":"inactive","reason":"$why"}""").expect(HttpStatusCode.OK)
        val d = offer()
        val v = scalar("SELECT version FROM app.offer WHERE id = $d").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$d", adminW, """{"request_uuid":"${uuid()}","title_en":"Edited title","change_reason":"$why"}""", v).expect(HttpStatusCode.OK)
        assertEquals(0, count("SELECT count(*) FROM app.campaign_offer WHERE offer_id IN ($o, $d)"))
    }

    // ------------------------------------------------------------------------------------------------ the approval engine

    @Test
    fun underMakerCheckerTheFinalApprovalPublishesAndARejectionOrWithdrawalReturnsTheCampaignToDraft() = env.app(approvals = true) {
        makerChecker()
        try {
            // submit: a request is recorded, the campaign and its offers are frozen
            val o1 = offer(); val o2 = offer(offerBody(qualifying = "[${q("sku", fx["s2"]!!)}]"))
            val c = campaign(super1, campBody(offers = listOf(o1, o2)))
            val id = c.cid()
            val submit = uuid()
            val pending = call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", adminW, transition("submit", request = submit), 1)
            pending.expect(HttpStatusCode.OK)
            val p = pending.obj()
            assertEquals("pending", p.str("status")); assertEquals("pending", p.str("phase"))
            val request = p.getValue("approval_request_id").jsonPrimitive.content
            assertEquals("campaign_publish", scalar("SELECT subject_type FROM app.approval_request WHERE id = $request"))
            assertEquals(id.toString(), scalar("SELECT subject_id FROM app.approval_request WHERE id = $request"))
            assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $o1"), "a submit publishes nothing")
            call(HttpMethod.Post, "/v1/admin/campaigns/$id/submit", adminW, transition("submit", request = submit), 1).also { it.expect(HttpStatusCode.OK); assertEquals(1, count("SELECT count(*) FROM app.approval_request WHERE subject_type = 'campaign_publish' AND subject_id = '$id'")) }
            call(HttpMethod.Patch, "/v1/admin/campaigns/$id", adminW, """{"request_uuid":"${uuid()}","name_en":"Edited while pending","change_reason":"$why"}""", p.ver()).also { it.expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE"); assertEquals("campaign_not_draft", it.errorCode()) }
            val v = scalar("SELECT version FROM app.offer WHERE id = $o1").toInt()
            call(HttpMethod.Patch, "/v1/admin/offers/$o1", super1, """{"request_uuid":"${uuid()}","title_en":"Edited under a pending campaign","change_reason":"$why"}""", v).also { it.expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE"); assertEquals("managed_by_campaign", it.errorCode()) }
            call(HttpMethod.Post, "/v1/admin/offers/$o1/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").also { it.expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE"); assertEquals("managed_by_campaign", it.errorCode()) }
            // the request is on the approval screens with the campaign's summary
            val shown = sendA3(HttpMethod.Get, "/v1/admin/approvals/$request", super2).objA3()
            assertEquals("campaign_publish", shown.strA3("subject_type"))
            assertEquals(2, shown.getValue("summary").jsonObject.getValue("offers").jsonPrimitive.content.toInt())
            // the creator of the campaign cannot give the final approval (separation of duties on the CAMPAIGN, beyond the engine's own maker rule), and the refusal changes nothing
            val refused = sendA3(HttpMethod.Post, "/v1/admin/approvals/$request/decide", super1, """{"decision_uuid":"${uuid()}","decision":"approve"}""")
            assertEquals(HttpStatusCode.Conflict, refused.status, refused.bodyAsText())
            assertEquals("pending", scalar("SELECT status FROM app.campaign WHERE id = $id"))
            assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $o1"))
            // the final approval publishes in the same transaction: the campaign is approved, its offers active, the history shows submit and approve
            val decision = uuid()
            val approved = sendA3(HttpMethod.Post, "/v1/admin/approvals/$request/decide", super2, """{"decision_uuid":"$decision","decision":"approve"}""")
            assertEquals(HttpStatusCode.OK, approved.status, approved.bodyAsText())
            assertEquals("approved", scalar("SELECT status FROM app.campaign WHERE id = $id"))
            assertEquals(listOf("active", "active"), scalar("SELECT string_agg(status, ',' ORDER BY id) FROM app.offer WHERE id IN ($o1, $o2)").split(","))
            assertEquals(listOf("create", "submit", "approve"), call(HttpMethod.Get, "/v1/admin/campaigns/$id/events?limit=50", adminR).obj().itemsA3().map { it.strA3("event") }.reversed())
            assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = $id AND event = 'approve' AND approval_request_id = $request"))
            sendA3(HttpMethod.Post, "/v1/admin/approvals/$request/decide", super2, """{"decision_uuid":"$decision","decision":"approve"}""").also { assertEquals(HttpStatusCode.OK, it.status, it.bodyAsText()) }
            assertEquals(2, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id IN ($o1, $o2) AND to_status = 'active'"))
            // a live campaign is paused and ended through the same screen, no approval needed for the stop
            call(HttpMethod.Post, "/v1/admin/campaigns/$id/end", adminW, transition("end")).expect(HttpStatusCode.OK)

            // a rejection returns the campaign to draft with the reason; it can be edited and submitted again
            val r1 = offer(); val rej = campaign(super1, campBody(offers = listOf(r1)))
            val rejReq = call(HttpMethod.Post, "/v1/admin/campaigns/${rej.cid()}/submit", adminW, transition("submit")).obj().getValue("approval_request_id").jsonPrimitive.content
            val rejected = sendA3(HttpMethod.Post, "/v1/admin/approvals/$rejReq/decide", super2, """{"decision_uuid":"${uuid()}","decision":"reject","comment":"The period overlaps the Eid campaign"}""")
            assertEquals(HttpStatusCode.OK, rejected.status, rejected.bodyAsText())
            assertEquals("draft", scalar("SELECT status FROM app.campaign WHERE id = ${rej.cid()}"))
            assertEquals("The period overlaps the Eid campaign", scalar("SELECT reason FROM app.campaign_event WHERE campaign_id = ${rej.cid()} AND event = 'reject'"))
            assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $r1"))
            val back = call(HttpMethod.Get, "/v1/admin/campaigns/${rej.cid()}", adminW).obj()
            call(HttpMethod.Patch, "/v1/admin/campaigns/${rej.cid()}", adminW, """{"request_uuid":"${uuid()}","name_en":"Shorter period","valid_to":"${plus(45)}","offer_ids":[$r1],"change_reason":"$why"}""", back.ver()).expect(HttpStatusCode.OK)

            // a withdrawal by the maker returns it to draft too
            val w1 = offer(); val wd = campaign(super1, campBody(offers = listOf(w1)))
            val wdReq = call(HttpMethod.Post, "/v1/admin/campaigns/${wd.cid()}/submit", adminW, transition("submit")).obj().getValue("approval_request_id").jsonPrimitive.content
            val withdrawn = sendA3(HttpMethod.Post, "/v1/admin/approvals/$wdReq/withdraw", adminW, """{"comment":"Wrong period, will resubmit"}""")
            assertEquals(HttpStatusCode.OK, withdrawn.status, withdrawn.bodyAsText())
            assertEquals("draft", scalar("SELECT status FROM app.campaign WHERE id = ${wd.cid()}"))
            assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = ${wd.cid()} AND event = 'withdraw'"))
            assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $w1"))

            // a change to a member offer after the submit (done in the database, as the freeze makes it impossible by the API) refuses the decision
            val x1 = offer(); val stale = campaign(super1, campBody(offers = listOf(x1)))
            val staleReq = call(HttpMethod.Post, "/v1/admin/campaigns/${stale.cid()}/submit", adminW, transition("submit")).obj().getValue("approval_request_id").jsonPrimitive.content
            sql("INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, discount_bp, stacking, rule, change_reason, request_uuid, created_by) " +
                "SELECT offer_id, version_no + 1, offer_type, level, title_en || ' v2', valid_from, valid_to, discount_bp, stacking, rule, 'changed behind the approval', gen_random_uuid(), created_by FROM app.offer_version WHERE offer_id = $x1 ORDER BY version_no DESC LIMIT 1")
            sql("UPDATE app.offer SET current_version_id = (SELECT max(id) FROM app.offer_version WHERE offer_id = $x1) WHERE id = $x1")
            val blocked = sendA3(HttpMethod.Post, "/v1/admin/approvals/$staleReq/decide", super2, """{"decision_uuid":"${uuid()}","decision":"approve"}""")
            assertEquals(HttpStatusCode.Conflict, blocked.status, blocked.bodyAsText())
            assertEquals("pending", scalar("SELECT status FROM app.campaign WHERE id = ${stale.cid()}"))
        } finally { direct() }
    }

    // ------------------------------------------------------------------------------------------------ scope, grants, refused roles

    @Test
    fun theSevenPortalLevelsSeeOnlyWhatTheirServerSideScopeAllowsAndOnlyAdminsWrite() = env.app(approvals = true) {
        val mine = offer(offerBody(scope = "[${s("zone", fx["zMir"]!!)}]")); val far = offer(offerBody(scope = "[${s("zone", fx["zFar"]!!)}]", qualifying = "[${q("sku", fx["s2"]!!)}]"))
        val inMir = campaign(super1, campBody(scope = "[${s("zone", fx["zMir"]!!)}]", products = "[${q("brand", fx["b1"]!!)}]", offers = listOf(mine))).cid()
        val inFar = campaign(super1, campBody(scope = "[${s("zone", fx["zFar"]!!)}]", products = "[${q("brand", fx["b2"]!!)}]", offers = listOf(far))).cid()
        val everywhere = campaign(super1, campBody(scope = "[]")).cid()
        suspend fun seen(token: String): Set<Long> = call(HttpMethod.Get, "/v1/admin/campaigns?limit=500", token).also { it.expect(HttpStatusCode.OK) }.obj().itemsA3().map { it.strA3("id").toLong() }.toSet()
        val every = setOf(inMir, inFar, everywhere)
        // SUPERADMIN, ADMIN (read) and NATIONAL read everything
        for (t in listOf(super1, adminR, adminW, tok("nat2001", Role.NATIONAL))) assertEquals(every, seen(t).intersect(every))
        // TSO and DMO: only campaigns whose geography reaches their zones (a campaign naming no place reaches everyone)
        assertEquals(setOf(inMir, everywhere), seen(env.tok("tso1001")).intersect(every))
        assertEquals(setOf(inMir, everywhere), seen(env.tok("dmo1001")).intersect(every))
        assertEquals(setOf(inFar, everywhere), seen(env.tok("tso3001")).intersect(every))
        assertEquals(setOf(inFar, everywhere), seen(env.tok("dmo3001")).intersect(every))
        assertEquals(setOf(everywhere), seen(env.tok("tso2001")).intersect(every))
        // BRAND: a campaign with no product reaches every brand; otherwise only where a product is one of the user's brands; a brand user with no grant sees nothing
        assertEquals(setOf(inMir, everywhere), seen(tok("brand2001", Role.BRAND)).intersect(every))
        assertEquals(setOf(inFar, everywhere), seen(tok("brand2003", Role.BRAND)).intersect(every))
        assertEquals(emptySet(), seen(tok("brand2002", Role.BRAND)).intersect(every))
        // the member offers listed under a campaign are cut the same way (a brand user does not see another brand's offer inside a visible campaign)
        val mixed = campaign(super1, campBody(scope = "[]", offers = emptyList())).cid()
        call(HttpMethod.Get, "/v1/admin/campaigns/$inMir", tok("brand2001", Role.BRAND)).also { it.expect(HttpStatusCode.OK); assertEquals(listOf(mine), it.obj().offerIds()) }
        assertEquals(setOf<Long>(), call(HttpMethod.Get, "/v1/admin/campaigns/$mixed", tok("brand2001", Role.BRAND)).obj().offerIds().toSet())
        // out of reach is 404 (not 403: the existence is not revealed), for the campaign and its history
        call(HttpMethod.Get, "/v1/admin/campaigns/$inFar", env.tok("tso1001")).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/campaigns/$inFar/events", env.tok("tso1001")).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/campaigns/$inMir", tok("brand2003", Role.BRAND)).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/campaigns/$inMir/events", env.tok("dmo3001")).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        // writes: only SUPERADMIN and an ADMIN with the module's write grant; every level below and every refused role gets 403 on every write
        val create = campBody(scope = "[]")
        for (t in listOf(adminR, adminNone, tok("nat2001", Role.NATIONAL), tok("brand2001", Role.BRAND), env.tok("tso1001"), env.tok("dmo1001"), env.tok("sr1001"), env.tok("amo1001"), env.tok("support1001")))
            call(HttpMethod.Post, "/v1/admin/campaigns", t, create).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        for (t in listOf(adminR, env.tok("tso1001"), tok("nat2001", Role.NATIONAL), tok("brand2001", Role.BRAND))) {
            call(HttpMethod.Patch, "/v1/admin/campaigns/$inMir", t, """{"request_uuid":"${uuid()}","name_en":"x","change_reason":"$why"}""", 1).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            for (kind in listOf("submit", "pause", "resume", "end")) call(HttpMethod.Post, "/v1/admin/campaigns/$inMir/$kind", t, transition(kind)).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Post, "/v1/admin/campaigns/$inMir/clone", t, """{"request_uuid":"${uuid()}","reason":"$why","code":"CL-${uuid().take(8)}","valid_from":"${today}","valid_to":"${plus(40)}"}""").expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        }
        // reads: an ADMIN without the module, and the roles with no portal reach, are refused
        for (t in listOf(adminNone, env.tok("sr1001"), env.tok("amo1001"), env.tok("support1001"))) {
            call(HttpMethod.Get, "/v1/admin/campaigns", t).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Get, "/v1/admin/campaigns/$inMir", t).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Get, "/v1/admin/campaigns/$inMir/events", t).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        }
        // a phone token is refused outright
        val phone = env.phone("tso1001", uuid())
        call(HttpMethod.Get, "/v1/admin/campaigns", phone).also { assertTrue(it.status == HttpStatusCode.Forbidden || it.status == HttpStatusCode.Unauthorized, it.status.toString()) }
        call(HttpMethod.Get, "/v1/admin/campaigns", "not-a-token").expect(HttpStatusCode.Unauthorized)
    }

    // ------------------------------------------------------------------------------------------------ caps and budgets: stored, never enforced

    @Test
    fun capsAndBudgetsAreStoredShownAsInactiveAndNeverChangeAnyNumber() = env.app(approvals = true) {
        val o = offer()
        val limits = """{"cap_kind":"uses_per_outlet","cap_value":3,"cap_reset":"weekly","budget_mtk":5000000,"budget_qty_base":1000}"""
        val c = campaign(super1, campBody(offers = listOf(o), limits = limits))
        val id = c.cid()
        val l = c.getValue("limits").jsonObject
        assertEquals("uses_per_outlet", l.str("cap_kind")); assertEquals("3", l.str("cap_value")); assertEquals("weekly", l.str("cap_reset")); assertEquals("5000000", l.str("budget_mtk")); assertEquals("1000", l.str("budget_qty_base")); assertEquals("false", l.str("enforced"))
        assertEquals("false", scalar("SELECT enforced::text FROM app.campaign_limit WHERE campaign_id = $id"))
        // the database refuses to switch enforcement on: it needs a later migration and the owner's rule
        assertFailsWith<Exception> { sql("UPDATE app.campaign_limit SET enforced = true WHERE campaign_id = $id") }
        // refused shapes
        suspend fun refusedLimits(json: String) = call(HttpMethod.Post, "/v1/admin/campaigns", super1, campBody(limits = json)).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        refusedLimits("""{"cap_value":3}""")
        refusedLimits("""{"cap_kind":"uses_per_outlet"}""")
        refusedLimits("""{"cap_kind":"once_per_outlet","cap_value":2}""")
        refusedLimits("""{"cap_kind":"daily_total","cap_value":2}""")
        refusedLimits("""{"cap_kind":"uses_per_outlet","cap_value":0}""")
        refusedLimits("""{"budget_mtk":-5}""")
        refusedLimits("""{"enforced":true,"cap_kind":"uses_per_outlet","cap_value":2}""")
        // an edit replaces them; null clears them
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", super1, """{"request_uuid":"${uuid()}","limits":{"cap_kind":"once_per_outlet","budget_mtk":900000},"change_reason":"$why"}""", 1).also {
            it.expect(HttpStatusCode.OK); assertEquals("once_per_outlet", it.obj().getValue("limits").jsonObject.str("cap_kind"))
        }
        call(HttpMethod.Patch, "/v1/admin/campaigns/$id", super1, """{"request_uuid":"${uuid()}","limits":null,"change_reason":"$why"}""", 2).also {
            it.expect(HttpStatusCode.OK); assertTrue(it.obj().getValue("limits").jsonObject["cap_kind"].let { e -> e == null || e is kotlinx.serialization.json.JsonNull })
            assertEquals(0, count("SELECT count(*) FROM app.campaign_limit WHERE campaign_id = $id AND cap_kind IS NOT NULL"))
        }
        // no number of a preview depends on them: the same basket gives the same result with and without limits
        val withLimits = campaign(super1, campBody(offers = listOf(offer()), limits = limits)).cid()
        val without = campaign(super1, campBody(offers = listOf(offer()))).cid()
        suspend fun net(cid: Long) = call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super1, simBody(campaign = cid)).also { it.expect(HttpStatusCode.OK) }.obj().getValue("totals").jsonObject.str("net_mtk")
        assertEquals(net(without), net(withLimits))
    }

    // ------------------------------------------------------------------------------------------------ the preview runs the shared rules

    private fun simBody(campaign: Long? = null, includeActive: Boolean = false, outlet: Long = fx["outletMir"]!!, lines: String = """[{"sku_id":${fx["s1"]},"qty_base":100}]""", date: String = plus(2), priceType: String = "outlet", extra: String = "") =
        """{"date":"$date","price_type":"$priceType","outlet_id":$outlet,"lines":$lines${if (campaign != null) ""","campaign_id":$campaign""" else ""}${if (includeActive) ""","include_active":true""" else ""}$extra}"""

    @Test
    fun thePreviewGivesTheNumbersOfTheSharedRulesModuleAndStoresNothing() = env.app(approvals = true) {
        val pct = offer(offerBody(discount = "\"discount_bp\":500"))
        val free = offer(offerBody(type = "free_qty", discount = "\"reward_sku_id\":${fx["s1"]},\"reward_qty_base\":20,\"threshold_qty_base\":40"))
        val c = campaign(super1, campBody(offers = listOf(pct, free))).cid()
        val before = listOf("campaign", "campaign_event", "campaign_offer", "offer", "offer_status_change", "audit_log").map { count("SELECT count(*) FROM app.$it") }
        val r = call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c))
        r.expect(HttpStatusCode.OK)
        val out = r.obj()
        assertEquals(before, listOf("campaign", "campaign_event", "campaign_offer", "offer", "offer_status_change", "audit_log").map { count("SELECT count(*) FROM app.$it") }, "a preview writes nothing")
        // the expected numbers come from the shared module itself, built from the stored rows
        val date = kotlinx.datetime.LocalDate.parse(plus(2))
        val vf = kotlinx.datetime.LocalDate.parse(plus(1)); val vt = kotlinx.datetime.LocalDate.parse(plus(30))
        val sku = fx["s1"]!!
        val nodes = setOf(ScopeRef("zone", fx["zMir"]!!))
        fun vid(o: Long) = scalar("SELECT current_version_id FROM app.offer WHERE id = $o").toLong()
        val offers = listOf(
            PromoOffer(pct, vid(pct), PromoType.PCT_DISCOUNT, vf, vt, discountBp = 500, qualifying = setOf(ProductRef("sku", sku)), scope = setOf(ScopeRef("zone", fx["zMir"]!!))),
            PromoOffer(free, vid(free), PromoType.FREE_QTY, vf, vt, thresholdQtyBase = 40, rewardSkuId = sku, rewardQtyBase = 20, qualifying = setOf(ProductRef("sku", sku)), scope = setOf(ScopeRef("zone", fx["zMir"]!!))),
        )
        val gross = com.aktcl.aron.rules.Money.lineGrossMtk(100, 20000, 1)
        val line = PromoLine(sku, 100, gross, 20000, 1, setOf(ProductRef("sku", sku), ProductRef("brand", fx["b1"]!!)))
        // the outlet of the preview is in Z-MIR: its own chain (wing .. zone, route, sub-channel) is what the server reads
        val outletNodes = env.db.jdbi.withHandle<Set<ScopeRef>, Exception> { h ->
            h.createQuery("SELECT d.wing_id, t.division_id, z.territory_id, z.id, o.route_id FROM app.outlet o LEFT JOIN app.route r ON r.id = o.route_id JOIN app.zone z ON z.id = COALESCE(r.zone_id, o.zone_id) JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE o.id = ${fx["outletMir"]}")
                .map { rs, _ -> setOf(ScopeRef("wing", rs.getLong(1)), ScopeRef("division", rs.getLong(2)), ScopeRef("territory", rs.getLong(3)), ScopeRef("zone", rs.getLong(4))) + (rs.getLong(5).takeIf { n -> n > 0 }?.let { n -> setOf(ScopeRef("route", n)) } ?: emptySet()) }.one()
        } + nodes
        val expected = Promotions.apply(listOf(line), offers, date, outletNodes)
        val expectedLines = listOf(MemoLine(sku, 100, gross, 20000, 1)) + expected.applied.filter { it.kind == com.aktcl.aron.rules.DiscountKind.FREE_GOODS }.map { MemoLine(it.skuId, it.qtyBase, it.valueMtk, it.unitPriceMtk.takeIf { u -> u > 0 }, it.pricePerQty) }
        val totals = MemoMath.totals(expectedLines, expected.discountLines(), emptyList())
        assertTrue(expected.applied.isNotEmpty(), "the basket earns something")
        assertEquals(expected.applied.map { listOf(it.offerId, it.kind.wire, it.skuId, it.qtyBase, it.valueMtk) }, out.getValue("applied").jsonArray.map { a -> a.jsonObject.let { listOf(it.str("offer_id").toLong(), it.str("kind"), it.str("sku_id").toLong(), it.str("qty_base").toLong(), it.str("value_mtk").toLong()) } })
        val t = out.getValue("totals").jsonObject
        assertEquals(totals.grossMtk, t.str("gross_mtk").toLong()); assertEquals(totals.offerDiscountMtk, t.str("offer_discount_mtk").toLong()); assertEquals(totals.rawMtk, t.str("raw_mtk").toLong())
        assertEquals(totals.netMtk, t.str("net_mtk").toLong()); assertEquals(totals.roundAdjMtk, t.str("round_adj_mtk").toLong())
        assertEquals(gross, t.str("sale_gross_mtk").toLong()); assertEquals(2_000_000L, gross)
        assertEquals(t.str("offer_discount_mtk").toLong(), t.str("free_goods_value_mtk").toLong() + t.str("cash_discount_mtk").toLong())
        assertEquals(setOf(pct, free), out.getValue("offers_considered").jsonArray.map { it.jsonObject.str("offer_id").toLong() }.toSet())
        assertTrue(out.getValue("offers_considered").jsonArray.all { it.jsonObject.str("eligible") == "true" && it.jsonObject.str("source") == "campaign" })
        // a preview is repeatable: the same request twice is the same answer
        assertEquals(out.toString(), call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c)).obj().toString())
        // outside the offers' dates nothing applies; an outlet outside the offers' zone earns nothing
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, date = plus(60))).also { it.expect(HttpStatusCode.OK); assertEquals(0, it.obj().getValue("applied").jsonArray.size) }
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, outlet = fx["outletOther"]!!)).also { it.expect(HttpStatusCode.OK); assertEquals(0, it.obj().getValue("applied").jsonArray.size) }
        // active offers: a standalone active offer is considered with include_active; an offer of a PAUSED campaign is left out, as the phone bundle leaves it out
        val standalone = offer(offerBody(discount = "\"discount_bp\":200", qualifying = "[${q("sku", fx["s1"]!!)}]"))
        call(HttpMethod.Post, "/v1/admin/offers/$standalone/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
        val pausedOffer = offer(); val pausedCamp = campaign(super1, campBody(offers = listOf(pausedOffer))).cid()
        call(HttpMethod.Post, "/v1/admin/campaigns/$pausedCamp/submit", super2, transition("submit")).expect(HttpStatusCode.OK)
        val considered = suspend { call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(includeActive = true)).also { it.expect(HttpStatusCode.OK) }.obj().getValue("offers_considered").jsonArray.map { it.jsonObject.str("offer_id").toLong() } }
        assertTrue(standalone in considered() && pausedOffer in considered())
        call(HttpMethod.Post, "/v1/admin/campaigns/$pausedCamp/pause", super2, transition("pause")).expect(HttpStatusCode.OK)
        assertTrue(standalone in considered()); assertFalse(pausedOffer in considered())
        // validation: no offers named, both outlet and route, a duplicate SKU, an unknown SKU, a SKU with no price, a bad price type, an unknown member
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody()).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, lines = """[{"sku_id":${fx["s1"]},"qty_base":1},{"sku_id":${fx["s1"]},"qty_base":2}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, lines = """[{"sku_id":987654,"qty_base":1}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, lines = """[{"sku_id":${fx["s1"]},"qty_base":0}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, priceType = "cc")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, priceType = "gold")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, extra = ""","route_id":1""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, extra = ""","surprise":1""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = 987_654)).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        // reach: a TSO previews inside the zone and is refused an outlet of another; a brand user previews only the SKUs of the own brand; no write role is needed
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", env.tok("tso1001"), simBody(campaign = c)).expect(HttpStatusCode.OK)
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", env.tok("tso1001"), simBody(campaign = c, outlet = fx["outletOther"]!!)).expect(HttpStatusCode.Forbidden, "ERR_OUT_OF_SCOPE")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", tok("brand2001", Role.BRAND), simBody(campaign = c)).expect(HttpStatusCode.OK)
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", tok("brand2001", Role.BRAND), simBody(campaign = c, lines = """[{"sku_id":${fx["s2"]},"qty_base":10}]""")).expect(HttpStatusCode.Forbidden, "ERR_OUT_OF_SCOPE")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", tok("nat2001", Role.NATIONAL), simBody(campaign = c)).expect(HttpStatusCode.OK)
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", env.tok("sr1001"), simBody(campaign = c)).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", adminNone, simBody(campaign = c)).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
    }

    // ------------------------------------------------------------------------------------------------ clone

    @Test
    fun aCloneIsANewDraftWithCopiedOffersShiftedDatesAndTheSourceUntouched() = env.app(approvals = true) {
        val o1 = offer(offerBody(from = plus(1), to = plus(20))); val o2 = offer(offerBody(qualifying = "[${q("sku", fx["s2"]!!)}]", from = plus(5), to = plus(30)))
        val src = campaign(super1, campBody(offers = listOf(o1, o2), limits = """{"cap_kind":"uses_per_outlet","cap_value":2,"cap_reset":"daily"}"""))
        call(HttpMethod.Post, "/v1/admin/campaigns/${src.cid()}/submit", super2, transition("submit")).expect(HttpStatusCode.OK)
        val code = "CL-" + uuid().take(8); val request = uuid()
        val body = """{"request_uuid":"$request","reason":"$why","code":"$code","name_en":"Cloned campaign","valid_from":"${plus(100)}","valid_to":"${plus(140)}"}"""
        val r = call(HttpMethod.Post, "/v1/admin/campaigns/${src.cid()}/clone", adminW, body)
        r.expect(HttpStatusCode.Created)
        val c = r.obj()
        assertEquals("draft", c.str("status")); assertEquals(code, c.str("code")); assertEquals(src.cid().toString(), c.str("cloned_from")); assertEquals(2, c.offerIds().size)
        assertEquals("uses_per_outlet", c.getValue("limits").jsonObject.str("cap_kind"))
        assertEquals(listOf("draft", "draft"), c.getValue("offers").jsonArray.map { it.jsonObject.str("status") })
        assertEquals(listOf("$code-1", "$code-2"), c.getValue("offers").jsonArray.map { it.jsonObject.str("code") })
        // dates move by the same number of days as the period (100) and stay inside the new period
        assertEquals(plus(101), c.getValue("offers").jsonArray[0].jsonObject.str("valid_from")); assertEquals(plus(120), c.getValue("offers").jsonArray[0].jsonObject.str("valid_to"))
        assertEquals(plus(105), c.getValue("offers").jsonArray[1].jsonObject.str("valid_from")); assertEquals(plus(130), c.getValue("offers").jsonArray[1].jsonObject.str("valid_to"))
        // the source is untouched; the clone's offers are separate rows, in only the clone
        val after = call(HttpMethod.Get, "/v1/admin/campaigns/${src.cid()}", adminR).obj()
        assertEquals("approved", after.str("status")); assertEquals(listOf(o1, o2), after.offerIds())
        assertEquals(listOf("active", "active"), after.getValue("offers").jsonArray.map { it.jsonObject.str("status") })
        assertEquals(1, count("SELECT count(*) FROM app.campaign_event WHERE campaign_id = ${c.cid()} AND event = 'clone'"))
        // a retry answers the first result and clones nothing twice; the same code again is 409; a period too short for an offer is 400
        call(HttpMethod.Post, "/v1/admin/campaigns/${src.cid()}/clone", adminW, body).also { it.expect(HttpStatusCode.Created); assertEquals(c.cid(), it.obj().cid()) }
        assertEquals(2, count("SELECT count(*) FROM app.offer WHERE code LIKE '$code-%'"))
        call(HttpMethod.Post, "/v1/admin/campaigns/${src.cid()}/clone", adminW, body.replace(request, uuid())).expect(HttpStatusCode.Conflict, "ERR_MASTER_DUPLICATE_CODE")
        call(HttpMethod.Post, "/v1/admin/campaigns/${src.cid()}/clone", adminW, """{"request_uuid":"${uuid()}","reason":"$why","code":"CL-${uuid().take(8)}","valid_from":"${plus(100)}","valid_to":"${plus(101)}"}""").also { it.expect(HttpStatusCode.BadRequest); assertEquals("clone_period_too_short", it.errorCode()) }
        call(HttpMethod.Post, "/v1/admin/campaigns/999999/clone", adminW, """{"request_uuid":"${uuid()}","reason":"$why","code":"CL-${uuid().take(8)}","valid_from":"${plus(100)}","valid_to":"${plus(140)}"}""").expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        // the clone is a normal draft: it can be edited and published like any other
        call(HttpMethod.Post, "/v1/admin/campaigns/${c.cid()}/submit", super3, transition("submit")).also { it.expect(HttpStatusCode.OK); assertEquals("scheduled", it.obj().str("phase")) }
    }

    /**
     * Lane audience-rules: an offer may name ONE audience version, and only one whose frozen run is complete (`audience_not_ready`, `one_audience_only`); the preview judges an
     * audience offer by the outlet's membership, and a route-only preview, which has no outlet to judge, says so in a warning instead of a silent "not eligible".
     */
    @Test
    fun anOfferNamesOneReadyAudienceAndThePreviewJudgesItByTheOutletsMembership() = env.app(approvals = true) {
        fun audience(key: String, run: String?, member: Long?): Long {
            sql("INSERT INTO app.audience_def (def_key) VALUES ('$key')")
            sql(
                "INSERT INTO app.audience_def_version (audience_def_id, version, label_en, tree, lookback_months, content_sha256, change_reason, request_uuid) " +
                    "SELECT id, 1, 'Audience $key', CAST('{\"op\":\"all\",\"items\":[{\"measure\":\"sku_qty\",\"ids\":[${fx["s1"]}],\"mode\":\"total\",\"threshold\":1}]}' AS jsonb), 1, sha256(''::bytea), " +
                    "'Seeded by the test', CAST('${uuid()}' AS uuid) FROM app.audience_def WHERE def_key = '$key'",
            )
            val vid = scalar("SELECT v.id FROM app.audience_def_version v JOIN app.audience_def d ON d.id = v.audience_def_id WHERE d.def_key = '$key'").toLong()
            if (run != null) sql(
                "INSERT INTO app.audience_run (audience_version_id, as_of_month, window_from, window_to, status, refusal_code, member_count, evaluated_outlets, members_sha256) " +
                    "SELECT $vid, m, CAST(m - interval '1 month' AS date), m, '$run', ${if (run == "refused") "'mixed_units'" else "NULL"}, ${if (member == null) 0 else 1}, 1, sha256(''::bytea) " +
                    "FROM (SELECT CAST(date_trunc('month', now()) AS date) AS m) x",
            )
            if (member != null) sql("INSERT INTO app.audience_member (run_id, outlet_id, evidence) SELECT id, $member, CAST('{\"n\":1,\"leaves\":[]}' AS jsonb) FROM app.audience_run WHERE audience_version_id = $vid")
            return vid
        }
        val zone = s("zone", fx["zMir"]!!)
        val member = fx["outletMir"]!!
        val ready = audience("camp_ready", "complete", member); val second = audience("camp_second", "complete", null)
        val noRun = audience("camp_norun", null, null); val refused = audience("camp_refused", "refused", null)
        // the write: a version with no run, or with a refused one, cannot be named; neither can a second audience or an unknown one
        for (v in listOf(noRun, refused)) {
            val r = call(HttpMethod.Post, "/v1/admin/offers", super1, offerBody(scope = "[$zone,${s("audience", v)}]"))
            assertEquals(HttpStatusCode.BadRequest, r.status, r.bodyAsText()); assertEquals("audience_not_ready", r.errorCode()); assertEquals("body.scope[0]", r.pointer())   // the stored scope is ordered by node type, so the audience node comes before the zone
        }
        val two = call(HttpMethod.Post, "/v1/admin/offers", super1, offerBody(scope = "[$zone,${s("audience", ready)},${s("audience", second)}]"))
        assertEquals(HttpStatusCode.BadRequest, two.status, two.bodyAsText()); assertEquals("one_audience_only", two.errorCode()); assertEquals("body.scope[1]", two.pointer())
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, "/v1/admin/offers", super1, offerBody(scope = "[$zone,${s("audience", 987_654_321L)}]")).status)
        // the preview: the member outlet gets the discount, an outlet outside the audience does not, and a route has no outlet to judge
        val offerId = offer(offerBody(scope = "[$zone,${s("audience", ready)}]"))
        val c = campaign(super1, campBody(offers = listOf(offerId))).cid()
        val byMember = call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c)).also { it.expect(HttpStatusCode.OK) }.obj()
        assertEquals(listOf(offerId), byMember.getValue("applied").jsonArray.map { it.jsonObject.str("offer_id").toLong() })
        assertTrue("audience_offer_needs_outlet" !in byMember.getValue("warnings").jsonArray.map { it.jsonPrimitive.content })
        val other = scalar("SELECT id FROM app.outlet WHERE zone_id = ${fx["zMir"]} AND id <> $member AND route_id IS NOT NULL ORDER BY id LIMIT 1").toLong()
        call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, simBody(campaign = c, outlet = other)).also { it.expect(HttpStatusCode.OK); assertEquals(0, it.obj().getValue("applied").jsonArray.size) }
        val route = scalar("SELECT route_id FROM app.outlet WHERE id = $member").toLong()
        val byRoute = call(HttpMethod.Post, "/v1/admin/campaigns/simulate", super2, """{"date":"${plus(2)}","price_type":"outlet","route_id":$route,"lines":[{"sku_id":${fx["s1"]},"qty_base":100}],"campaign_id":$c}""")
            .also { it.expect(HttpStatusCode.OK) }.obj()
        assertEquals(0, byRoute.getValue("applied").jsonArray.size)
        assertTrue("audience_offer_needs_outlet" in byRoute.getValue("warnings").jsonArray.map { it.jsonPrimitive.content })
    }
}
