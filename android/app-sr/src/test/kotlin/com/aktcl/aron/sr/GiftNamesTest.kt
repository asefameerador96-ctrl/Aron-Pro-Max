package com.aktcl.aron.sr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * docs/requests/android-printing-promo-label.md item 2: the printed memo names a promotion gift. The stored row has the gift id only; the
 * names come from the served ladders of the bundle's `offers` section (Bangla first: the paper is Bangla).
 */
class GiftNamesTest {
    private val served = """[
        {"id":21,"offer_version_id":210,"offer_type":"ladder","rule":{"memo_label_en":"SS Reward","tiers":[
          {"from_qty_base":20,"benefits":[{"kind":"cash","amount_mtk":10000}]},
          {"from_qty_base":40,"benefits":[{"kind":"gift","gift_id":3,"qty":1,"name_en":"Mug","name_bn":"\u09ae\u0997"},
                                          {"kind":"prize","prizes":[{"gift_id":4,"name_en":"Umbrella"},{"gift_id":5,"name_en":"Cap","name_bn":" "}]}]}]}},
        {"id":22,"offer_version_id":220,"offer_type":"pct_discount","rule":{"tiers":[{"benefits":[{"gift_id":9,"name_en":"Not a ladder"}]}]}}]"""

    @Test fun theGiftsOfTheServedLaddersAreNamedBanglaFirst() {
        assertEquals(mapOf(3L to "\u09ae\u0997", 4L to "Umbrella", 5L to "Cap"), giftNamesOf(served))
    }

    @Test fun noOffersOrAnUnreadableSectionGivesNoNames() {
        assertEquals(emptyMap<Long, String>(), giftNamesOf(null))
        assertEquals(emptyMap<Long, String>(), giftNamesOf("not json"))
        assertEquals(emptyMap<Long, String>(), giftNamesOf("[]"))
    }
}
