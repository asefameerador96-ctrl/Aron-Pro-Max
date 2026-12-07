package com.aktcl.aron.feature.programmes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronSolidButton
import com.aktcl.aron.rules.Percent
import com.aktcl.aron.rules.UiLocale

object OutletTargetTags {
    const val POPUP = "ot_popup"
    const val OKAY = "ot_okay"
    const val DETAILS = "ot_details"
    const val PAGE = "ot_page"
    const val EMPTY = "ot_empty"
    const val EMPTY_CUT = "ot_empty_cut"
    const val LOADING = "ot_loading"
    const val FAILED = "ot_failed"
    const val CUT = "ot_cut"
    const val STD_MIXED = "ot_std_mixed"
    fun totalPct(categoryCode: String) = "ot_total_pct_$categoryCode"
    fun todayCat(programmeId: Long, categoryCode: String, unitKey: String) = "ot_today_${programmeId}_${categoryCode}_$unitKey"
    const val OFFLINE = "ot_offline"
    const val THROUGH = "ot_through"
    const val UNCONFIRMED = "ot_unconfirmed"
    const val FORK = "ot_fork"
    const val SKU_MISSING = "ot_sku_missing"
    fun today(programmeId: Long) = "ot_today_$programmeId"
    fun figure(programmeId: Long, key: String) = "ot_fig_${programmeId}_$key"
    fun row(skuId: Long) = "ot_row_$skuId"
    fun percent(skuId: Long) = "ot_pct_$skuId"
    fun total(categoryCode: String) = "ot_total_$categoryCode"
}

@Composable private fun campaignName(c: OutletCampaignView, locale: UiLocale): String {
    val names = androidx.compose.ui.res.stringArrayResource(R.array.pg_months_full)
    val month = names.getOrElse((c.month.substring(5, 7).toIntOrNull() ?: 1) - 1) { c.month }
    return (if (locale == UiLocale.BN) c.labelBn?.takeIf { it.isNotBlank() } ?: c.labelEn else c.labelEn) + " (" + month + ")"
}

/**
 * "Today's target" pop-up of an outlet (manual 21, left): for each campaign the name and month, Target / Achievement / Remaining STD and Target / Achievement / Remaining Memo, the SERVER's figures as sent
 * with the closed day they cover; what this phone sold since then is a separate, labelled line and a count of unconfirmed earlier memos, never added into a figure ([FigureFrame]).
 * [data] null is the empty state ("no campaign target"), and a cut download says it may be missing. [onDetails] opens the SKU page (null hides the button).
 */
@Composable
fun OutletTargetPopup(
    outletLabel: String, data: OutletTargetData?, locale: UiLocale, onOkay: () -> Unit, modifier: Modifier = Modifier, offline: Boolean = false, onDetails: (() -> Unit)? = null,
    /** The read has not finished (loading) or failed (error): the dialog says so instead of the empty state. */
    loading: Boolean = false, failed: Boolean = false,
) {
    // Apsis 21: the box is a little wider than the platform default (330 dp of 360)
    val sr = com.aktcl.aron.core.ui.LocalSrManualLook.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onOkay, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = !sr)) {
        OutletTargetPopupCard(outletLabel, data, locale, onOkay, if (sr) modifier.padding(horizontal = 15.dp) else modifier, offline, onDetails, loading, failed)
    }
}

/**
 * The pop-up as the old SR shows it (manual 21 left, the owner's screenshot; same look as the parity lane's pop-up): a lavender rounded box, the outlet in bold, the campaign line in the accent colour, the
 * figures between hairlines and a full-width purple Okay (Sunlight: a solid surface). Also what the goldens capture, since a dialog window is not part of the root.
 */
@Composable
fun OutletTargetPopupCard(
    outletLabel: String, data: OutletTargetData?, locale: UiLocale, onOkay: () -> Unit, modifier: Modifier = Modifier, offline: Boolean = false, onDetails: (() -> Unit)? = null,
    loading: Boolean = false, failed: Boolean = false,
) {
    val c = com.aktcl.aron.core.ui.LocalAronColors.current
    Column(
        modifier.fillMaxWidth().testTag(OutletTargetTags.POPUP).clip(RoundedCornerShape(28.dp)).background(if (c.sunlight) c.surfaceSolid else com.aktcl.aron.core.ui.AronLook.LavenderPanel).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // the vendor sets the outlet in regular weight and dark grey
        val srLook = com.aktcl.aron.core.ui.LocalSrManualLook.current
        Text(outletLabel, style = TextStyle(fontSize = 18.sp, fontWeight = if (srLook) FontWeight.Normal else FontWeight.Bold, color = if (srLook) androidx.compose.ui.graphics.Color(0xFF222222) else c.textPrimary))
        OutletTargetPopupBody(data, locale, offline, loading, failed, Modifier.weight(1f, fill = false))
        if (onDetails != null && data != null && data.campaigns.isNotEmpty()) com.aktcl.aron.core.ui.aron.AronTextButton(stringResource(R.string.pg_ot_details), onDetails, Modifier.fillMaxWidth().testTag(OutletTargetTags.DETAILS))
        AronSolidButton(stringResource(R.string.pg_ot_okay), onOkay, Modifier.fillMaxWidth().testTag(OutletTargetTags.OKAY))
    }
}

/** The body of the pop-up (also what the goldens capture, since a dialog window is not part of the root): the notes, then each campaign's figures, or the loading, failed or empty state. */
@Composable
fun OutletTargetPopupBody(data: OutletTargetData?, locale: UiLocale, offline: Boolean = false, loading: Boolean = false, failed: Boolean = false, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (offline && !com.aktcl.aron.core.ui.LocalSrManualLook.current) Note(stringResource(R.string.pg_tgt_offline), OutletTargetTags.OFFLINE)
        if (loading) com.aktcl.aron.core.ui.aron.AronLoadingCard(stringResource(com.aktcl.aron.core.ui.R.string.core_ui_loading), Modifier.testTag(OutletTargetTags.LOADING))
        else if (failed) Text(stringResource(R.string.pg_ot_failed), Modifier.testTag(OutletTargetTags.FAILED), style = TextStyle(fontSize = 16.sp, color = look.ink))
        else if (data == null || data.campaigns.isEmpty()) EmptyText(data?.truncated == true)
        else {
            if (data.routeCut) Note(stringResource(R.string.pg_ot_cut), OutletTargetTags.CUT)
            else if (data.campaigns.any { it.outletCut }) Note(stringResource(R.string.pg_ot_cut_outlet), OutletTargetTags.CUT)
            data.campaigns.forEach { CampaignFigures(it, locale) }
        }
    }
}

/** The six figures of one campaign plus the closed day and the phone's separate lines. */
@Composable
private fun CampaignFigures(c: OutletCampaignView, locale: UiLocale) {
    val look = LocalAronLook.current
    val sr = com.aktcl.aron.core.ui.LocalSrManualLook.current // Apsis 21: only the campaign line and the six figures, no notes or phone lines
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // the vendor draws the campaign line in the purple of the app, not the accent blue
        Text(campaignName(c, locale), style = TextStyle(fontSize = if (sr) 17.sp else 15.sp, fontWeight = if (sr) FontWeight.Normal else FontWeight.Medium, color = if (sr) look.purple else com.aktcl.aron.core.ui.LocalAronColors.current.accent))
        if (!sr) Note(if (c.fromFirst) stringResource(R.string.pg_tgt_through_first) else stringResource(R.string.pg_tgt_through, LoyaltyModel.dateText(c.throughDate, locale)), OutletTargetTags.THROUGH)
        // the server's STD adds base units of every category: a unit word only when the campaign has ONE unit; otherwise a short note says they are counted together
        val std: @Composable (Long, Boolean) -> String = { n, partial -> stdText(c, n, partial, locale) }
        if (c.stdUnitKey == null && !sr) Note(stringResource(R.string.pg_ot_std_mixed), OutletTargetTags.STD_MIXED)
        Figure(c.programmeId, "std_t", stringResource(R.string.pg_ot_std_target), std(c.std.target, false))
        // a cut list: the server's achieved covers only the SKUs it sent, so achieved and remaining are a dash (the target is complete)
        Figure(c.programmeId, "std_a", stringResource(R.string.pg_ot_std_ach), std(c.std.achieved, c.achievedPartial))
        Figure(c.programmeId, "std_r", stringResource(R.string.pg_ot_std_rem), std(c.std.remaining, c.achievedPartial))
        Figure(c.programmeId, "memo_t", stringResource(R.string.pg_ot_memo_target), OutletTargetModel.countText(c.memo.target, locale))
        Figure(c.programmeId, "memo_a", stringResource(R.string.pg_ot_memo_ach), if (c.achievedPartial) Percent.DASH else OutletTargetModel.countText(c.memo.achieved, locale))
        Figure(c.programmeId, "memo_r", stringResource(R.string.pg_ot_memo_rem), if (c.achievedPartial) Percent.DASH else OutletTargetModel.countText(c.memo.remaining, locale))
        if (c.skuMissing && !sr) Note(stringResource(R.string.pg_ot_sku_missing), OutletTargetTags.SKU_MISSING)
        if (!sr) PhoneLines(c, locale)
    }
}

@Composable private fun stdText(c: OutletCampaignView, n: Long, partial: Boolean, locale: UiLocale): String =
    if (partial) Percent.DASH else if (com.aktcl.aron.core.ui.LocalSrManualLook.current) n.toString() /* Apsis 21: the bare number, no unit word, no separator */ else c.stdUnitKey?.let { stringResource(R.string.pg_ot_std_value, OutletTargetModel.countText(n, locale), stringResource(unitWordRes(it))) } ?: OutletTargetModel.countText(n, locale)

@Composable private fun PhoneLines(c: OutletCampaignView, locale: UiLocale) {
    val look = LocalAronLook.current
    val st = TextStyle(fontSize = 13.sp, color = look.purple, fontWeight = FontWeight.Medium)
    // this phone's own sales since the closed day: the memo count, and the quantities PER CATEGORY and unit in that unit (never one number across packets, boxes and dozens);
    // on a cut list or after a dropped row they are true for the SKUs the phone knows only, and say so
    if (c.today.memoCount > 0L) Text(
        stringResource(if (c.incomplete) R.string.pg_ot_today_phone_partial else R.string.pg_ot_today_phone, OutletTargetModel.countText(c.today.memoCount, locale)),
        Modifier.testTag(OutletTargetTags.today(c.programmeId)), style = st,
    )
    c.todayByCategory.forEach { t ->
        Text(
            stringResource(if (c.incomplete) R.string.pg_ot_today_cat_partial else R.string.pg_ot_today_cat, OutletTargetModel.totalText(t.num, t.den, locale), unitWord(t.unitKey), categoryWord(t.categoryCode)),
            Modifier.testTag(OutletTargetTags.todayCat(c.programmeId, t.categoryCode, t.unitKey)), style = st,
        )
    }
    if (c.unconfirmedEarlier > 0) Note(countText(R.plurals.pg_tgt_unconfirmed, c.unconfirmedEarlier, locale), OutletTargetTags.UNCONFIRMED)
    if (c.forkLeftOut > 0) Note(countText(R.plurals.pg_tgt_fork, c.forkLeftOut, locale), OutletTargetTags.FORK)
}

@Composable private fun Figure(programmeId: Long, key: String, label: String, value: String) {
    val look = LocalAronLook.current
    Column(Modifier.testTag(OutletTargetTags.figure(programmeId, key))) {
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val sr = com.aktcl.aron.core.ui.LocalSrManualLook.current
            Text(label, Modifier.weight(1f), style = TextStyle(fontSize = if (sr) 16.sp else 15.sp, color = look.ink))
            Text(value, style = TextStyle(fontSize = 16.sp, fontWeight = if (sr) FontWeight.Medium else FontWeight.Bold, color = look.ink, textAlign = TextAlign.End))
        }
        HorizontalDivider()
    }
}

@Composable private fun EmptyText(cut: Boolean) {
    val look = LocalAronLook.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.pg_ot_empty), Modifier.testTag(OutletTargetTags.EMPTY), style = TextStyle(fontSize = 16.sp, color = look.ink))
        if (cut) Note(stringResource(R.string.pg_ot_empty_cut), OutletTargetTags.EMPTY_CUT)
    }
}

@Composable private fun Note(text: String, tag: String) {
    val look = LocalAronLook.current
    Text(text, Modifier.testTag(tag), style = TextStyle(fontSize = 13.sp, color = look.purple, fontWeight = FontWeight.Medium))
}

private fun unitWordRes(key: String): Int =
    when (key) { "packet" -> R.string.pg_tgt_unit_packet; "box" -> R.string.pg_tgt_unit_box; "dozen" -> R.string.pg_tgt_unit_dozen; "piece" -> R.string.pg_tgt_unit_piece; else -> R.string.pg_tgt_unit_stick }

@Composable private fun unitWord(key: String): String = if (com.aktcl.aron.core.ui.LocalSrManualLook.current) "" else stringResource(unitWordRes(key)) // bare numbers in the SR (G5)

@Composable private fun categoryWord(code: String) = stringResource(
    when (code) { "cigarette" -> R.string.pg_ot_cat_cigarette; "bidi" -> R.string.pg_ot_cat_bidi; "match" -> R.string.pg_kpi_cat_match; else -> R.string.pg_kpi_cat_lighter },
)

/**
 * The "টার্গেট" page of an outlet (manual 21, right): the outlet and route lines, then for each campaign the SKU table (target, sales and % in the unit the field counts in) and a total per category
 * (cigarette, lighter, match), all the server's figures as sent with their closed day; the phone's own lines stay separate. [data] null is the empty state; loading and error belong to the host.
 */
@Composable
fun OutletTargetScreen(outletLabel: String, routeLine: String?, data: OutletTargetData?, locale: UiLocale, modifier: Modifier = Modifier, offline: Boolean = false) {
    val look = LocalAronLook.current
    if (com.aktcl.aron.core.ui.LocalSrManualLook.current) { SrOutletTargetPage(outletLabel, routeLine, data, locale, modifier); return }
    Column(modifier.fillMaxSize().testTag(OutletTargetTags.PAGE).background(look.page).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(Brush.horizontalGradient(listOf(look.barStart, look.barEnd))).padding(horizontal = 18.dp, vertical = 10.dp)) {
            Text(stringResource(R.string.pg_ot_tab), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = look.onBar))
        }
        Text(outletLabel, style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = look.ink))
        routeLine?.let { Text(it, style = TextStyle(fontSize = 14.sp, color = look.inkMuted)) }
        if (offline) Note(stringResource(R.string.pg_tgt_offline), OutletTargetTags.OFFLINE)
        if (data == null || data.campaigns.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 140.dp), contentAlignment = Alignment.Center) { EmptyText(data?.truncated == true) }
            return@Column
        }
        if (data.routeCut) Note(stringResource(R.string.pg_ot_cut), OutletTargetTags.CUT)
        else if (data.campaigns.any { it.outletCut }) Note(stringResource(R.string.pg_ot_cut_outlet), OutletTargetTags.CUT)
        data.campaigns.forEach { CampaignTable(it, locale) }
    }
}

@Composable
private fun CampaignTable(c: OutletCampaignView, locale: UiLocale) {
    val look = LocalAronLook.current
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(look.card).border(2.dp, look.red, shape).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(campaignName(c, locale), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = look.purple))
        Note(if (c.fromFirst) stringResource(R.string.pg_tgt_through_first) else stringResource(R.string.pg_tgt_through, LoyaltyModel.dateText(c.throughDate, locale)), OutletTargetTags.THROUGH)
        if (c.skuMissing) Note(stringResource(R.string.pg_ot_sku_missing), OutletTargetTags.SKU_MISSING)
        Line(stringResource(R.string.pg_ot_col_sku), stringResource(R.string.pg_ot_col_target), stringResource(R.string.pg_ot_col_sold), stringResource(R.string.pg_ot_col_pct), header = true)
        c.rows.forEach { r ->
            val name = if (locale == UiLocale.BN) r.nameBn ?: r.name else r.name
            Line(
                name, OutletTargetModel.qtyText(r.targetMilli, r.factor, locale), OutletTargetModel.qtyText(r.soldMilli, r.factor, locale), OutletTargetModel.percentText(r.pct, locale),
                unit = unitWord(r.unitKey), tag = OutletTargetTags.row(r.skuId), pctTag = OutletTargetTags.percent(r.skuId),
            )
        }
        HorizontalDivider(color = look.rowRule)
        c.totals.forEach { t ->
            Line(
                categoryWord(t.categoryCode), OutletTargetModel.totalText(t.targetNum, t.den, locale), OutletTargetModel.totalText(t.soldNum, t.den, locale), "",
                header = true, unit = unitWord(t.unitKey), tag = OutletTargetTags.total(t.categoryCode),
            )
            // the percentage is of the target quantity in base units: its own labelled row, so it is not read against the packet figures above it
            Text(
                stringResource(R.string.pg_ot_total_ach, categoryWord(t.categoryCode), OutletTargetModel.percentText(t.pct, locale)),
                Modifier.testTag(OutletTargetTags.totalPct(t.categoryCode)), style = TextStyle(fontSize = 13.sp, color = look.inkMuted),
            )
        }
        PhoneLines(c, locale)
    }
}

/** One table line: four cells; at a large font the numbers keep their column and the name wraps. */
@Composable
private fun Line(a: String, b: String, c: String, d: String, header: Boolean = false, unit: String? = null, tag: String? = null, pctTag: String? = null) {
    val look = LocalAronLook.current
    val w = if (header) FontWeight.Bold else FontWeight.Normal
    val st = TextStyle(fontSize = 14.sp, fontWeight = w, color = look.ink)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1.5f)) {
            Text(a, style = st)
            if (unit != null) Text(unit, style = TextStyle(fontSize = 12.sp, color = look.inkMuted))
        }
        Text(b, Modifier.weight(1f), style = st.copy(textAlign = TextAlign.End))
        Text(c, Modifier.weight(1f), style = st.copy(textAlign = TextAlign.End))
        Text(d, Modifier.weight(0.8f).then(if (pctTag != null) Modifier.testTag(pctTag) else Modifier), style = st.copy(textAlign = TextAlign.End))
    }
}

private val TargetPink = androidx.compose.ui.graphics.Color(0xFFF0D4D4)
private val TargetRowGrey = androidx.compose.ui.graphics.Color(0xFFE8E8E8)
private val TargetHeadRed = androidx.compose.ui.graphics.Color(0xFFE53935)

/**
 * Apsis 21 right: the plain "টার্গেট" page. The outlet and route lines, then one grey table per campaign: a pink head (এসকেইউ / টার্গেট / বিক্রয় / %), the SKU rows with hairlines, and pink total rows
 * "মোট সিগারেট / মোট লাইটার / মোট ম্যাচ". No campaign pill, no notes, no unit words, no phone lines.
 */
@Composable
private fun SrOutletTargetPage(outletLabel: String, routeLine: String?, data: OutletTargetData?, locale: UiLocale, modifier: Modifier) {
    val look = LocalAronLook.current
    Column(modifier.fillMaxSize().testTag(OutletTargetTags.PAGE).background(look.page).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(outletLabel, style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = look.ink))
        routeLine?.let { Text(it, style = TextStyle(fontSize = 14.sp, color = look.inkMuted)) }
        if (data == null || data.campaigns.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 140.dp), contentAlignment = Alignment.Center) { EmptyText(data?.truncated == true) }
            return@Column
        }
        data.campaigns.forEach { c ->
            Column(Modifier.fillMaxWidth().border(1.dp, androidx.compose.ui.graphics.Color(0xFFB0B0B0))) {
                SrTargetLine(stringResource(R.string.pg_ot_col_sku), stringResource(R.string.pg_ot_col_target), stringResource(R.string.pg_ot_col_sold), stringResource(R.string.pg_ot_col_pct), TargetPink, TargetHeadRed, true, null)
                c.rows.forEach { r ->
                    val name = if (locale == UiLocale.BN) r.nameBn ?: r.name else r.name
                    SrTargetLine(name, OutletTargetModel.qtyText(r.targetMilli, r.factor, locale), OutletTargetModel.qtyText(r.soldMilli, r.factor, locale), OutletTargetModel.percentText(r.pct, locale), TargetRowGrey, look.ink, false, OutletTargetTags.row(r.skuId), OutletTargetTags.percent(r.skuId))
                }
                c.totals.forEach { t ->
                    SrTargetLine(
                        stringResource(R.string.pg_ot_total_word, categoryWord(t.categoryCode)), OutletTargetModel.totalText(t.targetNum, t.den, locale), OutletTargetModel.totalText(t.soldNum, t.den, locale),
                        OutletTargetModel.percentText(t.pct, locale), TargetPink, look.ink, false, OutletTargetTags.total(t.categoryCode), OutletTargetTags.totalPct(t.categoryCode),
                    )
                }
            }
        }
    }
}

@Composable
private fun SrTargetLine(a: String, b: String, c: String, d: String, fill: androidx.compose.ui.graphics.Color, ink: androidx.compose.ui.graphics.Color, head: Boolean, tag: String?, pctTag: String? = null) {
    val st = TextStyle(fontSize = if (head) 16.sp else 16.sp, fontWeight = if (head) FontWeight.Bold else FontWeight.Normal, color = ink)
    Column(Modifier.fillMaxWidth().background(fill).then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (head) 56.dp else 50.dp).padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(a, Modifier.weight(1.6f), style = st)
            Text(b, Modifier.weight(1f), style = st.copy(textAlign = TextAlign.Center))
            Text(c, Modifier.weight(1f), style = st.copy(textAlign = TextAlign.Center))
            Text(d, Modifier.weight(1.1f).then(if (pctTag != null) Modifier.testTag(pctTag) else Modifier), style = st.copy(textAlign = TextAlign.End))
        }
        if (!head) HorizontalDivider(color = androidx.compose.ui.graphics.Color(0xFFBDBDBD))
    }
}
