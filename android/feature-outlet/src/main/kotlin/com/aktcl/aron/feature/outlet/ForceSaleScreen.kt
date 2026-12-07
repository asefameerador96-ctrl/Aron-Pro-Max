package com.aktcl.aron.feature.outlet

import com.aktcl.aron.core.ui.aron.AronPrimaryButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.localizedNumber

object ForceSaleTags {
    const val TILE_DELETE = "fs_tile_delete"
    const val TILE_RETAKE = "fs_tile_retake"
    const val CONFIRM = "fs_confirm"
    const val PHOTO = "fs_photo"
    const val GEO = "fs_geo"
    fun reason(r: ForceReason) = "fs_reason_${r.code}"
}

/**
 * The GEO and photo block shared by Force Sale and the outlet-request forms (F-SR-079): a card with the camera well, the
 * "GEO captured ± n m" line, the photo line, the mock warning and the shutter (secondary; one retake).
 */
@Composable
fun GeoPhotoBlock(
    state: GeoPhotoState, onShutter: () -> Unit, modifier: Modifier = Modifier, note: String? = null,
    @androidx.annotation.StringRes takeLabel: Int = R.string.out_take_photo,
    /**
     * The SR's outlet forms (manual 42 and 44), where the vendor shows the wide gradient button and nothing else before a
     * capture. The card, the badge and the explaining note appear only once there IS something to report — a stored fix, an
     * attached photo or a mocked one — so the empty form reads exactly as the rep knows it and no warning is ever silent.
     */
    vendor: Boolean = false,
    /**
     * The vendor's Astha and Campaign photo tile (manual 57, 58): a square camera tile; once a photo exists its thumbnail with a round trash icon
     * at the top right ([onDelete]) and a round retake icon at the bottom right. No card, no GEO line, no button; a mocked fix still gets its warning.
     */
    giftTile: Boolean = false,
    onDelete: (() -> Unit)? = null,
) {
    val look = LocalAronLook.current
    // SR look (Apsis shots 57, 58): once a photo exists the block is the thumbnail with a delete and a retake circle, in every SR form; AMO and TSO keep the card
    val srThumb = com.aktcl.aron.core.ui.LocalSrManualLook.current && state.photo != null
    if (giftTile || srThumb) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            GiftPhotoTile(state, onShutter, onDelete, canRetake = giftTile || state.retakesLeft > 0)
            if (state.geoMocked) FormNotice(stringResource(R.string.out_mocked_warn), kind = BannerKind.Error)
        }
        return
    }
    if (vendor && state.photo == null && state.accuracyMeters == null && !state.geoMocked) {
        // reverse = the manual's purple-at-the-left to crimson-at-the-right ramp (#4A1C99 to #A73964), the GEO button's own direction
        AronPrimaryButton(
            stringResource(takeLabel), onShutter,
            modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 12.dp).testTag(ForceSaleTags.PHOTO), enabled = !state.busy, reverse = true, // Apsis 42: inset 7 dp, 40 dp under the card
        )
        return
    }
    FormCard(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                Box(
                    Modifier.size(AronTokens.Size.Well).clip(CircleShape).background(look.purple),
                    contentAlignment = Alignment.Center,
                ) { Icon(if (state.photo != null) AronIcons.CheckCircle else AronIcons.Camera, contentDescription = null, tint = Color.White, modifier = Modifier.size(AronTokens.Size.Icon)) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                    Text(
                        state.accuracyMeters?.let { stringResource(R.string.out_geo_captured, localizedNumber(it.toLong())) } ?: stringResource(R.string.out_geo_missing),
                        Modifier.testTag(ForceSaleTags.GEO), style = MaterialTheme.typography.titleSmall, color = look.ink,
                    )
                    if (state.photo != null) Text(stringResource(R.string.out_photo_attached), style = MaterialTheme.typography.bodySmall, color = look.purple)
                    if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = look.inkMuted)
                }
            }
            if (state.geoMocked) FormNotice(stringResource(R.string.out_mocked_warn), kind = BannerKind.Error)
            val canShoot = !state.busy && (state.photo == null || state.retakesLeft > 0)
            AronPrimaryButton(
                stringResource(if (state.photo == null) takeLabel else R.string.out_retake_photo), onShutter,
                Modifier.fillMaxWidth().testTag(ForceSaleTags.PHOTO), enabled = canShoot,
            )
        }
    }
}

/**
 * Force Sale (F-SR-018, screens-sr s6): the question, the two reason radio rows (one required), the note, the shop photo
 * with its fix, the validation lines, and the sticky primary in the bar. Renders its own bar.
 */
@Composable
fun ForceSaleContent(
    selected: ForceReason?,
    capture: GeoPhotoState,
    missing: Set<ForceSaleMissing>,
    noOutletLocation: Boolean,
    onReason: (ForceReason) -> Unit,
    onShutter: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    /** The SR's page of the manual (31): before a reason is chosen only the warning, the question and the two reason buttons show; the photo and the bar follow the tap. */
    manual: Boolean = false,
    /** The SR (Apsis 31): the dropdown, letter bar and Sale History / Points stay above the question. */
    srHeader: SrOutletHeader? = null,
) {
    val look = LocalAronLook.current
    if (manual && selected == null && !noOutletLocation) {
        Column(
            modifier.fillMaxSize().background(look.page).verticalScroll(rememberScrollState()).padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.L),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
        ) {
            if (srHeader != null) SrOutletHeaderView(srHeader)
            Icon(AronIcons.Warning, contentDescription = null, tint = look.red, modifier = Modifier.size(40.dp))
            Text(stringResource(R.string.out_force_reason), color = com.aktcl.aron.core.ui.LocalAronColors.current.accentOnContainer, fontSize = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = AronTokens.Space.S))
            listOf(ForceReason.INTERNET_PROBLEM to R.string.out_reason_internet_problem, ForceReason.LOCATION_CHANGE to R.string.out_reason_location_change).forEach { (r, label) ->
                AronPrimaryButton(stringResource(label), { onReason(r) }, Modifier.fillMaxWidth().testTag(ForceSaleTags.reason(r)), reverse = true) // Apsis 31: purple to pink
            }
            if (ForceSaleMissing.REASON in missing) FormError(stringResource(R.string.out_err_reason))
        }
        return
    }
    Column(modifier.fillMaxSize().background(look.page)) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.S),
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                Icon(AronIcons.Warning, contentDescription = null, tint = look.red, modifier = Modifier.size(AronTokens.Size.Icon))
                Text(stringResource(R.string.out_force_title), style = MaterialTheme.typography.titleLarge, color = look.purple)
            }
            if (!noOutletLocation) {
                Text(stringResource(R.string.out_force_reason), style = MaterialTheme.typography.bodyLarge, color = look.ink)
                listOf(ForceReason.INTERNET_PROBLEM to R.string.out_reason_internet_problem, ForceReason.LOCATION_CHANGE to R.string.out_reason_location_change).forEach { (r, label) ->
                    FormRadio(stringResource(label), selected == r, { onReason(r) }, Modifier.testTag(ForceSaleTags.reason(r)))
                }
            } else {
                FormNotice(stringResource(R.string.out_no_outlet_location), kind = BannerKind.Warning)
            }
            GeoPhotoBlock(capture, onShutter, note = stringResource(R.string.out_force_note))
            if (ForceSaleMissing.REASON in missing) FormError(stringResource(R.string.out_err_reason))
            if (ForceSaleMissing.PHOTO in missing) FormError(stringResource(R.string.out_err_photo))
            if (ForceSaleMissing.LOCATION_PERMISSION in missing) FormError(stringResource(R.string.out_err_permission))
        }
        FormBar(BarAction(stringResource(R.string.out_force_confirm), onConfirm, ForceSaleTags.CONFIRM, icon = AronIcons.ArrowForward))
    }
}

/** The square photo tile of the vendor's gift screens: the camera before the shot, the thumbnail with the trash and retake circles after it. */
@Composable
private fun GiftPhotoTile(state: GeoPhotoState, onShutter: () -> Unit, onDelete: (() -> Unit)?, canRetake: Boolean = true) {
    val look = LocalAronLook.current
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    val thumb = androidx.compose.runtime.remember(state.photo?.thumbnailPath) {
        state.photo?.thumbnailPath?.let { p -> runCatching { android.graphics.BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull() }
    }
    Box(
        Modifier.size(160.dp).clip(shape).background(Color(0xFFEFEFEF)).border(1.dp, Color(0xFFBDBDBD), shape)
            .then(if (state.photo == null) Modifier.testTag(ForceSaleTags.PHOTO).clickable(enabled = !state.busy, role = Role.Button, onClick = onShutter) else Modifier),
    ) {
        if (state.photo == null) {
            // the vendor's empty tile: a grey camera over the English words "Capture Photo" (manual 58)
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(AronIcons.Camera, contentDescription = null, tint = Color(0xFF666666), modifier = Modifier.size(44.dp))
                Text(stringResource(R.string.out_capture_photo), color = Color(0xFF777777), fontSize = 14.sp, textAlign = TextAlign.Center)
            }
        } else {
            if (thumb != null) Image(thumb, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(AronIcons.CheckCircle, contentDescription = null, tint = look.purple, modifier = Modifier.align(Alignment.Center).size(48.dp))
            if (onDelete != null) Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(40.dp).clip(CircleShape).background(Color.White)
                    .testTag(ForceSaleTags.TILE_DELETE).clickable(enabled = !state.busy, role = Role.Button, onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) { Icon(AronIcons.Delete, contentDescription = stringResource(R.string.out_delete_photo), tint = look.red, modifier = Modifier.size(22.dp)) }
            if (canRetake) Box(
                Modifier.align(Alignment.BottomEnd).padding(6.dp).size(40.dp).clip(CircleShape).background(Color.White)
                    .testTag(ForceSaleTags.TILE_RETAKE).clickable(enabled = !state.busy, role = Role.Button, onClick = onShutter),
                contentAlignment = Alignment.Center,
            ) { Icon(AronIcons.Refresh, contentDescription = stringResource(R.string.out_retake_photo), tint = look.red, modifier = Modifier.size(22.dp)) }
        }
    }
}
