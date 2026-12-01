package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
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
    )

    private const val SELECT = """
        SELECT o.id AS offer_id, o.code, o.group_code, o.status, o.version AS row_version, v.id AS vid, v.version_no, v.offer_type, v.level, v.title_en, v.title_bn,
               v.valid_from, v.valid_to, v.threshold_qty_base, v.discount_bp, v.discount_mtk_per_unit, v.reward_sku_id, v.reward_qty_base, v.stacking
          FROM app.offer_version v JOIN app.offer o ON o.id = v.offer_id """

    /** The version rows of [ids] (any status), in id order; an id with no row is simply missing from the result, and a row the shared rule refuses is returned in [Loaded.invalid]. */
    class Loaded(val rows: List<Row>, val invalid: Map<Long, String>)

    fun byVersionIds(h: Handle, ids: Collection<Long>): Loaded =
        if (ids.isEmpty()) Loaded(emptyList(), emptyMap())
        else build(h, h.createQuery("$SELECT WHERE v.id = ANY(:ids) ORDER BY v.id").bindArray("ids", Long::class.javaObjectType, ids.toList()))

    /**
     * The CURRENT version of every ACTIVE line-level offer of a v1 type that is live on some day in [date, horizon] (the same day rule the phone applies:
     * `valid_from <= day <= valid_to`), narrowed to the caller's geography: a version with no geography node, with any node in the caller's wings, divisions, territories,
     * zones or routes, or with any sub-channel node (the phone checks the outlet) is kept; the rest cannot match an outlet of this bundle.
     */
    fun activeFor(h: Handle, date: LocalDate, horizon: LocalDate, zoneIds: Collection<Long>, routeIds: Collection<Long>, chains: Collection<GeoNodes>): List<Row> {
        val loaded = build(
            h,
            h.createQuery("$SELECT WHERE o.status = 'active' AND o.current_version_id = v.id AND v.level = 'line' AND v.offer_type IN ('pct_discount','amount_per_unit','free_qty') AND v.valid_to >= :d AND v.valid_from <= :hz ORDER BY o.id")
                .bind("d", date).bind("hz", horizon),
        )
        loaded.invalid.forEach { (id, why) -> log.warn("offer version {} is not served in a bundle: {}", id, why) }
        val geo = scopesOf(h, loaded.rows.map { it.offer.offerVersionId })
        val wings = chains.map { it.wingId }.toSet(); val divisions = chains.map { it.divisionId }.toSet(); val territories = chains.map { it.territoryId }.toSet()
        val mine = mapOf("wing" to wings, "division" to divisions, "territory" to territories, "zone" to zoneIds.toSet(), "route" to routeIds.toSet())
        return loaded.rows.filter { r ->
            val nodes = geo[r.offer.offerVersionId].orEmpty()
            nodes.isEmpty() || nodes.any { (t, id) -> t == "sub_channel" || id in mine[t].orEmpty() }
        }
    }

    data class GeoNodes(val wingId: Long, val divisionId: Long, val territoryId: Long)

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
            val tEn = rs.getString("title_en"); val tBn = rs.getString("title_bn"); val stacking = rs.getString("stacking"); val rv = rs.getInt("row_version"); val vn = rs.getInt("version_no")
            fun offer(q: Set<ProductRef>, s: Set<ScopeRef>): PromoOffer? {
                val t = PromoType.entries.firstOrNull { it.wire == type } ?: return null
                return PromoOffer(offerId, vid, t, from.toKotlinLocalDate(), to.toKotlinLocalDate(), threshold, bp, mtk, rewardSku, rewardQty, q, s)
            }
            Raw(offerId, vid, type, from, to, threshold, bp, mtk, rewardSku, rewardQty,
                { q, s -> runCatching { offer(q, s) }.getOrNull()?.let { Row(it, code, group, status, level, tEn, tBn, stacking, rv, vn) } },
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
        return Loaded(rows, invalid)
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
            put("stacking", r.stacking); put("status", r.status); put("version", r.rowVersion)
            put("offer_version_id", o.offerVersionId); put("version_no", r.versionNo)
        }
    }

    /** The geography nodes an outlet sits in, as [ScopeRef]s: its wing, division, territory, zone, route and sub-channel; empty when the outlet is unknown. */
    fun outletNodes(h: Handle, outletId: Long): Set<ScopeRef> =
        h.createQuery(
            "SELECT d.wing_id, t.division_id, z.territory_id, o.zone_id, o.route_id, o.sub_channel_id FROM app.outlet o JOIN app.zone z ON z.id = o.zone_id " +
                "JOIN app.territory t ON t.id = z.territory_id JOIN app.division d ON d.id = t.division_id WHERE o.id = :o",
        ).bind("o", outletId).map { rs, _ ->
            fun l(i: Int): Long? = rs.getLong(i).takeUnless { rs.wasNull() }
            listOfNotNull(l(1)?.let { ScopeRef("wing", it) }, l(2)?.let { ScopeRef("division", it) }, l(3)?.let { ScopeRef("territory", it) },
                l(4)?.let { ScopeRef("zone", it) }, l(5)?.let { ScopeRef("route", it) }, l(6)?.let { ScopeRef("sub_channel", it) })
        }.findOne().orElse(emptyList()).toSet()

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
