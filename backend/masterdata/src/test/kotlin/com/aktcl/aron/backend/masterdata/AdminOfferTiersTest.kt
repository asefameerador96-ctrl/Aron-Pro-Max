package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * D-PROMO-SLAB-01: the publish-time tier validation of the server (`checkTiers`, the shared `PromoTiers.validate` behind the portal's save) against the shared vectors
 * (contract/fixtures/promo-tier-vectors.json): every valid vector offer passes, every invalid vector is refused with the vector's code at the vector's tier and member.
 * No database; the DB-backed save and edit cases are in AdminOffersTest.
 */
class AdminOfferTiersTest {
    private val root = Json.parseToJsonElement(File(System.getProperty("aron.repoRoot"), "contract/fixtures/promo-tier-vectors.json").readText(Charsets.UTF_8)).jsonObject

    private fun long(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLong()

    private fun tiers(a: kotlinx.serialization.json.JsonArray) = a.map { t ->
        val o = t.jsonObject
        OfferTierOut(long(o["from_qty_base"])!!, long(o["to_qty_base"]), long(o["discount_bp"])?.toInt(), long(o["discount_mtk_per_unit"]), long(o["reward_qty_base"])?.toInt())
    }

    @Test
    fun everyValidVectorOfferPassesAndItsRuleRoundTrips() {
        root.getValue("offers").jsonObject.forEach { (key, v) ->
            val o = v.jsonObject
            val t = tiers(o.getValue("tiers").jsonArray)
            checkTiers(o.getValue("offer_type").jsonPrimitive.content, long(o["threshold_qty_base"])?.toInt(), t)
            // the jsonb the server stores reads back to the same tiers, and serves the same members
            assertEquals(t, tiersOfRule(ruleJson(t)), key)
            assertEquals(o.getValue("tiers"), tiersJson(t), key)
        }
    }

    @Test
    fun everyInvalidVectorIsRefusedWithItsCodeAndPointer() {
        root.getValue("invalid").jsonArray.forEach { e ->
            val o = e.jsonObject; val name = o.getValue("name").jsonPrimitive.content
            val t = tiers(o.getValue("tiers").jsonArray)
            // at the API an empty list is "no tiers" (a flat offer), so the server does not judge it; the shared validator still names it (PromoTiersTest, the device test)
            if (t.isEmpty()) { assertNull(runCatching { checkTiers("pct_discount", null, t) }.exceptionOrNull(), name); return@forEach }
            val problem = runCatching { checkTiers(o.getValue("offer_type").jsonPrimitive.content, long(o["threshold_qty_base"])?.toInt(), t) }.exceptionOrNull()
            assertTrue(problem is ApiProblem, "$name: expected a refusal, got $problem")
            val want = o.getValue("issue").jsonObject
            val field = want.getValue("field").jsonPrimitive.content; val index = long(want["index"])!!.toInt()
            val pointer = if (field == "tiers" || field == "threshold_qty_base") "body.$field" else "body.tiers[$index].$field"
            assertEquals(listOf(pointer to want.getValue("code").jsonPrimitive.content), (problem as ApiProblem).errors.map { it.pointer to it.code }, name)
        }
    }

    @Test
    fun noTiersIsNotJudgedAndAnEmptyRuleHasNone() {
        checkTiers("pct_discount", null, emptyList())
        assertEquals(emptyList(), tiersOfRule("{}")); assertEquals(emptyList(), tiersOfRule(null)); assertEquals("{}", ruleJson(emptyList()))
        assertNull(runCatching { checkTiers("pct_discount", null, listOf(OfferTierOut(10, null, discount_bp = 100))) }.exceptionOrNull())
    }
}
