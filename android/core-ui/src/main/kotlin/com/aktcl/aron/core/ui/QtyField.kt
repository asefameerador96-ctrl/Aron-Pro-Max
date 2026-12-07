package com.aktcl.aron.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import com.aktcl.aron.core.common.LocaleDigits
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** What a typed quantity means: the whole number it holds, and whether it had to be pulled down to [QtyInput.parse]'s limit. */
data class TypedQty(val value: Int, val clamped: Boolean)

/** Parsing of a typed quantity (Latin or Bengali digits, anything else ignored); pure, shared by [AronQtyField] and its tests. */
object QtyInput {
    /** Digits only; an empty or digit-free text is 0; a value above [max] is accepted down to [max] and reported as clamped. */
    fun parse(text: String, max: Int): TypedQty {
        val digits = text.map { if (it in '০'..'৯') '0' + (it - '০') else it }.filter { it in '0'..'9' }.take(MAX_DIGITS)
        if (digits.isEmpty()) return TypedQty(0, false)
        val n = digits.joinToString("").toLong()
        return if (n > max) TypedQty(max.coerceAtLeast(0), true) else TypedQty(n.toInt(), false)
    }

    /** Longer inputs are cut: no quantity of the app needs more than nine digits, and it keeps the arithmetic in Long. */
    const val MAX_DIGITS = 9
}

/**
 * The typed-quantity field that sits next to [AronStepper] (owner ruling D-17: a rep may type a count instead of stepping to it).
 * The field is a numeric keypad box showing [value] in the app's digits; every keystroke is parsed by [QtyInput.parse], and a
 * number above [max] is accepted down to [max] and flagged in words ([clampedText], e.g. "Most you can enter: 40") with a
 * warning icon, so the rep sees what happened and never silently loses a digit. [name] is the spoken name. A change made
 * elsewhere (the stepper) replaces the text.
 */
@Composable
fun AronQtyField(
    value: Int,
    onValueChange: (Int) -> Unit,
    name: String,
    max: Int,
    clampedText: @Composable (Int) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** The SR look's flat box of the QC entry page (Apsis 26): a 22 dp high white box with a thin grey edge, typed with a bare text field. */
    compact: Boolean = false,
) {
    val c = LocalAronColors.current
    val manual = LocalSrManualLook.current // the vendor SR types Latin digits, a blank thin box for zero
    val lang = if (manual) com.aktcl.aron.core.common.AppLanguage.EN else LocalAppLanguage.current
    val shown = { n: Int -> if (n > 0) LocaleDigits.formatInteger(n.toLong(), lang) else "" }
    var text by remember { mutableStateOf(shown(value)) }
    var clamped by remember { mutableStateOf(false) }
    // the stepper (or a restore) changed the number: show it, unless the text already means that number
    LaunchedEffect(value) { if (QtyInput.parse(text, Int.MAX_VALUE).value != value) { text = shown(value); clamped = false } }
    val change = { raw: String ->
        val typed = QtyInput.parse(raw, max)
        clamped = typed.clamped
        text = shown(typed.value)
        if (typed.value != value) onValueChange(typed.value)
    }
    Column {
        if (manual && compact) {
            val flat = RoundedCornerShape(5.dp)
            androidx.compose.foundation.text.BasicTextField(
                value = text, onValueChange = change, enabled = enabled, singleLine = true,
                modifier = modifier.width(QtyFieldWidth).height(22.dp).semantics { contentDescription = name },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = c.textPrimary, textAlign = TextAlign.Center),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                decorationBox = { inner ->
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxSize().background(if (enabled) Color.White else c.stateDisabledFill, flat).border(1.dp, Color(0xFF616161), flat),
                        contentAlignment = Alignment.Center,
                    ) { inner() }
                },
            )
        } else OutlinedTextField(
            value = text,
            onValueChange = change,
            enabled = enabled, singleLine = true, isError = clamped,
            placeholder = if (manual) null else { { Text(localizedNumber(0L), style = MaterialTheme.typography.titleMedium, color = c.textPlaceholder, textAlign = TextAlign.Center) } },
            modifier = modifier.width(QtyFieldWidth).heightIn(min = if (manual) 44.dp else AronTokens.Touch.Primary).semantics { contentDescription = name },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(if (manual) 8.dp else AronTokens.Radius.Chip),
            textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = TextAlign.Center),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = if (manual) Color.White else c.surfaceSolidRaised, unfocusedContainerColor = if (manual) Color.White else c.surfaceSolidRaised, errorContainerColor = if (manual) Color.White else c.surfaceSolidRaised, disabledContainerColor = c.stateDisabledFill,
                focusedBorderColor = c.borderFocus, unfocusedBorderColor = if (manual) Color(0xFF616161) else c.borderInput, errorBorderColor = c.danger, // Apsis 26: a white box with a thin dark grey edge
                focusedTextColor = c.textPrimary, unfocusedTextColor = c.textPrimary, errorTextColor = c.textPrimary, disabledTextColor = c.stateDisabledLabel,
                cursorColor = c.accent,
            ),
        )
        if (clamped) {
            // colour is never the only cue: the icon and the words say the number was pulled down
            Row(Modifier.padding(top = AronTokens.Space.Xs), verticalAlignment = Alignment.CenterVertically) {
                Icon(AronIcons.Warning, contentDescription = null, tint = c.danger, modifier = Modifier.size(AronTokens.Size.IconSmall))
                Text(clampedText(max), Modifier.padding(start = AronTokens.Space.Xs), style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
            }
        }
    }
}

private val QtyFieldWidth = 104.dp
