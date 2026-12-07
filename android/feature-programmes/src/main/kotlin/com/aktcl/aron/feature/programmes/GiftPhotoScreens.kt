package com.aktcl.aron.feature.programmes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronDropdown
import com.aktcl.aron.core.ui.aron.AronSolidButton
import com.aktcl.aron.core.ui.aron.AronTile
import com.aktcl.aron.core.ui.aron.LetterFilterBar
import com.aktcl.aron.core.ui.aron.RetailerPicker
import com.aktcl.aron.core.ui.aron.SolidTone
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.UiLocale
import kotlinx.coroutines.launch
import com.aktcl.aron.core.ui.R as CoreR

/** The vendor's white card with a soft shadow (manual 57, 58). */
private fun Modifier.giftCard(): Modifier = this.fillMaxWidth().shadow(2.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(androidx.compose.ui.graphics.Color.White).padding(12.dp)

/** The ONE full-width red Submit pinned at the bottom of the screen (manual 57, 58), on a white strip under the scrolling page. */
@Composable
private fun SubmitBar(onClick: () -> Unit, enabled: Boolean, tag: String) {
    val look = LocalAronLook.current
    Box(Modifier.fillMaxWidth().background(look.card).padding(horizontal = 12.dp, vertical = 10.dp)) {
        AronSolidButton(stringResource(R.string.pg_photo_submit), onClick, Modifier.fillMaxWidth().testTag(tag), tone = SolidTone.Red, enabled = enabled)
    }
}

object PhotoTags {
    const val QUARTER_UNKNOWN = "photo_quarter_unknown"
    const val MENU_ASTHA = "photo_menu_astha"
    const val MENU_CAMPAIGN = "photo_menu_campaign"
    const val PICKER = "photo_picker"
    const val NEED_GIFT = "photo_need_gift"
    const val CAPTURED = "photo_captured"
    const val SUBMIT = "photo_submit"
    const val CHECKING = "photo_checking"
    const val GEO_CHECK = "photo_geo_check"
    const val FAILED = "photo_failed"
    const val SAVED_OK = "photo_saved_ok"
    const val EMPTY = "photo_empty"
}

/** The photo capture menu (manual 56): Astha and Campaign. [onCampaign] null hides the campaign tile (no campaign programme). */
@Composable
fun PhotoMenuScreen(onAstha: () -> Unit, onCampaign: (() -> Unit)?, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Box(modifier.fillMaxSize().background(look.page).padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            AronTile(stringResource(R.string.pg_photo_astha), painterResource(CoreR.drawable.aron_art_astha), onAstha, Modifier.weight(1f).height(MenuTileHeight).testTag(PhotoTags.MENU_ASTHA), menu = true, labelColor = look.tileLabelOutlet, iconSize = 52.dp)
            if (onCampaign != null) AronTile(stringResource(R.string.pg_photo_campaign), painterResource(CoreR.drawable.aron_art_hands_line), onCampaign, Modifier.weight(1f).height(MenuTileHeight).testTag(PhotoTags.MENU_CAMPAIGN), menu = true, labelColor = look.tileLabelOutlet, iconSize = 52.dp)
            else Box(Modifier.weight(1f))
        }
    }
}

/**
 * The Astha gift photo (manual 57): the outlet, the gift it chose, the camera block ([photoBlock], the shared GEO and photo capture with one retake,
 * drawn by the host), Submit. "Saved" means saved on this phone and queued: the photo uploads compressed, on Wi-Fi first. A photo that already exists
 * (the server's flag, a locked choice, or this phone's own record) shows "already captured" and no camera. [selected] is held by the host so it can
 * give each outlet its own capture. [checking] shows the geofence check while the fix is read.
 */
@Composable
fun GiftPhotoScreen(
    shops: List<ShopInfo>, data: GiftChoiceData?, quarter: String, local: List<LocalGiftPhoto>, locale: UiLocale, selected: Long?, onSelect: (Long) -> Unit,
    photoBlock: @Composable (outletId: Long) -> Unit, canSubmit: Boolean, checking: Boolean, onSubmit: suspend (outletId: Long, giftId: Long, assignmentId: Long) -> SaveOutcome,
    modifier: Modifier = Modifier,
    /** D-SR-DAYFLOW-15: the geofence verdict read BEFORE the camera opened (null: none yet, no line). Out of range is a warning, never a block. */
    geoCheck: GiftGeoCheck? = null,
) {
    val look = LocalAronLook.current
    var letter by rememberSaveable { mutableStateOf("") }
    var saved by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val chosen = shops.firstOrNull { it.outletId == selected }
    val status = if (data != null && chosen != null) GiftPhotoModel.statusOf(data, chosen.outletId, quarter, local) else null
    val ready = status as? PhotoStatus.Ready
    Column(modifier.fillMaxSize().background(look.page)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (data == null || shops.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 80.dp).testTag(PhotoTags.EMPTY), contentAlignment = Alignment.Center) {
                    Text(stringResource(if (data == null) R.string.pg_no_programme else R.string.pg_no_shops), style = TextStyle(fontSize = 18.sp, color = look.ink, textAlign = TextAlign.Center))
                }
                return@Column
            }
            // no known quarter start month (config absent): no quarter is guessed, saves are refused by the host; say so
            if (quarter.isEmpty()) Text(stringResource(R.string.pg_gift_quarter_unknown), Modifier.testTag(PhotoTags.QUARTER_UNKNOWN), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium))
            val all = stringResource(R.string.pg_all)
            val letters = listOf(all) + shops.map { it.chip }.filter { it.isNotBlank() }.distinct().sorted()
            val shownLetter = letter.ifEmpty { all }
            val shown = if (shownLetter == all) shops else shops.filter { it.chip == shownLetter }
            RetailerPicker(chosen, shown, { it.nameLine }, stringResource(R.string.pg_loyalty_pick_outlet), { onSelect(it.outletId); failed = null }, Modifier.fillMaxWidth().testTag(PhotoTags.PICKER), softCorners = true)
            LetterFilterBar(letters, shownLetter, { letter = if (it == all) "" else it })
            if (chosen == null || status == null) return@Column
            fun giftName(id: Long) = data.gifts.firstOrNull { it.id == id }?.name(locale) ?: "#$id"
            when (status) {
                PhotoStatus.NoGift -> Text(stringResource(R.string.pg_photo_need_gift), Modifier.testTag(PhotoTags.NEED_GIFT), style = TextStyle(fontSize = 16.sp, color = look.ink))
                is PhotoStatus.Locked -> Text(stringResource(R.string.pg_photo_locked, giftName(status.giftId)), Modifier.testTag(PhotoTags.CAPTURED), style = TextStyle(fontSize = 16.sp, color = look.purple, fontWeight = FontWeight.Medium))
                is PhotoStatus.Captured -> Text(stringResource(if (status.onThisPhone) R.string.pg_photo_on_phone else R.string.pg_photo_already, giftName(status.giftId)), Modifier.testTag(PhotoTags.CAPTURED), style = TextStyle(fontSize = 16.sp, color = look.purple, fontWeight = FontWeight.Medium))
                is PhotoStatus.Ready -> {
                    // manual 57: the gift name in red, then the "Gift Distribute Image" caption, then the camera tile
                    Column(Modifier.giftCard(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(giftName(status.giftId), style = TextStyle(fontSize = 17.sp, color = look.red, fontWeight = FontWeight.Bold))
                        Text(stringResource(R.string.pg_gift_distribute_image), style = TextStyle(fontSize = 15.sp, color = look.ink, fontWeight = FontWeight.Bold))
                        photoBlock(chosen.outletId)
                    }
                    if (checking) Text(stringResource(R.string.pg_photo_checking), Modifier.testTag(PhotoTags.CHECKING), style = TextStyle(fontSize = 14.sp, color = look.inkMuted))
                    when (geoCheck) {
                        is GiftGeoCheck.InRange -> Text(stringResource(R.string.pg_photo_geo_in, Formats.integer(geoCheck.distanceM.toLong(), locale)), Modifier.testTag(PhotoTags.GEO_CHECK), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium))
                        is GiftGeoCheck.OutOfRange -> Text(stringResource(R.string.pg_photo_geo_out, Formats.integer(geoCheck.distanceM.toLong(), locale)), Modifier.testTag(PhotoTags.GEO_CHECK), style = TextStyle(fontSize = 14.sp, color = look.red, fontWeight = FontWeight.Medium))
                        GiftGeoCheck.Unknown -> Text(stringResource(R.string.pg_photo_geo_unknown), Modifier.testTag(PhotoTags.GEO_CHECK), style = TextStyle(fontSize = 14.sp, color = look.inkMuted))
                        null -> Unit
                    }
                }
            }
            failed?.let { f ->
                Text(stringResource(when (f) { "DAY_SUBMITTED" -> R.string.pg_day_submitted; "CHECK_IN_FIRST" -> R.string.pg_check_in_first; else -> R.string.pg_photo_failed }), Modifier.testTag(PhotoTags.FAILED), style = TextStyle(fontSize = 14.sp, color = look.red))
            }
        }
        if (ready != null && chosen != null) {
            SubmitBar({
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val out = onSubmit(chosen.outletId, ready.giftId, ready.assignmentId)
                            if (out == SaveOutcome.SAVED || out == SaveOutcome.ALREADY_SAVED) { saved = true; failed = null } else failed = out.name
                        } finally { busy = false }
                    }
                }
            }, canSubmit && !busy, PhotoTags.SUBMIT)
        }
        if (saved && com.aktcl.aron.core.ui.LocalSrManualLook.current) com.aktcl.aron.core.ui.AronManualDialog(com.aktcl.aron.core.ui.ManualDialogKind.Success, stringResource(R.string.pg_photo_saved_done), null, stringResource(R.string.pg_ok), { saved = false })
        else if (saved) {
            AlertDialog(
                onDismissRequest = { saved = false },
                icon = { androidx.compose.material3.Icon(com.aktcl.aron.core.ui.AronIcons.CheckCircle, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF4CAF50), modifier = Modifier.size(40.dp)) },
                title = { Text(stringResource(R.string.pg_photo_saved_done), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = TextStyle(fontSize = 17.sp, color = look.purple, fontWeight = FontWeight.Bold)) },
                confirmButton = { AronSolidButton(stringResource(R.string.pg_ok), { saved = false }, Modifier.testTag(PhotoTags.SAVED_OK)) },
            )
        }
    }
}

object CampaignTags {
    const val PICKER = "campaign_picker"
    const val CAMPAIGN = "campaign_dropdown"
    const val EMPTY = "campaign_empty"
    const val SUBMIT = "campaign_submit"
    const val FAILED = "campaign_failed"
    const val SAVED_OK = "campaign_saved_ok"
    fun group(redemptionUuid: String, giftId: Long) = "campaign_group_${redemptionUuid}_$giftId"
}

/**
 * Campaign gift photo (manual 58, Gift Verify): the outlets with redeemed campaign gifts that still wait for photos, and for each redeemed gift one camera slot per
 * UNIT still without a photo ([CampaignGroup.openUnits]). The host draws each slot ([slot]: the shared GEO and photo capture with one retake). Submit of a gift is enabled only
 * when EVERY open slot of it has a complete capture ([canSubmit]), and writes one `gift_photo` record per unit (the host does the saving, [onSubmit]). Offline end to end; the photos upload
 * compressed, on Wi-Fi first.
 */
@Composable
fun CampaignPhotoScreen(
    shops: List<ShopInfo>, groups: List<CampaignGroup>, gifts: List<LoyaltyGift>, locale: UiLocale, selected: Long?, onSelect: (Long) -> Unit,
    slot: @Composable (group: CampaignGroup, unitNo: Int) -> Unit, canSubmit: (CampaignGroup) -> Boolean, onSubmit: suspend (CampaignGroup) -> SaveOutcome, modifier: Modifier = Modifier,
    /** The programmes of the bundle: a redeemed gift's programme names the campaign in the dropdown (manual 58). Empty: one entry with the generic campaign label. */
    programmes: List<LoyaltyProgramme> = emptyList(),
) {
    val look = LocalAronLook.current
    var saved by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf<String?>(null) }
    var letter by rememberSaveable { mutableStateOf("") }
    var campaign by rememberSaveable { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val withGroups = shops.filter { s -> groups.any { it.outletId == s.outletId } }
    val chosen = withGroups.firstOrNull { it.outletId == selected }
    // the campaign of a redeemed gift is its gift's programme (-1: the gift is not in the bundle)
    fun campaignOf(g: CampaignGroup): Long = gifts.firstOrNull { it.id == g.giftId }?.programmeId ?: -1L
    val outletGroups = if (chosen == null) emptyList() else groups.filter { it.outletId == chosen.outletId }
    val campaigns = outletGroups.map { campaignOf(it) }.distinct()
    val activeCampaign = campaigns.firstOrNull { it == campaign } ?: campaigns.firstOrNull()
    val shownGroups = outletGroups.filter { campaignOf(it) == activeCampaign }
    val readyGroups = shownGroups.filter { canSubmit(it) }
    Column(modifier.fillMaxSize().background(look.page)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (withGroups.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 80.dp).testTag(CampaignTags.EMPTY), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.pg_campaign_none), style = TextStyle(fontSize = 18.sp, color = look.ink, textAlign = TextAlign.Center))
                }
                return@Column
            }
            val all = stringResource(R.string.pg_all)
            val letters = listOf(all) + withGroups.map { it.chip }.filter { it.isNotBlank() }.distinct().sorted()
            val shownLetter = letter.ifEmpty { all }
            val shown = if (shownLetter == all) withGroups else withGroups.filter { it.chip == shownLetter }
            RetailerPicker(chosen, shown, { it.nameLine }, stringResource(R.string.pg_loyalty_pick_outlet), { onSelect(it.outletId); failed = null; campaign = null }, Modifier.fillMaxWidth().testTag(CampaignTags.PICKER), softCorners = true)
            LetterFilterBar(letters, shownLetter, { letter = if (it == all) "" else it })
            if (chosen == null || activeCampaign == null) return@Column
            fun giftName(id: Long) = gifts.firstOrNull { it.id == id }?.name(locale) ?: "#$id"
            val generic = stringResource(R.string.pg_photo_campaign)
            fun campaignLabel(id: Long): String {
                val p = programmes.firstOrNull { it.id == id } ?: return generic
                val name = if (locale == UiLocale.BN) p.nameBn?.takeIf { it.isNotBlank() } ?: p.nameEn else p.nameEn
                return p.periodLabel?.takeIf { it.isNotBlank() }?.let { "$name ($it)" } ?: name
            }
            AronDropdown(campaigns, activeCampaign, { campaign = it }, { campaignLabel(it) }, Modifier.fillMaxWidth().testTag(CampaignTags.CAMPAIGN), plain = true)
            shownGroups.forEach { g ->
                Column(Modifier.testTag(CampaignTags.group(g.redemptionUuid, g.giftId)).giftCard(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(giftName(g.giftId), style = TextStyle(fontSize = 17.sp, color = look.red, fontWeight = FontWeight.Bold))
                    Text(stringResource(R.string.pg_gift_distribute_image), style = TextStyle(fontSize = 15.sp, color = look.ink, fontWeight = FontWeight.Bold))
                    g.openUnits.forEach { u -> slot(g, u) }
                }
            }
            failed?.let { f ->
                Text(stringResource(when (f) { "DAY_SUBMITTED" -> R.string.pg_day_submitted; "CHECK_IN_FIRST" -> R.string.pg_check_in_first; else -> R.string.pg_photo_failed }), Modifier.testTag(CampaignTags.FAILED), style = TextStyle(fontSize = 14.sp, color = look.red))
            }
        }
        if (shownGroups.isNotEmpty()) {
            // one Submit for the cards shown: it saves every card whose open slots all have a complete capture (the per-gift gate), in order, and stops at the first refusal
            SubmitBar({
                if (!busy) {
                    busy = true
                    val toSave = readyGroups
                    scope.launch {
                        try {
                            var result = SaveOutcome.SAVED
                            for (g in toSave) {
                                val out = onSubmit(g)
                                if (out != SaveOutcome.SAVED && out != SaveOutcome.ALREADY_SAVED) { result = out; break }
                            }
                            if (result == SaveOutcome.SAVED) { saved = true; failed = null } else failed = result.name
                        } finally { busy = false }
                    }
                }
            }, readyGroups.isNotEmpty() && !busy, CampaignTags.SUBMIT)
        }
        if (saved && com.aktcl.aron.core.ui.LocalSrManualLook.current) com.aktcl.aron.core.ui.AronManualDialog(com.aktcl.aron.core.ui.ManualDialogKind.Success, stringResource(R.string.pg_campaign_saved_done), null, stringResource(R.string.pg_ok), { saved = false })
        else if (saved) {
            AlertDialog(
                onDismissRequest = { saved = false },
                icon = { androidx.compose.material3.Icon(com.aktcl.aron.core.ui.AronIcons.CheckCircle, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF4CAF50), modifier = Modifier.size(40.dp)) },
                title = { Text(stringResource(R.string.pg_campaign_saved_done), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = TextStyle(fontSize = 17.sp, color = look.purple, fontWeight = FontWeight.Bold)) },
                confirmButton = { AronSolidButton(stringResource(R.string.pg_ok), { saved = false }, Modifier.testTag(CampaignTags.SAVED_OK)) },
            )
        }
    }
}
