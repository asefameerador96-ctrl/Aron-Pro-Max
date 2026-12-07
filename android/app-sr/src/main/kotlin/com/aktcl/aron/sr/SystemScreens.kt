package com.aktcl.aron.sr

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.aktcl.aron.core.system.support.SupportStatus
import kotlinx.coroutines.launch

/**
 * PDA to Support (F-SR-006, manual shots 63 and 64): one tap builds, encrypts and queues the data file at once (offline too; the
 * existing outbox sends it when the phone is online) and the vendor's "সফল / ডাটা ফাইল পাঠানো হয়েছে।" box answers. There is no page in
 * between. Returns the tap action (null when the shell is absent); a second tap while the file is being built does nothing.
 */
@Composable
fun rememberSupportSend(shell: SystemShell?, userId: Long, versionName: String): (() -> Unit)? {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SupportStatus?>(null) }
    result?.let { r ->
        val ok = r !is SupportStatus.Failed
        com.aktcl.aron.core.ui.AronManualDialog(
            if (ok) com.aktcl.aron.core.ui.ManualDialogKind.Success else com.aktcl.aron.core.ui.ManualDialogKind.Warning,
            androidx.compose.ui.res.stringResource(if (ok) com.aktcl.aron.core.system.R.string.support_done_title else com.aktcl.aron.core.system.R.string.support_failed_title),
            androidx.compose.ui.res.stringResource(if (ok) com.aktcl.aron.core.system.R.string.support_done_message else com.aktcl.aron.core.system.R.string.support_failed),
            androidx.compose.ui.res.stringResource(com.aktcl.aron.core.system.R.string.support_done_ok), onConfirm = { result = null },
        )
    }
    if (shell == null) return null
    return {
        if (!busy) {
            busy = true
            scope.launch {
                result = try { shell.support(userId, versionName).send() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
                    SupportStatus.Failed(com.aktcl.aron.core.system.support.SupportFailure.BUILD_FAILED)
                }
                busy = false
            }
        }
    }
}

