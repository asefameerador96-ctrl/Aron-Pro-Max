package com.aktcl.aron.feature.outlet

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.ui.AronConfirmDialog
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronDialog

object SrRequestTags {
    const val CLUSTER = "sr_cluster"
    const val RETAILER = "sr_retailer"
    const val OUTLET = "sr_outlet"
    const val DETAILS = "sr_details"
    const val SAVED_DIALOG = "sr_saved_dialog"
    const val ALPHA = "sr_alpha"
    fun letter(l: String) = "sr_letter_$l"
}

/** The title and art of the request form's top bar follow the kind (SRM-B-34). */
fun srRequestTitle(kind: OutletRequestKind): Int = when (kind) {
    OutletRequestKind.NEW -> R.string.out_req_new
    OutletRequestKind.CLOSE -> R.string.out_req_close
    OutletRequestKind.INFO, OutletRequestKind.LOCATION -> R.string.out_req_info
    OutletRequestKind.ROUTE_ADD -> R.string.out_req_route_add
    OutletRequestKind.CLUSTER -> R.string.out_menu_clusters
}

/**
 * The SR's outlet request form in the order of the manual (screenshots 42 to 44; SRM-B-32, 37, 39, 40):
 *  - **new shop**: the cluster card first (drop-down with a search dialog), then name, owner, mobile, then GEO and photo and save;
 *  - **permanently closed**: the cluster drop-down narrows the retailer drop-down, a read-only details card shows the chosen shop, then save;
 *  - **change information**: the outlet drop-down with the alphabet bar on top, the prefilled cluster, name, owner and mobile, GEO and photo;
 *  - **add to my route**: the cluster the shop joins and the reason.
 * The form's own title is the top bar's (the host passes [srRequestTitle]); it is not repeated in the body. The save button is disabled
 * while a save runs ([saving]) so a double tap cannot file two requests, and a finished save shows a success dialog before [onDone].
 */
/** The picker key prefix of a pending (phone-created) cluster; a server cluster's key is its numeric id. */
private const val PENDING_KEY = "pending:"

@Composable
fun SrOutletRequestContent(
    form: OutletRequestForm,
    errors: Set<RequestError>,
    clusters: List<ClusterOption>,
    outlets: List<OutletEntity>,
    capture: GeoPhotoState,
    saving: Boolean,
    savedDialog: Boolean,
    onChange: (OutletRequestForm) -> Unit,
    onPickOutlet: (OutletEntity) -> Unit,
    onShutter: () -> Unit,
    onSave: () -> Unit,
    onSavedOk: () -> Unit,
    modifier: Modifier = Modifier,
    blockingReason: String? = null,
    onAddToRoute: (() -> Unit)? = null,
    /** The clusters this SR created on the phone that the server has not confirmed: a new shop may join one (D-SR-DAYFLOW-18). */
    pendingClusters: List<PendingCluster> = emptyList(),
) {
    val look = LocalAronLook.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    val kind = form.kind
    val fieldErrors = errors.filter { it != RequestError.CONFIRMATION_REQUIRED }
    val clusterItems = remember(clusters) { clusters.map { PickItem(it.clusterId.toString(), it.name) } }
    val clusterTitle = stringResource(R.string.out_pick_cluster)
    val searchHint = stringResource(R.string.out_pick_search)
    val rows = remember(outlets) { OutletPicker.rows(outlets) }
    // manual 42, 43, 44: the save button is stacked under the form, not pinned to the bottom, and shows only once there is something to save
    val inlineSave = kind == OutletRequestKind.NEW || ((kind == OutletRequestKind.CLOSE || kind == OutletRequestKind.INFO || kind == OutletRequestKind.LOCATION) && form.outletId != null)
    val saveText = stringResource(R.string.out_req_save)
    Column(modifier.fillMaxSize().background(look.page)) {
        Column(
            // Apsis 42, 43: the cards sit 11 dp from the screen edge and 8.5 dp apart
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 11.dp, vertical = AronTokens.Space.S),
            verticalArrangement = Arrangement.spacedBy(8.5.dp),
        ) {
            // The manual's Permanent close page carries no standing banner (screenshot 43): the sentence belongs to the confirm
            // dialog, which asks it on Save. A warning that something is WRONG (open dues) still shows, and is never silent.
            if (kind == OutletRequestKind.CLOSE && form.openDueMtk > 0) FormNotice(stringResource(R.string.out_req_dues_warning), kind = BannerKind.Warning)
            when (kind) {
                OutletRequestKind.NEW -> {
                    val newShopItems = remember(clusterItems, pendingClusters) { clusterItems + pendingClusters.map { PickItem(PENDING_KEY + it.clientUuid, it.name) } }
                    val chosenKey = form.clusterId?.toString() ?: form.clusterRequestUuid?.let { PENDING_KEY + it }
                    SearchPickerField(
                        clusterTitle, searchHint, newShopItems, newShopItems.firstOrNull { it.key == chosenKey },
                        { onChange(if (it.key.startsWith(PENDING_KEY)) form.copy(clusterId = null, clusterRequestUuid = it.key.removePrefix(PENDING_KEY)) else form.copy(clusterId = it.key.toLongOrNull(), clusterRequestUuid = null)) },
                        SrRequestTags.CLUSTER, isError = RequestError.CLUSTER_REQUIRED in errors,
                    )
                    Spacer(Modifier.height(16.dp)) // Apsis 42: the details card starts 24 dp under the cluster card
                    DetailFields(form, errors, onChange)
                }
                OutletRequestKind.CLOSE -> {
                    var clusterFilter by rememberSaveable { mutableStateOf<Long?>(null) }
                    val inCluster = remember(rows, clusterFilter) { rows.filter { clusterFilter == null || it.outlet.clusterId == clusterFilter } }
                    SearchPickerField(clusterTitle, searchHint, clusterItems, clusterItems.firstOrNull { it.key == clusterFilter?.toString() }, { clusterFilter = it.key.toLongOrNull() }, SrRequestTags.CLUSTER)
                    val retailerTitle = stringResource(R.string.out_pick_retailer)
                    val pick = rows.firstOrNull { it.outlet.outletId == form.outletId }?.let { PickItem(it.outlet.outletId.toString(), it.label) }
                    SearchPickerField(
                        retailerTitle, searchHint, inCluster.map { PickItem(it.outlet.outletId.toString(), it.label) }, pick,
                        { p -> outlets.firstOrNull { it.outletId.toString() == p.key }?.let(onPickOutlet) }, SrRequestTags.RETAILER,
                        isError = RequestError.OUTLET_REQUIRED in errors, leadingDot = if (pick != null) VendorOutletDot else null, showCaret = pick != null,
                    )
                    val chosen = outlets.firstOrNull { it.outletId == form.outletId }
                    // manual 43 left: with nothing chosen the page says, centred, what to do next
                    if (chosen == null) {
                        Text(
                            retailerTitle, Modifier.fillMaxWidth().padding(top = AronTokens.Space.M),
                            style = MaterialTheme.typography.bodyLarge, color = look.ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    } else {
                        DetailsCard(chosen)
                    }
                }
                OutletRequestKind.INFO, OutletRequestKind.LOCATION -> {
                    OutletSwitcher(rows, form.outletId, onPickOutlet, searchHint)
                    if (form.outletId != null) {
                        SearchPickerField(clusterTitle, searchHint, clusterItems, clusterItems.firstOrNull { it.key == form.clusterId?.toString() }, { onChange(form.copy(clusterId = it.key.toLongOrNull())) }, SrRequestTags.CLUSTER)
                        DetailFields(form, errors, onChange)
                    }
                }
                OutletRequestKind.ROUTE_ADD, OutletRequestKind.CLUSTER -> {
                    SearchPickerField(clusterTitle, searchHint, clusterItems, clusterItems.firstOrNull { it.key == form.clusterId?.toString() }, { onChange(form.copy(clusterId = it.key.toLongOrNull())) }, SrRequestTags.CLUSTER, isError = RequestError.CLUSTER_REQUIRED in errors)
                    FormCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L)) {
                            FormField(form.note.orEmpty(), { onChange(form.copy(note = it)) }, stringResource(R.string.out_req_note), fieldModifier = Modifier.testTag(RequestTags.NOTE), isError = RequestError.REASON_REQUIRED in errors, singleLine = false)
                        }
                    }
                }
            }
            if (kind.needsGeoPhoto && (kind != OutletRequestKind.INFO || form.outletId != null)) GeoPhotoBlock(capture, onShutter, note = stringResource(R.string.out_req_photo_note), takeLabel = R.string.out_req_capture_geo_photo, vendor = true)
            fieldErrors.forEach { FormError(errorText(it)) }
            if (kind == OutletRequestKind.INFO && onAddToRoute != null && form.outletId != null) {
                FormLink(stringResource(R.string.out_req_route_add), onAddToRoute, Modifier.fillMaxWidth().testTag(RequestTags.ROUTE_ADD))
            }
            if (inlineSave) SaveBlock(true, saveText, blockingReason, saving, { if (kind.needsConfirmation && !form.confirmed) confirm = true else onSave() }, Modifier.fillMaxWidth())
        }
        // Apsis 43, 44: before a retailer is chosen the page has no Save at all
        if (!inlineSave && kind != OutletRequestKind.CLOSE && kind != OutletRequestKind.INFO && kind != OutletRequestKind.LOCATION) SaveBlock(false, saveText, blockingReason, saving, { if (kind.needsConfirmation && !form.confirmed) confirm = true else onSave() }, Modifier)
    }
    if (confirm) {
        AronConfirmDialog(
            stringResource(R.string.out_req_confirm_title), stringResource(if (kind == OutletRequestKind.CLOSE) R.string.out_req_confirm_close else R.string.out_req_confirm_message),
            stringResource(R.string.out_req_yes), stringResource(R.string.out_req_no),
            onConfirm = { confirm = false; onChange(form.copy(confirmed = true)); onSave() }, onDismiss = { confirm = false },
        )
    }
    // SRM-B-35: the rep sees that the request was saved and sent to the AMO before the form closes, so nobody files it twice
    if (savedDialog) {
        AronDialog(
            stringResource(R.string.out_req_saved_title), stringResource(R.string.out_req_saved), stringResource(R.string.out_req_saved_ok),
            onConfirm = onSavedOk, onDismiss = onSavedOk,
        )
    }
}

@Composable
private fun errorText(e: RequestError): String = stringResource(
    when (e) {
        RequestError.NAME_INVALID -> R.string.out_req_err_name
        RequestError.OWNER_INVALID -> R.string.out_req_err_owner
        RequestError.MOBILE_INVALID -> R.string.out_req_err_mobile
        RequestError.CLUSTER_REQUIRED, RequestError.CLUSTER_UNCHANGED -> R.string.out_req_err_cluster
        RequestError.OUTLET_REQUIRED -> R.string.out_pick_retailer
        RequestError.GEO_REQUIRED -> R.string.out_req_err_geo
        RequestError.PHOTO_REQUIRED -> R.string.out_req_err_photo
        RequestError.DUES_BLOCK_CLOSE -> R.string.out_req_err_dues
        RequestError.POINT_TOO_FAR -> R.string.out_req_err_point_far
        RequestError.MOCK_FIX -> R.string.out_req_err_mock
        RequestError.MOVE_TOO_FAR -> R.string.out_req_err_move_far
        RequestError.SAVE_FAILED -> R.string.out_req_err_save_failed
        else -> R.string.out_req_err_reason
    },
)

@Composable
private fun DetailFields(form: OutletRequestForm, errors: Set<RequestError>, onChange: (OutletRequestForm) -> Unit) {
    FormCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M + 4.5.dp)) { // Apsis 42: 90 px between the groups
            OutlinedFormField(form.name.orEmpty(), { onChange(form.copy(name = it)) }, stringResource(R.string.out_req_name), Modifier.testTag(RequestTags.NAME), isError = RequestError.NAME_INVALID in errors, errorText = errorText(RequestError.NAME_INVALID), words = true)
            OutlinedFormField(form.ownerName.orEmpty(), { onChange(form.copy(ownerName = it)) }, stringResource(R.string.out_req_owner), Modifier.testTag(RequestTags.OWNER), isError = RequestError.OWNER_INVALID in errors, errorText = errorText(RequestError.OWNER_INVALID), words = true)
            OutlinedFormField(
                form.mobile.orEmpty(), { onChange(form.copy(mobile = it.map { c -> if (c in '০'..'৯') '0' + (c - '০') else c }.joinToString(""))) }, stringResource(R.string.out_req_mobile), Modifier.testTag(RequestTags.MOBILE),
                isError = RequestError.MOBILE_INVALID in errors, errorText = errorText(RequestError.MOBILE_INVALID), keyboardType = KeyboardType.Phone, last = true,
            )
        }
    }
}

/** The old SR's text field (manual 42): the label above and a purple-outlined box (red on error); same value, keyboard and tags as the kit field. */
@Composable
private fun OutlinedFormField(
    value: String, onValueChange: (String) -> Unit, label: String, fieldModifier: Modifier, isError: Boolean, errorText: String,
    keyboardType: KeyboardType = KeyboardType.Text, words: Boolean = false, last: Boolean = false,
) {
    val look = LocalAronLook.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        // the field below carries the label once for TalkBack
        Text(label, style = MaterialTheme.typography.bodyLarge, color = look.ink, modifier = Modifier.clearAndSetSemantics { })
        androidx.compose.foundation.text.BasicTextField(
            value = value, onValueChange = onValueChange, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 18.sp, color = look.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(look.purple),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = keyboardType, imeAction = if (last) androidx.compose.ui.text.input.ImeAction.Done else androidx.compose.ui.text.input.ImeAction.Next,
                capitalization = if (words) androidx.compose.ui.text.input.KeyboardCapitalization.Words else androidx.compose.ui.text.input.KeyboardCapitalization.None,
            ),
            modifier = fieldModifier.fillMaxWidth().semantics { contentDescription = label; if (isError) error(errorText) },
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 46.dp).border(1.dp, if (isError) look.red else look.purple, RoundedCornerShape(6.dp)).padding(horizontal = AronTokens.Space.L),
                    contentAlignment = Alignment.CenterStart,
                ) { inner() }
            },
        )
    }
}

/** The read-only card under the retailer drop-down (SRM-B-37): the shop's name, owner and mobile. */
@Composable
private fun DetailsCard(o: OutletEntity) {
    val look = LocalAronLook.current
    FormCard(Modifier.fillMaxWidth().testTag(SrRequestTags.DETAILS)) {
        Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            DetailLine(stringResource(R.string.out_detail_name), o.name, look.ink)
            DetailLine(stringResource(R.string.out_detail_owner), o.ownerName, look.ink)
            DetailLine(stringResource(R.string.out_detail_mobile), o.contactNumber.orEmpty(), look.ink)
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String, ink: androidx.compose.ui.graphics.Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = LocalAronLook.current.secondaryText)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = ink)
    }
}

/** The outlet drop-down with the alphabet bar of the change-information form (SRM-B-39): the letters narrow the drop-down's list. */
@Composable
private fun OutletSwitcher(rows: List<PickerRow>, selectedId: Long?, onPick: (OutletEntity) -> Unit, searchHint: String) {
    var letter by rememberSaveable { mutableStateOf(OutletPicker.ALL_CHIP) }
    val shown = remember(rows, letter) { if (letter == OutletPicker.ALL_CHIP) rows else rows.filter { it.chip == letter } }
    // shot 44: the letter panel sits directly under the drop-down card (no gap)
    Column {
        val chosen = rows.firstOrNull { it.outlet.outletId == selectedId }?.let { PickItem(it.outlet.outletId.toString(), it.label) }
        SearchPickerField(
            stringResource(R.string.out_pick_retailer), searchHint, shown.map { PickItem(it.outlet.outletId.toString(), it.label) }, chosen,
            { p -> rows.firstOrNull { it.outlet.outletId.toString() == p.key }?.let { onPick(it.outlet) } }, SrRequestTags.OUTLET,
            leadingDot = if (chosen != null) VendorOutletDot else null, showLabel = false,
        )
        // manual 44: the dark grey panel whose chips wrap over as many rows as they need, headed "All"
        VendorLetterBar(
            OutletPicker.chips(rows), letter, stringResource(R.string.out_pick_all), { letter = it },
            Modifier.testTag(SrRequestTags.ALPHA), tagOf = { SrRequestTags.letter(it) },
        )
    }
}

/** The save action: stacked under the form (manual 42 to 44) or, for the other kinds, the pinned bar. Off while a save runs, so a double tap files one request. */
@Composable
private fun SaveBlock(inline: Boolean, text: String, reason: String?, saving: Boolean, onSave: () -> Unit, modifier: Modifier) {
    val enabled = reason == null && !saving
    if (inline) {
        // Apsis 42: the wide buttons are inset 7 dp more than the cards, 16.5 dp apart
        Column(modifier.padding(horizontal = 7.dp), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall, color = LocalAronLook.current.inkMuted)
            com.aktcl.aron.core.ui.aron.AronPrimaryButton(
                text, onSave, Modifier.fillMaxWidth().testTag(RequestTags.SAVE), enabled = enabled, glyph = com.aktcl.aron.core.ui.aron.ButtonGlyph.Save,
            )
        }
    } else {
        FormBar(BarAction(text, onSave, RequestTags.SAVE, enabled = enabled, glyph = com.aktcl.aron.core.ui.aron.ButtonGlyph.Save), reason = reason)
    }
}
