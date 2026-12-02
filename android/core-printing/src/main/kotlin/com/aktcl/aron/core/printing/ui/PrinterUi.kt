package com.aktcl.aron.core.printing.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.printing.R
import com.aktcl.aron.core.ui.AronNoButton
import com.aktcl.aron.core.ui.AronManualDialog
import com.aktcl.aron.core.ui.AronYesButton
import com.aktcl.aron.core.ui.ManualDialogKind
import com.aktcl.aron.core.printing.bt.BluetoothSppTransport
import com.aktcl.aron.core.printing.bt.PrintFailure
import com.aktcl.aron.core.printing.bt.PrinterManager
import com.aktcl.aron.core.printing.bt.PrinterState
import com.aktcl.aron.core.printing.bt.SavedPrinter
import com.aktcl.aron.core.printing.flow.PrintAttempt
import com.aktcl.aron.core.printing.flow.SaveAndPrint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What the printer icon and banner show for a state (F-SR-013): green when linked, red and slashed otherwise.
 * Pure, so the mapping is unit-tested; the composables below only draw it.
 */
data class PrinterIndicator(val green: Boolean, val slashed: Boolean, val busy: Boolean, @StringRes val banner: Int) {
    companion object {
        fun of(state: PrinterState): PrinterIndicator = when (state) {
            PrinterState.Connected -> PrinterIndicator(green = true, slashed = false, busy = false, banner = R.string.printer_connected)
            is PrinterState.Printing -> PrinterIndicator(green = true, slashed = false, busy = true, banner = R.string.printer_printing)
            PrinterState.Connecting -> PrinterIndicator(green = false, slashed = false, busy = true, banner = R.string.printer_connecting)
            PrinterState.PaperOut -> PrinterIndicator(green = false, slashed = true, busy = false, banner = R.string.printer_paper_out)
            PrinterState.Off -> PrinterIndicator(green = false, slashed = true, busy = false, banner = R.string.printer_not_connected)
            PrinterState.NoPrinter -> PrinterIndicator(green = false, slashed = true, busy = false, banner = R.string.printer_none)
        }

        val GREEN = Color(0xFF2E7D32)
        val RED = Color(0xFFC62828)
    }
}

/**
 * Keeps the printer link while the calling screen is visible (connects now; releases on leave).
 *
 * [assist] (SR manual screenshot 17, D-SR-MAN-S3-02): on entering the screen, if the nearby-devices permission (BLUETOOTH_CONNECT,
 * Android 12+) is missing, the system prompt is shown once per install ([PrinterAssistPrompt]), and the link is taken as soon as it is granted; and the visible toast
 * "প্রিন্টার কানেক্ট করা হয়েছে" appears when the printer turns from not connected to connected. A denial changes nothing else: the
 * screen stays usable and printing is refused later with the usual message. Default false: AMO screens keep their own behaviour.
 */
@Composable
fun HoldPrinter(manager: PrinterManager, assist: Boolean = false) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(!assist || BluetoothSppTransport.hasConnectPermission(context)) }
    if (assist && !granted) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = BluetoothSppTransport.hasConnectPermission(context) }
        LaunchedEffect(Unit) {
            // asked once per install (persisted): a later visit or a rotation never repeats a denied prompt; the picker asks again when the SR taps connect
            if (!PrinterAssistPrompt.asked(context)) { PrinterAssistPrompt.markAsked(context); launcher.launch(Manifest.permission.BLUETOOTH_CONNECT) }
        }
    }
    DisposableEffect(manager, granted) {
        val release = manager.hold()
        onDispose { release() }
    }
    if (assist) PrinterConnectedToast(manager)
}

/** The "asked once per install" memory of [HoldPrinter]'s nearby-devices prompt (D-SR-MAN-S3-02). */
object PrinterAssistPrompt {
    private const val PREFS = "aron-printer-assist"
    private const val KEY = "connect_permission_asked"
    fun asked(context: android.content.Context): Boolean = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun markAsked(context: android.content.Context) { context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply() }
}

/** The printer icon: green printer when connected, red slashed when not; tap opens the picker. */
@Composable
fun PrinterIcon(manager: PrinterManager, modifier: Modifier = Modifier) {
    val state by manager.state.collectAsState()
    var picking by remember { mutableStateOf(false) }
    val ind = PrinterIndicator.of(state)
    val description = stringResource(ind.banner)
    Row(modifier.clickable { picking = true }.semantics { contentDescription = description }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ind.busy && !ind.green) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            PrinterGlyph(if (ind.green) PrinterIndicator.GREEN else PrinterIndicator.RED, ind.slashed)
        }
    }
    if (picking) PrinterPickerDialog(manager) { picking = false }
}

@Composable
private fun PrinterGlyph(color: Color, slashed: Boolean) {
    Canvas(Modifier.size(28.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.08f)
        drawRect(color, Offset(w * 0.28f, h * 0.12f), Size(w * 0.44f, h * 0.22f), style = stroke)
        drawRoundRect(color, Offset(w * 0.1f, h * 0.34f), Size(w * 0.8f, h * 0.34f), CornerRadius(w * 0.06f))
        drawRect(color, Offset(w * 0.28f, h * 0.6f), Size(w * 0.44f, h * 0.28f), style = stroke)
        if (slashed) drawLine(color, Offset(w * 0.08f, h * 0.92f), Offset(w * 0.92f, h * 0.08f), strokeWidth = w * 0.1f)
    }
}

/** The banner under the screen title: "প্রিন্টার কানেক্ট করা হয়েছে" or why printing is not possible now. */
@Composable
fun PrinterBanner(manager: PrinterManager, modifier: Modifier = Modifier) {
    val state by manager.state.collectAsState()
    val ind = PrinterIndicator.of(state)
    Surface(modifier.fillMaxWidth(), color = if (ind.green) PrinterIndicator.GREEN else PrinterIndicator.RED) {
        Text(stringResource(ind.banner), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Chooses the printer from the phone's paired devices (pairing itself is in Android's Bluetooth settings, PIN
 * 0000). Asks for BLUETOOTH_CONNECT on Android 12+ when the device-owner policy has not granted it already.
 */
@Composable
fun PrinterPickerDialog(manager: PrinterManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var printers by remember { mutableStateOf(BluetoothSppTransport.bondedPrinters(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        printers = BluetoothSppTransport.bondedPrinters(context)
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !BluetoothSppTransport.hasConnectPermission(context)) {
            permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.printer_pick_title)) },
        text = {
            Column {
                if (printers.isEmpty()) Text(stringResource(R.string.printer_pick_empty))
                for (p in printers) {
                    val saved = manager.savedPrinter?.address == p.address
                    Text(
                        p.name,
                        Modifier.fillMaxWidth().clickable {
                            scope.launch { manager.select(SavedPrinter(p.address, p.name)) }
                            onDismiss()
                        }.padding(vertical = 12.dp),
                        color = if (saved) PrinterIndicator.GREEN else Color.Unspecified,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    // Settings blocked (device-owner lock task): pairing is then done by the admin.
                }
            }) {
                Text(stringResource(R.string.printer_open_bluetooth))
            }
        },
        dismissButton = {
            Row {
                if (manager.savedPrinter != null) TextButton(onClick = { scope.launch { manager.forget() }; onDismiss() }) { Text(stringResource(R.string.printer_forget)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
            }
        },
    )
}

/**
 * The sale screen's dialogs over a [SaveAndPrint] flow (F-SR-028, F-SR-073). [scope] must outlive the screen's
 * composition (the ViewModel's scope), so a rotation never cancels a save or a print half way. [onFinished] runs
 * once after the saved message, with whether paper was confirmed.
 */
@Composable
fun SaveAndPrintDialogs(flow: SaveAndPrint, scope: CoroutineScope, onFinished: (printed: Boolean) -> Unit, saveFailedMessage: String? = null, manual: Boolean = false) {
    val step by flow.step.collectAsState()
    SaveAndPrintStepDialog(
        step, manual, saveFailedMessage,
        onSaveAnswer = { scope.launch { flow.onSaveAnswer(it) } }, onPrintAnswer = { scope.launch { flow.onPrintAnswer(it) } },
        onReadableAnswer = { scope.launch { flow.onReadableAnswer(it) } }, onRetry = { scope.launch { flow.onRetry() } },
        onLater = { flow.onLater() }, onDismissSaveFailed = { flow.onDismissSaveFailed() }, onFinished = onFinished, key = flow,
    )
}

/** The dialog of one [SaveAndPrint.Step], with its answers as lambdas (the screen's scope owns them): what [SaveAndPrintDialogs] draws, and what the goldens record. */
@Composable
fun SaveAndPrintStepDialog(
    s: SaveAndPrint.Step, manual: Boolean, saveFailedMessage: String?,
    onSaveAnswer: (Boolean) -> Unit, onPrintAnswer: (Boolean) -> Unit, onReadableAnswer: (Boolean) -> Unit, onRetry: () -> Unit,
    onLater: () -> Unit, onDismissSaveFailed: () -> Unit, onFinished: (printed: Boolean) -> Unit, key: Any = Unit,
) {
    var finished by remember(key) { mutableStateOf(false) }
    when (s) {
        SaveAndPrint.Step.Idle -> Unit
        // a save the transaction REFUSED for a reason the rep can act on (stock moved, the memo was already edited) says that reason, not "try again"
        SaveAndPrint.Step.SaveFailed -> if (saveFailedMessage != null) {
            if (manual) AronManualDialog(ManualDialogKind.Warning, null, saveFailedMessage, stringResource(R.string.dialog_ok), { onDismissSaveFailed() }, onDismiss = { onDismissSaveFailed() })
            else AlertDialog(
                onDismissRequest = { onDismissSaveFailed() },
                text = { Text(saveFailedMessage) },
                confirmButton = { AronYesButton(stringResource(R.string.dialog_ok), { onDismissSaveFailed() }) },
            )
        } else Info(R.string.ui_sale_save_failed, null, manual) { onDismissSaveFailed() }
        SaveAndPrint.Step.AskSave -> YesNo(R.string.sale_confirm_title, R.string.sale_confirm_text, onSaveAnswer, manual, ManualDialogKind.Warning)
        SaveAndPrint.Step.Saving -> Busy(R.string.ui_print_saving)
        SaveAndPrint.Step.AskPrint -> YesNo(null, R.string.sale_print_question, onPrintAnswer, manual, ManualDialogKind.Info)
        SaveAndPrint.Step.Printing -> Busy(R.string.printer_printing)
        is SaveAndPrint.Step.PrintFailed -> if (manual) AronManualDialog(
            ManualDialogKind.Warning, stringResource(R.string.ui_print_failed), stringResource(PrintFailureText.of(s.reason)), stringResource(R.string.ui_print_retry), { onRetry() },
            dismissLabel = stringResource(R.string.ui_print_later), onDismiss = { onLater() }, dismissable = false,
        ) else AlertDialog(
            onDismissRequest = {},
            text = { Text(stringResource(R.string.ui_print_failed) + "\n\n" + stringResource(PrintFailureText.of(s.reason))) },
            confirmButton = { TextButton(onClick = { onRetry() }) { Text(stringResource(R.string.ui_print_retry)) } },
            dismissButton = { TextButton(onClick = { onLater() }) { Text(stringResource(R.string.ui_print_later)) } },
        )
        SaveAndPrint.Step.LimitReached -> Info(R.string.ui_print_limit_reached, null, manual) { onLater() }
        SaveAndPrint.Step.TooLong -> Info(R.string.ui_print_too_long, null, manual) { onLater() }
        SaveAndPrint.Step.AskReadable -> YesNo(null, R.string.ui_print_readable_question, onReadableAnswer, manual, ManualDialogKind.Info)
        is SaveAndPrint.Step.Done -> Info(R.string.sale_saved, R.string.dialog_success, manual) { if (!finished) { finished = true; onFinished(s.printed) } }
    }
}

/**
 * The dialogs after a print of a stored document (memo reprint F-SR-031/066, stock slip F-SR-015, day summary):
 * "ছাপা ঠিক আছে?" for [PrintAttempt.AwaitingConfirmation], else the limit / failure / too-long message. Only the
 * Yes and No buttons answer: a tap outside or Back never records "not readable" (a stray `failed_user` would let an
 * unmarked second original out, docs/requests/android-print-integration.md lead ruling 2). [onAnswer] must call
 * `MemoPrinting.confirm` from a scope that outlives the screen; [onClose] clears the attempt.
 */
@Composable
fun PrintAttemptDialogs(attempt: PrintAttempt?, onAnswer: (PrintAttempt.AwaitingConfirmation, Boolean) -> Unit, onClose: () -> Unit) {
    when (attempt) {
        null, PrintAttempt.Done -> Unit
        is PrintAttempt.AwaitingConfirmation -> YesNo(null, R.string.ui_print_readable_question, { onAnswer(attempt, it) })
        PrintAttempt.LimitReached -> Info(R.string.ui_print_limit_reached, onClose)
        PrintAttempt.TooLong -> Info(R.string.ui_print_too_long, onClose)
        PrintAttempt.ParallelCaptureOnly -> Info(R.string.ui_print_parallel_capture_only, onClose)
        is PrintAttempt.Failed -> AlertDialog(
            onDismissRequest = onClose,
            text = { Text(stringResource(R.string.ui_print_failed_doc) + "\n\n" + stringResource(PrintFailureText.of(attempt.reason))) },
            confirmButton = { AronYesButton(stringResource(R.string.dialog_ok), onClose) },
        )
    }
}

/** What the seller is told about a failed print, by cause (owner P0 2026-10-24: every failure is a message, never a crash). */
object PrintFailureText {
    @StringRes fun of(reason: PrintFailure): Int = when (reason) {
        PrintFailure.NO_PRINTER -> R.string.ui_print_why_no_printer
        PrintFailure.UNREACHABLE -> R.string.ui_print_why_unreachable
        PrintFailure.DISCONNECTED -> R.string.ui_print_why_disconnected
        PrintFailure.PAPER_OUT -> R.string.ui_print_why_paper_out
        PrintFailure.INTERNAL -> R.string.ui_print_why_internal
    }
}

@Composable
private fun YesNo(@StringRes title: Int?, @StringRes text: Int, answer: (Boolean) -> Unit, manual: Boolean = false, kind: ManualDialogKind = ManualDialogKind.Info) {
    if (manual) {
        // the old SR's box (manual 28): with a title the title is the blue sentence and the text the black line; without one the text is the blue question
        AronManualDialog(
            kind, stringResource(title ?: text), title?.let { stringResource(text) }, stringResource(R.string.dialog_yes), { answer(true) },
            dismissLabel = stringResource(R.string.dialog_no), onDismiss = { answer(false) }, dismissable = false,
        )
        return
    }
    AlertDialog(
        onDismissRequest = {},
        title = title?.let { { Text(stringResource(it)) } },
        text = { Text(stringResource(text)) },
        confirmButton = { AronYesButton(stringResource(R.string.dialog_yes), { answer(true) }) },    // yes is green, no is red (owner 2026-10-17)
        dismissButton = { AronNoButton(stringResource(R.string.dialog_no), { answer(false) }) },
    )
}

@Composable
private fun Info(@StringRes text: Int, ok: () -> Unit) = Info(text, null, false, ok)

@Composable
private fun Info(@StringRes text: Int, @StringRes title: Int?, manual: Boolean, ok: () -> Unit) {
    if (manual) {
        // manual 29: the green tick, "সফল" in blue, the sentence, ওকে; a failure or limit message has no title and keeps the warning triangle
        AronManualDialog(
            if (title != null) ManualDialogKind.Success else ManualDialogKind.Warning,
            title?.let { stringResource(it) }, stringResource(text), stringResource(R.string.dialog_ok), ok,
            onDismiss = ok, // Back or a tap outside is OK, as the plain box was (Done still fires onFinished once)
        )
        return
    }
    AlertDialog(
        onDismissRequest = ok,
        title = title?.let { { Text(stringResource(it)) } },
        text = { Text(stringResource(text)) },
        confirmButton = { AronYesButton(stringResource(R.string.dialog_ok), ok) },    // the manual's green "ওকে" (R9)
    )
}

@Composable
private fun Busy(@StringRes text: Int) {
    AlertDialog(
        onDismissRequest = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Text(stringResource(text), Modifier.padding(start = 16.dp))
            }
        },
        confirmButton = {},
    )
}
