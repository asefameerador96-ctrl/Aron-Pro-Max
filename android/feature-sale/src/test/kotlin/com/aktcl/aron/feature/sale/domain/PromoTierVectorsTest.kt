package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.PromoLine
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoTiers
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.TierDraft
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * D-PROMO-SLAB-01: the DEVICE side of the shared tier vectors (contract/fixtures/promo-tier-vectors.json, made by tools/ci/promo-tier-vectors.py with an integer-only oracle).
 * Every offer is read the way the phone reads the bundle (`PromoBundle.offers`) and priced by the one shared calculation (`Promotions.apply`); the server tests
 * (backend/sync PromoTierVectorsServerTest, backend/masterdata AdminOfferTiersTest) read the SAME file, so the phone and the server price a tier identically or a test fails.
 */
class PromoTierVectorsTest {
    private val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "contract/fixtures/promo-tier-vectors.json") }.first { it.isFile }
    private val root = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    private val day = LocalDate.parse(root.getValue("business_date").jsonPrimitive.content)
    private val offerJson = root.getValue("offers").jsonObject
    private val offers: Map<String, PromoOffer> = offerJson.mapValues { (k, v) -> PromoBundle.offers(JsonArray(listOf(v)).toString()).also { assertEquals("offer $k is read by the phone", 1, it.size) }.single() }

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

    private fun price(key: String, o: JsonObject, q: Long): Triple<PromoOffer, PromoLine, Long?> {
        val offer = offers.getValue(key)
        val unit = long(o["unit_price_mtk"])!!; val per = long(o["price_per_qty"])!!
        return Triple(offer, PromoLine(1, q, Money.lineGrossMtk(q, unit, per), unit, per), Promotions.tierFor(offer, q)?.fromQtyBase)
    }

    private fun check(what: String, key: String, o: JsonObject, q: Long, expect: JsonObject) {
        val (offer, line, tier) = price(key, o, q)
        val got = Promotions.apply(listOf(line), listOf(offer), day, emptySet()).applied
        val kind = (expect["kind"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        if (kind == null) {
            assertTrue("$what: no row expected, got $got", got.isEmpty()); return
        }
        val row = got.single()
        assertEquals("$what kind", kind, row.kind.wire)
        assertEquals("$what qty_base", long(expect["qty_base"]), row.qtyBase)
        assertEquals("$what value_mtk", long(expect["value_mtk"]), row.valueMtk)
        assertEquals("$what tier", long(expect["tier_from"]), tier)
    }

    @Test fun everyCaseGivesTheOraclesDiscount() {
        val cases = root.getValue("cases").jsonArray
        assertTrue(cases.size >= 80)
        cases.forEach { c -> val o = c.jsonObject; check(o.getValue("name").jsonPrimitive.content, o.getValue("offer").jsonPrimitive.content, o, long(o["qty_base"])!!, o.getValue("expect").jsonObject) }
    }

    /** A tier change after an edit of the quantity: the same offer priced again on each new quantity of a path gives the tier of the CURRENT quantity, whatever came before. */
    @Test fun aTierChangeAfterAnEditOfTheQuantityFollowsTheNewQuantity() {
        root.getValue("edit_sequences").jsonArray.forEach { e ->
            val o = e.jsonObject
            val path = o.getValue("qty_path").jsonArray.map { it.jsonPrimitive.content.toLong() }
            val expect = o.getValue("expect").jsonArray
            path.forEachIndexed { i, q -> check("${o.getValue("name").jsonPrimitive.content}[$i] qty $q", o.getValue("offer").jsonPrimitive.content, o, q, expect[i].jsonObject) }
            assertTrue("the path changes tier at least twice", path.map { price(o.getValue("offer").jsonPrimitive.content, o, it).third }.zipWithNext().count { (a, b) -> a != b } >= 2)
        }
    }

    @Test fun everyVectorOfferIsAValidTierList() {
        offerJson.forEach { (k, v) ->
            val o = v.jsonObject
            val type = PromoType.entries.first { it.wire == o.getValue("offer_type").jsonPrimitive.content }
            assertNull("offer $k", PromoTiers.validate(type, drafts(o.getValue("tiers").jsonArray), long(o["threshold_qty_base"]), long(root["max_qty_base"])!!, long(root["max_mtk_per_unit"])!!))
        }
    }

    @Test fun theValidationVectorsGiveTheSameIssue() {
        root.getValue("invalid").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val type = PromoType.entries.first { it.wire == o.getValue("offer_type").jsonPrimitive.content }
            val issue = PromoTiers.validate(type, drafts(o.getValue("tiers").jsonArray), long(o["threshold_qty_base"]), long(root["max_qty_base"])!!, long(root["max_mtk_per_unit"])!!)
            val want = o.getValue("issue").jsonObject
            assertEquals(name, listOf(long(want["index"])!!.toInt(), want.getValue("field").jsonPrimitive.content, want.getValue("code").jsonPrimitive.content), issue?.let { listOf(it.index, it.field, it.code) })
        }
    }

    /** A tier list the shared rules refuse is SKIPPED by the phone, never priced on a guess (an overlap makes the PromoOffer constructor throw). */
    @Test fun anOverlappingOrTwoBenefitOfferIsNotPriced() {
        val base = offerJson.getValue("pct").jsonObject
        fun withTiers(tiers: String) = JsonObject(base + ("tiers" to Json.parseToJsonElement(tiers))).let { JsonArray(listOf(it)).toString() }
        assertEquals(1, PromoBundle.offers(withTiers("""[{"from_qty_base":10,"to_qty_base":49,"discount_bp":100},{"from_qty_base":50,"to_qty_base":null,"discount_bp":300}]""")).size)
        assertTrue(PromoBundle.offers(withTiers("""[{"from_qty_base":10,"to_qty_base":50,"discount_bp":100},{"from_qty_base":50,"to_qty_base":null,"discount_bp":300}]""")).isEmpty())
        assertTrue(PromoBundle.offers(withTiers("""[{"from_qty_base":10,"to_qty_base":null,"discount_bp":100,"discount_mtk_per_unit":5}]""")).isEmpty())
        assertTrue(PromoBundle.offers(withTiers("""[{"to_qty_base":null,"discount_bp":100}]""")).isEmpty())
    }

    private fun drafts(a: JsonArray) = a.map { t ->
        val o = t.jsonObject
        TierDraft(long(o["from_qty_base"])!!, long(o["to_qty_base"]), long(o["discount_bp"]), long(o["discount_mtk_per_unit"]), long(o["reward_qty_base"]))
    }
}
