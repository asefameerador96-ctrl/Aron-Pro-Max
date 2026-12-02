package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.PromoApplied
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.Promotions
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * D-PROMO-MECH-01: the DEVICE side of the shared mechanics vectors (contract/fixtures/promo-mechanics-vectors.json, made by tools/ci/promo-mechanics-vectors.py with an integer-only
 * oracle). Every offer is read the way the phone reads the bundle (`PromoBundle.offers`, so the served `cross_sku` member counts) and priced by the one shared calculation
 * (`Promotions.apply`) with the reward SKUs' list prices; the server test (backend/sync PromoMechanicsVectorsServerTest) reads the SAME file through the table members.
 */
class PromoMechanicsVectorsTest {
    private val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "contract/fixtures/promo-mechanics-vectors.json") }.first { it.isFile }
    private val root = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    private val day = LocalDate.parse(root.getValue("business_date").jsonPrimitive.content)
    private val offerJson = root.getValue("offers").jsonObject
    private val prices: Map<Long, PromoPrice> = root.getValue("prices").jsonObject.entries.associate { (k, v) ->
        k.toLong() to PromoPrice(long(v.jsonObject["unit_price_mtk"])!!, long(v.jsonObject["price_per_qty"])!!)
    }

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

    private fun offersOf(keys: List<String>) = PromoBundle.offers(JsonArray(keys.map { offerJson.getValue(it) }).toString()).also { assertEquals("every vector offer is read by the phone", keys.size, it.size) }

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
        val got = Promotions.apply(lines.map { lineOf(it.jsonObject) }, offersOf(keys), day, emptySet(), prices).applied
        assertEquals(what, expected(expect), rows(got))
    }

    @Test fun everyCrossSkuCaseGivesTheOraclesRows() {
        val cases = root.getValue("cross_sku_cases").jsonArray
        assertTrue(cases.size >= 40)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
    }

    /** Entire Memo (level `memo`): the offers are read from the served JSON (`level`, `min_memo_value_mtk`), the memo row has no line and no SKU (line -1, SKU 0). */
    @Test fun everyMemoCaseGivesTheOraclesRows() {
        val cases = root.getValue("memo_cases").jsonArray
        assertTrue(cases.size >= 30)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
    }

    /** Stacking (D-PROMO-MECH-01): the served `stacking: stackable` member decides; a stackable percent and a stackable per-unit offer apply together on one line, percent first. */
    @Test fun everyStackingCaseGivesTheOraclesRows() {
        val cases = root.getValue("stacking_cases").jsonArray
        assertTrue(cases.size >= 35)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
        assertTrue("some cases really stack", cases.any { it.jsonObject.getValue("expect").jsonArray.size == 2 })
    }

    /** Combo (D-PROMO-COMBO-01): the served `combo`, `per_set` and `max_sets` members decide; a percent or amount is a memo-level row, free goods sit on the first combo line. */
    @Test fun everyComboCaseGivesTheOraclesRows() {
        val cases = root.getValue("combo_cases").jsonArray
        assertTrue(cases.size >= 50)
        cases.forEach { c -> val o = c.jsonObject; price(o.getValue("name").jsonPrimitive.content, o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, o.getValue("lines").jsonArray, o.getValue("expect").jsonArray) }
        assertTrue("some cases give free goods", cases.any { c -> c.jsonObject.getValue("expect").jsonArray.any { it.jsonObject.getValue("kind").jsonPrimitive.content == "free_goods" } })
        root.getValue("combo_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject
            o.getValue("line_path").jsonArray.forEachIndexed { i, ls ->
                price("${o.getValue("name").jsonPrimitive.content}[$i]", o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }, ls.jsonArray, o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    @Test fun aStackingQuantityEditFollowsTheNewQuantity() {
        root.getValue("stacking_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val keys = o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }
            val sku = long(o["sku_id"])!!
            o.getValue("qty_path").jsonArray.forEachIndexed { i, q ->
                val line = JsonObject(mapOf("sku_id" to JsonPrimitive(sku), "qty_base" to JsonPrimitive(q.jsonPrimitive.content.toLong()), "unit_price_mtk" to JsonPrimitive(prices.getValue(sku).unitPriceMtk), "price_per_qty" to JsonPrimitive(prices.getValue(sku).pricePerQty)))
                price("$name[$i]", keys, JsonArray(listOf(line)), o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    /** An offer that does not say `stackable` (every offer of an older server, or `exclusive`) never stacks. */
    @Test fun anOfferWithoutTheStackableWordNeverStacks() {
        val line = JsonArray(listOf(JsonObject(mapOf("sku_id" to JsonPrimitive(1), "qty_base" to JsonPrimitive(10), "unit_price_mtk" to JsonPrimitive(12_500), "price_per_qty" to JsonPrimitive(1)))))
        fun served(key: String, stacking: String?) = JsonObject(offerJson.getValue(key).jsonObject.let { if (stacking == null) it - "stacking" else it + ("stacking" to JsonPrimitive(stacking)) })
        val offers = PromoBundle.offers(JsonArray(listOf(served("st_pct10", "stackable"), served("st_amt", null))).toString())
        assertEquals(2, offers.size)
        assertEquals(1, Promotions.apply(line.map { lineOf(it.jsonObject) }, offers, day, emptySet(), prices).applied.size)
        val both = PromoBundle.offers(JsonArray(listOf(served("st_pct10", "stackable"), served("st_amt", "stackable"))).toString())
        assertEquals(2, Promotions.apply(line.map { lineOf(it.jsonObject) }, both, day, emptySet(), prices).applied.size)
    }

    @Test fun aMemoQuantityEditFollowsTheNewQuantity() {
        root.getValue("memo_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val keys = o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }
            val sku = long(o["sku_id"])!!
            o.getValue("qty_path").jsonArray.forEachIndexed { i, q ->
                val line = JsonObject(mapOf("sku_id" to JsonPrimitive(sku), "qty_base" to JsonPrimitive(q.jsonPrimitive.content.toLong()), "unit_price_mtk" to JsonPrimitive(prices.getValue(sku).unitPriceMtk), "price_per_qty" to JsonPrimitive(prices.getValue(sku).pricePerQty)))
                price("$name[$i]", keys, JsonArray(listOf(line)), o.getValue("expect").jsonArray[i].jsonArray)
            }
        }
    }

    /** A memo-level offer with no threshold at all is refused by the shared rules, so the phone skips it (never priced on a guess); a level this phone does not know is skipped too. */
    @Test fun aMemoOfferWithoutAThresholdOrOfAnUnknownLevelIsNotPriced() {
        val base = offerJson.getValue("memo_pct_value").jsonObject
        assertEquals(1, PromoBundle.offers(JsonArray(listOf(base)).toString()).size)
        val noThreshold = JsonObject(base + ("min_memo_value_mtk" to JsonNull))
        assertTrue(PromoBundle.offers(JsonArray(listOf(noThreshold)).toString()).isEmpty())
        assertTrue(PromoBundle.offers(JsonArray(listOf(JsonObject(base + ("level" to JsonPrimitive("basket"))))).toString()).isEmpty())
        // an older server serves no min_memo_value_mtk and no memo offers at all: a line offer without the member reads as before
        val line = JsonObject(offerJson.getValue("pct10").jsonObject - "min_memo_value_mtk")
        assertEquals(com.aktcl.aron.rules.PromoLevel.LINE, PromoBundle.offers(JsonArray(listOf(line)).toString()).single().level)
    }

    /** A quantity edited after the first pricing: the same offer priced again on each new quantity gives the rows of the CURRENT quantity, whatever came before. */
    @Test fun anEditOfTheQuantityFollowsTheNewQuantity() {
        root.getValue("cross_sku_edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val keys = o.getValue("offers").jsonArray.map { it.jsonPrimitive.content }
            val sku = long(o["sku_id"])!!
            val path = o.getValue("qty_path").jsonArray.map { it.jsonPrimitive.content.toLong() }
            val line = JsonObject(mapOf("sku_id" to JsonPrimitive(sku), "unit_price_mtk" to JsonPrimitive(prices.getValue(sku).unitPriceMtk), "price_per_qty" to JsonPrimitive(prices.getValue(sku).pricePerQty)))
            path.forEachIndexed { i, q -> price("$name[$i] qty $q", keys, JsonArray(listOf(JsonObject(line + ("qty_base" to JsonPrimitive(q))))), o.getValue("expect").jsonArray[i].jsonArray) }
        }
    }

    /** Without the reward SKU's price the calculation gives a cross-SKU offer nothing (the old callers pass no prices); the served flag decides, never the SKUs alone. */
    @Test fun noPriceOrNoFlagGivesNothing() {
        val line = JsonArray(listOf(JsonObject(mapOf("sku_id" to JsonPrimitive(1), "qty_base" to JsonPrimitive(40), "unit_price_mtk" to JsonPrimitive(12_500), "price_per_qty" to JsonPrimitive(1)))))
        val offers = offersOf(listOf("cross_flat"))
        assertTrue(Promotions.apply(line.map { lineOf(it.jsonObject) }, offers, day, emptySet()).applied.isEmpty())
        assertEquals(1, Promotions.apply(line.map { lineOf(it.jsonObject) }, offers, day, emptySet(), prices).applied.size)
        val unflagged = PromoBundle.offers(JsonArray(listOf(JsonObject(offerJson.getValue("cross_flat").jsonObject + ("cross_sku" to JsonPrimitive(false))))).toString())
        assertTrue(Promotions.apply(line.map { lineOf(it.jsonObject) }, unflagged, day, emptySet(), prices).applied.isEmpty())
    }

    /** A bundle row of an older server has no `cross_sku` member: it is read as the same-SKU offer it always was. */
    @Test fun anOfferWithoutTheFlagIsTheSameSkuOffer() {
        val without = JsonObject(offerJson.getValue("not_flagged").jsonObject - "cross_sku")
        val o = PromoBundle.offers(JsonArray(listOf(without)).toString()).single()
        assertEquals(false, o.crossSku)
    }
}
