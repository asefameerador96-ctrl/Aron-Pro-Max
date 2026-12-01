package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromoBundleTest {
    private val offers = """[
      {"id":5,"code":"A","group_code":"G","offer_type":"pct_discount","level":"line","title_en":"t","title_bn":null,"valid_from":"2026-12-01","valid_to":"2026-12-31",
       "threshold_qty_base":null,"discount_bp":1000,"discount_mtk_per_unit":null,"reward_sku_id":null,"reward_qty_base":null,
       "qualifying":[{"product_level":"brand","product_id":7}],"scope":[{"node_type":"zone","node_id":4},{"node_type":"sub_channel","node_id":6}],
       "stacking":"exclusive","status":"active","version":1,"offer_version_id":50,"version_no":1},
      {"id":6,"code":"B","group_code":"G","offer_type":"free_qty","level":"line","title_en":"t","valid_from":"2026-12-01","valid_to":"2026-12-31",
       "threshold_qty_base":20,"discount_bp":null,"reward_sku_id":100,"reward_qty_base":2,"qualifying":[],"scope":[],"stacking":"exclusive","status":"active","version":1,"offer_version_id":60,"version_no":1},
      {"id":7,"code":"C","offer_type":"drp_slide","level":"line","valid_from":"2026-12-01","valid_to":"2026-12-31","offer_version_id":70},
      {"id":8,"code":"D","offer_type":"pct_discount","level":"memo","discount_bp":100,"valid_from":"2026-12-01","valid_to":"2026-12-31","offer_version_id":80},
      {"code":"E","offer_type":"pct_discount","level":"line","discount_bp":100,"valid_from":"2026-12-01","valid_to":"2026-12-31"}
    ]"""

    @Test fun readsOnlyV1LineOffersAndSkipsTheRest() {
        val o = PromoBundle.offers(offers)
        assertEquals(listOf(5L, 6L), o.map { it.offerId })
        val pct = o[0]
        assertEquals(PromoType.PCT_DISCOUNT, pct.type); assertEquals(50L, pct.offerVersionId); assertEquals(1000, pct.discountBp)
        assertEquals(LocalDate(2026, 12, 1), pct.validFrom); assertEquals(LocalDate(2026, 12, 31), pct.validTo)
        assertEquals(setOf(ProductRef("brand", 7)), pct.qualifying)
        assertEquals(setOf(ScopeRef("zone", 4), ScopeRef("sub_channel", 6)), pct.scope)
        val free = o[1]
        assertEquals(20L, free.thresholdQtyBase); assertEquals(100L, free.rewardSkuId); assertEquals(2L, free.rewardQtyBase)
    }

    @Test fun missingOrBrokenSectionsGiveNothing() {
        assertTrue(PromoBundle.offers(null).isEmpty()); assertTrue(PromoBundle.offers("not json").isEmpty()); assertTrue(PromoBundle.offers("{}").isEmpty())
    }

    @Test fun skuRefsWalkVariantBrandCategory() {
        val products = """{"nodes":[{"id":1,"level":"category","parent_id":null},{"id":2,"level":"segment","parent_id":1},{"id":3,"level":"brand","parent_id":2},{"id":4,"level":"variant","parent_id":3}]}"""
        val refs = PromoBundle.skuRefs(products, mapOf(100L to 4L, 101L to 99L))
        assertEquals(setOf(ProductRef("sku", 100), ProductRef("variant", 4), ProductRef("brand", 3), ProductRef("category", 1)), refs[100L])
        assertEquals(setOf(ProductRef("sku", 101), ProductRef("variant", 99)), refs[101L], "a SKU whose chain is cut keeps the refs it has")
        assertEquals(setOf(ProductRef("sku", 100), ProductRef("variant", 4)), PromoBundle.skuRefs(null, mapOf(100L to 4L))[100L])
    }

    @Test fun outletNodesCarryRouteSubChannelAndTheUsersChain() {
        val user = """{"user_id":1,"geography":{"wing":{"id":1,"code":"W","name":"w"},"division":{"id":2,"code":"D","name":"d"},"territory":{"id":3,"code":"T","name":"t"},"zone":{"id":4,"code":"Z","name":"z"}}}"""
        assertEquals(
            setOf(ScopeRef("route", 5), ScopeRef("sub_channel", 6), ScopeRef("wing", 1), ScopeRef("division", 2), ScopeRef("territory", 3), ScopeRef("zone", 4)),
            PromoBundle.outletNodes(user, 5, 6),
        )
        assertEquals(setOf(ScopeRef("route", 5)), PromoBundle.outletNodes(null, 5, null))
    }
}
