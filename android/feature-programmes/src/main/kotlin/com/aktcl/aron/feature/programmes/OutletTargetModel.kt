package com.aktcl.aron.feature.programmes

import com.aktcl.aron.rules.EntryUnits
import com.aktcl.aron.rules.Formats
import com.aktcl.aron.rules.Percent
import com.aktcl.aron.rules.Qty
import com.aktcl.aron.rules.UiLocale

/**
 * One SKU of the outlet target page (screen 21, right). Quantities are in THOUSANDTHS of the SKU's base unit; [factor] converts them to the unit the field counts in ([unitKey]: packets of 20s or 10s,
 * dozens of matches, boxes of 25 lighters). The percentage is the single rounding of the raw sold over the raw target ([Percent.whole]); a target of 0 is a dash, never 0 %.
 */
data class OutletTargetSku(
    val skuId: Long, val name: String, val nameBn: String?, val categoryCode: String, val unitKey: String, val factor: Long, val targetMilli: Long, val soldMilli: Long, val pct: Long?,
)

/**
 * A category total under the SKU table (Cigarette, Lighter, Match): the exact sum of the SKU quantities in the category's own unit ([unitKey]), as one numerator over [den] (the common denominator of the
 * pack sizes), so nothing is rounded before the display and different units are never added (a category has one unit; a null total is a dash). [pct] is the whole percent of the raw base-unit sums.
 */
data class OutletTargetTotal(val categoryCode: String, val unitKey: String, val targetNum: Long?, val soldNum: Long?, val den: Long, val pct: Long?)

/** What this phone sold of one category since the closed day, in the category's own unit (an exact numerator over [den], like [OutletTargetTotal]): never one number across categories. */
data class OutletTodayCategory(val categoryCode: String, val unitKey: String, val num: Long?, val den: Long)

/**
 * One campaign of the outlet: the server's STD and memo figures as sent (through [throughDate]), the SKU table, and the phone's own lines kept separate ([today] for the memo count, [todayByCategory] for
 * the quantities, [unconfirmedEarlier], [forkLeftOut]). [incomplete] is true when the bundle cut the list or a SKU of the target is not on this phone (the category totals are then a dash).
 */
data class OutletCampaignView(
    val programmeId: Long, val labelEn: String, val labelBn: String?, val month: String, val throughDate: String, val asOf: String?, val fromFirst: Boolean,
    val std: CampaignFigure, val memo: CampaignFigure, val rows: List<OutletTargetSku>, val totals: List<OutletTargetTotal>, val skuMissing: Boolean,
    val today: LocalToday, val unconfirmedEarlier: Int, val forkLeftOut: Int,
    val todayByCategory: List<OutletTodayCategory> = emptyList(), val incomplete: Boolean = skuMissing,
    /** The unit word of the server's STD figures when every SKU of the campaign is of ONE unit (stick, piece or dozen); null when units are counted together (the server's STD adds base units of every category). */
    val stdUnitKey: String? = null,
    /** True when the bundle cut the list: the server's achieved and remaining figures cover only the SKUs it sent, so they are partial (the targets are complete). */
    val achievedPartial: Boolean = false,
    /** True when THIS outlet's own entry says its SKU table is cut (a 1.26.0 server): the server's STD and memo figures are complete, only the phone's category totals and today lines are partial. */
    val outletCut: Boolean = false,
)

/** The campaigns of one outlet; [truncated] when the bundle cut its campaign list (an outlet with none may still have one: the empty state says so). */
data class OutletTargetData(
    val campaigns: List<OutletCampaignView>, val truncated: Boolean,
    /** True when an older server cut the route list: every campaign of the outlet is then read as cut (achievement, remaining and totals dashed). A 1.26.0 server never sets it: see [OutletCampaignView.outletCut]. */
    val routeCut: Boolean = truncated,
)

object OutletTargetModel {
    /**
     * The campaigns of [outletId] from the parsed route figures ([figures]: one per route of the bundle) and the SKU table [skus]. [frameOf] gives the figure frame of this phone's memos for one campaign
     * (the outlet's memos, lines of the SKUs the filter keeps), so nothing local is ever added into a server figure. Null when the bundle holds no campaign for the outlet and did not cut its list.
     */
    fun build(figures: List<RouteFigures>, outletId: Long, skus: Map<Long, SkuInfo>, frameOf: (RouteCampaign, (Long) -> Boolean) -> FigureFrame, includeToday: Boolean = false): OutletTargetData? {
        // Each ENTRY is read by ITS OWN route's shape and flag (the server computes the cap and the flags per route, SrCampaigns.load), so a cut on route A says nothing about the entries listed for route B.
        // An outlet with NO entry on any route is different: the phone cannot know which route it would have been on, so it gets the cut note when ANY route's list may be cut ([RouteFigures.outletListMayBeCut]).
        val truncated = figures.any { it.outletListMayBeCut }
        // the same outlet on two routes carries the same figure twice: one view per programme
        val mine = figures.flatMap { f -> f.campaigns.map { Triple(it, f.perOutletCut, f.campaignsTruncated) } }.filter { it.first.outletId == outletId }.distinctBy { it.first.programmeId to it.first.month }
        if (mine.isEmpty()) return if (truncated) OutletTargetData(emptyList(), true) else null
        val order = skus.keys.withIndex().associate { it.value to it.index }
        val views = mine.sortedBy { it.first.programmeId }.map { (c, perOutlet, routeFlag) ->
            // a new-style route (the outlets marker, or the member on EVERY entry: RouteFigures.perOutletCut): only an entry with its own flag is cut. Any other route (older server, a cached 1.26.0 bundle): this route's flag cuts every outlet of the route, as before.
            val routeCut = routeFlag && !perOutlet
            val outletCut = perOutlet && c.truncated == true
            // a SKU the phone does not know, a negative quantity or a unit rule that fails drops THAT row only (never the whole read); the list is then incomplete and its totals are a dash
            val baseRows = c.skus.mapNotNull { s -> row(s, skus) }.sortedWith(compareBy({ categoryOrder(it.categoryCode) }, { order[it.skuId] ?: Int.MAX_VALUE }))
            val skuMissing = baseRows.size != c.skus.size
            val incomplete = skuMissing || routeCut || outletCut
            val frame = frameOf(c) { true }
            // SR (Apsis 21): the achievement counts this phone's memos of today as well. Each SKU row takes its own quantity of today; the STD and memo figures take the campaign's, and remaining follows.
            val rows = if (!includeToday) baseRows else baseRows.map { r ->
                val q = frameOf(c) { id -> id == r.skuId }.today.qtyBase
                if (q <= 0L) r else { val sold = runCatching { Math.addExact(r.soldMilli, Math.multiplyExact(q, 1000L)) }.getOrNull() ?: r.soldMilli; r.copy(soldMilli = sold, pct = if (r.targetMilli > 0L) Percent.whole(sold, r.targetMilli) else null) }
            }
            fun withToday(f: CampaignFigure, add: Long): CampaignFigure = if (!includeToday || add <= 0L) f else (f.achieved + add).let { a -> CampaignFigure(f.target, a, (f.target - a).coerceAtLeast(0L)) }
            // one line per category AND unit (a 20s SKU in packets and a one-stick SKU in sticks are never added); an arithmetic overflow is a dash, not a vanished line
            val todayCats = rows.groupBy { it.categoryCode to it.unitKey }.mapNotNull { (key, rs) ->
                val den = lcm(rs) ?: return@mapNotNull OutletTodayCategory(key.first, key.second, null, 1L)
                val qty = rs.map { frameOf(c) { id -> id == it.skuId }.today.qtyBase }
                if (qty.all { it == 0L }) return@mapNotNull null
                val num = runCatching {
                    rs.indices.fold(0L) { acc, i -> Math.addExact(acc, Math.multiplyExact(Math.multiplyExact(qty[i], 1000L), den / rs[i].factor)) }
                }.getOrNull()
                OutletTodayCategory(key.first, key.second, num, den)
            }.sortedWith(compareBy({ categoryOrder(it.categoryCode) }, { it.unitKey }))
            // the server's STD adds base units of every category: its unit word is only true when all the campaign's SKUs share one base unit
            val baseUnits = c.skus.map { skus[it.skuId]?.baseUnit }.distinct()
            // a cut list: the kept Target STD covers ALL the outlet's campaign SKUs while only some were sent, so the unit cannot be known
            val stdUnit = if (routeCut || outletCut) null else baseUnits.singleOrNull()?.takeIf { it in setOf("stick", "piece", "dozen") }
            OutletCampaignView(
                c.programmeId, c.labelEn, c.labelBn, c.month, c.throughDate, c.asOf, c.throughDate.take(7) < c.month,
                withToday(c.std, frame.today.qtyBase), withToday(c.memo, frame.today.memoCount), rows, totals(rows, incomplete), skuMissing, if (includeToday) LocalToday(0, 0, 0, emptyMap()) else frame.today, frame.unconfirmedEarlier, frame.forkLeftOut, if (includeToday) emptyList() else todayCats, incomplete, stdUnit, routeCut, outletCut,
            )
        }
        return OutletTargetData(views, truncated, views.any { it.achievedPartial })
    }

    /** One SKU row, or null when the phone cannot show it honestly (unknown SKU, negative quantity, a unit rule that throws). */
    private fun row(s: CampaignSku, skus: Map<Long, SkuInfo>): OutletTargetSku? {
        val k = skus[s.skuId] ?: return null
        if (s.targetQtyBase < 0L || s.soldQtyBase < 0L) return null
        val spec = runCatching { EntryUnits.resolve(k.baseUnit, k.basePerPack, k.entryUnitDefault) }.getOrNull() ?: return null
        if (spec.factor <= 0) return null
        val t = runCatching { Math.multiplyExact(s.targetQtyBase, 1000L) }.getOrNull() ?: return null
        val a = runCatching { Math.multiplyExact(s.soldQtyBase, 1000L) }.getOrNull() ?: return null
        return OutletTargetSku(s.skuId, k.name, k.nameBn, k.categoryCode, EntryUnits.labelKey(k.categoryCode, spec.unit), spec.factor.toLong(), t, a, if (t > 0L) Percent.whole(a, t) else null)
    }

    private fun lcm(rs: List<OutletTargetSku>): Long? = runCatching { rs.fold(1L) { acc, r -> Math.multiplyExact(acc / gcd(acc, r.factor), r.factor) } }.getOrNull()

    private fun categoryOrder(c: String) = when (c) { "cigarette" -> 0; "bidi" -> 1; "lighter" -> 2; "match" -> 3; else -> 4 }

    /** One total per category (cigarette, lighter, match as the manual lists them); a pack-size sum that overflows is a dash, never a wrong number. */
    private fun totals(rows: List<OutletTargetSku>, incomplete: Boolean): List<OutletTargetTotal> =
        rows.groupBy { it.categoryCode }.map { (code, rs) ->
            val unit = rs.first().unitKey
            val den = lcm(rs) ?: 1L
            fun sum(pick: (OutletTargetSku) -> Long): Long? = if (incomplete || lcm(rs) == null || rs.any { it.unitKey != unit }) null else runCatching {
                rs.fold(0L) { s, r -> Math.addExact(s, Math.multiplyExact(pick(r), den / r.factor)) }
            }.getOrNull()
            val tBase = rs.sumOf { it.targetMilli }; val aBase = rs.sumOf { it.soldMilli }
            OutletTargetTotal(code, unit, sum { it.targetMilli }, sum { it.soldMilli }, den, if (!incomplete && tBase > 0L) Percent.whole(aBase, tBase) else null)
        }.sortedBy { categoryOrder(it.categoryCode) }

    private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

    /** [milli] thousandths of base units in entered units ("25", "3.5"): one decimal half up, ".0" dropped, grouped, digits per [locale]. A null is a dash. */
    fun qtyText(milli: Long?, factor: Long, locale: UiLocale): String = SkuTargetModel.qtyText(milli, factor, locale)

    /** A category total (numerator over the common denominator, thousandths of base units) as entered units, one decimal half up; a dash when not computable (or when the arithmetic would overflow). */
    fun totalText(num: Long?, den: Long, locale: UiLocale): String {
        if (num == null || num < 0L) return Percent.DASH
        val d = runCatching { Math.multiplyExact(den, 1000L) }.getOrNull() ?: return Percent.DASH
        val t = Qty.tenths(num, d) ?: return Percent.DASH
        val frac = t % 10L
        return Formats.integer(t / 10L, locale) + if (frac != 0L) Formats.digits(".$frac", locale) else ""
    }

    /** A STD or memo count of the server (whole base units or memos), grouped, digits per [locale]. */
    fun countText(n: Long, locale: UiLocale): String = Formats.integer(n, locale)

    fun percentText(pct: Long?, locale: UiLocale): String = Percent.text(pct, 0, locale)
}
