package com.aktcl.aron.feature.programmes

import com.aktcl.aron.rules.SkuProgress
import com.aktcl.aron.rules.StarProgress
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Match Box Lifting Star counted THROUGH TODAY (D-SR-DAYFLOW-14; owner D-OWNER-FOLLOW-APSIS-01, the vendor's screenshot of the 11th: EWD 10, WD 26): on the Star screen today is an elapsed working
 * day (when the sent calendar says it is a working day, [SkuProgress.DayConvention.THROUGH_TODAY]) and STD holds this phone's own memos of today. The server snapshot stays at the last closed day
 * (nothing on the server changes; the other screens keep [SkuProgress.DEFAULT_CONVENTION]). The five figures that depend on the two numbers (EWD, STD, PADS, Projection, Achievement, Growth) are
 * recomputed with the SAME shared rule the server uses ([StarProgress.compute], exact integers, rounded once), and the slab and status pills with the programme's own rungs when the bundle carries them.
 *
 * The recompute is applied only when the phone's picture is COMPLETE and current, otherwise the server's figures stay as sent (and the "today on this phone" line explains the rest): the row names its
 * SKUs without a cut list, no sold SKU is unknown, no earlier-day memo is unconfirmed, the figures' through date is exactly yesterday of the phone's business date in the same month, the sent calendar
 * is of the same snapshot, and the programme unit divisor is at most 1000 (the server's rounded STD can then be turned back into base units exactly). Offline, nothing more is needed than the stored bundle.
 */
object StarThroughToday {
    /** The largest ladder the settings allow; the server leaves out the rungs and lines above its own limits from the rules it sends, so reading all of them reads exactly the server's ladder (D-PROGRAMME-RULES-05). */
    private const val MAX_SLABS = 30
    private const val MAX_STATUS_BANDS = 12

    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

    /** The `rules` object of programme [programmeId] in the stored `programmes` section, or null. */
    fun rulesOf(programmesJson: String?, programmeId: Long): JsonObject? {
        val root = programmesJson?.let { runCatching { lenient.parseToJsonElement(it) }.getOrNull() } as? JsonObject ?: return null
        val p = ((root["programmes"] as? JsonArray).orEmpty().firstOrNull { e -> (e as? JsonObject)?.get("programme_id")?.let { (it as? JsonPrimitive)?.longOrNull } == programmeId } as? JsonObject) ?: return null
        return p["rules"] as? JsonObject
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.num(k: String): Long? = (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toBigDecimalOrNull()?.takeIf { d -> d.stripTrailingZeros().scale() <= 0 }?.toLong() }?.takeIf { it >= 0 }

    /** The star recomputed through today, or null when the conditions of the class comment do not hold (the caller then keeps the server's row and the separate today line). */
    fun apply(star: RouteStar, calendar: SentCalendar?, today: StarToday?, businessDate: String?, rules: JsonObject?): RouteStar? {
        if (businessDate == null || calendar == null || today == null) return null
        if (today.failed || today.noRoute || today.incomplete || today.unknownSku || today.unconfirmedEarlier > 0) return null
        val yesterday = runCatching { java.time.LocalDate.parse(businessDate).minusDays(1).toString() }.getOrNull() ?: return null
        if (star.throughDate != yesterday || calendar.throughDate != star.throughDate || businessDate.take(7) != star.month || calendar.month != star.month) return null
        val divisor = star.unitDivisor ?: 1L
        if (divisor < 1 || divisor > 1000) return null
        val ewd = SkuProgress.dayCounts(calendar.skuCalendar(), SkuProgress.DayConvention.THROUGH_TODAY).elapsed
        return runCatching {
            // the server's STD and LMS are base units x 1000 / divisor rounded once: with a divisor of at most 1000 the base units come back exactly
            val stdBase = (Math.multiplyExact(star.stdMilli, divisor) + 500L) / 1000L
            val lmsBase = (Math.multiplyExact(star.lmsMilli, divisor) + 500L) / 1000L
            val res = StarProgress.compute(StarProgress.Input(star.targetMilli, Math.addExact(stdBase, today.qtyBase), lmsBase, divisor, ewd, star.wd, star.lmwd))
            val rungs = if (rules == null) null else (1..MAX_SLABS).mapNotNull { n -> rules.num("slab${n}_min_bp")?.let { StarProgress.Rung(rules.str("slab${n}_label") ?: "S$n", it, rules.num("slab${n}_amount_mtk") ?: 0L) } }
            val statuses = if (rules == null) null else (1..MAX_STATUS_BANDS).mapNotNull { n -> rules.num("status${n}_min_bp")?.let { StarProgress.StatusRule(it, rules.str("status${n}_en") ?: "", rules.str("status${n}_bn") ?: "") } }
            val base = star.copy(
                ewd = ewd, stdMilli = res.stdMilli, projectionMilli = res.projectionMilli, achievementBp = res.achievementBp, padsMilli = res.padsMilli, growthBp = res.growthBp, lmadsMilli = res.lmadsMilli,
            )
            if (rungs == null || statuses == null) base // no rules in the bundle: the pills stay as the server sent them
            else {
                val st = StarProgress.status(statuses, res.achievementBp)
                val achieved = StarProgress.rungFor(rungs, res.actualBp); val projected = StarProgress.rungFor(rungs, res.achievementBp)
                base.copy(statusEn = st.en, statusBn = st.bn, achievedSlab = achieved?.label, slabAmountMtk = achieved?.amountMtk, projectedSlab = projected?.label, projectedAmountMtk = projected?.amountMtk)
            }
        }.getOrNull()
    }
}
