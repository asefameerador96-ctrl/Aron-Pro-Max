package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.PromoLine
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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * D-PROMO-SLAB-01: the SERVER side of the shared tier vectors (contract/fixtures/promo-tier-vectors.json, an integer-only Python oracle, tools/ci/promo-tier-vectors.py). Each vector offer is
 * built the way the server builds one from its tables (`PromoOffers.promoOffer` over the version's `rule` jsonb, the same function the sync re-check and the bundle use) and priced by the one
 * shared calculation; the phone side (android feature-sale PromoTierVectorsTest) reads the same file through the served JSON. No database: the row is the arguments.
 */
class PromoTierVectorsServerTest {
    private val root = Json.parseToJsonElement(File(System.getProperty("aron.repoRoot"), "contract/fixtures/promo-tier-vectors.json").readText(Charsets.UTF_8)).jsonObject
    private val day = LocalDate.parse(root.getValue("business_date").jsonPrimitive.content)
    private val offers = root.getValue("offers").jsonObject

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

    /** The version's rule jsonb as the portal stores it. */
    private fun rule(o: JsonObject) = buildJsonObject { put("tiers", o.getValue("tiers")) }.toString()

    private fun offerOf(o: JsonObject) = PromoOffers.promoOffer(
        long(o["id"])!!, long(o["offer_version_id"])!!, o.getValue("offer_type").jsonPrimitive.content, java.time.LocalDate.parse(o.getValue("valid_from").jsonPrimitive.content),
        java.time.LocalDate.parse(o.getValue("valid_to").jsonPrimitive.content), long(o["threshold_qty_base"]), long(o["discount_bp"])?.toInt(), long(o["discount_mtk_per_unit"]),
        long(o["reward_sku_id"]), long(o["reward_qty_base"]), emptySet(), emptySet(), rule(o),
    )!!

    private fun check(what: String, key: String, o: JsonObject, q: Long, expect: JsonObject) {
        val offer = offerOf(offers.getValue(key).jsonObject)
        val unit = long(o["unit_price_mtk"])!!; val per = long(o["price_per_qty"])!!
        val got = Promotions.apply(listOf(PromoLine(1, q, Money.lineGrossMtk(q, unit, per), unit, per)), listOf(offer), day, emptySet()).applied
        val kind = (expect["kind"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        if (kind == null) { assertTrue(got.isEmpty(), "$what: no row expected, got $got"); return }
        val row = got.single()
        assertEquals(kind, row.kind.wire, "$what kind"); assertEquals(long(expect["qty_base"]), row.qtyBase, "$what qty_base"); assertEquals(long(expect["value_mtk"]), row.valueMtk, "$what value_mtk")
        assertEquals(long(expect["tier_from"]), Promotions.tierFor(offer, q)?.fromQtyBase, "$what tier")
    }

    @Test
    fun everyCaseGivesTheOraclesDiscount() {
        val cases = root.getValue("cases").jsonArray
        assertTrue(cases.size >= 80)
        cases.forEach { c -> val o = c.jsonObject; check(o.getValue("name").jsonPrimitive.content, o.getValue("offer").jsonPrimitive.content, o, long(o["qty_base"])!!, o.getValue("expect").jsonObject) }
    }

    @Test
    fun aTierChangeAfterAnEditOfTheQuantityFollowsTheNewQuantity() {
        root.getValue("edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject
            o.getValue("qty_path").jsonArray.forEachIndexed { i, q -> check("${o.getValue("name").jsonPrimitive.content}[$i]", o.getValue("offer").jsonPrimitive.content, o, q.jsonPrimitive.content.toLong(), o.getValue("expect").jsonArray[i].jsonObject) }
        }
    }

    /** What the bundle serves: the version's tiers, member for member as the vector (and the phone) read them. */
    @Test
    fun theServedJsonCarriesTheSameTiers() {
        offers.forEach { (key, v) ->
            val o = v.jsonObject
            val row = PromoOffers.Row(offerOf(o), "C-$key", "G", "active", "line", "t", null, "exclusive", 1, 1)
            assertEquals(o.getValue("tiers"), PromoOffers.json(row).getValue("tiers"), key)
            // and the other flat members stay empty beside tiers
            assertEquals(JsonNull, PromoOffers.json(row).getValue("discount_bp")); assertEquals(JsonNull, PromoOffers.json(row).getValue("discount_mtk_per_unit"))
        }
        assertEquals(JsonArray(emptyList()), PromoOffers.json(PromoOffers.Row(PromoOffers.promoOffer(1, 10, "pct_discount", java.time.LocalDate.parse("2026-12-01"), java.time.LocalDate.parse("2026-12-31"), null, 500, null, null, null, emptySet(), emptySet(), "{}")!!, "C", "G", "active", "line", "t", null, "exclusive", 1, 1)).getValue("tiers"))
    }

    /** A stored rule the shared rules refuse is never turned into an offer on a guess: the row is invalid and the sale is not judged by it. */
    @Test
    fun aStoredRuleWithOverlappingTiersOrTwoBenefitsDoesNotBuildAnOffer() {
        val d = java.time.LocalDate.parse("2026-12-01")
        fun build(rule: String) = PromoOffers.promoOffer(1, 10, "pct_discount", d, d, null, null, null, null, null, emptySet(), emptySet(), rule)
        assertTrue(build("""{"tiers":[{"from_qty_base":10,"to_qty_base":null,"discount_bp":100}]}""") != null)
        assertFailsWith<IllegalArgumentException> { build("""{"tiers":[{"from_qty_base":10,"to_qty_base":50,"discount_bp":100},{"from_qty_base":50,"to_qty_base":null,"discount_bp":300}]}""") }
        assertFailsWith<IllegalArgumentException> { build("""{"tiers":[{"from_qty_base":10,"to_qty_base":null,"discount_bp":100,"discount_mtk_per_unit":5}]}""") }
        assertFailsWith<IllegalArgumentException> { build("{}") } // a percent version with neither a rate nor tiers
    }
}
