package com.aktcl.aron.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.res.painterResource
import com.aktcl.aron.core.ui.aron.AronTile
import kotlinx.coroutines.launch
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronListRow
import com.aktcl.aron.core.ui.aron.AronScaffold as ParityScaffold
import com.aktcl.aron.core.ui.aron.AronSwitchRow
import com.aktcl.aron.core.ui.aron.AronTopBar as ParityTopBar
import com.aktcl.aron.core.ui.R as CoreR
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.aktcl.aron.core.ui.AronYesButton
import com.aktcl.aron.core.ui.AronNoButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronCard
import com.aktcl.aron.core.ui.AronConfirmDialog
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronSectionLabel
import com.aktcl.aron.core.ui.AronSegmented
import com.aktcl.aron.core.ui.AronStatusChip
import com.aktcl.aron.core.ui.AronTextButton
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.ChipForm
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.RowPosition
import com.aktcl.aron.core.ui.SyncChipState
import com.aktcl.aron.core.ui.localizedDigits

/** What the Update Configuration tile found (SRM-B-52): a new one applied, the phone already had the latest, or it could not pull. */
enum class ConfigUpdate { UPDATED, ALREADY_CURRENT, FAILED }

object SettingsTags {
    const val LOGOUT = "set_logout"
    const val VERSION = "set_version"
    const val UPDATE = "set_update"
    const val PHOTOS_WIFI = "set_photos_wifi"
    const val SUPPORT = "set_support"
    const val PRINTER = "set_printer"
    const val SUNLIGHT = "set_sunlight"
    const val LANGUAGE = "set_language"
    const val LANGUAGE_MENU = "set_language_menu"
    const val UPDATE_CONFIG = "set_update_config"
    const val CONFIG_DIALOG = "set_config_dialog"
    const val SUBMIT_WARNING = "set_submit_warning"
}

/**
 * Settings (screens-sr s14; F-SR-005 language, F-SR-007 Logout): grouped field cards with 56 dp rows under `type.label`
 * group labels. The language switch persists in the app locale store; the sun switch is the same preference as the Home
 * header; Logout asks for confirmation and keeps the local database (the SR's saved work still uploads). [versionText]
 * is the single version string. Rows whose callback is null are not shown.
 */
@Composable
fun SettingsContent(
    versionText: String,
    onLanguageSelect: (AppLanguage) -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    /** "App update" row (SR p7): opens the update page. Shown when non-null. */
    onUpdate: (() -> Unit)? = null,
    /** A newer release is waiting: the row says so. */
    updateAvailable: Boolean = false,
    /** "Photos only on Wi-Fi" switch (F-SYS-037). Shown when non-null. */
    photosWifiOnly: Boolean? = null,
    onPhotosWifiOnly: (Boolean) -> Unit = {},
    /** "PDA to Support" tile (F-SYS-021). Shown when non-null. */
    onSupport: (() -> Unit)? = null,
    /** "Printer diagnostics" (D-PRINT-02): Bluetooth, permissions, paired devices, test pages, report. Shown when non-null. */
    onPrinter: (() -> Unit)? = null,
    /** The top bar's back; null hides the back button (the screen is then a root). */
    onBack: (() -> Unit)? = null,
    /** The sun switch row (docs/32 s2a item 5); shown when non-null. */
    sunlight: Boolean? = null,
    onSunlight: (Boolean) -> Unit = {},
    /** The status chip of the top bar; shown when non-null. */
    sync: SyncChipState? = null,
    onSync: (() -> Unit)? = null,
    /** The device line (battery, free storage, pending uploads, last sync; moved here from Home): shown when non-null. */
    health: DeviceHealth? = null,
    /**
     * "Update Configuration" tile (SRM-B-52): pulls the bundle and configuration now (applied in place, nothing closes; owner
     * question 5 default) and says what it found. Shown when non-null. [configDownloading] is the day's own download flag, so a
     * pull that something else started also shows the busy label.
     */
    onUpdateConfig: (suspend () -> ConfigUpdate)? = null,
    configDownloading: Boolean = false,
    /**
     * SRM-B-55: asked when Log out is tapped; true = today has sales or visits and no Sales Submit, so the rep is reminded
     * first. Null = no check (AMO, TSO and previews log out as before).
     */
    submitPending: (suspend () -> Boolean)? = null,
    /** The warning's "বিক্রয় জমা" button: opens the Sales Submit screen. */
    onSalesSubmit: (() -> Unit)? = null,
    /**
     * The SR app (owner 2026-12-06, the vendor wins): only the vendor's tiles, no rows under them, no sync chip; the log-out box asks
     * the question alone under the blue "i"; the configuration box is the vendor's green-tick box and closes the app on OK ([onConfigClose]).
     */
    vendorLayout: Boolean = false,
    onConfigClose: (() -> Unit)? = null,
) {
    val look = LocalAronLook.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    var submitWarning by rememberSaveable { mutableStateOf(false) }
    // not saved: the pull's job lives in this composition's scope, so a recreated screen starts with the tile free again
    var configRunning by remember { mutableStateOf(false) }
    var configResult by rememberSaveable { mutableStateOf<ConfigUpdate?>(null) }
    val configBusy = configRunning || configDownloading
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val language = LocalAppLanguage.current
    ParityScaffold(
        modifier = modifier,
        topBar = {
            ParityTopBar(
                stringResource(R.string.set_title), onBack = onBack, backLabel = stringResource(CoreR.string.core_ui_back),
                trailing = { if (sync != null && !vendorLayout) AronStatusChip(sync, form = ChipForm.Compact, onClick = onSync) },
            )
        },
    ) {
        Column(
            // Apsis 63: the tiles sit 10.5 dp from the edge and 7 dp apart
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (vendorLayout) 10.5.dp else 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (vendorLayout) 7.dp else 10.dp),
        ) {
            // The reference tiles in the owner's own order (screenshots 63 and 64): row 1 is the language drop-down,
            // PDA টু সাপোর্ট and লগ আউট; the green Update Configuration tile opens row 2 at the left. Each carries its own
            // art, as the manual draws it. Three to a row, dropping to two and then one as the font grows, so a long Bangla
            // label reflows instead of clipping.
            val tiles = buildList<@Composable (Modifier) -> Unit> {
                add { m -> if (vendorLayout) VendorLanguageTile(language, onLanguageSelect, m) else LanguageTile(language, onLanguageSelect, m) }
                onSupport?.let { go -> add { m -> AronTile(stringResource(R.string.set_support), painterResource(R.drawable.home_art_pda_support), go, m.testTag(SettingsTags.SUPPORT), grey = com.aktcl.aron.core.ui.LocalSrManualLook.current, boldLabel = com.aktcl.aron.core.ui.LocalSrManualLook.current, iconSize = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) 48.dp else null) } }
                add { m ->
                    AronTile(
                        stringResource(R.string.set_logout), painterResource(R.drawable.home_art_logout),
                        {
                            if (submitPending == null) confirm = true
                            else scope.launch {
                                // a failed read must not block Log out: it falls back to the normal confirm
                                val pending = try { submitPending() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
                                if (pending) submitWarning = true else confirm = true
                            }
                        },
                        m.testTag(SettingsTags.LOGOUT), glyph = com.aktcl.aron.core.ui.AronIcons.Logout, grey = com.aktcl.aron.core.ui.LocalSrManualLook.current, boldLabel = com.aktcl.aron.core.ui.LocalSrManualLook.current, iconSize = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) 48.dp else null,
                    )
                }
                onUpdateConfig?.let { run ->
                    add { m ->
                        AronTile(
                            stringResource(if (configBusy) R.string.set_update_config_busy else R.string.set_update_config), painterResource(R.drawable.home_art_update_config),
                            { if (!configBusy) { configRunning = true; scope.launch { try { configResult = run() } finally { configRunning = false } } } },
                            m.testTag(SettingsTags.UPDATE_CONFIG), grey = com.aktcl.aron.core.ui.LocalSrManualLook.current, boldLabel = com.aktcl.aron.core.ui.LocalSrManualLook.current, iconSize = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) 48.dp else null,
                        )
                    }
                }
            }
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val columns = if (scale >= AronTokens.Size.OneColumnFontScale) 1 else if (scale >= 1.3f) 2 else 3
            tiles.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (vendorLayout) 7.dp else 10.dp)) {
                    group.forEach { t -> t(Modifier.weight(1f)) }
                    repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            // display: the sun switch and the photo rule
            if (!vendorLayout && (sunlight != null || photosWifiOnly != null)) {
                GroupLabel(stringResource(R.string.set_group_display))
                sunlight?.let { on ->
                    AronSwitchRow(stringResource(R.string.hm_sunlight), on, onSunlight, Modifier.testTag(SettingsTags.SUNLIGHT), subtitle = stringResource(R.string.set_sunlight_hint))
                }
                photosWifiOnly?.let { on ->
                    AronSwitchRow(stringResource(R.string.set_photos_wifi_only), on, onPhotosWifiOnly, Modifier.testTag(SettingsTags.PHOTOS_WIFI))
                }
            }
            // device: PDA to Support
            if (!vendorLayout && onPrinter != null) {
                GroupLabel(stringResource(R.string.set_group_device))
                onPrinter?.let { AronListRow(stringResource(R.string.set_printer), Modifier.testTag(SettingsTags.PRINTER), onClick = it, trailing = "›") }
            }
            // device status: the line Home no longer carries (battery, free storage, waiting uploads, last sync)
            health?.takeIf { !vendorLayout }?.let { h ->
                GroupLabel(stringResource(R.string.set_group_status))
                SrDeviceLine(h)
            }
            // account: version, update, logout
            if (!vendorLayout) GroupLabel(stringResource(R.string.set_group_account))
            if (!vendorLayout) AronListRow(
                stringResource(R.string.set_version, localizedDigits(versionText)), Modifier.testTag(SettingsTags.VERSION),
                subtitle = if (onUpdate != null) stringResource(if (updateAvailable) R.string.set_update_hint else R.string.set_update_current) else null,
            )
            if (!vendorLayout && onUpdate != null) {
                AronListRow(
                    stringResource(if (updateAvailable) R.string.set_update_available else R.string.set_update), Modifier.testTag(SettingsTags.UPDATE),
                    onClick = onUpdate, trailing = "›",
                )
            }
        }
    }
    if (submitWarning) {
        // back or a tap outside cancels and stays in Settings; only "Log out anyway" goes on to the logout confirm
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { submitWarning = false },
            title = { Text(stringResource(R.string.set_submit_warning_title)) },
            text = { Text(stringResource(R.string.set_submit_warning_message)) },
            confirmButton = { AronYesButton(stringResource(R.string.set_submit_warning_submit), { submitWarning = false; if (onSalesSubmit != null) onSalesSubmit() }) },
            dismissButton = { AronNoButton(stringResource(R.string.set_submit_warning_anyway), { submitWarning = false; confirm = true }) },
        )
    }
    configResult?.let { r ->
        if (vendorLayout) {
            // the vendor's box: green tick, blue title, black sentence, green ওকে; "updated" closes the app as its sentence says
            com.aktcl.aron.core.ui.AronManualDialog(
                if (r == ConfigUpdate.UPDATED) com.aktcl.aron.core.ui.ManualDialogKind.Success else com.aktcl.aron.core.ui.ManualDialogKind.Warning,
                stringResource(when (r) { ConfigUpdate.UPDATED -> R.string.set_config_done_title; ConfigUpdate.ALREADY_CURRENT -> R.string.set_config_current_title; ConfigUpdate.FAILED -> R.string.set_config_failed_title }),
                stringResource(when (r) { ConfigUpdate.UPDATED -> R.string.set_config_done_message_close; ConfigUpdate.ALREADY_CURRENT -> R.string.set_config_current_message; ConfigUpdate.FAILED -> R.string.set_config_failed_message }),
                stringResource(R.string.set_ok), onConfirm = { configResult = null; if (r == ConfigUpdate.UPDATED) onConfigClose?.invoke() },
                dismissable = false,
            )
        } else
        com.aktcl.aron.core.ui.AronInfoDialog(
            stringResource(when (r) { ConfigUpdate.UPDATED -> R.string.set_config_done_title; ConfigUpdate.ALREADY_CURRENT -> R.string.set_config_current_title; ConfigUpdate.FAILED -> R.string.set_config_failed_title }),
            stringResource(when (r) { ConfigUpdate.UPDATED -> R.string.set_config_done_message; ConfigUpdate.ALREADY_CURRENT -> R.string.set_config_current_message; ConfigUpdate.FAILED -> R.string.set_config_failed_message }),
            stringResource(R.string.set_ok), onDismiss = { configResult = null },
        )
    }
    if (confirm) {
        if (vendorLayout) com.aktcl.aron.core.ui.AronManualDialog(
            com.aktcl.aron.core.ui.ManualDialogKind.Info, stringResource(R.string.set_logout_title), null,
            stringResource(R.string.set_logout_confirm), { confirm = false; onLogout() }, stringResource(R.string.set_cancel), { confirm = false },
        ) else AronConfirmDialog(
            stringResource(R.string.set_logout_title), stringResource(R.string.set_logout_message),
            stringResource(R.string.set_logout_confirm), stringResource(R.string.set_cancel),
            onConfirm = { confirm = false; onLogout() }, onDismiss = { confirm = false },
        )
    }
}

private val VendorPopupFill = Color(0xFFFDF7FF)
private val VendorPopupInk = Color(0xFF6B4C9A)

/** A small grey group label above a block of rows. */
@Composable
private fun GroupLabel(text: String) {
    Text(text, color = LocalAronLook.current.inkMuted, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp, top = 6.dp).semantics { heading() })
}

/** The language drop-down tile: the current language ("en" / "বাংলা"), a menu of the two on tap. */
@Composable
private fun LanguageTile(current: AppLanguage, onSelect: (AppLanguage) -> Unit, modifier: Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val bn = stringResource(CoreR.string.core_ui_language_bangla)
    val en = stringResource(CoreR.string.core_ui_language_english)
    Box(modifier) {
        // L4: the tile shows "en" as the current app does (SR shot 63); the menu below keeps "English"
        AronTile(if (current == AppLanguage.BN) bn else stringResource(CoreR.string.core_ui_language_english_short), null, { open = true }, Modifier.fillMaxWidth().testTag(SettingsTags.LANGUAGE), glyph = com.aktcl.aron.core.ui.AronIcons.Language, grey = com.aktcl.aron.core.ui.LocalSrManualLook.current, boldLabel = com.aktcl.aron.core.ui.LocalSrManualLook.current, iconSize = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) 48.dp else null)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(AppLanguage.BN to bn, AppLanguage.EN to en).forEach { (l, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; if (l != current) onSelect(l) })
            }
        }
    }
}

/** The vendor's language tile (manual 63): a flag, the current language and a drop-down arrow on one centred line; the menu lists "en" and "বাংলা" each with a flag. */
@Composable
private fun VendorLanguageTile(current: AppLanguage, onSelect: (AppLanguage) -> Unit, modifier: Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val look = LocalAronLook.current
    val bn = stringResource(CoreR.string.core_ui_language_bangla)
    val en = stringResource(CoreR.string.core_ui_language_english_short)
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    Box(modifier) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 92.dp).testTag(SettingsTags.LANGUAGE)
                .clip(shape).background(look.tileMenu)
                .clickable(role = Role.Button) { open = true },
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Icon(AronIcons.Flag, contentDescription = null, tint = look.ink, modifier = Modifier.size(24.dp))
                Text(if (current == AppLanguage.BN) bn else en, color = look.purple, fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Normal, modifier = Modifier.padding(horizontal = 4.dp))
                Icon(AronIcons.ExpandMore, contentDescription = null, tint = look.purple, modifier = Modifier.size(20.dp))
            }
        }
        // shot 63: a small pale popup that opens over the tile at the top left, each language beside the same black flag, regular weight
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            offset = androidx.compose.ui.unit.DpOffset(4.dp, (-96).dp),
            modifier = Modifier.background(VendorPopupFill).testTag(SettingsTags.LANGUAGE_MENU),
        ) {
            listOf(AppLanguage.EN to en, AppLanguage.BN to bn).forEach { (l, label) ->
                DropdownMenuItem(
                    text = { Text(label, color = VendorPopupInk, fontSize = 18.sp) },
                    leadingIcon = { Icon(AronIcons.Flag, contentDescription = null, tint = Color(0xFF1C1B1F), modifier = Modifier.size(28.dp)) },
                    onClick = { open = false; if (l != current) onSelect(l) },
                )
            }
        }
    }
}
