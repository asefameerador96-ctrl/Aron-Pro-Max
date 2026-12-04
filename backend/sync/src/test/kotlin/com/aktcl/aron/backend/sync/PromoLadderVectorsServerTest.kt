package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.PromoSchemeJson
import com.aktcl.aron.backend.sync.PromoRecheck.PDisc
import com.aktcl.aron.backend.sync.PromoRecheck.PLine
import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.PrizeDraw
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoApplied
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.PromoSchemes
import com.aktcl.aron.rules.Promotions
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lane promo-engine-2 (D-PROMO2-01..06): the SERVER side of the shared ladder vectors (contract/fixtures/promo-ladder-vectors.json, an integer-only Python oracle,
 * tools/ci/promo-ladder-vectors.py, whose cases carry the numeric examples of the lane spec as hand-written proof cells). Each vector offer is built the way the server builds one from
 * its tables (`PromoOffers.promoOffer` over the version's `rule` jsonb, the function the bundle and the sync re-check use) and priced by the ONE shared calculation; then the same rows are
 * given to the sync re-check as a phone would state them, and must be accepted, and refused once a number is changed. No database: the row is the arguments.
 */
class PromoLadderVectorsServerTest {
    private val root = Json.parseToJsonElement(File(System.getProperty("aron.repoRoot"), "contract/fixtures/promo-ladder-vectors.json").readText(Charsets.UTF_8)).jsonObject
    private val day = LocalDate.parse(root.getValue("business_date").jsonPrimitive.content)
    private val offers = root.getValue("offers").jsonObject
    private val skus = root.getValue("skus").jsonObject

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()
    private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    private fun refsOf(e: JsonElement?): Set<ProductRef> = e?.jsonArray.orEmpty().map { ProductRef(it.jsonObject.getValue("product_level").jsonPrimitive.content, long(it.jsonObject["product_id"])!!) }.toSet()

    private val refs: Map<Long, Set<ProductRef>> = skus.entries.associate { (id, s) -> id.toLong() to refsOf(s.jsonObject["refs"]) }
    private val prices: Map<Long, PromoPrice> = skus.entries.associate { (id, s) -> id.toLong() to PromoPrice(long(s.jsonObject["unit_price_mtk"])!!, long(s.jsonObject["price_per_qty"])!!) }

    /** The offer as the server reads it from its tables: the served `rule` is what `offer_version.rule -> 'scheme'` stores. */
    private fun offerOf(key: String): PromoOffer {
        val o = offers.getValue(key).jsonObject
        val rule = (o["rule"] as? JsonObject)?.let { buildJsonObject { put("scheme", it) }.toString() }
        return PromoOffers.promoOffer(
            long(o["id"])!!, long(o["offer_version_id"])!!, text(o["offer_type"])!!, java.time.LocalDate.parse(text(o["valid_from"])!!), java.time.LocalDate.parse(text(o["valid_to"])!!),
            null, null, long(o["discount_mtk_per_unit"]), null, null, refsOf(o["qualifying"]), emptySet(), rule, text(o["level"])!!, text(o["stacking"])!!, text(o["group_code"])!!,
        )!!
    }

    private class Case(val name: String, val offers: List<PromoOffer>, val lines: List<PromoLine>, val ctx: PromoDayContext, val seed: String?, val expect: List<JsonObject>)

    private fun cases(): List<Case> = root.getValue("cases").jsonArray.map { e ->
        val c = e.jsonObject
        val seed = text(c["seed"])
        val id = seed?.let { UUID.fromString(it) }
        Case(
            text(c["name"])!!, c.getValue("offers").jsonArray.map { offerOf(it.jsonPrimitive.content) },
            c.getValue("lines").jsonArray.map { l ->
                val sku = long(l.jsonObject["sku_id"])!!; val p = prices.getValue(sku)
                PromoLine(sku, long(l.jsonObject["qty_base"])!!, long(l.jsonObject["gross_mtk"])!!, p.unitPriceMtk, p.pricePerQty, refs.getValue(sku))
            },
            PromoDayContext(
                id?.mostSignificantBits, id?.leastSignificantBits, c.getValue("day_prior_qty").jsonObject.entries.associate { it.key.toLong() to long(it.value)!! },
                c.getValue("cap_prior_mtk").jsonObject.entries.associate { it.key to long(it.value)!! },
            ),
            seed, c.getValue("expect").jsonArray.map { it.jsonObject },
        )
    }

    private fun shown(p: PromoApplied): String {
        val freeSku = p.kind == DiscountKind.FREE_GOODS && p.giftId == null
        return "line=${p.lineIndex} offer=${p.offerId} v=${p.offerVersionId} kind=${p.kind.wire} sku=${p.skuId.takeIf { it > 0L }} gift=${p.giftId} qty=${p.qtyBase} value=${p.valueMtk} basis=${p.basisQtyBase} " +
            "tier=${p.tierNo} prize=${p.prizeNo} prior_qty=${p.priorQtyBase} prior_value=${p.priorValueMtk} price=${if (freeSku) p.unitPriceMtk else null} per=${if (freeSku) p.pricePerQty else null}"
    }

    private fun shown(o: JsonObject): String =
        "line=${long(o["line_index"])} offer=${long(o["offer_id"])} v=${long(o["offer_version_id"])} kind=${text(o["kind"])} sku=${long(o["sku_id"])} gift=${long(o["gift_id"])} qty=${long(o["qty_base"])} " +
            "value=${long(o["value_mtk"])} basis=${long(o["basis_qty_base"])} tier=${long(o["tier_no"])} prize=${long(o["prize_no"])} prior_qty=${long(o["prior_qty_base"])} prior_value=${long(o["prior_value_mtk"])} " +
            "price=${long(o["unit_price_mtk"])} per=${long(o["price_per_qty"])}"

    @Test
    fun everyCaseGivesTheOraclesRows() {
        val all = cases()
        assertTrue(all.size >= 100, "the vector file holds ${all.size} cases")
        for (c in all) {
            val got = Promotions.apply(c.lines, c.offers, day, emptySet(), prices, ctx = c.ctx).applied
            assertEquals(c.expect.map { shown(it) }.sorted(), got.map { shown(it) }.sorted(), c.name)
            // never below zero: the cash of a memo is at most what its sale lines cost
            assertTrue(got.filter { it.kind == DiscountKind.OFFER }.sumOf { it.valueMtk } <= c.lines.sumOf { it.grossMtk }, c.name)
        }
    }

    /** The memo family a phone would upload for the case: the sale lines, a free line per free-SKU row, and the promotion rows with the ladder members stated. */
    private fun stated(c: Case): Pair<List<PLine>, List<PDisc>> {
        val lines = c.lines.map { PLine(it.skuId, it.qtyBase, it.grossMtk, it.unitPriceMtk, it.pricePerQty, "sale") } +
            c.expect.filter { text(it["kind"]) == "free_goods" && long(it["gift_id"]) == null }.map { PLine(long(it["sku_id"])!!, long(it["qty_base"])!!, long(it["value_mtk"])!!, long(it["unit_price_mtk"])!!, long(it["price_per_qty"])!!, "promo_free") }
        val discs = c.expect.map { PDisc(text(it["kind"])!!, long(it["sku_id"]), long(it["qty_base"]), long(it["value_mtk"])!!, long(it["offer_version_id"]), long(it["tier_no"])?.toInt(), long(it["prize_no"])?.toInt(), long(it["gift_id"]), long(it["prior_qty_base"]), long(it["prior_value_mtk"])) }
        return lines to discs
    }

    private fun recheck(c: Case, lines: List<PLine>, discs: List<PDisc>): String? =
        PromoRecheck.problem(c.offers, discs.mapNotNull { it.versionId }.distinct().sorted(), lines, discs, day, emptySet(), refs, prices, PromoRecheck.dayContext(c.seed, c.offers, discs))

    @Test
    fun theSyncRecheckAcceptsTheOraclesRowsAndRefusesAChangedOne() {
        var tampered = 0
        for (c in cases()) {
            val (lines, discs) = stated(c)
            if (c.name == "cap_used_up") {
                // Known limit (D-PROMO2-06): the priors travel on the promotion rows. A memo that gets nothing because the day's cap is already used up has no row, so no
                // stated prior reaches the server: the re-check computes the uncapped amount and the memo is counted as one that did not carry its promotion.
                assertTrue(discs.isEmpty()); assertNotNull(recheck(c, lines, discs), c.name)
                continue
            }
            assertNull(recheck(c, lines, discs), c.name)
            if (discs.isEmpty()) continue
            // one milli-taka more cash, one piece more of a gift or of free goods, another tier, another prize: each is refused
            val d = discs.first()
            assertNotNull(recheck(c, lines, listOf(if (d.kind == "offer") d.copy(value = d.value + 1) else d.copy(qty = d.qty!! + 1)) + discs.drop(1)), "${c.name}: a changed amount")
            assertNotNull(recheck(c, lines, listOf(d.copy(tierNo = (d.tierNo ?: 0) + 1)) + discs.drop(1)), "${c.name}: a changed tier")
            if (d.prizeNo != null) assertNotNull(recheck(c, lines, listOf(d.copy(prizeNo = d.prizeNo % 3 + 1)) + discs.drop(1)), "${c.name}: a changed prize")
            tampered++
        }
        assertTrue(tampered >= 60, "$tampered cases with rows were tampered with")
    }

    @Test
    fun aPrizeRowWithoutTheMemoSeedIsRefusedAndAnotherMemoDrawsItsOwnPrize() {
        val c = cases().first { it.name == "magic_box_250_prize_3" }
        val (lines, discs) = stated(c)
        // no family UUID: the draw cannot be recomputed, so the claimed prize does not hold
        assertNotNull(PromoRecheck.problem(c.offers, discs.mapNotNull { it.versionId }.distinct(), lines, discs, day, emptySet(), refs, prices, PromoRecheck.dayContext(null, c.offers, discs)))
        // the top prize claimed on a memo whose own draw gives the first prize is refused
        val other = cases().first { it.name == "magic_box_250_prize_1" }
        assertNotNull(PromoRecheck.problem(c.offers, discs.mapNotNull { it.versionId }.distinct(), lines, discs, day, emptySet(), refs, prices, PromoRecheck.dayContext(other.seed, c.offers, discs)))
    }

    @Test
    fun aRowThatStatesLessEarlierCashThanItUsedIsRecomputedFromWhatItStates() {
        // the daily cap: 365 Tk less the 40 Tk the row states leaves 325 Tk; stating 0 Tk earlier would give 365 Tk, so the 325 Tk rows no longer match their own statement
        val c = cases().first { it.name == "cap_then_2000" }
        val (lines, discs) = stated(c)
        assertEquals(325_000L, discs.sumOf { it.value })
        assertNotNull(recheck(c, lines, discs.map { it.copy(priorValue = 0L) }))
        // two phones of ONE user offline (cross-check D3): each states the earlier cash it knows. A second phone that knows nothing of the first memo states 0 and takes the full 365 Tk;
        // its rows are arithmetically right for what it states and are ACCEPTED here. The over-payment is caught by the soft check on the stored rows (PromoRecheck.flagIfPriorsUnderstated).
        val second = Promotions.apply(c.lines, c.offers, day, emptySet(), prices, ctx = PromoDayContext()).applied
        assertEquals(365_000L, second.sumOf { it.valueMtk })
        val d2 = second.map { PDisc(it.kind.wire, it.skuId.takeIf { s -> s > 0L }, it.qtyBase, it.valueMtk, it.offerVersionId, it.tierNo, it.prizeNo, it.giftId, it.priorQtyBase, it.priorValueMtk) }
        assertEquals(listOf<Long?>(0L), d2.map { it.priorValue }.distinct())
        assertNull(recheck(c, lines, d2))
    }

    @Test
    fun theDrawIsTheOraclesDrawAndItsDistributionFollowsTheWeights() {
        val draws = root.getValue("draws").jsonArray
        assertTrue(draws.size >= 40)
        for (e in draws) {
            val d = e.jsonObject; val id = UUID.fromString(text(d["seed"])!!)
            assertEquals(long(d["pick"])!!.toInt(), PrizeDraw.pick(id.mostSignificantBits, id.leastSignificantBits, long(d["offer_version_id"])!!, long(d["tier_no"])!!.toInt(), d.getValue("weights").jsonArray.map { long(it)!!.toInt() }), text(d["seed"]))
        }
        // 10,000 seeds made by the rule the file states: the same counts as the oracle, within 1.5 points of 75 / 21 / 4
        val dist = root.getValue("draw_distribution").jsonObject
        val weights = dist.getValue("weights").jsonArray.map { long(it)!!.toInt() }
        val counts = IntArray(weights.size)
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        repeat(long(dist["count"])!!.toInt()) { n ->
            val h = sha.digest("promo-ladder-draw-$n".toByteArray()).take(16).joinToString("") { "%02x".format(it) }
            val v4 = h.substring(0, 12) + "4" + h.substring(13, 16) + "8" + h.substring(17)
            val id = UUID.fromString("${v4.substring(0, 8)}-${v4.substring(8, 12)}-${v4.substring(12, 16)}-${v4.substring(16, 20)}-${v4.substring(20)}")
            counts[PrizeDraw.pick(id.mostSignificantBits, id.leastSignificantBits, long(dist["offer_version_id"])!!, long(dist["tier_no"])!!.toInt(), weights)]++
        }
        assertEquals(dist.getValue("picks").jsonArray.map { long(it)!!.toInt() }, counts.toList())
        listOf(7500, 2100, 400).forEachIndexed { i, want -> assertTrue(kotlin.math.abs(counts[i] - want) <= 150, "prize ${i + 1}: ${counts[i]} of 10000") }
    }

    @Test
    fun everyInvalidSchemeIsRefusedWithTheOraclesCode() {
        val invalid = root.getValue("invalid").jsonArray
        assertTrue(invalid.size >= 20)
        for (e in invalid) {
            val v = e.jsonObject; val name = text(v["name"])!!
            val issue = PromoSchemes.validate(PromoSchemeJson.parse(v.getValue("rule").jsonObject), refsOf(v["qualifying"]))
            assertNotNull(issue, name)
            assertEquals(Triple(long(v["index"])!!.toInt(), text(v["field"]), text(v["code"])), Triple(issue.index, issue.field, issue.code), name)
        }
        // and every valid vector offer is one the bundle would serve: the served `rule` is the stored scheme
        offers.entries.filter { text(it.value.jsonObject["offer_type"]) == "ladder" }.forEach { (key, o) ->
            val offer = offerOf(key)
            val row = PromoOffers.Row(offer, text(o.jsonObject["code"])!!, offer.groupCode, "active", "memo", key, null, text(o.jsonObject["stacking"])!!, 1, 1, rule = o.jsonObject.getValue("rule").jsonObject)
            assertEquals(o.jsonObject.getValue("rule"), PromoOffers.json(row).getValue("rule"), key)
            assertEquals("ladder", PromoOffers.json(row).getValue("offer_type").jsonPrimitive.content, key)
        }
    }

    @Test
    fun aReaderRefusalNamesTheMember() {
        val bad = Json.parseToJsonElement("""{"basis":"group","tiers":[{"from_qty_base":10,"kind":"flat","benefits":[{"kind":"cash","amount_mtk":"5"}]}]}""").jsonObject
        val e = runCatching { PromoSchemeJson.parse(bad) }.exceptionOrNull() as PromoSchemeJson.Bad
        assertEquals("/tiers/0/benefits/0/amount_mtk" to "integer_required", e.pointer to e.code)
        val unknown = Json.parseToJsonElement("""{"basis":"group","tiers":[],"surprise":1}""").jsonObject
        assertEquals("/surprise", (runCatching { PromoSchemeJson.parse(unknown) }.exceptionOrNull() as PromoSchemeJson.Bad).pointer)
    }
}
