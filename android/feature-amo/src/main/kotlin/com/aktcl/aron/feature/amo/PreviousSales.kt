package com.aktcl.aron.feature.amo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.LocalAppLanguage
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.localizedNumber
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.UiLocale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate

/** One SKU line of the previous sale data (screenshot 26): what was sold to the outlet that day, in the field unit. */
data class SaleHistoryLine(val skuId: Long, val skuCode: String, val name: String, val qtyReport: java.math.BigDecimal, val reportUnit: String, val qtyBase: Long, val valueMtk: Long, val categoryCode: String = "")

/** Where the lines came from: the server (all sales to the outlet that day, any SR) or this phone's own memos (offline). */
enum class SaleHistorySource { SERVER, KEPT_COPY, LOCAL }

/** The sales to one outlet on one business date. The total is the true sum of the lines (R3: the vendor's total did not equal its lines). */
data class SaleHistory(val date: String, val lines: List<SaleHistoryLine>, val source: SaleHistorySource, val unreadable: Int = 0) {
    val totalMtk: Long get() = lines.sumOf { it.valueMtk }
}

object PreviousSales {
    /** The server answers 400 days (contract 1.48.0, was 90; the vendor shows an earlier sale for any date); the phone offers today and the 399 days before. */
    const val WINDOW_DAYS = 400

    fun earliest(today: String): String = LocalDate.parse(today).minusDays(WINDOW_DAYS - 1L).toString()

    /** The date a pick turns into: the pick when it is inside the window, else [current] unchanged (a stale or hand-built pick never reaches the host). */
    fun accept(picked: String, today: String, current: String): String = if (inWindow(picked, today)) picked else current

    fun inWindow(date: String, today: String): Boolean = runCatching { LocalDate.parse(date) }.getOrNull()?.let { !it.isBefore(LocalDate.parse(earliest(today))) && !it.isAfter(LocalDate.parse(today)) } == true

    /**
     * `GET /v1/outlets/{id}/sales-by-date` (F2): lines carry `sku {sku_id, sku_code, short_name}`, `qty_report`, `report_unit`, `qty_base`,
     * `value_mtk`. The server's `totals` are ignored: the screen prints the sum of the lines. A body that is not that shape is null.
     */
    fun parseServer(json: String?, date: String, source: SaleHistorySource = SaleHistorySource.SERVER): SaleHistory? {
        val root = runCatching { Json.parseToJsonElement(json ?: return null) as? JsonObject }.getOrNull() ?: return null
        val arr = root["lines"] as? JsonArray ?: return null
        val lines = arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val sku = o["sku"] as? JsonObject ?: return@mapNotNull null
            SaleHistoryLine(
                skuId = (sku["sku_id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null,
                skuCode = (sku["sku_code"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                name = (sku["short_name"] as? JsonPrimitive)?.contentOrNull ?: (sku["sku_code"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                qtyReport = (o["qty_report"] as? JsonPrimitive)?.contentOrNull?.trim()?.toBigDecimalOrNull() ?: return@mapNotNull null, // Decimal3 string "5.000", never a float
                reportUnit = (o["report_unit"] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.contentOrNull.orEmpty(), // none sent: no unit word, never an invented "stick"
                qtyBase = (o["qty_base"] as? JsonPrimitive)?.longOrNull ?: 0L,
                valueMtk = (o["value_mtk"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null,
            )
        }
        return SaleHistory(date, lines, source, unreadable = arr.size - lines.size) // a malformed line is counted and said, never silently dropped
    }

    /**
     * Offline: this AMO's own live memos to the outlet on [date] (an edited memo's earlier version is skipped), one line per SKU in base
     * units turned into the field unit. Returns the lines of the memos given; the caller picks the outlet and the date.
     */
    fun fromLocal(date: String, memos: List<LocalMemo>, skus: Map<Long, SkuInfo>): SaleHistory {
        val superseded = memos.mapNotNull { it.supersedesUuid }.toSet()
        val per = linkedMapOf<Long, Pair<Long, Long>>() // skuId -> (qtyBase, value)
        memos.filter { it.memoUuid !in superseded }.forEach { m -> m.lines.forEach { l -> val p = per[l.skuId] ?: (0L to 0L); per[l.skuId] = (p.first + l.qtyBase) to (p.second + l.grossMtk) } }
        val lines = per.map { (id, v) ->
            val info = skus[id]
            val spec = info?.entry
            // A count that is not a whole number of packets/boxes/dozens is never truncated: that line shows its base units (sticks/pieces), exact.
            val whole = spec != null && spec.remainderBase(v.first) == 0L
            val baseKey = com.aktcl.aron.rules.EntryUnits.baseLabelKey(info?.categoryCode.orEmpty())
            SaleHistoryLine(
                id, "", info?.name ?: "#$id",
                java.math.BigDecimal(if (whole) spec!!.fromBase(v.first) else v.first),
                if (whole) com.aktcl.aron.rules.EntryUnits.labelKey(info!!.categoryCode, spec!!.unit) else baseKey, v.first, v.second, info?.categoryCode.orEmpty(),
            )
        }.sortedBy { it.name }
        return SaleHistory(date, lines, SaleHistorySource.LOCAL)
    }

    /** The server lines carry no category: the phone's SKU table (every SKU, inactive ones too) gives it, so the server's `pack` reads packet, box or dozen per category. */
    fun withCategories(h: SaleHistory, categoryOf: Map<Long, String>): SaleHistory = h.copy(lines = h.lines.map { l -> l.copy(categoryCode = categoryOf[l.skuId].orEmpty()) })

    data class LocalMemoLine(val skuId: Long, val qtyBase: Long, val grossMtk: Long)
    data class LocalMemo(val memoUuid: String, val supersedesUuid: String?, val lines: List<LocalMemoLine>)
}

typealias LocalMemo = PreviousSales.LocalMemo

object PreviousSalesTags { const val DATE = "amo_ps_date"; const val ISO = "amo_ps_iso"; const val EMPTY = "amo_ps_empty"; const val TOTAL = "amo_ps_total"; const val LOADING = "amo_ps_loading"; const val NOTE = "amo_ps_note"; const val UNREADABLE = "amo_ps_unreadable"
    fun row(skuId: Long) = "amo_ps_row_$skuId" }

/**
 * Previous sale data (screenshot 26): the date field with its calendar (today by default, 400 days back) and the ISO date under it, then ONE table as the
 * old screen draws it: a purple header (SKU, quantity, value), a row per SKU sold to the outlet that day (small packshot, name, quantity in the field
 * unit, value) alternating white and lavender, and the lilac total row with the true sum. [history] null = loading.
 * The title "সেল ডাটা" is the bar's (the host asks for it), not repeated here.
 */
@Composable
fun PreviousSalesContent(date: String, today: String, history: SaleHistory?, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    val bn = LocalAppLanguage.current == AppLanguage.BN
    val loc = if (bn) UiLocale.BN else UiLocale.EN
    val lavender = if (look.sunlight) look.card else Color(0xFFFBF7FF)
    Column(modifier.fillMaxSize().background(lavender).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // D-PAR-AMO-05 (screenshot 26): the calendar field ("November 26, 2025") opens a date picker limited to the 90-day window; the ISO date
        // is repeated under it in purple, as the old screen does
        AmoDateField(date, today, { picked -> PreviousSales.accept(picked, today, date).let { if (it != date) onPick(it) } }, Modifier.testTag(PreviousSalesTags.DATE), min = PreviousSales.earliest(today), max = today)
        Text(Formats.digits(date, loc), style = amoText(20, color = look.purple), modifier = Modifier.padding(top = 4.dp, bottom = 2.dp).testTag(PreviousSalesTags.ISO))
        when {
            history == null -> Text(stringResource(R.string.amo_ps_loading), style = amoText(16, color = look.inkMuted), modifier = Modifier.testTag(PreviousSalesTags.LOADING))
            history.lines.isEmpty() -> AmoEmpty(stringResource(R.string.amo_ps_empty), Modifier.testTag(PreviousSalesTags.EMPTY))
            else -> {
                val w = listOf(1.35f, 1.0f, 1.2f)
                val shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
                Column(Modifier.fillMaxWidth().clip(shape)) {
                    Row(Modifier.fillMaxWidth().background(look.purple).padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf(R.string.amo_ps_col_sku, R.string.amo_ps_col_qty, R.string.amo_ps_col_value).forEachIndexed { i, id ->
                            Text(stringResource(id), style = amoText(16, bold = true, color = if (look.sunlight) look.card else Color.White, align = psAlign(i)), modifier = Modifier.weight(w[i]))
                        }
                    }
                    history.lines.forEachIndexed { r, l ->
                        val q = l.qtyReport.stripTrailingZeros().toPlainString()
                        val qty = com.aktcl.aron.core.ui.localizedDigits(q) + fieldUnitWord(l.reportUnit, l.categoryCode, q).let { word -> if (word.isEmpty()) "" else " $word" }
                        Row(Modifier.fillMaxWidth().background(if (r % 2 == 0) look.card else Color(0xFFF7F2FC)).padding(horizontal = 12.dp, vertical = 8.dp).testTag(PreviousSalesTags.row(l.skuId)), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(w[0]), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                com.aktcl.aron.core.ui.aron.PackshotImage(l.skuId.toString(), Modifier.size(28.dp, 36.dp), category = psCategory(l.categoryCode))
                                Text(l.name, style = amoText(16), modifier = Modifier.weight(1f))
                            }
                            Text(qty, style = amoText(15, align = psAlign(1)), modifier = Modifier.weight(w[1]))
                            Text(Formats.digits(com.aktcl.aron.rules.Money.formatTaka(l.valueMtk, 2), loc), style = amoText(15, align = psAlign(2)), modifier = Modifier.weight(w[2]))
                        }
                    }
                    // the lilac total row; the lilac is deepened from the screenshot's pale one until the white figures hold 4.5:1
                    Row(Modifier.fillMaxWidth().background(if (look.sunlight) look.ink else Color(0xFF7E57C2)).padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        val ink = if (look.sunlight) look.card else Color.White
                        Text(stringResource(R.string.amo_ps_total), style = amoText(16, bold = true, color = ink), modifier = Modifier.weight(w[0]))
                        Spacer(Modifier.weight(w[1]))
                        Text(Formats.digits(com.aktcl.aron.rules.Money.formatTaka(history.totalMtk, 2), loc), style = amoText(15, bold = true, color = ink, align = psAlign(2)), maxLines = 1, modifier = Modifier.weight(w[2]).testTag(PreviousSalesTags.TOTAL))
                    }
                }
            }
        }
        // Notes sit under the list AND under an empty answer: an empty offline day is the phone's own copy, not "nothing sold anywhere".
        if (history != null) {
            if (history.source == SaleHistorySource.LOCAL) Text(stringResource(R.string.amo_ps_local_note), style = amoText(13, color = look.inkMuted), modifier = Modifier.testTag(PreviousSalesTags.NOTE))
            if (history.source == SaleHistorySource.KEPT_COPY) Text(stringResource(R.string.amo_ps_kept_note), style = amoText(13, color = look.inkMuted), modifier = Modifier.testTag(PreviousSalesTags.NOTE))
            if (history.unreadable > 0) Text(stringResource(R.string.amo_ps_unreadable, localizedNumber(history.unreadable.toLong())), style = amoText(13, color = look.inkMuted), modifier = Modifier.testTag(PreviousSalesTags.UNREADABLE))
        }
    }
}

private fun psAlign(i: Int) = when (i) { 0 -> TextAlign.Start; 1 -> TextAlign.Center; else -> TextAlign.End }
private fun psCategory(code: String) = when (code) { "bidi" -> com.aktcl.aron.core.ui.aron.PackCategory.Bidi; "lighter" -> com.aktcl.aron.core.ui.aron.PackCategory.Lighter; "match" -> com.aktcl.aron.core.ui.aron.PackCategory.Match; else -> com.aktcl.aron.core.ui.aron.PackCategory.Cigarette }
