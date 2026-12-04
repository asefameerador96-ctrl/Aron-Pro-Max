package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.config.AuditWriter
import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.PromoSchemeJson
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import com.aktcl.aron.rules.MAX_COMBO_ITEMS
import com.aktcl.aron.rules.MAX_SETS_LIMIT
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoSchemes
import com.aktcl.aron.rules.PromoTiers
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.TierDraft
import com.aktcl.aron.rules.TierIssue
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

// ---------------------------------------------------------------------------------------------------------------------
// Discount-programme portal, admin surface (lane portal-discount-api, train 2; D-DISC-API-03; brief s6 and s8 defaults):
// listOffers, getOffer, listOfferVersions, createOffer (always a draft), updateOffer (a new version while draft),
// setOfferStatus (draft -> active by a SUPERADMIN, active -> inactive by SUPERADMIN or ADMIN with `w`).
// Hooks only for the field: nothing here changes pricing, the sale screen, memos, print or the bundle (docs/27). No discount
// engine, stacking evaluation, slab or threshold is invented: the rule is stored exactly as entered.
// ---------------------------------------------------------------------------------------------------------------------

@Serializable
data class OfferQualOut(val product_level: String, val product_id: Long)

@Serializable
data class OfferScopeOut(val node_type: String, val node_id: Long)

/** One quantity tier (contract 1.32.0, D-PROMO-SLAB-01): base units from [from_qty_base] up to [to_qty_base] (null = open-ended), and exactly one benefit member. */
@Serializable
data class OfferTierOut(val from_qty_base: Long, val to_qty_base: Long? = null, val discount_bp: Int? = null, val discount_mtk_per_unit: Long? = null, val reward_qty_base: Int? = null)

/** One item of a combo (contract 1.38.0, D-PROMO-COMBO-01): [qty_base] base units of [sku_id] that must be bought together with the other items. */
@Serializable
data class OfferComboOut(val sku_id: Long, val qty_base: Long)

@Serializable
data class OfferSkuUnitOut(val sku_id: Long, val base_unit: String, val pack_factor: Int, val field_unit: String)

@Serializable
data class OfferOut(
    val id: Long, val code: String, val group_code: String, val offer_type: String, val level: String, val title_en: String, val title_bn: String?,
    val valid_from: String, val valid_to: String, val threshold_qty_base: Int?, val discount_bp: Int?, val discount_mtk_per_unit: Long?,
    val reward_sku_id: Long?, val reward_qty_base: Int?, val qualifying: List<OfferQualOut>, val scope: List<OfferScopeOut>, val stacking: String,
    val status: String, val version: Int, val offer_version_id: Long, val version_no: Int, val change_reason: String?, val created_at: String,
    val updated_at: String, val sku_units: List<OfferSkuUnitOut>,
    /** Contract 1.32.0: the ordered quantity tiers; empty for a flat offer. */
    val tiers: List<OfferTierOut> = emptyList(),
    /** Contract 1.31.0: true when the caller created this offer or authored one of its versions, so it may not activate it (maker is not checker). */
    val made_by_you: Boolean = false,
    /** Contract 1.36.0 (D-PROMO-MECH-01): free goods of a DIFFERENT SKU than the bought line. Always sent. */
    val cross_sku: Boolean = false,
    /** Contract 1.36.0: memo-level (Entire Memo) offers: the qualifying memo value in milli-taka that triggers the offer; null when none. Always sent. */
    val min_memo_value_mtk: Long? = null,
    /** Contract 1.38.0 (D-PROMO-COMBO-01): the combo items (a memo-level offer needing all of them in one memo), ordered by SKU; empty for any other offer. Always sent. */
    val combo: List<OfferComboOut> = emptyList(),
    /** Contract 1.38.0: combo only, true = the benefit applies once per complete set (at most max_sets), false = once. Always sent. */
    val per_set: Boolean = false,
    /** Contract 1.38.0: combo with per_set only, 1 to 1000; null otherwise. Always sent. */
    val max_sets: Int? = null,
    /** Contract 1.59.0 (lane promo-engine-2): the ladder scheme (`LadderRule`) of a `ladder` offer; null for every other type. Always sent. */
    val rule: JsonObject? = null,
    /** Contract 1.59.0: the offer this one was re-issued from; null for an offer made from scratch. Always sent. */
    val reissued_from_offer_id: Long? = null,
)

@Serializable
data class OfferPageOut(val items: List<OfferOut>, val next_cursor: String?)

@Serializable
data class OfferVersionOut(
    val offer_version_id: Long, val offer_id: Long, val version_no: Int, val is_current: Boolean, val offer_type: String, val level: String,
    val title_en: String, val title_bn: String?, val valid_from: String, val valid_to: String, val threshold_qty_base: Int?, val discount_bp: Int?,
    val discount_mtk_per_unit: Long?, val reward_sku_id: Long?, val reward_qty_base: Int?, val qualifying: List<OfferQualOut>, val scope: List<OfferScopeOut>,
    val stacking: String, val change_reason: String?, val created_at: String, val sku_units: List<OfferSkuUnitOut>,
    /** Contract 1.32.0: the ordered quantity tiers; empty for a flat offer. */
    val tiers: List<OfferTierOut> = emptyList(),
    /** Contract 1.36.0 (D-PROMO-MECH-01): free goods of a DIFFERENT SKU than the bought line. Always sent. */
    val cross_sku: Boolean = false,
    /** Contract 1.36.0: memo-level (Entire Memo) offers: the qualifying memo value in milli-taka that triggers the offer; null when none. Always sent. */
    val min_memo_value_mtk: Long? = null,
    /** Contract 1.38.0 (D-PROMO-COMBO-01): see [OfferOut.combo]. Always sent. */
    val combo: List<OfferComboOut> = emptyList(),
    val per_set: Boolean = false,
    val max_sets: Int? = null,
    /** Contract 1.59.0: see [OfferOut.rule]. Always sent. */
    val rule: JsonObject? = null,
)

@Serializable
data class OfferVersionPageOut(val items: List<OfferVersionOut>, val next_cursor: String?)

class AdminOffersDeps(val db: Database, val reach: ReachResolver, val guard: AuthGuardDeps, val clock: AronClock = AronClock.SYSTEM)

internal val OFFER_READERS = setOf(Role.SUPERADMIN, Role.ADMIN, Role.NATIONAL, Role.TOP, Role.BRAND, Role.WM, Role.DMO, Role.TSO)
internal val OFFER_WRITERS = setOf(Role.SUPERADMIN, Role.ADMIN)
private val NATIONAL_READERS = setOf(Role.SUPERADMIN, Role.ADMIN, Role.NATIONAL, Role.TOP)
private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
internal const val MODULE = "discounts"

/** v1 offers: price-off per unit (money or percent) and quantity-based free goods. `drp_slide` is not offered in v1 (brief s4); bundle has no type. */
private val V1_TYPES = setOf("pct_discount", "amount_per_unit", "free_qty", "ladder")
private val ALL_TYPES = V1_TYPES + "drp_slide"
internal val PRODUCT_LEVELS = setOf("category", "brand", "variant", "sku")
private val SCOPE_TYPES = setOf("wing", "division", "territory", "zone", "route", "channel", "sub_channel", "audience")
internal const val MAX_MTK_PER_UNIT = 1_000_000_000_000L   // overflow guard for a later engine (qty x mtk fits in a Long), not a business rule
internal const val MAX_QTY_BASE = 100_000_000L

/** `listOffers`, `getOffer`, `listOfferVersions`, `createOffer`, `updateOffer`, `setOfferStatus`. */
fun Route.adminOffersRoutes(d: AdminOffersDeps) {
    authenticated(d.guard) {
        get("/admin/offers") { call.respond(listOffers(call, d)) }
        // contract 1.59.0: the names of the offer groups (constant segments, so they win over `{id}`)
        get("/admin/offer-groups") { call.respond(listOfferGroups(call, d)) }
        put("/admin/offer-groups/{code}") { call.respond(putOfferGroup(call, d)) }
        get("/admin/offers/{id}") { respondOffer(call, getOffer(call, d), HttpStatusCode.OK) }
        get("/admin/offers/{id}/versions") { call.respond(listVersions(call, d)) }
        post("/admin/offers") { val (o, code) = createOffer(call, d); respondOffer(call, o, code) }
        patch("/admin/offers/{id}") { respondOffer(call, updateOffer(call, d), HttpStatusCode.OK) }
        post("/admin/offers/{id}/status") { respondOffer(call, setStatus(call, d), HttpStatusCode.OK) }
    }
}

private suspend fun respondOffer(call: ApplicationCall, o: OfferOut, code: HttpStatusCode) {
    call.etag(o.version)
    call.respond(code, o)
}

// ------------------------------------------------------------------------------------------------ who may do what

internal fun forbidden(what: String) = ApiProblem(ProblemCode.ERR_FORBIDDEN, what)

/** Portal only (a phone token of the TSO app never reaches the discount screens), role-gated, and the ADMIN module grant judged here too when the grants are live. */
internal fun ApplicationCall.offerPrincipal(write: Boolean): AronPrincipal {
    val p = principal
    if (p.isPhone) throw forbidden("the discount programmes are a portal screen")
    val allowed = if (write) OFFER_WRITERS else OFFER_READERS
    if (p.role !in allowed) throw forbidden(if (write) "changing discount programmes needs the ADMIN or SUPERADMIN role" else "discount programmes are not available to this role")
    if (p.role == Role.ADMIN) p.modules?.let { m ->
        val a = m[MODULE] ?: throw forbidden("no access to module $MODULE")
        if (write && a != "w") throw forbidden("read-only access to module $MODULE")
    }
    return p
}

/** What a reader may see (server-side, from rows: the token's `brands` and `geo` claims are informational and never read here). */
internal sealed interface Vis {
    data object All : Vis
    data object Nobody : Vis
    data class Brands(val ids: List<Long>) : Vis
    data class Geo(val zones: List<Long>, val routes: List<Long>) : Vis
}

internal fun visibility(h: Handle, p: AronPrincipal, d: AdminOffersDeps, today: LocalDate): Vis = when (p.role) {
    in NATIONAL_READERS -> Vis.All
    Role.BRAND -> h.createQuery("SELECT brand_id FROM app.user_brand_scope WHERE user_id = :u ORDER BY brand_id").bind("u", p.userId).mapTo(Long::class.java).list()
        .let { if (it.isEmpty()) Vis.Nobody else Vis.Brands(it) }
    Role.WM, Role.DMO, Role.TSO -> d.reach.reach(p.userId, p.role, p.scopeVersion, today).let { r: Reach ->
        if (r.national) Vis.All else Vis.Geo(r.zoneIds.toList(), r.routeIds.toList())
    }
    else -> Vis.Nobody
}

internal class VisSql(val sql: String, val lists: Map<String, List<Long>>)

/**
 * SQL over a version row aliased [v]. Brand: the version names no product (all products) or one of its products is, or sits under, one of the
 * user's brands. Geography: the version names no wing/division/territory/zone/route (channel rows do not narrow geography) or one of them
 * contains a zone of the user's reach (or is a route of it). A version that mixes the user's places or brands with others is visible.
 */
internal fun visSql(vis: Vis, v: String): VisSql? = when (vis) {
    Vis.All -> null
    Vis.Nobody -> VisSql("FALSE", emptyMap())
    is Vis.Brands -> VisSql(
        "((NOT EXISTS (SELECT 1 FROM app.offer_version_product x WHERE x.offer_version_id = $v.id) AND ($v.rule -> 'combo' IS NULL OR EXISTS (SELECT 1 FROM jsonb_array_elements($v.rule -> 'combo') cb " +
            "JOIN app.sku cs ON cs.id = (cb ->> 'sku_id')::bigint JOIN app.product_node cn ON cn.id = cs.variant_id WHERE cn.parent_id IN (<vb>)))) OR EXISTS (SELECT 1 FROM app.offer_version_product x WHERE x.offer_version_id = $v.id AND (" +
            "(x.product_level = 'brand' AND x.product_id IN (<vb>)) " +
            "OR (x.product_level = 'variant' AND EXISTS (SELECT 1 FROM app.product_node n WHERE n.id = x.product_id AND n.parent_id IN (<vb>))) " +
            "OR (x.product_level = 'sku' AND EXISTS (SELECT 1 FROM app.sku s JOIN app.product_node n ON n.id = s.variant_id WHERE s.id = x.product_id AND n.parent_id IN (<vb>))) " +
            "OR (x.product_level = 'category' AND EXISTS (SELECT 1 FROM app.product_node br JOIN app.product_node sg ON sg.id = br.parent_id WHERE br.id IN (<vb>) AND sg.parent_id = x.product_id)))))",
        mapOf("vb" to vis.ids),
    )
    is Vis.Geo -> VisSql(
        "(NOT EXISTS (SELECT 1 FROM app.offer_version_scope s WHERE s.offer_version_id = $v.id AND s.node_type IN ('wing','division','territory','zone','route')) " +
            "OR EXISTS (SELECT 1 FROM app.offer_version_scope s WHERE s.offer_version_id = $v.id AND (" +
            "(s.node_type = 'zone' AND s.node_id IN (<vz>)) " +
            "OR (s.node_type = 'territory' AND EXISTS (SELECT 1 FROM app.zone zz WHERE zz.territory_id = s.node_id AND zz.id IN (<vz>))) " +
            "OR (s.node_type = 'division' AND EXISTS (SELECT 1 FROM app.zone zz JOIN app.territory tt ON tt.id = zz.territory_id WHERE tt.division_id = s.node_id AND zz.id IN (<vz>))) " +
            "OR (s.node_type = 'wing' AND EXISTS (SELECT 1 FROM app.zone zz JOIN app.territory tt ON tt.id = zz.territory_id JOIN app.division dd ON dd.id = tt.division_id WHERE dd.wing_id = s.node_id AND zz.id IN (<vz>))) " +
            "OR (s.node_type = 'route' AND EXISTS (SELECT 1 FROM app.route rr WHERE rr.id = s.node_id AND (rr.zone_id IN (<vz>) OR rr.id IN (<vr>)))))))",
        // An empty list would be invalid SQL; no id is ever -1.
        mapOf("vz" to vis.zones.ifEmpty { listOf(-1L) }, "vr" to vis.routes.ifEmpty { listOf(-1L) }),
    )
}

internal fun org.jdbi.v3.core.statement.Query.bindVis(s: VisSql?): org.jdbi.v3.core.statement.Query { s?.lists?.forEach { (k, v) -> bindList(k, v) }; return this }

internal fun today(d: AdminOffersDeps): LocalDate = BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate()

// ------------------------------------------------------------------------------------------------ reading

private const val VERSION_COLS = "v.id AS vid, v.offer_id, v.version_no, v.offer_type, v.level, v.title_en, v.title_bn, v.valid_from, v.valid_to, v.threshold_qty_base, v.discount_bp, " +
    "v.discount_mtk_per_unit, v.reward_sku_id, v.reward_qty_base, v.stacking, v.change_reason, v.created_at AS v_created_at, v.rule::text AS rule_json"

private class Row(
    val id: Long, val code: String, val group: String, val status: String, val version: Int, val createdAt: OffsetDateTime, val updatedAt: OffsetDateTime, val currentVid: Long?,
    val vid: Long, val no: Int, val type: String, val level: String, val titleEn: String, val titleBn: String?, val from: LocalDate, val to: LocalDate,
    val threshold: Int?, val bp: Int?, val mtk: Long?, val rewardSku: Long?, val rewardQty: Int?, val stacking: String, val reason: String?, val vCreated: OffsetDateTime,
    val tiers: List<OfferTierOut>, val crossSku: Boolean = false, val minMemoValue: Long? = null,
    val combo: List<OfferComboOut> = emptyList(), val perSet: Boolean = false, val maxSets: Int? = null,
    val scheme: JsonObject? = null, val reissuedFrom: Long? = null,
)

private const val ROW_SELECT = "SELECT o.id, o.code, o.group_code, o.status, o.version, o.created_at, o.updated_at, o.current_version_id, o.reissued_from_offer_id, $VERSION_COLS FROM app.offer o JOIN app.offer_version v ON v.offer_id = o.id"

private fun java.sql.ResultSet.row() = Row(
    getLong("id"), getString("code"), getString("group_code"), getString("status"), getInt("version"), getObject("created_at", OffsetDateTime::class.java),
    getObject("updated_at", OffsetDateTime::class.java), getObject("current_version_id") as Long?, getLong("vid"), getInt("version_no"), getString("offer_type"), getString("level"),
    getString("title_en"), getString("title_bn"), getObject("valid_from", LocalDate::class.java), getObject("valid_to", LocalDate::class.java),
    getObject("threshold_qty_base") as Int?, getObject("discount_bp") as Int?, getObject("discount_mtk_per_unit") as Long?, getObject("reward_sku_id") as Long?,
    getObject("reward_qty_base") as Int?, getString("stacking"), getString("change_reason"), getObject("v_created_at", OffsetDateTime::class.java),
    tiersOfRule(getString("rule_json")), crossSkuOfRule(getString("rule_json")), minMemoValueOfRule(getString("rule_json")),
    comboOfRule(getString("rule_json")), perSetOfRule(getString("rule_json")), maxSetsOfRule(getString("rule_json")),
    ruleMember(getString("rule_json"), "scheme") as? JsonObject, getObject("reissued_from_offer_id") as Long?,
)

private fun ruleMember(rule: String?, k: String): kotlinx.serialization.json.JsonElement? = (rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get(k)

/** The combo items of a version's `rule` jsonb (`{"combo":[{"sku_id":..,"qty_base":..}]}`, contract 1.38.0), ordered by SKU; empty when absent. */
internal fun comboOfRule(rule: String?): List<OfferComboOut> =
    (ruleMember(rule, "combo") as? JsonArray).orEmpty().map { e -> (e as JsonObject).let { OfferComboOut((it["sku_id"] as JsonPrimitive).content.toLong(), (it["qty_base"] as JsonPrimitive).content.toLong()) } }

/** `per_set` of a version's `rule` jsonb (contract 1.38.0); false when absent. */
internal fun perSetOfRule(rule: String?): Boolean = (ruleMember(rule, "per_set") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content == "true"

/** `max_sets` of a version's `rule` jsonb (contract 1.38.0); null when absent. */
internal fun maxSetsOfRule(rule: String?): Int? = (ruleMember(rule, "max_sets") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toInt()

/** `min_memo_value_mtk` of a version's `rule` jsonb (contract 1.36.0); null when absent. */
internal fun minMemoValueOfRule(rule: String?): Long? =
    ((rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("min_memo_value_mtk") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

/** `cross_sku` of a version's `rule` jsonb (`{"cross_sku":true}`, contract 1.36.0); false when absent. */
internal fun crossSkuOfRule(rule: String?): Boolean =
    ((rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("cross_sku") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content == "true"

/** The tiers stored in a version's `rule` jsonb (`{"tiers":[...]}`); empty for `{}`. Written by [ruleJson] only, so a row that does not read is a bug, not data. */
internal fun tiersOfRule(rule: String?): List<OfferTierOut> {
    val arr = (rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("tiers") as? JsonArray ?: return emptyList()
    fun JsonObject.l(k: String): Long? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()
    return arr.map { e -> (e as JsonObject).let { OfferTierOut(it.l("from_qty_base")!!, it.l("to_qty_base"), it.l("discount_bp")?.toInt(), it.l("discount_mtk_per_unit"), it.l("reward_qty_base")?.toInt()) } }
}

/** The `rule` jsonb of a version with [tiers] (`{}` without): fixed member order, so the stored text is the same for the same tiers. */
internal fun ruleJson(tiers: List<OfferTierOut>, crossSku: Boolean = false, minMemoValue: Long? = null, combo: List<OfferComboOut> = emptyList(), perSet: Boolean = false, maxSets: Int? = null): String =
    if (tiers.isEmpty() && !crossSku && minMemoValue == null && combo.isEmpty() && !perSet && maxSets == null) "{}"
    else buildJsonObject {
        if (tiers.isNotEmpty()) put("tiers", tiersJson(tiers)); if (crossSku) put("cross_sku", true); if (minMemoValue != null) put("min_memo_value_mtk", minMemoValue)
        if (combo.isNotEmpty()) put("combo", buildJsonArray { combo.forEach { c -> add(buildJsonObject { put("sku_id", c.sku_id); put("qty_base", c.qty_base) }) } })
        if (perSet) put("per_set", true); if (maxSets != null) put("max_sets", maxSets)
    }.toString()

internal fun tiersJson(tiers: List<OfferTierOut>): JsonArray = buildJsonArray {
    tiers.forEach { t ->
        add(buildJsonObject {
            put("from_qty_base", t.from_qty_base); put("to_qty_base", t.to_qty_base)
            t.discount_bp?.let { put("discount_bp", it) }; t.discount_mtk_per_unit?.let { put("discount_mtk_per_unit", it) }; t.reward_qty_base?.let { put("reward_qty_base", it) }
        })
    }
}

private class Extras(val qual: Map<Long, List<OfferQualOut>>, val scope: Map<Long, List<OfferScopeOut>>, val units: Map<Long, OfferSkuUnitOut>)

/** The SKUs a stored ladder scheme can give free; empty for no scheme or one the reader refuses (it is then shown as stored). */
private fun schemeSkus(scheme: JsonObject?): Set<Long> = scheme?.let { s -> runCatching { PromoSchemeJson.skuIds(PromoSchemeJson.parse(s)) }.getOrNull() }.orEmpty()

private fun extras(h: Handle, rows: List<Row>): Extras {
    if (rows.isEmpty()) return Extras(emptyMap(), emptyMap(), emptyMap())
    val vids = rows.map { it.vid }.distinct()
    val qual = h.createQuery("SELECT offer_version_id, product_level, product_id FROM app.offer_version_product WHERE offer_version_id IN (<v>) ORDER BY offer_version_id, product_level, product_id")
        .bindList("v", vids).map { rs, _ -> rs.getLong(1) to OfferQualOut(rs.getString(2), rs.getLong(3)) }.list().groupBy({ it.first }, { it.second })
    val scope = h.createQuery("SELECT offer_version_id, node_type, node_id FROM app.offer_version_scope WHERE offer_version_id IN (<v>) ORDER BY offer_version_id, node_type, node_id")
        .bindList("v", vids).map { rs, _ -> rs.getLong(1) to OfferScopeOut(rs.getString(2), rs.getLong(3)) }.list().groupBy({ it.first }, { it.second })
    val skuIds = (rows.mapNotNull { it.rewardSku } + rows.flatMap { r -> r.combo.map { it.sku_id } } + rows.flatMap { schemeSkus(it.scheme) } + qual.values.flatten().filter { it.product_level == "sku" }.map { it.product_id }).distinct()
    val units = if (skuIds.isEmpty()) emptyMap() else h.createQuery("SELECT id, base_unit, base_per_pack, category_code FROM app.sku WHERE id IN (<s>)").bindList("s", skuIds)
        .map { rs, _ -> OfferSkuUnitOut(rs.getLong(1), rs.getString(2), rs.getInt(3), fieldUnitOf(rs.getString(4), rs.getString(2))) }.list().associateBy { it.sku_id }
    return Extras(qual, scope, units)
}

/**
 * The unit the field apps count a SKU in (docs/34 s4.2), in the contract's `QtyUnit` words: `pack` for cigarettes, bidi (pending the owner's
 * confirmation) and lighters (a box of 25; "packet" or "box" is the app's label), `dozen` for matches, otherwise the SKU's own base unit.
 */
internal fun fieldUnitOf(categoryCode: String, baseUnit: String): String = when (categoryCode) {
    "cigarette", "bidi", "lighter" -> "pack"
    "match" -> "dozen"
    else -> baseUnit
}

private fun unitsOf(r: Row, e: Extras): List<OfferSkuUnitOut> =
    ((e.qual[r.vid].orEmpty().filter { it.product_level == "sku" }.map { it.product_id }) + listOfNotNull(r.rewardSku) + r.combo.map { it.sku_id } + schemeSkus(r.scheme)).distinct().sorted().mapNotNull { e.units[it] }

private fun offerOut(r: Row, e: Extras) = OfferOut(
    r.id, r.code, r.group, r.type, r.level, r.titleEn, r.titleBn, r.from.toString(), r.to.toString(), r.threshold, r.bp, r.mtk, r.rewardSku, r.rewardQty,
    e.qual[r.vid].orEmpty(), e.scope[r.vid].orEmpty(), r.stacking, r.status, r.version, r.vid, r.no, r.reason, r.createdAt.toInstant().wire(), r.updatedAt.toInstant().wire(), unitsOf(r, e), r.tiers, cross_sku = r.crossSku, min_memo_value_mtk = r.minMemoValue,
    combo = r.combo, per_set = r.perSet, max_sets = r.maxSets, rule = r.scheme, reissued_from_offer_id = r.reissuedFrom,
)

private fun versionOut(r: Row, e: Extras) = OfferVersionOut(
    r.vid, r.id, r.no, r.currentVid == r.vid, r.type, r.level, r.titleEn, r.titleBn, r.from.toString(), r.to.toString(), r.threshold, r.bp, r.mtk, r.rewardSku, r.rewardQty,
    e.qual[r.vid].orEmpty(), e.scope[r.vid].orEmpty(), r.stacking, r.reason, r.vCreated.toInstant().wire(), unitsOf(r, e), r.tiers, r.crossSku, r.minMemoValue, r.combo, r.perSet, r.maxSets, r.scheme,
)

/** One offer shown with [versionId] (null = its current version). */
internal fun loadOffer(h: Handle, offerId: Long, versionId: Long? = null, vis: VisSql? = null, lock: Boolean = false, me: Long? = null): OfferOut? {
    val join = if (versionId == null) "v.id = o.current_version_id" else "v.id = :vid"
    val q = h.createQuery("$ROW_SELECT AND $join WHERE o.id = :o" + (vis?.let { " AND " + it.sql } ?: "") + if (lock) " FOR UPDATE OF o" else "").bind("o", offerId)
    if (versionId != null) q.bind("vid", versionId)
    val row = q.bindVis(vis).map { rs, _ -> rs.row() }.findOne().orElse(null) ?: return null
    return offerOut(row, extras(h, listOf(row))).let { if (me != null) markMine(h, me, it) else it }
}

/** The users who made an offer: its creator and the author of every version (a version is one edit). Maker is not checker: none of them may activate it. */
internal fun makersOf(h: Handle, offerId: Long): Set<Long> =
    h.createQuery("SELECT created_by FROM app.offer WHERE id = :o AND created_by IS NOT NULL UNION SELECT created_by FROM app.offer_version WHERE offer_id = :o AND created_by IS NOT NULL")
        .bind("o", offerId).mapTo(Long::class.java).set()

/** Marks `made_by_you` on [offers] for [userId] (one query for the lot). */
private fun markMine(h: Handle, userId: Long, offers: List<OfferOut>): List<OfferOut> {
    if (offers.isEmpty()) return offers
    val ids = h.createQuery(
        "SELECT o.id FROM app.offer o WHERE o.id IN (<o>) AND (o.created_by = :u OR EXISTS (SELECT 1 FROM app.offer_version v WHERE v.offer_id = o.id AND v.created_by = :u))",
    ).bindList("o", offers.map { it.id }).bind("u", userId).mapTo(Long::class.java).set()
    return offers.map { if (it.id in ids) it.copy(made_by_you = true) else it }
}

private fun markMine(h: Handle, userId: Long, offer: OfferOut): OfferOut = markMine(h, userId, listOf(offer)).single()

private fun listOffers(call: ApplicationCall, d: AdminOffersDeps): OfferPageOut {
    val p = call.offerPrincipal(write = false)
    val q = call.request.queryParameters
    val limit = call.pageLimit(); val cursor = call.pageCursor()
    val status = q["status"]?.also { if (it !in setOf("draft", "active", "inactive")) adminBad("query.status", "not_in_enum") }
    val on = q["valid_on"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: adminBad("query.valid_on") }
    return d.db.jdbi.withHandle<OfferPageOut, Exception> { h ->
        val vis = visSql(visibility(h, p, d, today(d)), "v")
        val where = mutableListOf("v.id = o.current_version_id")
        if (status != null) where += "o.status = :status"
        if (on != null) where += "v.valid_from <= :on AND v.valid_to >= :on"
        if (cursor != null) where += "o.id < :cursor"
        if (vis != null) where += vis.sql
        val query = h.createQuery("$ROW_SELECT WHERE ${where.joinToString(" AND ")} ORDER BY o.id DESC LIMIT :lim").bind("lim", limit + 1)
        if (status != null) query.bind("status", status)
        if (on != null) query.bind("on", on)
        if (cursor != null) query.bind("cursor", cursor)
        val rows = query.bindVis(vis).map { rs, _ -> rs.row() }.list()
        val page = rows.take(limit)
        val e = extras(h, page)
        OfferPageOut(markMine(h, p.userId, page.map { offerOut(it, e) }), if (rows.size > limit) page.last().id.toString() else null)
    }
}

private fun getOffer(call: ApplicationCall, d: AdminOffersDeps): OfferOut {
    val p = call.offerPrincipal(write = false)
    val id = call.pathId()
    return d.db.jdbi.withHandle<OfferOut, Exception> { h ->
        loadOffer(h, id, vis = visSql(visibility(h, p, d, today(d)), "v"), me = p.userId) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no discount programme with this id in your reach")
    }
}

private fun listVersions(call: ApplicationCall, d: AdminOffersDeps): OfferVersionPageOut {
    val p = call.offerPrincipal(write = false)
    val id = call.pathId(); val limit = call.pageLimit(); val cursor = call.pageCursor()
    return d.db.jdbi.withHandle<OfferVersionPageOut, Exception> { h ->
        val vis = visSql(visibility(h, p, d, today(d)), "v")
        // The offer itself must be visible through its current version; then each version is judged on its own scope (a version outside the reach is not listed).
        h.createQuery("SELECT o.id FROM app.offer o JOIN app.offer_version v ON v.id = o.current_version_id WHERE o.id = :o" + (vis?.let { " AND " + it.sql } ?: "")).bind("o", id).bindVis(vis)
            .mapTo(Long::class.java).findOne().orElse(null) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no discount programme with this id in your reach")
        val where = mutableListOf("o.id = :o")
        if (cursor != null) where += "v.version_no < :cursor"
        if (vis != null) where += vis.sql
        val query = h.createQuery("SELECT o.id, o.code, o.group_code, o.status, o.version, o.created_at, o.updated_at, o.current_version_id, o.reissued_from_offer_id, $VERSION_COLS FROM app.offer o JOIN app.offer_version v ON v.offer_id = o.id " +
            "WHERE ${where.joinToString(" AND ")} ORDER BY v.version_no DESC LIMIT :lim").bind("o", id).bind("lim", limit + 1)
        if (cursor != null) query.bind("cursor", cursor)
        val rows = query.bindVis(vis).map { rs, _ -> rs.row() }.list()
        val page = rows.take(limit)
        val e = extras(h, page)
        OfferVersionPageOut(page.map { versionOut(it, e) }, if (rows.size > limit) page.last().no.toString() else null)
    }
}

// ------------------------------------------------------------------------------------------------ writing: parsing

/** The rule of one version, normalised (the fingerprint and the audit image are made from it). */
internal data class Spec(
    val type: String, val level: String, val titleEn: String, val titleBn: String?, val from: LocalDate, val to: LocalDate, val threshold: Int?, val bp: Int?, val mtk: Long?,
    val rewardSku: Long?, val rewardQty: Int?, val stacking: String, val qualifying: List<Pair<String, Long>>, val scope: List<Pair<String, Long>>,
    val tiers: List<OfferTierOut> = emptyList(), val crossSku: Boolean = false, val minMemoValue: Long? = null,
    val combo: List<OfferComboOut> = emptyList(), val perSet: Boolean = false, val maxSets: Int? = null,
    /** `ladder` only (contract 1.59.0): the scheme as sent (`LadderRule`); stored as `rule -> 'scheme'`. */
    val scheme: JsonObject? = null,
)

internal fun JsonObject.long(k: String, min: Long, max: Long, nullable: Boolean): Long? {
    val v = this[k] ?: return null
    if (v is JsonNull) { if (nullable) return null; adminBad("body.$k", "null_not_allowed") }
    if (v !is JsonPrimitive || v.isString) adminBad("body.$k", "not_an_integer")
    val n = v.content.toLongOrNull() ?: adminBad("body.$k", "not_an_integer")
    if (n !in min..max) adminBad("body.$k", "out_of_range")
    return n
}

internal fun JsonObject.bool(k: String): Boolean {
    val v = this[k]
    if (v !is JsonPrimitive || v is JsonNull || v.isString || (v.content != "true" && v.content != "false")) adminBad("body.$k", "not_a_boolean")
    return v.content == "true"
}

internal fun JsonObject.date(k: String): LocalDate? {
    val v = this[k] ?: return null
    if (v !is JsonPrimitive || !v.isString) adminBad("body.$k", "not_a_date")
    return runCatching { LocalDate.parse(v.content) }.getOrNull()?.takeIf { it.toString() == v.content } ?: adminBad("body.$k", "not_a_date")
}

internal fun JsonObject.pairs(k: String, max: Int, idKey: String, kindKey: String, kinds: Set<String>): List<Pair<String, Long>>? {
    val v = this[k] ?: return null
    if (v !is JsonArray) adminBad("body.$k", "not_an_array")
    if (v.size > max) adminBad("body.$k", "out_of_range")
    val out = LinkedHashSet<Pair<String, Long>>()
    v.forEachIndexed { i, e ->
        val o = e as? JsonObject ?: adminBad("body.$k[$i]", "not_an_object")
        val (kind, id) = atElement("body.$k[$i]") { o.only(setOf(kindKey, idKey)); o.enum(kindKey, kinds, required = true)!! to o.id(idKey, required = true)!! }
        if (!out.add(kind to id)) adminBad("body.$k[$i]", "duplicate")
    }
    return out.sortedWith(compareBy({ it.first }, { it.second }))
}

internal fun reasonOf(o: JsonObject): String {
    val raw = o.str("change_reason", 1, 2000, required = true)!!
    val t = raw.trim()
    if (t.length < 10 || t.length > 500) adminBad("body.change_reason", "length")
    return t
}

internal fun requestUuid(o: JsonObject): UUID {
    val s = o.str("request_uuid", 1, 64, required = true)!!
    if (!UUID_V4.matches(s)) adminBad("body.request_uuid", "not_a_uuid")
    return UUID.fromString(s)
}

private val RULE_MEMBERS = setOf(
    "offer_type", "level", "title_en", "title_bn", "valid_from", "valid_to", "threshold_qty_base", "discount_bp", "discount_mtk_per_unit", "reward_sku_id", "reward_qty_base",
    "stacking", "qualifying", "scope", "tiers", "cross_sku", "min_memo_value_mtk", "combo", "per_set", "max_sets", "rule",
)

/** Reads the rule members present in [o] over [base] (null base = a create: the required ones must be present). */
private fun readSpec(o: JsonObject, base: Spec?): Spec {
    val create = base == null
    fun has(k: String) = o.containsKey(k)
    val type = if (has("offer_type")) o.enum("offer_type", ALL_TYPES, required = true)!! else base?.type ?: adminBad("body.offer_type", "required")
    val level = if (has("level")) o.enum("level", setOf("line", "memo"), required = true)!! else base?.level ?: adminBad("body.level", "required")
    val titleEn = if (has("title_en")) o.str("title_en", 1, 200, required = true)!! else base?.titleEn ?: adminBad("body.title_en", "required")
    val titleBn = if (has("title_bn")) o.str("title_bn", 0, 200, required = false, nullable = true) else base?.titleBn
    val from = if (has("valid_from")) o.date("valid_from") ?: adminBad("body.valid_from", "required") else base?.from ?: adminBad("body.valid_from", "required")
    val to = if (has("valid_to")) o.date("valid_to") ?: adminBad("body.valid_to", "required") else base?.to ?: adminBad("body.valid_to", "required")
    val threshold = if (has("threshold_qty_base")) o.long("threshold_qty_base", 1, MAX_QTY_BASE, nullable = true)?.toInt() else base?.threshold
    val bp = if (has("discount_bp")) o.long("discount_bp", 1, 10000, nullable = true)?.toInt() else base?.bp
    val mtk = if (has("discount_mtk_per_unit")) o.long("discount_mtk_per_unit", 1, MAX_MTK_PER_UNIT, nullable = true) else base?.mtk
    val rewardSku = if (has("reward_sku_id")) o.long("reward_sku_id", 1, Long.MAX_VALUE, nullable = true) else base?.rewardSku
    val rewardQty = if (has("reward_qty_base")) o.long("reward_qty_base", 1, MAX_QTY_BASE, nullable = true)?.toInt() else base?.rewardQty
    val stacking = if (has("stacking")) o.enum("stacking", setOf("exclusive", "stackable", "additive"), required = true)!! else base?.stacking ?: adminBad("body.stacking", "required")
    val qualifying = if (has("qualifying")) o.pairs("qualifying", 100, "product_id", "product_level", PRODUCT_LEVELS)!! else base?.qualifying ?: adminBad("body.qualifying", "required")
    val scope = if (has("scope")) o.pairs("scope", 200, "node_id", "node_type", SCOPE_TYPES)!! else base?.scope ?: adminBad("body.scope", "required")
    val tiers = if (has("tiers")) readTiers(o) else base?.tiers.orEmpty()
    val crossSku = if (has("cross_sku")) o.bool("cross_sku") else base?.crossSku ?: false
    val minMemoValue = if (has("min_memo_value_mtk")) o.long("min_memo_value_mtk", 1, MAX_MTK_PER_UNIT, nullable = true) else base?.minMemoValue
    val combo = if (has("combo")) readCombo(o) else base?.combo.orEmpty()
    val perSet = if (has("per_set")) o.bool("per_set") else base?.perSet ?: false
    val maxSets = if (has("max_sets")) o.long("max_sets", 1, 1_000_000, nullable = true)?.toInt() else base?.maxSets
    val scheme = if (has("rule")) o["rule"].let { e -> if (e == null || e is JsonNull) null else e as? JsonObject ?: adminBad("body.rule", "not_an_object") } else base?.scheme
    if (create) listOf("offer_type", "level", "title_en", "valid_from", "valid_to", "stacking", "qualifying", "scope").forEach { if (!has(it)) adminBad("body.$it", "required") }
    val s = Spec(type, level, titleEn, titleBn, from, to, threshold, bp, mtk, rewardSku, rewardQty, stacking, qualifying, scope, tiers, crossSku, minMemoValue, combo, perSet, maxSets, scheme)
    checkRule(s)
    return s
}

private val COMBO_MEMBERS = setOf("sku_id", "qty_base")

/** Reads the `combo` member (null or [] = none), ordered by SKU; how many items, duplicates and the meaning are judged in [checkRule]. */
private fun readCombo(o: JsonObject): List<OfferComboOut> {
    val v = o["combo"] ?: return emptyList()
    if (v is JsonNull) return emptyList()
    if (v !is JsonArray) adminBad("body.combo", "not_an_array")
    if (v.size > MAX_COMBO_ITEMS) adminBad("body.combo", "combo_too_many")
    return v.mapIndexed { i, e ->
        val c = e as? JsonObject ?: adminBad("body.combo[$i]", "not_an_object")
        atElement("body.combo[$i]") {
            c.only(COMBO_MEMBERS)
            OfferComboOut(c.id("sku_id", required = true)!!, c.long("qty_base", 1, MAX_QTY_BASE, nullable = false) ?: adminBad("body.qty_base", "required"))
        }
    }.sortedBy { it.sku_id }
}

private val TIER_MEMBERS = setOf("from_qty_base", "to_qty_base", "discount_bp", "discount_mtk_per_unit", "reward_qty_base")

/** Reads the `tiers` member (a list of quantity tiers, null or [] = none); the meaning of the list is judged by [PromoTiers.validate] in [checkRule]. */
private fun readTiers(o: JsonObject): List<OfferTierOut> {
    val v = o["tiers"] ?: return emptyList()
    if (v is JsonNull) return emptyList()
    if (v !is JsonArray) adminBad("body.tiers", "not_an_array")
    if (v.size > PromoTiers.MAX_TIERS) adminBad("body.tiers", "tiers_too_many")
    return v.mapIndexed { i, e ->
        val t = e as? JsonObject ?: adminBad("body.tiers[$i]", "not_an_object")
        atElement("body.tiers[$i]") {
            t.only(TIER_MEMBERS)
            OfferTierOut(
                from_qty_base = t.long("from_qty_base", 1, MAX_QTY_BASE, nullable = false) ?: adminBad("body.from_qty_base", "required"),
                to_qty_base = t.long("to_qty_base", 1, MAX_QTY_BASE, nullable = true),
                discount_bp = t.long("discount_bp", 1, 10000, nullable = true)?.toInt(),
                discount_mtk_per_unit = t.long("discount_mtk_per_unit", 1, MAX_MTK_PER_UNIT, nullable = true),
                reward_qty_base = t.long("reward_qty_base", 1, MAX_QTY_BASE, nullable = true)?.toInt(),
            )
        }
    }
}

/** The pointer a [TierIssue] names: `body.tiers`, a flat member, or the member of one tier (`body.tiers[2].from_qty_base`). */
internal fun tierPointer(i: TierIssue): String = if (i.field == "tiers" || i.field == "threshold_qty_base") "body.${i.field}" else "body.tiers[${i.index}].${i.field}"

internal fun tierDrafts(tiers: List<OfferTierOut>) = tiers.map { TierDraft(it.from_qty_base, it.to_qty_base, it.discount_bp?.toLong(), it.discount_mtk_per_unit, it.reward_qty_base?.toLong()) }

/**
 * The tier rules of D-PROMO-SLAB-01 (the shared [PromoTiers.validate]): ordered, no overlap, no gap after the first threshold, an open top tier, one benefit per tier of the offer's type.
 * Judged at every save and publish, whichever way the tiers arrived (a create, or a patch over a stored version).
 */
internal fun checkTiers(type: String, threshold: Int?, tiers: List<OfferTierOut>, crossSku: Boolean = false) {
    if (tiers.isEmpty()) return
    val t = PromoType.entries.firstOrNull { it.wire == type } ?: adminBad("body.offer_type", "not_supported")
    PromoTiers.validate(t, tierDrafts(tiers), threshold?.toLong(), MAX_QTY_BASE, MAX_MTK_PER_UNIT, crossSku)?.let { adminBad(tierPointer(it), it.code) }
}

/** The V0003 CHECKs in code, plus the v1 limits (no drp_slide, no channel node) and one rule per type with nothing the type does not use. */
private fun checkRule(s: Spec) {
    if (s.type !in V1_TYPES) adminBad("body.offer_type", "not_supported")
    if (s.to.isBefore(s.from)) adminBad("body.valid_to", "before_valid_from")
    if (s.type == "ladder") { checkLadder(s); return }
    if (s.scheme != null) adminBad("body.rule", "not_applicable")
    // "always adds" (G-20) on an older type: a line offer only (a memo-level offer is exclusive or stackable)
    if (s.stacking == "additive" && s.level != "line") adminBad("body.stacking", "additive_needs_line_level")
    when (s.type) {
        "pct_discount" -> {
            if (s.bp == null && s.tiers.isEmpty()) adminBad("body.discount_bp", "required")
            if (s.bp != null && s.tiers.isNotEmpty()) adminBad("body.discount_bp", "not_applicable_with_tiers")
            if (s.mtk != null) adminBad("body.discount_mtk_per_unit", "not_applicable")
            if (s.rewardSku != null) adminBad("body.reward_sku_id", "not_applicable")
            if (s.rewardQty != null) adminBad("body.reward_qty_base", "not_applicable")
        }
        "amount_per_unit" -> {
            if (s.mtk == null && s.tiers.isEmpty()) adminBad("body.discount_mtk_per_unit", "required")
            if (s.mtk != null && s.tiers.isNotEmpty()) adminBad("body.discount_mtk_per_unit", "not_applicable_with_tiers")
            if (s.bp != null) adminBad("body.discount_bp", "not_applicable")
            if (s.rewardSku != null) adminBad("body.reward_sku_id", "not_applicable")
            if (s.rewardQty != null) adminBad("body.reward_qty_base", "not_applicable")
        }
        "free_qty" -> {
            if (s.rewardSku == null) adminBad("body.reward_sku_id", "required")
            if (s.rewardQty == null && s.tiers.isEmpty()) adminBad("body.reward_qty_base", "required")
            if (s.rewardQty != null && s.tiers.isNotEmpty()) adminBad("body.reward_qty_base", "not_applicable_with_tiers")
            if (s.threshold == null && s.combo.isEmpty()) adminBad("body.threshold_qty_base", "required")
            // S-PROMO1 (S1-R1): never more free than bought; the calculator also caps the free units at the bought quantity
            // (cross-SKU free goods are of another pack: the free units may exceed the bought block, D-PROMO-MECH-01)
            if (!s.crossSku && s.rewardQty != null && s.threshold != null && s.rewardQty > s.threshold) adminBad("body.reward_qty_base", "exceeds_threshold")
            if (s.bp != null) adminBad("body.discount_bp", "not_applicable")
            if (s.mtk != null) adminBad("body.discount_mtk_per_unit", "not_applicable")
        }
    }
    if (s.crossSku && s.type != "free_qty") adminBad("body.cross_sku", "not_applicable")
    // Entire Memo (D-PROMO-MECH-01): a memo-level offer is a percent or an amount off the memo once a memo quantity and/or value threshold is met
    if (s.level == "memo") {
        if (s.type == "free_qty" && s.combo.isEmpty()) adminBad("body.offer_type", "not_supported_at_memo_level")
        if (s.tiers.isNotEmpty()) adminBad("body.tiers", "not_applicable_at_memo_level")
        if (s.threshold == null && s.minMemoValue == null && s.combo.isEmpty()) adminBad("body.threshold_qty_base", "required_at_memo_level")
    } else if (s.minMemoValue != null) adminBad("body.min_memo_value_mtk", "not_applicable")
    // Combo (D-PROMO-COMBO-01): a memo-level offer whose condition is a list of SKUs with quantities bought together; no threshold of any kind, no qualifying products
    if (s.combo.isNotEmpty()) {
        if (s.level != "memo") adminBad("body.combo", "requires_memo_level")
        if (s.combo.size < 2) adminBad("body.combo", "combo_too_few")
        if (s.combo.size > MAX_COMBO_ITEMS) adminBad("body.combo", "combo_too_many")
        s.combo.map { it.sku_id }.let { ids -> ids.indices.firstOrNull { ids.indexOf(ids[it]) != it }?.let { adminBad("body.combo[$it]", "duplicate") } }
        if (s.threshold != null) adminBad("body.threshold_qty_base", "not_applicable_with_combo")
        if (s.minMemoValue != null) adminBad("body.min_memo_value_mtk", "not_applicable_with_combo")
        if (s.qualifying.isNotEmpty()) adminBad("body.qualifying", "not_applicable_with_combo")
        if (s.crossSku) adminBad("body.cross_sku", "not_applicable_with_combo")
        if (s.perSet && s.maxSets == null) adminBad("body.max_sets", "required_with_per_set")
        if (s.maxSets != null && !s.perSet) adminBad("body.max_sets", "not_applicable_without_per_set")
        if (s.maxSets != null && s.maxSets !in 1..MAX_SETS_LIMIT) adminBad("body.max_sets", "out_of_range")
    } else {
        if (s.perSet) adminBad("body.per_set", "not_applicable")
        if (s.maxSets != null) adminBad("body.max_sets", "not_applicable")
    }
    checkTiers(s.type, s.threshold, s.tiers, s.crossSku)
    if (s.scope.any { it.first == "channel" }) adminBad("body.scope", "channel_not_supported")
}

/** `/tiers/0/benefits/1/qty` of [PromoSchemeJson] as this API's pointer: `body.rule.tiers[0].benefits[1].qty`. */
internal fun schemePointer(pointer: String): String =
    "body.rule" + pointer.split('/').filter { it.isNotEmpty() }.joinToString("") { seg -> if (seg.all { it.isDigit() }) "[$seg]" else ".$seg" }

/**
 * A ladder offer (lane promo-engine-2, contract 1.59.0): the whole rule is the scheme in `rule`. It is stored at memo level (it measures over the memo, a line or the day by its own
 * `basis`), is exclusive or additive, and uses none of the typed rate members of the older types. The scheme is read by the one strict reader and judged by the shared rules, the same
 * two steps the bundle and the sync re-check take, so what is saved here is exactly what the phone computes.
 */
private fun checkLadder(s: Spec) {
    if (s.level != "memo") adminBad("body.level", "ladder_needs_memo_level")
    if (s.stacking != "exclusive" && s.stacking != "additive") adminBad("body.stacking", "not_applicable")
    if (s.threshold != null) adminBad("body.threshold_qty_base", "not_applicable")
    if (s.bp != null) adminBad("body.discount_bp", "not_applicable")
    if (s.mtk != null) adminBad("body.discount_mtk_per_unit", "not_applicable")
    if (s.rewardSku != null) adminBad("body.reward_sku_id", "not_applicable")
    if (s.rewardQty != null) adminBad("body.reward_qty_base", "not_applicable")
    if (s.tiers.isNotEmpty()) adminBad("body.tiers", "not_applicable")
    if (s.crossSku) adminBad("body.cross_sku", "not_applicable")
    if (s.minMemoValue != null) adminBad("body.min_memo_value_mtk", "not_applicable")
    if (s.combo.isNotEmpty()) adminBad("body.combo", "not_applicable")
    if (s.perSet) adminBad("body.per_set", "not_applicable")
    if (s.maxSets != null) adminBad("body.max_sets", "not_applicable")
    val obj = s.scheme ?: adminBad("body.rule", "required")
    val scheme = try { PromoSchemeJson.parse(obj) } catch (e: PromoSchemeJson.Bad) { adminBad(schemePointer(e.pointer), e.code) }
    PromoSchemes.validate(scheme, s.qualifying.map { ProductRef(it.first, it.second) }.toSet())?.let { i ->
        adminBad(if (i.index < 0) "body.rule.${i.field}" else "body.rule.tiers[${i.index}].${i.field}", i.code)
    }
    if (s.scope.any { it.first == "channel" }) adminBad("body.scope", "channel_not_supported")
}

internal fun refsExist(h: Handle, s: Spec) {
    // a ladder's free SKUs and gifts exist (a gift must be active); the tier boundaries are NOT held to whole packs (the vendor's ladders start at 30 or 210 sticks, D-PROMO2-03)
    s.scheme?.let { obj ->
        val scheme = PromoSchemeJson.parse(obj)
        PromoSchemeJson.skuIds(scheme).sorted().forEach { id -> if (!h.exists("SELECT 1 FROM app.sku WHERE id = :i", id)) adminBad("body.rule", "sku_not_found") }
        PromoSchemeJson.giftIds(scheme).sorted().forEach { id -> if (!h.exists("SELECT 1 FROM app.gift WHERE id = :i AND status = 'active'", id)) adminBad("body.rule", "gift_not_found") }
    }
    s.rewardSku?.let { id -> if (!h.exists("SELECT 1 FROM app.sku WHERE id = :i", id)) adminBad("body.reward_sku_id", "not_found") }
    s.combo.forEachIndexed { i, c -> if (!h.exists("SELECT 1 FROM app.sku WHERE id = :i", c.sku_id)) adminBad("body.combo[$i].sku_id", "not_found") }
    s.qualifying.forEachIndexed { i, (level, id) ->
        val ok = if (level == "sku") h.exists("SELECT 1 FROM app.sku WHERE id = :i", id) else h.exists("SELECT 1 FROM app.product_node WHERE id = :i AND level = '$level'", id)
        if (!ok) adminBad("body.qualifying[$i]", "not_found")
    }
    // Quantities are entered in whole packs in the field (docs/34 s4.2), so a base quantity must be a multiple of the pack size of the SKU it counts.
    fun pack(id: Long): Int = h.createQuery("SELECT base_per_pack FROM app.sku WHERE id = :i").bind("i", id).mapTo(Int::class.java).one()
    s.rewardSku?.let { id -> s.rewardQty?.let { q -> if (q % pack(id) != 0) adminBad("body.reward_qty_base", "not_a_multiple_of_pack_factor") } }
    s.combo.forEachIndexed { i, c -> if (c.qty_base % pack(c.sku_id) != 0L) adminBad("body.combo[$i].qty_base", "not_a_multiple_of_pack_factor") }
    s.threshold?.let { t -> s.qualifying.filter { it.first == "sku" }.forEach { (_, id) -> if (t % pack(id) != 0) adminBad("body.threshold_qty_base", "not_a_multiple_of_pack_factor") } }
    // the same whole-pack rule for the tiers: a tier starts (and a free reward counts) in whole packs of the SKUs it concerns
    s.tiers.forEachIndexed { i, t ->
        s.qualifying.filter { it.first == "sku" }.forEach { (_, id) -> if (t.from_qty_base % pack(id) != 0L) adminBad("body.tiers[$i].from_qty_base", "not_a_multiple_of_pack_factor") }
        if (s.type == "free_qty") s.rewardSku?.let { id -> t.reward_qty_base?.let { q -> if (q % pack(id) != 0) adminBad("body.tiers[$i].reward_qty_base", "not_a_multiple_of_pack_factor") } }
    }
    s.scope.forEachIndexed { i, (type, id) ->
        val table = when (type) { "wing" -> "app.wing"; "division" -> "app.division"; "territory" -> "app.territory"; "zone" -> "app.zone"; "route" -> "app.route"; "sub_channel" -> "app.sub_channel"; "audience" -> "app.audience_def_version"; else -> adminBad("body.scope[$i]", "channel_not_supported") }
        if (!h.exists("SELECT 1 FROM $table WHERE id = :i", id)) adminBad("body.scope[$i]", "not_found")
        // Lane audience-rules (contract 1.57.0): an offer names at most one audience version, and only one whose frozen membership run is complete, so every bundle that carries the offer carries its members.
        if (type == "audience") {
            if (s.scope.indexOfFirst { n -> n.first == "audience" } != i) adminBad("body.scope[$i]", ONE_AUDIENCE_ONLY)
            if (!audienceReady(h, id)) adminBad("body.scope[$i]", AUDIENCE_NOT_READY)
        }
    }
    // last, so every older check keeps its own pointer: the v1 same-SKU rule for free goods
    if (s.type == "free_qty" && !s.crossSku && s.combo.isEmpty()) s.rewardSku?.let { id -> if (!rewardQualifies(h, id, s.qualifying)) rewardNotQualifying("body.reward_sku_id") }
}

/**
 * v1 limit (D-PROMO-V1-03): free goods are the SAME SKU as the bought line, so the reward SKU must be one the offer qualifies on (its sku, variant, brand or category is
 * listed; an empty list means every product). A cross-SKU reward would publish and then never apply, so publish and activation refuse it, in both languages.
 */
internal const val REWARD_NOT_QUALIFYING = "reward_not_a_qualifying_sku"
private const val REWARD_NOT_QUALIFYING_MSG = "The free goods must be the same product as the bought goods: pick a reward SKU that the offer qualifies on. / বিনামূল্যের পণ্য অবশ্যই ক্রয় করা পণ্যের একই হতে হবে: অফারের যোগ্য পণ্যের মধ্য থেকে পুরস্কারের SKU বাছুন।"

internal fun rewardQualifies(h: Handle, rewardSku: Long, qualifying: List<Pair<String, Long>>): Boolean {
    if (qualifying.isEmpty()) return true
    val refs = h.createQuery(
        "SELECT s.id, s.variant_id, b.id, c.id FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id " +
            "JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE s.id = :s",
    ).bind("s", rewardSku).map { rs, _ -> setOf("sku" to rs.getLong(1), "variant" to rs.getLong(2), "brand" to rs.getLong(3), "category" to rs.getLong(4)) }.findOne().orElse(emptySet())
    return qualifying.any { it in refs }
}

/** The field code of the maker-is-checker refusal of an activation (403 ERR_FORBIDDEN, pointer `body.to_status`), with its Bangla plus English message. */
internal const val MAKER_IS_CHECKER = "maker_is_checker"
internal const val MAKER_IS_CHECKER_MSG = "The person who created or edited this programme cannot activate it: ask a different Super Admin. / যিনি এই কর্মসূচি তৈরি বা সম্পাদনা করেছেন তিনি এটি সক্রিয় করতে পারবেন না: অন্য একজন সুপার অ্যাডমিনকে বলুন।"

private fun rewardNotQualifying(pointer: String): Nothing =
    throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid $pointer", errors = listOf(FieldError(pointer, REWARD_NOT_QUALIFYING, REWARD_NOT_QUALIFYING_MSG)))

internal fun Handle.exists(sql: String, id: Long): Boolean = createQuery(sql).bind("i", id).mapTo(Int::class.java).findOne().isPresent

/** Canonical text of the SUPPLIED members of a request (not the merged result): a replay is told from a reused UUID by it. */
private fun fingerprint(kind: String, offerId: Long?, o: JsonObject): String {
    val canon = buildString {
        append(kind).append('|').append(offerId ?: 0)
        for (k in o.keys.sorted()) {
            if (k == "request_uuid") continue
            val v = o.getValue(k)
            append('|').append(k).append('=').append(
                when {
                    // JSON-encoded like every other member, so a reason holding "|" or "=" cannot be read as another member.
                    k == "change_reason" -> ((v as? JsonPrimitive)?.takeIf { it.isString }?.let { JsonPrimitive(it.content.trim()) } ?: v).toString()
                    // the tiers are an ORDERED list: only the members of each tier are put in order
                    k == "tiers" -> (v as? JsonArray)?.joinToString(";") { e -> (e as? JsonObject)?.entries?.sortedBy { it.key }?.joinToString(",") { "${it.key}:${it.value}" } ?: e.toString() } ?: v.toString()
                    k == "qualifying" || k == "scope" || k == "combo" -> (v as? JsonArray)?.map { e -> (e as? JsonObject)?.entries?.sortedBy { it.key }?.joinToString(",") { "${it.key}:${it.value}" } ?: e.toString() }?.sorted()?.joinToString(";") ?: v.toString()
                    else -> v.toString()
                },
            )
        }
    }
    return MessageDigest.getInstance("SHA-256").digest(canon.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun specJson(s: Spec): JsonObject = buildJsonObject {
    put("offer_type", s.type); put("level", s.level); put("title_en", s.titleEn); put("title_bn", s.titleBn)
    put("valid_from", s.from.toString()); put("valid_to", s.to.toString()); put("threshold_qty_base", s.threshold); put("discount_bp", s.bp)
    put("discount_mtk_per_unit", s.mtk); put("reward_sku_id", s.rewardSku); put("reward_qty_base", s.rewardQty); put("stacking", s.stacking)
    put("qualifying", buildJsonArray { s.qualifying.forEach { add(buildJsonObject { put("product_level", it.first); put("product_id", it.second) }) } })
    put("scope", buildJsonArray { s.scope.forEach { add(buildJsonObject { put("node_type", it.first); put("node_id", it.second) }) } })
    put("tiers", tiersJson(s.tiers))
    put("cross_sku", s.crossSku)
    put("min_memo_value_mtk", s.minMemoValue)
    put("combo", buildJsonArray { s.combo.forEach { c -> add(buildJsonObject { put("sku_id", c.sku_id); put("qty_base", c.qty_base) }) } })
    put("per_set", s.perSet)
    put("max_sets", s.maxSets)
    put("rule", s.scheme ?: JsonNull)
}

internal fun specOf(o: OfferOut) = Spec(
    o.offer_type, o.level, o.title_en, o.title_bn, LocalDate.parse(o.valid_from), LocalDate.parse(o.valid_to), o.threshold_qty_base, o.discount_bp, o.discount_mtk_per_unit,
    o.reward_sku_id, o.reward_qty_base, o.stacking, o.qualifying.map { it.product_level to it.product_id }.sortedWith(compareBy({ it.first }, { it.second })),
    o.scope.map { it.node_type to it.node_id }.sortedWith(compareBy({ it.first }, { it.second })), o.tiers, o.cross_sku, o.min_memo_value_mtk, o.combo, o.per_set, o.max_sets, o.rule,
)

internal fun insertVersion(h: Handle, offerId: Long, no: Int, s: Spec, reason: String, uuid: UUID, fp: String, actor: AronPrincipal, resultRow: Int): Long {
    val vid = h.createQuery(
        "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, title_bn, valid_from, valid_to, threshold_qty_base, discount_bp, discount_mtk_per_unit, " +
            "reward_sku_id, reward_qty_base, stacking, change_reason, created_by, request_uuid, request_fingerprint, result_row_version, rule) VALUES (:o, :n, :t, :l, :te, :tb, :vf, :vt, :th, :bp, :mtk, :rs, :rq, :st, :why, :by, :u, :fp, :rr, CAST(:rule AS jsonb)) RETURNING id",
    ).bind("o", offerId).bind("n", no).bind("t", s.type).bind("l", s.level).bind("te", s.titleEn).bindAny("tb", s.titleBn).bind("vf", s.from).bind("vt", s.to)
        .bindAny("th", s.threshold).bindAny("bp", s.bp).bindAny("mtk", s.mtk).bindAny("rs", s.rewardSku).bindAny("rq", s.rewardQty).bind("st", s.stacking)
        .bind("why", reason).bind("by", actor.userId).bind("u", uuid).bind("fp", fp).bind("rr", resultRow).bind("rule", s.scheme?.let { buildJsonObject { put("scheme", it) }.toString() } ?: ruleJson(s.tiers, s.crossSku, s.minMemoValue, s.combo, s.perSet, s.maxSets)).mapTo(Long::class.java).one()
    s.qualifying.forEach { (level, id) -> h.createUpdate("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) VALUES (:v, :l, :i)").bind("v", vid).bind("l", level).bind("i", id).execute() }
    s.scope.forEach { (type, id) -> h.createUpdate("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES (:v, :t, :i)").bind("v", vid).bind("t", type).bind("i", id).execute() }
    return vid
}

private fun org.jdbi.v3.core.statement.Query.bindAny(name: String, v: Any?): org.jdbi.v3.core.statement.Query = bind(name, v as Any?)

private fun lockRequest(h: Handle, uuid: UUID) { h.createQuery("SELECT pg_advisory_xact_lock(hashtext(:k))").bind("k", "offer_req:$uuid").mapTo(String::class.java).findOne() }

private data class Prior(val versionId: Long, val offerId: Long, val versionNo: Int, val fingerprint: String?, val resultRow: Int?)

private fun priorRequest(h: Handle, uuid: UUID): Prior? = h.createQuery("SELECT id, offer_id, version_no, request_fingerprint, result_row_version FROM app.offer_version WHERE request_uuid = :u").bind("u", uuid)
    .map { rs, _ -> Prior(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getObject(5) as Int?) }.findOne().orElse(null)

/** A request_uuid is one call: if it already made a status move, a create or a patch with it is a conflict (and the reverse in [setStatus]). */
private fun uuidUsedByStatus(h: Handle, uuid: UUID): Boolean =
    h.createQuery("SELECT 1 FROM app.offer_status_change WHERE request_uuid = :u").bind("u", uuid).mapTo(Int::class.java).findOne().isPresent

private fun uuidUsedByVersion(h: Handle, uuid: UUID): Boolean = priorRequest(h, uuid) != null

/** A replay answers the first result: the status and ETag the offer had right after the first call (null = a row from before V0157: the current ones). */
private fun firstResult(o: OfferOut, status: String, rowVersion: Int?) = if (rowVersion == null) o else o.copy(status = status, version = rowVersion)

internal fun conflict(msg: String) = ApiProblem(ProblemCode.ERR_CONFLICT, msg, errors = listOf(FieldError("body.request_uuid", "reused")))

// ------------------------------------------------------------------------------------------------ writing: handlers

private suspend fun createOffer(call: ApplicationCall, d: AdminOffersDeps): Pair<OfferOut, HttpStatusCode> {
    val p = call.offerPrincipal(write = true)
    val o = call.bodyObject()
    o.only(RULE_MEMBERS + setOf("request_uuid", "code", "group_code", "change_reason", "reissued_from_offer_id"))
    val uuid = requestUuid(o)
    // contract 1.59.0: a re-issue is a new draft offer (its own code and period) that remembers the offer it was copied from
    val reissuedFrom = o.id("reissued_from_offer_id", required = false, nullable = true)
    val code = o.str("code", 1, 40, required = true)!!.also { if (!CODE_RE.matches(it)) adminBad("body.code", "pattern") }
    val group = o.str("group_code", 1, 40, required = true)!!
    val reason = reasonOf(o)
    val spec = readSpec(o, null)
    val fp = fingerprint("create", null, o)
    return mapDb {
        d.db.jdbi.inTransaction<Pair<OfferOut, HttpStatusCode>, Exception> { h ->
            lockRequest(h, uuid)
            priorRequest(h, uuid)?.let { prior ->
                if (prior.fingerprint != fp || prior.versionNo != 1) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadOffer(h, prior.offerId, prior.versionId, me = p.userId)!!, "draft", prior.resultRow) to HttpStatusCode.Created
            }
            if (uuidUsedByStatus(h, uuid)) throw conflict("request_uuid already used for a status change")
            if (h.createQuery("SELECT 1 FROM app.offer WHERE code = :c").bind("c", code).mapTo(Int::class.java).findOne().isPresent)
                throw ApiProblem(ProblemCode.ERR_MASTER_DUPLICATE_CODE, "a discount programme with this code already exists", errors = listOf(FieldError("body.code", "duplicate")))
            refsExist(h, spec)
            reissuedFrom?.let { if (!h.exists("SELECT 1 FROM app.offer WHERE id = :i", it)) adminBad("body.reissued_from_offer_id", "not_found") }
            val id = h.createQuery("INSERT INTO app.offer (code, group_code, status, created_by, updated_by, reissued_from_offer_id) VALUES (:c, :g, 'draft', :by, :by, :rf) RETURNING id")
                .bind("c", code).bind("g", group).bind("by", p.userId).bindAny("rf", reissuedFrom).mapTo(Long::class.java).one()
            val vid = insertVersion(h, id, 1, spec, reason, uuid, fp, p, resultRow = 2)   // insert (1) + the link to the first version (2)
            h.createUpdate("UPDATE app.offer SET current_version_id = :v WHERE id = :o").bind("v", vid).bind("o", id).execute()
            val after = JsonObject(specJson(spec) + mapOf("code" to JsonPrimitive(code), "group_code" to JsonPrimitive(group), "status" to JsonPrimitive("draft"), "version_no" to JsonPrimitive(1), "request_uuid" to JsonPrimitive(uuid.toString())))
            AuditWriter.write(h, p, "offer", id.toString(), "create", null, after, reason, call.requestId)
            loadOffer(h, id, me = p.userId)!! to HttpStatusCode.Created
        }
    }
}

private suspend fun updateOffer(call: ApplicationCall, d: AdminOffersDeps): OfferOut {
    val p = call.offerPrincipal(write = true)
    val id = call.pathId()
    val ifMatch = call.ifMatch()
    val o = call.bodyObject()
    if (o.containsKey("status")) adminBad("body.status", "use_status_endpoint")
    o.only(RULE_MEMBERS + setOf("request_uuid", "change_reason"))
    val uuid = requestUuid(o)
    val reason = reasonOf(o)
    if (o.keys.none { it in RULE_MEMBERS }) adminBad("body", "no_change")
    val fp = fingerprint("patch", id, o)
    return mapDb {
        d.db.jdbi.inTransaction<OfferOut, Exception> { h ->
            lockRequest(h, uuid)
            priorRequest(h, uuid)?.let { prior ->
                if (prior.fingerprint != fp || prior.offerId != id) throw conflict("request_uuid already used for a different call")
                return@inTransaction firstResult(loadOffer(h, prior.offerId, prior.versionId, me = p.userId)!!, "draft", prior.resultRow)
            }
            if (uuidUsedByStatus(h, uuid)) throw conflict("request_uuid already used for a status change")
            val cur = loadOffer(h, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no discount programme with this id")
            if (cur.status != "draft") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "only a draft can change; an ${cur.status} programme is final (create a new one)")
            // D-PROMO-PORTAL-05: the rule of an offer whose campaign waits for approval (or is published) is frozen, so what was approved is what goes live
            campaignOfOffer(h, id)?.takeIf { it.second != "draft" }?.let { throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "this offer belongs to campaign ${it.first} (${it.second}); change it while the campaign is a draft", errors = listOf(FieldError("path.id", CAMPAIGN_MANAGED))) }
            if (cur.version != ifMatch) preconditionFailed(cur.version)
            val before = specOf(cur)
            val spec = readSpec(o, before)
            if (spec == before) adminBad("body", "no_change")
            refsExist(h, spec)
            val no = h.createQuery("SELECT max(version_no) + 1 FROM app.offer_version WHERE offer_id = :o").bind("o", id).mapTo(Int::class.java).one()
            val vid = insertVersion(h, id, no, spec, reason, uuid, fp, p, resultRow = cur.version + 1)   // the one update that follows adds 1
            h.createUpdate("UPDATE app.offer SET current_version_id = :v, updated_by = :by WHERE id = :o").bind("v", vid).bind("by", p.userId).bind("o", id).execute()
            AuditWriter.write(
                h, p, "offer", id.toString(), "new_version",
                JsonObject(specJson(before) + mapOf("version_no" to JsonPrimitive(cur.version_no))),
                JsonObject(specJson(spec) + mapOf("version_no" to JsonPrimitive(no), "request_uuid" to JsonPrimitive(uuid.toString()))), reason, call.requestId,
            )
            loadOffer(h, id, me = p.userId)!!
        }
    }
}

private suspend fun setStatus(call: ApplicationCall, d: AdminOffersDeps): OfferOut {
    val p = call.offerPrincipal(write = true)
    val id = call.pathId()
    val o = call.bodyObject()
    o.only(setOf("request_uuid", "to_status", "reason"))
    val uuid = requestUuid(o)
    val to = o.enum("to_status", setOf("active", "inactive"), required = true)!!
    val reason = o.str("reason", 1, 2000, required = true)!!.trim().also { if (it.length < 10 || it.length > 500) adminBad("body.reason", "length") }
    val ifMatchGiven: Int? = call.request.headers["If-Match"]?.let { call.ifMatch() }
    // Activation is the owner's decision (brief s8 Q3, as for prices): SUPERADMIN only. Ending is a write like any other.
    // Lane promo-engine-2 (D-PROMO2-08): cfg.promo.offer_activation = checker lets a second user with write on the module activate (maker is never checker, below). Read in the transaction.
    var refused: ApiProblem? = null
    val out = mapDb {
        refused = null
        d.db.jdbi.inTransaction<OfferOut, Exception> { h ->
            if (to == "active" && p.role != Role.SUPERADMIN && !activationByChecker(h)) throw forbidden("only a SUPERADMIN activates a discount programme")
            lockRequest(h, uuid)
            h.createQuery("SELECT offer_id, to_status, reason, result_row_version FROM app.offer_status_change WHERE request_uuid = :u").bind("u", uuid)
                .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getObject(4) as Int?) }.findOne().orElse(null)?.let { r ->
                    if (r[0] != id || r[1] != to || r[2] != reason) throw conflict("request_uuid already used for a different call")
                    return@inTransaction firstResult(loadOffer(h, id, me = p.userId)!!, to, r[3] as Int?)
                }
            if (uuidUsedByVersion(h, uuid)) throw conflict("request_uuid already used for a create or an update")
            val cur = loadOffer(h, id, lock = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "no discount programme with this id")
            // An If-Match is optional here (the move is judged by the status itself); when given it must be the offer's current row version.
            ifMatchGiven?.let { if (it != cur.version) preconditionFailed(cur.version) }
            // D-PROMO-PORTAL-05: an offer of an open campaign moves with its campaign (published through the approval engine), never on its own
            campaignOfOffer(h, id)?.let { throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "this offer belongs to campaign ${it.first} (${it.second}); publish, pause or end the campaign instead", errors = listOf(FieldError("path.id", CAMPAIGN_MANAGED))) }
            val allowed = (cur.status == "draft" && to == "active") || (cur.status == "active" && to == "inactive")
            if (!allowed) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "a ${cur.status} programme cannot move to $to (allowed: draft to active, active to inactive)")
            // Maker is not checker (S-PROMO-APPROVAL, D-PROMO-APPROVAL-01): the user who created the offer or authored any of its versions (an edit) may not activate it.
            // Judged on the server from the rows, after the replay and state checks. The refusal is audited (committed on its own: nothing else changes) and answered 403 below.
            val makers = if (to == "active") makersOf(h, id) else emptySet()
            if (to == "active" && p.userId in makers) {
                AuditWriter.write(
                    h, p, "offer", id.toString(), "activate_refused", auditObj("status" to cur.status),
                    auditObj("status" to cur.status, "refused" to MAKER_IS_CHECKER, "request_uuid" to uuid.toString(), "makers" to JsonArray(makers.sorted().map { JsonPrimitive(it) })), reason, call.requestId,
                )
                refused = ApiProblem(ProblemCode.ERR_FORBIDDEN, "the user who created or edited this programme cannot activate it", errors = listOf(FieldError("body.to_status", MAKER_IS_CHECKER, MAKER_IS_CHECKER_MSG)))
                return@inTransaction cur
            }
            // a free_qty version stored before the v1 same-SKU rule (a draft with a cross-SKU reward) cannot be activated: it would never apply
            if (to == "active" && cur.offer_type == "free_qty" && !cur.cross_sku && cur.reward_sku_id != null && !rewardQualifies(h, cur.reward_sku_id, cur.qualifying.map { it.product_level to it.product_id }))
                rewardNotQualifying("reward_sku_id")
            // checked again at activation (the write checked it too): an offer never goes live naming an audience without a complete run
            if (to == "active") cur.scope.firstOrNull { it.node_type == "audience" && !audienceReady(h, it.node_id) }?.let { adminBad("scope", AUDIENCE_NOT_READY) }
            if (to == "active" && LocalDate.parse(cur.valid_to).isBefore(today(d)))
                throw ApiProblem(ProblemCode.ERR_VALIDATION, "the programme ended on ${cur.valid_to}; make a new version with a later valid_to first", errors = listOf(FieldError("valid_to", "past")))
            h.createUpdate("INSERT INTO app.offer_status_change (offer_id, from_status, to_status, request_uuid, reason, actor, result_row_version) VALUES (:o, :f, :t, :u, :r, :a, :rr)")
                .bind("o", id).bind("f", cur.status).bind("t", to).bind("u", uuid).bind("r", reason).bind("a", p.userId).bind("rr", cur.version + 1).execute()
            h.createUpdate("UPDATE app.offer SET status = :t, updated_by = :by WHERE id = :o").bind("t", to).bind("by", p.userId).bind("o", id).execute()
            AuditWriter.write(
                h, p, "offer", id.toString(), if (to == "active") "activate" else "end",
                auditObj("status" to cur.status), auditObj("status" to to, "request_uuid" to uuid.toString()) .let { a ->
                    if (to == "active") JsonObject(a + mapOf("checker" to JsonPrimitive(p.userId), "makers" to JsonArray(makers.sorted().map { JsonPrimitive(it) }))) else a
                }, reason, call.requestId,
            )
            loadOffer(h, id, me = p.userId)!!
        }
    }
    refused?.let { throw it }
    return out
}

/** True when `cfg.promo.offer_activation` is `checker` (the global value, else the registry default; absent = superadmin, the rule before lane promo-engine-2). */
internal fun activationByChecker(h: Handle): Boolean = h.createQuery(
    "SELECT COALESCE((SELECT v.value FROM app.cfg_value v WHERE v.key = k.key AND v.scope_type = 'global' AND v.effective_from <= now() AND (v.effective_to IS NULL OR v.effective_to > now()) " +
        "ORDER BY v.effective_from DESC LIMIT 1), k.default_value)::text FROM app.cfg_key k WHERE k.key = 'cfg.promo.offer_activation'",
).mapTo(String::class.java).findOne().orElse(null) == "\"checker\""

// ------------------------------------------------------------------------------------------------ offer groups (contract 1.59.0)

@Serializable
data class OfferGroupOut(val group_code: String, val name_en: String?, val name_bn: String?, val offer_count: Int, val version: Int)

@Serializable
data class OfferGroupListOut(val items: List<OfferGroupOut>)

private const val GROUP_SELECT = "SELECT c.group_code, g.name_en, g.name_bn, (SELECT count(*) FROM app.offer o WHERE o.group_code = c.group_code)::int AS n, COALESCE(g.version, 0) AS version " +
    "FROM (SELECT group_code FROM app.offer UNION SELECT group_code FROM app.offer_group) c LEFT JOIN app.offer_group g ON g.group_code = c.group_code"

private fun java.sql.ResultSet.group() = OfferGroupOut(getString(1), getString(2), getString(3), getInt(4), getInt(5))

/**
 * The offer groups by code: the name the Promotion Report prints in its Brand column (a group with no name is shown by its code). A national reader gets every group in
 * use or named; a scoped reader (brand, wing, division, territory) only the groups of the offers in its reach, counted over those offers: a group code is offer data.
 */
private fun listOfferGroups(call: ApplicationCall, d: AdminOffersDeps): OfferGroupListOut {
    val p = call.offerPrincipal(write = false)
    return mapDb {
        d.db.jdbi.withHandle<OfferGroupListOut, Exception> { h ->
            val vis = visSql(visibility(h, p, d, today(d)), "v")
            val sql = if (vis == null) "$GROUP_SELECT ORDER BY c.group_code LIMIT 2000" else
                "SELECT c.group_code, g.name_en, g.name_bn, c.n, COALESCE(g.version, 0) AS version FROM (SELECT o.group_code, count(*)::int AS n FROM app.offer o " +
                    "JOIN app.offer_version v ON v.id = o.current_version_id WHERE ${vis.sql} GROUP BY o.group_code) c LEFT JOIN app.offer_group g ON g.group_code = c.group_code ORDER BY c.group_code LIMIT 2000"
            OfferGroupListOut(h.createQuery(sql).bindVis(vis).map { rs, _ -> rs.group() }.list())
        }
    }
}

/** Names an offer group (create or replace; idempotent: the same names twice change nothing the second time). Audited. */
private suspend fun putOfferGroup(call: ApplicationCall, d: AdminOffersDeps): OfferGroupOut {
    val p = call.offerPrincipal(write = true)
    val code = call.parameters["code"]?.takeIf { it.isNotBlank() && it.length <= 40 } ?: adminBad("path.code")
    val o = call.bodyObject()
    o.only(setOf("name_en", "name_bn"))
    val en = o.str("name_en", 1, 120, required = true)!!.trim().also { if (it.isEmpty()) adminBad("body.name_en", "required") }
    val bn = o.str("name_bn", 1, 120, required = false, nullable = true)?.trim()?.takeIf { it.isNotEmpty() }
    return mapDb {
        d.db.jdbi.inTransaction<OfferGroupOut, Exception> { h ->
            val before = h.createQuery("SELECT name_en, name_bn FROM app.offer_group WHERE group_code = :c FOR UPDATE").bind("c", code).map { rs, _ -> rs.getString(1) to rs.getString(2) }.findOne().orElse(null)
            if (before == null || before.first != en || before.second != bn) {
                h.createUpdate(
                    "INSERT INTO app.offer_group (group_code, name_en, name_bn, created_by, updated_by) VALUES (:c, :en, :bn, :by, :by) " +
                        "ON CONFLICT (group_code) DO UPDATE SET name_en = EXCLUDED.name_en, name_bn = EXCLUDED.name_bn, version = app.offer_group.version + 1, updated_at = now(), updated_by = EXCLUDED.updated_by",
                ).bind("c", code).bind("en", en).bindByType("bn", bn, String::class.java).bind("by", p.userId).execute()
                AuditWriter.write(h, p, "offer_group", code, if (before == null) "create" else "update", before?.let { auditObj("name_en" to it.first, "name_bn" to it.second) },
                    auditObj("name_en" to en, "name_bn" to bn), "offer group name", call.requestId)
            }
            h.createQuery("$GROUP_SELECT WHERE c.group_code = :c").bind("c", code).map { rs, _ -> rs.group() }.one()
        }
    }
}

/** Field codes of the audience scope node (lane audience-rules): the named version has no complete membership run; a second audience node on one offer. */
internal const val AUDIENCE_NOT_READY = "audience_not_ready"
internal const val ONE_AUDIENCE_ONLY = "one_audience_only"

/** True when the audience version has its membership run and the run is complete (a refused run is final: the offer needs a newer audience version). */
internal fun audienceReady(h: Handle, audienceVersionId: Long): Boolean =
    h.exists("SELECT 1 FROM app.audience_run WHERE audience_version_id = :i AND status = 'complete'", audienceVersionId)

/** Field code of the refusal of a direct change to an offer that a campaign manages (D-PROMO-PORTAL-05). */
internal const val CAMPAIGN_MANAGED = "managed_by_campaign"

/** The open campaign (code and status) an offer belongs to, or null: a campaign that has ended and released the offer does not count. */
internal fun campaignOfOffer(h: Handle, offerId: Long): Pair<String, String>? =
    h.createQuery("SELECT c.code, c.status FROM app.campaign_offer co JOIN app.campaign c ON c.id = co.campaign_id WHERE co.offer_id = :o AND co.released_at IS NULL")
        .bind("o", offerId).map { rs, _ -> rs.getString(1) to rs.getString(2) }.findOne().orElse(null)
