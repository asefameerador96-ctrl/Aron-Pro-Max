package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.PrizeDraw
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoApplied
import com.aktcl.aron.rules.PromoDayContext
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoPrice
import com.aktcl.aron.rules.PromoType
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
import java.util.UUID

/**
 * Lane promo-engine-2 (D-PROMO2-02): the DEVICE side of the shared ladder vectors (contract/fixtures/promo-ladder-vectors.json, made by tools/ci/promo-ladder-vectors.py with an
 * integer-only oracle). Every offer is read the way the phone reads the bundle (`PromoBundle.offers`, the served `rule`) and priced by the one shared calculation
 * (`Promotions.apply`); the server test (backend/sync PromoLadderVectorsServerTest) reads the SAME file, so the phone and the server price a ladder to the same milli-taka or a test fails.
 */
class PromoLadderVectorsTest {
    private val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "contract/fixtures/promo-ladder-vectors.json") }.first { it.isFile }
    private val root = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    private val day = LocalDate.parse(root.getValue("business_date").jsonPrimitive.content)
    private val offerJson = root.getValue("offers").jsonObject
    private val skus = root.getValue("skus").jsonObject

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()
    private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    private fun refsOf(e: JsonElement?): Set<ProductRef> = (e as? JsonArray).orEmpty().map { ProductRef(it.jsonObject.getValue("product_level").jsonPrimitive.content, long(it.jsonObject["product_id"])!!) }.toSet()

    private val refs: Map<Long, Set<ProductRef>> = skus.entries.associate { (id, s) -> id.toLong() to refsOf(s.jsonObject["refs"]) }
    private val prices: Map<Long, PromoPrice> = skus.entries.associate { (id, s) -> id.toLong() to PromoPrice(long(s.jsonObject["unit_price_mtk"])!!, long(s.jsonObject["price_per_qty"])!!) }

    /** Every vector offer as the phone reads it from the bundle's `offers` section; one the phone could not read would fail here, by name. */
    private val offers: Map<String, PromoOffer> = offerJson.mapValues { (k, v) -> PromoBundle.offers(JsonArray(listOf(v)).toString()).also { assertEquals("offer $k is read by the phone", 1, it.size) }.single() }

    private fun shown(p: PromoApplied): String {
        val freeSku = p.kind == DiscountKind.FREE_GOODS && p.giftId == null
        return "line=${p.lineIndex} offer=${p.offerId} v=${p.offerVersionId} kind=${p.kind.wire} sku=${p.skuId.takeIf { it > 0L }} gift=${p.giftId} qty=${p.qtyBase} value=${p.valueMtk} basis=${p.basisQtyBase} " +
            "tier=${p.tierNo} prize=${p.prizeNo} prior_qty=${p.priorQtyBase} prior_value=${p.priorValueMtk} price=${if (freeSku) p.unitPriceMtk else null} per=${if (freeSku) p.pricePerQty else null}"
    }

    private fun shown(o: JsonObject): String =
        "line=${long(o["line_index"])} offer=${long(o["offer_id"])} v=${long(o["offer_version_id"])} kind=${text(o["kind"])} sku=${long(o["sku_id"])} gift=${long(o["gift_id"])} qty=${long(o["qty_base"])} " +
            "value=${long(o["value_mtk"])} basis=${long(o["basis_qty_base"])} tier=${long(o["tier_no"])} prize=${long(o["prize_no"])} prior_qty=${long(o["prior_qty_base"])} prior_value=${long(o["prior_value_mtk"])} " +
            "price=${long(o["unit_price_mtk"])} per=${long(o["price_per_qty"])}"

    @Test fun thePhoneReadsEveryVectorOfferAsTheSharedRuleNamesIt() {
        assertTrue(offers.size >= 30)
        offerJson.forEach { (k, v) ->
            val o = offers.getValue(k); val j = v.jsonObject
            assertEquals(k, text(j["offer_type"]), o.type.wire)
            assertEquals(k, text(j["stacking"]) == "additive", o.additive)
            assertEquals(k, text(j["group_code"]).orEmpty(), o.groupCode)
            assertEquals(k, o.type == PromoType.LADDER, o.scheme != null)
            assertEquals(k, long((j["rule"] as? JsonObject)?.get("cap")?.let { (it as? JsonObject)?.get("limit_mtk") }), o.scheme?.capLimitMtk)
        }
    }

    @Test fun everyCaseGivesTheOraclesRowsOnThePhone() {
        val cases = root.getValue("cases").jsonArray
        assertTrue("the vector file holds ${cases.size} cases", cases.size >= 100)
        for (e in cases) {
            val c = e.jsonObject; val name = text(c["name"])!!
            val id = text(c["seed"])?.let { UUID.fromString(it) }
            val lines = c.getValue("lines").jsonArray.map { l ->
                val sku = long(l.jsonObject["sku_id"])!!; val p = prices.getValue(sku)
                PromoLine(sku, long(l.jsonObject["qty_base"])!!, long(l.jsonObject["gross_mtk"])!!, p.unitPriceMtk, p.pricePerQty, refs.getValue(sku))
            }
            val ctx = PromoDayContext(
                id?.mostSignificantBits, id?.leastSignificantBits, c.getValue("day_prior_qty").jsonObject.entries.associate { it.key.toLong() to long(it.value)!! },
                c.getValue("cap_prior_mtk").jsonObject.entries.associate { it.key to long(it.value)!! },
            )
            val mine = c.getValue("offers").jsonArray.map { offers.getValue(it.jsonPrimitive.content) }
            val got = Promotions.apply(lines, mine, day, emptySet(), prices, ctx = ctx).applied
            assertEquals(name, c.getValue("expect").jsonArray.map { shown(it.jsonObject) }.sorted(), got.map { shown(it) }.sorted())
            // the offers in another order give the same rows
            assertEquals("$name reversed", got.map { shown(it) }.sorted(), Promotions.apply(lines, mine.reversed(), day, emptySet(), prices, ctx = ctx).applied.map { shown(it) }.sorted())
        }
    }

    @Test fun aSchemeTheSharedRulesRefuseIsNeverAnOfferOnThePhone() {
        val model = offerJson.values.first { text(it.jsonObject["offer_type"]) == "ladder" }.jsonObject
        val invalid = root.getValue("invalid").jsonArray
        assertTrue(invalid.size >= 20)
        for (e in invalid) {
            val v = e.jsonObject
            val served = JsonObject(model + mapOf("rule" to v.getValue("rule"), "qualifying" to v.getValue("qualifying")))
            assertTrue("${text(v["name"])} is skipped", PromoBundle.offers(JsonArray(listOf(served)).toString()).isEmpty())
        }
        // and the model itself, untouched, is read: the skip above is the rule's doing, not the envelope's
        assertEquals(1, PromoBundle.offers(JsonArray(listOf(model)).toString()).size)
    }

    @Test fun theDrawOnThePhoneIsTheOraclesDraw() {
        val draws = root.getValue("draws").jsonArray
        assertTrue(draws.size >= 40)
        for (e in draws) {
            val d = e.jsonObject; val id = UUID.fromString(text(d["seed"])!!)
            assertEquals(text(d["seed"]), long(d["pick"])!!.toInt(), PrizeDraw.pick(id.mostSignificantBits, id.leastSignificantBits, long(d["offer_version_id"])!!, long(d["tier_no"])!!.toInt(), d.getValue("weights").jsonArray.map { long(it)!!.toInt() }))
        }
    }
}
