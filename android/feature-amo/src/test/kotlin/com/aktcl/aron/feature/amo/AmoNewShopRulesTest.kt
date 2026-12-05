package com.aktcl.aron.feature.amo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Item 14 (D-OWNER-FOLLOW-APSIS-01): the AMO new shop is not queued without a Sub-Channel and a Geo Classification. */
class AmoNewShopRulesTest {
    @Test fun newShopWithoutSubChannelOrGeoClassIsNotQueued() {
        assertEquals(setOf(AmoFormError.SUB_CHANNEL, AmoFormError.GEO_CLASS), AmoNewShopRules.missing(null, null))
    }

    @Test fun eachMissingFieldIsNamedOnItsOwn() {
        assertEquals(setOf(AmoFormError.SUB_CHANNEL), AmoNewShopRules.missing(null, "Urban"))
        assertEquals(setOf(AmoFormError.GEO_CLASS), AmoNewShopRules.missing(4L, null))
    }

    @Test fun anUnknownGeoClassCountsAsMissing() {
        assertEquals(setOf(AmoFormError.GEO_CLASS), AmoNewShopRules.missing(4L, "Mountain"))
    }

    // M-17: `cfg.amo.new_shop_classification_required` false makes the two drop-downs optional; the default stays "required"
    @Test fun notRequiredAsksForNothing() {
        assertTrue(AmoNewShopRules.missing(null, null, required = false).isEmpty())
        assertTrue(AmoNewShopRules.missing(4L, "Mountain", required = false).isEmpty())
        assertEquals(setOf(AmoFormError.SUB_CHANNEL, AmoFormError.GEO_CLASS), AmoNewShopRules.missing(null, null, required = true))
    }

    @Test fun bothPickedPasses() {
        assertTrue(AmoNewShopRules.missing(4L, "Urban").isEmpty())
    }
}
