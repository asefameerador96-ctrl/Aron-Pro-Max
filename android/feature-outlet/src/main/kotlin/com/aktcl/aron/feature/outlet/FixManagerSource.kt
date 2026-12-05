package com.aktcl.aron.feature.outlet

import com.aktcl.aron.core.geo.FixManager
import com.aktcl.aron.core.geo.FixPurpose
import com.aktcl.aron.core.geo.TakenFix

/**
 * The real [LocationFixSource]: one on-demand balanced-power fix from android-geo-dpc's [FixManager] (N-021), mapped
 * field by field. [cycle] enables fix reuse inside one outlet-list cycle; a refresh (count above 0) never reuses.
 */
class FixManagerSource(private val manager: FixManager, private val cycle: (purpose: String) -> String? = { null }) : LocationFixSource {
    override suspend fun readFix(purpose: String, refreshCount: Int): FixReading {
        // never throws for a purpose string it does not know (a capture's MEDIA purpose reached here once and killed the app): a failed reading the screen already handles
        val p = fixPurposeFor(purpose) ?: return FixReading(status = "provider_unavailable", lat = null, lng = null, accuracyM = null, isMock = false)
        return manager.take(p, cycle(purpose), refreshCount).toReading()
    }
}

/**
 * The location-fix purpose (contract `FixPurpose`) for a capture's purpose string. Most captures use the fix purpose as their own name; the call
 * photo's media purpose `outlet_call` is not a fix purpose, its fix is the visit's (`visit_open`). Null for a string that is neither.
 */
fun fixPurposeFor(purpose: String): FixPurpose? =
    FixPurpose.entries.firstOrNull { it.wire == (if (purpose == "outlet_call") "visit_open" else purpose) }

internal fun TakenFix.toReading() = FixReading(
    status = fixStatus.wire, lat = lat, lng = lng, accuracyM = accuracyM,
    // A HARD spoof signal (selected mock app, test provider) counts as a mocked fix everywhere a fix is refused (D-OWNER-MDM-02);
    // the exact codes, including the plain mock flag, are in `signals`.
    isMock = isMock || hardSpoof, signals = signals, provider = provider.wire,
    fixTime = fixTime, fixElapsedRealtimeMs = fixElapsedRealtimeMs, fixAgeMs = fixAgeMs, timeToFixMs = timeToFixMs,
    requestPriority = requestPriority.wire, reused = reused, gnssJson = gnssJson,
    deviceOwner = device.deviceOwner, devOptionsEnabled = device.devOptionsEnabled, adbEnabled = device.adbEnabled,
    autoTimeEnabled = device.autoTimeEnabled, mockAppPresent = device.mockAppPresent, integrityRef = device.integrityRef,
)
