package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.PromoSchemeJson
import com.aktcl.aron.backend.platform.audience.AudienceMembership
import com.aktcl.aron.rules.ComboItem
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoLevel
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoSlabStep
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.time.LocalDate

/**
 * Reads of the offer tables for promotions (D-OWNER-PROMO-01, S-PROMO1): the bundle `offers` section for the phone and the
 * version rows the server re-check recomputes from. Both turn a database row into the SAME shared [PromoOffer], so phone and
 * server run `Promotions.apply` on identical inputs. An offer VERSION row is immutable (a rule change is a new version), so an
 * old memo can always be re-checked against the exact version it names.
 */
object PromoOffers {
    private val log = org.slf4j.LoggerFactory.getLogger(PromoOffers::class.java)

    /** One offer version: the shared rule plus the display members of the contract `Offer`. */
    data class Row(
        val offer: PromoOffer, val code: String, val groupCode: String, val status: String, val level: String,
        val titleEn: String, val titleBn: String?, val stacking: String, val rowVersion: Int, val versionNo: Int,
        /** True when this version is the offer's current (activated) one: an active offer is final, so only the current version ever went live; a superseded draft version never did. */
        val current: Boolean = true,
        /** LADDER only (lane promo-engine-2): the scheme as served in the offer member `rule` (the stored scheme with the gift names added); null for every other type. */
        val rule: JsonObject? = null,
    )

    private const val SELECT = """
        SELECT o.id AS offer_id, o.code, o.group_code, o.status, o.version AS row_version, v.id AS vid, v.version_no, v.offer_type, v.level, v.title_en, v.title_bn,
               v.valid_from, v.valid_to, v.threshold_qty_base, v.discount_bp, v.discount_mtk_per_unit, v.reward_sku_id, v.reward_qty_base, v.stacking, (o.current_version_id = v.id) AS is_current, v.rule::text AS rule_json
          FROM app.offer_version v JOIN app.offer o ON o.id = v.offer_id """

    /** The version rows of [ids] (any status), in id order; an id with no row is simply missing from the result, and a row the shared rule refuses is returned in [Loaded.invalid]. */
    class Loaded(val rows: List<Row>, val invalid: Map<Long, String>)

    fun byVersionIds(h: Handle, ids: Collection<Long>): Loaded =
        if (ids.isEmpty()) Loaded(emptyList(), emptyMap())
        else build(h, h.createQuery("$SELECT WHERE v.id = ANY(:ids) ORDER BY v.id").bindArray("ids", Long::class.javaObjectType, ids.toList()))

    // D-PROMO-PORTAL-04: an offer of a PAUSED campaign is left out of what the phone is served (the pause is reversible and leaves the offer row untouched); an offer in no campaign is not affected.
    private const val ACTIVE_WHERE = " WHERE o.status = 'active' AND o.current_version_id = v.id AND v.level IN ('line', 'memo') AND v.offer_type IN ('pct_discount','amount_per_unit','free_qty','ladder') AND " +
        // the kill switch of lane promo-engine-2: with cfg.promo.engine2_enabled off no ladder is served (and none is expected by the under-discount count)
        "(v.offer_type <> 'ladder' OR COALESCE((SELECT COALESCE((SELECT cv.value FROM app.cfg_value cv WHERE cv.key = k.key AND cv.scope_type = 'global' AND cv.effective_from <= now() " +
        "AND (cv.effective_to IS NULL OR cv.effective_to > now()) ORDER BY cv.effective_from DESC LIMIT 1), k.default_value) FROM app.cfg_key k WHERE k.key = 'cfg.promo.engine2_enabled'), 'true'::jsonb) = 'true'::jsonb) AND v.valid_to >= :d AND v.valid_from <= :hz " +
        "AND NOT EXISTS (SELECT 1 FROM app.campaign_offer co JOIN app.campaign c ON c.id = co.campaign_id WHERE co.offer_id = o.id AND co.released_at IS NULL AND c.status = 'paused') ORDER BY o.id"

    /** The CURRENT version of every ACTIVE line-level offer of a v1 type that is live on some day in [date, horizon], with its TRUE scope. */
    fun currentActive(h: Handle, date: LocalDate, horizon: LocalDate): List<Row> {
        val loaded = build(h, h.createQuery(SELECT + ACTIVE_WHERE).bind("d", date).bind("hz", horizon))
        loaded.invalid.forEach { (id, why) -> log.warn("offer version {} is not served: {}", id, why) }
        return loaded.rows
    }

    private val GEOGRAPHY = setOf("wing", "division", "territory", "zone", "route")

    /**
     * The quantity tiers (contract 1.32.0, D-PROMO-SLAB-01) of a version's `rule` jsonb, `{"tiers":[{"from_qty_base":..,"to_qty_base":..|null,"discount_bp"|"discount_mtk_per_unit"|"reward_qty_base":..}]}`, as the
     * calculator's steps; empty for `{}` or null. A list the shared rules refuse (overlap, two benefits) throws here, so [build] marks that version invalid and it is never served or recomputed on a guess.
     */
    fun tiersFromRule(rule: String?): List<PromoSlabStep> {
        val arr = (rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("tiers") as? JsonArray ?: return emptyList()
        fun JsonObject.l(k: String): Long? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()
        return arr.map { e ->
            val t = e as JsonObject
            PromoSlabStep(t.l("from_qty_base")!!, t.l("discount_bp")?.toInt(), t.l("discount_mtk_per_unit"), t.l("to_qty_base"), t.l("reward_qty_base"))
        }
    }

    /** The version row of the offer tables as the ONE shared [PromoOffer] (null = a type the calculator does not know); throws when the shared rules refuse the row. The phone reads the served JSON into the same value. */
    fun promoOffer(
        offerId: Long, versionId: Long, typeWire: String, from: LocalDate, to: LocalDate, threshold: Long?, bp: Int?, mtk: Long?, rewardSku: Long?, rewardQty: Long?,
        qualifying: Set<ProductRef>, scope: Set<ScopeRef>, rule: String?, level: String = "line", stacking: String = "exclusive", groupCode: String = "",
    ): PromoOffer? {
        val t = PromoType.entries.firstOrNull { it.wire == typeWire } ?: return null
        if (t == PromoType.LADDER) {
            // a ladder is its scheme (`rule -> 'scheme'`) and nothing else; a scheme the reader or the shared rules refuse throws, so the version is never served or recomputed on a guess
            val scheme = PromoSchemeJson.fromRule(rule) ?: throw IllegalArgumentException("a ladder offer has no scheme")
            return PromoOffer(offerId, versionId, t, from.toKotlinLocalDate(), to.toKotlinLocalDate(), qualifying = qualifying, scope = scope,
                level = PromoLevel.entries.firstOrNull { it.wire == level } ?: return null, scheme = scheme, additive = stacking == "additive", groupCode = groupCode)
        }
        return PromoOffer(offerId, versionId, t, from.toKotlinLocalDate(), to.toKotlinLocalDate(), threshold, bp, mtk, rewardSku, rewardQty, qualifying, scope, tiersFromRule(rule), crossSkuFromRule(rule),
            PromoLevel.entries.firstOrNull { it.wire == level } ?: return null, memoMinFromRule(rule), stacking == "stackable",
            comboFromRule(rule), perSetFromRule(rule), maxSetsFromRule(rule), additive = stacking == "additive", groupCode = groupCode)
    }

    private fun ruleObject(rule: String?): JsonObject? = rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject

    /** The combo items of a version's `rule` jsonb (`{"combo":[{"sku_id":1,"qty_base":20},...]}`, contract 1.38.0, D-PROMO-COMBO-01); empty when absent. A malformed item throws, so [build] marks that version invalid. */
    fun comboFromRule(rule: String?): List<ComboItem> =
        (ruleObject(rule)?.get("combo") as? JsonArray).orEmpty().map { e ->
            val o = e as JsonObject
            ComboItem((o["sku_id"] as JsonPrimitive).content.toLong(), (o["qty_base"] as JsonPrimitive).content.toLong())
        }

    /** `per_set` of a version's `rule` jsonb (combo, contract 1.38.0); false when absent. */
    fun perSetFromRule(rule: String?): Boolean = (ruleObject(rule)?.get("per_set") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content == "true"

    /** `max_sets` of a version's `rule` jsonb (combo with per_set, contract 1.38.0); null when absent. */
    fun maxSetsFromRule(rule: String?): Int? = (ruleObject(rule)?.get("max_sets") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toInt()

    /** `cross_sku` of a version's `rule` jsonb (`{"cross_sku":true}`, contract 1.36.0, D-PROMO-MECH-01); false when absent. */
    fun crossSkuFromRule(rule: String?): Boolean =
        ((rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("cross_sku") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content == "true"

    /** `min_memo_value_mtk` of a version's `rule` jsonb (Entire Memo, contract 1.36.0); null when absent. */
    fun memoMinFromRule(rule: String?): Long? =
        ((rule?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) } as? JsonObject)?.get("min_memo_value_mtk") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

    private fun tierJson(t: PromoSlabStep): JsonObject = buildJsonObject {
        put("from_qty_base", t.fromQtyBase); put("to_qty_base", t.toQtyBase?.let { JsonPrimitive(it) } ?: JsonNull)
        t.bp?.let { put("discount_bp", it) }; t.mtkPerUnit?.let { put("discount_mtk_per_unit", it) }; t.rewardQtyBase?.let { put("reward_qty_base", it) }
    }

    /** The scope chain (wing, division, territory, zone, route) of each route in [routeIds]. */
    private fun routeChains(h: Handle, routeIds: Collection<Long>): Map<Long, Set<ScopeRef>> =
        if (routeIds.isEmpty()) emptyMap()
        else h.createQuery(
            "SELECT r.id, d.wing_id, t.division_id, z.territory_id, r.zone_id FROM app.route r JOIN app.zone z ON z.id = r.zone_id " +
                "JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE r.id = ANY(:r)",
        ).bindArray("r", Long::class.javaObjectType, routeIds.toList()).map { rs, _ ->
            rs.getLong(1) to setOf(ScopeRef("wing", rs.getLong(2)), ScopeRef("division", rs.getLong(3)), ScopeRef("territory", rs.getLong(4)), ScopeRef("zone", rs.getLong(5)), ScopeRef("route", rs.getLong(1)))
        }.list().toMap()

    /**
     * What the phone is served for a bundle of [routeIds]: the live offers of [currentActive] whose geography reaches at least one of those routes. The phone knows only the route and
     * sub-channel of the outlet it sells to, so each geography node of an offer's scope (wing, division, territory, zone or route) is RESOLVED here against each route's own chain and replaced
     * by the matching `route` nodes: the same decision the server re-check takes from the outlet's full chain, whichever zone the route sits in (an SR on a covering assignment works routes
     * of another zone than home). Channel and sub-channel nodes stay as they are (AND across the groups, `Promotions.eligible`).
     */
    fun activeFor(h: Handle, date: LocalDate, horizon: LocalDate, routeIds: Collection<Long>): List<Row> {
        val chains = routeChains(h, routeIds)
        return currentActive(h, date, horizon).mapNotNull { r ->
            val geo = r.offer.scope.filter { it.type in GEOGRAPHY }
            if (geo.isEmpty()) return@mapNotNull r
            val reach = chains.filterValues { chain -> geo.any { it in chain } }.keys.sorted()
            if (reach.isEmpty()) null else r.copy(offer = r.offer.copy(scope = (r.offer.scope - geo.toSet()) + reach.map { ScopeRef("route", it) }))
        }
    }

    private fun scopesOf(h: Handle, vids: List<Long>): Map<Long, List<Pair<String, Long>>> =
        if (vids.isEmpty()) emptyMap()
        else h.createQuery("SELECT offer_version_id, node_type, node_id FROM app.offer_version_scope WHERE offer_version_id = ANY(:v) ORDER BY 1, 2, 3")
            .bindArray("v", Long::class.javaObjectType, vids).map { rs, _ -> rs.getLong(1) to (rs.getString(2) to rs.getLong(3)) }.list().groupBy({ it.first }, { it.second })

    private fun build(h: Handle, q: org.jdbi.v3.core.statement.Query): Loaded {
        class Raw(val offerId: Long, val vid: Long, val type: String, val from: LocalDate, val to: LocalDate, val threshold: Long?, val bp: Int?, val mtk: Long?, val rewardSku: Long?, val rewardQty: Long?, val row: (Set<ProductRef>, Set<ScopeRef>) -> Row?, val invalid: (Set<ProductRef>, Set<ScopeRef>) -> String?)
        val raws = q.map { rs, _ ->
            fun long(c: String): Long? = rs.getLong(c).takeUnless { rs.wasNull() }
            fun int(c: String): Int? = rs.getInt(c).takeUnless { rs.wasNull() }
            val type = rs.getString("offer_type"); val from = rs.getDate("valid_from").toLocalDate(); val to = rs.getDate("valid_to").toLocalDate()
            val offerId = rs.getLong("offer_id"); val vid = rs.getLong("vid"); val threshold = long("threshold_qty_base"); val bp = int("discount_bp"); val mtk = long("discount_mtk_per_unit")
            val rewardSku = long("reward_sku_id"); val rewardQty = long("reward_qty_base")
            val code = rs.getString("code"); val group = rs.getString("group_code"); val status = rs.getString("status"); val level = rs.getString("level")
            val tEn = rs.getString("title_en"); val tBn = rs.getString("title_bn"); val stacking = rs.getString("stacking"); val rv = rs.getInt("row_version"); val vn = rs.getInt("version_no"); val cur = rs.getBoolean("is_current")
            val rule = rs.getString("rule_json")
            fun offer(q: Set<ProductRef>, s: Set<ScopeRef>): PromoOffer? = promoOffer(offerId, vid, type, from, to, threshold, bp, mtk, rewardSku, rewardQty, q, s, rule, level, stacking, group)
            val served = if (type == "ladder") runCatching { PromoSchemeJson.schemeObject(rule) }.getOrNull() else null
            Raw(offerId, vid, type, from, to, threshold, bp, mtk, rewardSku, rewardQty,
                { q, s -> runCatching { offer(q, s) }.getOrNull()?.let { Row(it, code, group, status, level, tEn, tBn, stacking, rv, vn, cur, served) } },
                { q, s -> if (PromoType.entries.none { it.wire == type }) "offer_type $type is not a v1 promotion type" else runCatching { offer(q, s) }.exceptionOrNull()?.message },
            )
        }.list()
        if (raws.isEmpty()) return Loaded(emptyList(), emptyMap())
        val vids = raws.map { it.vid }
        val quals = h.createQuery("SELECT offer_version_id, product_level, product_id FROM app.offer_version_product WHERE offer_version_id = ANY(:v)")
            .bindArray("v", Long::class.javaObjectType, vids).map { rs, _ -> rs.getLong(1) to ProductRef(rs.getString(2), rs.getLong(3)) }.list().groupBy({ it.first }, { it.second })
        val scopes = scopesOf(h, vids)
        val rows = ArrayList<Row>(); val invalid = LinkedHashMap<Long, String>()
        for (r in raws) {
            val q = quals[r.vid].orEmpty().toSet(); val s = scopes[r.vid].orEmpty().map { ScopeRef(it.first, it.second) }.toSet()
            val row = r.row(q, s)
            if (row != null) rows += row else invalid[r.vid] = r.invalid(q, s) ?: "the version cannot be read as a promotion"
        }
        // the gift names of the served ladders (the phone shows and prints them; it has no gift catalogue of its own for promotions)
        val gifts = rows.mapNotNull { it.offer.scheme }.flatMap { PromoSchemeJson.giftIds(it) }.distinct()
        if (gifts.isEmpty()) return Loaded(rows, invalid)
        val names = h.createQuery("SELECT id, name_en, name_bn FROM app.gift WHERE id = ANY(:g)").bindArray("g", Long::class.javaObjectType, gifts)
            .map { rs, _ -> rs.getLong(1) to (rs.getString(2) to rs.getString(3)) }.list().toMap()
        return Loaded(rows.map { r -> if (r.rule == null) r else r.copy(rule = PromoSchemeJson.withGiftNames(r.rule, names)) }, invalid)
    }

    /** The contract `Offer` member set (additionalProperties false) of one served row. */
    fun json(r: Row): JsonObject {
        val o = r.offer
        return buildJsonObject {
            put("id", o.offerId); put("code", r.code); put("group_code", r.groupCode); put("offer_type", o.type.wire); put("level", r.level)
            put("title_en", r.titleEn); put("title_bn", r.titleBn?.let { JsonPrimitive(it) } ?: JsonNull)
            put("valid_from", o.validFrom.toString()); put("valid_to", o.validTo.toString())
            put("threshold_qty_base", o.thresholdQtyBase?.let { JsonPrimitive(it) } ?: JsonNull)
            put("discount_bp", o.discountBp?.let { JsonPrimitive(it) } ?: JsonNull)
            put("discount_mtk_per_unit", o.discountMtkPerUnit?.let { JsonPrimitive(it) } ?: JsonNull)
            put("reward_sku_id", o.rewardSkuId?.let { JsonPrimitive(it) } ?: JsonNull)
            put("reward_qty_base", o.rewardQtyBase?.let { JsonPrimitive(it) } ?: JsonNull)
            put("qualifying", JsonArray(o.qualifying.sortedWith(compareBy({ it.level }, { it.id })).map { buildJsonObject { put("product_level", it.level); put("product_id", it.id) } }))
            put("scope", JsonArray(o.scope.sortedWith(compareBy({ it.type }, { it.id })).map { buildJsonObject { put("node_type", it.type); put("node_id", it.id) } }))
            put("tiers", JsonArray(o.slabs.map { tierJson(it) }))
            put("cross_sku", o.crossSku)
            put("min_memo_value_mtk", o.memoMinValueMtk?.let { JsonPrimitive(it) } ?: JsonNull)
            put("combo", JsonArray(o.combo.map { buildJsonObject { put("sku_id", it.skuId); put("qty_base", it.qtyBase) } }))
            put("per_set", o.perSet)
            put("max_sets", o.maxSets?.let { JsonPrimitive(it) } ?: JsonNull)
            put("stacking", r.stacking); put("status", r.status); put("version", r.rowVersion)
            put("offer_version_id", o.offerVersionId); put("version_no", r.versionNo)
            r.rule?.let { put("rule", it) } // contract 1.59.0: only a ladder carries it
        }
    }

    /**
     * The geography nodes an outlet sits in, as [ScopeRef]s: wing, division, territory, zone, route and sub-channel; empty when the outlet is unknown. SERVER data only (S-R3 B6): the chain of
     * the OUTLET's own route, never a route the client names (an SR on routes A and B could otherwise sell at an outlet of A with `route_id` B and take B's offer). ONE source for the zone, here
     * and in [routeChains]: the zone of the outlet's route, the outlet's own zone only when it has no route.
     *
     * LIMIT (stated, not hidden): the nodes are read from the outlet as it is NOW. `app.outlet_placement_history` (V0004) records the route an outlet had on each day, so judging a memo by the
     * route of its business date is possible and is a LATER improvement (not done in v1): until then an outlet moved to another route after the phone priced a sale makes a claim that no longer
     * holds, and that memo is held for review (an honest mid-day move is held, never dropped).
     */
    fun outletNodes(h: Handle, outletId: Long): Set<ScopeRef> = ownNodes(h, outletId) + AudienceMembership.versionIdsOf(h, outletId).map { ScopeRef(AUDIENCE, it) }

    /** Scope node type of an audience version (`app.audience_def_version.id`), lane audience-rules. Membership is frozen per version and has no date, so a past memo is always judged the same way. */
    const val AUDIENCE = "audience"

    /**
     * The bundle `audiences` section (contract 1.57.0): one entry per audience version named by a scope node of [served], with the members among [outletIds] in ascending order. Null when no
     * served offer names an audience, so the member is left out of the JSON. At most [MAX_BUNDLE_AUDIENCES] entries (the contract's maxItems), the lowest version ids first.
     */
    fun audienceSections(h: Handle, served: List<Row>, outletIds: Collection<Long>): List<BundleAudience>? {
        val vids = served.flatMap { r -> r.offer.scope.filter { it.type == AUDIENCE }.map { it.id } }.distinct().sorted()
        if (vids.isEmpty()) return null
        if (vids.size > MAX_BUNDLE_AUDIENCES) log.warn("{} audience versions are named by the served offers; only the first {} are sent", vids.size, MAX_BUNDLE_AUDIENCES)
        val sent = vids.take(MAX_BUNDLE_AUDIENCES)
        val members = AudienceMembership.membersAmong(h, sent, outletIds)
        return sent.map { v -> BundleAudience(v, members[v].orEmpty()) }
    }

    const val MAX_BUNDLE_AUDIENCES = 50

    private fun ownNodes(h: Handle, outletId: Long): Set<ScopeRef> =
        h.createQuery(
            "SELECT d.wing_id, t.division_id, z.territory_id, z.id, o.route_id, o.sub_channel_id FROM app.outlet o LEFT JOIN app.route r ON r.id = o.route_id " +
                "JOIN app.zone z ON z.id = COALESCE(r.zone_id, o.zone_id) JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE o.id = :o",
        ).bind("o", outletId).map { rs, _ ->
            fun l(i: Int): Long? = rs.getLong(i).takeUnless { rs.wasNull() }
            listOfNotNull(l(1)?.let { ScopeRef("wing", it) }, l(2)?.let { ScopeRef("division", it) }, l(3)?.let { ScopeRef("territory", it) },
                l(4)?.let { ScopeRef("zone", it) }, l(5)?.let { ScopeRef("route", it) }, l(6)?.let { ScopeRef("sub_channel", it) })
        }.findOne().orElse(emptyList()).toSet()

    /** When each offer first went live and last ended, from the append-only `app.offer_status_change` trail (`at` of the first move to `active`, of the last move to `inactive`). */
    fun activity(h: Handle, offerIds: Collection<Long>): Map<Long, Pair<java.time.Instant?, java.time.Instant?>> =
        if (offerIds.isEmpty()) emptyMap()
        else h.createQuery(
            "SELECT offer_id, min(at) FILTER (WHERE to_status = 'active'), max(at) FILTER (WHERE to_status = 'inactive') FROM app.offer_status_change WHERE offer_id = ANY(:o) GROUP BY offer_id",
        ).bindArray("o", Long::class.javaObjectType, offerIds.toList()).map { rs, _ ->
            rs.getLong(1) to (rs.getTimestamp(2)?.toInstant() to rs.getTimestamp(3)?.toInstant())
        }.list().toMap()

    /**
     * The offers of [offerIds] whose campaign was paused on business date [day] (a pause interval covers it, both ends inclusive; an open pause covers every later day). The server re-check never holds a memo of such a
     * day against its offer: the phone may have sold it with or without the offer, depending on when its bundle was downloaded (D-PROMO-PORTAL-04).
     */
    fun pausedOn(h: Handle, offerIds: Collection<Long>, day: java.time.LocalDate): Set<Long> =
        if (offerIds.isEmpty()) emptySet()
        else h.createQuery(
            "SELECT DISTINCT co.offer_id FROM app.campaign_offer co JOIN app.campaign_pause p ON p.campaign_id = co.campaign_id " +
                "WHERE co.offer_id = ANY(:o) AND co.released_at IS NULL AND p.paused_on <= :d AND (p.resumed_on IS NULL OR p.resumed_on >= :d)",
        ).bindArray("o", Long::class.javaObjectType, offerIds.toList()).bind("d", day).mapTo(Long::class.java).set()

    /** The product refs (sku, variant, brand, category) of each SKU in [skuIds], for qualifying products. */
    fun productRefs(h: Handle, skuIds: Collection<Long>): Map<Long, Set<ProductRef>> =
        if (skuIds.isEmpty()) emptyMap()
        else h.createQuery(
            "SELECT s.id, s.variant_id, b.id, c.id FROM app.sku s JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id " +
                "JOIN app.product_node sg ON sg.id = b.parent_id JOIN app.product_node c ON c.id = sg.parent_id WHERE s.id = ANY(:s)",
        ).bindArray("s", Long::class.javaObjectType, skuIds.toList()).map { rs, _ ->
            rs.getLong(1) to setOf(ProductRef("sku", rs.getLong(1)), ProductRef("variant", rs.getLong(2)), ProductRef("brand", rs.getLong(3)), ProductRef("category", rs.getLong(4)))
        }.list().toMap()
}
