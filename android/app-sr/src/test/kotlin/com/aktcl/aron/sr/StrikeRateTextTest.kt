package com.aktcl.aron.sr

import com.aktcl.aron.feature.memo.domain.KpiStripBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Vendor strike rate (D-OWNER-FOLLOW-APSIS-01): successful calls over Target Outlets, whole percent cut, never visited over planned. */
class StrikeRateTextTest {
    @Test fun thirtyNineOfSeventyPrintsFiftyFiveCut() {
        assertEquals("55%", SrHomeReads.strikeRateText(KpiStripBuilder.strikeRateHundredths(39, 70)))
        assertNull(SrHomeReads.strikeRateText(KpiStripBuilder.strikeRateHundredths(5, 0)))
    }

    @Test fun theHomeStripUsesSoldOutletsAndAZeroSaleIsNotAStrike() {
        val strip = KpiStripBuilder.build(70, 39, 30, emptyMap(), emptyMap(), emptyMap()) { "" }
        assertEquals("42%", SrHomeReads.strikeRateText(strip.strikeRateHundredths))
        val zero = KpiStripBuilder.build(10, 4, 0, emptyMap(), emptyMap(), emptyMap()) { "" }
        assertEquals("0%", SrHomeReads.strikeRateText(zero.strikeRateHundredths))
    }
}
