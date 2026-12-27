package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.AccessTokenVerifier
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.PlatformContext
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.platform.ScopeVersionLookup
import com.aktcl.aron.backend.platform.installAronPlatform
import com.aktcl.aron.contract.Role
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.Instant
import java.time.LocalDate
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Discount-programme portal API (lane portal-discount-api, train 2; D-DISC-API-04): /v1/admin/offers for the six operations of
 * contract 1.12.1. The writes (create, update, status) each have a happy path, 400, 403, 409 and replay case (update also 412 and 404, status
 * also 404); the three reads have a happy path, 400 on a bad query or path, 403 and 404 and no 409 or replay (they change nothing); the scope matrix runs the seven portal
 * levels (SUPERADMIN, ADMIN, NATIONAL, BRAND, WM, DMO, TSO) and the refused roles (SR, AMO, SUPPORT, ANALYST) through the real
 * guard (PortalLevels and AdminModules run exactly as in production).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminOffersTest {
    private lateinit var env: SeededAdminDb
    private val reaches = ConcurrentHashMap<Long, Reach>()
    private val base = RegistryDefaults(overrides = mapOf("cfg.api.rl.user_per_min" to JsonPrimitive(50000)))
    private lateinit var ids: Map<String, Long>
    private val fx = HashMap<String, Long>()

    private fun sql(q: String) = env.fresh.db.jdbi.useHandle<Exception> { it.execute(q) }
    private fun scalar(q: String): String = env.scalar(q) ?: error("no row for: $q")
    private fun count(q: String) = scalar(q).toInt()

    private val from get() = scalar("SELECT ((now() AT TIME ZONE 'Asia/Dhaka')::date + 1)::text")
    private val to get() = scalar("SELECT ((now() AT TIME ZONE 'Asia/Dhaka')::date + 30)::text")
    private val past get() = scalar("SELECT ((now() AT TIME ZONE 'Asia/Dhaka')::date - 5)::text")
    private val longAgo get() = scalar("SELECT ((now() AT TIME ZONE 'Asia/Dhaka')::date - 40)::text")

    @BeforeAll
    fun setUp() {
        env = SeededAdminDb()
        listOf("nat3001" to "NATIONAL", "brand3001" to "BRAND", "brand3002" to "BRAND", "wm3001" to "WM", "dmo3001" to "DMO", "tso3001" to "TSO", "tso3002" to "TSO", "tso3003" to "TSO",
            "amo3001" to "AMO", "support3001" to "SUPPORT", "analyst3001" to "ANALYST", "admin3001" to "ADMIN", "admin3002" to "ADMIN", "admin3003" to "ADMIN", "superadmin3001" to "SUPERADMIN", "superadmin3002" to "SUPERADMIN").forEach { (u, r) ->
            sql("INSERT INTO app.app_user (username, full_name, role, locale, pilot, must_change_password) VALUES ('$u', '$u', '$r', 'en', true, false)")
        }
        ids = env.fresh.db.jdbi.withHandle<Map<String, Long>, Exception> { h -> h.createQuery("SELECT username, id FROM app.app_user").map { rs, _ -> rs.getString(1) to rs.getLong(2) }.list().toMap() }
        // Geography: A is the seed (Z-MIR); O is a second territory of the same division; B is a separate wing, division, territory, zone and route.
        sql("INSERT INTO app.wing (code, name) VALUES ('W-B', 'Wing B')")
        sql("INSERT INTO app.division (code, name, wing_id) SELECT 'D-B', 'Division B', id FROM app.wing WHERE code = 'W-B'")
        sql("INSERT INTO app.territory (code, name, division_id) SELECT 'T-B', 'Territory B', id FROM app.division WHERE code = 'D-B'")
        sql("INSERT INTO app.zone (code, name, territory_id) SELECT 'Z-B', 'Zone B', id FROM app.territory WHERE code = 'T-B'")
        sql("INSERT INTO app.route (code, name, zone_id, kind, visit_kind, visit_days_mask) SELECT 'R-B', 'Route B', id, 'sr', 'daily', 127 FROM app.zone WHERE code = 'Z-B'")
        fx["zoneA"] = scalar("SELECT id FROM app.zone WHERE code = 'Z-MIR'").toLong()
        fx["zoneO"] = scalar("SELECT id FROM app.zone WHERE code = 'Z-OTHER'").toLong()
        fx["zoneB"] = scalar("SELECT id FROM app.zone WHERE code = 'Z-B'").toLong()
        fx["terO"] = scalar("SELECT id FROM app.territory WHERE code = 'T-OTHER'").toLong()
        fx["divB"] = scalar("SELECT id FROM app.division WHERE code = 'D-B'").toLong()
        fx["wingB"] = scalar("SELECT id FROM app.wing WHERE code = 'W-B'").toLong()
        fx["wingA"] = scalar("SELECT d.wing_id FROM app.zone z JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE z.code = 'Z-MIR'").toLong()
        fx["routeA"] = scalar("SELECT min(id) FROM app.route WHERE zone_id = ${fx["zoneA"]}").toLong()
        fx["routeB"] = scalar("SELECT id FROM app.route WHERE code = 'R-B'").toLong()
        sql("INSERT INTO app.sub_channel (channel, code, name) VALUES ('GT', 'SC-T', 'Sub channel T')")
        fx["subCh"] = scalar("SELECT id FROM app.sub_channel WHERE code = 'SC-T'").toLong()
        // Products: category > segment > brands b1 and b2 > variants v1, v2 > SKUs s1, s2.
        sql("INSERT INTO app.product_node (level, code, name) VALUES ('category', 'C-OFF', 'Offer category')")
        sql("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'segment', id, 'S-OFF', 'Offer segment' FROM app.product_node WHERE code = 'C-OFF'")
        for (b in listOf("1", "2")) {
            sql("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'brand', id, 'B-OFF$b', 'Offer brand $b' FROM app.product_node WHERE code = 'S-OFF'")
            sql("INSERT INTO app.product_node (level, parent_id, code, name) SELECT 'variant', id, 'V-OFF$b', 'Offer variant $b' FROM app.product_node WHERE code = 'B-OFF$b'")
            sql("INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default, report_unit) SELECT 'SKU-OFF$b', id, 'cigarette', 'Sku $b', 'S$b', 'stick', ${if (b == "1") 20 else 10}, 'stick', 'stick' FROM app.product_node WHERE code = 'V-OFF$b'")
            fx["b$b"] = scalar("SELECT id FROM app.product_node WHERE code = 'B-OFF$b'").toLong()
            fx["v$b"] = scalar("SELECT id FROM app.product_node WHERE code = 'V-OFF$b'").toLong()
            fx["s$b"] = scalar("SELECT id FROM app.sku WHERE code = 'SKU-OFF$b'").toLong()
        }
        fx["cat"] = scalar("SELECT id FROM app.product_node WHERE code = 'C-OFF'").toLong()
        sql("INSERT INTO app.user_brand_scope (user_id, brand_id) VALUES (${ids.getValue("brand3001")}, ${fx["b1"]})")
        val date = java.time.LocalDate.of(2000, 1, 1)
        fun reach(user: String, role: Role, zones: Set<Long>, routes: Set<Long>) {
            reaches[ids.getValue(user)] = Reach(ids.getValue(user), role, date, false, zones, routes, false, emptyList())
        }
        reach("wm3001", Role.WM, setOf(fx["zoneA"]!!, fx["zoneO"]!!), emptySet())
        reach("dmo3001", Role.DMO, setOf(fx["zoneB"]!!), emptySet())
        reach("tso3001", Role.TSO, setOf(fx["zoneA"]!!), emptySet())
        reach("tso3002", Role.TSO, emptySet(), setOf(fx["routeB"]!!))
        reach("tso3003", Role.TSO, emptySet(), emptySet())
    }

    @AfterAll
    fun tearDown() = env.close()

    // ------------------------------------------------------------------------------------------------ plumbing

    private val phoneDevice = UUID.randomUUID().toString()

    private fun tok(user: String, role: Role, modules: Map<String, String>? = null, flavour: String = "web"): String {
        // wall-clock-ok: token validity window against the app guard, which verifies with the system clock
        val now = Instant.now()
        val b = JWTClaimsSet.Builder().issuer("aron").audience("aron-api").subject(ids.getValue(user).toString()).claim("uname", user)
            .claim("role", role.wire).claim("sv", 1L).claim("flv", flavour).claim("perm", emptyList<String>()).claim("pii", false)
            .claim("amr", if (role.wire in listOf("ADMIN", "SUPERADMIN", "SUPPORT")) listOf("pwd", "mfa") else listOf("pwd"))
            .issueTime(Date.from(now)).notBeforeTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(900))).jwtID(UUID.randomUUID().toString())
        if (modules != null) b.claim("modules", modules)
        if (flavour != "web") b.claim("dvu", phoneDevice).claim("did", 1L)
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES256).keyID("t").build(), b.build()).apply { sign(TestTokens.keys.signer) }.serialize()
    }

    private val super1 get() = tok("superadmin1001", Role.SUPERADMIN)
    /** A second SUPERADMIN: the checker of every activation here (super1 makes the offers; maker is not checker). */
    private val super2 get() = tok("superadmin3001", Role.SUPERADMIN)
    private val super3 get() = tok("superadmin3002", Role.SUPERADMIN)
    private val adminW get() = tok("admin3001", Role.ADMIN, mapOf("discounts" to "w"))
    private val adminR get() = tok("admin3002", Role.ADMIN, mapOf("discounts" to "r"))
    private val adminNone get() = tok("admin3003", Role.ADMIN, mapOf("prices" to "w", "targets" to "w"))

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            installAronPlatform(PlatformContext(AronClock.SYSTEM, base, { "00000000-0000-0000-0000-000000000000" }))
            val guard = AuthGuardDeps(AccessTokenVerifier(TestTokens.keys), object : ScopeVersionLookup {
                override fun current(userId: Long): Long = 1
                override fun rolePermissions(role: String): Set<String> = emptySet()
                override fun portalGrantsLive(): Boolean = true
            }, base)
            val resolver = ReachResolver { userId, role, _, date -> reaches[userId] ?: Reach(userId, role, date, true, emptySet(), emptySet(), false, emptyList()) }
            routing { route("/v1") { adminOffersRoutes(AdminOffersDeps(env.fresh.db, resolver, guard)) } }
        }
        block()
    }

    private fun uuid() = UUID.randomUUID().toString()
    private val seq = java.util.concurrent.atomic.AtomicInteger()
    private fun code() = "OFF-" + seq.incrementAndGet() + "-" + uuid().take(4)
    private val why = "Approved in the discount committee"

    /** A create body; [extra] members are appended raw (JSON fragments). */
    private fun createBody(code: String = code(), request: String = uuid(), type: String = "pct_discount", discount: String = "\"discount_bp\":500", qualifying: String = "[]", scope: String = "[]",
                           validFrom: String = from, validTo: String = to, extra: String = "") =
        """{"request_uuid":"$request","code":"$code","group_code":"CAMP-1","offer_type":"$type","level":"line","title_en":"Title $code","valid_from":"$validFrom","valid_to":"$validTo",$discount,"qualifying":$qualifying,"scope":$scope,"stacking":"exclusive","change_reason":"$why"$extra}"""

    private suspend fun ApplicationTestBuilder.call(method: HttpMethod, path: String, token: String, body: String? = null, ifMatch: Int? = null) = send(method, path, token, body, ifMatch)

    private suspend fun ApplicationTestBuilder.create(token: String, body: String = createBody()): HttpResponse = call(HttpMethod.Post, "/v1/admin/offers", token, body)
    private suspend fun ApplicationTestBuilder.createId(body: String): Long {
        val r = create(super1, body)
        assertEquals(HttpStatusCode.Created, r.status, r.status.toString())
        return r.obj().getValue("id").jsonPrimitive.content.toLong()
    }

    private fun q(level: String, id: Long) = """{"product_level":"$level","product_id":$id}"""
    private fun s(type: String, id: Long) = """{"node_type":"$type","node_id":$id}"""

    private suspend fun HttpResponse.problem(): Pair<String, String> = obj().let { it.getValue("code").jsonPrimitive.content to (it["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("pointer")?.jsonPrimitive?.content ?: "") }
    private suspend fun HttpResponse.expect(status: HttpStatusCode, code: String? = null, pointer: String? = null) {
        val text = bodyTextSafe()
        assertEquals(status, this.status, text)
        if (code != null || pointer != null) { val (c, p) = problem(); if (code != null) assertEquals(code, c, text); if (pointer != null) assertEquals(pointer, p, text) }
    }
    private suspend fun HttpResponse.bodyTextSafe() = bodyAsText()

    // ------------------------------------------------------------------------------------------------ createOffer

    @Test
    fun createMakesADraftVersionOneWithItsAuditRowAndSkuUnits() = app {
        val code = code()
        val r = create(adminW, createBody(code, type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"reward_qty_base":10,"threshold_qty_base":100""", qualifying = "[${q("sku", fx["s1"]!!)},${q("sku", fx["s2"]!!)}]", scope = "[${s("zone", fx["zoneA"]!!)}]"))
        r.expect(HttpStatusCode.Created)
        assertTrue(r.headers["ETag"]!!.matches(Regex("^\"[0-9]+\"$")))
        val o = r.obj()
        assertEquals("draft", o.getValue("status").jsonPrimitive.content)
        assertEquals(1, o.getValue("version_no").jsonPrimitive.content.toInt())
        assertEquals(code, o.getValue("code").jsonPrimitive.content)
        assertEquals(10, o.getValue("reward_qty_base").jsonPrimitive.content.toInt())
        // The pack size of the reward SKU (10) and of the qualifying SKU (20) travel with the offer for field-unit display.
        assertEquals(listOf(fx["s1"]!! to 20, fx["s2"]!! to 10), o.getValue("sku_units").jsonArray.map { it.jsonObject.getValue("sku_id").jsonPrimitive.content.toLong() to it.jsonObject.getValue("pack_factor").jsonPrimitive.content.toInt() })
        assertEquals(listOf("pack", "pack"), o.getValue("sku_units").jsonArray.map { it.jsonObject.getValue("field_unit").jsonPrimitive.content }, "cigarette SKUs are counted in packs (packets)")
        assertEquals(listOf("pack", "pack", "pack", "dozen", "piece"), listOf("cigarette", "bidi", "lighter", "match", "other").map { fieldUnitOf(it, "piece") })
        assertEquals("stick", fieldUnitOf("other", "stick"), "any other category keeps the SKU's own base unit")
        val id = o.getValue("id").jsonPrimitive.content
        assertEquals(1, count("SELECT count(*) FROM app.offer_version WHERE offer_id = $id"))
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer' AND entity_id = '$id' AND action = 'create' AND reason = '$why'"))
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $id"))
        // GET shows the same offer; the dw view sees it as not effective (draft).
        call(HttpMethod.Get, "/v1/admin/offers/$id", super1).expect(HttpStatusCode.OK)
        assertEquals("f", scalar("SELECT is_effective FROM dw.v_offer WHERE offer_id = $id"))
    }

    /** D-PROMO-V1-03 (S-PROMO1): free goods are the SAME product as the bought goods in v1; a reward SKU the offer does not qualify on is refused at publish with its own code and a Bangla + English message. */
    /** The server answers a tier with every benefit member (the unused ones null); compare the tiers without the nulls, `to_qty_base` kept as a value. */
    private fun tiersEq(expected: String, actual: kotlinx.serialization.json.JsonElement) {
        fun norm(e: kotlinx.serialization.json.JsonElement) = JsonArray(e.jsonArray.map { t -> JsonObject(t.jsonObject.filterKeys { k -> k == "to_qty_base" || t.jsonObject.getValue(k) !is JsonNull }.let { m -> if ("to_qty_base" in m) m else m + ("to_qty_base" to JsonNull) }) })
        assertEquals(norm(kotlinx.serialization.json.Json.parseToJsonElement(expected)), norm(actual))
    }

    /** D-PROMO-SLAB-01: the old `rule` member stays unknown (400); quantity tiers are the `tiers` member, stored and returned in every read. */
    @Test
    fun aRuleMemberStaysRefusedAndTiersAreStoredAndReturned() = app {
        val slab = ""","rule":{"slabs":[{"from_qty_base":20,"bp":300}]}"""
        create(adminW, createBody(extra = slab)).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        val tiers = """[{"from_qty_base":20,"to_qty_base":39,"discount_bp":100},{"from_qty_base":40,"to_qty_base":null,"discount_bp":300}]"""
        val r = create(adminW, createBody(discount = """"tiers":$tiers""", qualifying = "[${q("sku", fx["s1"]!!)}]"))
        r.expect(HttpStatusCode.Created)
        val o = r.obj()
        val id = o.getValue("id").jsonPrimitive.content
        tiersEq(tiers, o.getValue("tiers"))
        assertTrue(o["discount_bp"] == null || o["discount_bp"].toString() == "null", "a tiered version has no flat rate")
        // jsonb keeps its own key order, so the stored rule is compared as JSON
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement("""{"tiers":$tiers}"""), kotlinx.serialization.json.Json.parseToJsonElement(scalar("SELECT rule::text FROM app.offer_version WHERE offer_id = $id")))
        call(HttpMethod.Get, "/v1/admin/offers/$id", super1).also { it.expect(HttpStatusCode.OK); tiersEq(tiers, it.obj().getValue("tiers")) }
        call(HttpMethod.Get, "/v1/admin/offers/$id/versions", super1).also { it.expect(HttpStatusCode.OK); tiersEq(tiers, it.obj().getValue("items").jsonArray.first().jsonObject.getValue("tiers")) }
        // a flat offer carries an empty list
        create(adminW).also { it.expect(HttpStatusCode.Created); assertEquals(0, it.obj().getValue("tiers").jsonArray.size) }
        // a replay of the same call answers the first result with the tiers
        val body = createBody(discount = """"tiers":$tiers""")
        val first = create(adminW, body); first.expect(HttpStatusCode.Created)
        create(adminW, body).also { it.expect(HttpStatusCode.Created); assertEquals(first.obj().getValue("id"), it.obj().getValue("id")) }
    }

    /** D-PROMO-SLAB-01: the tier rules are judged on the server at save (the same shared validation as the vectors), each refusal naming the tier and the member. */
    @Test
    fun tiersThatOverlapLeaveAGapOrMixAFlatRateAreRefusedAtSave() = app {
        fun tiers(vararg t: String) = """"tiers":[${t.joinToString(",")}]"""
        fun bp(f: Long, t: Long?, v: Int) = """{"from_qty_base":$f,"to_qty_base":${t ?: "null"},"discount_bp":$v}"""
        suspend fun refuse(body: String, code: String, pointer: String) {
            val r = create(adminW, body); r.expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", pointer)
            assertEquals(code, r.obj().getValue("errors").jsonArray.first().jsonObject.getValue("code").jsonPrimitive.content, pointer)
        }
        refuse(createBody(discount = tiers(bp(10, 50, 100), bp(50, null, 300))), "tier_overlap", "body.tiers[1].from_qty_base")
        refuse(createBody(discount = tiers(bp(10, 49, 100), bp(51, null, 300))), "tier_gap", "body.tiers[1].from_qty_base")
        refuse(createBody(discount = tiers(bp(10, 49, 100), bp(50, 99, 300))), "tier_last_not_open", "body.tiers[1].to_qty_base")
        refuse(createBody(discount = tiers(bp(50, null, 100), bp(10, null, 300))), "tiers_not_ascending", "body.tiers[1].from_qty_base")
        refuse(createBody(discount = tiers(bp(10, null, 100)) + ""","discount_bp":500"""), "not_applicable_with_tiers", "body.discount_bp")
        refuse(createBody(discount = tiers(bp(10, null, 100)) + ""","threshold_qty_base":5"""), "threshold_not_applicable_with_tiers", "body.threshold_qty_base")
        refuse(createBody(discount = tiers("""{"from_qty_base":10,"to_qty_base":null,"discount_mtk_per_unit":5}""")), "tier_benefit_required", "body.tiers[0].discount_bp")
        refuse(createBody(discount = tiers("""{"from_qty_base":10,"to_qty_base":null,"discount_bp":5,"color":1}""")), "unknown_field", "body.tiers[0].color")
        refuse(createBody(discount = tiers("""{"to_qty_base":null,"discount_bp":5}""")), "required", "body.tiers[0].from_qty_base")
        refuse(createBody(discount = tiers(bp(10, null, 10_001))), "out_of_range", "body.tiers[0].discount_bp")
        refuse(createBody(discount = """"tiers":"x""""), "not_an_array", "body.tiers")
        // whole packs: SKU 1 is 20 per pack, so a tier cannot start at 30
        refuse(createBody(discount = tiers(bp(30, null, 100)), qualifying = "[${q("sku", fx["s1"]!!)}]"), "not_a_multiple_of_pack_factor", "body.tiers[0].from_qty_base")
        create(adminW, createBody(discount = tiers(bp(40, null, 100)), qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.Created)
        // free goods: the block is the threshold, a reward above it is refused, tiers carry the reward and no flat reward may sit beside them
        val free = """"reward_sku_id":${fx["s1"]},"threshold_qty_base":40"""
        fun fr(f: Long, t: Long?, v: Int) = """{"from_qty_base":$f,"to_qty_base":${t ?: "null"},"reward_qty_base":$v}"""
        create(adminW, createBody(type = "free_qty", discount = free + "," + tiers(fr(40, 79, 20), fr(80, null, 40)), qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.Created)
        refuse(createBody(type = "free_qty", discount = free + "," + tiers(fr(40, null, 60)), qualifying = "[${q("sku", fx["s1"]!!)}]"), "exceeds_threshold", "body.tiers[0].reward_qty_base")
        refuse(createBody(type = "free_qty", discount = free + "," + tiers(fr(20, null, 20)), qualifying = "[${q("sku", fx["s1"]!!)}]"), "tier_below_threshold", "body.tiers[0].from_qty_base")
        refuse(createBody(type = "free_qty", discount = free + ""","reward_qty_base":20,""" + tiers(fr(40, null, 20)), qualifying = "[${q("sku", fx["s1"]!!)}]"), "not_applicable_with_tiers", "body.reward_qty_base")
        // the same-SKU rule still holds with tiers
        refuse(createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"threshold_qty_base":40,""" + tiers(fr(40, null, 10)), qualifying = "[${q("sku", fx["s1"]!!)}]"), "reward_not_a_qualifying_sku", "body.reward_sku_id")
    }

    /** D-PROMO-SLAB-01: an edit of a draft can change the tiers, switch to a flat rate and back; each edit is a new version and the tier list is part of "nothing changed". */
    @Test
    fun aDraftsTiersCanBeEditedAndTheEditIsANewVersion() = app {
        val id = createId(createBody(discount = """"tiers":[{"from_qty_base":10,"to_qty_base":null,"discount_bp":100}]"""))
        fun etag() = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        val two = """[{"from_qty_base":10,"to_qty_base":49,"discount_bp":100},{"from_qty_base":50,"to_qty_base":null,"discount_bp":300}]"""
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","tiers":$two,"change_reason":"$why"}""", etag()).also {
            it.expect(HttpStatusCode.OK); tiersEq(two, it.obj().getValue("tiers")); assertEquals(2, it.obj().getValue("version_no").jsonPrimitive.content.toInt())
        }
        // the same tiers again change nothing
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","tiers":$two,"change_reason":"$why"}""", etag()).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body")
        // a bad edit over stored tiers is refused with the same codes
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","tiers":[{"from_qty_base":10,"to_qty_base":50,"discount_bp":100},{"from_qty_base":50,"to_qty_base":null,"discount_bp":300}],"change_reason":"$why"}""", etag())
            .expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.tiers[1].from_qty_base")
        // a flat rate beside the stored tiers is refused until the tiers are removed
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","discount_bp":500,"change_reason":"$why"}""", etag()).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.discount_bp")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","tiers":null,"discount_bp":500,"change_reason":"$why"}""", etag()).also {
            it.expect(HttpStatusCode.OK); assertEquals(0, it.obj().getValue("tiers").jsonArray.size); assertEquals(500, it.obj().getValue("discount_bp").jsonPrimitive.content.toInt())
        }
        assertEquals(3, count("SELECT count(*) FROM app.offer_version WHERE offer_id = $id"))
        assertEquals("{}", scalar("SELECT rule::text FROM app.offer_version WHERE offer_id = $id AND version_no = 3"))
    }

    /** D-PROMO-SLAB-01: the database keeps the tier shape coherent even for a row written around the API (V0215). */
    @Test
    fun theDatabaseRefusesATieredVersionWithAFlatRateOrNoRateAtAll() {
        sql("INSERT INTO app.offer (code, group_code, status) VALUES ('TIER-DB', 'TEST', 'draft')")
        val oid = scalar("SELECT id FROM app.offer WHERE code = 'TIER-DB'").toLong()
        val head = "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, stacking, rule"
        val tail = "'exclusive'"
        fun insert(cols: String, vals: String, rule: String) = sql("$head$cols) VALUES ($oid, ${seq.incrementAndGet()}, 'pct_discount', 'line', 't', DATE '$from', DATE '$to', $tail, '$rule'::jsonb$vals)")
        fun refusal(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.let { e -> generateSequence(e) { it.cause }.joinToString(" | ") { it.message.orEmpty() } } ?: "accepted"
        val tiers = """{"tiers":[{"from_qty_base":10,"to_qty_base":null,"discount_bp":100}]}"""
        insert("", "", tiers)                                    // tiers and no flat rate: accepted
        insert(", discount_bp", ", 500", "{}")                   // the plain flat rule is unchanged
        assertTrue(refusal { insert("", "", "{}") }.contains("offer_version_pct_rate"), "a percent version needs a rate or tiers")
        assertTrue(refusal { insert(", discount_bp", ", 300", tiers) }.contains("offer_version_tiers_exclusive"), "tiers and a flat rate together")
        assertTrue(refusal { insert("", "", """{"tiers":[]}""") }.contains("offer_version"), "an empty tier list")
    }

    @Test
    fun aCrossSkuFreeGoodsRewardIsRefusedAtPublishAndAStoredDraftCannotBeActivated() = app {
        val body = createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"reward_qty_base":10,"threshold_qty_base":100""", qualifying = "[${q("sku", fx["s1"]!!)}]")
        val r = create(adminW, body)
        r.expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.reward_sku_id")
        val err = r.obj().getValue("errors").jsonArray.first().jsonObject
        assertEquals("reward_not_a_qualifying_sku", err.getValue("code").jsonPrimitive.content)
        val msg = err.getValue("message").jsonPrimitive.content
        assertTrue(msg.contains("same product") && msg.contains("বিনামূল্যের"), msg)
        // the same reward on a qualifying brand/variant, or with no product list (every product), is accepted
        create(adminW, createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s1"]},"reward_qty_base":20,"threshold_qty_base":100""", qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.Created)
        create(adminW, createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"reward_qty_base":10,"threshold_qty_base":100""", qualifying = "[]")).expect(HttpStatusCode.Created)
        // a draft stored before the rule (written straight to the tables) cannot be activated either
        sql("INSERT INTO app.offer (code, group_code, status) VALUES ('OLD-CROSS', 'TEST', 'draft')")
        val oid = scalar("SELECT id FROM app.offer WHERE code = 'OLD-CROSS'").toLong()
        sql(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, threshold_qty_base, reward_sku_id, reward_qty_base, stacking) " +
                "VALUES ($oid, 1, 'free_qty', 'line', 'old', DATE '$from', DATE '$to', 100, ${fx["s2"]}, 10, 'exclusive')",
        )
        sql("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) SELECT id, 'sku', ${fx["s1"]} FROM app.offer_version WHERE offer_id = $oid")
        sql("UPDATE app.offer SET current_version_id = (SELECT id FROM app.offer_version WHERE offer_id = $oid) WHERE id = $oid")
        call(HttpMethod.Post, "/v1/admin/offers/$oid/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""")
            .expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "reward_sku_id")
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $oid"))
    }

    @Test
    fun createRefusesWhatTheV0003ChecksAndTheV1LimitsRefuse() = app {
        val offersBefore = count("SELECT count(*) FROM app.offer")
        val bad = listOf(
            "missing request_uuid" to createBody().replace(Regex("\"request_uuid\":\"[^\"]+\","), "") to "body.request_uuid",
            "request_uuid not v4" to createBody(request = "123e4567-e89b-12d3-a456-426614174000") to "body.request_uuid",
            "code pattern" to createBody(code = "-bad code") to "body.code",
            "valid_to before valid_from" to createBody(validFrom = to, validTo = from) to "body.valid_to",
            "pct without discount_bp" to createBody(discount = """"threshold_qty_base":5""") to "body.discount_bp",
            "pct with a money rate" to createBody(discount = """"discount_bp":500,"discount_mtk_per_unit":100""") to "body.discount_mtk_per_unit",
            "amount without a rate" to createBody(type = "amount_per_unit", discount = """"threshold_qty_base":5""") to "body.discount_mtk_per_unit",
            "amount with bp" to createBody(type = "amount_per_unit", discount = """"discount_mtk_per_unit":100,"discount_bp":5""") to "body.discount_bp",
            "free_qty without a reward" to createBody(type = "free_qty", discount = """"threshold_qty_base":5""") to "body.reward_sku_id",
            "free_qty without a threshold" to createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s1"]},"reward_qty_base":1""") to "body.threshold_qty_base",
            "drp_slide is not offered in v1" to createBody(type = "drp_slide", discount = """"reward_sku_id":${fx["s1"]},"reward_qty_base":1,"threshold_qty_base":5""") to "body.offer_type",
            "bp above 10000" to createBody(discount = """"discount_bp":10001""") to "body.discount_bp",
            "money as a string" to createBody(type = "amount_per_unit", discount = """"discount_mtk_per_unit":"500"""") to "body.discount_mtk_per_unit",
            "money as a float" to createBody(type = "amount_per_unit", discount = """"discount_mtk_per_unit":500.5""") to "body.discount_mtk_per_unit",
            "money above the overflow guard" to createBody(type = "amount_per_unit", discount = """"discount_mtk_per_unit":1000000000001""") to "body.discount_mtk_per_unit",
            "reward not a multiple of the pack (SKU 2 is 10 per pack)" to createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"reward_qty_base":15,"threshold_qty_base":100""", qualifying = "[${q("sku", fx["s1"]!!)}]") to "body.reward_qty_base",
            "threshold not a multiple of the pack (SKU 1 is 20 per pack)" to createBody(type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"reward_qty_base":10,"threshold_qty_base":110""", qualifying = "[${q("sku", fx["s1"]!!)}]") to "body.threshold_qty_base",
            "unknown reward sku" to createBody(type = "free_qty", discount = """"reward_sku_id":999999,"reward_qty_base":1,"threshold_qty_base":5""") to "body.reward_sku_id",
            "unknown product" to createBody(qualifying = "[${q("brand", 999999)}]") to "body.qualifying[0]",
            "a variant id given as a brand" to createBody(qualifying = "[${q("brand", fx["v1"]!!)}]") to "body.qualifying[0]",
            "duplicate qualifying row" to createBody(qualifying = "[${q("sku", fx["s1"]!!)},${q("sku", fx["s1"]!!)}]") to "body.qualifying[1]",
            "unknown zone" to createBody(scope = "[${s("zone", 999999)}]") to "body.scope[0]",
            "channel nodes have no identity yet" to createBody(scope = "[${s("channel", 1)}]") to "body.scope",
            "short reason" to createBody().replace(why, "too short") to "body.change_reason",
            "unknown member" to createBody(extra = ",\"status\":\"active\"") to "body.status",
            "title too long" to createBody().replace("\"title_en\":\"Title", "\"title_en\":\"" + "x".repeat(201) + "Title") to "body.title_en",
        )
        for ((labelAndBody, pointer) in bad) {
            val (label, payload) = labelAndBody
            create(super1, payload).also { println("400 case: $label") }.expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", pointer)
        }
        assertEquals(offersBefore, count("SELECT count(*) FROM app.offer"), "no refused create left a row")
    }

    @Test
    fun createReplaysTheFirstResultAndRefusesAReusedUuidOrCode() = app {
        val request = uuid(); val code = code()
        val body = createBody(code, request)
        val first = create(super1, body); first.expect(HttpStatusCode.Created)
        val firstObj = first.obj()
        val offers = count("SELECT count(*) FROM app.offer"); val versions = count("SELECT count(*) FROM app.offer_version"); val audits = count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer'")
        val again = create(super1, body); again.expect(HttpStatusCode.Created)
        assertEquals(firstObj.getValue("id"), again.obj().getValue("id"))
        assertEquals(firstObj.getValue("offer_version_id"), again.obj().getValue("offer_version_id"))
        assertEquals(listOf(offers, versions, audits), listOf(count("SELECT count(*) FROM app.offer"), count("SELECT count(*) FROM app.offer_version"), count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer'")), "a replay writes nothing")
        // The same request_uuid with other content is a conflict; so is a new request on an existing code.
        create(super1, createBody(code, request, discount = """"discount_bp":600""")).expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        create(super1, createBody(code(), request)).expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        create(super1, createBody(code, uuid())).expect(HttpStatusCode.Conflict, "ERR_MASTER_DUPLICATE_CODE")
        assertEquals(offers, count("SELECT count(*) FROM app.offer"))
        // A replay answers the FIRST result: after the offer is activated, the create replay still shows a draft at the first ETag.
        val firstId = firstObj.getValue("id").jsonPrimitive.content.toLong()
        activate(firstId).expect(HttpStatusCode.OK)
        val late = create(super1, body); late.expect(HttpStatusCode.Created)
        assertEquals("draft", late.obj().getValue("status").jsonPrimitive.content)
        assertEquals(firstObj.getValue("version"), late.obj().getValue("version"))
        assertEquals(first.headers["ETag"], late.headers["ETag"])
        // A request_uuid that made a status move cannot be reused for a create, and the reverse.
        val moved = createId(createBody()); val statusUuid = uuid()
        call(HttpMethod.Post, "/v1/admin/offers/$moved/status", super2, """{"request_uuid":"$statusUuid","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
        create(super1, createBody(code(), statusUuid)).expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        val other = createId(createBody())
        call(HttpMethod.Post, "/v1/admin/offers/$other/status", super2, """{"request_uuid":"$request","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $other"))
        // The same for an update: a PATCH with the uuid of a status move is a conflict and writes no version.
        val draft2 = createId(createBody()); val versionsBefore = count("SELECT count(*) FROM app.offer_version WHERE offer_id = $draft2")
        call(HttpMethod.Patch, "/v1/admin/offers/$draft2", super1, """{"request_uuid":"$statusUuid","title_en":"Reused","change_reason":"$why"}""", scalar("SELECT version FROM app.offer WHERE id = $draft2").toInt()).expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        assertEquals(versionsBefore, count("SELECT count(*) FROM app.offer_version WHERE offer_id = $draft2"))
    }

    // ------------------------------------------------------------------------------------------------ updateOffer

    @Test
    fun patchAppendsAVersionWhileDraftAndKeepsTheOldVersionIntact() = app {
        val id = createId(createBody(qualifying = "[${q("brand", fx["b1"]!!)}]"))
        val v1 = scalar("SELECT current_version_id FROM app.offer WHERE id = $id")
        val etag = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        val request = uuid()
        val patch = """{"request_uuid":"$request","title_en":"Renamed","discount_bp":750,"scope":[${s("zone", fx["zoneA"]!!)}],"change_reason":"Committee raised the rate"}"""
        val r = call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, patch, etag); r.expect(HttpStatusCode.OK)
        val o = r.obj()
        assertEquals(2, o.getValue("version_no").jsonPrimitive.content.toInt())
        assertEquals("Renamed", o.getValue("title_en").jsonPrimitive.content)
        assertEquals(750, o.getValue("discount_bp").jsonPrimitive.content.toInt())
        assertEquals(1, o.getValue("qualifying").jsonArray.size, "members not in the patch keep their value")
        assertNotEquals(etag.toString(), r.headers["ETag"]!!.trim('"'))
        // The first version is exactly as it was.
        assertEquals("500|Title", scalar("SELECT discount_bp || '|' || left(title_en, 5) FROM app.offer_version WHERE id = $v1"))
        assertEquals(2, count("SELECT count(*) FROM app.offer_version WHERE offer_id = $id"))
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer' AND entity_id = '$id' AND action = 'new_version'"))
        // versions: newest first, the current one marked.
        val versions = call(HttpMethod.Get, "/v1/admin/offers/$id/versions", adminW).also { it.expect(HttpStatusCode.OK) }.obj().getValue("items").jsonArray
        assertEquals(listOf(2, 1), versions.map { it.jsonObject.getValue("version_no").jsonPrimitive.content.toInt() })
        assertEquals(listOf(true, false), versions.map { it.jsonObject.getValue("is_current").jsonPrimitive.content.toBoolean() })
        // Replay (the If-Match is stale now: a replay is answered before it is judged) and a reused uuid with other content.
        val replay = call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, patch, etag); replay.expect(HttpStatusCode.OK)
        assertEquals(o.getValue("offer_version_id"), replay.obj().getValue("offer_version_id"))
        assertEquals(o.getValue("version"), replay.obj().getValue("version"), "a replay shows the first ETag")
        assertEquals(2, count("SELECT count(*) FROM app.offer_version WHERE offer_id = $id"))
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, patch.replace("\"discount_bp\":750", "\"discount_bp\":760"), etag).expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        // A type change needs the old rate cleared and the new one given.
        val now = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","offer_type":"amount_per_unit","change_reason":"$why"}""", now).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.discount_mtk_per_unit")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","offer_type":"amount_per_unit","discount_bp":null,"discount_mtk_per_unit":4500,"change_reason":"$why"}""", now).expect(HttpStatusCode.OK)
    }

    @Test
    fun patchRefusalsStaleVersionActiveOfferStatusMemberNoChangeAndBadDates() = app {
        val id = createId(createBody())
        val etag = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        fun body(members: String) = """{"request_uuid":"${uuid()}",$members"change_reason":"$why"}"""
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""title_en":"A","""), null).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "header.If-Match")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""title_en":"A","""), etag + 5).expect(HttpStatusCode.PreconditionFailed, "ERR_PRECONDITION_FAILED")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""status":"active","title_en":"A","""), etag).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.status")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""), etag).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""discount_bp":500,"""), etag).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""valid_to":"${past}","""), etag).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.valid_to")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""code":"NEW","title_en":"A","""), etag).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.code")
        call(HttpMethod.Patch, "/v1/admin/offers/999999", adminW, body(""""title_en":"A","""), 1).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        assertEquals(1, count("SELECT count(*) FROM app.offer_version WHERE offer_id = $id"), "nothing was written")
        // Once active, an offer is final.
        activate(id).expect(HttpStatusCode.OK)
        val now = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, body(""""title_en":"A","""), now).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
    }

    // ------------------------------------------------------------------------------------------------ setOfferStatus

    private suspend fun ApplicationTestBuilder.activate(id: Long, token: String = super2, request: String = uuid()) =
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", token, """{"request_uuid":"$request","to_status":"active","reason":"$why"}""")

    @Test
    fun statusMovesDraftToActiveBySuperadminAndActiveToEndedByAdminWithTheTrailAndReplay() = app {
        val id = createId(createBody())
        activate(id, adminW).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        // If-Match on the status call is optional; a stale one is 412 and moves nothing, the current one passes.
        val row = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""", row + 3).expect(HttpStatusCode.PreconditionFailed, "ERR_PRECONDITION_FAILED")
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $id"))
        // The matching ETag passes: the move is made and the answer carries the new ETag (the row version after the move).
        val tmp = createId(createBody()); val tmpRow = scalar("SELECT version FROM app.offer WHERE id = $tmp").toInt()
        val ok = call(HttpMethod.Post, "/v1/admin/offers/$tmp/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""", tmpRow)
        ok.expect(HttpStatusCode.OK)
        assertEquals("active", ok.obj().getValue("status").jsonPrimitive.content)
        assertEquals("\"${tmpRow + 1}\"", ok.headers["ETag"], "the new ETag")
        val request = uuid()
        val r = activate(id, super2, request); r.expect(HttpStatusCode.OK)
        val firstRow = r.obj().getValue("version")
        assertEquals("active", r.obj().getValue("status").jsonPrimitive.content)
        assertEquals("t", scalar("SELECT is_effective FROM dw.v_offer WHERE offer_id = $id"))
        assertEquals(1, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id = $id AND from_status = 'draft' AND to_status = 'active' AND request_uuid = '$request' AND reason = '$why'"))
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer' AND entity_id = '$id' AND action = 'activate'"))
        // Replay: the same answer, no second row. The same uuid for another move is a conflict.
        activate(id, super2, request).expect(HttpStatusCode.OK)
        assertEquals(1, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id = $id"))
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, """{"request_uuid":"$request","to_status":"inactive","reason":"$why"}""").expect(HttpStatusCode.Conflict, "ERR_CONFLICT")
        // Activating again is a state conflict; ending is allowed to an ADMIN with the w grant, and a read-only ADMIN is refused.
        activate(id, super2).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        val end = """{"request_uuid":"${uuid()}","to_status":"inactive","reason":"Campaign finished early"}"""
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", adminR, end).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", adminW, end).expect(HttpStatusCode.OK)
        assertEquals("inactive", scalar("SELECT status FROM app.offer WHERE id = $id"))
        assertEquals("f", scalar("SELECT is_effective FROM dw.v_offer WHERE offer_id = $id"))
        // The activation replayed after the offer ended still answers the first result: active, at the first ETag.
        val replayed = activate(id, super2, request); replayed.expect(HttpStatusCode.OK)
        assertEquals("active", replayed.obj().getValue("status").jsonPrimitive.content)
        assertEquals(firstRow, replayed.obj().getValue("version"))
        // An ended offer cannot move again; a draft cannot be ended; nothing moves back to draft.
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, end.replace(Regex("\"request_uuid\":\"[^\"]+\""), "\"request_uuid\":\"${uuid()}\"")).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        activate(id).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        val draft = createId(createBody())
        call(HttpMethod.Post, "/v1/admin/offers/$draft/status", super2, end.replace(Regex("\"request_uuid\":\"[^\"]+\""), "\"request_uuid\":\"${uuid()}\"")).expect(HttpStatusCode.Conflict, "ERR_REQUEST_STATE")
        call(HttpMethod.Post, "/v1/admin/offers/$draft/status", super2, """{"request_uuid":"${uuid()}","to_status":"draft","reason":"$why"}""").expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.to_status")
    }

    @Test
    fun statusRefusalsBadBodyUnknownOfferAndAnOfferWhoseWindowHasPassed() = app {
        val id = createId(createBody())
        fun body(extra: String) = """{"request_uuid":"${uuid()}",$extra}"""
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, body(""""to_status":"active","reason":"short"""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.reason")
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, body(""""to_status":"active"""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.reason")
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, """{"to_status":"active","reason":"$why"}""").expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.request_uuid")
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, body(""""to_status":"active","reason":"$why","x":1""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.x")
        call(HttpMethod.Post, "/v1/admin/offers/999999/status", super2, body(""""to_status":"active","reason":"$why"""")).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        val old = createId(createBody(validFrom = longAgo, validTo = past))
        activate(old).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "valid_to")
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $old"))
        assertEquals(0, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id = $old"))
    }

    // ------------------------------------------------------------------------------------------------ reads

    @Test
    fun listFiltersPagesAndShowsTheCurrentVersion() = app {
        val a = createId(createBody(validFrom = from, validTo = to))
        val b = createId(createBody(validFrom = longAgo, validTo = past))
        activate(a).expect(HttpStatusCode.OK)
        val all = call(HttpMethod.Get, "/v1/admin/offers?limit=500", adminR).also { it.expect(HttpStatusCode.OK) }.obj().getValue("items").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content.toLong() }
        assertTrue(all.containsAll(listOf(a, b)) && all.indexOf(b) < all.indexOf(a), "newest first")
        val active = call(HttpMethod.Get, "/v1/admin/offers?status=active&limit=500", adminR).obj().getValue("items").jsonArray.map { it.jsonObject.getValue("status").jsonPrimitive.content }.toSet()
        assertEquals(setOf("active"), active)
        val onDate = call(HttpMethod.Get, "/v1/admin/offers?valid_on=$past&limit=500", adminR).obj().getValue("items").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content.toLong() }
        assertTrue(b in onDate && a !in onDate)
        val p1 = call(HttpMethod.Get, "/v1/admin/offers?limit=2", adminR).obj()
        assertEquals(2, p1.getValue("items").jsonArray.size)
        val p2 = call(HttpMethod.Get, "/v1/admin/offers?limit=2&cursor=${p1.getValue("next_cursor").jsonPrimitive.content}", adminR).obj()
        assertTrue(p2.getValue("items").jsonArray.all { it.jsonObject.getValue("id").jsonPrimitive.content.toLong() < p1.getValue("items").jsonArray.last().jsonObject.getValue("id").jsonPrimitive.content.toLong() })
        call(HttpMethod.Get, "/v1/admin/offers?status=bogus", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "query.status")
        call(HttpMethod.Get, "/v1/admin/offers?limit=0", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "query.limit")
        call(HttpMethod.Get, "/v1/admin/offers/abc", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "path.id")
        call(HttpMethod.Get, "/v1/admin/offers/abc/versions", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "path.id")
        call(HttpMethod.Get, "/v1/admin/offers/$a/versions?limit=0", adminR).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "query.limit")
        call(HttpMethod.Get, "/v1/admin/offers/999999", adminR).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/offers/999999/versions", adminR).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
    }

    // ------------------------------------------------------------------------------------------------ scope matrix

    @Test
    fun theScopeMatrixOverTheSevenPortalLevelsAndTheRefusedRoles() = app {
        fun m(code: String, qualifying: String = "[]", scope: String = "[]") = code to createBody(code = code, qualifying = qualifying, scope = scope)
        val fixtures = listOf(
            m("X-ALL"), m("X-ZA", scope = "[${s("zone", fx["zoneA"]!!)}]"), m("X-ZB", scope = "[${s("zone", fx["zoneB"]!!)}]"),
            m("X-ZMIX", scope = "[${s("zone", fx["zoneA"]!!)},${s("zone", fx["zoneB"]!!)}]"), m("X-TERO", scope = "[${s("territory", fx["terO"]!!)}]"),
            m("X-DIVB", scope = "[${s("division", fx["divB"]!!)}]"), m("X-WINGA", scope = "[${s("wing", fx["wingA"]!!)}]"), m("X-WINGB", scope = "[${s("wing", fx["wingB"]!!)}]"),
            m("X-ROUTEA", scope = "[${s("route", fx["routeA"]!!)}]"), m("X-ROUTEB", scope = "[${s("route", fx["routeB"]!!)}]"), m("X-SUBCH", scope = "[${s("sub_channel", fx["subCh"]!!)}]"),
            m("X-BR1", qualifying = "[${q("brand", fx["b1"]!!)}]"), m("X-BR2", qualifying = "[${q("sku", fx["s2"]!!)}]"),
            m("X-BRMIX", qualifying = "[${q("brand", fx["b1"]!!)},${q("variant", fx["v2"]!!)}]"), m("X-BRCAT", qualifying = "[${q("category", fx["cat"]!!)}]"),
            m("X-BRV1", qualifying = "[${q("variant", fx["v1"]!!)}]"), m("X-BRS1", qualifying = "[${q("sku", fx["s1"]!!)}]"),
        )
        val idOf = fixtures.associate { (code, body) -> code to createId(body) }
        val everyCode = idOf.keys
        suspend fun seen(token: String): Set<String> = call(HttpMethod.Get, "/v1/admin/offers?limit=500", token).also { it.expect(HttpStatusCode.OK) }.obj().getValue("items").jsonArray
            .map { it.jsonObject.getValue("code").jsonPrimitive.content }.filter { it in everyCode }.toSet()
        val noGeo = setOf("X-ALL", "X-SUBCH")                       // empty scope, and a channel-only scope, narrow no geography
        val brandRows = setOf("X-BR1", "X-BR2", "X-BRMIX", "X-BRCAT", "X-BRV1", "X-BRS1")

        // SUPERADMIN, ADMIN (r) and NATIONAL read everything.
        for (t in listOf(super1, adminR, adminW, tok("nat3001", Role.NATIONAL))) assertEquals(everyCode, seen(t))
        // BRAND (brand 1): offers naming no product reach every brand; the rest only where a product is, or sits under, brand 1 (a category covers it; a variant or SKU of brand 2 does not).
        val geoRows = everyCode - brandRows
        assertEquals(geoRows + setOf("X-BR1", "X-BRMIX", "X-BRCAT", "X-BRV1", "X-BRS1"), seen(tok("brand3001", Role.BRAND)))
        assertEquals(emptySet(), seen(tok("brand3002", Role.BRAND)), "a brand user with no brand grant sees nothing (fail closed)")
        // WM (zones A and O), DMO (zone B), TSO by zone, by route only, and with no reach.
        assertEquals(everyCode - setOf("X-ZB", "X-DIVB", "X-WINGB", "X-ROUTEB"), seen(tok("wm3001", Role.WM)))
        assertEquals(everyCode - setOf("X-ZA", "X-TERO", "X-WINGA", "X-ROUTEA"), seen(tok("dmo3001", Role.DMO)))
        assertEquals(everyCode - setOf("X-ZB", "X-TERO", "X-DIVB", "X-WINGB", "X-ROUTEB"), seen(tok("tso3001", Role.TSO)))
        assertEquals(brandRows + noGeo + setOf("X-ROUTEB"), seen(tok("tso3002", Role.TSO)))
        assertEquals(brandRows + noGeo, seen(tok("tso3003", Role.TSO)))
        // A single read and the versions outside the reach are 404, never 403 (existence is not revealed).
        val wm = tok("wm3001", Role.WM)
        call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-ZB"]}", wm).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-ZB"]}/versions", wm).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-ZA"]}", wm).expect(HttpStatusCode.OK)
        call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-ZA"]}/versions", wm).expect(HttpStatusCode.OK)
        call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-BR2"]}", tok("brand3001", Role.BRAND)).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-BR1"]}/versions", tok("brand3001", Role.BRAND)).expect(HttpStatusCode.OK)
        // A narrowed later version hides itself from a reader whose reach it left, and the history lists only what is in reach.
        val zaId = idOf.getValue("X-ZA")
        val etag = scalar("SELECT version FROM app.offer WHERE id = $zaId").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$zaId", super1, """{"request_uuid":"${uuid()}","scope":[${s("zone", fx["zoneB"]!!)}],"change_reason":"$why"}""", etag).expect(HttpStatusCode.OK)
        call(HttpMethod.Get, "/v1/admin/offers/$zaId", wm).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/offers/$zaId", tok("dmo3001", Role.DMO)).expect(HttpStatusCode.OK)
        assertEquals(1, call(HttpMethod.Get, "/v1/admin/offers/$zaId/versions", tok("dmo3001", Role.DMO)).obj().getValue("items").jsonArray.size, "version 1 (zone A) is outside the DMO's reach")

        // Refused roles: SR, AMO, SUPPORT and ANALYST read nothing; a phone token of the TSO app is not a portal session.
        for ((user, role) in listOf("sr1001" to Role.SR, "amo3001" to Role.AMO, "support3001" to Role.SUPPORT, "analyst3001" to Role.ANALYST)) {
            call(HttpMethod.Get, "/v1/admin/offers", tok(user, role)).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-ALL"]}", tok(user, role)).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Get, "/v1/admin/offers/${idOf["X-ALL"]}/versions", tok(user, role)).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        }
        // (The guard stops a phone token without its device proof before the handler; the handler also refuses any phone principal.)
        call(HttpMethod.Get, "/v1/admin/offers", tok("tso3001", Role.TSO, flavour = "tso")).expect(HttpStatusCode.Unauthorized, "ERR_DEVICE_PROOF_INVALID")
        // With the device header the token binds to, the call reaches the handler, which refuses a phone principal.
        client.request("/v1/admin/offers") { method = HttpMethod.Get; bearerAuth(tok("tso3001", Role.TSO, flavour = "tso")); header("X-Device-Id", phoneDevice) }.expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")

        // Writes: only SUPERADMIN and ADMIN with the w grant. Everyone else, every level, is refused and nothing is written.
        val before = count("SELECT count(*) FROM app.offer")
        val nonWriters = listOf(
            tok("nat3001", Role.NATIONAL), tok("brand3001", Role.BRAND), wm, tok("dmo3001", Role.DMO), tok("tso3001", Role.TSO), adminR, adminNone,
            tok("sr1001", Role.SR), tok("amo3001", Role.AMO), tok("support3001", Role.SUPPORT), tok("analyst3001", Role.ANALYST),
        )
        for (t in nonWriters) {
            create(t, createBody()).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Patch, "/v1/admin/offers/${idOf["X-ALL"]}", t, """{"request_uuid":"${uuid()}","title_en":"x","change_reason":"$why"}""", 1).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
            call(HttpMethod.Post, "/v1/admin/offers/${idOf["X-ALL"]}/status", t, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        }
        assertEquals(before, count("SELECT count(*) FROM app.offer"))
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = ${idOf["X-ALL"]}"))
        // An ADMIN without the discounts module cannot even read (the module moved off `targets` and `prices`).
        call(HttpMethod.Get, "/v1/admin/offers", adminNone).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        // An ADMIN token minted before the grants carry no `modules` claim is told to refresh.
        call(HttpMethod.Get, "/v1/admin/offers", tok("admin3001", Role.ADMIN)).expect(HttpStatusCode.Unauthorized, "ERR_SCOPE_CHANGED")
    }

    @Test
    fun theFieldIsUntouchedByAnActiveProgramme() = app {
        val id = createId(createBody())
        activate(id).expect(HttpStatusCode.OK)
        // The portal stores programmes; nothing in the memo, price or bundle tables is written by any of the six operations.
        assertEquals(0, count("SELECT count(*) FROM app.memo WHERE offer_discount_mtk <> 0"))
        assertEquals(0, count("SELECT count(*) FROM app.memo_discount"))
        assertEquals(0, count("SELECT count(*) FROM app.sku_price WHERE created_at > now() - interval '1 hour' AND publish_batch_uuid IS NOT NULL"))
    }

    // ------------------------------------------------------------------------------------------------ maker is not checker (S-PROMO-APPROVAL, contract 1.31.0)

    private suspend fun ApplicationTestBuilder.mine(id: Long, token: String): Boolean =
        call(HttpMethod.Get, "/v1/admin/offers/$id", token).also { it.expect(HttpStatusCode.OK) }.obj().getValue("made_by_you").jsonPrimitive.content.toBoolean()

    @Test
    fun theCreatorCannotActivateItsOwnProgrammeAndAnotherSuperAdminCan() = app {
        val id = createId(createBody())   // made by superadmin1001
        assertEquals(true, mine(id, super1)); assertEquals(false, mine(id, super2)); assertEquals(false, mine(id, tok("nat3001", Role.NATIONAL)), "a reader who made nothing")
        val request = uuid()
        val refused = activate(id, super1, request)
        refused.expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN", "body.to_status")
        val err = refused.obj().getValue("errors").jsonArray.first().jsonObject
        assertEquals("maker_is_checker", err.getValue("code").jsonPrimitive.content)
        assertTrue(err.getValue("message").jsonPrimitive.content.contains("সক্রিয়"), "the message carries the Bangla text")
        // nothing moved; the refusal is in the audit trail with the actor; a retry is refused again
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $id"))
        assertEquals(0, count("SELECT count(*) FROM app.offer_status_change WHERE offer_id = $id"))
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer' AND entity_id = '$id' AND action = 'activate_refused' AND actor_user_id = ${ids.getValue("superadmin1001")}"))
        activate(id, super1, request).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN", "body.to_status")
        activate(id, super2, request).expect(HttpStatusCode.OK)
        assertEquals("active", scalar("SELECT status FROM app.offer WHERE id = $id"))
        assertEquals(1, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer' AND entity_id = '$id' AND action = 'activate' AND actor_user_id = ${ids.getValue("superadmin3001")} AND after ->> 'checker' = '${ids.getValue("superadmin3001")}'"))
        // ending is not an activation: the maker may end its own active programme
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super1, """{"request_uuid":"${uuid()}","to_status":"inactive","reason":"Campaign finished early"}""").expect(HttpStatusCode.OK)
    }

    @Test
    fun anEditResetsWhoMayActivateSoTheEditorBecomesAMakerToo() = app {
        val id = createId(createBody())   // superadmin1001 made it
        assertEquals(false, mine(id, super2))
        val etag = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", super2, """{"request_uuid":"${uuid()}","discount_bp":650,"change_reason":"Committee raised the rate"}""", etag).expect(HttpStatusCode.OK)
        // the editor (super2) is a maker from now on, the creator still is; the activation power super2 had before the edit is gone
        assertEquals(true, mine(id, super2)); assertEquals(true, mine(id, super1)); assertEquals(false, mine(id, super3))
        activate(id, super2).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN", "body.to_status")
        activate(id, super1).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN", "body.to_status")
        assertEquals("draft", scalar("SELECT status FROM app.offer WHERE id = $id"))
        // an ADMIN stays refused by role; a third SUPERADMIN who neither created nor edited it activates it
        activate(id, adminW).expect(HttpStatusCode.Forbidden, "ERR_FORBIDDEN")
        activate(id, super3).expect(HttpStatusCode.OK)
        assertEquals(2, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer' AND entity_id = '$id' AND action = 'activate_refused'"))
        // an ADMIN's edit makes the ADMIN a maker; made_by_you is per reader and never true for a reader who made nothing
        val other = createId(createBody())
        val etag2 = scalar("SELECT version FROM app.offer WHERE id = $other").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$other", adminW, """{"request_uuid":"${uuid()}","discount_bp":700,"change_reason":"Committee raised the rate"}""", etag2).expect(HttpStatusCode.OK)
        assertEquals(true, mine(other, adminW)); assertEquals(false, mine(other, adminR)); assertEquals(false, mine(other, super3))
        val listed = call(HttpMethod.Get, "/v1/admin/offers?limit=500", adminW).obj().getValue("items").jsonArray.associate { it.jsonObject.getValue("id").jsonPrimitive.content.toLong() to it.jsonObject.getValue("made_by_you").jsonPrimitive.content.toBoolean() }
        assertEquals(true, listed[other]); assertEquals(false, listed[id])
        call(HttpMethod.Post, "/v1/admin/offers/999999/status", super1, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
    }

    /**
     * D-PROMO-MECH-01 (contract 1.36.0): `cross_sku` makes the reward a DIFFERENT product from the bought line. Without it the same-SKU rule of D-PROMO-V1-03 stands (the test above);
     * with it the reward need not be qualifying, the free units may exceed the bought block (another pack), a stored version carries it in `rule`, and it can be activated.
     */
    @Test
    fun crossSkuFreeGoodsAreAcceptedStoredReturnedAndActivated() = app {
        val cross = """"reward_sku_id":${fx["s2"]},"reward_qty_base":20,"threshold_qty_base":20,"cross_sku":true"""
        val r = create(adminW, createBody(type = "free_qty", discount = cross, qualifying = "[${q("sku", fx["s1"]!!)}]"))
        r.expect(HttpStatusCode.Created)
        val o = r.obj(); val id = o.getValue("id").jsonPrimitive.content.toLong()
        assertEquals(true, o.getValue("cross_sku").jsonPrimitive.content.toBoolean())
        assertEquals("""{"cross_sku": true}""", scalar("SELECT rule::text FROM app.offer_version WHERE offer_id = $id"))
        call(HttpMethod.Get, "/v1/admin/offers/$id", super1).also { it.expect(HttpStatusCode.OK); assertEquals(true, it.obj().getValue("cross_sku").jsonPrimitive.content.toBoolean()) }
        call(HttpMethod.Get, "/v1/admin/offers/$id/versions", super1).also { assertEquals(true, it.obj().getValue("items").jsonArray.first().jsonObject.getValue("cross_sku").jsonPrimitive.content.toBoolean()) }
        // without the flag the same body is the v1 refusal; a flat or percent offer sends cross_sku false (default) and stores no member
        create(adminW, createBody(type = "free_qty", discount = cross.replace(""","cross_sku":true""", ""), qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        val flat = create(adminW, createBody()); flat.expect(HttpStatusCode.Created)
        assertEquals(false, flat.obj().getValue("cross_sku").jsonPrimitive.content.toBoolean())
        // cross_sku only on free goods, and only a JSON boolean
        create(adminW, createBody(extra = ""","cross_sku":true""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.cross_sku")
        create(adminW, createBody(type = "free_qty", discount = cross.replace("true", "\"yes\""), qualifying = "[]")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.cross_sku")
        // tiers on a cross-SKU offer: the free units of a tier may exceed the bought block
        val tiered = """"reward_sku_id":${fx["s2"]},"threshold_qty_base":20,"cross_sku":true,"tiers":[{"from_qty_base":20,"to_qty_base":39,"reward_qty_base":10},{"from_qty_base":40,"to_qty_base":null,"reward_qty_base":60}]"""
        create(adminW, createBody(type = "free_qty", discount = tiered, qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.Created)
        create(adminW, createBody(type = "free_qty", discount = tiered.replace(""""cross_sku":true,""", ""), qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.tiers[1].reward_qty_base")
        // a draft edit can turn the flag off (then the same-SKU rule judges it again) and the flag survives an unrelated edit
        val etag = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","title_en":"Renamed cross offer","change_reason":"$why"}""", etag).also {
            it.expect(HttpStatusCode.OK); assertEquals(true, it.obj().getValue("cross_sku").jsonPrimitive.content.toBoolean())
        }
        val etag2 = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","cross_sku":false,"change_reason":"$why"}""", etag2).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.reward_sku_id")
        // a cross-SKU draft activates (the same-SKU rule does not apply to it)
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
        assertEquals("active", scalar("SELECT status FROM app.offer WHERE id = $id"))
    }

    /** D-PROMO-MECH-01: the database keeps the `cross_sku` member coherent even for a row written around the API (V0222). */
    @Test
    fun theDatabaseRefusesACrossSkuMemberOnAnythingButFreeGoodsOrNotABoolean() {
        sql("INSERT INTO app.offer (code, group_code, status) VALUES ('CROSS-DB', 'TEST', 'draft')")
        val oid = scalar("SELECT id FROM app.offer WHERE code = 'CROSS-DB'").toLong()
        fun insert(type: String, rule: String) = sql(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, stacking, discount_bp, threshold_qty_base, reward_sku_id, reward_qty_base, rule) " +
                "VALUES ($oid, ${seq.incrementAndGet()}, '$type', 'line', 't', DATE '$from', DATE '$to', 'exclusive', ${if (type == "pct_discount") "500" else "NULL"}, ${if (type == "free_qty") "10" else "NULL"}, " +
                "${if (type == "free_qty") fx["s2"].toString() else "NULL"}, ${if (type == "free_qty") "5" else "NULL"}, '$rule'::jsonb)",
        )
        fun refusal(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.let { e -> generateSequence(e) { it.cause }.joinToString(" | ") { it.message.orEmpty() } } ?: "accepted"
        insert("free_qty", """{"cross_sku":true}""")          // accepted
        insert("free_qty", "{}")                              // the plain rule is unchanged
        insert("pct_discount", "{}")
        assertTrue(refusal { insert("pct_discount", """{"cross_sku":true}""") }.contains("offer_version_cross_sku_shape"), "cross_sku on a percent version")
        assertTrue(refusal { insert("free_qty", """{"cross_sku":"yes"}""") }.contains("offer_version_cross_sku_shape"), "cross_sku that is not a boolean")
    }

    private fun memoBody(type: String = "pct_discount", discount: String = """"discount_bp":500,"min_memo_value_mtk":1000000""", qualifying: String = "[]") =
        createBody(type = type, discount = discount, qualifying = qualifying).replace(""""level":"line"""", """"level":"memo"""")

    /**
     * D-PROMO-MECH-01 (contract 1.36.0, Entire Memo): a memo-level offer is a percent or an amount off the memo once a memo quantity and/or value threshold is met. The value threshold
     * `min_memo_value_mtk` is stored in `rule`, returned in every read, and judged by the server at save and publish.
     */
    @Test
    fun anEntireMemoOfferIsStoredReturnedEditedAndActivated() = app {
        val r = create(adminW, memoBody()); r.expect(HttpStatusCode.Created)
        val o = r.obj(); val id = o.getValue("id").jsonPrimitive.content.toLong()
        assertEquals("memo", o.getValue("level").jsonPrimitive.content)
        assertEquals(1_000_000L, o.getValue("min_memo_value_mtk").jsonPrimitive.content.toLong())
        assertEquals("""{"min_memo_value_mtk": 1000000}""", scalar("SELECT rule::text FROM app.offer_version WHERE offer_id = $id"))
        call(HttpMethod.Get, "/v1/admin/offers/$id/versions", super1).also { assertEquals(1_000_000L, it.obj().getValue("items").jsonArray.first().jsonObject.getValue("min_memo_value_mtk").jsonPrimitive.content.toLong()) }
        // a quantity threshold alone, an amount off the memo, and both thresholds together are accepted
        create(adminW, memoBody(discount = """"discount_bp":300,"threshold_qty_base":100""")).expect(HttpStatusCode.Created)
        create(adminW, memoBody(type = "amount_per_unit", discount = """"discount_mtk_per_unit":50000,"min_memo_value_mtk":500000""")).expect(HttpStatusCode.Created)
        create(adminW, memoBody(discount = """"discount_bp":1000,"threshold_qty_base":40,"min_memo_value_mtk":400000""", qualifying = "[${q("sku", fx["s1"]!!)}]")).also { it.expect(HttpStatusCode.Created) }
        // refused: no threshold at all, free goods, tiers, a line-level offer with a memo value, a value out of range
        create(adminW, memoBody(discount = """"discount_bp":500""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.threshold_qty_base")
        create(adminW, memoBody(type = "free_qty", discount = """"reward_sku_id":${fx["s1"]},"reward_qty_base":10,"threshold_qty_base":100,"min_memo_value_mtk":1000""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.offer_type")
        create(adminW, memoBody(discount = """"tiers":[{"from_qty_base":20,"to_qty_base":null,"discount_bp":100}],"min_memo_value_mtk":1000""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.tiers")
        create(adminW, createBody(discount = """"discount_bp":500,"min_memo_value_mtk":1000""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.min_memo_value_mtk")
        create(adminW, memoBody(discount = """"discount_bp":500,"min_memo_value_mtk":0""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.min_memo_value_mtk")
        // an edit keeps the member, can change it, and removing it from a value-only offer leaves no threshold (refused)
        val etag = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","title_en":"Renamed memo offer","change_reason":"$why"}""", etag).also {
            it.expect(HttpStatusCode.OK); assertEquals(1_000_000L, it.obj().getValue("min_memo_value_mtk").jsonPrimitive.content.toLong())
        }
        val etag2 = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","min_memo_value_mtk":null,"change_reason":"$why"}""", etag2).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.threshold_qty_base")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","level":"line","change_reason":"$why"}""", etag2).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.min_memo_value_mtk")
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
    }

    /** D-PROMO-MECH-01: the database keeps the `min_memo_value_mtk` member coherent even for a row written around the API (V0224). */
    @Test
    fun theDatabaseRefusesAMemoValueOnALineOfferOrNotANumber() {
        sql("INSERT INTO app.offer (code, group_code, status) VALUES ('MEMO-DB', 'TEST', 'draft')")
        val oid = scalar("SELECT id FROM app.offer WHERE code = 'MEMO-DB'").toLong()
        fun insert(level: String, rule: String) = sql(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, stacking, discount_bp, rule) " +
                "VALUES ($oid, ${seq.incrementAndGet()}, 'pct_discount', '$level', 't', DATE '$from', DATE '$to', 'exclusive', 500, '$rule'::jsonb)",
        )
        fun refusal(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.let { e -> generateSequence(e) { it.cause }.joinToString(" | ") { it.message.orEmpty() } } ?: "accepted"
        insert("memo", """{"min_memo_value_mtk":1000000}""")   // accepted
        insert("line", "{}")                                   // the plain rule is unchanged
        assertTrue(refusal { insert("line", """{"min_memo_value_mtk":1000000}""") }.contains("offer_version_memo_min_shape"), "a memo value on a line-level version")
        assertTrue(refusal { insert("memo", """{"min_memo_value_mtk":"1000"}""") }.contains("offer_version_memo_min_shape"), "a memo value that is not a number")
    }

    private fun comboBody(type: String = "pct_discount", discount: String = """"discount_bp":1000""", items: String? = null, level: String = "memo", qualifying: String = "[]", extra: String = ""): String {
        val list = items ?: """[{"sku_id":${fx["s2"]},"qty_base":10},{"sku_id":${fx["s1"]},"qty_base":20}]"""   // sent out of order on purpose: the server keeps them ordered by SKU
        return createBody(type = type, discount = """$discount,"combo":$list""", qualifying = qualifying, extra = extra).replace(""""level":"line"""", """"level":"$level"""")
    }

    /**
     * D-PROMO-COMBO-01 (contract 1.38.0, Combo): a memo-level offer whose condition is a list of SKUs with quantities bought together. The list, `per_set` and `max_sets` are stored in `rule`,
     * returned in every read (ordered by SKU), edited by a patch that keeps them, judged at save and publish, and the offer activates.
     */
    @Test
    fun aComboOfferIsStoredReturnedEditedAndActivated() = app {
        val r = create(adminW, comboBody()); r.expect(HttpStatusCode.Created)
        val o = r.obj(); val id = o.getValue("id").jsonPrimitive.content.toLong()
        assertEquals("memo", o.getValue("level").jsonPrimitive.content)
        assertEquals(listOf(fx["s1"]!! to 20L, fx["s2"]!! to 10L), o.getValue("combo").jsonArray.map { it.jsonObject.getValue("sku_id").jsonPrimitive.content.toLong() to it.jsonObject.getValue("qty_base").jsonPrimitive.content.toLong() })
        assertEquals("false", o.getValue("per_set").jsonPrimitive.content); assertEquals(JsonNull, o.getValue("max_sets"))
        assertEquals("2", scalar("SELECT jsonb_array_length(rule -> 'combo') FROM app.offer_version WHERE offer_id = $id"))
        assertEquals(listOf(fx["s1"]!!, fx["s2"]!!), o.getValue("sku_units").jsonArray.map { it.jsonObject.getValue("sku_id").jsonPrimitive.content.toLong() }, "the units of the combo SKUs come with the offer")
        call(HttpMethod.Get, "/v1/admin/offers/$id/versions", super1).also { assertEquals(2, it.obj().getValue("items").jsonArray.first().jsonObject.getValue("combo").jsonArray.size) }
        // an amount per set, free goods, and a per-set combo bounded by max_sets are accepted
        create(adminW, comboBody(type = "amount_per_unit", discount = """"discount_mtk_per_unit":50000""", extra = ""","per_set":true,"max_sets":3""")).also {
            it.expect(HttpStatusCode.Created); assertEquals("true", it.obj().getValue("per_set").jsonPrimitive.content); assertEquals(3, it.obj().getValue("max_sets").jsonPrimitive.content.toInt())
        }
        create(adminW, comboBody(type = "free_qty", discount = """"reward_sku_id":${fx["s2"]},"reward_qty_base":10""")).expect(HttpStatusCode.Created)
        // refused: one item, a repeated SKU, a line-level offer, a threshold or value threshold or qualifying products beside it, per_set without max_sets and the reverse, max_sets out of range,
        // an unknown SKU, a quantity that is not a whole number of packs, an unknown member of an item
        val one = """[{"sku_id":${fx["s1"]},"qty_base":20}]"""
        create(adminW, comboBody(items = one)).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.combo")
        create(adminW, comboBody(items = """[{"sku_id":${fx["s1"]},"qty_base":20},{"sku_id":${fx["s1"]},"qty_base":40}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.combo[1]")
        create(adminW, comboBody(level = "line")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.combo")
        create(adminW, comboBody(discount = """"discount_bp":1000,"threshold_qty_base":40""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.threshold_qty_base")
        create(adminW, comboBody(discount = """"discount_bp":1000,"min_memo_value_mtk":1000""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.min_memo_value_mtk")
        create(adminW, comboBody(qualifying = "[${q("sku", fx["s1"]!!)}]")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.qualifying")
        create(adminW, comboBody(extra = ""","per_set":true""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.max_sets")
        create(adminW, comboBody(extra = ""","max_sets":3""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.max_sets")
        create(adminW, comboBody(extra = ""","per_set":true,"max_sets":1001""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.max_sets")
        create(adminW, comboBody(items = """[{"sku_id":${fx["s1"]},"qty_base":20},{"sku_id":999999999,"qty_base":10}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.combo[1].sku_id")
        create(adminW, comboBody(items = """[{"sku_id":${fx["s1"]},"qty_base":25},{"sku_id":${fx["s2"]},"qty_base":10}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.combo[0].qty_base")
        create(adminW, comboBody(items = """[{"sku_id":${fx["s1"]},"qty_base":20,"x":1},{"sku_id":${fx["s2"]},"qty_base":10}]""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        create(adminW, createBody(discount = """"discount_bp":500""", extra = ""","per_set":true""")).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.per_set")
        // an edit that does not mention the combo keeps it, one that changes it is judged again, and removing it from a memo-level offer leaves no threshold (refused)
        val etag = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","title_en":"Renamed combo","change_reason":"$why"}""", etag).also {
            it.expect(HttpStatusCode.OK); assertEquals(2, it.obj().getValue("combo").jsonArray.size)
        }
        val etag2 = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","per_set":true,"max_sets":2,"change_reason":"$why"}""", etag2).also {
            it.expect(HttpStatusCode.OK); assertEquals(2, it.obj().getValue("max_sets").jsonPrimitive.content.toInt())
        }
        val etag3 = scalar("SELECT version FROM app.offer WHERE id = $id").toInt()
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","combo":[],"change_reason":"$why"}""", etag3).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION")
        call(HttpMethod.Patch, "/v1/admin/offers/$id", adminW, """{"request_uuid":"${uuid()}","level":"line","change_reason":"$why"}""", etag3).expect(HttpStatusCode.BadRequest, "ERR_VALIDATION", "body.combo")
        call(HttpMethod.Post, "/v1/admin/offers/$id/status", super2, """{"request_uuid":"${uuid()}","to_status":"active","reason":"$why"}""").expect(HttpStatusCode.OK)
        assertEquals("active", scalar("SELECT status FROM app.offer WHERE id = $id"))
    }

    /** D-PROMO-COMBO-01: a BRAND user sees a combo (which names no qualifying product) only when one of its SKUs sits under the user's brands; everyone with the national view sees it. */
    @Test
    fun aComboIsVisibleToABrandUserOnlyThroughItsSkus() = app {
        sql("INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default, report_unit) SELECT 'SKU-OFF3', id, 'cigarette', 'Sku 3', 'S3', 'stick', 10, 'stick', 'stick' FROM app.product_node WHERE code = 'V-OFF2'")
        val s3 = scalar("SELECT id FROM app.sku WHERE code = 'SKU-OFF3'").toLong()
        val mixed = createId(comboBody())                                                                                   // sku 1 (brand 1) and sku 2 (brand 2)
        val onlyB2 = createId(comboBody(items = """[{"sku_id":${fx["s2"]},"qty_base":10},{"sku_id":$s3,"qty_base":10}]"""))   // brand 2 only
        val brand1 = tok("brand3001", Role.BRAND)
        call(HttpMethod.Get, "/v1/admin/offers/$mixed", brand1).expect(HttpStatusCode.OK)
        call(HttpMethod.Get, "/v1/admin/offers/$onlyB2", brand1).expect(HttpStatusCode.NotFound, "ERR_NOT_FOUND")
        call(HttpMethod.Get, "/v1/admin/offers/$onlyB2", tok("nat3001", Role.NATIONAL)).expect(HttpStatusCode.OK)
        val listed = call(HttpMethod.Get, "/v1/admin/offers", brand1).also { it.expect(HttpStatusCode.OK) }.obj().getValue("items").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content.toLong() }
        assertTrue(mixed in listed); assertTrue(onlyB2 !in listed)
    }

    /** D-PROMO-COMBO-01: the database keeps the combo members coherent even for a row written around the API (V0229): the shape, the memo level, no threshold, and a free-goods combo needs none. */
    @Test
    fun theDatabaseRefusesAMalformedComboAndAcceptsAFreeGoodsComboWithNoThreshold() {
        sql("INSERT INTO app.offer (code, group_code, status) VALUES ('COMBO-DB', 'TEST', 'draft')")
        val oid = scalar("SELECT id FROM app.offer WHERE code = 'COMBO-DB'").toLong()
        fun insert(type: String, level: String, rule: String, threshold: String = "NULL") = sql(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, stacking, discount_bp, threshold_qty_base, reward_sku_id, reward_qty_base, rule) " +
                "VALUES ($oid, ${seq.incrementAndGet()}, '$type', '$level', 't', DATE '$from', DATE '$to', 'exclusive', ${if (type == "pct_discount") "500" else "NULL"}, $threshold, " +
                "${if (type == "free_qty") fx["s2"].toString() else "NULL"}, ${if (type == "free_qty") "10" else "NULL"}, '$rule'::jsonb)",
        )
        fun refusal(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.let { e -> generateSequence(e) { it.cause }.joinToString(" | ") { it.message.orEmpty() } } ?: "accepted"
        val two = """"combo":[{"sku_id":${fx["s1"]},"qty_base":20},{"sku_id":${fx["s2"]},"qty_base":10}]"""
        insert("pct_discount", "memo", "{$two}")                                      // accepted
        insert("pct_discount", "memo", "{$two,\"per_set\":true,\"max_sets\":3}")      // accepted
        insert("free_qty", "memo", "{$two}")                                          // a free-goods combo has no threshold: accepted
        insert("free_qty", "line", "{}", threshold = "20")                            // the plain free-goods rule is unchanged
        assertTrue(refusal { insert("free_qty", "line", "{}") }.contains("offer_version_reward"), "free goods with no threshold and no combo")
        assertTrue(refusal { insert("pct_discount", "line", "{$two}") }.contains("offer_version_combo_shape"), "a combo on a line-level version")
        assertTrue(refusal { insert("pct_discount", "memo", """{"combo":[{"sku_id":${fx["s1"]},"qty_base":20}]}""") }.contains("offer_version_combo_shape"), "a combo of one item")
        assertTrue(refusal { insert("pct_discount", "memo", """{"combo":"x"}""") }.contains("offer_version_combo_shape"), "a combo that is not an array")
        assertTrue(refusal { insert("pct_discount", "memo", """{"per_set":true,"max_sets":3}""") }.contains("offer_version_combo_shape"), "per_set without a combo")
        assertTrue(refusal { insert("pct_discount", "memo", "{$two,\"per_set\":\"yes\"}") }.contains("offer_version_combo_shape"), "per_set that is not a boolean")
        assertTrue(refusal { insert("pct_discount", "memo", "{$two}", threshold = "10") }.contains("offer_version_combo_shape"), "a threshold beside a combo")
    }

    // ------------------------------------------------------------------------------------------------ ladder offers and offer groups (lane promo-engine-2, contract 1.59.0)

    private fun ladderBody(rule: String?, code: String = code(), type: String = "ladder", level: String = "memo", stacking: String = "exclusive", qualifying: String = "[]", extra: String = "") =
        """{"request_uuid":"${uuid()}","code":"$code","group_code":"LAD-1","offer_type":"$type","level":"$level","title_en":"Ladder $code","valid_from":"$from","valid_to":"$to","qualifying":$qualifying,"scope":[],"stacking":"$stacking",${rule?.let { "\"rule\":$it," } ?: ""}"change_reason":"$why"$extra}"""

    private fun tier(from: Long, to: Long?, benefit: String, kind: String = "flat", block: Long? = null) =
        """{"from_qty_base":$from,"to_qty_base":${to ?: "null"},"kind":"$kind","block_qty_base":${block ?: "null"},"benefits":[$benefit]}"""
    private fun cash(mtk: Long) = """{"kind":"cash","amount_mtk":$mtk}"""
    private fun scheme(vararg tiers: String, more: String = "") = """{"basis":"group",$more"tiers":[${tiers.joinToString(",")}]}"""
    private fun parsed(json: String) = kotlinx.serialization.json.Json.parseToJsonElement(json)

    @Test
    fun aLadderOfferIsSavedWithItsSchemeAndReadBackAsSent() = app {
        // the vendor's ladder shape: bands with a hole between them (60 to 80, then 100 on), a closed band and an open top
        val rule = scheme(tier(60, 80, cash(20_000)), tier(100, 180, cash(30_000)), tier(200, null, """{"kind":"sku","sku_id":${fx["s2"]},"qty":10}"""), more = """"gap_rule":"lower_tier","memo_label_en":"Brand offer",""")
        val r = create(adminW, ladderBody(rule, stacking = "additive", qualifying = "[${q("brand", fx["b1"]!!)}]"))
        r.expect(HttpStatusCode.Created)
        val o = r.obj()
        assertEquals("ladder", o.getValue("offer_type").jsonPrimitive.content)
        assertEquals("memo", o.getValue("level").jsonPrimitive.content)
        assertEquals("additive", o.getValue("stacking").jsonPrimitive.content)
        assertEquals(parsed(rule), o.getValue("rule"))
        val id = o.getValue("id").jsonPrimitive.content
        assertEquals("array", scalar("SELECT jsonb_typeof(v.rule #> '{scheme,tiers}') FROM app.offer_version v WHERE v.offer_id = $id"))
        // the free SKU of a tier travels in sku_units like a reward SKU, so the form can show it in packets
        assertTrue(o.getValue("sku_units").jsonArray.any { it.jsonObject.getValue("sku_id").jsonPrimitive.content.toLong() == fx["s2"] })
        val g = call(HttpMethod.Get, "/v1/admin/offers/$id", adminR)
        g.expect(HttpStatusCode.OK)
        assertEquals(parsed(rule), g.obj().getValue("rule"))
        // an offer of an older type carries no rule
        val flat = create(adminW).obj()
        assertTrue(flat.getValue("rule") is kotlinx.serialization.json.JsonNull)
        // a re-issue remembers the offer it was made from
        val again = create(adminW, ladderBody(rule, qualifying = "[${q("brand", fx["b1"]!!)}]", extra = ""","reissued_from_offer_id":$id"""))
        again.expect(HttpStatusCode.Created)
        assertEquals(id, again.obj().getValue("reissued_from_offer_id").jsonPrimitive.content)
        create(adminW, ladderBody(rule, qualifying = "[${q("brand", fx["b1"]!!)}]", extra = ""","reissued_from_offer_id":999999999""")).expect(HttpStatusCode.BadRequest, pointer = "body.reissued_from_offer_id")
    }

    @Test
    fun aLadderTheSharedRulesRefuseIsRefusedAtSaveWithThePlace() = app {
        suspend fun refuse(body: String, pointer: String) = create(adminW, body).expect(HttpStatusCode.BadRequest, pointer = pointer)
        val ok = scheme(tier(30, null, cash(5_000)))
        refuse(ladderBody(ok, level = "line"), "body.level")
        refuse(ladderBody(ok, stacking = "stackable"), "body.stacking")
        refuse(ladderBody(null), "body.rule")
        refuse(ladderBody(ok, extra = ""","discount_bp":500"""), "body.discount_bp")
        refuse(ladderBody(scheme(tier(10, 50, cash(1_000)), tier(50, null, cash(2_000)))), "body.rule.tiers[1].from_qty_base")
        refuse(ladderBody(scheme(tier(10, null, cash(1_000)), tier(50, null, cash(2_000)))), "body.rule.tiers[0].to_qty_base")
        refuse(ladderBody(scheme(tier(10, null, cash(1_000), kind = "rate"))), "body.rule.tiers[0].block_qty_base")
        refuse(ladderBody(scheme(tier(10, null, """{"kind":"cash","amount_mtk":"5"}"""))), "body.rule.tiers[0].benefits[0].amount_mtk")
        refuse(ladderBody("""{"basis":"group","surprise":1,"tiers":[${tier(10, null, cash(1_000))}]}"""), "body.rule.surprise")
        refuse(ladderBody(scheme(tier(10, null, cash(1_000)), more = """"must_include":[${q("brand", fx["b2"]!!)}],"""), qualifying = "[${q("brand", fx["b1"]!!)}]"), "body.rule.must_include")
        refuse(ladderBody(scheme(tier(10, null, """{"kind":"gift","gift_id":1,"qty":1}"""), more = """"cap":{"limit_mtk":1000},""")), "body.rule.cap")
        // a prize needs two to six weighted entries
        refuse(ladderBody(scheme(tier(10, null, """{"kind":"prize","prizes":[{"weight":1,"amount_mtk":1000}]}"""))), "body.rule.tiers[0].benefits")
        // the things a ladder names must exist
        refuse(ladderBody(scheme(tier(10, null, """{"kind":"sku","sku_id":999999999,"qty":10}"""))), "body.rule")
        refuse(ladderBody(scheme(tier(10, null, """{"kind":"gift","gift_id":999999999,"qty":1}"""))), "body.rule")
        // a rule on an older type, and "always adds" on a memo-level offer of an older type
        refuse(createBody(extra = ""","rule":$ok"""), "body.rule")
        refuse(ladderBody(null, type = "pct_discount", stacking = "additive", extra = ""","discount_bp":500,"threshold_qty_base":20"""), "body.stacking")
        // "always adds" on a line offer of an older type is allowed
        create(adminW, """{"request_uuid":"${uuid()}","code":"${code()}","group_code":"LAD-1","offer_type":"amount_per_unit","level":"line","title_en":"Adds","valid_from":"$from","valid_to":"$to","discount_mtk_per_unit":100,"qualifying":[],"scope":[],"stacking":"additive","change_reason":"$why"}""").expect(HttpStatusCode.Created)
    }

    @Test
    fun theDatabaseKeepsALadderVersionCoherent() {
        sql("INSERT INTO app.offer (code, group_code, status) VALUES ('LAD-DB', 'LAD-1', 'inactive')")
        val oid = scalar("SELECT id FROM app.offer WHERE code = 'LAD-DB'")
        fun insert(type: String, level: String, stacking: String, rule: String, bp: String = "NULL") =
            sql("INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, discount_bp, stacking, rule) VALUES ($oid, ${seq.incrementAndGet() + 1000}, '$type', '$level', 't', DATE '$from', DATE '$to', $bp, '$stacking', '$rule'::jsonb)")
        fun refusal(block: () -> Unit): String = runCatching(block).exceptionOrNull()?.let { e -> generateSequence(e) { it.cause }.joinToString(" | ") { it.message.orEmpty() } } ?: "accepted"
        val ok = """{"scheme":{"basis":"group","tiers":[]}}"""
        assertEquals("accepted", refusal { insert("ladder", "memo", "additive", ok) })
        assertTrue(refusal { insert("ladder", "memo", "exclusive", "{}") }.contains("offer_version_ladder_shape"), "a ladder without a scheme")
        assertTrue(refusal { insert("ladder", "line", "exclusive", ok) }.contains("offer_version_ladder_shape"), "a ladder at line level")
        assertTrue(refusal { insert("ladder", "memo", "stackable", ok) }.contains("offer_version_ladder_shape"), "a stackable ladder")
        assertTrue(refusal { insert("ladder", "memo", "exclusive", ok, bp = "500") }.contains("offer_version_ladder_shape"), "a ladder with a flat rate")
        assertTrue(refusal { insert("pct_discount", "line", "exclusive", ok, bp = "500") }.contains("offer_version_ladder_shape"), "a scheme on another type")
        assertTrue(refusal { insert("pct_discount", "line", "sometimes", "{}", bp = "500") }.contains("offer_version_stacking_check"), "an unknown stacking")
    }

    @Test
    fun anOfferGroupIsNamedByAWriterAndListedForEveryReader() = app {
        createId(ladderBody(scheme(tier(30, null, cash(5_000)))))
        val put = call(HttpMethod.Put, "/v1/admin/offer-groups/LAD-1", adminW, """{"name_en":"Black Diamond Advance","name_bn":null}""")
        put.expect(HttpStatusCode.OK)
        val first = put.obj()
        assertEquals("Black Diamond Advance", first.getValue("name_en").jsonPrimitive.content)
        val v1 = first.getValue("version").jsonPrimitive.content.toInt()
        // the same names again change nothing; other names raise the version and are audited
        assertEquals(v1, call(HttpMethod.Put, "/v1/admin/offer-groups/LAD-1", adminW, """{"name_en":"Black Diamond Advance"}""").obj().getValue("version").jsonPrimitive.content.toInt())
        assertEquals(v1 + 1, call(HttpMethod.Put, "/v1/admin/offer-groups/LAD-1", super1, """{"name_en":"BDA"}""").obj().getValue("version").jsonPrimitive.content.toInt())
        assertEquals(2, count("SELECT count(*) FROM app.audit_log WHERE entity = 'offer_group' AND entity_id = 'LAD-1'"))
        val list = call(HttpMethod.Get, "/v1/admin/offer-groups", adminR)
        list.expect(HttpStatusCode.OK)
        val row = list.obj().getValue("items").jsonArray.map { it.jsonObject }.single { it.getValue("group_code").jsonPrimitive.content == "LAD-1" }
        assertEquals("BDA", row.getValue("name_en").jsonPrimitive.content)
        assertTrue(row.getValue("offer_count").jsonPrimitive.content.toInt() >= 1)
        // a scoped reader of GET /v1/admin/offer-groups sees only the groups of the offers in its reach (a group code is offer data)
        createId(createBody(scope = "[${s("zone", fx["zoneA"]!!)}]").replace("\"group_code\":\"CAMP-1\"", "\"group_code\":\"GRP-ZA\""))
        createId(createBody(scope = "[${s("zone", fx["zoneB"]!!)}]").replace("\"group_code\":\"CAMP-1\"", "\"group_code\":\"GRP-ZB\""))
        suspend fun groups(token: String): Set<String> = call(HttpMethod.Get, "/v1/admin/offer-groups", token).also { it.expect(HttpStatusCode.OK) }.obj().getValue("items").jsonArray
            .map { it.jsonObject.getValue("group_code").jsonPrimitive.content }.toSet()
        assertTrue(groups(adminR).containsAll(setOf("GRP-ZA", "GRP-ZB", "LAD-1")))
        groups(tok("dmo3001", Role.DMO)).let { g -> assertTrue("GRP-ZB" in g && "GRP-ZA" !in g, "the DMO of zone B: $g") }
        groups(tok("wm3001", Role.WM)).let { g -> assertTrue("GRP-ZA" in g && "GRP-ZB" !in g, "the wing manager of zone A: $g") }
        // a reader cannot name a group; a user without the module reads nothing; a bad body is refused
        call(HttpMethod.Put, "/v1/admin/offer-groups/LAD-1", adminR, """{"name_en":"X"}""").expect(HttpStatusCode.Forbidden)
        call(HttpMethod.Get, "/v1/admin/offer-groups", adminNone).expect(HttpStatusCode.Forbidden)
        call(HttpMethod.Put, "/v1/admin/offer-groups/LAD-1", adminW, """{"name_en":"X","other":1}""").expect(HttpStatusCode.BadRequest, pointer = "body.other")
    }
}
