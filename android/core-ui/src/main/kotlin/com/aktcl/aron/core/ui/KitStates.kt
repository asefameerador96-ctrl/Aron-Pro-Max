package com.aktcl.aron.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.ui.unit.sp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Confirm dialog: a green yes and a red no, both at least 48 dp; [onDismiss] covers Back and tapping outside. */
@Composable
fun AronConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    /** The old SR's question box (manual 29, 32): a warning triangle over a centred blue sentence, the question in black, and the green yes then the red no side by side. */
    manual: Boolean = false,
) {
    val c = LocalAronColors.current
    // G1 (SR parity): inside the SR app every confirm wears the vendor's box
    if (manual || LocalSrManualLook.current) {
        AronManualDialog(ManualDialogKind.Warning, title, message, confirmLabel, onConfirm, dismissLabel, onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceSolid, titleContentColor = c.textPrimary, textContentColor = c.textPrimary,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { AronYesButton(confirmLabel, onConfirm) },    // yes is green, no is red (owner 2026-10-17)
        dismissButton = { AronNoButton(dismissLabel, onDismiss) },
    )
}

/** True inside the SR app: shared pieces that exist in two looks (the printer-connected sentence) wear the old SR's; AMO and TSO leave it false. */
val LocalSrManualLook = androidx.compose.runtime.staticCompositionLocalOf { false }

/** The icon over the sentence of the old SR's boxes: the yellow triangle (sure?), the blue "i" (question) or the green tick (done), manual 28 and 29. */
enum class ManualDialogKind { Warning, Info, Success }

/** The vendor dialog palette (SR manual 28, 29, 65): a light-blue sentence, a bright yellow triangle, a blue info disc, a green tick, square bright green and red buttons. */
object ManualDialogColors {
    val Title = Color(0xFF1565C0)
    val Triangle = Color(0xFFFFC107)
    val InfoDisc = Color(0xFF2197F1)
    val Tick = Color(0xFF4CAF50)
    val Yes = Color(0xFF4CAF50)
    val No = Color(0xFFF44336)
    val ButtonRadius = 6.dp
    /** The lavender sheet of the vendor's quantity dialog (Material container #ECE6F0); the question boxes stay white. */
    val Sheet = Color(0xFFECE6F0)
}

/**
 * The old SR's dialog (manual 19, 28, 29, 32): a white rounded box, the kind's icon, a centred light-blue sentence in regular weight, an optional
 * black line under it, and the small square green yes then the red no (or the single green ওকে) at the bottom right. [dismissLabel] null makes it a
 * one-button box; [dismissable] false answers only through the buttons (a tap outside never answers a save or print question).
 */
@Composable
fun AronManualDialog(
    kind: ManualDialogKind,
    title: String?,
    message: String?,
    confirmLabel: String,
    onConfirm: () -> Unit,
    dismissLabel: String? = null,
    onDismiss: () -> Unit = {},
    dismissable: Boolean = true,
    messageTag: String? = null,
) {
    val c = LocalAronColors.current
    val (icon, tint) = when (kind) {
        ManualDialogKind.Warning -> AronIcons.Warning to ManualDialogColors.Triangle
        ManualDialogKind.Info -> AronIcons.Info to ManualDialogColors.InfoDisc
        ManualDialogKind.Success -> AronIcons.CheckCircle to ManualDialogColors.Tick
    }
    val titleInk = if (c.sunlight) c.accentOnContainer else ManualDialogColors.Title
    androidx.compose.ui.window.Dialog(
        onDismissRequest = if (dismissable) onDismiss else ({}),
        properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = dismissable, dismissOnClickOutside = dismissable, usePlatformDefaultWidth = false),
    ) {
        // Apsis (shots 28, 29): the box is 79 % of the screen width with a round 23 dp corner, a 28 dp icon, the title in regular blue 19.5 sp, a message
        // alone in bold blue 16.5 sp, a black body 15 sp, and 66 x 41 dp square buttons at the bottom end
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth(SrDim.DialogWidthFraction).clip(androidx.compose.foundation.shape.RoundedCornerShape(SrDim.DialogRadius)).background(c.surfaceSolid).padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(SrDim.DialogIcon + 8.dp))
            if (title != null) Text(title, color = titleInk, fontSize = SrType.DialogTitle.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            if (message != null) Text(message, color = if (title == null) titleInk else c.textPrimary, fontSize = (if (title == null) SrType.DialogMessage else SrType.DialogBody).sp, fontWeight = if (title == null) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().then(if (messageTag != null) Modifier.testTag(messageTag) else Modifier))
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                ManualSquareButton(confirmLabel, ManualDialogColors.Yes, onConfirm)
                if (dismissLabel != null) ManualSquareButton(dismissLabel, ManualDialogColors.No, onDismiss)
            }
        }
        }
    }
}

/** A small square-cornered, bright, white-label button of the vendor's dialogs (G1); 48 dp tall hit area. */
@Composable
fun ManualSquareButton(text: String, fill: Color, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier.alpha(if (enabled) 1f else 0.45f).heightIn(min = MinTouch)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // 66 x 41 dp drawn (Apsis 58 x 36 at 360 dp), inside the 48 dp touch height; a soft shadow as the vendor's buttons
        Box(
            Modifier.widthIn(min = SrDim.DialogButtonW).heightIn(min = SrDim.DialogButtonH)
                .shadow(2.dp, androidx.compose.foundation.shape.RoundedCornerShape(ManualDialogColors.ButtonRadius))
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(ManualDialogColors.ButtonRadius))
                .background(fill).padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Text(text, color = Color.White, fontSize = SrType.DialogButton.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal, textAlign = TextAlign.Center) }
    }
}

/** The vendor's yellow-to-orange gradient (Apsis এডিট, বাতিল, Collect DRP): one pair of colours for every amber action of the SR. */
val ManualAmberBrush: Brush = Brush.horizontalGradient(listOf(Color(0xFFFFBA00), Color(0xFFF59A00)))

/** A small-radius rectangle filled with a gradient [brush] and a white label, as the vendor's in-dialog and in-page gradient buttons (G4). */
@Composable
fun ManualGradientButton(
    text: String, brush: Brush, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier.alpha(if (enabled) 1f else 0.45f).heightIn(min = SrDim.ButtonHeight)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(ManualDialogColors.ButtonRadius))
            .background(brush)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            leading?.invoke()
            Text(text, color = Color.White, fontSize = SrType.Button.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal, textAlign = TextAlign.Center)
        }
    }
}

/** Information dialog with one button. */
@Composable
fun AronInfoDialog(title: String, message: String, okLabel: String, onDismiss: () -> Unit) {
    val c = LocalAronColors.current
    if (LocalSrManualLook.current) {
        AronManualDialog(ManualDialogKind.Info, title, message, okLabel, onDismiss, null, onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceSolid, titleContentColor = c.textPrimary, textContentColor = c.textPrimary,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch)) { Text(okLabel) } },
    )
}

/**
 * Empty list or empty day (android-glass s6.11): a 96 dp illustration (an `accent.container` circle with a 40 dp
 * `accent.onContainer` glyph), the title in `type.heading` centred, the body at most 280 dp wide, an optional action, and
 * a "synced at" caption so an empty list is not mistaken for a stale one.
 */
@Composable
fun AronEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    icon: ImageVector = AronIcons.Search,
    syncedAt: String? = null,
) {
    val c = LocalAronColors.current
    CenteredState(title, hint, actionLabel, onAction, modifier, c.textPrimary, icon, c.accentContainer, c.accentOnContainer, syncedAt)
}

/** Error state: what went wrong in words, with a retry action. Never shows a raw code to the user. */
@Composable
fun AronErrorState(message: String, retryLabel: String, onRetry: () -> Unit, modifier: Modifier = Modifier, hint: String? = null) {
    val c = LocalAronColors.current
    // 7:1 key-figure ink for the words: the danger red is only 3:1 (docs/32 s2a item 3); the glyph carries the danger colour
    CenteredState(message, hint, retryLabel, onRetry, modifier, c.textPrimary, AronIcons.Warning, c.dangerContainer, c.dangerOnContainer, null)
}

/** The 96 dp vector of an empty or error state: a disc with a 40 dp glyph. Decorative; the title carries the meaning. */
@Composable
fun AronIllustration(icon: ImageVector, disc: Color, glyph: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(AronTokens.Size.Illustration).drawBehind { drawCircle(disc) }, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = glyph, modifier = Modifier.size(AronTokens.Size.IllustrationGlyph))
    }
}

@Composable
private fun CenteredState(
    title: String, hint: String?, actionLabel: String?, onAction: (() -> Unit)?, modifier: Modifier, titleColor: Color,
    icon: ImageVector, disc: Color, glyph: Color, syncedAt: String?,
) {
    val c = LocalAronColors.current
    Column(
        modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.Xl, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M, Alignment.CenterVertically),
    ) {
        AronIllustration(icon, disc, glyph)
        Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 280.dp))
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 280.dp))
        if (actionLabel != null && onAction != null) AronSecondaryButton(actionLabel, onAction, Modifier.widthIn(max = 280.dp))
        if (syncedAt != null) Text(androidx.compose.ui.res.stringResource(R.string.core_ui_chip_synced_at, syncedAt), style = MaterialTheme.typography.bodySmall, color = c.textSecondary, textAlign = TextAlign.Center)
    }
}

/**
 * Loading skeleton (android-glass s6.11): while [visible], the content is covered by a `state.skeleton` block of its own
 * geometry (`radius.chip`), with a 40 percent-wide `state.skeleton.sweep` band that crosses twice (1.2 s per cycle) and
 * then holds; no sweep under reduced motion, on tier C or in sunlight. Read in the draw phase only.
 */
@Composable
fun Modifier.skeleton(visible: Boolean): Modifier {
    if (!visible) return this
    val c = LocalAronColors.current
    val reduced = LocalReducedMotion.current
    val tier = LocalGlassTier.current
    val sweep = c.stateSkeletonSweep.alpha > 0f && !reduced && tier != GlassTier.C
    val progress = remember { Animatable(0f) }
    LaunchedEffect(sweep) {
        if (sweep) {
            progress.snapTo(0f)
            progress.animateTo(AronTokens.Motion.SkeletonMaxCycles.toFloat(), tween(AronTokens.Motion.SkeletonCycleMillis * AronTokens.Motion.SkeletonMaxCycles, easing = LinearEasing))
        }
    }
    val fill = c.stateSkeleton; val band = c.stateSkeletonSweep
    // the hidden content's words must not reach TalkBack either: the block has no semantics while it is a skeleton
    return clearAndSetSemantics { }.drawWithContent {
        // the content underneath is not drawn: a skeleton has the geometry of the real thing, not its words
        val r = CornerRadius(AronTokens.Radius.Chip.toPx())
        drawRoundRect(fill, cornerRadius = r)
        if (sweep) {
            val bandW = size.width * AronTokens.Alpha.SkeletonBand
            val cycle = progress.value - progress.value.toInt()
            val x = -bandW + (size.width + bandW) * (if (progress.value >= AronTokens.Motion.SkeletonMaxCycles) 1f else cycle)
            val brush = Brush.horizontalGradient(listOf(band.copy(alpha = 0f), band, band.copy(alpha = 0f)), startX = x, endX = x + bandW)
            drawRoundRect(brush, cornerRadius = r)
        }
    }
}

/**
 * Press-and-hold button for destructive or irreversible actions (Sales Submit, delete): [onConfirmed] fires only after
 * the finger has stayed down for [holdMillis]; lifting early, disabling or leaving composition cancels. TalkBack users
 * get a long-click action instead of a hold. It is a primary action, so 56 dp. The fill shows progress (draw phase only).
 */
@Composable
fun AronPressAndHoldButton(text: String, onConfirmed: () -> Unit, modifier: Modifier = Modifier, holdMillis: Int = AronTokens.Motion.Hold, enabled: Boolean = true, tint: Color? = null) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val currentOnConfirmed by rememberUpdatedState(onConfirmed)
    val currentEnabled by rememberUpdatedState(enabled)
    val c = LocalAronColors.current
    val trackColor = if (enabled) c.accentContainer else c.stateDisabledFill
    val ringColor = if (enabled) (tint ?: c.accent) else c.stateDisabledLabel
    val barColor = tint ?: c.accent
    val textColor = if (enabled) c.accentOnContainer else c.stateDisabledLabel
    val ring = if (c.sunlight) AronTokens.Stroke.SunlightHairline else AronTokens.Stroke.Strong
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = AronTokens.Touch.Primary)
            .aronFocusRing(AronTokens.ButtonShape)
            .clip(AronTokens.ButtonShape)
            .drawBehind {
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(trackColor, cornerRadius = r)
                val w = ring.toPx()
                drawRoundRect(ringColor, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r.x - w / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                // progress is a bar along the bottom edge, never a translucent fill under the label (docs/32 s2a item 1)
                val h = AronTokens.Space.S.toPx()
                drawRect(barColor, topLeft = Offset(0f, size.height - h), size = Size(size.width * progress.value, h))
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (!enabled) disabled()
                onLongClick(label = text) { if (currentEnabled) { currentOnConfirmed(); true } else false }
            }
            .pointerInput(enabled, holdMillis) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    val job = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(holdMillis))
                        if (currentEnabled) currentOnConfirmed()
                        progress.snapTo(0f)
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        // runs on early lift AND when this block is cancelled by a key change or leaving composition
                        if (progress.value < 1f) { job.cancel(); scope.launch { progress.snapTo(0f) } }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = textColor, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(start = AronTokens.Space.Xl, end = AronTokens.Space.Xl, top = AronTokens.Space.M, bottom = AronTokens.Space.M + AronTokens.Space.S))
    }
}
