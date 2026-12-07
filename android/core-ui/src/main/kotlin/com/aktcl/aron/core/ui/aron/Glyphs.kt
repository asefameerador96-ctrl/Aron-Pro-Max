package com.aktcl.aron.core.ui.aron

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.drawscope.scale
import kotlin.math.min

/**
 * The small UI glyphs of the existing Aron chrome (back chevron, gear, avatar person, caret, printer, minus and plus), drawn on a
 * Canvas so the kit needs no icon library and no bitmap. Every glyph is decorative: the touch target that holds it carries the label.
 */
internal object Glyph {
    fun DrawScope.chevronBack(color: Color) {
        val s = min(size.width, size.height)
        val w = s * 0.085f  // thinner, as the reference chevron
        val p = Path().apply {
            moveTo(center.x + s * 0.12f, center.y - s * 0.24f)
            lineTo(center.x - s * 0.12f, center.y)
            lineTo(center.x + s * 0.12f, center.y + s * 0.24f)
        }
        drawPath(p, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    /** The AMO back arrow (owner screenshots amo/14-77): an outlined, rounded triangle pointing left, no chip. */
    fun DrawScope.triangleBack(color: Color) {
        val s = min(size.width, size.height)
        val p = Path().apply {
            moveTo(center.x + s * 0.20f, center.y - s * 0.27f)
            lineTo(center.x - s * 0.26f, center.y)
            lineTo(center.x + s * 0.20f, center.y + s * 0.27f)
            close()
        }
        drawPath(p, color, style = Stroke(s * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    fun DrawScope.gear(color: Color, hole: Color) {
        val s = min(size.width, size.height)
        val r = s * 0.30f
        val tooth = Size(s * 0.17f, s * 0.20f)
        repeat(8) { i ->
            rotate(i * 45f, center) {
                drawRoundRect(color, Offset(center.x - tooth.width / 2, center.y - s * 0.47f), tooth, CornerRadius(s * 0.03f))
            }
        }
        drawCircle(color, r, center)
        drawCircle(hole, s * 0.13f, center)
    }

    fun DrawScope.person(color: Color) {
        val s = min(size.width, size.height)
        drawCircle(color, s * 0.17f, Offset(center.x, center.y - s * 0.14f))
        val body = Path().apply {
            moveTo(center.x - s * 0.30f, center.y + s * 0.32f)
            cubicTo(center.x - s * 0.30f, center.y + s * 0.02f, center.x + s * 0.30f, center.y + s * 0.02f, center.x + s * 0.30f, center.y + s * 0.32f)
            close()
        }
        drawPath(body, color)
    }

    fun DrawScope.caretDown(color: Color) {
        val s = min(size.width, size.height)
        val p = Path().apply {
            moveTo(center.x - s * 0.25f, center.y - s * 0.12f)
            lineTo(center.x + s * 0.25f, center.y - s * 0.12f)
            lineTo(center.x, center.y + s * 0.14f)
            close()
        }
        drawPath(p, color)
    }

    /** A printer; [crossed] adds the diagonal bar of the "not connected" state (sr/stock.webp, sr/summary.png). */
    fun DrawScope.printer(color: Color, crossed: Boolean, gap: Color) {
        val s = min(size.width, size.height)
        val left = center.x - s * 0.36f
        drawRoundRect(color, Offset(center.x - s * 0.22f, center.y - s * 0.36f), Size(s * 0.44f, s * 0.18f), CornerRadius(s * 0.03f))
        drawRoundRect(color, Offset(left, center.y - s * 0.16f), Size(s * 0.72f, s * 0.34f), CornerRadius(s * 0.07f))
        drawRoundRect(gap, Offset(center.x - s * 0.24f, center.y + s * 0.06f), Size(s * 0.48f, s * 0.08f))
        drawRoundRect(color, Offset(center.x - s * 0.22f, center.y + s * 0.10f), Size(s * 0.44f, s * 0.24f), CornerRadius(s * 0.03f))
        if (crossed) {
            drawLine(gap, Offset(left - s * 0.02f, center.y - s * 0.42f), Offset(left + s * 0.76f, center.y + s * 0.42f), s * 0.16f, StrokeCap.Round)
            drawLine(color, Offset(left - s * 0.02f, center.y - s * 0.42f), Offset(left + s * 0.76f, center.y + s * 0.42f), s * 0.08f, StrokeCap.Round)
        }
    }

    fun DrawScope.bar(color: Color, vertical: Boolean) {
        val s = min(size.width, size.height)
        val w = s * 0.14f
        drawLine(color, Offset(center.x - s * 0.30f, center.y), Offset(center.x + s * 0.30f, center.y), w, StrokeCap.Round)
        if (vertical) drawLine(color, Offset(center.x, center.y - s * 0.30f), Offset(center.x, center.y + s * 0.30f), w, StrokeCap.Round)
    }

    /** The "i" of the info card: a dot over a stem. */
    fun DrawScope.info(color: Color) {
        val s = min(size.width, size.height)
        drawCircle(color, s * 0.08f, Offset(center.x, center.y - s * 0.20f))
        drawLine(color, Offset(center.x, center.y - s * 0.04f), Offset(center.x, center.y + s * 0.26f), s * 0.14f, StrokeCap.Round)
    }

    /** Two opposed arrows of the "sync data" button (sr/sales-submit.png). */
    fun DrawScope.sync(color: Color) {
        val s = min(size.width, size.height)
        val w = s * 0.12f
        drawLine(color, Offset(center.x - s * 0.30f, center.y - s * 0.14f), Offset(center.x + s * 0.28f, center.y - s * 0.14f), w, StrokeCap.Round)
        drawLine(color, Offset(center.x + s * 0.12f, center.y - s * 0.32f), Offset(center.x + s * 0.30f, center.y - s * 0.14f), w, StrokeCap.Round)
        drawLine(color, Offset(center.x + s * 0.30f, center.y + s * 0.14f), Offset(center.x - s * 0.28f, center.y + s * 0.14f), w, StrokeCap.Round)
        drawLine(color, Offset(center.x - s * 0.12f, center.y + s * 0.32f), Offset(center.x - s * 0.30f, center.y + s * 0.14f), w, StrokeCap.Round)
    }

    /** A right arrow in the label's ink (shaft and head), the "go ahead" mark of the Proceed buttons; it is never darker or lighter than the label. */
    fun DrawScope.arrowForward(color: Color) {
        val s = min(size.width, size.height)
        val w = s * 0.12f
        drawLine(color, Offset(center.x - s * 0.34f, center.y), Offset(center.x + s * 0.32f, center.y), w, StrokeCap.Round)
        drawLine(color, Offset(center.x + s * 0.08f, center.y - s * 0.26f), Offset(center.x + s * 0.34f, center.y), w, StrokeCap.Round)
        drawLine(color, Offset(center.x + s * 0.08f, center.y + s * 0.26f), Offset(center.x + s * 0.34f, center.y), w, StrokeCap.Round)
    }


    /** Paints a 24-unit path (Material data, Apache 2.0) over the whole canvas in [color]: the SR button glyphs that are outline icons in the vendor's set. */
    private fun DrawScope.svg(d: String, color: Color) {
        val path = PathParser().parsePathString(d).toPath()
        val k = min(size.width, size.height) / 24f
        scale(k, k, Offset.Zero) { drawPath(path, color) }
    }

    /** "Repeat" (the SR's ডাটা সিঙ্ক button, Apsis shot 40): two arrows chasing round a rectangle. */
    fun DrawScope.repeatLoop(color: Color) = svg("M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z", color)

    /** An outlined box with a down arrow (the SR's বিক্রয় জমা button, Apsis shot 40). */
    fun DrawScope.archiveDown(color: Color) = svg("M19 3H4.99c-1.11 0-1.98.9-1.98 2L3 19c0 1.1.88 2 1.99 2H19c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zm0 12h-4c0 1.66-1.35 3-3 3s-3-1.34-3-3H4.99V5H19v10zm-3-5h-2V7h-4v3H8l4 4 4-4z", color)

    /** An outlined shopping cart (the SR's bottom bar, Apsis shots 22 and 24). */
    fun DrawScope.cartOutline(color: Color) = svg("M15.55 13c.75 0 1.41-.41 1.75-1.03l3.58-6.49A.996.996 0 0 0 20.01 4H5.21l-.94-2H1v2h2l3.6 7.59-1.35 2.44C4.52 15.37 5.48 17 7 17h12v-2H7l1.1-2h7.45zM6.16 6h12.15l-2.76 5H8.53L6.16 6zM7 18c-1.1 0-1.99.9-1.99 2S5.9 22 7 22s2-.9 2-2-.9-2-2-2zm10 0c-1.1 0-1.99.9-1.99 2s.89 2 1.99 2 2-.9 2-2-.9-2-2-2z", color)

    /** Floppy-disk "save" glyph of the reference Save button. */
    /** Map pin (sr/attendance.png location card). */
    fun DrawScope.pin(color: Color, hole: Color) {
        val s = min(size.width, size.height)
        val r = s * 0.26f
        val c = Offset(center.x, center.y - s * 0.08f)
        val p = Path().apply {
            moveTo(c.x - r * 0.92f, c.y + r * 0.40f)
            lineTo(center.x, center.y + s * 0.40f)
            lineTo(c.x + r * 0.92f, c.y + r * 0.40f)
            close()
        }
        drawCircle(color, r, c)
        drawPath(p, color)
        drawCircle(hole, r * 0.36f, c)
    }

    /** Circular refresh arrow (sr/attendance.png, red, end of the location card). */
    fun DrawScope.refresh(color: Color) {
        val s = min(size.width, size.height)
        val w = s * 0.11f
        val r = s * 0.30f
        drawArc(color, -60f, 300f, false, Offset(center.x - r, center.y - r), Size(r * 2, r * 2), style = Stroke(w, cap = StrokeCap.Round))
        val tip = Offset(center.x + r * 0.5f, center.y - r * 0.866f)
        val head = Path().apply {
            moveTo(tip.x + s * 0.17f, tip.y - s * 0.02f)
            lineTo(tip.x - s * 0.03f, tip.y - s * 0.17f)
            lineTo(tip.x - s * 0.01f, tip.y + s * 0.12f)
            close()
        }
        drawPath(head, color)
    }

    /** Arrow into (check-in) or out of (check-out) an open bracket (sr/attendance.png action buttons). */
    fun DrawScope.doorArrow(color: Color, out: Boolean) {
        val s = min(size.width, size.height)
        val w = s * 0.09f
        val style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bx = if (out) center.x - s * 0.30f else center.x + s * 0.30f
        val dir = if (out) 1f else -1f
        val bracket = Path().apply {
            moveTo(bx + dir * s * 0.16f, center.y - s * 0.34f)
            lineTo(bx, center.y - s * 0.34f)
            lineTo(bx, center.y + s * 0.34f)
            lineTo(bx + dir * s * 0.16f, center.y + s * 0.34f)
        }
        drawPath(bracket, color, style = style)
        val from = if (out) center.x - s * 0.08f else center.x - s * 0.40f
        val to = if (out) center.x + s * 0.40f else center.x + s * 0.12f
        drawLine(color, Offset(from, center.y), Offset(to, center.y), w, StrokeCap.Round)
        val arrow = Path().apply {
            moveTo(to - s * 0.14f, center.y - s * 0.14f)
            lineTo(to, center.y)
            lineTo(to - s * 0.14f, center.y + s * 0.14f)
        }
        drawPath(arrow, color, style = style)
    }

    /** A five-point star with an outline (rating). */
    fun DrawScope.star(fill: Color, outline: Color) {
        val s = min(size.width, size.height)
        val p = Path()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) s * 0.46f else s * 0.19f
            val a = Math.toRadians(-90.0 + i * 36.0)
            val x = center.x + (r * kotlin.math.cos(a)).toFloat()
            val y = center.y + s * 0.03f + (r * kotlin.math.sin(a)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        drawPath(p, fill)
        drawPath(p, outline, style = Stroke(s * 0.04f, join = StrokeJoin.Round))
    }

    /** A sun: disc and eight rays (the Sunlight toggle). */
    fun DrawScope.sun(color: Color) {
        val s = min(size.width, size.height)
        drawCircle(color, s * 0.18f, center)
        repeat(8) { i ->
            rotate(i * 45f, center) {
                drawLine(color, Offset(center.x, center.y - s * 0.30f), Offset(center.x, center.y - s * 0.44f), s * 0.08f, StrokeCap.Round)
            }
        }
    }

    /** A calendar page with two rings (the date field). */
    fun DrawScope.calendar(color: Color) {
        val s = min(size.width, size.height)
        val w = s * 0.08f
        drawRoundRect(color, Offset(center.x - s * 0.36f, center.y - s * 0.28f), Size(s * 0.72f, s * 0.64f), CornerRadius(s * 0.08f), style = Stroke(w))
        drawLine(color, Offset(center.x - s * 0.36f, center.y - s * 0.08f), Offset(center.x + s * 0.36f, center.y - s * 0.08f), w)
        drawLine(color, Offset(center.x - s * 0.16f, center.y - s * 0.40f), Offset(center.x - s * 0.16f, center.y - s * 0.20f), w, StrokeCap.Round)
        drawLine(color, Offset(center.x + s * 0.16f, center.y - s * 0.40f), Offset(center.x + s * 0.16f, center.y - s * 0.20f), w, StrokeCap.Round)
    }

    /** A check mark (the sync footer). */
    fun DrawScope.check(color: Color) {
        val s = min(size.width, size.height)
        val p = Path().apply {
            moveTo(center.x - s * 0.30f, center.y + s * 0.02f)
            lineTo(center.x - s * 0.08f, center.y + s * 0.24f)
            lineTo(center.x + s * 0.32f, center.y - s * 0.22f)
        }
        drawPath(p, color, style = Stroke(s * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    fun DrawScope.save(color: Color, gap: Color) {
        val s = min(size.width, size.height)
        drawRoundRect(color, Offset(center.x - s * 0.36f, center.y - s * 0.36f), Size(s * 0.72f, s * 0.72f), CornerRadius(s * 0.10f))
        drawRect(gap, Offset(center.x - s * 0.20f, center.y - s * 0.36f), Size(s * 0.34f, s * 0.22f))
        drawCircle(gap, s * 0.12f, Offset(center.x, center.y + s * 0.12f))
    }
}

/** A decorative glyph in a box of the modifier's size. */
@Composable
internal fun GlyphCanvas(modifier: Modifier, draw: DrawScope.() -> Unit) = Canvas(modifier) { draw() }
