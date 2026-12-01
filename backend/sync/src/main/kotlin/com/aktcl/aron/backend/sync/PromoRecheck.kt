package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jdbi.v3.core.Handle

/**
 * Server re-check of the promotions a memo CLAIMS (D-OWNER-PROMO-01, S-PROMO1, money T1). The phone computed the offer discount offline with the shared
 * `Promotions.apply`; here the same function runs over the memo's own sale lines, the offer VERSIONS the memo names (immutable rows, so a later edit or end of the
 * offer cannot flip an old memo), the outlet's geography nodes and the memo's own business date (`price_list_date`). A memo whose claimed promotion rows differ from the recomputed
 * ones is quarantined `arithmetic_mismatch` with the whole family, like any other money mismatch: never dropped.
 *
 * What this does NOT do, on purpose: a memo that claims NO promotion (an older app: `offer_discount_mtk` 0, no `offer_version_ids`, no offer or free-goods discount
 * rows) is accepted exactly as before, so a phone on an older version keeps working and a promotion the phone did not apply is not invented here. A family still waiting for
 * children (counts below the stated ones) is not checked here. The best single offer is chosen among the CLAIMED versions only.
 */
object PromoRecheck {
    private val CHILD = setOf("memo_line", "memo_discount", "qc_line")

    fun mismatches(h: Handle, records: List<JsonObject>): Map<String, String> {
        val out = HashMap<String, String>()
        for (memo in records.filter { it.str("type") == "memo" }) {
            val mu = memo.str("client_uuid") ?: continue
            val p = memo["payload"] as? JsonObject ?: continue
            val children = records.filter { it.str("type") in CHILD && (it["payload"] as? JsonObject)?.str("memo_client_uuid") == mu }
            val problem = runCatching { check(h, p, children) }.getOrElse { "promotion check unreadable: ${it.message}" } ?: continue
            val detail = "memo $mu: $problem"
            out[mu] = detail
            children.forEach { c -> c.str("client_uuid")?.let { out[it] = detail } }
        }
        return out
    }

    private fun check(h: Handle, memo: JsonObject, children: List<JsonObject>): String? {
        val pay = children.map { it.str("type")!! to (it["payload"] as JsonObject) }
        val lines = pay.filter { it.first == "memo_line" }.map { it.second }
        val discounts = pay.filter { it.first == "memo_discount" && it.second.str("kind") != "drp" }.map { it.second }
        val claimedIds = (memo["offer_version_ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }.orEmpty()
        val stated = memo.long("offer_discount_mtk") ?: 0L
        if (claimedIds.isEmpty() && discounts.isEmpty() && stated == 0L) return null // no promotion claimed: old app, or none applied
        if (lines.size != (memo.int("line_count") ?: -1) || pay.count { it.first == "memo_discount" } != (memo.int("discount_line_count") ?: -1)) return null // family not complete yet
        val ids = (claimedIds + discounts.mapNotNull { it.long("offer_version_id") }).distinct()
        if (discounts.any { it.long("offer_version_id") == null }) return "promotion discount row without an offer version"
        val loaded = PromoOffers.byVersionIds(h, ids)
        loaded.invalid.entries.firstOrNull()?.let { return "promo_version_invalid: offer version ${it.key}: ${it.value}" }
        ids.firstOrNull { id -> loaded.rows.none { it.offer.offerVersionId == id } }?.let { return "promo_version_invalid: unknown offer version $it" }
        loaded.rows.firstOrNull { it.status == "draft" }?.let { return "promo_version_invalid: offer version ${it.offer.offerVersionId} was never activated" }
        val outletId = memo.long("outlet_id")!!
        val nodes = PromoOffers.outletNodes(h, outletId)
        val sales = lines.filter { it.str("line_kind") == "sale" }
        val refs = PromoOffers.productRefs(h, sales.mapNotNull { it.long("sku_id") })
        // the memo's own date (price_list_date = the draft's business date): the phone and the server price the same day even across midnight
        return problem(loaded.rows.map { it.offer }, memo, lines, discounts, kotlinx.datetime.LocalDate.parse(memo.str("price_list_date")!!), nodes, refs)
    }

    /** The comparison itself, free of any database read (unit-tested): null when the stated rows equal the recomputed ones. */
    internal fun problem(
        offers: List<PromoOffer>, memo: JsonObject, lines: List<JsonObject>, discounts: List<JsonObject>,
        businessDate: kotlinx.datetime.LocalDate, nodes: Set<ScopeRef>, refs: Map<Long, Set<ProductRef>>,
    ): String? {
        val promoLines = lines.map { l ->
            val sku = l.long("sku_id")!!
            PromoLine(sku, l.long("qty_base")!!, l.long("gross_mtk")!!, l.long("base_price_mtk")!!, l.long("price_per_qty")!!, refs[sku] ?: setOf(ProductRef("sku", sku)), free = l.str("line_kind") != "sale")
        }
        val res = Promotions.apply(promoLines, offers, businessDate, nodes)
        fun row(v: Long?, sku: Long?, kind: String?, qty: Long?, value: Long?) = "v=$v sku=$sku kind=$kind qty=$qty value=$value"
        val computed = res.applied.map { row(it.offerVersionId, it.skuId, it.kind.wire, it.qtyBase, it.valueMtk) }.sorted()
        val stated = discounts.map { row(it.long("offer_version_id"), it.long("sku_id"), it.str("kind"), it.long("qty_base"), it.long("value_mtk")) }.sorted()
        if (computed != stated) return "promotion rows stated $stated, recomputed $computed"
        val claimed = ((memo["offer_version_ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }.orEmpty()).toSortedSet()
        if (claimed != res.offerVersionIds.toSortedSet()) return "offer_version_ids stated ${claimed.toList()}, recomputed ${res.offerVersionIds}"
        val freeSold = res.applied.filter { it.kind == DiscountKind.FREE_GOODS }.groupBy({ it.skuId }, { it.qtyBase }).mapValues { it.value.sum() }
        val freeLines = lines.filter { it.str("line_kind") == "promo_free" }.groupBy({ it.long("sku_id")!! }, { it.long("qty_base")!! }).mapValues { it.value.sum() }
        if (freeSold != freeLines) return "free goods lines $freeLines, recomputed $freeSold"
        return null
    }

    /**
     * The counter for the other direction (lead ruling, S-PROMO1): a stored, complete memo that states NO offer discount although a live offer WOULD have applied to its sale lines is
     * ACCEPTED untouched (under-discounting is the old behaviour, an older app never applies offers) and only flagged `promo_not_applied`, so the count is one query on `app.memo.server_flags`.
     * Idempotent; never throws into the ingest (a failure here is logged by the caller's runCatching and changes nothing).
     */
    fun flagIfUnderDiscounted(h: Handle, memoUuid: String) {
        val m = h.createQuery("SELECT outlet_id, price_list_date, offer_discount_mtk FROM app.memo WHERE client_uuid = CAST(:m AS uuid)").bind("m", memoUuid)
            .map { rs, _ -> Triple(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getLong(3)) }.findOne().orElse(null) ?: return
        if (m.third != 0L) return
        val offers = PromoOffers.currentActive(h, m.second, m.second).map { it.offer }
        if (offers.isEmpty()) return
        val lines = h.createQuery("SELECT sku_id, qty_base, gross_mtk, base_price_mtk, price_per_qty, line_kind FROM app.memo_line WHERE memo_client_uuid = CAST(:m AS uuid) AND voided_at IS NULL ORDER BY line_no")
            .bind("m", memoUuid).map { rs, _ -> Triple(rs.getLong(1), listOf(rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)), rs.getString(6)) }.list()
        if (lines.isEmpty()) return
        val refs = PromoOffers.productRefs(h, lines.map { it.first })
        val promoLines = lines.map { (sku, n, kind) -> PromoLine(sku, n[0], n[1], n[2], n[3], refs[sku] ?: setOf(ProductRef("sku", sku)), free = kind != "sale") }
        val would = Promotions.apply(promoLines, offers, kotlinx.datetime.LocalDate(m.second.year, m.second.monthValue, m.second.dayOfMonth), PromoOffers.outletNodes(h, m.first))
        if (would.applied.isNotEmpty()) MemoChecks.flagStored(h, memoUuid, "promo_not_applied")
    }
}
