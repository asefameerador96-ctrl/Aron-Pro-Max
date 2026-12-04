package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.Promotions
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("a SKU whose chain is cut keeps the refs it has", setOf(ProductRef("sku", 101), ProductRef("variant", 99)), refs[101L])
        assertEquals(setOf(ProductRef("sku", 100), ProductRef("variant", 4)), PromoBundle.skuRefs(null, mapOf(100L to 4L))[100L])
    }

    @Test fun theOutletIsKnownByItsRouteAndSubChannelAndTitlesAreRead() {
        assertEquals(setOf(ScopeRef("route", 5), ScopeRef("sub_channel", 6)), PromoBundle.outletNodes(5, 6))
        assertEquals(setOf(ScopeRef("route", 5)), PromoBundle.outletNodes(5, null))
        assertEquals(mapOf(50L to OfferTitle("t", null), 60L to OfferTitle("t", null)), PromoBundle.titles(offers))
    }

    private val audiences = """[{"audience_version_id":9,"outlet_ids":[11,12]},{"audience_version_id":10,"outlet_ids":[12]},{"audience_version_id":11,"outlet_ids":[]},{"outlet_ids":[12]}]"""

    @Test fun audienceIdsAreTheVersionsTheOutletIsAMemberOf() {
        assertTrue(PromoBundle.audienceIds(null, 12).isEmpty()); assertTrue(PromoBundle.audienceIds("null", 12).isEmpty())
        assertTrue(PromoBundle.audienceIds("not json", 12).isEmpty()); assertTrue(PromoBundle.audienceIds("{}", 12).isEmpty())
        assertEquals("a member of two versions", setOf(9L, 10L), PromoBundle.audienceIds(audiences, 12))
        assertEquals(setOf(9L), PromoBundle.audienceIds(audiences, 11))
        assertTrue("a non-member has none", PromoBundle.audienceIds(audiences, 13).isEmpty())
    }

    @Test fun anAudienceOfferAppliesOnlyToAMemberOutlet() {
        assertEquals(setOf(ScopeRef("route", 5), ScopeRef("sub_channel", 6), ScopeRef("audience", 9), ScopeRef("audience", 10)), PromoBundle.outletNodes(5, 6, setOf(9L, 10L)))
        assertEquals(setOf(ScopeRef("route", 5), ScopeRef("audience", 9)), PromoBundle.outletNodes(5, null, setOf(9L)))
        // the offer's scope node `audience` is read like any other node type and meets the outlet's node of the same version
        val served = offers.replace(""""qualifying":[],"scope":[]""", """"qualifying":[],"scope":[{"node_type":"audience","node_id":9}]""")
        val offer = PromoBundle.offers(served).single { it.offerId == 6L }
        assertEquals(setOf(ScopeRef("audience", 9)), offer.scope)
        assertTrue(Promotions.eligible(offer, offer.validFrom, PromoBundle.outletNodes(5, 6, PromoBundle.audienceIds(audiences, 11))))
        assertFalse("a non-member", Promotions.eligible(offer, offer.validFrom, PromoBundle.outletNodes(5, 6, PromoBundle.audienceIds(audiences, 13))))
        assertFalse("a member of another version only", Promotions.eligible(offer, offer.validFrom, PromoBundle.outletNodes(5, 6, setOf(10L))))
        assertFalse("a phone that holds no audiences section", Promotions.eligible(offer, offer.validFrom, PromoBundle.outletNodes(5, 6)))
    }
}
