package com.aktcl.aron.feature.home

/**
 * Header (F-SR-008): `SR - name (username)`, the one-line `<route name (visit days)>, ISO date` ([subtitle], kept for
 * earlier callers) and its parts ([routeName], [isoDate]) so the screen can print the two caption lines of screens-sr s2:
 * the route name over `<ISO date> · <route kind>`.
 */
data class HomeHeader(val title: String, val subtitle: String, val routeKind: RouteKind?, val routeName: String? = null, val isoDate: String? = null)

/** Daily, 3F (three days a week) or 2F (two days a week); the label itself is a string resource. */
enum class RouteKind(val wire: String) {
    DAILY("daily"), THREE_F("3f"), TWO_F("2f");

    companion object { fun of(wire: String?): RouteKind? = entries.firstOrNull { it.wire == wire } }
}

object HomeModel {
    fun header(rolePrefix: String, name: String, username: String, routeName: String?, visitKind: String?, isoDate: String): HomeHeader {
        val route = routeName?.trim().orEmpty()
        return HomeHeader(
            title = "$rolePrefix - ${name.trim()} ($username)",
            subtitle = if (route.isEmpty()) isoDate else "$route, $isoDate",
            routeKind = RouteKind.of(visitKind),
            routeName = route.takeIf { it.isNotEmpty() }, isoDate = isoDate,
        )
    }
}

/**
 * The Home tiles in the manual's order (screenshot 09, SRM-A-13): fifteen, four to a row. Astha, Loyalty Point and Match
 * Program are in scope since D-OWNER-SR-PROGRAMMES-01; a tile whose screen is not built yet opens the plain
 * "coming with the next update" screen of the app ([isPlaceholderUntilBuilt] is only a hint for tests and the host).
 */
enum class HomeTile(val key: String, val alwaysShown: Boolean) {
    ATTENDANCE("attendance", true), STOCK("stock", true), SALE("sale", true), MEMO("memo", true),
    SUMMARY("summary", true), SALES_SUBMIT("sales_submit", true), OUTLET("outlet", true), TUTORIAL("tutorial", true),
    TASKS("tasks", true), ASTHA("astha", false), LOYALTY_POINT("loyalty_point", false), PHOTO_CAPTURE("photo_capture", true),
    SALES_JOURNEY("sales_journey", true), KPI("kpi", true), MATCH_PROGRAM("match_program", false);

    /** The tiles of the programmes lane family: their screens come from other lanes (S8, S9). */
    val isProgramme: Boolean get() = this == ASTHA || this == LOYALTY_POINT || this == MATCH_PROGRAM || this == PHOTO_CAPTURE
}

/**
 * [locked] (D-OWNER-PREREQ-01 rule 1): an operational tile while the day has no open check-in. It still opens, and leads to check-in; the
 * lock is drawn on it so the rep sees why before pressing (no dead end).
 */
data class ResolvedTile(val tile: HomeTile, val badge: Int?, val locked: Boolean = false)

object HomeTiles {
    /**
     * Tiles in order, resolved per user: tiles that are not always shown appear only when [enabledForUser] holds their
     * key (the bundle's `config`); the Tasks tile carries a badge equal to the open task count (hidden at zero).
     */
    fun resolve(enabledForUser: Set<String>, openTasks: Int, locked: Set<HomeTile> = emptySet()): List<ResolvedTile> =
        HomeTile.entries
            .filter { it.alwaysShown || it.key in enabledForUser }
            .map { ResolvedTile(it, if (it == HomeTile.TASKS && openTasks > 0) openTasks else null, it in locked) }

    /** The tiles whose screens write operational records: locked without an open check-in. Reading screens (Memo, Summary, Journey, KPI, Tutorial, and the Tasks list, whose Resolve is what is gated) and Sales Submit stay open. */
    val OPERATIONAL: Set<HomeTile> = setOf(HomeTile.STOCK, HomeTile.SALE)
}

/** Device-health line (F-SR-064): battery, free storage, pending rows, last sync, each with a warning flag. */
data class DeviceHealth(
    val batteryPct: Int,
    val freeStorageMb: Long,
    val pendingRows: Int,
    val lastSyncAgeMin: Long?,
    val batteryWarn: Boolean,
    val storageWarn: Boolean,
    val pendingWarn: Boolean,
    val syncWarn: Boolean,
) {
    val anyWarning: Boolean get() = batteryWarn || storageWarn || pendingWarn || syncWarn
}

object DeviceHealthModel {
    /** Defaults are the thresholds of docs/04 style budgets; the shell may pass configured values. */
    fun of(
        batteryPct: Int, freeStorageMb: Long, pendingRows: Int, lastSyncAgeMin: Long?,
        batteryWarnBelow: Int = 40, storageWarnBelowMb: Long = 500, pendingWarnAbove: Int = 200, syncWarnAboveMin: Long = 24 * 60,
    ): DeviceHealth {
        require(batteryPct in 0..100) { "battery percent" }
        return DeviceHealth(
            batteryPct, freeStorageMb, pendingRows, lastSyncAgeMin,
            batteryWarn = batteryPct < batteryWarnBelow, storageWarn = freeStorageMb < storageWarnBelowMb,
            pendingWarn = pendingRows > pendingWarnAbove,
            syncWarn = lastSyncAgeMin == null || lastSyncAgeMin > syncWarnAboveMin,
        )
    }
}

/**
 * Where the SR's day stands, from local state only (screens-sr s2 "next-step dock" table). The order of the checks is the
 * table's precedence: a day that is not checked in is NOT_CHECKED_IN whatever else happened.
 */
enum class HomeDayState {
    NOT_CHECKED_IN, NO_STOCK, IN_FIELD, READY_TO_SUBMIT,
    /** Submitted before the check-out time: no dock yet (the table names no step), no success chip either. */
    SUBMITTED,
    READY_TO_CHECK_OUT, COMPLETE,
}

/** The next-step dock of Home: its label is a string resource, [target] the tile it opens (that tile carries the accent ring). */
enum class HomeDock(val target: HomeTile) {
    CHECK_IN(HomeTile.ATTENDANCE), TAKE_STOCK(HomeTile.STOCK), START_SELLING(HomeTile.SALE), SUBMIT(HomeTile.SALES_SUBMIT), CHECK_OUT(HomeTile.ATTENDANCE),
}

object HomeDayModel {
    /**
     * [routeDone] is every planned outlet visited or skipped; [afterCheckoutTime] is `cfg.day.checkout_earliest_time` (17:00)
     * reached on trusted Dhaka time. Pure, so the dock is testable without a database.
     */
    fun dayState(
        checkedIn: Boolean, checkedOut: Boolean, stockIssued: Boolean, routeDone: Boolean, afterCheckoutTime: Boolean, submitted: Boolean,
    ): HomeDayState = when {
        !checkedIn -> HomeDayState.NOT_CHECKED_IN
        submitted && checkedOut -> HomeDayState.COMPLETE
        submitted && afterCheckoutTime -> HomeDayState.READY_TO_CHECK_OUT
        submitted -> HomeDayState.SUBMITTED
        routeDone || afterCheckoutTime -> HomeDayState.READY_TO_SUBMIT
        !stockIssued -> HomeDayState.NO_STOCK
        else -> HomeDayState.IN_FIELD
    }

    /** The dock of a day state; null when the day shows no dock (complete, or submitted before check-out time). */
    fun dock(state: HomeDayState): HomeDock? = when (state) {
        HomeDayState.NOT_CHECKED_IN -> HomeDock.CHECK_IN
        HomeDayState.NO_STOCK -> HomeDock.TAKE_STOCK
        HomeDayState.IN_FIELD -> HomeDock.START_SELLING
        HomeDayState.READY_TO_SUBMIT -> HomeDock.SUBMIT
        HomeDayState.READY_TO_CHECK_OUT -> HomeDock.CHECK_OUT
        HomeDayState.SUBMITTED, HomeDayState.COMPLETE -> null
    }
}

/**
 * The Home hero (screens-sr s2): the day's grand total pre-formatted ("4,391.00 ৳", digits per language), outlets visited
 * of the planned count, the Dhaka check-in time ("08:52", null before check-in) and the day state for the success chip.
 */
data class HomeHero(val grandTotalText: String, val visited: Int, val target: Int, val checkInText: String?, val dayState: HomeDayState)

/** One stock line of the Home stock card: issue and current stock in the category's own unit; hidden when both are zero. */
data class HomeStockLine(
    val categoryLabel: String, val issueBase: Long, val currentBase: Long, val unitLabel: String,
    /** Base units left over after whole entry units, with the word of the base unit (stick, piece); shown small, never dropped. */
    val issueRemBase: Long = 0L, val currentRemBase: Long = 0L, val baseUnitLabel: String = "",
) {
    val zero: Boolean get() = issueBase == 0L && currentBase == 0L && issueRemBase == 0L && currentRemBase == 0L
}

/** The KPI row and the stock card (F-SR-010). [strikeRateText] is pre-formatted ("10%"); null when nothing is planned. */
data class HomeKpis(val strikeRateText: String?, val nonVisit: Int, val noSale: Int, val stock: List<HomeStockLine>,
    /** The vendor Home shows ONE Issue and ONE Current stock figure, all categories summed in base units (sticks, pieces). */
    val issueTotal: Long = 0L, val currentTotal: Long = 0L,
)

/** One category line of the money card: label and its pre-formatted net amount (zero categories are not passed). */
/** [amountBare] is the same amount without the ৳ sign (the reference's rows carry none). */
data class HomeMoneyLine(val label: String, val amountText: String, val amountBare: String = amountText)

/**
 * The Home money card (F-SR-069) with canonical words: category lines, gross (`মোট`), the deductions only when non-zero
 * (pre-formatted with a true minus by the caller) and the grand total (`সর্বমোট`).
 */
data class HomeMoneyLines(
    val categories: List<HomeMoneyLine>,
    val grossText: String,
    val discountText: String?,
    val qcText: String?,
    val grandTotalText: String,
    /** Cigarette and bidi packets sold today (entry unit, docs/34 s4.2): the sales panel's headline figure. */
    val packetsSold: Long = 0L,
    /**
     * The bare figures of the two reference panels, EACH bound to its own field (a discount can never render under the QC label):
     * the gross, the offer discount (zero while docs/27 defers programmes), the QC deduction, the net, then the second panel's
     * total discount, DRP discount and total QC. Pre-formatted by the caller, no ৳, no sign (the panel adds the "- ").
     */
    val grossBare: String = grossText, val offerDiscountBare: String = "0.00", val qcBare: String = "0.00", val netBare: String = grandTotalText,
    val totalDiscountBare: String = "0.00", val drpDiscountBare: String = "0.00", val totalQcBare: String = "0.00",
)

/**
 * The STD (standard SKU list) achievement of the Target & Achievement card (SRM-A-14). [achieved] and [target] are in the same
 * unit (base sticks) and come from the targets lane's bundle section; until it exists the host passes null and the card shows "—".
 * Never a wrong number: a missing or zero target gives no percentage at all, and the percentage may exceed 100 (the manual's
 * test account shows past 1000 %).
 */
data class HomeStd(val achieved: Long?, val target: Long?) {
    /** Whole percent (rounded half up), or null when either figure is missing or the target is not positive. */
    val percent: Int?
        get() {
            val a = achieved ?: return null
            val t = target ?: return null
            if (t <= 0L || a < 0L) return null
            return ((a * 200L + t) / (t * 2L)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

    /** The bar's fill, capped at 100 so a past-target SR sees a full bar while the text keeps the real figure. */
    val barPercent: Int? get() = percent?.coerceAtMost(100)
}
