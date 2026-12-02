package com.aktcl.aron.backend.masterdata

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** D-PROMO-COMBO-01: the combo members of the stored `rule` jsonb round-trip through [ruleJson] and the readers, with no database (the DB-backed save, read and edit cases are in AdminOffersTest). */
class AdminOfferComboTest {
    private val items = listOf(OfferComboOut(1, 20), OfferComboOut(2, 10))

    @Test
    fun theComboMembersRoundTripThroughTheRuleJsonb() {
        val rule = ruleJson(emptyList(), combo = items, perSet = true, maxSets = 3)
        assertEquals(items, comboOfRule(rule)); assertEquals(true, perSetOfRule(rule)); assertEquals(3, maxSetsOfRule(rule))
        val once = ruleJson(emptyList(), combo = items)
        assertEquals(items, comboOfRule(once)); assertEquals(false, perSetOfRule(once)); assertNull(maxSetsOfRule(once))
    }

    @Test
    fun aVersionWithoutAComboReadsAsNoneAndItsRuleIsUnchanged() {
        assertEquals("{}", ruleJson(emptyList()))
        assertEquals(emptyList(), comboOfRule("{}")); assertEquals(emptyList(), comboOfRule(null))
        assertEquals(false, perSetOfRule("{}")); assertNull(maxSetsOfRule(null))
        // the older members keep their order and text
        assertEquals("""{"cross_sku":true}""", ruleJson(emptyList(), crossSku = true))
        assertEquals("""{"min_memo_value_mtk":1000}""", ruleJson(emptyList(), minMemoValue = 1000))
    }

    @Test
    fun theStoredTextIsTheSameForTheSameCombo() {
        assertEquals(ruleJson(emptyList(), combo = items, perSet = true, maxSets = 2), ruleJson(emptyList(), combo = items.toList(), perSet = true, maxSets = 2))
        assertEquals("""{"combo":[{"sku_id":1,"qty_base":20},{"sku_id":2,"qty_base":10}],"per_set":true,"max_sets":2}""", ruleJson(emptyList(), combo = items, perSet = true, maxSets = 2))
    }
}
