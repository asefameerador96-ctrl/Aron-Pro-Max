package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.isTransientDbFailure
import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.PromoResult
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.ZoneId

/**
 * Server re-check of the promotions a memo CLAIMS (D-OWNER-PROMO-01, S-PROMO1, money T1). The phone computed the offer discount offline with the shared
 * `Promotions.apply`; here the same function runs over the memo's own lines, the offer VERSIONS the memo names, the outlet's geography nodes and the memo's own date.
 * ONE function ([check]) judges both paths: a whole family before it is stored ([mismatches]: quarantined `arithmetic_mismatch` with its children, never dropped) and a family that
 * became complete after arriving in pieces ([checkStored]: the memo is already stored and printed, so it is only flagged `arithmetic_mismatch` and `promo_mismatch` for review).
 *
 * A claimed version must be one that WENT LIVE (S-R2 B1): level `line`, the offer's CURRENT version (an active offer is final, so only that version was ever served; a superseded
 * draft version never was), activated no later than the memo's `committed_at` (+10 minutes for clock offset, as the server accepts records up to 10 minutes ahead), and, if the offer was
 * ended, ended no earlier than the start of the memo's Dhaka business day (a phone holding the morning bundle is not punished for a mid-day switch-off). The times come from the
 * append-only `app.offer_status_change` trail; versions are immutable, so no column was needed.
 * The memo's own date (S-R2 B2): `price_list_date` must be the memo's business date or the day before it (a draft opened before Dhaka midnight). What bounds the business date itself
 * is the ingest's window check (`business_date_out_of_window`: not after today, not before the backdate floor); nothing else is added here.
 *
 * What this does NOT do, on purpose: a memo that claims NO promotion (an older app) is accepted exactly as before, so a promotion the phone did not apply is not invented here (the
 * server only counts it, `flagIfUnderDiscounted`). A family still waiting for children is not checked until it is complete. The best single offer is chosen among the CLAIMED versions only.
 * The outlet's nodes are the OUTLET's own (server data, never the route the client names); there is no outlet assignment history, so an honest mid-day move is held for review (see [PromoOffers.outletNodes]).
 */
object PromoRecheck {
    private val log = org.slf4j.LoggerFactory.getLogger("aron.promo")

    /**
     * Runs a flagging step in its OWN savepoint (S-R4 L1). A SQL error inside a plain `runCatching` would leave the PostgreSQL transaction aborted (25P02) and the next statement of the
     * ingest would fail with the cause hidden; here the savepoint is rolled back, the failure is LOGGED (the step and the exception class only: no memo content) and the ingest goes on.
     * A transient failure (deadlock, serialisation) is rethrown, so the family is retried as the ingest already does. Returns null when the step failed.
     */
    fun <T> guarded(h: Handle, step: String, block: () -> T): T? {
        val sp = "promo_$step"
        val saved = runCatching { h.savepoint(sp) }.isSuccess // a handle outside a transaction has no savepoint: the step then runs plain, still logged
        return try {
            block().also { if (saved) h.release(sp) }
        } catch (e: Exception) {
            if (isTransientDbFailure(e)) throw e
            if (saved) h.rollbackToSavepoint(sp)
            log.warn("promotion step '{}' failed and was skipped, the record stays stored: {}", step, e.javaClass.simpleName)
            null
        }
    }

    private val CHILD = setOf("memo_line", "memo_discount", "qc_line")
    private val DHAKA = ZoneId.of("Asia/Dhaka")
    private const val CLOCK_SLACK_MS = 10 * 60 * 1000L

    /** The header facts the check needs, from a payload or from the stored memo row. */
    data class Header(
        val versionIds: List<Long>, val offerDiscountMtk: Long, val lineCount: Int, val discountLineCount: Int,
        val priceListDate: LocalDate, val businessDate: LocalDate?, val committedAtMs: Long, val outletId: Long,
        /** The memo's price type: the reward SKU of cross-SKU free goods is valued at ITS list price of this type on [priceListDate] (D-PROMO-MECH-01). */
        val priceType: String = "outlet",
        /** The memo's family UUID: the seed of the prize draw (lane promo-engine-2); null = no draw (a prize row can then never be recomputed). */
        val familyUuid: String? = null,
    )
    data class PLine(val sku: Long, val qty: Long, val gross: Long, val price: Long, val per: Long, val kind: String)
    data class PDisc(
        val kind: String, val sku: Long?, val qty: Long?, val value: Long, val versionId: Long?,
        /** Ladder rows (contract 1.59.0): the tier, the prize entry, the gift, and the earlier quantity and cash of the day the phone computed the row with. */
        val tierNo: Int? = null, val prizeNo: Int? = null, val giftId: Long? = null, val priorQty: Long? = null, val priorValue: Long? = null,
    )

    /** The family path: per memo of [records] (the whole segment), client uuid to detail for the memo and every child, for a family that fails. */
    fun mismatches(h: Handle, records: List<JsonObject>): Map<String, String> {
        val out = HashMap<String, String>()
        for (memoRec in records.filter { it.str("type") == "memo" }) {
            val mu = memoRec.str("client_uuid") ?: continue
            val p = memoRec["payload"] as? JsonObject ?: continue
            val children = records.filter { it.str("type") in CHILD && (it["payload"] as? JsonObject)?.str("memo_client_uuid") == mu }
            val problem = runCatching {
                val pay = children.map { it.str("type")!! to (it["payload"] as JsonObject) }
                val lines = pay.filter { it.first == "memo_line" }.map { (_, c) -> PLine(c.long("sku_id")!!, c.long("qty_base")!!, c.long("gross_mtk")!!, c.long("base_price_mtk")!!, c.long("price_per_qty")!!, c.str("line_kind")!!) }
                val discs = pay.filter { it.first == "memo_discount" }.map { (_, c) -> PDisc(c.str("kind")!!, c.long("sku_id"), c.long("qty_base"), c.long("value_mtk")!!, c.long("offer_version_id"), c.int("tier_no"), c.int("prize_no"), c.long("gift_id"), c.long("prior_qty_base"), c.long("prior_value_mtk")) }
                val header = Header(
                    (p["offer_version_ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }.orEmpty(), p.long("offer_discount_mtk") ?: 0L,
                    p.int("line_count") ?: -1, p.int("discount_line_count") ?: -1, LocalDate.parse(p.str("price_list_date")!!),
                    memoRec.str("business_date")?.let { LocalDate.parse(it) }, java.time.OffsetDateTime.parse(p.str("committed_at")!!).toInstant().toEpochMilli(), p.long("outlet_id")!!,
                    p.str("price_type") ?: "outlet", memoRec.str("family_uuid") ?: mu,
                )
                check(h, header, lines, discs)
            }.getOrElse { "promotion check unreadable: ${it.message}" } ?: continue
            val detail = "memo $mu: $problem"
            out[mu] = detail
            children.forEach { c -> c.str("client_uuid")?.let { out[it] = detail } }
        }
        return out
    }

    /** The stored path: the SAME [check] over the rows of a stored memo whose family is complete; null when the memo is unknown or not complete yet. */
    fun checkStored(h: Handle, memoUuid: String): String? {
        val hd = h.createQuery(
            "SELECT outlet_id, price_list_date, business_date, committed_at, offer_discount_mtk, offer_version_ids, line_count, discount_line_count, price_type, family_uuid::text AS family_uuid FROM app.memo WHERE client_uuid = CAST(:m AS uuid)",
        ).bind("m", memoUuid).map { rs, _ ->
            fun d(c: String) = rs.getDate(c).toLocalDate().let { LocalDate(it.year, it.monthValue, it.dayOfMonth) }
            Header(
                (rs.getArray("offer_version_ids")?.array as? Array<*>)?.mapNotNull { (it as? Number)?.toLong() }.orEmpty(), rs.getLong("offer_discount_mtk"),
                rs.getInt("line_count"), rs.getInt("discount_line_count"), d("price_list_date"), d("business_date"), rs.getTimestamp("committed_at").toInstant().toEpochMilli(), rs.getLong("outlet_id"),
                rs.getString("price_type") ?: "outlet", rs.getString("family_uuid"),
            )
        }.findOne().orElse(null) ?: return null
        val lines = h.createQuery("SELECT sku_id, qty_base, gross_mtk, base_price_mtk, price_per_qty, line_kind FROM app.memo_line WHERE memo_client_uuid = CAST(:m AS uuid) AND voided_at IS NULL ORDER BY line_no")
            .bind("m", memoUuid).map { rs, _ -> PLine(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getString(6)) }.list()
        val discs = h.createQuery("SELECT kind, sku_id, qty_base, value_mtk, offer_version_id, tier_no, prize_no, gift_id, prior_qty_base, prior_value_mtk FROM app.memo_discount WHERE memo_client_uuid = CAST(:m AS uuid) AND voided_at IS NULL ORDER BY id")
            .bind("m", memoUuid).map { rs, _ ->
                fun l(i: Int): Long? = rs.getLong(i).takeUnless { rs.wasNull() }
                PDisc(rs.getString(1), l(2), l(3), rs.getLong(4), l(5), l(6)?.toInt(), l(7)?.toInt(), l(8), l(9), l(10))
            }.list()
        return check(h, hd, lines, discs)
    }

    /**
     * The header-only judgement (S-R3 B5, B7): runs when the header is stored, before any child arrives, and again as part of [check]. The memo's own dates: `price_list_date` is the business
     * date or the day before; `committed_at` (set by the phone, tied to nothing else) has a Dhaka date of the business date or the next day; a claimed version must have WENT LIVE: level `line`,
     * the offer's current version, activated before the END of the business day (and no later than the commit, +10 minutes of clock slack), not ended before the business day began.
     * An offer discount with no version behind it is refused. Null when the header holds up.
     */
    private fun headerProblem(h: Handle, hd: Header, ids: List<Long>): String? {
        if (hd.offerDiscountMtk > 0L && ids.isEmpty()) return "promo_version_invalid: an offer discount of ${hd.offerDiscountMtk} mtk is stated with no offer version"
        if (ids.isEmpty()) return null
        val bd = hd.businessDate ?: return "promo_date_invalid: the memo has no business date"
        if (hd.priceListDate != bd && hd.priceListDate != bd.minus(1, DateTimeUnit.DAY)) return "promo_date_invalid: price_list_date ${hd.priceListDate} is not the business date $bd or the day before"
        val committed = Instant.ofEpochMilli(hd.committedAtMs).atZone(DHAKA).toLocalDate().let { LocalDate(it.year, it.monthValue, it.dayOfMonth) }
        if (committed != bd && committed != bd.plus(1, DateTimeUnit.DAY)) return "promo_date_invalid: committed_at ${Instant.ofEpochMilli(hd.committedAtMs)} (Dhaka date $committed) is not the business date $bd or the next day"
        val loaded = PromoOffers.byVersionIds(h, ids)
        loaded.invalid.entries.firstOrNull()?.let { return "promo_version_invalid: offer version ${it.key}: ${it.value}" }
        ids.firstOrNull { id -> loaded.rows.none { it.offer.offerVersionId == id } }?.let { return "promo_version_invalid: unknown offer version $it" }
        val activity = PromoOffers.activity(h, loaded.rows.map { it.offer.offerId })
        val day = java.time.LocalDate.parse(bd.toString())
        val dayStart = day.atStartOfDay(DHAKA).toInstant()
        val dayEnd = day.plusDays(1).atStartOfDay(DHAKA).toInstant()
        for (r in loaded.rows) {
            val v = r.offer.offerVersionId
            if (r.level != "line" && r.level != "memo") return "promo_version_invalid: offer version $v is not a line-level or memo-level offer"
            if (!r.current) return "promo_version_invalid: offer version $v was superseded before its offer was activated"
            val (activatedAt, endedAt) = activity[r.offer.offerId] ?: (null to null)
            if (activatedAt == null) return "promo_version_invalid: offer version $v was never activated"
            if (activatedAt.toEpochMilli() > hd.committedAtMs + CLOCK_SLACK_MS) return "promo_version_invalid: offer version $v went live at $activatedAt, after the memo was committed"
            if (activatedAt.toEpochMilli() >= dayEnd.toEpochMilli()) return "promo_version_invalid: offer version $v went live at $activatedAt, after the memo's business day $bd ended"
            if (endedAt != null && endedAt.isBefore(dayStart)) return "promo_version_invalid: offer version $v ended at $endedAt, before the memo's business day $bd"
        }
        return null
    }

    private fun check(h: Handle, hd: Header, lines: List<PLine>, allDiscs: List<PDisc>): String? {
        val discs = allDiscs.filter { it.kind != "drp" }
        val freeLine = lines.any { it.kind == "promo_free" }
        // nothing claimed: an older app or no offer applied. A free-goods line with no claim is NOT nothing: it is judged below (its row is missing).
        if (hd.versionIds.isEmpty() && discs.isEmpty() && hd.offerDiscountMtk == 0L && !freeLine) return null
        if (discs.any { it.versionId == null }) return "promotion discount row without an offer version"
        val ids = (hd.versionIds + discs.mapNotNull { it.versionId }).distinct()
        headerProblem(h, hd, ids)?.let { return it } // the header alone is enough to refuse a claim that cannot hold
        if (lines.size != hd.lineCount || allDiscs.size != hd.discountLineCount) return null // family not complete yet: judged again when it is
        val loaded = PromoOffers.byVersionIds(h, ids)
        val nodes = PromoOffers.outletNodes(h, hd.outletId)
        val refs = PromoOffers.productRefs(h, lines.filter { it.kind == "sale" }.map { it.sku })
        val offers = loaded.rows.map { it.offer }
        return problem(offers, hd.versionIds, lines, discs, hd.priceListDate, nodes, refs, rewardPrices(h, offers, hd.priceType, hd.priceListDate), dayContext(hd.familyUuid, offers, discs))
    }

    /**
     * What the ladder calculation needs beyond the memo (lane promo-engine-2, D-PROMO2-06): the seed of the prize draw is the memo's family UUID; the outlet's earlier quantity and cash of
     * the day are the numbers the phone STATED on its rows (the largest per offer version, per offer group), because only the phone knows which of its memos existed when it priced this one.
     * The arithmetic is then recomputed exactly; whether the stated priors are true is a separate, softer check ([flagIfPriorsUnderstated]).
     */
    internal fun dayContext(familyUuid: String?, offers: List<PromoOffer>, discs: List<PDisc>): PromoDayContext {
        val id = familyUuid?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
        val group = offers.associate { it.offerVersionId to it.groupCode }
        val qty = HashMap<Long, Long>(); val cash = HashMap<String, Long>()
        for (d in discs) {
            val v = d.versionId ?: continue
            d.priorQty?.let { qty[v] = maxOf(qty[v] ?: 0L, it) }
            d.priorValue?.let { p -> group[v]?.let { g -> cash[g] = maxOf(cash[g] ?: 0L, p) } }
        }
        return PromoDayContext(id?.mostSignificantBits, id?.leastSignificantBits, qty, cash)
    }

    /**
     * The list price of the REWARD SKU of every cross-SKU free-goods offer in [offers] (reward SKU not the bought line's own: the SKUs of the memo's own lines are priced by the memo): `app.sku_price`
     * of the memo's [priceType] on its `price_list_date`, the same row the phone priced the free line from. A SKU with no price row is simply absent, so the calculator gives that offer nothing.
     */
    fun rewardPrices(h: Handle, offers: List<PromoOffer>, priceType: String, on: LocalDate): Map<Long, PromoPrice> {
        val skus = (offers.filter { it.type == com.aktcl.aron.rules.PromoType.FREE_QTY }.mapNotNull { it.rewardSkuId } +
            offers.mapNotNull { it.scheme }.flatMap { com.aktcl.aron.backend.platform.PromoSchemeJson.skuIds(it) }).distinct()
        if (skus.isEmpty()) return emptyMap()
        val day = java.time.LocalDate.parse(on.toString())
        return h.createQuery(
            "SELECT sku_id, amount_mtk, per_base_qty FROM app.sku_price WHERE sku_id = ANY(:s) AND price_type = :t AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d)",
        ).bindArray("s", Long::class.javaObjectType, skus).bind("t", priceType).bind("d", day)
            .map { rs, _ -> rs.getLong(1) to PromoPrice(rs.getLong(2), rs.getLong(3)) }.list().toMap()
    }

    /** The comparison itself, free of any database read (unit-tested): null when the stated rows equal the recomputed ones. */
    internal fun problem(
        offers: List<PromoOffer>, claimed: List<Long>, lines: List<PLine>, discounts: List<PDisc>,
        businessDate: LocalDate, nodes: Set<ScopeRef>, refs: Map<Long, Set<ProductRef>>, rewardPrices: Map<Long, PromoPrice> = emptyMap(),
        ctx: PromoDayContext = PromoDayContext(),
    ): String? {
        val promoLines = lines.map { l -> PromoLine(l.sku, l.qty, l.gross, l.price, l.per, refs[l.sku] ?: setOf(ProductRef("sku", l.sku)), free = l.kind != "sale") }
        // The memo carries no app version: a claim is accepted when it holds under the current rule (free goods beside cash, 1.51.0) OR under the rule of older phones (D-MONEY-08).
        val first = judge(Promotions.apply(promoLines, offers, businessDate, nodes, rewardPrices, ctx = ctx), claimed, lines, discounts) ?: return null
        val legacy = judge(Promotions.apply(promoLines, offers, businessDate, nodes, rewardPrices, freeGoodsBesideCash = false, ctx = ctx), claimed, lines, discounts)
        return if (legacy == null) null else first
    }

    private fun judge(res: PromoResult, claimed: List<Long>, lines: List<PLine>, discounts: List<PDisc>): String? {
        // the ladder members (tier, prize, gift, the priors used) are part of the row only when one is set, so a row of an older type reads exactly as before
        fun extra(tier: Int?, prize: Int?, gift: Long?, pq: Long?, pv: Long?) =
            if (tier == null && prize == null && gift == null && pq == null && pv == null) "" else " tier=$tier prize=$prize gift=$gift prior_qty=$pq prior_value=$pv"
        fun row(v: Long?, sku: Long?, kind: String?, qty: Long?, value: Long?) = "v=$v sku=$sku kind=$kind qty=$qty value=$value"
        // a memo-level row (Entire Memo) has no SKU: its stored `sku_id` is null
        val computed = res.applied.map { row(it.offerVersionId, it.skuId.takeIf { s -> s > 0L }, it.kind.wire, it.qtyBase, it.valueMtk) + extra(it.tierNo, it.prizeNo, it.giftId, it.priorQtyBase, it.priorValueMtk) }.sorted()
        val stated = discounts.map { row(it.versionId, it.sku, it.kind, it.qty, it.value) + extra(it.tierNo, it.prizeNo, it.giftId, it.priorQty, it.priorValue) }.sorted()
        if (computed != stated) return "promotion rows stated $stated, recomputed $computed"
        if (claimed.toSortedSet() != res.offerVersionIds.toSortedSet()) return "offer_version_ids stated ${claimed.sorted()}, recomputed ${res.offerVersionIds}"
        // B4: each free-goods row has its free line: the SKU of the row (the bought line's own, or the REWARD SKU of cross-SKU free goods), the unit price the row was valued at (the bought line's
        // price, or the reward SKU's list price), and a gross equal to the row's value (so the net does not move)
        fun freeRow(sku: Long, qty: Long, price: Long, per: Long, gross: Long) = "sku=$sku qty=$qty price=$price per=$per gross=$gross"
        val wantFree = res.applied.filter { it.kind == DiscountKind.FREE_GOODS && it.giftId == null }.map { p -> freeRow(p.skuId, p.qtyBase, p.unitPriceMtk, p.pricePerQty, p.valueMtk) }.sorted()
        val haveFree = lines.filter { it.kind == "promo_free" }.map { freeRow(it.sku, it.qty, it.price, it.per, it.gross) }.sorted()
        if (wantFree != haveFree) return "free goods lines $haveFree, recomputed $wantFree"
        return null
    }

    /**
     * The counter for the other direction (lead ruling, S-PROMO1): a stored, complete memo that states NO offer discount although a live offer WOULD have applied to its sale lines is
     * ACCEPTED untouched (under-discounting is the old behaviour, an older app never applies offers) and only flagged `promo_not_applied`, so the count is one query on `app.memo.server_flags`.
     * Idempotent. Called through [guarded]: a failure here is logged, rolled back to its own savepoint, and changes nothing else of the ingest.
     */
    fun flagIfUnderDiscounted(h: Handle, memoUuid: String) {
        val m = h.createQuery("SELECT outlet_id, price_list_date, offer_discount_mtk FROM app.memo WHERE client_uuid = CAST(:m AS uuid)").bind("m", memoUuid)
            .map { rs, _ -> Triple(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getLong(3)) }.findOne().orElse(null) ?: return
        // A memo that states a discount is judged only for the one gap of the rule of 1.51.0 (D-MONEY-01): free goods BESIDE cash. An app older than that claims the single best offer; the claim is accepted
        // (the check judges the claimed versions only, so it is never a mismatch and never an over-discount) and counted below when a live free-goods offer would have been given in addition.
        val stated = m.third != 0L
        // only offers that were live on the memo's business day: activated before the day ended, not ended before it began (the same went-live rule as the claim)
        val day = m.second
        val dayStart = day.atStartOfDay(DHAKA).toInstant(); val dayEnd = day.plusDays(1).atStartOfDay(DHAKA).toInstant()
        // a campaign paused on that business day: the phone may or may not have had its offers, so "should have applied" is not judged for them (never a flag, never a hold; D-PROMO-PORTAL-04)
        val allActives = PromoOffers.currentActive(h, day, day)
        val pausedOffers = PromoOffers.pausedOn(h, allActives.map { it.offer.offerId }, day)
        val actives = allActives.filter { it.offer.offerId !in pausedOffers }
        val activity = PromoOffers.activity(h, actives.map { it.offer.offerId })
        val offers = actives.filter { r -> activity[r.offer.offerId]?.let { (a, e) -> a != null && a.isBefore(dayEnd) && (e == null || !e.isBefore(dayStart)) } == true }.map { it.offer }
        if (offers.isEmpty()) return
        val lines = h.createQuery("SELECT sku_id, qty_base, gross_mtk, base_price_mtk, price_per_qty, line_kind FROM app.memo_line WHERE memo_client_uuid = CAST(:m AS uuid) AND voided_at IS NULL ORDER BY line_no")
            .bind("m", memoUuid).map { rs, _ -> Triple(rs.getLong(1), listOf(rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)), rs.getString(6)) }.list()
        if (lines.isEmpty()) return
        val refs = PromoOffers.productRefs(h, lines.map { it.first })
        val promoLines = lines.map { (sku, n, kind) -> PromoLine(sku, n[0], n[1], n[2], n[3], refs[sku] ?: setOf(ProductRef("sku", sku)), free = kind != "sale") }
        val priceType = h.createQuery("SELECT price_type FROM app.memo WHERE client_uuid = CAST(:m AS uuid)").bind("m", memoUuid).mapTo(String::class.java).findOne().orElse("outlet")
        val would = Promotions.apply(promoLines, offers, kotlinx.datetime.LocalDate(m.second.year, m.second.monthValue, m.second.dayOfMonth), PromoOffers.outletNodes(h, m.first), rewardPrices(h, offers, priceType, kotlinx.datetime.LocalDate(m.second.year, m.second.monthValue, m.second.dayOfMonth)))
        if (!stated) { if (would.applied.isNotEmpty()) MemoChecks.flagStored(h, memoUuid, "promo_not_applied"); return }
        val claimedVersions = h.createQuery("SELECT DISTINCT offer_version_id FROM app.memo_discount WHERE memo_client_uuid = CAST(:m AS uuid) AND voided_at IS NULL AND offer_version_id IS NOT NULL")
            .bind("m", memoUuid).mapTo(Long::class.java).list().toSet()
        if (would.applied.any { it.kind == DiscountKind.FREE_GOODS && it.offerVersionId !in claimedVersions }) MemoChecks.flagStored(h, memoUuid, "promo_not_applied")
    }

    /**
     * S-R3 B7 and S-R4 L2: a family that never completes. When a `day_submit` of [userId] for [date] is stored, every memo of that user and day that states an offer discount but is still
     * short of its stated rows or lines is looked at:
     *  - the promotion rows the header states are missing (the stored offer and free-goods rows add up to less than `offer_discount_mtk`) and NO child of the memo was refused or held for
     *    another reason: flagged `promo_mismatch` and `arithmetic_mismatch` (the portal's flagged-memos list labels the second);
     *  - otherwise (the missing rows are other rows, or a child of the memo is refused or quarantined, which explains the gap): only the distinct flag `promo_incomplete`, so a memo held for
     *    another reason never carries a lasting `promo_mismatch`.
     * The header alone was judged when it was stored ([headerProblem]). Idempotent. Called through [guarded].
     */
    /**
     * The soft check of the stated priors (lane promo-engine-2, D-PROMO2-06): a ladder row states the outlet's earlier quantity (day total) and earlier cash of the group (daily cap) the phone
     * computed it with. When the SERVER already holds earlier memos of the same user, outlet and business day that show MORE than the row states, the memo is flagged `promo_mismatch`: accepted
     * and counted, never held, because a second phone of the same user, or a memo still waiting on another phone, makes an honest row state less than the server later knows.
     */
    fun flagIfPriorsUnderstated(h: Handle, memoUuid: String) {
        val under = h.createQuery(
            """
            SELECT EXISTS (
              SELECT 1 FROM app.memo m JOIN app.memo_discount d ON d.memo_client_uuid = m.client_uuid AND d.voided_at IS NULL AND d.offer_version_id IS NOT NULL
                JOIN app.offer o ON o.id = d.offer_id
               WHERE m.client_uuid = CAST(:m AS uuid)
                 AND ((d.prior_value_mtk IS NOT NULL AND d.prior_value_mtk < COALESCE((
                         SELECT sum(x.value_mtk) FROM app.memo pm JOIN app.memo_discount x ON x.memo_client_uuid = pm.client_uuid AND x.voided_at IS NULL AND x.kind = 'offer'
                           JOIN app.offer xo ON xo.id = x.offer_id
                          WHERE pm.user_id = m.user_id AND pm.outlet_id = m.outlet_id AND pm.business_date = m.business_date AND pm.voided_at IS NULL
                            AND pm.family_uuid <> m.family_uuid AND pm.committed_at < m.committed_at AND xo.group_code = o.group_code), 0))
                   OR (d.prior_qty_base IS NOT NULL AND d.prior_qty_base < COALESCE((
                         SELECT max(x.prior_qty_base + x.basis_qty_base) FROM app.memo pm JOIN app.memo_discount x ON x.memo_client_uuid = pm.client_uuid AND x.voided_at IS NULL
                          WHERE pm.user_id = m.user_id AND pm.outlet_id = m.outlet_id AND pm.business_date = m.business_date AND pm.voided_at IS NULL
                            AND pm.family_uuid <> m.family_uuid AND pm.committed_at < m.committed_at AND x.offer_version_id = d.offer_version_id AND x.prior_qty_base IS NOT NULL), 0))))
            """.trimIndent(),
        ).bind("m", memoUuid).mapTo(Boolean::class.java).one()
        if (under) MemoChecks.flagStored(h, memoUuid, "promo_mismatch")
    }

    fun flagIncompleteAtDayClose(h: Handle, userId: Long, date: java.time.LocalDate) {
        data class Row(val uuid: String, val promoRowsMissing: Boolean, val refused: Boolean)
        val rows = h.createQuery(
            """
            SELECT m.client_uuid::text,
                   m.offer_discount_mtk > COALESCE((SELECT sum(x.value_mtk) FROM app.memo_discount x WHERE x.memo_client_uuid = m.client_uuid AND x.voided_at IS NULL AND x.kind <> 'drp'), 0),
                   (EXISTS (SELECT 1 FROM app.sync_rejected r WHERE r.user_id = m.user_id AND r.payload -> 'payload' ->> 'memo_client_uuid' = m.client_uuid::text)
                 OR EXISTS (SELECT 1 FROM app.sync_quarantine q WHERE q.user_id = m.user_id AND q.status = 'open' AND q.record_type IN ('memo_line', 'memo_discount', 'qc_line')
                                AND q.payload -> 'payload' ->> 'memo_client_uuid' = m.client_uuid::text))
              FROM app.memo m
             WHERE m.user_id = :u AND m.business_date = :d AND m.voided_at IS NULL AND m.offer_discount_mtk > 0
               AND (m.discount_line_count > (SELECT count(*) FROM app.memo_discount x WHERE x.memo_client_uuid = m.client_uuid AND x.voided_at IS NULL)
                 OR m.line_count > (SELECT count(*) FROM app.memo_line l WHERE l.memo_client_uuid = m.client_uuid AND l.voided_at IS NULL))
            """.trimIndent(),
        ).bind("u", userId).bind("d", date).map { rs, _ -> Row(rs.getString(1), rs.getBoolean(2), rs.getBoolean(3)) }.list()
        for (r in rows) {
            if (r.promoRowsMissing && !r.refused) { MemoChecks.flagStored(h, r.uuid, "promo_mismatch"); MemoChecks.flagStored(h, r.uuid, "arithmetic_mismatch") }
            else MemoChecks.flagStored(h, r.uuid, "promo_incomplete")
        }
    }
}
