package com.aktcl.aron.feature.programmes

import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aktcl.aron.core.ui.LocalAronLook
import com.aktcl.aron.core.ui.aron.AronDropdown
import com.aktcl.aron.core.ui.aron.AronOutlinedButton
import com.aktcl.aron.core.ui.aron.AronTile
import com.aktcl.aron.rules.UiLocale
import com.aktcl.aron.core.ui.R as CoreR

object LoyaltyTags {
    const val AWAITING = "loyalty_awaiting"
    const val GIVEN_UP = "loyalty_given_up"
    const val HELD = "loyalty_held"
    const val UNCONFIRMED = "loyalty_unconfirmed"
    const val MENU_REDEEM = "loyalty_menu_redeem"
    const val MENU_POINTS = "loyalty_menu_points"
    const val OUTLET = "loyalty_outlet"
    const val EMPTY = "loyalty_empty"
    const val REDEEM = "loyalty_redeem"
    fun card(programmeId: Long) = "loyalty_card_$programmeId"
    fun overdrawn(programmeId: Long) = "loyalty_overdrawn_$programmeId"
}

/** The Loyalty Point menu (manual 53 left): Redemption; Points is the interim entry of the points page (the manual opens it from the Sales screen). A tile whose screen does not exist yet is left out. */
@Composable
fun LoyaltyMenuScreen(onPoints: (() -> Unit)?, onRedeem: (() -> Unit)?, modifier: Modifier = Modifier) {
    val look = LocalAronLook.current
    Box(modifier.fillMaxSize().background(look.page).padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            if (onRedeem != null) AronTile(stringResource(R.string.pg_loyalty_redeem), painterResource(CoreR.drawable.aron_art_redeem_gift), onRedeem, Modifier.weight(1f).height(MenuTileHeight).testTag(LoyaltyTags.MENU_REDEEM), menu = true, labelColor = look.tileLabelOutlet, iconSize = 52.dp)
            if (onPoints != null) AronTile(stringResource(R.string.pg_loyalty_points), painterResource(CoreR.drawable.aron_art_redeem_gift), onPoints, Modifier.weight(1f).height(MenuTileHeight).testTag(LoyaltyTags.MENU_POINTS), menu = true, labelColor = look.tileLabelOutlet, iconSize = 52.dp)
            if (onRedeem == null || onPoints == null) Box(Modifier.weight(1f))
        }
    }
}

/**
 * The outlet points page (manual 55): an outlet picker, and for the chosen outlet one card per programme: the league label, the balance
 * ("110 Pts"), the points about to expire and the expiry date. The numbers are the bundle's balance as of [LoyaltyCard.asOfDate]; they are
 * real, a zero balance shows 0 and a negative one is flagged as overdrawn (never clamped). [onRedeem] opens the redemption of the outlet; null hides the button.
 */
@Composable
fun OutletPointsScreen(
    outlets: List<ShopOutlet>, data: LoyaltyData?, locale: UiLocale, modifier: Modifier = Modifier,
    onRedeem: ((Long) -> Unit)? = null, initialOutlet: Long? = null,
    /** The same balance function as the redemption screen: the bundle's balance minus this phone's own redemptions. */
    balanceOf: (outletId: Long, programmeId: Long, bundleBalance: Long) -> Long = { _, _, b -> b },
    /** Redemptions sent but not yet answered when the balances were fetched: the balance may already hold them. */
    awaiting: Int = 0,
    givenUp: Int = 0,
    /** The points of this phone's redemptions held for review or unanswered, by outlet and programme: already subtracted from the balance, named so the SR knows the balance may be lower than the true one. */
    heldPointsOf: (outletId: Long, programmeId: Long) -> Long = { _, _ -> 0L },
    /** The points of redemptions sent and not confirmed (already subtracted): its own line, never counted in the held line. */
    unconfirmedPointsOf: (outletId: Long, programmeId: Long) -> Long = { _, _ -> 0L },
) {
    val look = LocalAronLook.current
    var outletId by rememberSaveable { mutableStateOf(initialOutlet) }
    val withPoints = data?.let { d -> outlets.filter { it.outletId in d.outletIds } }.orEmpty()
    Column(modifier.fillMaxSize().background(look.page).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (data == null || withPoints.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = 80.dp).testTag(LoyaltyTags.EMPTY), contentAlignment = Alignment.Center) {
                Text(stringResource(if (data == null) R.string.pg_loyalty_none else R.string.pg_loyalty_no_outlets), style = TextStyle(fontSize = 18.sp, color = look.ink, textAlign = TextAlign.Center))
            }
            return@Column
        }
        if (awaiting > 0) Text(countText(R.plurals.pg_awaiting_redemptions, awaiting, locale), Modifier.testTag(LoyaltyTags.AWAITING), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium))
        if (givenUp > 0) Text(countText(R.plurals.pg_given_up_redemptions, givenUp, locale), Modifier.testTag(LoyaltyTags.GIVEN_UP), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium))
        val chosen = withPoints.firstOrNull { it.outletId == outletId }
        // Apsis 55: opened from an outlet it shows that outlet's points with no picker; the picker stays when no outlet was handed over
        val manual = com.aktcl.aron.core.ui.LocalSrManualLook.current
        if (!(manual && initialOutlet != null && chosen != null)) AronDropdown(withPoints, chosen, { outletId = it.outletId }, { it.nameLine }, Modifier.testTag(LoyaltyTags.OUTLET), placeholder = stringResource(R.string.pg_loyalty_pick_outlet))
        if (chosen == null) return@Column
        if (onRedeem != null && manual) {
            val red = androidx.compose.ui.graphics.Color(0xFFF44336)
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(look.card)
                    .drawBehind { drawRoundRect(red, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(14f, 10f))), cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx())) }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.pg_loyalty_manage), style = TextStyle(fontSize = 14.sp, color = look.inkMuted))
                Row(
                    Modifier.testTag(LoyaltyTags.REDEEM).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).border(2.dp, red, RoundedCornerShape(8.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { onRedeem(chosen.outletId) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    androidx.compose.material3.Icon(com.aktcl.aron.core.ui.AronIcons.Replay, null, tint = red, modifier = Modifier.size(22.dp))
                    Text(stringResource(R.string.pg_loyalty_redeem), style = TextStyle(fontSize = 17.sp, color = red, fontWeight = FontWeight.Bold))
                }
            }
        } else if (onRedeem != null) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(look.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pg_loyalty_manage), style = TextStyle(fontSize = 14.sp, color = look.inkMuted))
                AronOutlinedButton(stringResource(R.string.pg_loyalty_redeem), { onRedeem(chosen.outletId) }, Modifier.testTag(LoyaltyTags.REDEEM))
            }
        }
        val unit = stringResource(R.string.pg_pts)
        data.cardsOf(chosen.outletId).forEach { c ->
            val balance = balanceOf(chosen.outletId, c.programmeId, c.balancePoints)
            if (manual) { ManualLeagueCard(data.title(c, locale), balance, c, heldPointsOf(chosen.outletId, c.programmeId), unconfirmedPointsOf(chosen.outletId, c.programmeId)); return@forEach }
            Column(Modifier.fillMaxWidth().testTag(LoyaltyTags.card(c.programmeId)).clip(RoundedCornerShape(12.dp)).background(look.card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(data.title(c, locale), Modifier.weight(1f), style = TextStyle(fontSize = 17.sp, color = look.purple, fontWeight = FontWeight.Bold))
                    Text(LoyaltyModel.pointsText(balance, locale, unit), style = TextStyle(fontSize = 18.sp, color = look.ink, fontWeight = FontWeight.Bold))
                }
                heldPointsOf(chosen.outletId, c.programmeId).takeIf { it > 0 }?.let { held -> Text(stringResource(R.string.pg_held_points, LoyaltyModel.pointsText(held, locale, unit)), Modifier.testTag(LoyaltyTags.HELD), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium)) }
            unconfirmedPointsOf(chosen.outletId, c.programmeId).takeIf { it > 0 }?.let { n -> Text(stringResource(R.string.pg_unconfirmed_points, LoyaltyModel.pointsText(n, locale, unit)), Modifier.testTag(LoyaltyTags.UNCONFIRMED), style = TextStyle(fontSize = 14.sp, color = look.purple, fontWeight = FontWeight.Medium)) }
                if (PointsBalance.overdrawn(balance)) Text(stringResource(R.string.pg_loyalty_overdrawn), Modifier.testTag(LoyaltyTags.overdrawn(c.programmeId)), style = TextStyle(fontSize = 14.sp, color = look.red, fontWeight = FontWeight.Medium))
                Line(R.string.pg_loyalty_expiring, LoyaltyModel.pointsText(c.expiringPoints, locale, unit))
                Line(R.string.pg_loyalty_expiry, LoyaltyModel.dateText(c.expiryDate, locale))
                c.asOfDate?.let { Text(stringResource(R.string.pg_as_of, LoyaltyModel.dateText(it, locale)), style = TextStyle(fontSize = 12.sp, color = look.inkMuted)) }
            }
        }
    }
}

@Composable
private fun Line(labelRes: Int, value: String) {
    val look = LocalAronLook.current
    val labelStyle = TextStyle(fontSize = 14.sp, color = look.inkMuted)
    val valueStyle = TextStyle(fontSize = 15.sp, color = look.ink, fontWeight = FontWeight.Bold)
    // at a large font (fontScale 1.5 and up) the value goes under its label, so neither is squeezed into a one-letter column
    if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) {
        Column(Modifier.fillMaxWidth()) { Text(stringResource(labelRes), style = labelStyle); Text(value, style = valueStyle) }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(labelRes), Modifier.weight(1f), style = labelStyle); Text(value, style = valueStyle)
        }
    }
}

/** Apsis 55: the orange league card, the balance in a white "110 Pts" pill, then the expiring points and the expiry date with their icons, Latin digits. */
@Composable
private fun ManualLeagueCard(title: String, balance: Long, c: LoyaltyCard, held: Long, unconfirmed: Long) {
    val look = LocalAronLook.current
    val orange = androidx.compose.ui.graphics.Color(0xFFE59A1F)
    val unit = stringResource(R.string.pg_pts)
    val en = UiLocale.EN
    Column(Modifier.fillMaxWidth().testTag(LoyaltyTags.card(c.programmeId)).clip(RoundedCornerShape(12.dp)).background(orange).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f), style = TextStyle(fontSize = 18.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold))
            Text(LoyaltyModel.pointsText(balance, en, unit), Modifier.clip(RoundedCornerShape(50)).background(androidx.compose.ui.graphics.Color.White).padding(horizontal = 12.dp, vertical = 4.dp), style = TextStyle(fontSize = 16.sp, color = orange, fontWeight = FontWeight.Bold))
        }
        if (held > 0) Text(stringResource(R.string.pg_held_points, LoyaltyModel.pointsText(held, en, unit)), Modifier.testTag(LoyaltyTags.HELD), style = TextStyle(fontSize = 14.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Medium))
        if (unconfirmed > 0) Text(stringResource(R.string.pg_unconfirmed_points, LoyaltyModel.pointsText(unconfirmed, en, unit)), Modifier.testTag(LoyaltyTags.UNCONFIRMED), style = TextStyle(fontSize = 14.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Medium))
        if (PointsBalance.overdrawn(balance)) Text(stringResource(R.string.pg_loyalty_overdrawn), Modifier.testTag(LoyaltyTags.overdrawn(c.programmeId)), style = TextStyle(fontSize = 14.sp, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold))
        IconLine(com.aktcl.aron.core.ui.AronIcons.Timer, stringResource(R.string.pg_loyalty_expiring), LoyaltyModel.pointsText(c.expiringPoints, en, unit))
        IconLine(com.aktcl.aron.core.ui.AronIcons.Calendar, stringResource(R.string.pg_loyalty_expiry), LoyaltyModel.dateText(c.expiryDate, en))
    }
}

@Composable
private fun IconLine(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String) {
    val white = androidx.compose.ui.graphics.Color.White
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.Icon(icon, null, tint = white, modifier = Modifier.size(20.dp))
        Text(label, Modifier.weight(1f), style = TextStyle(fontSize = 15.sp, color = white))
        Text(value, style = TextStyle(fontSize = 15.sp, color = white, fontWeight = FontWeight.Bold))
    }
}
