package com.aktcl.aron.sr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-OWNER-FOLLOW-APSIS-01: the Points button of the Sales screen follows the loyalty tile flag. */
class SrProgrammeNavTest {
    @Test fun pointsButtonShowsOnlyWithTheLoyaltyTile() {
        assertTrue(SrProgrammeNav.pointsButton(setOf("astha", "loyalty_point")))
        assertFalse(SrProgrammeNav.pointsButton(setOf("astha")))
        assertFalse(SrProgrammeNav.pointsButton(emptySet()))
    }
}
