package com.aktcl.aron.feature.programmes

import com.aktcl.aron.rules.FixInput
import com.aktcl.aron.rules.GeoAction
import com.aktcl.aron.rules.GeoPolicy
import com.aktcl.aron.rules.GeoVerdict
import com.aktcl.aron.rules.GeoVerdicts
import com.aktcl.aron.rules.MockPolicy
import com.aktcl.aron.rules.NoLocationPolicy
import com.aktcl.aron.rules.OutletGeo

/** What the gift photo page says about the shop's geofence before the camera opens (vendor "checking geofencing", D-SR-DAYFLOW-15). */
sealed interface GiftGeoCheck {
    /** The phone is inside the shop's radius; [distanceM] is the haversine distance, rounded. */
    data class InRange(val distanceM: Int) : GiftGeoCheck

    /** The phone is outside the radius: a WARNING only, the photo is still taken and saved (the vendor's outside-the-fence behaviour is not stated, so it is flagged, never blocked). */
    data class OutOfRange(val distanceM: Int) : GiftGeoCheck

    /** No verdict could be made (no usable fix, the shop has no stored location, the fix is too imprecise or mocked): said as such, never a made-up distance. */
    data object Unknown : GiftGeoCheck
}

/** The geofence check of the gift photo, by the SAME verdict function as the call screen ([GeoVerdicts.verdict], the shared rule). */
object GiftGeoModel {
    /** Not a policy of the gift photo: mocked and no-location only decide what is SAID here; the Submit rule for a mocked final fix stays with the capture (`geoMocked`). */
    private val NEUTRAL = GeoPolicy(MockPolicy.SILENT_FLAG, NoLocationPolicy.ALLOW_UNVALIDATED, accuracyTolerant = false, refreshCount = 0, refreshMax = 0)

    /** [fix] null = no pre-check fix was read (no line is shown). */
    fun check(fix: FixInput?, outlet: OutletGeo, radiusM: Int, maxAccuracyM: Int): GiftGeoCheck? {
        if (fix == null) return null
        val r = GeoVerdicts.verdict(fix, outlet, radiusM, maxAccuracyM, NEUTRAL)
        val d = r.distanceM?.let { Math.round(it).toInt() }
        return when {
            r.verdict == GeoVerdict.IN_RANGE && d != null -> GiftGeoCheck.InRange(d)
            r.verdict == GeoVerdict.OUT_OF_RANGE && d != null && r.action == GeoAction.FORCE_SALE -> GiftGeoCheck.OutOfRange(d)
            else -> GiftGeoCheck.Unknown
        }
    }
}
