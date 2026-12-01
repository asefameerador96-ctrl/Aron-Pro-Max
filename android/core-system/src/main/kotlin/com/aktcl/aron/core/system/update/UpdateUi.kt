package com.aktcl.aron.core.system.update

import androidx.compose.foundation.background
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.system.R
import com.aktcl.aron.core.ui.AronBanner
import com.aktcl.aron.core.ui.AronPrimaryButton
import com.aktcl.aron.core.ui.AronSecondaryButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.localizedDigits
import com.aktcl.aron.core.ui.localizedNumber

/** What the update screen shows below the release. */
sealed interface DownloadUi {
    data object Idle : DownloadUi
    data class Downloading(val percent: Int) : DownloadUi
    data object Ready : DownloadUi
    data object NeedsWifi : DownloadUi
    data object NoSpace : DownloadUi
    data object Failed : DownloadUi
    data object NeedsUnknownSources : DownloadUi
    data object SyncBusy : DownloadUi
}

enum class NetworkStatus { WIFI, MOBILE, OFFLINE }

object UpdateTags {
    const val SCREEN = "update_screen"
    const val DOWNLOAD = "update_download"
    const val INSTALL = "update_install"
    const val LATER = "update_later"
    const val UNKNOWN_SOURCES = "update_unknown_sources"
    const val DAY_BLOCKED = "update_day_blocked"
    const val AMO_HEADING = "update_amo_heading"
}

/**
 * The update page (F-SYS-020; SR p7 to p8 parity): the release and its notes in the rep's language, a network-status line,
 * download with percentage ("do not close the app"), then install. A required update has no "Later".
 */
@Composable
fun UpdateContent(
    release: ReleaseInfo,
    required: Boolean,
    network: NetworkStatus,
    download: DownloadUi,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenUnknownSources: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
    /** The AMO app's texts (screenshots 5 to 7, R6): the ribbon, "Update Available", "Version x available", "Download App & Install"; default false (SR, TSO unchanged). */
    amoStyle: Boolean = false,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(AronTokens.Space.L).testTag(UpdateTags.SCREEN),
        verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
        horizontalAlignment = if (amoStyle) androidx.compose.ui.Alignment.CenterHorizontally else androidx.compose.ui.Alignment.Start,
    ) {
        if (amoStyle) {
            val updating = download is DownloadUi.Downloading
            AmoNetworkRow(network)
            AmoUpdateRibbon(stringResource(R.string.update_amo_ribbon))
            AmoCloudDownload(com.aktcl.aron.core.ui.LocalAronLook.current.purple)
            Text(
                stringResource(if (updating) R.string.update_amo_updating else R.string.update_amo_heading), style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag(UpdateTags.AMO_HEADING),
            )
            Text(stringResource(R.string.update_amo_version, release.versionName), style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(stringResource(if (required) R.string.update_title_required else R.string.update_title), style = MaterialTheme.typography.headlineSmall)
            // Version names are identifiers (never localized digits); the size is a number.
            Text(stringResource(R.string.update_version_size, release.versionName, localizedNumber(maxOf(1, (release.sizeBytes + 524_288) / 1_048_576))), style = MaterialTheme.typography.bodyLarge)
        }
        val notes = if (LocalAppLanguage.current == AppLanguage.BN) release.notesBn ?: release.notesEn else release.notesEn ?: release.notesBn
        notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        // the AMO screens carry the network state on the top row instead (screenshots 5, 6)
        if (!amoStyle) Text(
            stringResource(
                when (network) {
                    NetworkStatus.WIFI -> R.string.update_network_wifi
                    NetworkStatus.MOBILE -> R.string.update_network_mobile
                    NetworkStatus.OFFLINE -> R.string.update_network_offline
                },
            ),
            style = MaterialTheme.typography.labelLarge,
        )
        when (download) {
            DownloadUi.Idle -> if (amoStyle) AmoPurpleButton(stringResource(R.string.update_amo_download), onDownload, Modifier.fillMaxWidth().testTag(UpdateTags.DOWNLOAD), enabled = network != NetworkStatus.OFFLINE)
                else AronPrimaryButton(stringResource(R.string.update_download), onDownload, Modifier.fillMaxWidth().testTag(UpdateTags.DOWNLOAD), enabled = network != NetworkStatus.OFFLINE)
            is DownloadUi.Downloading -> {
                // the thin purple bar, the percentage centred under it, and (AMO, screenshot 6) the red "do not close" line with a ring icon
                LinearProgressIndicator(progress = { download.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = com.aktcl.aron.core.ui.LocalAronLook.current.purple)
                Text(localizedDigits(stringResource(R.string.update_progress, download.percent)), style = MaterialTheme.typography.bodyLarge)
                if (amoStyle) Text(stringResource(R.string.update_do_not_close), color = com.aktcl.aron.core.ui.LocalAronLook.current.red, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = AronTokens.Space.L))
                else AronBanner(stringResource(R.string.update_do_not_close), kind = BannerKind.Warning)
            }
            DownloadUi.Ready -> AronPrimaryButton(stringResource(R.string.update_install), onInstall, Modifier.fillMaxWidth().testTag(UpdateTags.INSTALL))
            DownloadUi.NeedsWifi -> AronBanner(stringResource(R.string.update_needs_wifi), kind = BannerKind.Info)
            DownloadUi.NoSpace -> AronBanner(stringResource(R.string.update_no_space), kind = BannerKind.Error)
            DownloadUi.Failed -> {
                AronBanner(stringResource(R.string.update_failed), kind = BannerKind.Error)
                AronPrimaryButton(stringResource(R.string.update_retry), onDownload, Modifier.fillMaxWidth().testTag(UpdateTags.DOWNLOAD))
            }
            DownloadUi.SyncBusy -> {
                AronBanner(stringResource(R.string.update_sync_busy), kind = BannerKind.Info)
                AronPrimaryButton(stringResource(R.string.update_install), onInstall, Modifier.fillMaxWidth().testTag(UpdateTags.INSTALL))
            }
            DownloadUi.NeedsUnknownSources -> {
                AronBanner(stringResource(R.string.update_unknown_sources_why), kind = BannerKind.Warning)
                Text(stringResource(R.string.update_unknown_sources_steps), style = MaterialTheme.typography.bodyLarge)
                AronPrimaryButton(stringResource(R.string.update_open_settings), onOpenUnknownSources, Modifier.fillMaxWidth().testTag(UpdateTags.UNKNOWN_SOURCES))
            }
        }
        if (!required) AronSecondaryButton(stringResource(R.string.update_later), onLater, Modifier.fillMaxWidth().testTag(UpdateTags.LATER))
    }
}

/**
 * The orange folded ribbon of screenshots 5 and 6 with its white words (drawn, no bitmap: the APK stays lean): an arched centre band, two
 * darker tails that fold behind it, the words on the band with a dark shadow so they read on the orange.
 */
@Composable
private fun AmoUpdateRibbon(text: String) {
    androidx.compose.foundation.layout.Box(Modifier.padding(top = AronTokens.Space.L).fillMaxWidth().height(96.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(96.dp)) {
            val w = size.width; val h = size.height
            val tail = androidx.compose.ui.graphics.Color(0xFFB45A00); val fold = androidx.compose.ui.graphics.Color(0xFF7A3B00)
            val bandTop = h * 0.10f; val bandBottom = h * 0.70f
            val l = w * 0.13f; val r = w * 0.87f
            // the tails: notched ends hanging lower than the band
            fun tailPath(outer: Float, inner: Float, notch: Float) = androidx.compose.ui.graphics.Path().apply {
                moveTo(outer, h * 0.30f); lineTo(inner, h * 0.38f); lineTo(inner, h * 0.98f); lineTo(outer, h * 0.90f); lineTo(outer + notch, h * 0.60f); close()
            }
            drawPath(tailPath(w * 0.02f, l + w * 0.03f, w * 0.035f), tail)
            drawPath(tailPath(w * 0.98f, r - w * 0.03f, -w * 0.035f), tail)
            // the folds where a tail disappears behind the band
            drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(l, bandBottom); lineTo(l + w * 0.03f, bandBottom); lineTo(l + w * 0.03f, h * 0.98f); close() }, fold)
            drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(r, bandBottom); lineTo(r - w * 0.03f, bandBottom); lineTo(r - w * 0.03f, h * 0.98f); close() }, fold)
            // the arched centre band
            val band = androidx.compose.ui.graphics.Path().apply {
                moveTo(l, h * 0.22f); quadraticTo(w / 2, -h * 0.08f, r, h * 0.22f)
                lineTo(r, bandBottom); quadraticTo(w / 2, h * 0.40f, l, bandBottom); close()
            }
            drawPath(band, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(androidx.compose.ui.graphics.Color(0xFFF7A12B), androidx.compose.ui.graphics.Color(0xFFE56A0A)), startY = bandTop, endY = bandBottom))
        }
        Text(
            text, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
                shadow = androidx.compose.ui.graphics.Shadow(androidx.compose.ui.graphics.Color(0xFF3A1A00), androidx.compose.ui.geometry.Offset(2f, 3f), 4f),
            ),
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }
}

/** The purple cloud with a down arrow of screenshot 5 (drawn). */
@Composable
private fun AmoCloudDownload(color: androidx.compose.ui.graphics.Color) {
    androidx.compose.foundation.Canvas(Modifier.size(64.dp, 52.dp)) {
        val w = size.width; val h = size.height
        drawCircle(color, h * 0.30f, androidx.compose.ui.geometry.Offset(w * 0.30f, h * 0.55f))
        drawCircle(color, h * 0.40f, androidx.compose.ui.geometry.Offset(w * 0.52f, h * 0.38f))
        drawCircle(color, h * 0.28f, androidx.compose.ui.geometry.Offset(w * 0.76f, h * 0.58f))
        drawRect(color, androidx.compose.ui.geometry.Offset(w * 0.30f, h * 0.55f), androidx.compose.ui.geometry.Size(w * 0.46f, h * 0.30f))
        val white = androidx.compose.ui.graphics.Color.White
        drawLine(white, androidx.compose.ui.geometry.Offset(w * 0.52f, h * 0.36f), androidx.compose.ui.geometry.Offset(w * 0.52f, h * 0.78f), strokeWidth = h * 0.07f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(white, androidx.compose.ui.geometry.Offset(w * 0.40f, h * 0.66f), androidx.compose.ui.geometry.Offset(w * 0.52f, h * 0.80f), strokeWidth = h * 0.07f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(white, androidx.compose.ui.geometry.Offset(w * 0.64f, h * 0.66f), androidx.compose.ui.geometry.Offset(w * 0.52f, h * 0.80f), strokeWidth = h * 0.07f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

/** "Network Status  ● Online" at the top right (screenshots 5, 6): a green dot and word when there is a network, grey when not. */
@Composable
private fun AmoNetworkRow(network: NetworkStatus) {
    val online = network != NetworkStatus.OFFLINE
    val dot = if (online) androidx.compose.ui.graphics.Color(0xFF2E7D32) else androidx.compose.ui.graphics.Color(0xFF616161)
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(stringResource(R.string.update_amo_network_status), style = MaterialTheme.typography.bodyMedium)
        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
        androidx.compose.foundation.Canvas(Modifier.size(10.dp)) { drawCircle(dot) }
        androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
        Text(stringResource(if (online) R.string.update_amo_online else R.string.update_amo_offline), color = dot, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * The new-day gate (min_version): [gate] BLOCKED shows the block with the way to update; FINISH_OPEN_DAY_ONLY shows a
 * banner and lets the open day go on. Upload is never blocked here.
 */
@Composable
fun DayGateBanner(gate: DayGate, onUpdate: () -> Unit, modifier: Modifier = Modifier) {
    when (gate) {
        DayGate.OPEN -> Unit
        DayGate.FINISH_OPEN_DAY_ONLY -> AronBanner(stringResource(R.string.update_finish_day_first), modifier, kind = BannerKind.Warning, onClick = onUpdate)
        DayGate.BLOCKED_UPDATE_REQUIRED -> Column(modifier.testTag(UpdateTags.DAY_BLOCKED), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            AronBanner(stringResource(R.string.update_day_blocked), kind = BannerKind.Error)
            AronPrimaryButton(stringResource(R.string.update_now), onUpdate, Modifier.fillMaxWidth())
        }
    }
}

/** The AMO update button (screenshot 5): a solid purple block with a white bold label; the look's purple holds 7:1 under it. */
@Composable
private fun AmoPurpleButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val look = com.aktcl.aron.core.ui.LocalAronLook.current
    androidx.compose.foundation.layout.Box(
        modifier.heightIn(min = com.aktcl.aron.core.ui.AronLook.ButtonHeight).clip(androidx.compose.foundation.shape.RoundedCornerShape(com.aktcl.aron.core.ui.AronLook.ButtonRadius))
            .background(if (enabled) look.purple else look.primaryDisabled).clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) { Text(text, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) }
}
