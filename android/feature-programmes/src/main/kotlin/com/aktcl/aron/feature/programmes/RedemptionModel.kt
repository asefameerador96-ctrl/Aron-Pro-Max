package com.aktcl.aron.feature.programmes

import com.aktcl.aron.core.database.record.ProgrammePayloads
import kotlinx.serialization.json.JsonObject

/** A redemption this phone already holds (from the stored `redemption` record and its outbox state). */
data class LocalRedemption(val outletId: Long, val programmeId: Long, val points: Long, val confirmedAt: String, val state: String, val ackedAt: String? = null, val uuid: String = "",
    /** The phone itself stopped sending it (state `uncertain`): it is NOT promised to confirm after a sync; the rep sends it again from Sales Submit. */
    val gaveUp: Boolean = false)

/** One gift of the basket with its quantity. */
data class BasketLine(val gift: LoyaltyGift, val qty: Int)

/** A record the confirm step will write: the wire type, its client UUID, family and rank, and the contract payload. */
data class PlannedRecord(val type: String, val clientUuid: String, val familyUuid: String, val rank: Int, val payload: JsonObject)

/**
 * The redemption basket of one outlet and programme (manual 53, 54). The balance is the server's, as of the bundle, minus what this phone
 * has redeemed since (see [LocalRedeemed.points]). The vendor's rule (D-MONEY-02, D-OWNER-FOLLOW-APSIS-01): a gift can be chosen only within the points
 * available, so "+" is off when the gift's cost is more than what remains ([canPlus]) and Confirm is off while the remaining points are below zero ([canConfirm]).
 * The SERVER still accepts and flags an overdraw (offline first: the phone's balance may be stale, and a redemption valid on the phone is never refused for it), so the rule is
 * the phone's screen, not a stop in the data. [cashPoints] is the cash-back gift (manual 53: 2 Tk a point by stepper, at most 199 points, D-MONEY-03): points taken as cash.
 */
data class Basket(val outletId: Long, val programmeId: Long, val balance: Long, val qty: Map<Long, Int> = emptyMap(), val cashPoints: Int = 0) {
    fun qtyOf(gift: LoyaltyGift): Int = qty[gift.id] ?: 0

    /** One more of [gift]: at most 50 of a gift and 20 different gifts (the contract's bounds); a gift with no cost is not redeemable. */
    fun plus(gift: LoyaltyGift): Basket {
        if (gift.pointsCost == null || gift.pointsCost < 1) return this
        val n = qtyOf(gift)
        if (n >= MAX_QTY || (n == 0 && qty.size >= MAX_LINES)) return this
        return copy(qty = qty + (gift.id to n + 1))
    }

    fun minus(gift: LoyaltyGift): Basket {
        val n = qtyOf(gift)
        return when { n <= 1 -> copy(qty = qty - gift.id); else -> copy(qty = qty + (gift.id to n - 1)) }
    }

    /** True when one more of [gift] stays within the points available: the contract bounds and a cost no more than what remains of the balance after the basket (vendor rule, D-MONEY-02). */
    fun canPlus(gift: LoyaltyGift, gifts: List<LoyaltyGift>): Boolean {
        val cost = gift.pointsCost ?: return false
        if (cost < 1) return false
        val n = qtyOf(gift)
        if (n >= MAX_QTY || (n == 0 && qty.size >= MAX_LINES)) return false
        return cost <= remaining(gifts)
    }

    /** One more of [gift] when [canPlus], else the basket as it is. */
    fun plusWithin(gift: LoyaltyGift, gifts: List<LoyaltyGift>): Basket = if (canPlus(gift, gifts)) plus(gift) else this

    /** True when one more cash-back point stays under [cap] (the config's `cash_max_points`, 199) and within the points that remain. */
    fun canPlusCash(gifts: List<LoyaltyGift>, cap: Int): Boolean = cashPoints < cap && remaining(gifts) >= 1L

    fun plusCash(gifts: List<LoyaltyGift>, cap: Int): Basket = if (canPlusCash(gifts, cap)) copy(cashPoints = cashPoints + 1) else this

    fun minusCash(): Basket = if (cashPoints > 0) copy(cashPoints = cashPoints - 1) else this

    /** The cash-back in integer milli-taka at [rateMtkPerPoint] (2,000 = 2 Tk a point): exact integer maths, the shared rule. */
    fun cashMtk(rateMtkPerPoint: Long): Long = com.aktcl.aron.rules.LoyaltyMath.cashMtk(cashPoints.toLong(), rateMtkPerPoint)

    /** Confirm is on only for a basket that holds something and does not go below zero points (vendor rule, D-MONEY-02). */
    fun canConfirm(gifts: List<LoyaltyGift>): Boolean = !isEmpty() && remaining(gifts) >= 0L

    fun lines(gifts: List<LoyaltyGift>): List<BasketLine> = gifts.filter { qtyOf(it) > 0 }.map { BasketLine(it, qtyOf(it)) }

    /** Gift points plus the cash-back points (the contract's points_total = cash points + the lines). */
    fun totalPoints(gifts: List<LoyaltyGift>): Long = lines(gifts).sumOf { it.qty * (it.gift.pointsCost ?: 0L) } + cashPoints

    /** What is left after the basket; negative means the basket goes beyond the balance (overdrawn). */
    fun remaining(gifts: List<LoyaltyGift>): Long = balance - totalPoints(gifts)

    fun overdraws(gifts: List<LoyaltyGift>): Boolean = remaining(gifts) < 0

    fun isEmpty(): Boolean = qty.isEmpty() && cashPoints == 0

    /**
     * The records of the confirm step: the redemption and one line per gift. [redemptionUuid] is fixed when the basket opens, so a double tap
     * or a replay after a kill and relaunch is one redemption. Cash-back points ride on the redemption record (cash_points, cash_mtk = points x rate); a cash-only basket has no lines. The cash stays OFF the sale memo and no deposit is deducted (how it is paid out is not stated by the vendor: record only, D-MONEY-03).
     */
    fun plan(gifts: List<LoyaltyGift>, redemptionUuid: String, newUuid: () -> String, confirmedAt: String, cashRateMtkPerPoint: Long = 0L): List<PlannedRecord> {
        val ls = lines(gifts)
        require(ls.isNotEmpty() || cashPoints > 0) { "an empty basket is not a redemption" }
        require(cashPoints == 0 || cashRateMtkPerPoint > 0) { "cash-back needs the rate of the config" }
        val parent = PlannedRecord(
            "redemption", redemptionUuid, redemptionUuid, 0,
            ProgrammePayloads.redemption(outletId, programmeId, null, balance, totalPoints(gifts), cashPoints.toLong(), cashRateMtkPerPoint, ls.size, confirmedAt),
        )
        return listOf(parent) + ls.map { PlannedRecord("redemption_line", newUuid(), redemptionUuid, 1, ProgrammePayloads.redemptionLine(redemptionUuid, it.gift.id, it.qty, it.gift.pointsCost ?: 0L)) }
    }

    companion object { const val MAX_QTY = 50; const val MAX_LINES = 20; /** The vendor's cap and the registered default of `cfg.loyalty.cash_max_points`. */ const val DEFAULT_CASH_MAX_POINTS = 199 }
}

object LocalRedeemed {
    /** Redemptions sent but unanswered when the held snapshot was requested. */
    fun awaiting(records: List<LocalRedemption>): Int = records.count { it.state == "uncertain" && !it.gaveUp }

    /** Redemptions this phone gave up sending: shown with a pointer to Sales Submit (refused items, Send again), never with a promise of an update after the next sync. */
    fun givenUp(records: List<LocalRedemption>): Int = records.count { it.state == "uncertain" && it.gaveUp }

    /**
     * Points this phone redeemed for the outlet and programme that the bundle's balance cannot be known to hold, by the phone's own ORDER and no clock: [ackedBeforeRequest] is the set of record
     * uuids the phone had an acknowledgement for when it SENT the request for the held bundle. A redemption the server refused counts for nothing (its points come back). One in that set is inside
     * the bundle's balance and does not count. Every other one counts: still on the phone, acknowledged after the request, and ALSO one the server holds for review or that was unanswered when the
     * request left: the bundle may or may not already carry its deduction, and the SR must never spend points that may already be spent, so it is subtracted (the shown balance can be LOWER than
     * the true one while a redemption is held, never higher; [heldPoints] names the amount). With no recorded order every non-refused one counts.
     */
    fun points(records: List<LocalRedemption>, outletId: Long, programmeId: Long, ackedBeforeRequest: Set<String>?): Long =
        records.filter { it.outletId == outletId && it.programmeId == programmeId && it.state != "rejected" }
            .filter { ackedBeforeRequest == null || it.uuid !in ackedBeforeRequest }
            .sumOf { it.points }

    /** The points of redemptions the server really HOLDS for review (state `quarantined`) that the recorded order does not place inside the bundle: subtracted above, named on the screens. */
    fun heldPoints(records: List<LocalRedemption>, outletId: Long, programmeId: Long, ackedBeforeRequest: Set<String>?): Long =
        records.filter { it.outletId == outletId && it.programmeId == programmeId && it.state == "quarantined" }
            .filter { ackedBeforeRequest == null || it.uuid !in ackedBeforeRequest }.sumOf { it.points }

    /** The points of redemptions sent and not confirmed (state `uncertain`: no answer, an answer lost, or given up on by this phone), also subtracted above; a redemption is in exactly one of the two lines. */
    fun unconfirmedPoints(records: List<LocalRedemption>, outletId: Long, programmeId: Long, ackedBeforeRequest: Set<String>?): Long =
        records.filter { it.outletId == outletId && it.programmeId == programmeId && it.state == "uncertain" }
            .filter { ackedBeforeRequest == null || it.uuid !in ackedBeforeRequest }.sumOf { it.points }
}

/**
 * THE balance of an outlet in a programme, for every screen that shows or spends it (outlet points, redemption): the bundle's balance minus what this
 * phone redeemed that the bundle cannot hold ([LocalRedeemed]). The overdrawn flag is derived from it, never taken from the bundle's own flag.
 */
object PointsBalance {
    fun of(bundleBalance: Long, local: List<LocalRedemption>, outletId: Long, programmeId: Long, ackedBeforeRequest: Set<String>?): Long =
        bundleBalance - LocalRedeemed.points(local, outletId, programmeId, ackedBeforeRequest)

    fun overdrawn(balance: Long): Boolean = balance < 0

    /** The function the screens take: (outlet, programme, bundle balance) -> balance. */
    fun function(local: List<LocalRedemption>, ackedBeforeRequest: Set<String>?): (Long, Long, Long) -> Long = { o, p, b -> of(b, local, o, p, ackedBeforeRequest) }
}
