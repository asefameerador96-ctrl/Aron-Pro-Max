package com.aktcl.aron.feature.outlet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.font.FontWeight
import com.aktcl.aron.core.ui.AronLook
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.LetterFilterBar
import com.aktcl.aron.core.ui.aron.RetailerPickerField
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.ui.AronCard
import com.aktcl.aron.core.ui.AronEmptyState
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.aron.AronField
import com.aktcl.aron.core.ui.AronMeter
import com.aktcl.aron.core.ui.AronSegmented
import com.aktcl.aron.core.ui.AronTextButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.MoneyText
import com.aktcl.aron.core.ui.RowPosition
import com.aktcl.aron.core.ui.identifierDigits
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.rules.GeoVerdict
import com.aktcl.aron.rules.TextRules
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

object OutletTags {
    const val CHIPS = "out_chips"
    const val LIST = "out_list"
    const val REFRESH = "out_refresh"
    const val FORCE = "out_force"
    const val MAP = "out_map"
    const val RETRY = "out_retry"
    const val MESSAGE = "out_message"
    const val DOT = "out_row_dot"
    const val ROW_LABEL = "out_row_label"
}


/** What today's visits say about one outlet on the picker (screens-sr s5): visited with its memo total, or a skip outcome. */
data class PickerMark(val visited: Boolean = false, val memoTotalMtk: Long? = null, val outcomeCode: String? = null)

@Composable
private fun outcomeWord(code: String): String? = when (code) {
    "closed" -> stringResource(R.string.out_outcome_closed)
    "owner_absent" -> stringResource(R.string.out_outcome_owner_absent)
    "refused" -> stringResource(R.string.out_outcome_refused)
    "competitor_exclusive" -> stringResource(R.string.out_outcome_competitor)
    "not_reached" -> stringResource(R.string.out_outcome_not_reached)
    else -> null
}

/** "code · phone · cluster" (UI-SR-24): the phone as 11 ASCII digits, an unusable one left out. */
private fun captionOf(o: com.aktcl.aron.core.database.entity.OutletEntity): String {
    val phone = o.contactNumber?.let { TextRules.normalisePhone(it)?.value }
    return listOfNotNull(o.code, phone, o.clusterName).joinToString(" · ")
}

/**
 * The Sale picker (F-SR-016, F-SR-074, screens-sr s5): the subtitle, the visited meter, the segmented filter
 * (remaining / visited / all), flat rows (name, "code · phone · cluster", a visited check with the memo total, the
 * outcome word or a due chip) and the alphabet dock above the bottom inset, whose search chip turns into a text field.
 * Tapping a row is the primary action, so there is no bar. Works from the local bundle only.
 */
@Composable
fun OutletPickerContent(
    rows: List<PickerRow>,
    chips: List<String>,
    selectedChip: String,
    onChip: (String) -> Unit,
    onPick: (PickerRow) -> Unit,
    modifier: Modifier = Modifier,
    showDistance: Boolean = false,
    /** Today's visit marks by outlet id; empty when the host has none (every row then reads as remaining). */
    marks: Map<Long, PickerMark> = emptyMap(),
    syncedAt: String? = null,
    onReloadRoute: (() -> Unit)? = null,
    /**
     * The whole route, when [rows] is already narrowed by the alphabet chip: the meter and the segment counts read n/N of
     * the route, not of the letter. Null means [rows] is the route.
     */
    allRows: List<PickerRow>? = null,
    /** The SR manual's rows (s8 / 18, D-SR-MAN-S4-01): one string `Name (code-phone-cluster)` after a yellow-orange dot; false keeps the two-line rows (AMO). */
    manualRows: Boolean = false,
) {
    val look = LocalAronLook.current
    // sr/sale-select.png: the pill field and the A-Z panel first; the route list opens when the SR taps the field or a letter
    var open by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    val visible = rows.filter { r ->
        q.isEmpty() || r.outlet.name.contains(q, ignoreCase = true) || r.outlet.nameBn?.contains(q, ignoreCase = true) == true || r.outlet.code.contains(q, ignoreCase = true)
    }
    val allLabel = stringResource(R.string.out_chip_all)
    // a letter tap opens the list under the finger: the lift of that same tap must not pick the row that appears there, so rows wait a moment after the list opens
    var armed by remember { mutableStateOf(true) }
    val armScope = androidx.compose.runtime.rememberCoroutineScope()
    Column(modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            RetailerPickerField(value = null, placeholder = stringResource(R.string.out_picker_select), onClick = { armed = true; open = true; searching = true })
            LetterFilterBar(
                letters = listOf(allLabel) + chips,
                selected = if (selectedChip == OutletPicker.ALL_CHIP) allLabel else selectedChip,
                onSelect = { l -> armed = false; armScope.launch { kotlinx.coroutines.delay(350); armed = true }; open = true; onChip(if (l == allLabel) OutletPicker.ALL_CHIP else l) },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                rows.isEmpty() && selectedChip == OutletPicker.ALL_CHIP -> AronEmptyState(
                    stringResource(R.string.out_picker_none), hint = stringResource(R.string.out_picker_none_hint), icon = AronIcons.Outlet,
                    actionLabel = onReloadRoute?.let { stringResource(R.string.out_picker_reload) }, onAction = onReloadRoute, syncedAt = syncedAt,
                )
                !open -> Text(
                    stringResource(R.string.out_picker_empty), color = look.ink, fontSize = 20.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                )
                else -> PickerListHost(popup = manualRows, onClose = { open = false; searching = false }) { Column(Modifier.fillMaxSize()) {
                    if (searching) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = AronTokens.Space.Xs), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                            AronField(query, { query = it }, stringResource(R.string.out_search), Modifier.weight(1f))
                        }
                    }
                    if (visible.isEmpty()) {
                        AronEmptyState(
                            stringResource(R.string.out_filtered_none), icon = AronIcons.Search,
                            actionLabel = stringResource(R.string.out_show_all), onAction = { onChip(OutletPicker.ALL_CHIP); query = "" },
                        )
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize().testTag(OutletTags.LIST),
                            contentPadding = PaddingValues(horizontal = if (manualRows) 6.dp else 12.dp, vertical = AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(if (manualRows) 0.dp else 8.dp),
                        ) {
                            items(visible, key = { it.outlet.outletId }, contentType = { "outlet" }) { r ->
                                PickerRowView(r, marks[r.outlet.outletId], showDistance, onPick = { if (armed) onPick(r) }, manualRow = manualRows)
                            }
                        }
                    }
                } }
            }
        }
    }
}

/**
 * The SR picker list (Apsis 18, right): a popup over the page, a pale lavender sheet with flat rows, closed by a tap outside it. The AMO keeps its inline list.
 */
@Composable
private fun PickerListHost(popup: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    if (!popup) { content(); return }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.92f).background(Color(0xFFFCF5FF)).padding(top = AronTokens.Space.S)) { content() }
    }
}

/**
 * One picker row (screens-sr s5): the name in `type.bodyStrong` (2 lines), the "code · phone · cluster" caption, and the
 * due pill UNDER the caption so a wide amount never squeezes the name; trailing only the visited check with the memo total
 * or the outcome word. The whole row (72 dp or more) is the target, painted like the kit's flat row.
 */
@Composable
private fun PickerRowView(r: PickerRow, mark: PickerMark?, showDistance: Boolean, onPick: () -> Unit, manualRow: Boolean = false) {
    val c = LocalAronColors.current
    val look = LocalAronLook.current
    val outcome = mark?.outcomeCode?.let { outcomeWord(it) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (manualRow) Modifier else Modifier.shadow(1.dp, shape))
            .clip(shape)
            .then(if (manualRow) Modifier else Modifier.background(look.card))
            .clickable(role = Role.Button, onClick = onPick)
            .heightIn(min = if (manualRow) 45.dp else PickerRowMin)
            .padding(horizontal = if (manualRow) 10.dp else AronTokens.Space.L, vertical = if (manualRow) 4.dp else AronTokens.Space.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
            if (manualRow) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Apsis 18: a small coin-like yellow dot, then the outlet on one line in 15 sp; the due is not on the list (it sits at the end of the outlet bar after the pick)
                    Box(Modifier.size(18.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Brush.radialGradient(listOf(Color(0xFFFFD54F), Color(0xFFFFB300)))).testTag(OutletTags.DOT))
                    Text(identifierDigits(r.label), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = look.ink, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag(OutletTags.ROW_LABEL))
                }
            } else {
                Text(r.outlet.name, style = MaterialTheme.typography.titleSmall, color = look.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(captionOf(r.outlet), style = MaterialTheme.typography.bodySmall, color = look.inkMuted)
            }
            if (r.outlet.openDueMtk > 0 && !manualRow) {
                StatusPill(stringResource(R.string.out_due_chip, outletMoney(r.outlet.openDueMtk)), AronIcons.Wallet, c.warningContainer, c.warningOnContainer, Modifier.padding(top = AronTokens.Space.Xs))
            }
            if (showDistance) r.distanceM?.let { Text(stringResource(R.string.out_distance_m, localizedNumber(Math.round(it))), style = MaterialTheme.typography.bodySmall, color = look.inkMuted, maxLines = 1) }
        }
        when {
            mark?.visited == true && outcome == null -> Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                    Icon(AronIcons.Check, contentDescription = null, tint = c.successOnContainer, modifier = Modifier.size(AronTokens.Space.L))
                    Text(stringResource(R.string.out_row_visited), style = MaterialTheme.typography.labelMedium, color = c.successOnContainer, maxLines = 1)
                }
                mark.memoTotalMtk?.let { Text(outletMoney(it), style = MaterialTheme.typography.bodySmall, color = look.inkMuted, maxLines = 1) }
            }
            outcome != null -> Text(outcome, style = MaterialTheme.typography.labelMedium, color = look.inkMuted, maxLines = 2)
        }
    }
}

private val PickerRowMin = 72.dp

/** The verdict card kinds (screens-sr s6): the card's container colour, ink and icon. */
private enum class GeoKind { Reading, InRange, Warning, Danger }

/** The geo card: an opaque `*.container` card with the kind's icon, the headline in `type.bodyStrong` and caption lines; never colour alone. */
@Composable
private fun GeoCard(kind: GeoKind, headline: String, lines: List<String>, modifier: Modifier = Modifier, extra: @Composable (() -> Unit)? = null) {
    val c = LocalAronColors.current
    val (bg, ink, edge, icon) = when (kind) {
        GeoKind.Reading -> Look(c.accentContainer, c.accentOnContainer, c.accent, AronIcons.Sync)
        GeoKind.InRange -> Look(c.successContainer, c.successOnContainer, c.success, AronIcons.CheckCircle)
        GeoKind.Warning -> Look(c.warningContainer, c.warningOnContainer, c.warning, AronIcons.Warning)
        GeoKind.Danger -> Look(c.dangerContainer, c.dangerOnContainer, c.danger, AronIcons.Warning)
    }
    val stroke = if (c.sunlight) AronTokens.Stroke.SunlightHairline else AronTokens.Stroke.Hairline
    val edgeColor = edge.copy(alpha = AronTokens.Alpha.BannerEdge)
    Column(
        modifier
            .fillMaxWidth()
            .drawBehind {
                val r = CornerRadius(AronTokens.Radius.Card.toPx()); val w = stroke.toPx()
                drawRoundRect(bg, cornerRadius = r)
                drawRoundRect(edgeColor, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r.x - w / 2), style = Stroke(w))
            }
            .padding(AronTokens.Space.L),
        verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(AronTokens.Size.Icon))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                if (headline.isNotBlank()) Text(headline, style = MaterialTheme.typography.titleSmall, color = ink)
                lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = ink) }
            }
        }
        extra?.invoke()
    }
}

private data class Look(val bg: Color, val ink: Color, val edge: Color, val icon: ImageVector)

/** Wording a role may replace on the visit check; both null = the SR's text. */
data class VisitCheckTexts(val outOfRange: String? = null, val forceLabel: String? = null)

/**
 * The visit check (F-SR-017, 018, 019, N-041; screens-sr s6): the outlet card, the geo card in the verdict's colour, the
 * offline range view, the text buttons, and the bar whose primary follows the verdict table. Renders its own bar. The
 * optional callbacks add what the host wires: the start-call primary once a visit is open, previous sales, no sale,
 * the system location setting and back.
 */
@Composable
fun VisitCheckContent(
    state: VisitUiState,
    onRefresh: () -> Unit,
    onForceSale: () -> Unit,
    onRetry: () -> Unit,
    onMap: (() -> Unit)?,
    modifier: Modifier = Modifier,
    outlet: OutletCard? = null,
    onStartCall: (() -> Unit)? = null,
    onPreviousSales: (() -> Unit)? = null,
    onNoSale: (() -> Unit)? = null,
    onOpenLocationSettings: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    /** Role wording over the defaults (the AMO's "not within retailer range" and "Manual Override"); null keeps the SR text. */
    texts: VisitCheckTexts? = null,
    /** The fix of the committed visit (in range), so the confirm step shows the distance and map without a tap (D-MAP-02). */
    geo: VisitGeoInfo? = null,
    /** The host's lite map drawn over the offline range picture; null keeps the picture alone (AMO, tests, no Maps key). */
    mapSlot: GeoMapSlot? = null,
    /** The SR's D-MAP-02 panel on the out-of-range step; false keeps the AMO's earlier range view and wording. */
    geoPanel: Boolean = false,
    /**
     * The SR's call-start screen of the manual (s8 / 19, D-SR-MAN-S4-01): on an open visit show the Sale History and today's-target buttons and the
     * question "আপনি কি কল শুরু করতে চান?" with হ্যাঁ ([onStartCall]) and না (stays on the outlet), above the cart bar whose এগিয়ে যান says
     * "Please start the call to continue." Null keeps the AMO's single start-call bar.
     */
    callQuestion: CallQuestion? = null,
    /** The SR's outside-range page (Apsis 30): the outlet dropdown, the letter bar and Sale History / Points stay above the warning. */
    srHeader: SrOutletHeader? = null,
) {
    val c = LocalAronColors.current
    val startLabel = stringResource(R.string.out_start_call)
    // the old SR's out-of-range page exists only inside the SR app (LocalSrManualLook); the AMO control call passes geoPanel too and keeps its verdict card and bottom bar
    val srLayout = geoPanel && com.aktcl.aron.core.ui.LocalSrManualLook.current
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.S),
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        ) {
            val visitOutlet = (state as? VisitUiState.NeedsDecision)?.outlet ?: (state as? VisitUiState.CommitFailed)?.outlet
            if (srLayout && srHeader != null && state is VisitUiState.NeedsDecision) SrOutletHeaderView(srHeader)
            else if (outlet != null || visitOutlet != null) OutletCardView(outlet, visitOutlet)
            // a clean in-range call: the question and its হ্যাঁ / না come first (manual 19) and the verdict and map card follow, so the
            // fix panel never pushes the question off the first screen; a force sale or a doubtful verdict stays above it
            val questionFirst = callQuestion != null && state is VisitUiState.Open && state.visit.cleanGeoSale
            if (questionFirst) CallQuestionBlock(callQuestion!!, onStartCall)
            when (state) {
                VisitUiState.Idle -> Unit
                VisitUiState.ReadingFix -> GeoCard(GeoKind.Reading, stringResource(R.string.out_reading_fix), emptyList(), Modifier.testTag(OutletTags.MESSAGE))
                is VisitUiState.NeedsDecision -> {
                    val noCoordinates = state.result.verdict == GeoVerdict.NO_OUTLET_LOCATION
                    val overrideHeadline = texts?.outOfRange?.takeIf { state.result.verdict == GeoVerdict.OUT_OF_RANGE }
                    val headline = overrideHeadline ?: stringResource(
                        when (state.result.verdict) {
                            GeoVerdict.OUT_OF_RANGE -> R.string.out_out_of_range
                            GeoVerdict.NO_FIX -> R.string.out_no_fix
                            GeoVerdict.ACCURACY_TOO_LOW -> R.string.out_accuracy_low
                            GeoVerdict.NO_OUTLET_LOCATION -> R.string.out_no_outlet_location
                            GeoVerdict.MOCKED -> R.string.out_mocked
                            GeoVerdict.IN_RANGE -> R.string.out_in_range
                        },
                    )
                    val lines = buildList {
                        // distance and radius always show (D-MAP-02); with a located outlet and a fix the panel below carries them instead
                        val o = state.outlet
                        val panelShows = o.lat != null && o.lng != null && state.phoneLat != null && state.phoneLng != null
                        if (!(geoPanel && panelShows)) state.result.distanceM?.let { add(stringResource(R.string.out_distance_line, localizedNumber(Math.round(it)), localizedNumber(o.radiusM.toLong()))) }
                        if (state.mockWarning) add(stringResource(R.string.out_mocked_refresh))
                        // D-GEOCALL-01: too far for a Force Sale: say so with the limit, and the way out is to go to the outlet
                        if (state.tooFarForForceSale) add(stringResource(R.string.out_force_too_far, localizedNumber(state.outlet.forceSaleMaxM.toLong())))
                        // a refresh cannot give an outlet its coordinates (Geo.kt always answers FORCE_SALE), so no refresh line there
                        if (!noCoordinates) {
                            if (state.refreshLeft) add(stringResource(R.string.out_refresh_left_line, localizedNumber((state.refreshMax - state.refreshCount).toLong())))
                            else add(stringResource(R.string.out_no_refresh_left))
                        }
                    }
                    val kind = if (state.result.verdict == GeoVerdict.IN_RANGE) GeoKind.InRange else GeoKind.Warning
                    // the SR page of the manual (30): the red triangle and the sentence, then ফোর্স সেল and রিফ্রেশ on the page (no bottom bar);
                    // the distance, the refresh count and the map follow below as the supporting card
                    if (srLayout) {
                        Column(Modifier.fillMaxWidth().padding(top = AronTokens.Space.S).testTag(OutletTags.MESSAGE), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                            Icon(AronIcons.Warning, contentDescription = null, tint = c.danger, modifier = Modifier.size(40.dp))
                            Text(headline, color = c.accentOnContainer, fontSize = 18.sp, textAlign = TextAlign.Center)
                        }
                        SrOutOfRangeButtons(state, texts?.forceLabel, onForceSale, onRefresh, onBack)
                    }
                    val info0 = VisitGeoInfo.of(state.outlet, state.result.verdict, state.result.distanceM, state.phoneLat, state.phoneLng)
                    val hasDetail = !srLayout // the SR page (Apsis 30) is the red triangle, the sentence and the two buttons: no distance card, counter or map
                    if (hasDetail) GeoCard(kind, if (srLayout) lines.firstOrNull().orEmpty() else headline, if (srLayout) lines.drop(1) else lines, if (srLayout) Modifier else Modifier.testTag(OutletTags.MESSAGE)) {
                        val info = VisitGeoInfo.of(state.outlet, state.result.verdict, state.result.distanceM, state.phoneLat, state.phoneLng)
                        if (geoPanel && info != null && info.hasFix) VisitGeoPanel(info, mapSlot = mapSlot, onOpenMaps = onMap)
                        else if (info != null && info.hasFix) {
                            RangeView(info.outletLat, info.outletLng, info.radiusM, info.phoneLat!!, info.phoneLng!!, inRange = kind == GeoKind.InRange)
                            if (onMap != null) AronTextButton(stringResource(R.string.out_open_maps), onMap, Modifier.testTag(OutletTags.MAP), icon = AronIcons.Map, color = c.textPrimary)
                        }
                        // no fix: the Maps app still opens on tap, and never blocks Force Sale (N-041)
                        else if (onMap != null) AronTextButton(stringResource(R.string.out_open_maps), onMap, Modifier.testTag(OutletTags.MAP), icon = AronIcons.Map, color = c.textPrimary)
                    }
                }
                is VisitUiState.Blocked -> GeoCard(GeoKind.Warning, stringResource(R.string.out_blocked_mock), emptyList(), Modifier.testTag(OutletTags.MESSAGE))
                is VisitUiState.LocationBlocked -> GeoCard(
                    GeoKind.Warning, stringResource(if (state.reason == "location_off") R.string.out_location_off else R.string.out_location_denied), emptyList(), Modifier.testTag(OutletTags.MESSAGE),
                )
                is VisitUiState.CommitFailed -> GeoCard(
                    GeoKind.Danger,
                    stringResource(when (state.failure) { CommitFailure.LOCKED -> R.string.out_commit_locked; CommitFailure.DAY_SUBMITTED -> R.string.out_commit_day_submitted; CommitFailure.NOT_CHECKED_IN -> R.string.out_commit_not_checked_in; CommitFailure.CHECKED_OUT -> R.string.out_commit_checked_out; CommitFailure.STORAGE -> R.string.out_commit_failed }),
                    emptyList(), Modifier.testTag(OutletTags.MESSAGE))
                // the SR call screen (Apsis 19, 20) has no geofence card, map or Maps link: only the question and its buttons
                is VisitUiState.Open -> if (!((srLayout || com.aktcl.aron.core.ui.LocalSrManualLook.current) && callQuestion != null)) GeoCard(
                    // After a Force Sale the visit is open but the fix said otherwise: the card follows the verdict, never
                    // "in range" over "outside". With no fix in memory (a call restored after a relaunch) it follows the
                    // VISIT'S OWN stored row, so a force sale can never be shown as a clean geo sale (device walk, force state).
                    if (state.visit.cleanGeoSale && (geo == null || geo.inRange)) GeoKind.InRange else GeoKind.Warning,
                    stringResource(
                        when {
                            !state.visit.cleanGeoSale && state.visit.forceReasonCode != null -> R.string.out_force_sale_open
                            geo?.verdict == GeoVerdict.OUT_OF_RANGE || (geo == null && state.visit.verdict == GeoVerdict.OUT_OF_RANGE) -> R.string.out_out_of_range
                            geo?.verdict == GeoVerdict.ACCURACY_TOO_LOW || (geo == null && state.visit.verdict == GeoVerdict.ACCURACY_TOO_LOW) -> R.string.out_accuracy_low
                            geo?.verdict == GeoVerdict.MOCKED || (geo == null && state.visit.verdict == GeoVerdict.MOCKED) -> R.string.out_mocked
                            geo == null && state.visit.verdict == GeoVerdict.NO_OUTLET_LOCATION -> R.string.out_no_outlet_location
                            state.visit.cleanGeoSale -> R.string.out_in_range
                            else -> R.string.out_geo_unknown
                        },
                    ),
                    emptyList(), Modifier.testTag(OutletTags.MESSAGE),
                ) {
                    if (geo != null) VisitGeoPanel(geo, mapSlot = mapSlot, onOpenMaps = onMap)
                }
            }
            if (callQuestion != null && state is VisitUiState.Open && !questionFirst) CallQuestionBlock(callQuestion, onStartCall)
            if (callQuestion == null && (onPreviousSales != null || onNoSale != null || (state is VisitUiState.Open && onBack != null)) || callQuestion != null && (onNoSale != null || (state is VisitUiState.Open && onBack != null))) {
                // the two text buttons share a line when both fit (English) and wrap one under the other otherwise (Bangla on 360 dp)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                    if (onPreviousSales != null && callQuestion == null) AronTextButton(stringResource(R.string.out_history), onPreviousSales)
                    if (onNoSale != null) AronTextButton(stringResource(R.string.out_no_sale), onNoSale)
                    // leaving the start step without a sale: the host abandons the visit (F-SR-060)
                    if (state is VisitUiState.Open && onBack != null && !com.aktcl.aron.core.ui.LocalSrManualLook.current) AronTextButton(stringResource(R.string.out_go_back), onBack)
                }
            }
        }
        // the bar by verdict (screens-sr s6 table)
        when (state) {
            VisitUiState.ReadingFix -> OutletBar(BarAction(startLabel, {}, enabled = false), reason = stringResource(R.string.out_reason_wait_fix))
            is VisitUiState.NeedsDecision -> if (!srLayout) {
                val force = BarAction(texts?.forceLabel ?: stringResource(R.string.out_force_sale), onForceSale, OutletTags.FORCE)
                when {
                    // outlet has no coordinates: the primary is Force Sale (screens-sr s6 table); a refresh changes nothing
                    state.result.verdict == GeoVerdict.NO_OUTLET_LOCATION && state.forceSaleAvailable -> OutletBar(force)
                    state.refreshLeft -> OutletBar(
                        BarAction(stringResource(R.string.out_refresh_n, localizedNumber((state.refreshMax - state.refreshCount).toLong())), onRefresh, OutletTags.REFRESH, icon = AronIcons.Refresh),
                        secondary = if (state.forceSaleAvailable) force else null,
                    )
                    state.forceSaleAvailable -> OutletBar(force)
                    else -> OutletBar(BarAction(stringResource(R.string.out_refresh), {}, enabled = false), reason = stringResource(R.string.out_no_refresh_left))
                }
            }
            is VisitUiState.Blocked -> if (onBack != null) OutletBar(BarAction(stringResource(R.string.out_go_back), onBack))
            is VisitUiState.LocationBlocked -> if (onOpenLocationSettings != null) OutletBar(BarAction(stringResource(R.string.out_turn_on_location), onOpenLocationSettings))
            // D-SRFIX-03b: a refused day cannot start a call, so a retry would only be refused again: only a storage failure retries
            is VisitUiState.CommitFailed -> if (state.failure == CommitFailure.STORAGE) OutletBar(BarAction(stringResource(R.string.out_retry_short), onRetry, OutletTags.RETRY, icon = AronIcons.Refresh))
            is VisitUiState.Open -> if (callQuestion != null) CallCartBar(callQuestion.onProceedBlocked, callQuestion.collectDrp) else if (onStartCall != null) OutletBar(BarAction(startLabel, onStartCall, icon = AronIcons.ArrowForward))
            VisitUiState.Idle -> Unit
        }
    }
}

/** The two buttons of the old SR's out-of-range page (manual 30): ফোর্স সেল (the gradient primary, once the flow allows it) and রিফ্রেশ (charcoal, with the refreshes left). */
@Composable
private fun SrOutOfRangeButtons(state: VisitUiState.NeedsDecision, forceLabel: String?, onForceSale: () -> Unit, onRefresh: () -> Unit, onBack: (() -> Unit)?) {
    val c = LocalAronColors.current
    val noCoordinates = state.result.verdict == GeoVerdict.NO_OUTLET_LOCATION
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
        if (state.forceSaleAvailable) {
            com.aktcl.aron.core.ui.aron.AronPrimaryButton(forceLabel ?: stringResource(R.string.out_force_sale), onForceSale, Modifier.fillMaxWidth().testTag(OutletTags.FORCE), reverse = true) // Apsis 30: purple to pink
        }
        if (!noCoordinates) {
            if (state.refreshLeft) {
                // unlimited, no counter (Apsis 30)
                com.aktcl.aron.core.ui.aron.AronDarkButton(stringResource(R.string.out_refresh), onRefresh, Modifier.fillMaxWidth().testTag(OutletTags.REFRESH))
            } else if (!state.forceSaleAvailable) {
                com.aktcl.aron.core.ui.aron.AronDarkButton(stringResource(R.string.out_refresh), {}, Modifier.fillMaxWidth(), enabled = false)
                Text(stringResource(R.string.out_no_refresh_left), style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
            }
        }
        // nothing to force and nothing to refresh (an outlet with no location and no force sale yet): the page still offers a way out. No "no sale" here: the visit is not open yet, so nothing could be closed
    }
}

/** The outlet card (F-SR-049): name, owner, "code · phone · cluster" and the wrapping chips (channel, due, last visit). */
@Composable
private fun OutletCardView(card: OutletCard?, visit: VisitOutlet?) {
    val c = LocalAronColors.current
    AronCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
            Text(card?.name ?: visit?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, color = c.textPrimary)
            if (card != null) Text(stringResource(R.string.out_owner, card.ownerName), style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
            val caption = listOfNotNull(card?.code ?: visit?.code, card?.phone, card?.clusterName).joinToString(" · ")
            if (caption.isNotEmpty()) Text(caption, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
            if (card != null) {
                FlowRow(Modifier.padding(top = AronTokens.Space.Xs), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                    if (card.channel.isNotBlank()) StatusPill(card.channel, AronIcons.Outlet, c.offlineContainer, c.offlineOnContainer)
                    if (card.openDueMtk > 0) StatusPill(stringResource(R.string.out_due_chip, outletMoney(card.openDueMtk)), AronIcons.Wallet, c.warningContainer, c.warningOnContainer)
                    card.lastVisitAt?.let { StatusPill(stringResource(R.string.out_last_visit, identifierDigits(it.take(10))), AronIcons.Clock, c.accentContainer, c.accentOnContainer) }
                }
            }
        }
    }
}

/**
 * The range view (N-041, android-glass s6.18): an offline `Canvas` from data already on the phone. The outlet pin sits at
 * the centre, the radius circle is scaled to fit, the phone's dot is placed by the metre offsets of the fix, a bearing
 * arrow points from the dot toward the pin (the way to walk), and a scale bar reads the metres. No map SDK, no network,
 * never blocks Force Sale.
 */
@Composable
fun RangeView(outletLat: Double, outletLng: Double, radiusM: Int, phoneLat: Double, phoneLng: Double, modifier: Modifier = Modifier, inRange: Boolean = false, showScale: Boolean = true) {
    val c = LocalAronColors.current
    val ring = c.accent; val fill = c.accentContainer; val pin = c.textPrimary; val pinHole = c.surfaceSolid
    val dot = if (inRange) c.success else c.warning; val bar = c.textPrimary
    val dxM = (phoneLng - outletLng) * 111_320.0 * cos(Math.toRadians(outletLat))
    val dyM = (phoneLat - outletLat) * 110_540.0
    // the view fits the radius circle and the phone's dot on both axes, so the picture is as large as the canvas allows
    val extentX = max(radiusM * 1.15, kotlin.math.abs(dxM) * 1.15).coerceAtLeast(20.0)
    val extentY = max(radiusM * 1.15, kotlin.math.abs(dyM) * 1.15).coerceAtLeast(20.0)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }; val hPx = with(density) { RangeViewHeight.toPx() }; val inset = with(density) { 12.dp.toPx() }
        val pxPerM = minOf((wPx / 2f - inset) / extentX.toFloat(), (hPx / 2f - inset) / extentY.toFloat())
        val scaleM = niceScale((wPx / 3f / pxPerM).toDouble())
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
            Canvas(Modifier.fillMaxWidth().height(RangeViewHeight)) {
                val cx = size.width / 2f; val cy = size.height / 2f
                val r = radiusM * pxPerM
                drawCircle(fill, radius = r, center = Offset(cx, cy))
                drawCircle(ring, radius = r, center = Offset(cx, cy), style = Stroke(AronTokens.Stroke.Strong.toPx()))
                // the outlet pin
                drawCircle(pin, radius = 7.dp.toPx(), center = Offset(cx, cy))
                drawCircle(pinHole, radius = 3.dp.toPx(), center = Offset(cx, cy))
                // the phone, north up, and the bearing arrow from the dot toward the pin (drawn once the two are apart)
                val px = cx + (dxM * pxPerM).toFloat(); val py = cy - (dyM * pxPerM).toFloat()
                val gap = hypot(cx - px, cy - py)
                val headLen = 8.dp.toPx(); val pinR = 7.dp.toPx(); val dotR = 8.dp.toPx()
                if (gap > dotR + pinR + headLen) {
                    val ux = (cx - px) / gap; val uy = (cy - py) / gap
                    val tip = Offset(cx - ux * (pinR + 2.dp.toPx()), cy - uy * (pinR + 2.dp.toPx()))
                    val tail = Offset(px + ux * dotR, py + uy * dotR)
                    val w = AronTokens.Stroke.Strong.toPx()
                    drawLine(dot, tail, tip, strokeWidth = w, cap = StrokeCap.Round)
                    // two short strokes at 30 degrees either side of the shaft
                    val a = atan2(uy, ux)
                    for (s in floatArrayOf(-1f, 1f)) {
                        val b = a + s * (PI / 6).toFloat()
                        drawLine(dot, tip, Offset(tip.x - cos(b) * headLen, tip.y - sin(b) * headLen), strokeWidth = w, cap = StrokeCap.Round)
                    }
                }
                drawCircle(pinHole, radius = dotR, center = Offset(px, py))
                drawCircle(dot, radius = 6.dp.toPx(), center = Offset(px, py))
                // the scale bar, bottom start
                val barW = (scaleM * pxPerM).toFloat(); val y = size.height - 6.dp.toPx(); val x0 = 4.dp.toPx()
                val w = AronTokens.Stroke.Focus.toPx()
                drawLine(bar, Offset(x0, y), Offset(x0 + barW, y), strokeWidth = w, cap = StrokeCap.Round)
                drawLine(bar, Offset(x0, y - 4.dp.toPx()), Offset(x0, y), strokeWidth = w)
                drawLine(bar, Offset(x0 + barW, y - 4.dp.toPx()), Offset(x0 + barW, y), strokeWidth = w)
            }
            if (showScale) Text(stringResource(R.string.out_scale, localizedNumber(scaleM.toLong())), style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        }
    }
}

internal val RangeViewHeight = 180.dp

/** A round scale-bar length at or under [m]: 10, 20, 50, 100, 200, 500, ... metres. */
private fun niceScale(m: Double): Double {
    val steps = doubleArrayOf(10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0)
    return steps.lastOrNull { it <= m } ?: steps.first()
}

/** What the SR's call-start screen needs beyond the visit: the two outlet buttons and the "start the call first" answer (D-SR-MAN-S4-01). */
class CallQuestion(
    /** The outlet as `Name (code-phone-cluster)` in the pill at the top (manual note 19); shown on the relaunch path too. */
    val outletLabel: String?,
    val onSaleHistory: () -> Unit,
    val onTodayTarget: () -> Unit,
    /** The cart bar's এগিয়ে যান before the call is started: the host shows the "Please start the call to continue." box. */
    val onProceedBlocked: () -> Unit,
    /** Whether the SR already answered না: the question stays, nothing is abandoned. */
    val declined: Boolean = false,
    val onNo: () -> Unit = {},
    /** The Points button of the vendor's Sales screen (D-OWNER-FOLLOW-APSIS-01): the selected outlet's points, expiring points, expiry date and Redemption. Null hides it (the loyalty flag is off). */
    val onPoints: (() -> Unit)? = null,
    /** Apsis 32: the amber Collect DRP Discount button of the footer, for an outlet where DRP applies (the SR host passes the outlet's programme flag). */
    val collectDrp: Boolean = false,
    /** SR look (Apsis 19): the letter bar stays on the sale page with the outlet letter chosen; a tap on a letter returns to the outlet list filtered by it (empty is All). No letters hides the bar. */
    val letters: List<String> = emptyList(),
    val selectedLetter: String? = null,
    val onLetter: (String) -> Unit = {},
    /** SR look: the outlet open due as the vendor colon-due tail of the dropdown (null hides it). */
    val dueMtk: Long? = null,
    /** Apsis 19: a tap on the outlet bar opens the retailer list in place; the outlet stays selected until another row is picked (null: the bar is not a button). */
    val outlets: List<PickerRow> = emptyList(),
    val selectedOutletId: Long? = null,
    val onPickOutlet: ((PickerRow) -> Unit)? = null,
)

object CallQuestionTags {
    const val HISTORY = "call_q_history"
    const val TARGET = "call_q_target"
    const val POINTS = "call_q_points"
    const val QUESTION = "call_q_question"
    const val OUTLET = "call_q_outlet"
    const val FIRST_BOX = "call_q_first_box"
    const val YES = "call_q_yes"
    const val NO = "call_q_no"
    const val PROCEED = "call_q_proceed"
    const val COLLECT_DRP = "call_q_collect_drp"
}


@Composable
private fun CallQuestionBlock(q: CallQuestion, onYes: (() -> Unit)?) {
    val look = LocalAronLook.current
    val c = LocalAronColors.current
    if (com.aktcl.aron.core.ui.LocalSrManualLook.current) { SrCallQuestionBlock(q, onYes); return }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        q.outletLabel?.let { RetailerPickerField(value = it, placeholder = "", onClick = {}, modifier = Modifier.testTag(CallQuestionTags.OUTLET), readOnly = true, softCorners = true) }
        // the vendor's top row (manual 19, 20): Sale History beside Points when loyalty is on, beside Today's target when it is not; with Points
        // on the row our Today's target keeps a full-width row of its own under it, so nothing is lost
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            OutlineChip(stringResource(R.string.out_sale_history_btn), AronIcons.Clock, c.accentContainer, c.accentOnContainer, q.onSaleHistory, Modifier.weight(1f).testTag(CallQuestionTags.HISTORY), SrChip.History)
            val points = q.onPoints
            if (points != null) OutlineChip(stringResource(R.string.out_points_btn), AronIcons.Medal, Color(0xFFFDEBD9), Color(0xFFE8710A), points, Modifier.weight(1f).testTag(CallQuestionTags.POINTS), SrChip.Points)
            else OutlineChip(stringResource(R.string.out_today_target_btn), AronIcons.Target, c.successContainer, c.successOnContainer, q.onTodayTarget, Modifier.weight(1f).testTag(CallQuestionTags.TARGET))
        }
        if (q.onPoints != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                OutlineChip(stringResource(R.string.out_today_target_btn), AronIcons.Target, c.successContainer, c.successOnContainer, q.onTodayTarget, Modifier.weight(1f).testTag(CallQuestionTags.TARGET))
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = AronTokens.Space.S), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            Icon(AronIcons.Info, contentDescription = null, tint = c.accentOnContainer, modifier = Modifier.size(32.dp))
            Text(stringResource(R.string.out_call_question), color = c.accentOnContainer, fontSize = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag(CallQuestionTags.QUESTION))
        }
        com.aktcl.aron.core.ui.aron.AronPrimaryButton(
            stringResource(R.string.out_call_yes), { onYes?.invoke() }, Modifier.fillMaxWidth().testTag(CallQuestionTags.YES), enabled = onYes != null,
        )
        com.aktcl.aron.core.ui.aron.AronDarkButton(stringResource(R.string.out_call_no), q.onNo, Modifier.fillMaxWidth().testTag(CallQuestionTags.NO))
    }
}

/** Apsis 19: the compact outlet bar, the letter bar, Sale History and the target (and Points) on ONE row, the light-blue question, yes and no. */
@Composable
private fun SrCallQuestionBlock(q: CallQuestion, onYes: (() -> Unit)?) {
    val c = LocalAronColors.current
    val all = stringResource(R.string.out_chip_all)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        var listOpen by rememberSaveable { mutableStateOf(false) }
        if (listOpen && q.onPickOutlet != null) SrOutletListPopup(q.outlets, q.selectedOutletId, onPick = { listOpen = false; q.onPickOutlet.invoke(it) }, onDismiss = { listOpen = false })
        q.outletLabel?.let { SrOutletBar(it, q.dueMtk, q.onPoints != null, Modifier.testTag(CallQuestionTags.OUTLET), onClick = if (q.onPickOutlet != null && q.outlets.isNotEmpty()) ({ listOpen = true }) else null) }
        if (q.letters.isNotEmpty()) com.aktcl.aron.core.ui.aron.LetterFilterBar(
            letters = listOf(all) + q.letters, selected = q.selectedLetter?.takeIf { it.isNotEmpty() } ?: all, onSelect = { l -> q.onLetter(if (l == all) OutletPicker.ALL_CHIP else l) },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            OutlineChip(stringResource(R.string.out_sale_history_btn), AronIcons.Clock, c.accentContainer, c.accentOnContainer, q.onSaleHistory, Modifier.weight(1f).testTag(CallQuestionTags.HISTORY), SrChip.History)
            OutlineChip(stringResource(R.string.out_today_target_btn), AronIcons.Target, c.successContainer, c.successOnContainer, q.onTodayTarget, Modifier.weight(1f).testTag(CallQuestionTags.TARGET), SrChip.Target)
            q.onPoints?.let { OutlineChip(stringResource(R.string.out_points_btn), AronIcons.Medal, Color(0xFFFDEBD9), Color(0xFFE8710A), it, Modifier.weight(1f).testTag(CallQuestionTags.POINTS), SrChip.Points) }
        }
        Column(Modifier.fillMaxWidth().padding(top = AronTokens.Space.L), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            Icon(AronIcons.Info, contentDescription = null, tint = com.aktcl.aron.core.ui.ManualDialogColors.InfoDisc, modifier = Modifier.size(32.dp))
            Text(stringResource(R.string.out_call_question), color = Color(0xFF1976D2), fontSize = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag(CallQuestionTags.QUESTION))
        }
        com.aktcl.aron.core.ui.aron.AronPrimaryButton(
            stringResource(R.string.out_call_yes), { onYes?.invoke() }, Modifier.fillMaxWidth().testTag(CallQuestionTags.YES), enabled = onYes != null,
        )
        com.aktcl.aron.core.ui.aron.AronDarkButton(stringResource(R.string.out_call_no), q.onNo, Modifier.fillMaxWidth().testTag(CallQuestionTags.NO))
    }
}

/**
 * The vendor one-line outlet bar (Apsis 19, 30, 31): two small status discs, the outlet in small green text, the due after a colon and the caret. Read-only: the letter bar and the back arrow change the outlet.
 */
@Composable
internal fun SrOutletBar(label: String, dueMtk: Long?, programme: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    // the bar itself lives in core-ui so the Memo screen draws the same one
    com.aktcl.aron.core.ui.aron.SrOutletBarField(label, dueMtk?.takeIf { it > 0L }?.let { ": " + outletMoney(it) }, programme, (dueMtk ?: 0L) > 0L, modifier, onClick)
}

/**
 * The retailer list of the SR's outlet bar (Apsis 19, 36): a lavender popup of flat rows, each with its coloured dots (brown programme, blue due), the outlet in small green text
 * and ": amount" for a due; the picked outlet is kept highlighted until another row is tapped; a tap outside closes it with no change.
 */
@Composable
fun SrOutletListPopup(rows: List<PickerRow>, selectedId: Long?, onPick: (PickerRow) -> Unit, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.92f).background(Color(0xFFFCF5FF)).padding(top = AronTokens.Space.S)) {
            LazyColumn(Modifier.fillMaxSize().testTag(OutletTags.LIST), contentPadding = PaddingValues(horizontal = 6.dp, vertical = AronTokens.Space.S)) {
                items(rows, key = { it.outlet.outletId }, contentType = { "outlet" }) { r ->
                    val programme = r.outlet.programmeFlagsJson.let { it.isNotBlank() && it != "[]" }
                    val due = r.outlet.openDueMtk
                    Row(
                        Modifier.fillMaxWidth().then(if (r.outlet.outletId == selectedId) Modifier.background(Color(0xFFEBDDF5)) else Modifier)
                            .clickable(role = Role.Button) { onPick(r) }.heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(14.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (programme) Color(0xFF6D4C41) else Color(0xFFFFB300)).testTag(OutletTags.DOT))
                        if (due > 0L) { Spacer(Modifier.width(4.dp)); Box(Modifier.size(14.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0xFF1E73BE))) }
                        Spacer(Modifier.width(8.dp))
                        Text(identifierDigits(r.label), color = Color(0xFF0F7B45), fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (due > 0L) Text(": " + outletMoney(due), color = Color(0xFF3F3A8C), fontSize = 11.sp, modifier = Modifier.padding(start = 6.dp), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** What the SR's outside-range and force-reason pages show above the warning (Apsis 30, 31): the outlet, the letters (a tap goes back to the picker) and the two buttons. */
data class SrOutletHeader(
    val label: String, val letters: List<String>, val onLetter: (String) -> Unit, val onHistory: () -> Unit, val onPoints: (() -> Unit)?,
    /** The outlet letter, chosen on the bar (null: All), and its open due for the bar tail (Apsis 19, 30, 31). */
    val selectedLetter: String? = null, val dueMtk: Long? = null,
    /** Apsis 20, 22: the sale list keeps the same header; the target pill opens the outlet target pop-up (null hides it). */
    val onTarget: (() -> Unit)? = null,
    /** Pass 6 (Apsis 19, 36): the retailer list the bar opens in place, the selected outlet kept until another row is picked (null: the bar goes to the picker instead). */
    val outlets: List<PickerRow> = emptyList(), val selectedOutletId: Long? = null, val onPickOutlet: ((PickerRow) -> Unit)? = null,
)

@Composable
fun SrOutletHeaderView(h: SrOutletHeader, modifier: Modifier = Modifier) {
    val c = LocalAronColors.current
    val all = stringResource(R.string.out_chip_all)
    var listOpen by rememberSaveable { mutableStateOf(false) }
    if (listOpen && h.onPickOutlet != null) SrOutletListPopup(h.outlets, h.selectedOutletId, onPick = { listOpen = false; h.onPickOutlet.invoke(it) }, onDismiss = { listOpen = false })
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
        if (com.aktcl.aron.core.ui.LocalSrManualLook.current) SrOutletBar(h.label, h.dueMtk, h.onPoints != null, Modifier.testTag(CallQuestionTags.OUTLET), onClick = { if (h.onPickOutlet != null && h.outlets.isNotEmpty()) listOpen = true else h.onLetter(OutletPicker.ALL_CHIP) })
        else RetailerPickerField(value = h.label, placeholder = "", onClick = { h.onLetter(OutletPicker.ALL_CHIP) }, modifier = Modifier.testTag(CallQuestionTags.OUTLET))
        com.aktcl.aron.core.ui.aron.LetterFilterBar(
            letters = listOf(all) + h.letters, selected = h.selectedLetter?.takeIf { it.isNotEmpty() } ?: all, onSelect = { l -> h.onLetter(if (l == all) OutletPicker.ALL_CHIP else l) },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            OutlineChip(stringResource(R.string.out_sale_history_btn), AronIcons.Clock, c.accentContainer, c.accentOnContainer, h.onHistory, Modifier.weight(1f).testTag(CallQuestionTags.HISTORY), SrChip.History)
            if (com.aktcl.aron.core.ui.LocalSrManualLook.current) h.onTarget?.let { OutlineChip(stringResource(R.string.out_today_target_btn), AronIcons.Target, c.successContainer, c.successOnContainer, it, Modifier.weight(1f).testTag(CallQuestionTags.TARGET), SrChip.Target) }
            h.onPoints?.let { OutlineChip(stringResource(R.string.out_points_btn), AronIcons.Medal, Color(0xFFFDEBD9), Color(0xFFE8710A), it, Modifier.weight(1f).testTag(CallQuestionTags.POINTS), SrChip.Points) }
        }
    }
}

/** The two SR buttons of Apsis shot 19: Sale History in grey-blue and Points in beige-orange (own tones, [OutlineChip]). */
private enum class SrChip { History, Points, Target }

@Composable
private fun OutlineChip(label: String, icon: ImageVector, bg: Color, ink: Color, onClick: () -> Unit, modifier: Modifier = Modifier, sr: SrChip? = null) {
    if (sr != null && com.aktcl.aron.core.ui.LocalSrManualLook.current) {
        // Apsis shot 19: 39 dp high, radius 7, a 1 dp tinted border, a tinted icon and a near-black label at 12.5 sp
        val (fill, edge, tint) = when (sr) {
            SrChip.History -> Triple(Color(0xFFD6DFE6), Color(0xFF9DB9D6), Color(0xFF2E6DA4))
            SrChip.Target -> Triple(Color(0xFFD4E6DC), Color(0xFF86CDA4), Color(0xFF0C8F4B)) // Apsis 19: pale green with a green edge and icon
            SrChip.Points -> Triple(Color(0xFFE8DED5), Color(0xFFE8A15C), Color(0xFFE67E22))
        }
        val shape = RoundedCornerShape(com.aktcl.aron.core.ui.SrDim.PillTileRadius)
        Row(
            modifier.heightIn(min = com.aktcl.aron.core.ui.SrDim.PillTileHeight).clip(shape).background(fill).border(1.dp, edge, shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 5.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Icon(if (sr == SrChip.History) AronIcons.History else icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            // the vendor shows the English word on this pill whatever the language
            Text(if (sr == SrChip.Points) stringResource(R.string.out_points_btn_sr) else label, color = Color(0xFF222222), fontSize = 11.5.sp, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        return
    }
    val shape = RoundedCornerShape(AronLook.ButtonRadius)
    Row(
        modifier.heightIn(min = AronTokens.Touch.Min).clip(shape).background(bg).border(1.dp, ink, shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2)
    }
}

/** The purple cart bar of the manual with the cart at 0.00 and এগিয়ে যান; before the call it only answers "start the call first". */
@Composable
private fun CallCartBar(onProceed: () -> Unit, showCollectDrp: Boolean) {
    val look = LocalAronLook.current
    // Vendor layout (manual 20): the cart and the total on the right of the first line, then two equal buttons (amber Collect DRP Discount, Proceed).
    Column(
        Modifier.fillMaxWidth().background(look.panel).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            Icon(if (com.aktcl.aron.core.ui.LocalSrManualLook.current) AronIcons.CartOutline else AronIcons.Sale, contentDescription = null, tint = look.onPanel, modifier = Modifier.size(28.dp))
            Text(localizedDigits("0.00"), color = look.onPanel, fontSize = 22.sp)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // before the call the amber button only answers "start the call first", like Proceed; the SR (Apsis 32) shows it for an outlet where DRP applies, else Proceed alone on the right
            if (com.aktcl.aron.core.ui.LocalSrManualLook.current && !showCollectDrp) Spacer(Modifier.weight(1f)) else com.aktcl.aron.core.ui.aron.AronSolidButton(
                stringResource(R.string.out_collect_drp), onProceed, Modifier.weight(1f).testTag(CallQuestionTags.COLLECT_DRP), tone = com.aktcl.aron.core.ui.aron.SolidTone.Amber,
            )
            com.aktcl.aron.core.ui.aron.AronPrimaryButton(
                stringResource(R.string.out_proceed), onProceed, Modifier.weight(1f).testTag(CallQuestionTags.PROCEED), glyph = com.aktcl.aron.core.ui.aron.ButtonGlyph.Arrow,
            )
        }
    }
}

/** The box of the manual (screenshot 19, right): a warning triangle, the sentence (English line, then Bangla in Bangla mode) and ওকে. No title. */
@Composable
fun StartCallFirstDialog(onOk: () -> Unit) {
    // the same box as every SR dialog: yellow triangle, the English sentence in light blue, a green ওকে bottom-right
    com.aktcl.aron.core.ui.AronManualDialog(
        com.aktcl.aron.core.ui.ManualDialogKind.Warning, null, stringResource(R.string.out_call_first), stringResource(R.string.out_ok), onOk, null, onOk, messageTag = CallQuestionTags.FIRST_BOX,
    )
}
