package com.aktcl.aron.feature.programmes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.LocalSrManualLook
import com.aktcl.aron.core.ui.AronIcons
import com.aktcl.aron.core.ui.AronManualDialog
import com.aktcl.aron.core.ui.ManualDialogKind
import com.aktcl.aron.core.ui.aron.SolidTone
import androidx.compose.material3.Icon
import com.aktcl.aron.core.ui.aron.AronOutlinedButton
import com.aktcl.aron.core.ui.aron.AronSolidButton
import com.aktcl.aron.core.ui.aron.LetterFilterBar
import com.aktcl.aron.core.ui.aron.RetailerPicker
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.UiLocale
import kotlinx.coroutines.launch

object RedemptionTags {
    const val AWAITING = "redeem_awaiting"
    const val GIVEN_UP = "redeem_given_up"
    const val HELD = "redeem_held"
    const val UNCONFIRMED = "redeem_unconfirmed"
    const val PICKER = "redeem_picker"
    const val BANNER = "redeem_banner"
    const val OVERDRAWN = "redeem_overdrawn"
    const val CONFIRM = "redeem_confirm"
    const val DIALOG_OK = "redeem_dialog_ok"
    const val DIALOG_CANCEL = "redeem_dialog_cancel"
    const val SUCCESS_OK = "redeem_success_ok"
    const val EMPTY = "redeem_empty"
    const val FAILED = "redeem_failed"
    const val CASHBACK = "redeem_cashback"
    fun plus(giftId: Long) = "redeem_plus_$giftId"
    fun minus(giftId: Long) = "redeem_minus_$giftId"
    fun qty(giftId: Long) = "redeem_qty_$giftId"
    const val CASH_PLUS = "redeem_cash_plus"
    const val CASH_MINUS = "redeem_cash_minus"
    const val CASH_QTY = "redeem_cash_qty"
}

/**
 * Gift redemption (manual 53 right, 54): pick the retailer (letter filter), see the programme banner and the points remaining, step gifts up and down,
 * confirm. The remaining points are the bundle balance minus what this phone redeemed since ([LocalRedeemed]) minus the basket. '+' is off for a gift that costs more than the points that remain and Confirm is off while the remaining points are below zero (vendor rule, D-MONEY-02); the server still accepts and flags an overdraw. The cash-back gift is a stepper (D-MONEY-03). [onConfirm] writes the
 * records (idempotent by the redemption uuid fixed when the basket opens) and returns false when nothing could be saved; the success dialog says
 * "saved on this phone", never "posted".
 */
@Composable
fun RedemptionScreen(
    outlets: List<ShopOutlet>, data: LoyaltyData?, locale: UiLocale,
    balanceOf: (outletId: Long, programmeId: Long, bundleBalance: Long) -> Long,
    onConfirm: suspend (Basket, List<LoyaltyGift>) -> SaveOutcome,
    modifier: Modifier = Modifier, initialOutlet: Long? = null, initialQty: Map<Long, Int> = emptyMap(),
    /** Redemptions sent but not yet answered when the balances were fetched: the balance may already hold them (the same line as the points page). */
    awaiting: Int = 0,
    givenUp: Int = 0,
    /** The points of this phone's redemptions held for review or unanswered: already subtracted from the balance (see the points page). */
    heldPointsOf: (outletId: Long, programmeId: Long) -> Long = { _, _ -> 0L },
    /** The points of redemptions sent and not confirmed (already subtracted): its own line, never counted in the held line. */
    unconfirmedPointsOf: (outletId: Long, programmeId: Long) -> Long = { _, _ -> 0L },
    /** The cash-back rate in milli-taka per point from the config bundle (`cfg.loyalty.cash_rate_mtk_per_point`), or null when the bundle has none: only for the card's text. */
    cashRateMtk: Long? = null,
    /** The most cash-back points one redemption may take (`cfg.loyalty.cash_max_points`, 199 as registered): the stepper stops there (D-MONEY-03). */
    cashMaxPoints: Int = Basket.DEFAULT_CASH_MAX_POINTS,
) {
    val look = LocalAronLook.current
    var outletId by rememberSaveable { mutableStateOf(initialOutlet) }
    var letter by rememberSaveable { mutableStateOf("") }
    var qtys by rememberSaveable(outletId) { mutableStateOf(initialQty) }
    var cash by rememberSaveable(outletId) { mutableStateOf(0) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var saved by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf<String?>(null) } // the name of a failing SaveOutcome
    var busy by androidx.compose.runtime.remember { mutableStateOf(false) } // one save at a time: a second tap while the first is running is ignored
    val scope = rememberCoroutineScope()
    val withPoints = data?.let { d -> outlets.filter { it.outletId in d.outletIds } }.orEmpty()
    val manual = LocalSrManualLook.current
    // Apsis 53/54: the red Confirm Redemption button is pinned under the scrolling content (set below once a basket exists)
    var pinned by androidx.compose.runtime.remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    Column(modifier.fillMaxSize().background(look.page)) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (data == null || withPoints.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = 80.dp).testTag(RedemptionTags.EMPTY), contentAlignment = Alignment.Center) {
                Text(stringResource(if (data == null) R.string.pg_loyalty_none else R.string.pg_loyalty_no_outlets), style = TextStyle(fontSize = 18.sp, color = look.ink, textAlign = TextAlign.Center))
            }
            return@Column
        }
        if (awaiting > 0) Text(countText(R.plurals.pg_awaiting_redemptions, awaiting, locale), Modifier.testTag(RedemptionTags.AWAITING), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium))
        if (givenUp > 0) Text(countText(R.plurals.pg_given_up_redemptions, givenUp, locale), Modifier.testTag(RedemptionTags.GIVEN_UP), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium))
        val all = stringResource(R.string.pg_all)
        val letters = listOf(all) + withPoints.map { it.chip }.filter { it.isNotBlank() }.distinct().sorted()
        val shownLetter = letter.ifEmpty { all }
        val shown = if (shownLetter == all) withPoints else withPoints.filter { it.chip == shownLetter }
        val chosen = withPoints.firstOrNull { it.outletId == outletId }
        RetailerPicker(chosen, shown, { it.nameLine }, stringResource(R.string.pg_loyalty_pick_outlet), { outletId = it.outletId }, Modifier.fillMaxWidth().testTag(RedemptionTags.PICKER))
        LetterFilterBar(letters, shownLetter, { letter = if (it == all) "" else it })
        if (chosen == null) return@Column
        val card = data.cardsOf(chosen.outletId).firstOrNull() ?: return@Column
        val gifts = data.gifts.filter { it.programmeId == card.programmeId && it.active && (it.pointsCost ?: 0L) >= 1L }
        val basket = Basket(chosen.outletId, card.programmeId, balanceOf(chosen.outletId, card.programmeId, card.balancePoints), qtys, cash)
        val remaining = basket.remaining(gifts)
        val unit = stringResource(R.string.pg_pts)
        Row(Modifier.fillMaxWidth().testTag(RedemptionTags.BANNER).clip(RoundedCornerShape(12.dp)).background(look.red).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(data.title(card, locale), Modifier.weight(1f), style = TextStyle(fontSize = 16.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold))
            Text(stringResource(R.string.pg_remaining, LoyaltyModel.pointsText(remaining, locale, unit)), style = TextStyle(fontSize = 15.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold))
        }
        heldPointsOf(chosen.outletId, card.programmeId).takeIf { it > 0 }?.let { held -> Text(stringResource(R.string.pg_held_points, LoyaltyModel.pointsText(held, locale, unit)), Modifier.testTag(RedemptionTags.HELD), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium)) }
        unconfirmedPointsOf(chosen.outletId, card.programmeId).takeIf { it > 0 }?.let { n -> Text(stringResource(R.string.pg_unconfirmed_points, LoyaltyModel.pointsText(n, locale, unit)), Modifier.testTag(RedemptionTags.UNCONFIRMED), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium)) }
        if (remaining < 0) Text(stringResource(R.string.pg_loyalty_overdrawn), Modifier.testTag(RedemptionTags.OVERDRAWN), style = TextStyle(fontSize = 14.sp, color = look.red, fontWeight = FontWeight.Medium))
        // Cash-back gift (manual 53; D-MONEY-03): a stepper in whole points at the config's rate (2 Tk a point), at most the cap (199) and within the points that remain. The cash is recorded on the
        // redemption, never on a sale memo, and no deposit is deducted here.
        if (cashRateMtk != null && cashRateMtk > 0) {
            Row(Modifier.fillMaxWidth().testTag(RedemptionTags.CASHBACK).clip(RoundedCornerShape(12.dp)).background(look.card).then(if (cash > 0) Modifier.border(2.dp, look.purple, RoundedCornerShape(12.dp)) else Modifier).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (manual) Text(stringResource(R.string.pg_cashback_sr, if (cashRateMtk % 1000L == 0L) Formats.integer(cashRateMtk / 1000L, locale) else Formats.digits(((cashRateMtk + 5L) / 10L).let { paisa -> "${paisa / 100L}.${(paisa % 100L).toString().padStart(2, '0')}" }, locale)), style = TextStyle(fontSize = 15.sp, color = look.ink))
                    else Text(stringResource(R.string.pg_cashback_rate, AsthaModel.valueText(cashRateMtk, locale), Formats.integer(cashMaxPoints.toLong(), locale)), style = TextStyle(fontSize = 14.sp, color = look.ink))
                    if (cash > 0) Text(stringResource(R.string.pg_cashback_value, AsthaModel.valueText(basket.cashMtk(cashRateMtk), locale)), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Bold))
                }
                AronOutlinedButton("−", { cash = basket.minusCash().cashPoints }, Modifier.testTag(RedemptionTags.CASH_MINUS), enabled = cash > 0)
                Text(Formats.integer(cash.toLong(), locale), Modifier.testTag(RedemptionTags.CASH_QTY), style = TextStyle(fontSize = 18.sp, color = look.ink, fontWeight = FontWeight.Bold))
                AronOutlinedButton("+", { cash = basket.plusCash(gifts, cashMaxPoints).cashPoints }, Modifier.testTag(RedemptionTags.CASH_PLUS), enabled = basket.canPlusCash(gifts, cashMaxPoints))
            }
        } else {
            Row(Modifier.fillMaxWidth().testTag(RedemptionTags.CASHBACK).clip(RoundedCornerShape(12.dp)).background(look.card).padding(12.dp)) {
                Text(stringResource(R.string.pg_cashback_no_rate), style = TextStyle(fontSize = 14.sp, color = look.ink))
            }
        }
        if (gifts.isEmpty()) {
            Text(stringResource(R.string.pg_no_gifts), Modifier.testTag(RedemptionTags.EMPTY), style = TextStyle(fontSize = 16.sp, color = look.ink))
        } else {
            val cols = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) 1 else 2
            gifts.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { g -> GiftCard(g, basket.qtyOf(g), locale, { qtys = basket.plusWithin(g, gifts).qty }, { qtys = basket.minus(g).qty }, Modifier.weight(1f), canPlus = basket.canPlus(g, gifts)) }
                    if (row.size < cols) Box(Modifier.weight((cols - row.size).toFloat()))
                }
            }
        }
        val confirmButton: @Composable () -> Unit = { AronSolidButton(stringResource(R.string.pg_confirm_redemption), { asking = true }, Modifier.fillMaxWidth().testTag(RedemptionTags.CONFIRM), tone = if (manual) SolidTone.Red else SolidTone.Purple, enabled = basket.canConfirm(gifts)) }
        if (manual) androidx.compose.runtime.SideEffect { pinned = confirmButton } else confirmButton()
        failed?.let { f ->
            Text(
                stringResource(when (f) { "CONFLICT" -> R.string.pg_redeem_conflict; "DAY_SUBMITTED" -> R.string.pg_day_submitted; "CHECK_IN_FIRST" -> R.string.pg_check_in_first; else -> R.string.pg_redeem_failed }),
                Modifier.testTag(RedemptionTags.FAILED), style = TextStyle(fontSize = 14.sp, color = look.red),
            )
        }
        if (asking && manual) {
            AronManualDialog(
                ManualDialogKind.Warning, null, stringResource(R.string.pg_confirm_text), stringResource(R.string.pg_confirm_yes),
                {
                    asking = false
                    if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                val out = onConfirm(basket, gifts)
                                if (out == SaveOutcome.SAVED || out == SaveOutcome.ALREADY_SAVED) { saved = true; failed = null; qtys = emptyMap(); cash = 0 } else failed = out.name
                            } finally { busy = false }
                        }
                    }
                },
                stringResource(R.string.pg_confirm_no), { asking = false },
            )
        } else if (asking) {
            AlertDialog(
                onDismissRequest = { asking = false },
                title = { Text(stringResource(R.string.pg_confirm_title), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.pg_confirm_text))
                        if (remaining < 0) Text(stringResource(R.string.pg_loyalty_overdrawn), color = look.red, fontWeight = FontWeight.Medium)
                    }
                },
                confirmButton = {
                    AronSolidButton(stringResource(R.string.pg_confirm_yes), {
                        asking = false
                        if (!busy) {
                            busy = true
                            scope.launch {
                                try {
                                    val out = onConfirm(basket, gifts)
                                    if (out == SaveOutcome.SAVED || out == SaveOutcome.ALREADY_SAVED) { saved = true; failed = null; qtys = emptyMap(); cash = 0 } else failed = out.name
                                } finally { busy = false }
                            }
                        }
                    }, Modifier.testTag(RedemptionTags.DIALOG_OK))
                },
                dismissButton = { AronOutlinedButton(stringResource(R.string.pg_confirm_no), { asking = false }, Modifier.testTag(RedemptionTags.DIALOG_CANCEL)) },
            )
        }
        if (saved && manual) AronManualDialog(ManualDialogKind.Success, stringResource(R.string.pg_redeem_done), null, stringResource(R.string.pg_ok), { saved = false })
        else if (saved) {
            AlertDialog(
                onDismissRequest = { saved = false },
                icon = { androidx.compose.material3.Icon(com.aktcl.aron.core.ui.AronIcons.CheckCircle, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF4CAF50), modifier = Modifier.size(40.dp)) },
                title = { Text(stringResource(R.string.pg_redeem_done), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = TextStyle(fontSize = 17.sp, color = look.purple, fontWeight = FontWeight.Bold)) },
                confirmButton = { AronSolidButton(stringResource(R.string.pg_ok), { saved = false }, Modifier.testTag(RedemptionTags.SUCCESS_OK)) },
            )
        }
    }
    if (manual) pinned?.let { Box(Modifier.fillMaxWidth().background(look.page).padding(12.dp)) { it() } }
    }
}

@Composable
private fun GiftCard(g: LoyaltyGift, qty: Int, locale: UiLocale, onPlus: () -> Unit, onMinus: () -> Unit, modifier: Modifier, canPlus: Boolean = qty < Basket.MAX_QTY) {
    val look = LocalAronLook.current
    val unit = stringResource(R.string.pg_pts)
    if (LocalSrManualLook.current) { ManualGiftCard(g, qty, locale, onPlus, onMinus, modifier, canPlus); return }
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(look.card).then(if (qty > 0) Modifier.border(2.dp, look.purple, RoundedCornerShape(12.dp)) else Modifier).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(g.name(locale), style = TextStyle(fontSize = 15.sp, color = look.ink, textAlign = TextAlign.Center))
        Text(LoyaltyModel.pointsText(g.pointsCost ?: 0L, locale, unit), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Bold))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AronOutlinedButton("−", onMinus, Modifier.testTag(RedemptionTags.minus(g.id)), enabled = qty > 0)
            Text(Formats.integer(qty.toLong(), locale), Modifier.testTag(RedemptionTags.qty(g.id)), style = TextStyle(fontSize = 18.sp, color = look.ink, fontWeight = FontWeight.Bold))
            AronOutlinedButton("+", onPlus, Modifier.testTag(RedemptionTags.plus(g.id)), enabled = canPlus)
        }
    }
}

/** Apsis 53: a white card with the gift icon, the bold name, a star chip with the cost and a grey/green stepper with the Latin count. */
@Composable
private fun ManualGiftCard(g: LoyaltyGift, qty: Int, locale: UiLocale, onPlus: () -> Unit, onMinus: () -> Unit, modifier: Modifier, canPlus: Boolean) {
    val look = LocalAronLook.current
    val grey = androidx.compose.ui.graphics.Color(0xFFBDBDBD)
    val green = androidx.compose.ui.graphics.Color(0xFF4CAF50)
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(look.card).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(AronIcons.Gift, null, tint = look.purple, modifier = Modifier.size(56.dp))
        Text(g.name(locale), style = TextStyle(fontSize = 15.sp, color = look.ink, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold))
        Row(Modifier.clip(RoundedCornerShape(50)).background(androidx.compose.ui.graphics.Color(0xFFFFF3D6)).padding(horizontal = 10.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(AronIcons.Star, null, tint = androidx.compose.ui.graphics.Color(0xFFE59A1F), modifier = Modifier.size(16.dp))
            Text(Formats.integer(g.pointsCost ?: 0L, UiLocale.EN), style = TextStyle(fontSize = 14.sp, color = look.ink, fontWeight = FontWeight.Bold))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StepperDot(AronIcons.Remove, if (qty > 0) green else grey, qty > 0, onMinus, Modifier.testTag(RedemptionTags.minus(g.id)))
            Text(Formats.integer(qty.toLong(), UiLocale.EN), Modifier.testTag(RedemptionTags.qty(g.id)), style = TextStyle(fontSize = 18.sp, color = look.ink, fontWeight = FontWeight.Bold))
            StepperDot(AronIcons.Add, if (canPlus) green else grey, canPlus, onPlus, Modifier.testTag(RedemptionTags.plus(g.id)))
        }
    }
}

@Composable
private fun StepperDot(icon: androidx.compose.ui.graphics.vector.ImageVector, fill: androidx.compose.ui.graphics.Color, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Box(modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(fill).clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(22.dp))
    }
}
