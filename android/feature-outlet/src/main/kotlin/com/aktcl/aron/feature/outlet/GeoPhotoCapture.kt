package com.aktcl.aron.feature.outlet

import com.aktcl.aron.core.common.ClientIds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The camera and compression pipeline of F-SYS-030 (android-core); this lane only calls it. */
interface PhotoPipeline {
    /** Captures one photo, compresses it and queues its media record; returns the stored photo, or null when cancelled. */
    suspend fun captureAndCompress(photoUuid: String): CapturedPhoto?

    /** Removes a photo that was replaced by a retake, with its queued media record, so it is never uploaded. */
    suspend fun discard(photoUuid: String)
}

data class CapturedPhoto(val photoUuid: String, val thumbnailPath: String, val sizeBytes: Long)

data class GeoPhotoState(
    val photo: CapturedPhoto? = null,
    val fix: FixReading? = null,
    /** The 'GEO captured +/- n m' line, with n the rounded accuracy; null until a fix is stored. */
    val accuracyMeters: Int? = null,
    val retakesLeft: Int = 1,
    val busy: Boolean = false,
    /** D-SR-DAYFLOW-15: the fix read BEFORE the camera opened (a capture made with `preCheck`), the one the geofence check of the gift photo is run on; null otherwise. Never stored with the photo: the photo carries [fix]. */
    val preFix: FixReading? = null,
) {
    val complete: Boolean get() = photo != null && fix != null && fix.isOk
    val geoMocked: Boolean get() = fix?.isMock == true
}

/**
 * GEO and photo capture component (F-SR-079), shared by Force Sale, new shop, info change and the other outlet requests:
 * one fix at the shutter with its mock flag, the thumbnail, one retake, and a compressed photo. Offline by construction.
 */
class GeoPhotoCapture(
    private val fixes: LocationFixSource,
    private val photos: PhotoPipeline,
    private val purpose: String,
    private val maxRetakes: Int = 1,
    private val newUuid: () -> String = ClientIds::newUuid,
    /** D-SR-DAYFLOW-15 (vendor "checking geofencing"): read one fix BEFORE the camera opens on the first shutter, so the geofence verdict is on the page before the photo is taken. A retake does not read again. */
    private val preCheck: Boolean = false,
) {
    private val ui = MutableStateFlow(GeoPhotoState(retakesLeft = maxRetakes))
    val state: StateFlow<GeoPhotoState> = ui.asStateFlow()

    /**
     * The vendor's trash icon on the gift photo (manual 57): drops the photo and its fix and goes back to the empty camera tile. The
     * fix read before the camera ([GeoPhotoState.preFix]) stays; a new photo is a first shot again, so the retake is whole again.
     */
    suspend fun delete() {
        val cur = ui.value
        if (cur.busy || cur.photo == null) return
        photos.discard(cur.photo.photoUuid)
        ui.value = GeoPhotoState(retakesLeft = maxRetakes, preFix = cur.preFix)
    }

    /** The first shutter press, or a retake (which consumes the single retake and replaces both photo and fix). */
    suspend fun shutter(): GeoPhotoState {
        val cur = ui.value
        if (cur.busy) return cur
        val isRetake = cur.photo != null
        if (isRetake && cur.retakesLeft <= 0) return cur
        ui.value = cur.copy(busy = true)
        try {
            val pre = if (preCheck && !isRetake && cur.preFix == null) fixes.readFix(purpose) else cur.preFix
            if (pre !== cur.preFix) ui.value = ui.value.copy(preFix = pre)
            val photo = photos.captureAndCompress(newUuid())
            // The fix is read at the shutter, after the camera closes, so it is the freshest the photo can carry.
            val fix = if (photo == null) null else fixes.readFix(purpose)
            ui.value = if (photo == null || fix == null) {
                cur.copy(busy = false, preFix = pre) // cancelled: keep what was there, keep the retake
            } else if (isRetake && !fix.isOk && cur.fix?.isOk == true) {
                photos.discard(photo.photoUuid) // a retake whose fix failed must not replace a good capture
                cur.copy(busy = false, preFix = pre)
            } else {
                cur.photo?.let { photos.discard(it.photoUuid) }
                GeoPhotoState(
                    photo = photo, fix = fix, accuracyMeters = if (fix.isOk) fix.accuracyM?.let { Math.round(it).toInt() } else null,
                    retakesLeft = if (isRetake) cur.retakesLeft - 1 else cur.retakesLeft, busy = false, preFix = pre,
                )
            }
        } catch (t: Throwable) {
            ui.value = ui.value.copy(busy = false)
            throw t
        }
        return ui.value
    }
}
