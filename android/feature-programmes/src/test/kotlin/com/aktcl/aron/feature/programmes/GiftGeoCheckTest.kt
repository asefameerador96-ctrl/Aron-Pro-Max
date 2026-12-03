package com.aktcl.aron.feature.programmes

import com.aktcl.aron.rules.FixInput
import com.aktcl.aron.rules.OutletGeo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-SR-DAYFLOW-15: the geofence check of the gift photo, by the shared verdict. Out of range is a warning, never a block. */
class GiftGeoCheckTest {
    private val outlet = OutletGeo(true, 23.7900, 90.4000)
    private fun fix(lat: Double, lng: Double, acc: Double? = 10.0, ok: Boolean = true, mock: Boolean = false) = FixInput(ok, lat, lng, acc, mock)

    @Test fun insideTheRadiusIsInRangeWithTheRoundedDistance() {
        val r = GiftGeoModel.check(fix(23.79005, 90.4000), outlet, 100, 50)
        assertTrue(r is GiftGeoCheck.InRange); assertEquals(6, (r as GiftGeoCheck.InRange).distanceM) // about 5.6 m
    }

    @Test fun outsideTheRadiusIsAWarningWithTheDistance() {
        val r = GiftGeoModel.check(fix(23.7950, 90.4000), outlet, 100, 50)
        assertTrue(r is GiftGeoCheck.OutOfRange); assertEquals(556, (r as GiftGeoCheck.OutOfRange).distanceM)
    }

    @Test fun noPreCheckFixMeansNoLine() = assertNull(GiftGeoModel.check(null, outlet, 100, 50))

    @Test fun whatCannotBeCheckedIsSaidAsUnknownNeverADistance() {
        assertEquals("no fix", GiftGeoCheck.Unknown, GiftGeoModel.check(fix(0.0, 0.0, ok = false), outlet, 100, 50))
        assertEquals("the shop has no stored location", GiftGeoCheck.Unknown, GiftGeoModel.check(fix(23.79, 90.4), OutletGeo(false, 0.0, 0.0), 100, 50))
        assertEquals("too imprecise", GiftGeoCheck.Unknown, GiftGeoModel.check(fix(23.79, 90.4, acc = 500.0), outlet, 100, 50))
        assertEquals("a mocked fix is never reported as in range", GiftGeoCheck.Unknown, GiftGeoModel.check(fix(23.79, 90.4, mock = true), outlet, 100, 50))
    }
}
