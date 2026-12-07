package com.aktcl.aron.feature.outlet

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronTokens
import com.aktcl.aron.core.ui.AronLook
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronField

/** One choice of a [SearchPickerField]: [key] is stable (a cluster or outlet id as text), [label] is what the rep reads and searches. */
data class PickItem(val key: String, val label: String)

object SearchPickerTags {
    const val DIALOG_SEARCH = "pk_search"
    const val DIALOG_CLEAR = "pk_clear"
    const val DIALOG_LIST = "pk_list"
    fun field(tag: String) = "pk_field_$tag"
    fun item(key: String) = "pk_item_$key"
}

/** The rows whose label contains [query] (trimmed, case-insensitive); an empty query keeps every row in its order. */
fun filterPickItems(items: List<PickItem>, query: String): List<PickItem> {
    val q = query.trim().lowercase()
    return if (q.isEmpty()) items else items.filter { it.label.lowercase().contains(q) }
}

/**
 * The manual's drop-down (screenshots 42-44): a white card holding the field [title] (or the chosen [selected] label) and a caret; a tap opens
 * a dialog titled [title] with a search box hinted [searchHint] (with a clear button) over a vertical list. Works offline, over the local lists.
 * [tag] names the field for tests. A chosen item closes the dialog and is handed to [onPick].
 */
@Composable
fun SearchPickerField(
    title: String, searchHint: String, items: List<PickItem>, selected: PickItem?, onPick: (PickItem) -> Unit, tag: String,
    modifier: Modifier = Modifier, enabled: Boolean = true, emptyText: String? = null, isError: Boolean = false,
    /** The manual's round status marker before a chosen outlet (screenshots 43, 44); its colour only repeats what the label already says. */
    leadingDot: Color? = null,
    /** Shot 44: the change-information retailer drop-down sits alone in its card, no label above it. */
    showLabel: Boolean = true,
    /** Shot 43: the empty retailer box is a plain box; the caret shows once a choice is made (the cluster box always has it). */
    showCaret: Boolean = true,
) {
    val look = LocalAronLook.current
    var open by rememberSaveable(tag) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val sr = com.aktcl.aron.core.ui.LocalSrManualLook.current
    val fieldShape = RoundedCornerShape(if (sr) 6.dp else 8.dp)
    // the old SR's form field (manual 42, 43): a white card, the label above, and the choice in a purple-outlined box with the caret
    val edge = if (isError) look.red else look.purple
    // Apsis 44: a chosen outlet in the change-information card is a plain row (dot, text, caret) with no outline
    val plain = sr && !showLabel && selected != null
    Column(
        modifier.fillMaxWidth().clip(shape).background(look.card).padding(if (plain) PaddingValues(horizontal = 11.dp, vertical = 4.dp) else if (sr) PaddingValues(horizontal = 11.dp, vertical = 16.dp) else PaddingValues(AronTokens.Space.L)),
        verticalArrangement = Arrangement.spacedBy(if (sr) 10.dp else AronTokens.Space.M), // Apsis 42, 43: 11 dp inside the card, label to field 10 dp
    ) {
        // with nothing chosen the box repeats the label as its grey hint, so the label above is for the eye only (one spoken text, as before)
        if (showLabel) Text(title, style = MaterialTheme.typography.bodyLarge, color = look.ink, modifier = if (selected == null) Modifier.clearAndSetSemantics { } else Modifier)
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (plain) 44.dp else if (sr) 41.5.dp else AronTokens.Touch.Min).clip(fieldShape).then(if (plain) Modifier else Modifier.border(if (sr) 1.dp else 1.5.dp, edge, fieldShape))
                .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
                .padding(horizontal = AronTokens.Space.L, vertical = if (sr) 4.dp else AronTokens.Space.M).testTag(SearchPickerTags.field(tag)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingDot != null) {
                Box(Modifier.padding(end = 10.dp).size(14.dp).clip(androidx.compose.foundation.shape.CircleShape).background(leadingDot))
            }
            Text(
                selected?.label ?: title, Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge, color = if (selected != null) look.ink else look.inkMuted,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (showCaret) Icon(AronIcons.ExpandMore, contentDescription = null, tint = look.ink)
        }
    }
    if (open) PickerDialog(title, searchHint, items, emptyText, onDismiss = { open = false }, onPick = { open = false; onPick(it) })
}

@Composable
private fun PickerDialog(title: String, searchHint: String, items: List<PickItem>, emptyText: String?, onDismiss: () -> Unit, onPick: (PickItem) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val clear = stringResource(R.string.out_pick_clear)
    val none = emptyText ?: stringResource(R.string.out_pick_none) // read outside the dialog window (its context may not carry the app language)
    Dialog(onDismissRequest = onDismiss) { PickerSheet(title, searchHint, items, query, { query = it }, none, clear, onPick) }
}

/**
 * The inside of the picker's dialog (manual 43): the title, the search box with its clear cross, and the list (or [none]). Stateless, so the golden can record it without a
 * dialog window (a focused text field in a window keeps the test clock from idling); the dialog above only holds [query].
 */
@Composable
fun PickerSheet(title: String, searchHint: String, items: List<PickItem>, query: String, onQuery: (String) -> Unit, none: String, clear: String, onPick: (PickItem) -> Unit) {
    val look = LocalAronLook.current
    val colors = com.aktcl.aron.core.ui.LocalAronColors.current
    val shown = remember(items, query) { filterPickItems(items, query) }
    if (com.aktcl.aron.core.ui.LocalSrManualLook.current) {
        // manual 42 right: the title centred over a rule, the search row (hint centred, red cross at the right) between two rules, then the centred list
        val rule = look.ink.copy(alpha = 0.7f)
        Column(
            Modifier.fillMaxWidth().heightIn(max = 520.dp).clip(RoundedCornerShape(28.dp)).background(if (colors.sunlight) colors.surfaceSolid else AronLook.LavenderPanel),
        ) {
            Text(title, Modifier.fillMaxWidth().padding(vertical = 20.dp, horizontal = 16.dp), style = MaterialTheme.typography.titleMedium, color = look.ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Box(Modifier.fillMaxWidth().height(1.dp).background(rule))
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
                androidx.compose.foundation.text.BasicTextField(
                    query, onQuery, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = look.ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(look.purple),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 48.dp).testTag(SearchPickerTags.DIALOG_SEARCH),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.Center) {
                            if (query.isEmpty()) Text(searchHint, style = MaterialTheme.typography.bodyLarge, color = look.inkMuted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    Box(Modifier.align(Alignment.CenterEnd).clickable(role = Role.Button) { onQuery("") }.semantics { contentDescription = clear }.testTag(SearchPickerTags.DIALOG_CLEAR).padding(12.dp)) {
                        Icon(AronIcons.Close, contentDescription = null, tint = look.red)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(rule))
            if (shown.isEmpty()) {
                Text(none, Modifier.fillMaxWidth().padding(AronTokens.Space.L), style = MaterialTheme.typography.bodyMedium, color = look.inkMuted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            } else {
                LazyColumn(Modifier.fillMaxWidth().testTag(SearchPickerTags.DIALOG_LIST), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
                    items(shown, key = { it.key }) { it0 ->
                        Text(
                            it0.label,
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onPick(it0) }.padding(vertical = 14.dp, horizontal = 12.dp).testTag(SearchPickerTags.item(it0.key)),
                            style = MaterialTheme.typography.bodyLarge, color = look.ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }
        return
    }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 520.dp).clip(RoundedCornerShape(28.dp)).background(if (colors.sunlight) colors.surfaceSolid else AronLook.LavenderPanel).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(AronTokens.Space.M),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = look.ink)
        AronField(
            query, onQuery, searchHint, Modifier.fillMaxWidth(), fieldModifier = Modifier.testTag(SearchPickerTags.DIALOG_SEARCH),
            trailing = if (query.isNotEmpty()) ({
                Box(Modifier.clickable(role = Role.Button) { onQuery("") }.semantics { contentDescription = clear }.testTag(SearchPickerTags.DIALOG_CLEAR).padding(8.dp)) {
                    Icon(AronIcons.Close, contentDescription = null, tint = look.inkMuted)
                }
            }) else null,
        )
        if (shown.isEmpty()) {
            Text(none, style = MaterialTheme.typography.bodyMedium, color = look.inkMuted, modifier = Modifier.padding(vertical = AronTokens.Space.M))
        } else {
            LazyColumn(Modifier.fillMaxWidth().testTag(SearchPickerTags.DIALOG_LIST)) {
                items(shown, key = { it.key }) { it0 ->
                    Text(
                        it0.label,
                        Modifier.fillMaxWidth().heightIn(min = AronTokens.Touch.Min).clickable(role = Role.Button) { onPick(it0) }.padding(vertical = 12.dp, horizontal = 4.dp).testTag(SearchPickerTags.item(it0.key)),
                        style = MaterialTheme.typography.bodyLarge, color = look.ink,
                    )
                }
            }
        }
    }
}
