package com.aktcl.aron.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** D-GEOCALL-01: the outer limit of a force sale. Pure rule, so the phone and the server cannot disagree on it. */
class ForceSaleLimitTest {
    @Test fun distanceAboveTheLimitExceeds() {
        assertTrue(ForceSaleLimit.exceeds(1000.5, 1000))
        assertTrue(ForceSaleLimit.exceeds(5000.0, 1000))
    }

    @Test fun distanceAtOrBelowTheLimitDoesNot() {
        assertFalse(ForceSaleLimit.exceeds(1000.0, 1000), "exactly at the limit is still allowed")
        assertFalse(ForceSaleLimit.exceeds(120.0, 1000))
    }

    @Test fun noDistanceNeverExceeds() {
        assertFalse(ForceSaleLimit.exceeds(null, 1000), "no fix, a mocked fix or no outlet location: the existing rules judge it")
        assertFalse(ForceSaleLimit.exceeds(Double.NaN, 1000))
        assertFalse(ForceSaleLimit.exceeds(Double.POSITIVE_INFINITY, 1000))
    }

    @Test fun anAbsentOrNonPositiveLimitIsTheDefault() {
        assertEquals(1000, ForceSaleLimit.resolve(null))
        assertEquals(1000, ForceSaleLimit.resolve(0))
        assertEquals(1000, ForceSaleLimit.resolve(-5))
        assertTrue(ForceSaleLimit.exceeds(1200.0, null))
        assertFalse(ForceSaleLimit.exceeds(900.0, null))
    }

    @Test fun aDeliveredLimitIsClampedIntoTheRegistryBounds() {
        assertEquals(ForceSaleLimit.MIN_M, ForceSaleLimit.resolve(10))
        assertEquals(ForceSaleLimit.MAX_M, ForceSaleLimit.resolve(30_000_000))
        assertEquals(2500, ForceSaleLimit.resolve(2500))
    }

    private fun res(v: GeoVerdict, d: Double?) = GeoVerdictResult(v, GeoAction.FORCE_SALE, d)

    @Test fun onlyAMeasuredOutOfRangeOrVagueFixCanBeBeyondTheLimit() {
        assertTrue(ForceSaleLimit.beyond(res(GeoVerdict.OUT_OF_RANGE, 2000.0), 20.0, 1000))
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.OUT_OF_RANGE, 900.0), 20.0, 1000))
        // a vague fix: only the part the accuracy cannot explain counts
        assertTrue(ForceSaleLimit.beyond(res(GeoVerdict.ACCURACY_TOO_LOW, 2500.0), 300.0, 1000))
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.ACCURACY_TOO_LOW, 1200.0), 400.0, 1000))
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.ACCURACY_TOO_LOW, 5000.0), null, 1000), "no accuracy: the fix cannot be trusted either way")
        // the other verdicts never are: mock, no fix and no outlet location keep their own rules
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.MOCKED, null), 5.0, 1000))
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.NO_FIX, null), null, 1000))
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.NO_OUTLET_LOCATION, null), 5.0, 1000))
        assertFalse(ForceSaleLimit.beyond(res(GeoVerdict.IN_RANGE, 50.0), 5.0, 10))
    }

    @Test fun theLimitOfAnOutletIsItsOwnNotTheRadius() {
        // a 100 m radius with the default outer limit: about 400 m is out of range but may still be force-sold, a tighter per-outlet limit refuses it
        val v = GeoVerdicts.verdict(
            FixInput(true, 23.7800, 90.4000, 10.0, false), OutletGeo(true, 23.7800 + 0.0036, 90.4000), 100, 100,
            GeoPolicy(MockPolicy.BLOCK_SALE, NoLocationPolicy.FORCE_SALE_REQUIRED, false, 3, 3),
        )
        assertEquals(GeoVerdict.OUT_OF_RANGE, v.verdict)
        assertEquals(GeoAction.FORCE_SALE, v.action)
        assertFalse(ForceSaleLimit.exceeds(v.distanceM, 1000))
        assertTrue(ForceSaleLimit.exceeds(v.distanceM, 200))
    }
}
