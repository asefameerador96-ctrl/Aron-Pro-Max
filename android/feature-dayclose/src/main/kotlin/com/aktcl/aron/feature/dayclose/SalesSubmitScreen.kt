package com.aktcl.aron.feature.dayclose

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronConfirmDialog
import com.aktcl.aron.core.ui.AronEasing
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronNoButton
import com.aktcl.aron.core.ui.AronYesButton
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronDataTable
import com.aktcl.aron.core.ui.aron.AronHoldButton
import com.aktcl.aron.core.ui.aron.AronNoticeCard
import com.aktcl.aron.core.ui.aron.AronSheet
import com.aktcl.aron.core.ui.aron.AronTextButton as AronLinkButton
import com.aktcl.aron.core.ui.aron.AronPrimaryButton
import com.aktcl.aron.core.ui.aron.AronStatusDot
import com.aktcl.aron.core.ui.aron.ButtonGlyph
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.LocalReducedMotion
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.UiLocale

/** What the Sales Submit screen shows after the submit was tapped. */
enum class SubmitProgress { Idle, Queued, Settled }

object SalesSubmitTags {
    /** The press-and-hold button of the hold step (the bar primary opens it; the hold commits). */
    const val HOLD = "submit_hold"
    /** D-NIGHT-DAYCLOSE-01 (b): the listed rejected rows. */
    const val REJECTED = "submit_rejected"

    /** D-SRFIX-03: the closed list of old refused non-money records. */
    const val DISMISSED = "submit_dismissed"
    const val READ_FAILED = "submit_read_failed"
    const val SHOW_MORE = "submit_show_more"
    const val SUPPORT = "submit_support"
    const val UNSEEN_BUTTON = "submit_unseen_button"
    const val SEEN_BUTTON = "submit_seen_button"
    const val SEND_AGAIN = "submit_send_again"
}

/** The least width of the count columns of the reconciliation table on a 328 dp content width (screens-sr s11); a wider count grows its column. */
private val CountColumn = 64.dp

private val OnlineGreen = Color(0xFF3BA346)
private val OkInk = Color(0xFF1F7A2E)
private val WarnInk = Color(0xFF9A5B00)
private val NoticeFill = Color(0xFFE6C8CA)

/** From `fontScale.vertical` the table stacks each row's counts under its item (screens-sr s0: numbers never wrap or clip). */
@Composable
private fun tableStacked(): Boolean = LocalDensity.current.fontScale >= AronTokens.Size.VerticalFontScale

/**
 * Sales Submit (F-SR-034/035; PARITY-SPEC sr/sales-submit.png): the device status at the end of the first line (green dot and word),
 * the purple-headed reconciliation table (item, device, server; a waiting or mismatching row carries its word), the gate notices
 * (the mismatch notice carries "Sync again"), the red sync-before-submit notice, then the full-width "Sync data" and "Submit sales"
 * buttons. The primary never commits on its tap: it opens the hold step, and [onSubmit] fires only when the press-and-hold
 * completes. Submit is enabled only by [SubmitGate]; offline the primary says the submit will go when the phone connects (the
 * submit is queued as the last event of the day, [SalesSubmitRules]); once the server has settled the submit the table gives way
 * to the success state (the record count and the check-out reminder).
 */
@Composable
fun SalesSubmitScreen(
    online: Boolean,
    counts: List<CountRow>,
    gate: SubmitGate,
    progress: SubmitProgress,
    typeLabel: (String) -> String,
    onSync: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    syncing: Boolean = false,
    /** The Dhaka time of the last server contact (pre-formatted, localised digits), beside the status when known. */
    lastContactText: String? = null,
    /** DISPLAY ONLY: record types shown as one table row (see [SubmitDisplay]); null keeps one row per type. The gate and the submit never see it. */
    rowGroups: List<List<String>>? = null,
    /** DISPLAY ONLY: without [rowGroups], show the legacy five rows (outlet, sale, stock, QC, promotion) instead of one row per record type; the gate never sees it. */
    legacyFiveRows: Boolean = true,
    /** D-NIGHT-DAYCLOSE-01 (b): the refused, held and retry rows of the phone's ack registry, listed with type, memo or outlet, reason and outcome. */
    rejected: List<RejectedRow> = emptyList(),
    /** D-SRFIX-03: old refused non-money records, behind a link under the list. */
    dismissed: List<RejectedRow> = emptyList(),
    /** D-AGATE-04: records the rep marked as seen (out of the count, still listed under a closed link). */
    seen: List<RejectedRow> = emptyList(),
    /** D-AGATE-04: the read of the refused records failed: say so and offer [onRetryRead]; never show a quiet zero. */
    rejectedReadFailed: Boolean = false,
    onRetryRead: () -> Unit = {},
    /** D-AGATE-04: "seen" and "send again" for a listed record; null hides the button (a host that cannot act). */
    onMarkSeen: ((String) -> Unit)? = null,
    onMarkAllSeen: ((List<String>) -> Unit)? = null,
    onSendAgain: ((String) -> Unit)? = null,
    /** D-AGATE-04 round 2: undo of "seen". */
    onMarkUnseen: ((String) -> Unit)? = null,
    /** D-AGATE-04 round 2: one tap from a refused entry to the support file (the host opens Support, whose file already carries the refused records). */
    onSupport: (() -> Unit)? = null,
    /** D-AGATE-04 round 2: refused rows beyond the page the list reads, and the button that reads more. */
    refusedNotShown: Int = 0,
    onShowMore: (() -> Unit)? = null,
    /** D-AGATE-04: the phone's true send state, for one status line. */
    outbox: OutboxStates? = null,
    /** A digest has answered for the date; null infers it from the counts (a known server column). Before it: "Nothing to compare yet". */
    serverKnown: Boolean? = null,
    /** The business date on screen; a listed row of another date shows its date. */
    today: String? = null,
    /** Row 66 (AMO): the due warning and the success message are modal dialogs over the table, as the vendor shows them; the SR keeps its own. */
    vendorDialogs: Boolean = false,
    /**
     * The SR's dues flow (manual 40): no inline dues box (the dialog asks on Submit), and that dialog states the count AND the amount owed. SR only:
     * the AMO also sets [vendorDialogs] and keeps its inline box, which is where it shows the amount (lead gate finding 4).
     */
    srDuesInDialog: Boolean = false,
    /** SRM-B-29: with [vendorDialogs], the check-out hint stays under the table once the success modal is closed (the SR; the AMO keeps its own). */
    checkoutHint: Boolean = false,
    /** SRM-B-25: the business figures (device vs server) in place of the record-count rows; the gate notices above still name any record-count mismatch. */
    business: BusinessTotals? = null,
    serverBusiness: BusinessTotals? = null,
    categoryLabel: (String) -> String = { it },
    /** AMO (screenshot 65): the Sales submit button is grey until the day is synced, then the AMO navy (white label 7:1); the SR and TSO keep the primary button. */
    blueSubmit: Boolean = false,
    /** SR parity D68 (manual 40): Submit stays grey until "Sync data" has completed in this visit ([syncedThisVisit]); off for the AMO and TSO. */
    requireSyncFirst: Boolean = false,
    syncedThisVisit: Boolean = false,
) {
    // A type the host has no label for (memo_line, day_submit, ...) still reads in words, never as its wire name (checker)
    val known = recordTypeLabels()
    val res = androidx.compose.ui.platform.LocalContext.current.resources
    // used by the server-more notes and the rejected list (the table and the gate notices keep the host's own labels)
    // the table and the notices: the host's word, else the screen's own word for a housekeeping type, else the key as given (never a made-up phrase)
    val shownLabel: (String) -> String = { t -> typeLabel(t).takeIf { it != t } ?: known[t] ?: t }
    val wordLabel: (String) -> String = { t -> typeLabel(t).takeIf { it != t } ?: known[t] ?: res.getString(R.string.submit_type_other, t) }
    val look = LocalAronLook.current
    val bn = LocalAppLanguage.current == AppLanguage.BN
    var hold by rememberSaveable { mutableStateOf(false) }
    var duesAsk by rememberSaveable { mutableStateOf(false) }
    var successShown by rememberSaveable { mutableStateOf(progress == SubmitProgress.Idle || progress == SubmitProgress.Queued) } // shown only for a submit that settles while this screen is on
    // SR: only a refusal of this phone that is not a harmless repeat (attendance already given, an identical replay) is worth a dialog
    val srRefused = rejected.filter { it.fromThisPhone && it.code !in BenignCodes }
    var srRefusedShown by rememberSaveable { mutableStateOf(true) }
    val canSubmit = gate.enabled && progress == SubmitProgress.Idle && (!requireSyncFirst || syncedThisVisit)
    // the hold step closes itself once the submit is no longer possible (an effect, not a write during composition)
    LaunchedEffect(canSubmit) { if (!canSubmit) { hold = false; duesAsk = false } }
    val reason = when {
        progress == SubmitProgress.Queued -> stringResource(R.string.submit_reason_queued)
        progress == SubmitProgress.Settled || gate.blocks.any { it == SubmitBlock.AlreadySubmitted } -> stringResource(R.string.submit_blocked_done)
        gate.blocks.any { it is SubmitBlock.Unsynced } -> stringResource(R.string.submit_reason_unsynced)
        gate.blocks.any { it is SubmitBlock.CountMismatch } -> stringResource(R.string.submit_reason_mismatch)
        else -> stringResource(R.string.submit_reason_unsynced)
    }
    Box(modifier.fillMaxSize().background(look.page)) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(if (srDuesInDialog) 8.dp else AronTokens.Space.Screen), // Apsis 40: the table runs nearly edge to edge
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        ) {
            // device status: derived from the last server contact
            AronStatusDot(
                stringResource(R.string.submit_status_title), stringResource(if (online) R.string.submit_status_online else R.string.submit_status_offline), online,
                Modifier.fillMaxWidth(),
            )
            if (progress == SubmitProgress.Settled && !vendorDialogs) {
                // the day is closed: the success state replaces the table (screens-sr s11)
                SettledState(counts.sumOf { it.device })
            } else {
                if (progress == SubmitProgress.Queued) NoticeCard(stringResource(R.string.submit_queued), Notice.Info)
                // the gate: the sync-before-submit notice and a mismatch are warnings, never silent; notes inform
                val mismatches = gate.blocks.filterIsInstance<SubmitBlock.CountMismatch>()
                gate.blocks.filter { it !is SubmitBlock.CountMismatch }.forEach { b -> NoticeCard(blockText(b, shownLabel), Notice.Warning) }
                if (mismatches.isNotEmpty()) {
                    // one notice names every mismatch (never silent) and offers the sync again; the table row carries the same word
                    val lines = mismatches.map { blockText(it, shownLabel) }
                    AronNoticeCard(
                        lines.joinToString(separator = "\n"),
                        action = if (SalesSubmitRules.syncButtonEnabled(online, syncing)) stringResource(R.string.submit_sync_again) else null, onAction = onSync,
                    )
                }
                // D-NIGHT-DAYCLOSE-01 (b): the rows themselves, not a bare count, whether or not a digest has run
                if (rejectedReadFailed) {
                    AronNoticeCard(
                        stringResource(R.string.submit_read_failed), action = stringResource(R.string.submit_read_retry), onAction = onRetryRead,
                        modifier = Modifier.testTag(SalesSubmitTags.READ_FAILED),
                    )
                    // the rep is never left without a way to report it: the Support screen sends the phone's file
                    if (onSupport != null) androidx.compose.material3.TextButton(onClick = { onSupport.invoke() }, modifier = Modifier.testTag(SalesSubmitTags.SUPPORT)) {
                        Text(stringResource(R.string.submit_send_to_support), color = look.purple)
                    }
                } else if (srDuesInDialog) {
                    // the SR (Apsis 40): no list. A truly refused sale of this phone shows as one dialog (below); a benign duplicate and rows of another phone or install never show (the support log keeps all)
                    // so no count note either: what is left when nothing was truly refused is a repeat the server already holds (yesterday's second check-in)
                    Unit
                } else if (rejected.isNotEmpty()) RejectedList(rejected, wordLabel, bn, today, onMarkSeen, onSendAgain, onSupport)
                else gate.notes.forEach { n -> NoticeCard(blockText(n, shownLabel), Notice.Info) }
                if (dismissed.isNotEmpty() && !srDuesInDialog) DismissedList(dismissed, wordLabel, today, R.string.submit_dismissed_title, null, onSendAgain)
                if (seen.isNotEmpty() && !srDuesInDialog) DismissedList(seen, wordLabel, today, R.string.submit_seen_title, onMarkUnseen, onSendAgain)
                // the list is paged: say how many refused records are not shown yet (the banner count already includes them)
                if (refusedNotShown > 0 && onShowMore != null) {
                    androidx.compose.material3.TextButton(onClick = onShowMore, modifier = Modifier.testTag(SalesSubmitTags.SHOW_MORE)) {
                        Text(stringResource(R.string.submit_show_more, localizedNumber(refusedNotShown.toLong())), color = look.purple)
                    }
                }
                // the phone's true send state in one line (the table's server column is hidden until the server compares)
                // the vendor screen has no send-state line (manual 40); the SR keeps the table and the notices only
                if (!srDuesInDialog) outbox?.let { o -> if (o.total > 0) NoticeCard(stringResource(R.string.submit_send_state, localizedNumber(o.acked.toLong()), localizedNumber((o.pending + o.inFlight).toLong()), localizedNumber((o.rejected + o.quarantined).toLong())), Notice.Info) }
                // (a): a server count above the phone's is information (other phones, earlier installs of this login), never a mismatch
                val extras = counts.filter { it.serverExtra > 0 }
                if (extras.isNotEmpty() && !srDuesInDialog) { // the SR never sees the other-install line (support keeps it)
                    NoticeCard(
                        extras.map { stringResource(R.string.submit_server_more, localizedNumber(it.serverExtra.toLong()), wordLabel(it.recordType)) }.joinToString("\n"),
                        Notice.Info,
                    )
                }
                // P-SR2 (manual 40): the SR's screen has no warning box for dues; it asks in the dialog, with the amount, when Submit is tapped (the AMO keeps the box)
                if (!srDuesInDialog) gate.duesWarning?.let { d ->
                    val money = Formats.money(d.outstandingMtk, if (bn) UiLocale.BN else UiLocale.EN)
                    NoticeCard(stringResource(R.string.submit_dues_warning, localizedNumber(d.retailersWithDues.toLong()), money), Notice.Warning)
                }
                if (business != null) BusinessTable(business, serverBusiness, shownLabel, categoryLabel, serverColumnAlways = srDuesInDialog)
                // until the server's business figures exist the record-count check (device = server) stays on screen beside the figures
                if (business == null || (serverBusiness == null && !srDuesInDialog)) CountsTable(
                    if (rowGroups == null && legacyFiveRows) SubmitDisplay.legacyFive(counts).ifEmpty { SubmitDisplay.views(counts, null) } else SubmitDisplay.views(counts, rowGroups), shownLabel,
                    serverKnown = serverKnown ?: counts.any { it.server != null },
                )
                if (progress == SubmitProgress.Idle) { Spacer(Modifier.height(AronTokens.Space.M)); NoticeCard(stringResource(R.string.submit_info), Notice.Warning) }
                if (checkoutHint && vendorDialogs && progress == SubmitProgress.Settled) {
                    Text(stringResource(R.string.submit_success_checkout), style = MaterialTheme.typography.bodyMedium, color = look.inkMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
            }
            AronPrimaryButton(
                stringResource(R.string.submit_sync), onSync, Modifier.fillMaxWidth(),
                enabled = SalesSubmitRules.syncButtonEnabled(online, syncing), glyph = ButtonGlyph.Sync,
            )
            if (blueSubmit) BlueSubmitButton(
                stringResource(if (canSubmit && !online) R.string.submit_button_offline else R.string.submit_button), { if (gate.duesWarning != null) duesAsk = true else if (srDuesInDialog) onSubmit() else hold = true },
                Modifier.fillMaxWidth(), enabled = canSubmit,
            ) else AronPrimaryButton(
                stringResource(if (canSubmit && !online) R.string.submit_button_offline else R.string.submit_button), { if (gate.duesWarning != null) duesAsk = true else if (srDuesInDialog) onSubmit() else hold = true },
                Modifier.fillMaxWidth(), enabled = canSubmit, glyph = ButtonGlyph.Submit,
            )
            if (!canSubmit && !srDuesInDialog) Text(reason, style = MaterialTheme.typography.bodySmall, color = look.inkMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        if (srDuesInDialog && srRefused.isNotEmpty() && srRefusedShown) {
            val first = srRefused.first()
            val why = (if (bn) first.reasonBn ?: first.reasonEn else first.reasonEn ?: first.reasonBn) ?: reasonOfCode(first.code)
            val refusedDays = srRefused.map { it.businessDate }.distinct().sortedDescending().take(REFUSED_DAYS_SHOWN).map { localizedDigits(it) }.joinToString(", ")
            com.aktcl.aron.core.ui.AronManualDialog(
                com.aktcl.aron.core.ui.ManualDialogKind.Warning, null,
                listOfNotNull(stringResource(R.string.submit_rejected_title, localizedNumber(srRefused.size.toLong())), why, refusedDays).joinToString(" "),
                stringResource(R.string.submit_ok), {
                    srRefusedShown = false
                    // D-SRSUBMIT-SEEN-01: read once is read: OK marks them seen, so an old refusal does not come back at every opening
                    onMarkAllSeen?.invoke(srRefused.filter { it.canMarkSeen }.map { it.clientUuid })
                },
            )
        }
        if (vendorDialogs && duesAsk) {
            // Apsis 40 right: the yellow triangle over the blue question, square green "হ্যাঁ" then red "না" (G1); the question names the count only
            com.aktcl.aron.core.ui.AronManualDialog(
                com.aktcl.aron.core.ui.ManualDialogKind.Warning, null, stringResource(R.string.submit_dues_ask_v, localizedNumber((gate.duesWarning?.retailersWithDues ?: 0).toLong())),
                stringResource(R.string.submit_yes), { duesAsk = false; if (srDuesInDialog) onSubmit() else hold = true },
                stringResource(R.string.submit_no), { duesAsk = false }, dismissable = false,
            )
        } else if (vendorDialogs && progress == SubmitProgress.Settled && successShown) {
            // Apsis 41: the green tick, the blue sentence and the single square green "ওকে"
            com.aktcl.aron.core.ui.AronManualDialog(
                com.aktcl.aron.core.ui.ManualDialogKind.Success, null, stringResource(R.string.submit_success_v),
                stringResource(R.string.submit_ok), { successShown = false }, null, { successShown = false },
            )
        }
        if (!vendorDialogs && duesAsk) {
            // SS4: the manual asks first, in a green Yes / red No dialog; Yes opens the hold step (the close of the day stays irreversible)
            AronConfirmDialog(
                title = stringResource(R.string.submit_dues_title),
                message = stringResource(R.string.submit_dues_ask, localizedNumber((gate.duesWarning?.retailersWithDues ?: 0).toLong())),
                confirmLabel = stringResource(R.string.submit_yes), dismissLabel = stringResource(R.string.submit_no),
                onConfirm = { duesAsk = false; hold = true }, onDismiss = { duesAsk = false },
            )
        }
        if (hold) {
            // the hold step (screens-sr s11, the irreversible close of the day): the kit sheet with the press-and-hold confirm; Back, a tap outside or "Cancel" close it without committing
            AronSheet(stringResource(R.string.submit_hold_title), onDismiss = { hold = false }) {
                Text(stringResource(R.string.submit_hold_summary, localizedNumber(counts.sumOf { it.device }.toLong())), style = MaterialTheme.typography.bodyMedium, color = look.inkMuted, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(AronTokens.Space.M))
                AronHoldButton(stringResource(R.string.submit_hold_label), { hold = false; onSubmit() }, Modifier.testTag(SalesSubmitTags.HOLD))
                Text(stringResource(R.string.submit_hold_hint), style = MaterialTheme.typography.bodySmall, color = look.inkMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = AronTokens.Space.S))
                AronLinkButton(stringResource(R.string.submit_cancel), { hold = false }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(AronTokens.Space.M))
            }
        }
    }
}


private enum class Notice { Info, Warning, Success }

/** A notice card (sr/sales-submit.png): the warning is the pink card with the red edge, an info or success note the white card. */
@Composable
private fun NoticeCard(text: String, kind: Notice, title: String? = null, actionLabel: String? = null, onAction: () -> Unit = {}) {
    if (kind == Notice.Warning && title == null && actionLabel == null) { AronNoticeCard(text); return }
    val look = LocalAronLook.current
    val warn = kind == Notice.Warning
    val shape = RoundedCornerShape(AronLook.CardRadius)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(shape).background(if (warn) NoticeFill else look.card)) {
        if (warn) Box(Modifier.width(5.dp).fillMaxHeight().background(look.red))
        Column(Modifier.weight(1f).padding(AronTokens.Space.L), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall, color = look.ink)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (kind == Notice.Success) OkInk else look.ink)
            if (actionLabel != null) AronLinkButton(actionLabel, onAction)
        }
    }
}

/** The success state once the server has settled the submit: the check disc, the title, the record count and the check-out reminder. */
@Composable
private fun SettledState(records: Int) {
    val look = LocalAronLook.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = AronTokens.Space.Xl),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
    ) {
        Box(Modifier.size(96.dp).clip(CircleShape).background(OnlineGreen), contentAlignment = Alignment.Center) {
            Icon(AronIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(56.dp))
        }
        Text(stringResource(R.string.submit_success), style = MaterialTheme.typography.titleMedium, color = look.ink, textAlign = TextAlign.Center)
        Text(stringResource(R.string.submit_success_records, localizedNumber(records.toLong())), style = MaterialTheme.typography.bodyLarge, color = look.inkMuted, textAlign = TextAlign.Center)
        Text(stringResource(R.string.submit_success_checkout), style = MaterialTheme.typography.bodySmall, color = look.inkMuted, textAlign = TextAlign.Center)
    }
}

/** The reconciliation table: the purple header (item, device, server) over white rows; only a waiting or mismatching row carries its word. */
@Composable
private fun CountsTable(counts: List<CountView>, typeLabel: (String) -> String, serverKnown: Boolean) {
    val look = LocalAronLook.current
    val stacked = tableStacked()
    if (!stacked && counts.isNotEmpty()) {
        val waitingWord = stringResource(R.string.submit_row_waiting)
        val mismatchWord = stringResource(R.string.submit_row_mismatch)
        val blank = stringResource(R.string.submit_server_blank)
        AronDataTable(
            headers = listOf(stringResource(R.string.submit_col_item), stringResource(R.string.submit_col_device), stringResource(R.string.submit_col_server)),
            // D-NIGHT-DAYCLOSE-01 (c): the count columns are wide enough for "Device" / "Server" in one line at 360 px (never "Serve r")
            weights = listOf(1.5f, 1f, 1f),
            rows = counts.map { row ->
                val word = when { row.server == null -> waitingWord; !row.matches -> mismatchWord; else -> null }
                listOf(listOfNotNull(typeLabel(row.key), word).joinToString("\n"), localizedNumber(row.device.toLong()), row.server?.let { localizedNumber(it.toLong()) } ?: blank)
            },
        )
        return
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(AronLook.CardRadius)).background(look.card)) {
        Row(
            Modifier.fillMaxWidth().background(look.purple).padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.M),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
        ) {
            Text(stringResource(R.string.submit_col_item), style = MaterialTheme.typography.titleMedium, color = Color.White, modifier = Modifier.weight(1f))
            if (!stacked) {
                Text(stringResource(R.string.submit_col_device), style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = CountColumn))
                Text(stringResource(R.string.submit_col_server), style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = CountColumn))
            }
        }
        if (counts.isEmpty()) Text(stringResource(if (serverKnown) R.string.submit_no_records else R.string.submit_no_counts), style = MaterialTheme.typography.bodyMedium, color = look.inkMuted, modifier = Modifier.padding(AronTokens.Space.L))
        counts.forEachIndexed { i, row ->
            val waiting = row.server == null
            val mismatch = !waiting && !row.matches
            val ink = if (mismatch) WarnInk else look.ink
            if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(look.tileHairline))
            Column(Modifier.fillMaxWidth().padding(horizontal = AronTokens.Space.L, vertical = AronTokens.Space.M), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                val deviceText = localizedNumber(row.device.toLong())
                val serverText = row.server?.let { localizedNumber(it.toLong()) } ?: stringResource(R.string.submit_server_blank)
                if (stacked) {
                    // large text: the item on its own line, then "Device" and "Server" as caption-over-value cells
                    Text(typeLabel(row.key), style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
                        CountCell(stringResource(R.string.submit_col_device), deviceText, ink, Modifier.weight(1f))
                        CountCell(stringResource(R.string.submit_col_server), serverText, ink, Modifier.weight(1f))
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                        Text(typeLabel(row.key), style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, modifier = Modifier.weight(1f))
                        Text(deviceText, Modifier.widthIn(min = CountColumn), style = MaterialTheme.typography.bodyLarge, color = ink, textAlign = TextAlign.End)
                        Text(serverText, Modifier.widthIn(min = CountColumn), style = MaterialTheme.typography.bodyLarge, color = ink, textAlign = TextAlign.End)
                    }
                }
                when {
                    waiting -> Text(stringResource(R.string.submit_row_waiting), style = MaterialTheme.typography.bodySmall, color = WarnInk)
                    mismatch -> Text(stringResource(R.string.submit_row_mismatch), style = MaterialTheme.typography.bodySmall, color = WarnInk)
                }
            }
        }
    }
}

/** A caption over a count (the stacked form of the table at large text). */
@Composable
private fun CountCell(caption: String, value: String, ink: Color, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Column(modifier) {
        Text(caption, style = MaterialTheme.typography.bodySmall, color = look.inkMuted, maxLines = 1)
        Text(value, style = MaterialTheme.typography.titleSmall, color = ink)
    }
}

/** Words for the record types a host may not label (the Sales Submit notes and list name them; never a wire name alone). */
@Composable
private fun recordTypeLabels(): Map<String, String> = mapOf(
    "memo_line" to stringResource(R.string.submit_type_memo_line),
    "day_submit" to stringResource(R.string.submit_type_day_submit),
    "print_event" to stringResource(R.string.submit_type_print_event),
    "outlet_change_request" to stringResource(R.string.submit_type_outlet_request),
    "task_event" to stringResource(R.string.submit_type_task_event),
    "media_meta" to stringResource(R.string.submit_type_media_meta), "geo_breadcrumb" to stringResource(R.string.submit_type_geo_breadcrumb),
    "app_error" to stringResource(R.string.submit_type_app_error), "activity_log" to stringResource(R.string.submit_type_activity_log),
    "content_view" to stringResource(R.string.submit_type_content_view), "device_status" to stringResource(R.string.submit_type_device_status),
    "config_ack" to stringResource(R.string.submit_type_config_ack), "consent_accept" to stringResource(R.string.submit_type_consent_accept),
)

/** The refusal dialog names at most this many business dates, newest first. */
private const val REFUSED_DAYS_SHOWN = 3

/** D-NIGHT-DAYCLOSE-01 (b): one card listing each refused, held or retry row: what it is, why, and what happens to it. */
@Composable
private fun RejectedList(rows: List<RejectedRow>, typeLabel: (String) -> String, bn: Boolean, today: String?, onMarkSeen: ((String) -> Unit)?, onSendAgain: ((String) -> Unit)?, onSupport: (() -> Unit)?) {
    val look = LocalAronLook.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(AronLook.CardRadius)).background(look.card).padding(AronTokens.Space.L).testTag(SalesSubmitTags.REJECTED),
        verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
    ) {
        Text(stringResource(R.string.submit_rejected_title, localizedNumber(rows.size.toLong())), style = MaterialTheme.typography.titleSmall, color = look.ink)
        rows.forEach { r ->
            Column(verticalArrangement = Arrangement.spacedBy(AronTokens.Space.Xs)) {
                val which = r.memoNo ?: r.outletName
                val date = r.businessDate.takeIf { today != null && it != today }?.let { localizedDigits(it) }
                val elsewhere = if (r.fromThisPhone) null else stringResource(R.string.submit_rejected_other_phone)
                // a memo with its lines and QC is ONE entry: "Sale · sr1001-261024-003 · 8 records of this sale"
                val family = if (r.familySize > 1) stringResource(R.string.submit_family_more, localizedNumber(r.familySize.toLong())) else null
                Text(listOfNotNull(typeLabel(r.recordType), which, date, elsewhere, family).joinToString(" · "), style = MaterialTheme.typography.bodyLarge, color = look.ink)
                // the bundle's own text in the rep's language, else the phone's text for the code (every known code has Bangla and English); never a raw code
                val reason = (if (bn) r.reasonBn ?: r.reasonEn else r.reasonEn ?: r.reasonBn) ?: reasonOfCode(r.code)
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodyMedium, color = look.inkMuted)
                // D-AGATE-06: the day's own submit (the check-out sends it for the rep) was refused or held: say it, and the way out
                if (r.recordType == "day_submit" && r.fromThisPhone) {
                    // after the check-out the text names only actions that exist in that state (D-LEAD-PREREQ-04 ruling 6): Send again exists only for a submit the phone gave up on
                    val daySubmitText = when {
                        !r.afterCheckOut -> R.string.submit_day_submit_refused
                        r.outcome == RejectedOutcome.PHONE_GAVE_UP -> R.string.submit_day_submit_gave_up_after_checkout
                        r.outcome == RejectedOutcome.STORED_FLAGGED -> R.string.submit_day_submit_held_after_checkout
                        // D-AGATE-15 (T3): still being retried (waiting for the network or the server): the check-out is HELD, nothing is refused and there is nothing to press
                        r.outcome == RejectedOutcome.RETRY -> R.string.submit_day_submit_retry_after_checkout
                        else -> R.string.submit_day_submit_refused_after_checkout
                    }
                    Text(stringResource(daySubmitText), style = MaterialTheme.typography.bodySmall, color = WarnInk)
                }
                Text(
                    stringResource(
                        when (r.outcome) {
                            RejectedOutcome.STORED_FLAGGED -> R.string.submit_rejected_flagged
                            RejectedOutcome.DROPPED -> R.string.submit_rejected_dropped
                            RejectedOutcome.RETRY -> R.string.submit_rejected_retry
                            RejectedOutcome.WAITING_ELSEWHERE -> R.string.submit_rejected_elsewhere
                            RejectedOutcome.PHONE_GAVE_UP -> R.string.submit_rejected_gave_up
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall, color = if (r.outcome == RejectedOutcome.RETRY || r.outcome == RejectedOutcome.PHONE_GAVE_UP) WarnInk else OkInk,
                )
                val canExport = onSupport != null && r.fromThisPhone && r.outcome != RejectedOutcome.RETRY
                if ((r.canSendAgain && onSendAgain != null) || (r.canMarkSeen && onMarkSeen != null) || canExport) Row(horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                    if (r.canSendAgain && onSendAgain != null) {
                        androidx.compose.material3.TextButton(onClick = { onSendAgain(r.clientUuid) }, modifier = Modifier.testTag(SalesSubmitTags.SEND_AGAIN)) {
                            Text(stringResource(R.string.submit_send_again), color = look.purple)
                        }
                    }
                    if (r.canMarkSeen && onMarkSeen != null) {
                        androidx.compose.material3.TextButton(onClick = { onMarkSeen(r.clientUuid) }, modifier = Modifier.testTag(SalesSubmitTags.SEEN_BUTTON)) {
                            Text(stringResource(R.string.submit_mark_seen), color = look.purple)
                        }
                    }
                    // one tap to the support file: it already carries every refused record with its code (D-AGATE-04 round 2)
                    if (canExport) {
                        androidx.compose.material3.TextButton(onClick = { onSupport?.invoke() }, modifier = Modifier.testTag(SalesSubmitTags.SUPPORT)) {
                            Text(stringResource(R.string.submit_send_to_support), color = look.purple)
                        }
                    }
                }
            }
        }
    }
}

/** D-SRFIX-03: refused non-money records past their listing days: closed by default, one tap to read them. */
@Composable
private fun DismissedList(rows: List<RejectedRow>, typeLabel: (String) -> String, today: String?, titleRes: Int, onUndo: ((String) -> Unit)?, onSendAgain: ((String) -> Unit)?) {
    val look = LocalAronLook.current
    var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(AronLook.CardRadius)).background(look.card).padding(AronTokens.Space.L).testTag(SalesSubmitTags.DISMISSED),
        verticalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
    ) {
        androidx.compose.material3.TextButton(onClick = { open = !open }) {
            Text(stringResource(titleRes, localizedNumber(rows.size.toLong())), style = MaterialTheme.typography.titleSmall, color = look.ink)
        }
        if (open) {
            if (titleRes == R.string.submit_dismissed_title) Text(stringResource(R.string.submit_dismissed_note, localizedNumber(RejectedDismissal.KEEP_DAYS)), style = MaterialTheme.typography.bodySmall, color = look.inkMuted)
            rows.forEach { r ->
                Column {
                    Text(listOfNotNull(typeLabel(r.recordType), r.memoNo ?: r.outletName, localizedDigits(r.businessDate)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = look.ink)
                    reasonOfCode(r.code)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = look.inkMuted) }
                    Row(horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S)) {
                        // a record the phone gave up on is NEVER only "seen": Send again stays reachable here too (a row marked by an older build)
                        if (r.canSendAgain && onSendAgain != null) androidx.compose.material3.TextButton(onClick = { onSendAgain(r.clientUuid) }, modifier = Modifier.testTag(SalesSubmitTags.SEND_AGAIN)) {
                            Text(stringResource(R.string.submit_send_again), color = look.purple)
                        }
                        if (r.seen && onUndo != null) androidx.compose.material3.TextButton(onClick = { onUndo(r.clientUuid) }, modifier = Modifier.testTag(SalesSubmitTags.UNSEEN_BUTTON)) {
                            Text(stringResource(R.string.submit_show_again), color = look.purple)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The phone's own words for a refused record's code (D-AGATE-04): one Bangla and English text per known code, from the static
 * [OutcomeCodeTexts] table (the whole [com.aktcl.aron.contract.RecordOutcomeCode] catalogue, the codes the phone sets itself and the
 * transport codes); anything else reads as a plain sentence. A raw code is never shown.
 */
@Composable
internal fun reasonOfCode(code: String?): String? = code?.let { stringResource(OutcomeCodeTexts.of(it)) }

@Composable
private fun blockText(b: SubmitBlock, typeLabel: (String) -> String): String = when (b) {
    is SubmitBlock.Unsynced -> stringResource(R.string.submit_blocked_unsynced, localizedNumber((b.pending + b.inFlight).toLong()))
    is SubmitBlock.CountMismatch -> stringResource(R.string.submit_blocked_mismatch, typeLabel(b.recordType), localizedNumber(b.device.toLong()), b.server?.let { localizedNumber(it.toLong()) } ?: stringResource(R.string.submit_server_blank))
    SubmitBlock.AlreadySubmitted -> stringResource(R.string.submit_blocked_done)
    SubmitBlock.Unreadable -> stringResource(R.string.submit_blocked_unreadable)
    is SubmitBlock.Rejected -> stringResource(R.string.submit_note_rejected, localizedNumber(b.count.toLong()))
    is SubmitBlock.Quarantined -> stringResource(R.string.submit_note_quarantined, localizedNumber(b.count.toLong()))
}


/** SRM-B-25: the manual's table (item, device, server) with business figures: outlets, sale, stock, QC, promotion; the server shows "—" until the digest has them. */
@Composable
private fun BusinessTable(device: BusinessTotals, server: BusinessTotals?, typeLabel: (String) -> String, categoryLabel: (String) -> String, serverColumnAlways: Boolean = false) {
    val bn = LocalAppLanguage.current == AppLanguage.BN
    val blank = stringResource(R.string.submit_server_blank)
    val waiting = stringResource(R.string.submit_row_waiting)
    val mismatch = stringResource(R.string.submit_row_mismatch)
    val units = listOf("packet", "box", "dozen", "piece", "stick").associateWith { com.aktcl.aron.core.ui.entryUnitLabel(it) }
    @Composable fun qty(rows: List<CategoryQty>, unit: (String) -> String): String {
        // Apsis 40 (SR): one bare number, the day's count in base units (sticks, pieces); no category words, no unit words
        if (serverColumnAlways) return localizedNumber(rows.sumOf { it.qtyBase })
        val lines = ArrayList<String>()
        for (r in rows) {
            if (r.qtyBase == 0L && r.entered == 0L) continue
            if (r.categoryCode == OTHER_CATEGORY) { // a SKU with no master row: its own line, base units, never added to another
                lines += stringResource(R.string.submit_biz_other_sku, r.skuId?.let { com.aktcl.aron.core.ui.localizedDigits(it.toString()) } ?: "") + " " + localizedNumber(r.qtyBase) + " " + stringResource(R.string.submit_biz_base_units)
                continue
            }
            val rem = if (r.remBase != 0L) " " + com.aktcl.aron.core.ui.remWithUnit(r.remBase, units[com.aktcl.aron.rules.EntryUnits.baseLabelKey(r.categoryCode)] ?: "") else ""
            lines += (categoryLabel(r.categoryCode) + " " + localizedNumber(r.entered) + " " + unit(r.unitKey) + rem).replace("  ", " ").trim()
        }
        return if (lines.isEmpty()) localizedNumber(0) else lines.joinToString("\n")
    }
    val unitWord: (String) -> String = { units[it] ?: it }
    val money = { v: Long -> Formats.money(v, if (bn) UiLocale.BN else UiLocale.EN) }
    @Composable fun text(t: BusinessTotals, key: BusinessKey): String = when (key) {
        BusinessKey.OUTLET -> localizedNumber(t.outletsVisited.toLong())
        BusinessKey.SALE -> qty(t.sold, unitWord)
        BusinessKey.STOCK -> qty(t.stockIssued, unitWord)
        BusinessKey.QC -> qty(t.qc, unitWord)
        BusinessKey.PROMOTION -> if (serverColumnAlways) com.aktcl.aron.core.ui.localizedDigits(com.aktcl.aron.rules.Money.formatTaka(t.promotionMtk, 1).removeSuffix(".0").removeSuffix(".00")) else money(t.promotionMtk)
    }
    // D-AGATE-04: until the server's figures exist there is nothing to compare, so the server column and its "Waiting" / "-" are hidden
    // (they said "waiting" even for records the server had already accepted); the phone's own send state is the status line above
    // SR (manual 40): the table always has its Server column, "—" until the server's figures arrive, and no second table below it
    if (server == null && serverColumnAlways) {
        AronDataTable(
            headers = listOf(stringResource(R.string.submit_col_item), stringResource(R.string.submit_col_device), stringResource(R.string.submit_col_server)),
            weights = listOf(1.2f, 1.4f, 1.4f),
            rows = BusinessKey.entries.map { key -> listOf(typeLabel(key.recordKey), text(device, key), blank) },
        )
        return
    }
    if (server == null) {
        AronDataTable(
            headers = listOf(stringResource(R.string.submit_col_item), stringResource(R.string.submit_col_device)),
            weights = listOf(1.4f, 2.0f),
            rows = BusinessKey.entries.map { key -> listOf(typeLabel(key.recordKey), text(device, key)) },
        )
        return
    }
    AronDataTable(
        headers = listOf(stringResource(R.string.submit_col_item), stringResource(R.string.submit_col_device), stringResource(R.string.submit_col_server)),
        weights = listOf(1.2f, 1.4f, 1.4f),
        rows = BusinessKey.entries.map { key ->
            val word = when (BusinessCompare.matches(key, device, server)) { null -> null; false -> mismatch; true -> null }
            listOf(listOfNotNull(typeLabel(key.recordKey), word).joinToString("\n"), text(device, key), text(server, key))
        },
    )
}

/** The AMO's Sales submit button (screenshot 65): the look's navy when enabled, the look's disabled grey until the sync has made it possible; the floppy glyph and a white bold label. */
@Composable
private fun BlueSubmitButton(text: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean) {
    val look = LocalAronLook.current
    Row(
        modifier.heightIn(min = 52.dp).clip(RoundedCornerShape(AronLook.ButtonRadius)).background(if (enabled) look.choiceFill ?: look.purple else look.disabledFill)
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(horizontal = AronTokens.Space.M),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        androidx.compose.material3.Icon(com.aktcl.aron.core.ui.AronIcons.Save, contentDescription = null, tint = if (enabled) androidx.compose.ui.graphics.Color.White else look.inkMuted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(AronTokens.Space.S))
        // the disabled word is the look's muted ink on its disabled grey (4.5:1 or better, BlueSubmitContrastTest): a "not yet" cue the rep can still read
        Text(text, color = if (enabled) androidx.compose.ui.graphics.Color.White else look.inkMuted, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    }
}

/** Refusal codes that only say "already there": the same attendance or the same record sent twice. The SR's Sales Submit never shows them. */
private val BenignCodes = setOf("attendance_duplicate", "content_duplicate", "gift_photo_exists")
