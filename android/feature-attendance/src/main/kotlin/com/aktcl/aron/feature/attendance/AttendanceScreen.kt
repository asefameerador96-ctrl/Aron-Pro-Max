package com.aktcl.aron.feature.attendance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.PathEffect
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.LocalAppLanguage
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.ui.AronBanner
import com.aktcl.aron.core.ui.AronEasing
import com.aktcl.aron.core.ui.AronCard
import com.aktcl.aron.core.ui.AronIconButton
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronPressAndHoldButton
import com.aktcl.aron.core.ui.AronNoButton
import com.aktcl.aron.core.ui.AronYesButton
import com.aktcl.aron.core.ui.AronTextButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.GlassKind
import com.aktcl.aron.core.ui.GlassSurface
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.LocalReducedMotion
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.localizedNumber
import java.time.Instant

object AttendanceTags {
    const val PROMPT = "att_prompt"
    const val CHECK_IN = "att_check_in"
    const val CHECK_OUT = "att_check_out"
    const val ADDRESS = "att_address"
    const val SETTLING = "att_settling"
    const val STATUS = "att_status"
    /** The press-and-hold button of the hold sheet (one sheet for check-in and check-out). */
    const val HOLD = "att_hold"
    const val REFRESH = "att_refresh"
    /** D-NIGHT-CHECKOUT-01: the "Sales Submit first" notice and its link. */
    const val SUBMIT_FIRST = "att_submit_first"
    /** The AMO style (D-AMO-MAN-03): the "Already Checked-Out" box and the white hold sheet. */
    const val CHECKED_OUT = "att_checked_out"
    const val SHEET = "att_sheet"
}

/** `HH:mm` Asia/Dhaka (UTC+6) of an RFC 3339 instant; the screen shows corrected business time, never the raw clock. */
internal fun dhakaClock(iso: String): String = runCatching {
    val minutes = (Instant.parse(iso).epochSecond / 60 + 6 * 60).mod(24 * 60L)
    "%02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)
}.getOrDefault(iso)

/** The 12-hour form of an `HH:mm` clock ("16:47" -> "04:47 PM"), as the manual's hold sheet shows it (A5, A6); bad input comes back unchanged. */
internal fun clock12(hhmm: String): String = runCatching {
    val (h, m) = hhmm.split(":").map { it.trim().toInt() }
    require(h in 0..23 && m in 0..59)
    "%02d:%02d %s".format(java.util.Locale.ROOT, if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "AM" else "PM")
}.getOrDefault(hhmm)

/** Fix quality of screens-sr s3 (design defaults): at most 30 m good, 31 to 100 fair, over 100 weak. Pure. */
enum class FixQuality {
    Good, Fair, Weak;

    companion object {
        fun of(accuracyM: Int): FixQuality = when {
            accuracyM <= 30 -> Good
            accuracyM <= 100 -> Fair
            else -> Weak
        }
    }
}

/**
 * Attendance (F-SR-011 check-in, F-SR-012 check-out; screens-sr s3). Stateless: the caller owns the flow. The location
 * card (coordinates offline, the address when known, the fix-quality chip), the day card (check-in and check-out rows),
 * the reference message as a caption above the bar, and one primary in the bar that follows the day. The tap never
 * commits: it opens the hold sheet, and [onCheckIn] or [onCheckOut] fires only when the press-and-hold completes.
 * Check-out is enabled from 17:00 on corrected Dhaka time. [nowIso] is the trusted clock of the hold sheet's time chip.
 */
@Composable
fun AttendanceContent(
    state: AttendanceState,
    checkoutAtLabel: String,
    onCheckIn: () -> Unit,
    onCheckOut: () -> Unit,
    modifier: Modifier = Modifier,
    onRefreshFix: (() -> Unit)? = null,
    nowIso: () -> String = { Instant.now().toString() },
    /** The user card of the reference (`SR - Name (login)` over `route, date`); null leaves the card out (tests, AMO/TSO hosts). */
    userTitle: String? = null,
    userSubtitle: String? = null,
    /** D-NIGHT-CHECKOUT-01: opens the Sales Submit screen from the "Sales Submit first" notice; null shows the notice without the link. */
    onOpenSalesSubmit: (() -> Unit)? = null,
    /** D-NIGHT-CHECKOUT-02: offline the notice says why (the submit needs the server); the pending upload goes when a network returns. */
    offline: Boolean = false,
    /**
     * The AMO host's presentation (D-AMO-MAN-03, screenshots 14 to 16): purple rule and refresh icon, no day lines, dashed status boxes
     * ("check-in done", "Check Out active after 5", "Already Checked-In / Out"), a white sheet with the half-dome hold button. Default
     * false: the SR screen and its goldens do not change.
     */
    amoStyle: Boolean = false,
    /**
     * D-SR-MAN-S3-01 (manual screenshots 11 to 13): the SR host shows the dashed status boxes ("চেক ইন সম্পন্ন হয়েছে", the amber "after 5" box,
     * "চেক আউট সম্পন্ন হয়েছে"), the centred check-out message above the amber box, the white dome hold sheet and the Latin-digit time chip. The old day lines are not drawn with the boxes (they repeated the box texts); the user card and location card are unchanged.
     */
    statusBoxes: Boolean = false,
) {
    val boxes = amoStyle || statusBoxes
    val c = LocalAronColors.current
    val look = LocalAronLook.current
    var hold by rememberSaveable { mutableStateOf<String?>(null) }
    val checkOutPhase = state.checkedInAt != null
    val dayComplete = state.checkedInAt != null && state.checkedOutAt != null
    // the hold sheet closes itself when the flow is done or the day moved on (a kill and relaunch never reopens it);
    // an effect, not a write during composition
    LaunchedEffect(checkOutPhase, dayComplete) {
        if (hold == HOLD_IN && checkOutPhase) hold = null
        if (hold == HOLD_OUT && dayComplete) hold = null
    }
    Box(modifier.fillMaxSize()) {
        ScrollColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (userTitle != null) UserCard(userTitle, userSubtitle, amoStyle)
            if (state.settling) AronBanner(stringResource(R.string.att_settling), kind = BannerKind.Info, modifier = Modifier.testTag(AttendanceTags.SETTLING))
            if (state.lastFixMock) AronBanner(stringResource(R.string.att_mock_warning), kind = BannerKind.Warning)
            if (dayComplete && !boxes) AronBanner(stringResource(R.string.att_day_complete_message), kind = BannerKind.Success)
            if (state.fixFailed && !state.readingFix && !state.busy) {
                AronBanner(
                    stringResource(R.string.att_fix_none), kind = BannerKind.Warning,
                    actionLabel = if (onRefreshFix != null) stringResource(R.string.att_fix_retry) else null, onAction = onRefreshFix,
                )
            }
            LocationCard(state, onRefreshFix, amoStyle, showAccuracy = !statusBoxes || amoStyle || (state.fixAccuracyM?.let { FixQuality.of(it) == FixQuality.Weak } == true))
            if (!boxes) DayLines(state, checkoutAtLabel) // the boxes say the same (screenshots 12, 13): no repeated lines, one STATUS node
            Spacer(Modifier.height(32.dp)) // with the column gap, about 56 to 64 dp between the location card and the message (sr/attendance.png)
            // the reference message once, centred above the two big buttons (screens-sr s3)
            val prompt = when {
                !checkOutPhase && state.showCheckInPrompt -> stringResource(R.string.att_prompt_checkin)
                // screenshots 12 and 13: the checked-out message sits above the amber box as well as above the red button
                checkOutPhase && !dayComplete && (state.checkOutEnabled || statusBoxes) -> stringResource(R.string.att_prompt_checkout)
                boxes && dayComplete -> stringResource(R.string.att_day_complete_message)
                else -> null
            }
            // D-NIGHT-CHECKOUT-01: no check-out before the day's Sales Submit; one tap to the Sales Submit screen
            if (checkOutPhase && !dayComplete && state.needsSalesSubmit) {
                AronBanner(
                    stringResource(if (offline) R.string.att_submit_first_offline else R.string.att_submit_first), kind = BannerKind.Warning,
                    actionLabel = if (onOpenSalesSubmit != null) stringResource(R.string.att_submit_first_open) else null, onAction = onOpenSalesSubmit,
                    modifier = Modifier.testTag(AttendanceTags.SUBMIT_FIRST),
                )
            }
            if (prompt != null) {
                Text(
                    prompt, color = look.ink, fontSize = 16.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag(AttendanceTags.PROMPT).padding(vertical = 8.dp),
                )
            }
            if (boxes) AmoStatusRow(state, checkoutAtLabel, checkOutPhase, dayComplete, srLabels = !amoStyle, onIn = { hold = HOLD_IN }, onOut = { hold = HOLD_OUT })
            else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // green in, red out once open, grey while not available (sr/attendance.png); a tap opens the hold sheet, never commits
                BigAction(
                    stringResource(R.string.att_check_in), AronIcons.Login, { hold = HOLD_IN }, AttendanceTags.CHECK_IN,
                    enabled = !checkOutPhase && state.checkInEnabled && !state.busy, enabledColors = GreenStops, modifier = Modifier.weight(1f),
                )
                BigAction(
                    stringResource(R.string.att_check_out), AronIcons.Logout, { hold = HOLD_OUT }, AttendanceTags.CHECK_OUT,
                    enabled = checkOutPhase && !dayComplete && state.checkOutEnabled && !state.busy, enabledColors = RedStops, modifier = Modifier.weight(1f),
                )
            }
        }
        // the sheet keeps its last kind while it slides out, so the words do not change mid-exit
        var lastHold by remember { mutableStateOf(HOLD_IN) }
        hold?.let { lastHold = it }
        val out = lastHold == HOLD_OUT
        val time = remember(hold) { clock12(dhakaClock(nowIso())) }.let { if (boxes) it else localizedDigits(it) } // R4: the AMO chip keeps Latin digits (screenshots 15, 16)
        val fixLine = state.fixAccuracyM?.let { stringResource(R.string.att_fix_line, localizedNumber(it.toLong())) } ?: stringResource(R.string.att_fix_line_none)
        HoldSheet(
            visible = hold != null,
            title = stringResource(if (out) R.string.att_hold_title_out else R.string.att_hold_title_in),
            icon = if (out) AronIcons.Logout else AronIcons.Login,
            timeText = time, fixLine = fixLine, tint = if (out) LocalAronColors.current.noFill else LocalAronColors.current.yesFill,
            onCancel = { hold = null },
            onConfirmed = { hold = null; if (out) onCheckOut() else onCheckIn() },
            amoStyle = boxes,
            showCancel = !(statusBoxes && !amoStyle), // shots 11, 12: the SR sheet has no "বাতিল"; Back or a tap outside closes it
        )
    }
}

private const val HOLD_IN = "in"
private const val HOLD_OUT = "out"

private val GreenStops = listOf(Color(0xFF00A650), Color(0xFF5CBB8A))
private val RedStops = listOf(Color(0xFFD5484A), Color(0xFFE79B9C))

/** A 32 dp lavender rounded-square tile with a purple 18 dp glyph (sr/attendance.png: user tile #D7D3DF, location tile #C7C3CF). */
@Composable
private fun LeadingTile(glyph: ImageVector, fill: Color) {
    val look = LocalAronLook.current
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(if (look.sunlight) look.silhouette else fill), contentAlignment = Alignment.Center) {
        Icon(glyph, contentDescription = null, tint = look.purple, modifier = Modifier.size(18.dp))
    }
}

/** The user card (sr/attendance.png): a lavender tile with the person glyph, the name line and the route line, over a red rule. */
@Composable
private fun UserCard(title: String, subtitle: String?, amo: Boolean = false) {
    val look = LocalAronLook.current
    val accent = if (amo) look.purple else look.red
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LeadingTile(AronIcons.Person, Color(0xFFD7D3DF))
            Column(Modifier.weight(1f)) {
                Text(title, color = if (amo) look.purple else look.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                if (subtitle != null) Text(subtitle, color = if (amo) look.purple else look.ink, fontSize = 12.sp)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(accent))
    }
}

/** The location card (sr/attendance.png): a pin tile, the coordinates or address, the fix-quality chip and the red refresh icon. */
@Composable
private fun LocationCard(state: AttendanceState, onRefreshFix: (() -> Unit)?, amo: Boolean = false, showAccuracy: Boolean = true) {
    val c = LocalAronColors.current
    val look = LocalAronLook.current
    val reduced = LocalReducedMotion.current
    // one 1,200 ms linear turn of the refresh glyph per read (screens-sr s3 Motion); static under reduced motion
    val spin = remember { Animatable(0f) }
    LaunchedEffect(state.readingFix, reduced) {
        spin.snapTo(0f)
        if (state.readingFix && !reduced) spin.animateTo(360f, tween(AronTokens.Motion.SyncTurnMillis, easing = LinearEasing))
    }
    val refreshLabel = stringResource(R.string.att_refresh)
    val shape = RoundedCornerShape(12.dp)
    // a compact, borderless #D7D7D7 block with a wide soft shadow, one text block of at most two lines (sr/attendance.png)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).shadow(12.dp, shape, ambientColor = Color(0x33000000), spotColor = Color(0x33000000)).clip(shape)
            .background(if (look.sunlight) look.card else if (amo) Color(0xFFE9E6F1) else Color(0xFFD7D7D7)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LeadingTile(AronIcons.Place, Color(0xFFC7C3CF))
        Column(Modifier.weight(1f)) {
            // the address when it is known, else the coordinates in Latin digits on one line (UI-SR-11); the accuracy is a small grey suffix
            val line = state.addressText ?: state.coordinatesText
            if (state.readingFix) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                    ReadingArc(c.textSecondary)
                    Text(stringResource(R.string.att_reading_fix), color = Color(0xFF444444), fontSize = 16.sp, modifier = Modifier.testTag(AttendanceTags.ADDRESS))
                }
            } else {
                Text(
                    line ?: stringResource(R.string.att_location_none),
                    color = if (line != null) Color(0xFF444444) else look.inkMuted, fontSize = 16.sp,
                    modifier = Modifier.testTag(AttendanceTags.ADDRESS),
                )
            }
            state.fixAccuracyM?.let { if (!state.readingFix && showAccuracy) Text(stringResource(R.string.att_accuracy_short, it.toString()), color = look.inkMuted, fontSize = 12.sp) }
        }
        if (onRefreshFix != null) {
            // the re-sample icon in aron.red, as in the reference
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(enabled = !state.readingFix && !state.busy, role = Role.Button, onClick = onRefreshFix)
                    .semantics { contentDescription = refreshLabel }.testTag(AttendanceTags.REFRESH),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AronIcons.Refresh, contentDescription = null, tint = if (state.readingFix || state.busy) look.disabledText else if (amo) look.purple else look.red, modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = spin.value })
            }
        }
    }
}

/**
 * A 20 dp three-quarter arc beside the reading line: one turn per 1.2 s for at most three turns, then it holds (the word
 * carries the meaning; no unbounded loop). Static under reduced motion. The same arc as the kit's busy buttons.
 */
@Composable
private fun ReadingArc(color: Color) {
    val reduced = LocalReducedMotion.current
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(reduced) {
        rotation.snapTo(0f)
        if (!reduced) rotation.animateTo(360f * AronTokens.Motion.SyncMaxTurns, tween(AronTokens.Motion.SyncTurnMillis * AronTokens.Motion.SyncMaxTurns, easing = LinearEasing))
    }
    Canvas(Modifier.size(AronTokens.Size.IconSmall).graphicsLayer { rotationZ = rotation.value }) {
        val w = AronTokens.Stroke.Focus.toPx()
        drawArc(color, startAngle = 0f, sweepAngle = 270f, useCenter = false, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** The day's two lines: when the rep checked in and out (a dot per line: done = check circle, open = hollow), the check-out hint when it is not open yet. */
@Composable
private fun DayLines(state: AttendanceState, checkoutAtLabel: String) {
    val inAt = state.checkedInAt
    val outAt = state.checkedOutAt
    if (inAt == null && outAt == null) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DayRow(
            done = inAt != null,
            title = if (inAt != null) stringResource(R.string.att_checked_in, localizedDigits(clock12(dhakaClock(inAt)))) else stringResource(R.string.att_check_in),
            caption = null, dim = false, tag = if (inAt != null) AttendanceTags.STATUS else null,
        )
        DayRow(
            done = outAt != null,
            title = if (outAt != null) stringResource(R.string.att_checked_out, localizedDigits(clock12(dhakaClock(outAt)))) else stringResource(R.string.att_check_out),
            caption = if (outAt == null && inAt != null && !state.checkOutEnabled && !state.checkOutTimeReached) stringResource(R.string.att_check_out_hint, localizedDigits(clock12(checkoutAtLabel))) else null,
            dim = inAt == null, tag = null,
        )
        // the saved-offline notice appears only once a check-in or check-out is actually stored (not on the idle screen)
        Text(stringResource(R.string.att_offline_saved), color = LocalAronLook.current.inkMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun DayRow(done: Boolean, title: String, caption: String?, dim: Boolean, tag: String?) {
    val c = LocalAronColors.current
    val look = LocalAronLook.current
    val ring = if (dim) look.disabledText else look.inkMuted
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
    ) {
        if (done) {
            Icon(AronIcons.CheckCircle, contentDescription = null, tint = c.success, modifier = Modifier.size(AronTokens.Size.Icon))
        } else {
            Canvas(Modifier.size(AronTokens.Size.Icon)) {
                val w = AronTokens.Stroke.Focus.toPx()
                drawCircle(ring, radius = size.minDimension / 2f - w / 2f, style = Stroke(w))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                title, color = if (dim) look.disabledText else look.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
            )
            if (caption != null) Text(caption, color = look.inkMuted, fontSize = 13.sp)
        }
    }
}

/** The fix-quality chip: word plus icon plus the number (never colour alone): success for good, warning for fair and weak. */
@Composable
private fun FixQualityChip(accuracyM: Int) {
    val c = LocalAronColors.current
    val q = FixQuality.of(accuracyM)
    val container = if (q == FixQuality.Good) c.successContainer else c.warningContainer
    val ink = if (q == FixQuality.Good) c.successOnContainer else c.warningOnContainer
    val icon = if (q == FixQuality.Good) AronIcons.CheckCircle else AronIcons.Warning
    val word = stringResource(when (q) { FixQuality.Good -> R.string.att_fix_good; FixQuality.Fair -> R.string.att_fix_fair; FixQuality.Weak -> R.string.att_fix_weak })
    val label = stringResource(R.string.att_fix_quality, word, localizedNumber(accuracyM.toLong()))
    Pill(container, ink, icon, label)
}

@Composable
private fun Pill(container: Color, ink: Color, icon: ImageVector, label: String) {
    Row(
        Modifier
            .heightIn(min = AronTokens.Size.Chip)
            .drawBehind { drawRoundRect(container, cornerRadius = CornerRadius(AronTokens.Radius.Chip.toPx())) }
            .padding(horizontal = 10.dp, vertical = AronTokens.Space.Xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(AronTokens.Space.L))
        Spacer(Modifier.width(AronTokens.Space.S))
        Text(label, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
    }
}

/** A 44 dp squircle well in `accent.container` with a 24 dp glyph (the tile well of android-glass s6.4). */
@Composable
private fun IconWell(icon: ImageVector, size: Dp = AronTokens.Size.Well) {
    val c = LocalAronColors.current
    val fill = c.accentContainer
    Box(Modifier.size(size).drawBehind { drawRoundRect(fill, cornerRadius = CornerRadius(AronTokens.Radius.Well.toPx())) }, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = c.accentOnContainer, modifier = Modifier.size(AronTokens.Size.Icon))
    }
}

/**
 * One of the two big buttons of the reference (sr/attendance.png): a 100 dp rounded gradient block with the glyph over the label.
 * [enabledColors] are the gradient stops when the action is open; otherwise a grey gradient (solid in Sunlight).
 */
@Composable
private fun BigAction(label: String, glyph: ImageVector, onClick: () -> Unit, tag: String, enabled: Boolean, enabledColors: List<Color>, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    val shape = RoundedCornerShape(12.dp)
    val brush = when {
        look.sunlight -> SolidColor(if (enabled) look.purple else look.disabledFill)
        enabled -> Brush.horizontalGradient(enabledColors)
        else -> Brush.horizontalGradient(listOf(Color(0xFF4F4F4F), Color(0xFFBBBBBB)))
    }
    Box(
        modifier
            .heightIn(min = 100.dp)
            .shadow(if (enabled) 3.dp else 1.dp, shape)
            .clip(shape)
            .background(brush)
            .testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(8.dp)) {
            Icon(glyph, contentDescription = null, tint = if (look.sunlight && !enabled) look.disabledText else Color.White, modifier = Modifier.size(20.dp))
            Text(label, color = if (look.sunlight && !enabled) look.disabledText else Color.White, fontSize = 14.sp, textAlign = TextAlign.Center)
        }
    }
}

/**
 * The hold sheet (screens-sr s3): an in-tree solid Sheet surface over a scrim, with the title and its icon, the time chip
 * from the corrected Dhaka clock, the fix line and the press-and-hold button; a tap on the scrim, Back or "Cancel" closes
 * it without committing. TalkBack users confirm with the long-click action. Motion (android-glass s6.8): the sheet
 * translates up on a spring and down over `motion.base` on exit while the scrim fades in the draw phase (no offscreen
 * layer); reduced motion: a 120 ms fade. Until an overlay host exists the sheet lives in the content slot, so the scrim
 * stops under the host top bar (open issue for core-ui).
 */
@Composable
private fun HoldSheet(visible: Boolean, title: String, icon: ImageVector, timeText: String, fixLine: String, tint: Color, onCancel: () -> Unit, onConfirmed: () -> Unit, amoStyle: Boolean = false, showCancel: Boolean = true) {
    val c = LocalAronColors.current
    val reduced = LocalReducedMotion.current
    val scrim = c.surfaceScrim
    val handle = c.textSecondary.copy(alpha = 0.7f)
    BackHandler(enabled = visible, onBack = onCancel)
    val scrimT by animateFloatAsState(if (visible) 1f else 0f, tween(if (reduced) AronTokens.Motion.Reduced else AronTokens.Motion.Base, easing = LinearEasing))
    AnimatedVisibility(
        visible,
        enter = if (reduced) fadeIn(tween(AronTokens.Motion.Reduced, easing = LinearEasing)) else EnterTransition.None,
        exit = if (reduced) fadeOut(tween(AronTokens.Motion.Reduced, easing = LinearEasing)) else ExitTransition.None,
    ) {
        // the sheet's own enter and exit inside the overlay: a spring translation up, a `motion.base` ease-in down
        val sheetMotion = if (reduced) Modifier else Modifier.animateEnterExit(
            enter = slideInVertically(spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)) { it },
            exit = slideOutVertically(tween(AronTokens.Motion.Base, easing = AronEasing.In)) { it },
        )
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(scrim.copy(alpha = scrim.alpha * scrimT)) }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onCancel),
        ) {
            if (amoStyle) AmoHoldSheetBody(Modifier.align(Alignment.BottomCenter).then(sheetMotion).pointerInput(Unit) { detectTapGestures { } }, title, icon, timeText, tint == c.noFill, onCancel, onConfirmed, showCancel)
            else GlassSurface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .then(sheetMotion)
                    .pointerInput(Unit) { detectTapGestures { } }, // the sheet swallows taps without an actionable node for TalkBack
                kind = GlassKind.Sheet,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(start = AronTokens.Space.L, end = AronTokens.Space.L, bottom = AronTokens.Space.L),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
                ) {
                    Box(Modifier.padding(top = AronTokens.Space.S, bottom = AronTokens.Space.S).size(36.dp, 4.dp).drawBehind { drawRoundRect(handle, cornerRadius = CornerRadius(2.dp.toPx())) })
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                        IconWell(icon)
                        Text(title, style = MaterialTheme.typography.titleLarge, color = c.textPrimary, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                        Pill(c.accentContainer, c.accentOnContainer, AronIcons.Clock, timeText)
                        Text(fixLine, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary, modifier = Modifier.weight(1f))
                    }
                    AronPressAndHoldButton(stringResource(R.string.att_hold_label), onConfirmed, Modifier.testTag(AttendanceTags.HOLD), tint = tint)
                    Text(stringResource(R.string.att_hold_hint), style = MaterialTheme.typography.bodySmall, color = c.textSecondary, textAlign = TextAlign.Center)
                    AronTextButton(stringResource(R.string.att_cancel), onCancel, Modifier.fillMaxWidth())
                }
            }
        }
    }
}


/** The period words of the Bangla check-out hour (strings `att_period_*`; the screen resolves them, the function stays pure). */
internal enum class PeriodOfDay { MORNING, NOON, EVENING, NIGHT }

/**
 * The hour of the configured check-out time for the amber box. English: "5 PM" / "5:30 PM". Bangla (the string adds "টার"): the bare 12-hour
 * number for the afternoon (13:00 to 17:59, so 17:00 stays "5" as in screenshot 12), and a period word where the bare number could be read as another
 * part of the day: "সকাল" from 05:00 to 11:59, "দুপুর 12" at noon, "সন্ধ্যা" from 18:00 to 19:59, "রাত" from 20:00 to 04:59 (midnight reads "রাত 12").
 */
internal fun checkoutAfterLabel(hhmm: String, bangla: Boolean, periodWord: (PeriodOfDay) -> String = { "" }): String = runCatching {
    val (h, m) = hhmm.split(":").map { it.trim().toInt() }
    require(h in 0..23 && m in 0..59)
    val h12 = if (h % 12 == 0) 12 else h % 12
    val body = if (m == 0) "$h12" else "$h12:" + "%02d".format(java.util.Locale.ROOT, m)
    if (bangla) {
        val period = when (h) { in 5..11 -> PeriodOfDay.MORNING; 12 -> PeriodOfDay.NOON; in 13..17 -> null; in 18..19 -> PeriodOfDay.EVENING; else -> PeriodOfDay.NIGHT }
        (period?.let { periodWord(it) + " " } ?: "") + body
    } else body + if (h < 12) " AM" else " PM"
}.getOrDefault(hhmm)

private val DoneGreen = Color(0xFF00642F)
private val DoneRed = Color(0xFFB0001C)
private val WaitOrange = Color(0xFF8A4B00)
// the SR look of shots 11 to 13: brighter, thinner colours than the AMO ones
private val SrDoneGreen = Color(0xFF16A34A)
private val SrDoneRed = Color(0xFFD32F3F)
private val SrWaitOrange = Color(0xFFE8912D)
private val SrGoStops = listOf(Color(0xFF0EA74F), Color(0xFF5FBF8E))
private val SrOutStops = listOf(Color(0xFFCD1D27), Color(0xFFD26B72)) // Apsis 12

/**
 * A dashed status box (a status, not a button): [color] border, icon and text. [sr] is the SR look of shots 12 and 13: a thin dashed outline on the
 * page colour (no white fill), a thin outlined glyph and a regular-weight two-line text.
 */
@Composable
private fun StatusBox(text: String, icon: ImageVector, color: Color, tag: String?, modifier: Modifier = Modifier, sr: Boolean = false, warning: Boolean = false) {
    val look = LocalAronLook.current
    val radius = if (sr) 3.dp else 12.dp
    val shape = RoundedCornerShape(radius)
    Column(
        modifier.heightIn(min = if (sr) 104.dp else 100.dp).clip(shape).then(if (sr) Modifier else Modifier.background(look.card))
            .drawBehind {
                val w = (if (sr) 1.dp else 2.dp).toPx()
                drawRoundRect(if (sr) color.copy(alpha = 0.75f) else color, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), cornerRadius = CornerRadius(radius.toPx()), style = Stroke(w, pathEffect = PathEffect.dashPathEffect(if (sr) floatArrayOf(8f, 6f) else floatArrayOf(14f, 10f))))
            }
            .then(if (tag != null) Modifier.testTag(tag) else Modifier).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        if (sr) ThinStatusGlyph(color, warning) else Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(6.dp))
        Text(text, color = color, fontSize = 14.sp, textAlign = TextAlign.Center, fontWeight = if (sr) FontWeight.Normal else FontWeight.Medium)
    }
}

/** The thin outlined glyph of the SR status boxes (shots 12, 13): a ring with a tick, or a triangle with a bar and a dot for the amber box. Drawn, no bitmap. */
@Composable
private fun ThinStatusGlyph(color: Color, warning: Boolean) {
    Canvas(Modifier.size(28.dp)) {
        val w = 1.6.dp.toPx()
        val st = Stroke(w, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        if (!warning) {
            drawCircle(color, radius = size.minDimension / 2f - w, style = st)
            val tick = androidx.compose.ui.graphics.Path().apply {
                moveTo(size.width * 0.30f, size.height * 0.52f); lineTo(size.width * 0.45f, size.height * 0.66f); lineTo(size.width * 0.72f, size.height * 0.36f)
            }
            drawPath(tick, color, style = st)
        } else {
            val tri = androidx.compose.ui.graphics.Path().apply {
                moveTo(size.width * 0.5f, size.height * 0.10f); lineTo(size.width * 0.94f, size.height * 0.88f); lineTo(size.width * 0.06f, size.height * 0.88f); close()
            }
            drawPath(tri, color, style = st)
            drawLine(color, Offset(size.width * 0.5f, size.height * 0.38f), Offset(size.width * 0.5f, size.height * 0.62f), w, StrokeCap.Round)
            drawCircle(color, radius = w * 0.7f, center = Offset(size.width * 0.5f, size.height * 0.74f))
        }
    }
}

/**
 * The two tiles under the message (screenshots 14 to 16): before check-in a green Check In and a grey Check Out; after it a dashed
 * "check-in done" box and either the dashed orange "active after <time>" box or the red Check Out; at the end the two "Already" boxes.
 */
@Composable
private fun AmoStatusRow(state: AttendanceState, checkoutAtLabel: String, checkOutPhase: Boolean, dayComplete: Boolean, srLabels: Boolean, onIn: () -> Unit, onOut: () -> Unit) {
    val look = LocalAronLook.current
    val bangla = LocalAppLanguage.current == AppLanguage.BN
    val morning = stringResource(R.string.att_period_morning); val noon = stringResource(R.string.att_period_noon); val evening = stringResource(R.string.att_period_evening); val night = stringResource(R.string.att_period_night)
    val green = if (srLabels) SrDoneGreen else look.primaryStart ?: DoneGreen
    val red = if (srLabels) SrDoneRed else look.stopFill ?: DoneRed
    val inStops = if (srLabels) SrGoStops else listOf(green, green) // shot 11: the vendor check-in tile is the bright green gradient
    val outStops = if (srLabels) SrOutStops else listOf(red, red)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        when {
            dayComplete -> {
                StatusBox(stringResource(if (srLabels) R.string.att_sr_in_done else R.string.att_amo_already_in), AronIcons.CheckCircle, green, AttendanceTags.STATUS, Modifier.weight(1f), sr = srLabels)
                StatusBox(stringResource(if (srLabels) R.string.att_sr_out_done else R.string.att_amo_already_out), AronIcons.CheckCircle, red, AttendanceTags.CHECKED_OUT, Modifier.weight(1f), sr = srLabels)
            }
            checkOutPhase -> {
                StatusBox(stringResource(if (srLabels) R.string.att_sr_in_done else R.string.att_amo_in_done), AronIcons.CheckCircle, green, AttendanceTags.STATUS, Modifier.weight(1f), sr = srLabels)
                // open: the red Check Out; before the configured time (or the Sales Submit gate) the dashed orange box says when
                if (state.checkOutEnabled && !state.busy) BigAction(
                    stringResource(R.string.att_check_out), AronIcons.Logout, onOut, AttendanceTags.CHECK_OUT, enabled = true, enabledColors = outStops, modifier = Modifier.weight(1f),
                ) else if (state.checkOutTimeReached) BigAction(
                    // the time has passed: something else holds check-out (Sales Submit first, a busy flow); the notice above says what
                    stringResource(R.string.att_check_out), AronIcons.Logout, {}, AttendanceTags.CHECK_OUT, enabled = false, enabledColors = outStops, modifier = Modifier.weight(1f),
                ) else StatusBox(
                    stringResource(if (srLabels) R.string.att_sr_out_after else R.string.att_amo_out_after, localizedDigits(checkoutAfterLabel(checkoutAtLabel, bangla) { when (it) { PeriodOfDay.MORNING -> morning; PeriodOfDay.NOON -> noon; PeriodOfDay.EVENING -> evening; PeriodOfDay.NIGHT -> night } })), AronIcons.Warning, if (look.sunlight) look.ink else if (srLabels) SrWaitOrange else WaitOrange,
                    AttendanceTags.CHECK_OUT, Modifier.weight(1f), sr = srLabels, warning = true,
                )
            }
            else -> {
                BigAction(
                    stringResource(R.string.att_check_in), AronIcons.Login, onIn, AttendanceTags.CHECK_IN, enabled = state.checkInEnabled && !state.busy,
                    enabledColors = inStops, modifier = Modifier.weight(1f),
                )
                BigAction(stringResource(R.string.att_check_out), AronIcons.Logout, {}, AttendanceTags.CHECK_OUT, enabled = false, enabledColors = outStops, modifier = Modifier.weight(1f))
            }
        }
    }
}

/**
 * The AMO hold sheet (screenshots 15, 16): a white sheet with rounded top corners and a grey handle, the heading and a bordered time chip
 * in the colour of the action (green in, red out), and the half-dome hold button. A tap on the scrim, Back or "Cancel" closes it.
 */
@Composable
private fun AmoHoldSheetBody(modifier: Modifier, title: String, icon: ImageVector, timeText: String, out: Boolean, onCancel: () -> Unit, onConfirmed: () -> Unit, showCancel: Boolean = true) {
    val look = LocalAronLook.current
    val color = if (out) (look.stopFill ?: DoneRed) else (look.primaryStart ?: DoneGreen)
    val light = if (look.sunlight) color else if (out) Color(0xFFF2A0A8) else Color(0xFF8FD6AE)
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(look.card)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag(AttendanceTags.SHEET),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(look.underline))
        Text(title, color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp))
        Row(
            Modifier.padding(top = 12.dp, bottom = 20.dp).clip(RoundedCornerShape(10.dp)).border(1.5.dp, color, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(AronIcons.Clock, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            Text(timeText, color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
        com.aktcl.aron.core.ui.aron.AronDomeHoldButton(stringResource(R.string.att_hold_label), icon, light, color, onConfirmed, Modifier.testTag(AttendanceTags.HOLD).padding(horizontal = 32.dp))
        if (showCancel) com.aktcl.aron.core.ui.AronTextButton(stringResource(R.string.att_cancel), onCancel, Modifier.fillMaxWidth()) else Spacer(Modifier.height(24.dp))
    }
}
