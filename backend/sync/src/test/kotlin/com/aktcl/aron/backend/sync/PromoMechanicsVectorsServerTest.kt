package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoApplied
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.Promotions
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * D-PROMO-MECH-01: the SERVER side of the shared mechanics vectors (contract/fixtures/promo-mechanics-vectors.json, an integer-only Python oracle, tools/ci/promo-mechanics-vectors.py).
 * Each vector offer is built the way the server builds one from its tables (`PromoOffers.promoOffer` over the version's flat members and its `rule` jsonb, the function the sync
 * re-check and the bundle use) and priced by the one shared calculation with the reward SKUs' list prices (what `PromoRecheck.rewardPrices` reads from `app.sku_price`); the phone side
 * (android feature-sale PromoMechanicsVectorsTest) reads the same file through the served JSON. No database: the row is the arguments.
 */
class PromoMechanicsVectorsServerTest {
    private val root = Json.parseToJsonElement(File(System.getProperty("aron.repoRoot"), "contract/fixtures/promo-mechanics-vectors.json").readText(Charsets.UTF_8)).jsonObject
    private val day = LocalDate.parse(root.getValue("business_date").jsonPrimitive.content)
    private val offers = root.getValue("offers").jsonObject
    private val prices: Map<Long, PromoPrice> = root.getValue("prices").jsonObject.entries.associate { (k, v) ->
        k.toLong() to PromoPrice(long(v.jsonObject["unit_price_mtk"])!!, long(v.jsonObject["price_per_qty"])!!)
    }

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

    /** The version's rule jsonb as the portal stores it: `tiers` and `cross_sku` members only when set. */
    private fun rule(o: JsonObject) = buildJsonObject {
        if (o.getValue("tiers").jsonArray.isNotEmpty()) put("tiers", o.getValue("tiers"))
        if (o.getValue("cross_sku").jsonPrimitive.content == "true") put("cross_sku", JsonPrimitive(true))
        long(o["min_memo_value_mtk"])?.let { put("min_memo_value_mtk", JsonPrimitive(it)) }
        if (o.getValue("combo").jsonArray.isNotEmpty()) put("combo", o.getValue("combo"))
        if (o.getValue("per_set").jsonPrimitive.content == "true") put("per_set", JsonPrimitive(true))
        long(o["max_sets"])?.let { put("max_sets", JsonPrimitive(it)) }
    }.toString()

    private fun offerOf(o: JsonObject): PromoOffer = PromoOffers.promoOffer(
        long(o["id"])!!, long(o["offer_version_id"])!!, o.getValue("offer_type").jsonPrimitive.content, java.time.LocalDate.parse(o.getValue("valid_from").jsonPrimitive.content),
        java.time.LocalDate.parse(o.getValue("valid_to").jsonPrimitive.content), long(o["threshold_qty_base"]), long(o["discount_bp"])?.toInt(), long(o["discount_mtk_per_unit"]),
        long(o["reward_sku_id"]), long(o["reward_qty_base"]),
        o.getValue("qualifying").jsonArray.map { ProductRef(it.jsonObject.getValue("product_level").jsonPrimitive.content, long(it.jsonObject["product_id"])!!) }.toSet(), emptySet(), rule(o),
        o.getValue("level").jsonPrimitive.content, o.getValue("stacking").jsonPrimitive.content,
    )!!

    private fun lineOf(l: JsonObject): PromoLine {
        val q = long(l["qty_base"])!!; val unit = long(l["unit_price_mtk"])!!; val per = long(l["price_per_qty"])!!
        return PromoLine(long(l["sku_id"])!!, q, Money.lineGrossMtk(q, unit, per), unit, per, free = (l["free"] as? JsonPrimitive)?.content == "true")
    }

    private fun rows(applied: List<PromoApplied>): List<List<Long>> =
        applied.map { listOf(it.lineIndex.toLong(), it.offerId, if (it.kind.wire == "offer") 0L else 1L, it.skuId, it.qtyBase, it.valueMtk, it.unitPriceMtk, it.pricePerQty) }

    private fun expected(a: JsonArray): List<List<Long>> = a.map { r ->
        val o = r.jsonObject
        listOf(long(o["line_index"])!!, long(o["offer_id"])!!, if (o.getValue("kind").jsonPrimitive.content == "offer") 0L else 1L, long(o["sku_id"]) ?: 0L, long(o["qty_base"])!!, long(o["value_mtk"])!!,
            long(o["unit_price_mtk"])!!, long(o["price_per_qty"])!!)
    }

    private fun price(what: String, keys: List<String>, lines: JsonArray, expect: JsonArray) {
        val got = Promotions.apply(lines.map { lineOf(it.jsonObject) }, keys.map { offerOf(offers.getValue(it).jsonObject) }, day, emptySet(), prices).applied
        assertEquals(expected(expect), rows(got), what)
    }

    @Test
    fun everyCrossSkuCaseGivesTheOraclesRows() {
        val cases = root.getValue("cross_sku_cases").jsonArray
        assertTrue(cases.size >= 40)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
    }

    @Test
    fun everyMemoCaseGivesTheOraclesRows() {
        val cases = root.getValue("memo_cases").jsonArray
        assertTrue(cases.size >= 30)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
    }

    /** Stacking (D-PROMO-MECH-01): a stackable percent offer and a stackable per-unit offer apply together on one line, percent first; read from the `stacking` member of the table row. */
    @Test
    fun everyStackingCaseGivesTheOraclesRows() {
        val cases = root.getValue("stacking_cases").jsonArray
        assertTrue(cases.size >= 35)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
        assertTrue(cases.any { it.jsonObject.getValue("expect").jsonArray.size == 2 }, "some cases really stack")
    }

    /** Combo (D-PROMO-COMBO-01): the offers are built from the table members and the `combo`, `per_set` and `max_sets` rule members, exactly as the server builds them. */
    @Test
    fun everyComboCaseGivesTheOraclesRows() {
        val cases = root.getValue("combo_cases").jsonArray
        assertTrue(cases.size >= 50)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
        assertTrue(cases.any { c -> c.jsonObject.getValue("expect").jsonArray.any { it.jsonObject.getValue("kind").jsonPrimitive.content == "free_goods" } }, "some cases give free goods")
        root.getValue("combo_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject
            o.getValue("line_path").jsonArray.forEachIndexed { i, ls ->
                price("${o.getValue("name").jsonPrimitive.content}[$i]", o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, ls.jsonArray, o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    @Test
    fun theComboMembersRoundTripThroughTheRuleAndTheServedJson() {
        offers.forEach { (key, v) ->
            val o = v.jsonObject
            val offer = offerOf(o)
            val served = PromoOffers.json(PromoOffers.Row(offer, "C-$key", "G", "active", o.getValue("level").jsonPrimitive.content, "t", null, "exclusive", 1, 1))
            assertEquals(o.getValue("combo"), served.getValue("combo"), key)
            assertEquals(o.getValue("per_set"), served.getValue("per_set"), key)
            assertEquals(o["max_sets"] ?: JsonNull, served.getValue("max_sets"), key)
        }
        assertEquals(emptyList(), PromoOffers.comboFromRule("{}")); assertEquals(emptyList(), PromoOffers.comboFromRule(null))
        assertEquals(false, PromoOffers.perSetFromRule("{}")); assertEquals(null, PromoOffers.maxSetsFromRule(null))
        assertEquals(listOf(com.aktcl.aron.rules.ComboItem(1, 20), com.aktcl.aron.rules.ComboItem(2, 10)), PromoOffers.comboFromRule("""{"combo":[{"sku_id":1,"qty_base":20},{"sku_id":2,"qty_base":10}],"per_set":true,"max_sets":3}"""))
        // a combo the shared rules refuse (one item) is an unreadable version: it is never served or recomputed on a guess
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            PromoOffers.promoOffer(1, 10, "pct_discount", java.time.LocalDate.parse("2026-12-01"), java.time.LocalDate.parse("2026-12-31"), null, 500, null, null, null, emptySet(), emptySet(), """{"combo":[{"sku_id":1,"qty_base":20}]}""", "memo")
        }
    }

    @Test
    fun aStackingQuantityEditFollowsTheNewQuantity() {
        root.getValue("stacking_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val sku = long(o["sku_id"])!!
            o.getValue("qty_path").jsonArray.forEachIndexed { i, q ->
                val line = JsonObject(mapOf("sku_id" to JsonPrimitive(sku), "qty_base" to JsonPrimitive(q.jsonPrimitive.content.toLong()),
                    "unit_price_mtk" to JsonPrimitive(prices.getValue(sku).unitPriceMtk), "price_per_qty" to JsonPrimitive(prices.getValue(sku).pricePerQty)))
                price("$name[$i]", o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, JsonArray(listOf(line)), o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    @Test
    fun aMemoQuantityEditFollowsTheNewQuantity() {
        root.getValue("memo_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val sku = long(o["sku_id"])!!
            o.getValue("qty_path").jsonArray.forEachIndexed { i, q ->
                val line = JsonObject(mapOf("sku_id" to JsonPrimitive(sku), "qty_base" to JsonPrimitive(q.jsonPrimitive.content.toLong()),
                    "unit_price_mtk" to JsonPrimitive(prices.getValue(sku).unitPriceMtk), "price_per_qty" to JsonPrimitive(prices.getValue(sku).pricePerQty)))
                price("$name[$i]", o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, JsonArray(listOf(line)), o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    /** A memo-level offer is read from the table members and the rule; one with no threshold is refused by the shared rules (never served or recomputed on a guess). */
    @Test
    fun aMemoOfferReadsItsValueThresholdFromTheRuleAndNeedsAThreshold() {
        val memo = offers.getValue("memo_pct_value").jsonObject
        val o = offerOf(memo)
        assertEquals(com.aktcl.aron.rules.PromoLevel.MEMO, o.level); assertEquals(1_000_000L, o.memoMinValueMtk)
        assertEquals(1_000_000L, PromoOffers.memoMinFromRule("""{"min_memo_value_mtk": 1000000}""")); assertEquals(null, PromoOffers.memoMinFromRule("{}"))
        val served = PromoOffers.json(PromoOffers.Row(o, "C", "G", "active", "memo", "t", null, "exclusive", 1, 1))
        assertEquals("memo", served.getValue("level").jsonPrimitive.content); assertEquals(JsonPrimitive(1_000_000L), served.getValue("min_memo_value_mtk"))
        kotlin.test.assertFailsWith<IllegalArgumentException>("a memo-level offer with no threshold must not build") {
            PromoOffers.promoOffer(1, 10, "pct_discount", java.time.LocalDate.parse("2026-12-01"), java.time.LocalDate.parse("2026-12-31"), null, 500, null, null, null, emptySet(), emptySet(), "{}", "memo")
        }
    }

    @Test
    fun aQuantityEditFollowsTheNewQuantity() {
        root.getValue("cross_sku_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val sku = long(o["sku_id"])!!
            o.getValue("qty_path").jsonArray.forEachIndexed { i, q ->
                val line = JsonObject(mapOf("sku_id" to JsonPrimitive(sku), "qty_base" to JsonPrimitive(q.jsonPrimitive.content.toLong()),
                    "unit_price_mtk" to JsonPrimitive(prices.getValue(sku).unitPriceMtk), "price_per_qty" to JsonPrimitive(prices.getValue(sku).pricePerQty)))
                price("$name[$i]", o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, JsonArray(listOf(line)), o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    /** What the bundle serves: the flag, member for member as the vector (and the phone) read it. */
    @Test
    fun theServedJsonCarriesTheFlag() {
        offers.forEach { (key, v) ->
            val o = v.jsonObject
            val row = PromoOffers.Row(offerOf(o), "C-$key", "G", "active", "line", "t", null, "exclusive", 1, 1)
            assertEquals(o.getValue("cross_sku"), PromoOffers.json(row).getValue("cross_sku"), key)
        }
        // a version with no flag in its rule (every version made before 1.36.0) reads as the same-SKU offer
        assertEquals(false, PromoOffers.crossSkuFromRule("{}")); assertEquals(false, PromoOffers.crossSkuFromRule(null)); assertEquals(true, PromoOffers.crossSkuFromRule("""{"cross_sku": true}"""))
    }
}
