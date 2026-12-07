package com.aktcl.aron.feature.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.BannerKind
import com.aktcl.aron.core.ui.LocalAronColors
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.identifierDigits
import com.aktcl.aron.core.ui.localizedDigits

object OtpTags {
    const val BOXES = "otp_boxes"
    const val VERIFY = "otp_verify"
    const val MESSAGE = "otp_message"
    const val BACK = "otp_back"
    const val MANUAL_HEADING = "otp_manual_heading"
    const val MANUAL_NOTICE = "otp_manual_notice"
}

/** The four OTP boxes of screens-sr s1: 56 x 64 dp with 12 dp gaps (260 dp, centred). */
private val OtpBoxWidth = 56.dp
private val OtpBoxHeight = 64.dp

/**
 * Device OTP prompt (F-SR-002; screens-sr s1 "OTP step"): the same frame as login, the card with the title, the hint,
 * four boxes over ONE hidden text field (so paste, SMS autofill and TalkBack see a single field), the wrong, expired and
 * too-many-attempts texts in a danger line, and the bar primary "Verify" enabled at 4 digits. Back to login is always
 * reachable: after too many wrong codes or a lock the rep must be able to go back and ask for a new code.
 */
@Composable
fun OtpContent(
    state: OtpState,
    onDigits: (String) -> Unit,
    onVerify: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    appTitle: String? = null,
    onLanguageSelect: ((AppLanguage) -> Unit)? = null,
    sunlight: Boolean = false,
    onSunlight: ((Boolean) -> Unit)? = null,
) {
    val c = LocalAronColors.current
    com.aktcl.aron.core.ui.SecureScreen() // the typed code is not in recents or screenshots
    ScreenWithBar(modifier.fillMaxSize(), bar = {
        Column(Modifier.fillMaxWidth()) {
            // the disabled primary says why (android-glass s6.1); the reason slot stays reserved so the bar never jumps at the fourth digit
            AuthBar(
                primaryText = stringResource(R.string.otp_verify), onPrimary = onVerify, primaryTag = OtpTags.VERIFY,
                enabled = state.canVerify, busy = state.busy, reason = stringResource(R.string.otp_reason_digits),
            )
        }
    }) {
        ScrollColumn(contentPadding = PaddingValues(horizontal = AronTokens.Space.Screen), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            if (onLanguageSelect != null) AuthTopRow(onLanguageSelect, sunlight, onSunlight)
            if (appTitle != null) {
                Spacer(Modifier.height(AronTokens.Space.L))
                BrandBlock(appTitle)
                Spacer(Modifier.height(AronTokens.Space.L))
            }
            AuthCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(AronTokens.Space.L), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.otp_title), style = MaterialTheme.typography.titleLarge, color = LocalAronLook.current.ink, modifier = Modifier.fillMaxWidth())
                    // the code errors replace the hint in one danger line (screens-sr s1); the other refusals are banners under the boxes
                    val codeError = state.error?.takeIf { it == OtpError.INVALID || it == OtpError.EXPIRED || it == OtpError.ATTEMPTS_EXCEEDED }
                    if (codeError != null) {
                        DangerLine(stringResource(when (codeError) { OtpError.INVALID -> R.string.otp_invalid; OtpError.EXPIRED -> R.string.otp_expired; else -> R.string.otp_attempts }), Modifier.testTag(OtpTags.MESSAGE))
                    } else {
                        Text(stringResource(R.string.otp_hint), style = MaterialTheme.typography.bodyLarge, color = LocalAronLook.current.inkMuted, modifier = Modifier.fillMaxWidth())
                    }
                    OtpBoxes(state.digits, onDigits, enabled = !state.bound && !state.busy, error = codeError != null)
                    state.error?.takeIf { codeError == null }?.let {
                        AuthBanner(
                            stringResource(when (it) {
                                OtpError.LOCKED -> R.string.otp_locked
                                OtpError.OFFLINE -> R.string.otp_offline
                                OtpError.DEVICE_LIMIT -> R.string.otp_device_limit
                                OtpError.SIGN_IN_AGAIN -> R.string.otp_sign_in_again
                                else -> R.string.otp_other
                            }),
                            Modifier.testTag(OtpTags.MESSAGE), if (it == OtpError.OFFLINE) BannerKind.Offline else BannerKind.Error,
                        )
                    }
                    if (state.bound) AuthBanner(stringResource(R.string.otp_bound), kind = BannerKind.Success)
                }
            }
            if (onBack != null) AuthLink(stringResource(R.string.otp_back), onBack, Modifier.fillMaxWidth().testTag(OtpTags.BACK), enabled = !state.busy)
        }
    }
}

/** One `danger.container` line with the warning glyph and `danger.onContainer` words: the code error in the hint's place, never colour alone. */
@Composable
private fun DangerLine(text: String, modifier: Modifier = Modifier) {
    val c = LocalAronColors.current
    val bg = c.dangerContainer
    Row(
        modifier.fillMaxWidth().drawBehind { drawRoundRect(bg, cornerRadius = CornerRadius(AronTokens.Radius.Chip.toPx())) }.padding(horizontal = AronTokens.Space.M, vertical = AronTokens.Space.S),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.S),
    ) {
        Icon(AronIcons.Warning, contentDescription = null, tint = c.dangerOnContainer, modifier = Modifier.size(AronTokens.Size.IconSmall))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = c.dangerOnContainer, modifier = Modifier.weight(1f))
    }
}

/**
 * Four boxes drawn under one transparent field: the field has the focus, the keyboard (numeric) and the test tag; each
 * box shows one digit in the current language's digits; the box after the last digit carries the focus ring.
 */
@Composable
private fun OtpBoxes(digits: String, onDigits: (String) -> Unit, enabled: Boolean, error: Boolean, outline: Color? = null, digitColor: Color? = null) {
    val c = LocalAronColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shown = identifierDigits(digits) // the SR's code boxes show Latin digits (manual 04)
    val fill = if (enabled) c.surfaceSolidRaised else c.stateDisabledFill
    val idle = if (error) c.danger else outline ?: c.borderInput
    val focus = c.borderFocus
    val hairline = if (c.sunlight) AronTokens.Stroke.SunlightHairline else AronTokens.Stroke.Hairline
    val ring = if (c.sunlight) AronTokens.Stroke.SunlightFocus else AronTokens.Stroke.Focus
    val hint = stringResource(R.string.otp_hint)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(AronTokens.Space.M)) {
            repeat(OtpState.LENGTH) { i ->
                val active = focused && i == digits.length.coerceAtMost(OtpState.LENGTH - 1)
                Box(
                    Modifier.size(OtpBoxWidth, OtpBoxHeight).drawBehind {
                        val r = CornerRadius(AronTokens.Radius.Chip.toPx())
                        drawRoundRect(fill, cornerRadius = r)
                        val w = (if (active) ring else hairline).toPx()
                        drawRoundRect(if (active) focus else idle, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r.x - w / 2), style = Stroke(w))
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(shown.getOrNull(i)?.toString().orEmpty(), style = MaterialTheme.typography.headlineLarge, color = digitColor ?: LocalAronLook.current.ink, textAlign = TextAlign.Center)
                }
            }
        }
        // the one real field: transparent text and cursor, the whole box row as its touch target
        BasicTextField(
            value = digits,
            onValueChange = onDigits,
            modifier = Modifier.matchParentSize().testTag(OtpTags.BOXES).semantics { contentDescription = hint },
            enabled = enabled,
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineLarge.copy(color = Color.Transparent),
            cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            interactionSource = interaction,
        )
    }
}

/**
 * The OTP step of the owner's SR manual (screenshot 04, SRM-A-06): the gradient bar with the back chevron and "OTP যাচাইকরণ", the red
 * "Enter OTP" heading, the grey instruction, four boxes with a red outline and indigo digits (one hidden field underneath, as
 * [OtpContent]), the green full-width "Verify" pill, and the red explanation paragraph. The code errors replace the instruction in the
 * danger line; the other refusals are banners under the boxes. No resend, timer or phone number (the vendor shows none). Back returns to
 * login. The pill is disabled until four digits, with the reason as its description.
 */
@Composable
fun OtpManualContent(state: OtpState, onDigits: (String) -> Unit, onVerify: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    com.aktcl.aron.core.ui.SecureScreen() // the typed code is not in recents or screenshots
    Column(modifier.fillMaxSize().background(look.page)) {
        com.aktcl.aron.core.ui.aron.AronTopBar(stringResource(R.string.otp_manual_title), onBack = onBack, backLabel = stringResource(R.string.otp_back)) // manual 04: the title is Bangla in both languages, the texts below are English
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).imePadding()
                .padding(horizontal = AronTokens.Space.Screen, vertical = AronTokens.Space.L),
            verticalArrangement = Arrangement.spacedBy(AronTokens.Space.L), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.otp_manual_heading), style = TextStyle(color = look.red, fontSize = 30.sp, fontWeight = FontWeight.Bold),
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().testTag(OtpTags.MANUAL_HEADING),
            )
            val codeError = state.error?.takeIf { it == OtpError.INVALID || it == OtpError.EXPIRED || it == OtpError.ATTEMPTS_EXCEEDED }
            if (codeError != null) {
                DangerLine(stringResource(when (codeError) { OtpError.INVALID -> R.string.otp_invalid; OtpError.EXPIRED -> R.string.otp_expired; else -> R.string.otp_attempts }), Modifier.testTag(OtpTags.MESSAGE))
            } else {
                Text(stringResource(R.string.otp_manual_hint), style = MaterialTheme.typography.bodyLarge, color = look.inkMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            OtpBoxes(state.digits, onDigits, enabled = !state.bound && !state.busy, error = codeError != null, outline = look.red, digitColor = look.printStart)
            state.error?.takeIf { codeError == null }?.let {
                AuthBanner(
                    stringResource(when (it) {
                        OtpError.LOCKED -> R.string.otp_locked
                        OtpError.OFFLINE -> R.string.otp_offline
                        OtpError.DEVICE_LIMIT -> R.string.otp_device_limit
                        OtpError.SIGN_IN_AGAIN -> R.string.otp_sign_in_again
                        else -> R.string.otp_other
                    }),
                    Modifier.testTag(OtpTags.MESSAGE), if (it == OtpError.OFFLINE) BannerKind.Offline else BannerKind.Error,
                )
            }
            if (state.bound) AuthBanner(stringResource(R.string.otp_bound), kind = BannerKind.Success)
            val green = if (look.sunlight) Color(0xFF14493E) else Color(0xFF26806F)
            val enabled = state.canVerify
            val reason = stringResource(R.string.otp_reason_digits)
            Box(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(50)).background(if (enabled) green else look.primaryDisabled)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onVerify)
                    .semantics { if (!enabled) stateDescription = reason }
                    .testTag(OtpTags.VERIFY),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (state.busy) R.string.auth_logging_in else R.string.otp_manual_verify),
                    style = TextStyle(color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold), textAlign = TextAlign.Center,
                )
            }
            Text(
                stringResource(R.string.otp_manual_notice), style = TextStyle(color = look.red, fontSize = 15.sp), textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag(OtpTags.MANUAL_NOTICE),
            )
        }
    }
}
