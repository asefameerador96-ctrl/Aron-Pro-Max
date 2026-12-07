package com.aktcl.aron.feature.outlet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.aktcl.aron.core.ui.AronInfoDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.ui.AronTextButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronPrimaryButton

object CallPhotoTags {
    const val CONTINUE = "call_photo_continue"
    const val SKIP = "call_photo_skip"
}

/** The one code a reasoned skip carries until the contract defines the list (owner Q8: "yes, with a reasoned skip"; D-SR-MAN-S4-07). */
const val CALL_PHOTO_SKIP_CAMERA = "camera_unavailable"

/**
 * The outlet photo at call start (SR manual s8 / 20, D-SR-MAN-S4-07): shown after হ্যাঁ, inside the geofence. The shutter takes the photo and
 * the fix together ([GeoPhotoBlock], one retake); the call continues once both exist. The camera never blocks the sale: [onSkip] lets the
 * rep go on without a photo. TRAIN 1 records NOTHING about the skip or the photo against the visit (no contract field yet): the step is off
 * in production (`SrSaleKit.callPhotoRequired = false`). TRAIN 2 must persist the photo UUID once per visit, record the skip with a mandatory
 * reason ([CALL_PHOTO_SKIP_CAMERA] is the first code), and link the media record to the visit.
 */
@Composable
fun CallPhotoStep(state: GeoPhotoState, onShutter: () -> Unit, onContinue: () -> Unit, onSkip: (() -> Unit)?, modifier: Modifier = Modifier, onCancel: (() -> Unit)? = null) {
    val look = LocalAronLook.current
    // Apsis 20: after হ্যাঁ the camera opens at once, with no explainer page and no skip link ([onSkip] stays in the signature for the AMO and old callers and is not shown).
    var opened by rememberSaveable { mutableStateOf(false) }
    var sawBusy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!opened) { opened = true; onShutter() } }
    LaunchedEffect(state.busy) { if (state.busy) sawBusy = true }
    LaunchedEffect(state.complete) { if (state.complete) onContinue() }
    Box(modifier.fillMaxSize().background(look.page), contentAlignment = Alignment.Center) {
        if (state.busy || !sawBusy) CircularProgressIndicator(color = look.purple)
    }
    // the camera was refused or closed with no photo: a plain dialog, and the rep is still on the call screen to try again
    if (sawBusy && !state.busy && !state.complete) {
        AronInfoDialog(stringResource(R.string.out_call_photo_title), stringResource(R.string.out_call_photo_failed), stringResource(if (onCancel != null) R.string.out_call_photo_ok else R.string.out_call_photo_retry), onDismiss = { if (onCancel != null) onCancel() else onShutter() })
    }
}
