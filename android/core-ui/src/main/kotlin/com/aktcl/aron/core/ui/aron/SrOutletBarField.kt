package com.aktcl.aron.core.ui.aron

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The SR's compact outlet bar (Apsis 19, 20, 36): a white pill with the brown programme and blue due dots, the outlet in one line of small green text,
 * the amount in small purple (`suffix`, already formatted, e.g. ": 65.00 BDT") and a grey drop-down arrow. A tap anywhere on it ([onClick]) opens the retailer list.
 */
@Composable
fun SrOutletBarField(label: String, suffix: String?, programme: Boolean, due: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape).background(Color.White)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Apsis 19, 20: the brown disc shows for an outlet of a programme and the blue one for an outlet with a due; an outlet with neither has none
        if (programme) { Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF6D4C41))); Spacer(Modifier.width(4.dp)) }
        if (due) { Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF1E73BE))); Spacer(Modifier.width(4.dp)) }
        Spacer(Modifier.width(2.dp))
        Text(label, color = Color(0xFF0F7B45), fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        suffix?.let { Text(it, color = Color(0xFF3F3A8C), fontSize = 9.sp, modifier = Modifier.padding(start = 6.dp), maxLines = 1) }
        Canvas(Modifier.padding(start = 6.dp).size(width = 16.dp, height = 22.dp)) {
            val w = size.width; val h = size.height
            drawPath(Path().apply { moveTo(0f, h * 0.4f); lineTo(w, h * 0.4f); lineTo(w / 2f, h * 0.65f); close() }, Color(0xFF444444))
        }
    }
}
