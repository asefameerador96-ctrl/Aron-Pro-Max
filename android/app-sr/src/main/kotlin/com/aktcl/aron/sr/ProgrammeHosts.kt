package com.aktcl.aron.sr

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.ui.aron.AronLoaded
import com.aktcl.aron.core.ui.aron.rememberAsyncLoad
import com.aktcl.aron.feature.programmes.AsthaData
import com.aktcl.aron.feature.programmes.CampaignGroup
import com.aktcl.aron.feature.programmes.CampaignPhotoModel
import com.aktcl.aron.feature.programmes.CampaignPhotoScreen
import com.aktcl.aron.feature.programmes.LocalCampaignGift
import com.aktcl.aron.feature.programmes.ServerPendingGift
import com.aktcl.aron.feature.programmes.AsthaFetched
import com.aktcl.aron.feature.programmes.AsthaLocal
import com.aktcl.aron.feature.programmes.QuarterFetch
import com.aktcl.aron.feature.programmes.AsthaModel
import com.aktcl.aron.feature.programmes.AsthaTargetScreen
import com.aktcl.aron.feature.programmes.GiftChoiceData
import com.aktcl.aron.feature.programmes.GiftChoiceModel
import com.aktcl.aron.feature.programmes.GiftPhotoModel
import com.aktcl.aron.feature.programmes.GiftPhotoScreen
import com.aktcl.aron.feature.programmes.GiftSelectionScreen
import com.aktcl.aron.feature.programmes.LocalGiftPhoto
import com.aktcl.aron.feature.programmes.LocalGiftChoice
import com.aktcl.aron.feature.programmes.LocalRedeemed
import com.aktcl.aron.feature.programmes.LoyaltyData
import com.aktcl.aron.feature.programmes.LocalRedemption
import com.aktcl.aron.feature.programmes.LoyaltyModel
import com.aktcl.aron.feature.programmes.RedemptionScreen
import com.aktcl.aron.feature.programmes.OutletPointsScreen
import com.aktcl.aron.feature.programmes.PointsBalance
import com.aktcl.aron.feature.programmes.SaveOutcome
import com.aktcl.aron.feature.programmes.ShopInfo
import com.aktcl.aron.feature.programmes.ShopModel
import com.aktcl.aron.feature.programmes.ShopOutlet
import com.aktcl.aron.rules.UiLocale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aktcl.aron.feature.home.R as HomeR
import com.aktcl.aron.feature.programmes.R as ProgR

/** The year of the Dhaka business date (the first option of the year list); the bundle's business date, else the phone clock in Asia/Dhaka. */
internal fun programmeYear(businessDate: String?, nowMs: Long): Int =
    businessDate?.take(4)?.toIntOrNull()
        ?: java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.of("Asia/Dhaka")).year

/** The stored sections the Astha screens read, parsed off the main thread; null is "no programme active", a throw is the error state with its retry. */
internal suspend fun readAstha(day: SrDay): AsthaData? = withContext(Dispatchers.IO) {
    AsthaModel.parse(day.reference.section("programmes"), day.reference.section("products"))
}

/**
 * What the Astha page reads in one pass: the programme rows (with this phone's memos, [base]), the same rows with the months kept from online reads ([data]), the year, and the
 * shop-wise cards (outlets of every route of the bundle). [routeIds] are the routes whose months are read online.
 */
internal data class AsthaLoad(
    val data: AsthaData?, val year: Int, val shops: List<ShopInfo>, val month: String?, val awaiting: Int = 0, val geography: com.aktcl.aron.feature.programmes.Geography? = null,
    val base: AsthaData? = null, val outlets: List<ShopOutlet> = emptyList(), val tiers: Map<Long, String> = emptyMap(), val routeIds: List<Long> = emptyList(),
    /** `cfg.astha.quarter_start_month` of the bundle config; null when absent (never assumed). */
    val startMonth: Int? = null,
    /** With no recorded order: acknowledged memos left out of the figures. */
    val unknownOrder: Int = 0,
    /** Memos the server holds for review. */
    val heldForReview: Int = 0,
)

/** The quarter start month of the bundle's config, or null when the config has none: never assumed to be January. */
internal suspend fun astahStartMonth(day: SrDay): Int? = withContext(Dispatchers.IO) {
    day.reference.config("cfg.astha.quarter_start_month", com.aktcl.aron.core.sync.SyncEngine.iso(System.currentTimeMillis()))?.trim('"')?.toIntOrNull()?.takeIf { it in 1..12 }
}

/** `cfg.kpi.value_net_of_discount` of the bundle's config (D-MONEY-05): true only when the bundle says it is on; absent or anything else is off (gross, as before). */
internal suspend fun asthaValueNet(day: SrDay): Boolean = withContext(Dispatchers.IO) {
    day.reference.config("cfg.kpi.value_net_of_discount", com.aktcl.aron.core.sync.SyncEngine.iso(System.currentTimeMillis()))?.trim() == "true"
}

internal suspend fun readAsthaPage(day: SrDay, locale: UiLocale): AsthaLoad = withContext(Dispatchers.IO) {
    val date = day.reference.businessDate()
    // The figures, this phone's memos and the cut-off must come from ONE snapshot of the bundle: the request instant is read before and after, and a bundle applied in between
    // (a different instant) makes the whole read run again, so new figures are never paired with the old cut-off.
    var data: AsthaData? = null
    var awaiting = 0
    var unknownOrder = 0
    var held = 0
    var attempts = 0
    while (true) {
        val before = day.programmes.bundleRequestedAt()
        val server = readAstha(day)
        // the server's Astha figures plus this phone's own memos that the server cannot hold yet (by memo UUID; recomputed on every read)
        val memos = date?.take(7)?.let { day.programmes.memosOfMonth(it) }.orEmpty()
        // by the phone's own order (the memos acknowledged before the request left), never by comparing times; without the recorded order only memos that never left the phone are added
        val acked = day.programmes.ackedBeforeRequest()
        awaiting = AsthaLocal.awaiting(memos, acked)
        unknownOrder = AsthaLocal.unknownOrder(memos, acked != null, date?.take(7))
        held = AsthaLocal.heldForReview(memos)
        data = server?.let { d -> if (date == null) d else AsthaLocal.apply(d, memos, acked, date.take(7), asthaValueNet(day)) }
        if (day.programmes.bundleRequestedAt() == before || ++attempts >= 3) break
    }
    val outlets = readShopOutlets(day)
    val routeIds = (outlets.map { it.routeId } + listOfNotNull(day.currentRouteId())).distinct()
    // the months read online earlier, from the phone's own files: they are there with no network and after a kill and relaunch
    val merged = data?.let { AsthaFetched.merge(it, day.asthaMonths.readAll(routeIds)) }
    val tiers = ShopModel.tiers(day.reference.section("programmes"))
    AsthaLoad(merged, programmeYear(date, System.currentTimeMillis()), ShopModel.build(outlets, merged, tiers), date?.take(7), awaiting, com.aktcl.aron.feature.programmes.Geography.parse(day.reference.section("user")), data, outlets, tiers, routeIds, astahStartMonth(day), unknownOrder, held)
}

/** The Astha target page of the SR (manual 48 right to 51): the downloaded data and the months kept from earlier online reads; a quarter with months the phone lacks is read online once, when a connection exists. */
@Composable
fun AsthaHost(day: SrDay, locale: UiLocale) {
    val load = rememberAsyncLoad(locale) { readAsthaPage(day, locale) }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var kept by androidx.compose.runtime.remember(page) { androidx.compose.runtime.mutableStateOf(page) }
        var states by androidx.compose.runtime.remember(page) { androidx.compose.runtime.mutableStateOf(emptyMap<String, QuarterFetch>()) }
        val onQuarter: (String) -> Unit = { key ->
            val y = key.take(4).toIntOrNull(); val q = key.takeLast(1).toIntOrNull()
            if (y != null && q != null && page.startMonth != null && states[key] != QuarterFetch.LOADING && page.routeIds.isNotEmpty()) {
                states = states + (key to QuarterFetch.LOADING)
                scope.launch {
                    val outcome = runCatching { day.readAsthaQuarter(key, page.routeIds, AsthaModel.monthsOfQuarter(y, q, page.startMonth)) }.getOrElse { QuarterFetch.FAILED }
                    // whatever was kept (even by a partly failed read) is shown; the state says what is still missing
                    val merged = page.base?.let { AsthaFetched.merge(it, withContext(Dispatchers.IO) { day.asthaMonths.readAll(page.routeIds) }) }
                    kept = page.copy(data = merged, shops = ShopModel.build(page.outlets, merged, page.tiers))
                    states = if (outcome == null) states - key else states + (key to outcome)
                }
            }
        }
        AsthaTargetScreen(kept.data, locale, kept.year, shops = kept.shops, currentMonth = kept.month, awaiting = kept.awaiting, geography = kept.geography, quarterState = states, onQuarter = onQuarter, startMonth = kept.startMonth, unknownOrder = kept.unknownOrder, heldForReview = kept.heldForReview)
    }
}

/** The outlets of every route of the bundle, as the programme screens need them (picker label, owner, phone, sub-channel). */
internal suspend fun readShopOutlets(day: SrDay): List<ShopOutlet> = withContext(Dispatchers.IO) {
    day.reference.routesOfDay(day.reference.businessDate() ?: "").flatMap { r -> r.outlets.map { it to r.route.name } }
        .distinctBy { it.first.outletId }.sortedBy { if (it.first.routeId == day.currentRouteId()) 0 else 1 } // the route being worked first
        .map { (it, routeName) -> ShopOutlet(it.outletId, com.aktcl.aron.feature.outlet.OutletPicker.label(it), it.code, it.ownerName, it.contactNumber, it.subChannelId, com.aktcl.aron.feature.outlet.OutletPicker.chipOf(it.name), it.routeId, routeName, it.clusterName) }
}

/** The fix as the shared verdict reads it. */
internal fun geoFix(f: com.aktcl.aron.feature.outlet.FixReading) = com.aktcl.aron.rules.FixInput(f.isOk && f.lat != null && f.lng != null, f.lat ?: Double.NaN, f.lng ?: Double.NaN, f.accuracyM, f.isMock)

/** The day's outlets with their stored coordinates, radius and accuracy limit, by outlet id (the gift photo's geofence check; offline). */
internal suspend fun readOutletGeo(day: SrDay): Map<Long, com.aktcl.aron.feature.outlet.VisitOutlet> = withContext(Dispatchers.IO) {
    day.reference.routesOfDay(day.reference.businessDate() ?: "").flatMap { r -> r.outlets }.distinctBy { it.outletId }.associate { it.outletId to day.visitOutlet(it) }
}

/** The outlet points page (manual 55): the bundle's balances minus this phone's own redemptions (the same function as the redemption screen), offline. */
@Composable
fun OutletPointsHost(day: SrDay, locale: UiLocale, initialOutlet: Long? = null, onRedeem: ((Long) -> Unit)? = null) {
    val load = rememberAsyncLoad {
        val store = day.programmes
        RedemptionLoad(withContext(Dispatchers.IO) { LoyaltyModel.parse(day.reference.section("programmes")) }, readShopOutlets(day), store.redemptions(), store.ackedBeforeRequest())
    }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        OutletPointsScreen(page.outlets, page.data, locale, onRedeem = onRedeem, initialOutlet = initialOutlet, balanceOf = PointsBalance.function(page.redemptions, page.ackedBefore), awaiting = com.aktcl.aron.feature.programmes.LocalRedeemed.awaiting(page.redemptions), givenUp = com.aktcl.aron.feature.programmes.LocalRedeemed.givenUp(page.redemptions), heldPointsOf = { o, pr -> com.aktcl.aron.feature.programmes.LocalRedeemed.heldPoints(page.redemptions, o, pr, page.ackedBefore) }, unconfirmedPointsOf = { o, pr -> com.aktcl.aron.feature.programmes.LocalRedeemed.unconfirmedPoints(page.redemptions, o, pr, page.ackedBefore) })
    }
}

/**
 * Gift redemption (manual 53 right, 54). The basket's redemption uuid is fixed when the basket opens (and renewed only after a save), so a double
 * tap, a retry or a replay after a kill and relaunch is one redemption; a failed save leaves the same uuid for the next try. Offline: the balances are
 * the bundle's, less what this phone redeemed since (the server may accept an overdraw, so the screen warns and does not block).
 */
@Composable
fun RedemptionHost(day: SrDay, locale: UiLocale, initialOutlet: Long? = null) {
    val load = rememberAsyncLoad {
        val store = day.programmes
        RedemptionLoad(withContext(Dispatchers.IO) { LoyaltyModel.parse(day.reference.section("programmes")) }, readShopOutlets(day), store.redemptions(), store.ackedBeforeRequest(), cashRateOf(day), cashMaxPointsOf(day))
    }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        var redeemed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(page.redemptions) }
        var uuid by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(day.programmes.newUuid()) }
        RedemptionScreen(
            page.outlets, page.data, locale,
            balanceOf = PointsBalance.function(redeemed, page.ackedBefore), awaiting = com.aktcl.aron.feature.programmes.LocalRedeemed.awaiting(redeemed), givenUp = com.aktcl.aron.feature.programmes.LocalRedeemed.givenUp(redeemed), heldPointsOf = { o, pr -> com.aktcl.aron.feature.programmes.LocalRedeemed.heldPoints(redeemed, o, pr, page.ackedBefore) }, unconfirmedPointsOf = { o, pr -> com.aktcl.aron.feature.programmes.LocalRedeemed.unconfirmedPoints(redeemed, o, pr, page.ackedBefore) }, cashRateMtk = page.cashRateMtk,
            onConfirm = { basket, gifts ->
                val outlet = page.outlets.firstOrNull { it.outletId == basket.outletId }
                val rate = page.cashRateMtk ?: 0L
                val meta = day.programmes.metaFor(outlet?.routeId ?: 0L) // ONE meta per basket: the redemption, its lines and confirmed_at share one instant and one business date
                val planned = basket.plan(gifts, uuid, day.programmes::newUuid, meta.capturedAt, rate)
                val out = day.programmes.saveProgramme(meta, planned)
                when (out) {
                    SaveOutcome.SAVED, SaveOutcome.ALREADY_SAVED -> { runCatching { day.programmes.redemptions() }.onSuccess { redeemed = it }; uuid = day.programmes.newUuid() } // the basket is saved: a failing re-read must not crash the screen
                    SaveOutcome.CONFLICT -> uuid = day.programmes.newUuid() // a different basket held the uuid: the next confirm is a new redemption
                    else -> Unit
                }
                out
            },
            initialOutlet = initialOutlet, cashMaxPoints = page.cashMaxPoints,
        )
    }
}

internal data class RedemptionLoad(val data: LoyaltyData?, val outlets: List<ShopOutlet>, val redemptions: List<LocalRedemption>, val ackedBefore: Set<String>?, val cashRateMtk: Long? = null,
    /** `cfg.loyalty.cash_max_points` of the bundle (199 registered): the most cash-back points one redemption takes. */
    val cashMaxPoints: Int = com.aktcl.aron.feature.programmes.Basket.DEFAULT_CASH_MAX_POINTS)

internal data class GiftLoad(
    val data: GiftChoiceData?, val shops: List<ShopInfo>, val local: List<LocalGiftChoice>, val quarter: String, val ackedBefore: Set<String>? = null,
    /** D-MONEY-04: the Astha figures this phone holds (this phone's memos and the months kept from online reads included) and the quarter start month, for "eligible so far". */
    val astha: AsthaData? = null, val startMonth: Int? = null,
)

/**
 * Astha gift selection (manual 52). The record uuid is fixed when the page opens and renewed only after a save, so a double tap or a replay is one
 * record; a later choice for the same outlet and quarter is a new record (the server keeps the later one until the hand-over photo locks it).
 */
@Composable
fun GiftSelectionHost(day: SrDay, locale: UiLocale) {
    val load = rememberAsyncLoad(locale) {
        withContext(Dispatchers.IO) {
            val prog = day.reference.section("programmes")
            val data = GiftChoiceModel.parse(prog)
            val outlets = readShopOutlets(day)
            val ids = (AsthaModel.parse(prog, null)?.outletIds.orEmpty() + data?.assignments?.map { it.outletId }.orEmpty()).toSet()
            val startMonth = astahStartMonth(day) // null when the bundle config has none: never assumed to be January (no quarter, saves refused)
            val today = day.programmes.metaFor(0L).businessDate // the trusted clock's Dhaka date, the one the record carries (never the bundle's date)
            GiftLoad(data, ShopModel.buildFor(outlets, ids, ShopModel.tiers(prog), day.currentRouteId()), day.programmes.giftChoices(), startMonth?.let { GiftChoiceModel.quarterOf(today, it) }.orEmpty(), day.programmes.ackedBeforeRequest(), runCatching { readAsthaPage(day, locale).data }.getOrNull(), startMonth) // an unreadable date gives no quarter: saves are refused, never guessed
        }
    }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        var local by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(page.local) }
        var uuid by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(day.programmes.newUuid()) }
        GiftSelectionScreen(page.shops, page.data, page.quarter, local, locale, ackedBeforeRequest = page.ackedBefore, eligibleOf = { o -> com.aktcl.aron.feature.programmes.GiftEligibility.verdict(page.astha, o, page.quarter, page.startMonth) }, onSubmit = { outletId, giftId ->
            if (page.quarter.isEmpty()) return@GiftSelectionScreen SaveOutcome.REFUSED // no readable business date: no quarter to save under
            val shop = page.shops.firstOrNull { it.outletId == outletId }
            val out = day.programmes.saveProgramme(day.programmes.metaFor(shop?.routeId ?: 0L), listOf(GiftChoiceModel.plan(outletId, giftId, page.quarter, uuid)))
            when (out) {
                SaveOutcome.SAVED, SaveOutcome.ALREADY_SAVED -> { runCatching { day.programmes.giftChoices() }.onSuccess { local = it }; uuid = day.programmes.newUuid() }
                SaveOutcome.CONFLICT -> uuid = day.programmes.newUuid()
                else -> Unit
            }
            out
        })
    }
}

/** The route being worked (0 when none), for the "route being worked first" order of the pickers. */
internal fun SrDay.currentRouteId(): Long? = metaProvider.meta(0L).routeId

/** What the gift photo page reads in one pass. */
internal data class GiftPhotoLoad(
    val data: GiftChoiceData?, val shops: List<ShopInfo>, val local: List<LocalGiftPhoto>, val quarter: String,
    /** The outlets' stored coordinates and radius for the geofence check before the camera (D-SR-DAYFLOW-15), by outlet id. */
    val geo: Map<Long, com.aktcl.aron.feature.outlet.VisitOutlet> = emptyMap(),
)

/**
 * The Astha gift photo page (manual 57): the downloaded gifts and assignments, the shared GEO and photo capture (one fix at the shutter, one retake, the
 * photo compressed before it is queued), and one `gift_photo` record per Submit through the check-in-gated programme write path. Each outlet gets its own
 * capture; after a save the capture is renewed so a second photo needs a new shutter. Offline end to end: the photo uploads later, on Wi-Fi first.
 */
@Composable
fun GiftPhotoHost(day: SrDay, locale: UiLocale) {
    val load = rememberAsyncLoad(locale) {
        withContext(Dispatchers.IO) {
            val prog = day.reference.section("programmes")
            val data = GiftChoiceModel.parse(prog)
            val outlets = readShopOutlets(day)
            val ids = (AsthaModel.parse(prog, null)?.outletIds.orEmpty() + data?.assignments?.map { it.outletId }.orEmpty()).toSet()
            val startMonth = astahStartMonth(day) // null when the bundle config has none: never assumed to be January (no quarter, saves refused)
            GiftPhotoLoad(data, ShopModel.buildFor(outlets, ids, ShopModel.tiers(prog), day.currentRouteId()), day.programmes.giftPhotos(), startMonth?.let { GiftChoiceModel.quarterOf(day.programmes.metaFor(0L).businessDate, it) }.orEmpty(), readOutletGeo(day))
        }
    }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        var local by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(page.local) }
        var selected by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<Long?>(null) }
        var round by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
        val capture = androidx.compose.runtime.remember(selected, round) { day.newCapture("gift_photo", preCheck = true) }
        val cs by capture.state.collectAsState()
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        // D-SR-DAYFLOW-15: the geofence verdict of the fix read BEFORE the camera opened, against the outlet's stored coordinates (the call screen's own rule); a warning, never a block
        val preFix = cs.preFix
        val geoCheck = if (preFix == null) null else selected?.let { id -> page.geo[id] }?.let { o ->
            com.aktcl.aron.feature.programmes.GiftGeoModel.check(geoFix(preFix), com.aktcl.aron.rules.OutletGeo(o.locationUsable, o.lat ?: Double.NaN, o.lng ?: Double.NaN), o.radiusM, o.maxAccuracyM)
        } ?: if (preFix != null) com.aktcl.aron.feature.programmes.GiftGeoCheck.Unknown else null
        GiftPhotoScreen(
            page.shops, page.data, page.quarter, local, locale, selected, { selected = it },
            photoBlock = { com.aktcl.aron.feature.outlet.GeoPhotoBlock(cs, { scope.launch { capture.shutter() } }, giftTile = true, onDelete = { scope.launch { capture.delete() } }) },
            canSubmit = cs.complete && !cs.geoMocked, checking = cs.busy, geoCheck = geoCheck,
            onSubmit = { outletId, giftId, assignmentId ->
                val photo = cs.photo; val fix = cs.fix
                if (photo == null || fix == null || !fix.isOk || page.quarter.isEmpty()) return@GiftPhotoScreen SaveOutcome.REFUSED
                val uuid = day.programmes.giftPhotoAttempt { GiftPhotoModel.asthaUuid(assignmentId, page.quarter, it) }.uuid // fixed by the subject (a retry, a kill or a second tap is one record); a refused record is followed by a new attempt
                val fixEntity = fix.toEntity(day.programmes.newUuid(), uuid, "gift_photo", 0)
                val plan = GiftPhotoModel.planAstha(outletId, giftId, assignmentId, photo.photoUuid, day.programmes.fixJson(fixEntity), uuid)
                val shop = page.shops.firstOrNull { it.outletId == outletId }
                val out = day.programmes.saveGiftPhoto(day.programmes.metaFor(shop?.routeId ?: 0L), plan, photo.photoUuid, fixEntity)
                when (out) {
                    SaveOutcome.SAVED, SaveOutcome.ALREADY_SAVED -> { runCatching { day.programmes.giftPhotos() }.onSuccess { local = it }; round++ }
                    else -> Unit
                }
                out
            },
        )
    }
}

/** What the campaign gift photo page reads in one pass. */
internal data class CampaignLoad(val gifts: List<com.aktcl.aron.feature.programmes.LoyaltyGift>, val shops: List<ShopInfo>, val server: List<ServerPendingGift>, val local: List<LocalCampaignGift>, val photos: List<LocalGiftPhoto>, val programmes: List<com.aktcl.aron.feature.programmes.LoyaltyProgramme> = emptyList())

/**
 * The campaign gift photo page (manual 58, Gift Verify): one slot per unit of every redeemed campaign gift still without a photo, from the bundle's pending list and this phone's own
 * redemptions. Each unit has its own capture and its own fixed record uuid, so a retry or a double tap is one record per unit; Submit of a gift saves its units in order through the
 * check-in-gated programme write path and stops at the first that is refused (the saved ones stay saved and show as done). Offline end to end.
 */
@Composable
fun CampaignPhotoHost(day: SrDay, locale: UiLocale) {
    val load = rememberAsyncLoad(locale) {
        withContext(Dispatchers.IO) {
            val prog = day.reference.section("programmes")
            val loyalty = LoyaltyModel.parse(prog)
            val campaignIds = loyalty?.programmes?.filter { it.kind == "campaign" }?.map { it.id }?.toSet().orEmpty()
            val server = CampaignPhotoModel.serverPending(prog)
            val local = day.programmes.campaignRedemptions(campaignIds)
            val ids = (server.map { it.outletId } + local.map { it.outletId }).toSet()
            CampaignLoad(loyalty?.gifts.orEmpty(), ShopModel.buildFor(readShopOutlets(day), ids, ShopModel.tiers(prog), day.currentRouteId()), server, local, day.programmes.giftPhotos(), loyalty?.programmes.orEmpty())
        }
    }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        var photos by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(page.photos) }
        var selected by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<Long?>(null) }
        var round by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
        val captures = androidx.compose.runtime.remember(round) { HashMap<String, com.aktcl.aron.feature.outlet.GeoPhotoCapture>() }
        val states = androidx.compose.runtime.remember(round) { androidx.compose.runtime.mutableStateMapOf<String, com.aktcl.aron.feature.outlet.GeoPhotoState>() }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        fun key(g: CampaignGroup, u: Int) = "${g.redemptionUuid}/${g.giftId}/$u"
        val groups = CampaignPhotoModel.groups(page.server, page.local, photos)
        CampaignPhotoScreen(
            page.shops, groups, page.gifts, locale, selected, { selected = it },
            slot = { g, u ->
                val k = key(g, u)
                val capture = androidx.compose.runtime.remember(k, round) { captures.getOrPut(k) { day.newCapture("gift_photo") } }
                androidx.compose.runtime.LaunchedEffect(capture) { capture.state.collect { states[k] = it } }
                val cs = states[k] ?: com.aktcl.aron.feature.outlet.GeoPhotoState()
                com.aktcl.aron.feature.outlet.GeoPhotoBlock(cs, { scope.launch { capture.shutter() } }, giftTile = true, onDelete = { scope.launch { capture.delete() } })
            },
            canSubmit = { g -> g.openUnits.isNotEmpty() && g.openUnits.all { u -> states[key(g, u)]?.let { it.complete && !it.geoMocked } == true } },
            onSubmit = { g ->
                var result = SaveOutcome.SAVED
                for (u in g.openUnits) {
                    val cs = states[key(g, u)]; val photo = cs?.photo; val fix = cs?.fix
                    if (photo == null || fix == null || !fix.isOk) { result = SaveOutcome.REFUSED; break }
                    val uuid = day.programmes.giftPhotoAttempt { CampaignPhotoModel.unitUuid(g, u, it) }.uuid // fixed by the subject (redemption, gift line, unit): a retry after a kill is the same record; a refused one is followed by a new attempt
                    val fixEntity = fix.toEntity(day.programmes.newUuid(), uuid, "gift_photo", 0)
                    val plan = CampaignPhotoModel.planUnit(g, u, photo.photoUuid, day.programmes.fixJson(fixEntity), uuid)
                    val shop = page.shops.firstOrNull { it.outletId == g.outletId }
                    val out = day.programmes.saveGiftPhoto(day.programmes.metaFor(shop?.routeId ?: 0L), plan, photo.photoUuid, fixEntity)
                    if (out != SaveOutcome.SAVED && out != SaveOutcome.ALREADY_SAVED) { result = out; break }
                }
                runCatching { day.programmes.giftPhotos() }.onSuccess { photos = it }
                if (result == SaveOutcome.SAVED || result == SaveOutcome.ALREADY_SAVED) round++
                result
            },
            programmes = page.programmes,
        )
    }
}

/** The cash-back rate (milli-taka per point) of the config bundle (`cfg.loyalty.cash_rate_mtk_per_point`, default 2000 = 2 Tk per point on the server), or null when the phone holds none. */
internal suspend fun cashRateOf(day: SrDay): Long? = withContext(Dispatchers.IO) {
    runCatching { day.reference.config("cfg.loyalty.cash_rate_mtk_per_point", com.aktcl.aron.core.sync.SyncEngine.iso(System.currentTimeMillis()))?.trim('"')?.toLongOrNull() }.getOrNull()
}


/** The cap of cash-back points per redemption (`cfg.loyalty.cash_max_points`, 199 as registered); the registered default when the phone holds none. */
internal suspend fun cashMaxPointsOf(day: SrDay): Int = withContext(Dispatchers.IO) {
    runCatching { day.reference.config("cfg.loyalty.cash_max_points", com.aktcl.aron.core.sync.SyncEngine.iso(System.currentTimeMillis()))?.trim('"')?.toIntOrNull() }.getOrNull()
}?.coerceIn(0, 100_000) ?: com.aktcl.aron.feature.programmes.Basket.DEFAULT_CASH_MAX_POINTS

/** What the SKU target page reads in one pass: the server's route figures of the bundle as sent, and the phone's own memos as separate lines (never added into a figure). */
internal data class SkuTargetLoad(val data: com.aktcl.aron.feature.programmes.SkuTargetData?, val today: Map<Long, com.aktcl.aron.feature.programmes.LocalToday>, val unconfirmed: Int, val fork: Int)

/** The parsed `route.<id>` figures of every route of the bundle's day (the server's figures as sent, no memo of this phone) and the route ids. */
private suspend fun readRouteFigures(day: SrDay): Pair<List<com.aktcl.aron.feature.programmes.RouteFigures>, List<Long>> {
    val date = day.reference.businessDate()
    val routeIds = day.reference.routesOfDay(date ?: "").map { it.route.routeId }.distinct()
    return routeIds.mapNotNull { com.aktcl.aron.feature.programmes.RouteFigures.parse(day.reference.section("route.$it")) } to routeIds
}

/** The server's SKU target figures of the bundle's routes as sent (no memo of this phone): what the Home card needs. Returns the data and the route ids. */
private suspend fun readSkuTargetData(day: SrDay): Pair<com.aktcl.aron.feature.programmes.SkuTargetData?, List<Long>> {
    val (figures, routeIds) = readRouteFigures(day)
    val skus = day.reference.skus().associate { k ->
        k.skuId to com.aktcl.aron.feature.programmes.SkuInfo(k.skuId, k.shortName ?: k.name, k.nameBn, k.categoryCode, k.baseUnit, k.basePerPack, k.entryUnitDefault)
    }
    return com.aktcl.aron.feature.programmes.SkuTargetModel.build(figures, skus) to routeIds
}

/** The SKU target figures of every route of the bundle (`route.<id>` sections) with the frame of this phone's memos (FigureFrame): today on this phone per SKU, and the count of earlier-day memos the server has not confirmed. */
internal suspend fun readSkuTargets(day: SrDay): SkuTargetLoad = withContext(Dispatchers.IO) {
    val (data, routeIds) = readSkuTargetData(day)
    val month = data?.month; val through = data?.throughDate
    if (data == null || month == null || through == null) return@withContext SkuTargetLoad(data, emptyMap(), 0, 0)
    val memos = day.programmes.memosOfMonth(month)
    val acked = day.programmes.ackedBeforeRequest()
    val mine = routeIds.toSet()
    val memoIn: (com.aktcl.aron.feature.programmes.LocalMemo) -> Boolean = { it.routeId == null || it.routeId in mine }
    val all = com.aktcl.aron.feature.programmes.FigureFrame.of(memos, month, through, data.asOf, acked, memoIn)
    val today = data.rows.associate { r ->
        r.skuId to com.aktcl.aron.feature.programmes.FigureFrame.of(memos, month, through, data.asOf, acked, memoIn, lineIn = { it.skuId == r.skuId }).today
    }
    SkuTargetLoad(data, today, all.unconfirmedEarlier, all.forkLeftOut)
}

/** The STD of the Home card (cigarette SKUs, thousandths of base sticks) from the same read, or null when the bundle has no cigarette target: the card shows a dash. */
internal suspend fun readHomeStd(day: SrDay): com.aktcl.aron.feature.home.HomeStd? =
    withContext(Dispatchers.IO) { com.aktcl.aron.feature.programmes.SkuTargetModel.homeStd(readSkuTargetData(day).first) }?.let { (a, t) -> com.aktcl.aron.feature.home.HomeStd(a, t) }

/** Target and achievement by SKU of the SR (manual 10): the downloaded server figures with the phone's own sales of today in separate lines. Works offline from the stored bundle. */
@Composable
fun SkuTargetHost(day: SrDay, locale: UiLocale, offline: Boolean = false) {
    val load = rememberAsyncLoad(locale) { readSkuTargets(day) }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        com.aktcl.aron.feature.programmes.SkuTargetScreen(page.data, locale, todayBySku = page.today, unconfirmedEarlier = page.unconfirmed, forkLeftOut = page.fork, offline = offline)
    }
}


/** What the KPI Dashboard reads in one pass: the server's KPI as sent, and the phone's own memos as separate lines (never added into a figure). */
internal data class KpiLoad(val data: com.aktcl.aron.feature.programmes.KpiData?, val volumeToday: com.aktcl.aron.feature.programmes.KpiToday?, val memoToday: com.aktcl.aron.feature.programmes.KpiToday?, val unconfirmed: Int)

/** The KPI of the bundle's routes (`route.<id>`: `kpi`, `calendar`) with the brand names of the product tree and the figure frame of this phone's memos (cigarette volume and memo count). */
internal suspend fun readKpi(day: SrDay): KpiLoad = withContext(Dispatchers.IO) {
    val (figures, routeIds) = readRouteFigures(day)
    val data = com.aktcl.aron.feature.programmes.KpiModel.build(figures, com.aktcl.aron.feature.programmes.AsthaModel.brands(day.reference.section("products")), com.aktcl.aron.feature.programmes.AsthaModel.brandCategories(day.reference.section("products")), com.aktcl.aron.feature.programmes.AsthaModel.skuBrands(day.reference.section("products")))
    if (data == null) return@withContext KpiLoad(null, null, null, 0)
    val memos = day.programmes.memosOfMonth(data.month)
    val acked = day.programmes.ackedBeforeRequest()
    val mine = routeIds.toSet()
    val memoIn: (com.aktcl.aron.feature.programmes.LocalMemo) -> Boolean = { it.routeId == null || it.routeId in mine }
    val cigarettes = day.reference.skus().filter { it.categoryCode == "cigarette" }.map { it.skuId }.toSet()
    val all = com.aktcl.aron.feature.programmes.FigureFrame.of(memos, data.month, data.throughDate, data.asOf, acked, memoIn)
    val vol = com.aktcl.aron.feature.programmes.FigureFrame.of(memos, data.month, data.throughDate, data.asOf, acked, memoIn, lineIn = { it.skuId in cigarettes }).today
    // today's packets: each pack size divided by its own factor (never a stick sum of mixed pack sizes)
    // exact: each pack size over its own factor on a common denominator, rounded once at display
    // (a pack size of 0 or below is not a pack: no today figure; checked arithmetic: an overflow is no figure either)
    val volumeToday = runCatching {
        require(vol.byPack.keys.all { it > 0 })
        val den = vol.byPack.keys.fold(1L) { acc, f -> Math.multiplyExact(acc / gcdOf(acc, f.toLong()), f.toLong()) }
        com.aktcl.aron.feature.programmes.FieldQty(vol.byPack.entries.fold(0L) { sum, (f, q) -> Math.addExact(sum, Math.multiplyExact(q, den / f)) }, "packet", den)
    }.getOrNull()
    KpiLoad(data, com.aktcl.aron.feature.programmes.KpiToday(volumeToday, vol.memoCount), com.aktcl.aron.feature.programmes.KpiToday(null, all.today.memoCount), all.unconfirmedEarlier)
}

/** KPI Dashboard of the SR (manual 60): the downloaded KPI figures. A bundle with no KPI section (an older server) keeps the earlier KPI screen (the day's own strip and money cards). */
@Composable
fun KpiDashboardHost(day: SrDay, locale: UiLocale, offline: Boolean = false, onSeeAll: (com.aktcl.aron.feature.programmes.KpiKind) -> Unit = {}) {
    val load = rememberAsyncLoad(locale) { readKpi(day) }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        if (page.data == null) KpiHost(day, onSeeAllBrands = { onSeeAll(com.aktcl.aron.feature.programmes.KpiKind.VOLUME) })
        else com.aktcl.aron.feature.programmes.KpiDashboardScreen(page.data, locale, volumeToday = page.volumeToday, memoToday = page.memoToday, unconfirmedEarlier = page.unconfirmed, offline = offline, onSeeAll = onSeeAll)
    }
}

/** Brand wise KPI (manual 61) for one list of the dashboard. */
@Composable
fun BrandKpiHost(day: SrDay, locale: UiLocale, kind: com.aktcl.aron.feature.programmes.KpiKind, offline: Boolean = false) {
    val load = rememberAsyncLoad(locale, kind) { readKpi(day) }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
        com.aktcl.aron.feature.programmes.BrandKpiScreen(page.data, kind, locale, offline = offline)
    }
}


/** The Lifting Star snapshots of the bundle's routes (`route.<id>.star`, the server's figures as sent) and whether the bundle cut a list (`star_truncated`). */
internal suspend fun readStars(day: SrDay): StarLoad = readStars(object : StarSource {
    override suspend fun figures() = readRouteFigures(day).first
    override suspend fun skuCategories() = day.reference.skuCategories()
    override suspend fun ackedBeforeRequest() = day.programmes.ackedBeforeRequest()
    override suspend fun memosOfMonth(month: String) = day.programmes.memosOfMonth(month)
    override suspend fun businessDate(): String? = day.businessDate()
    override suspend fun programmesJson(): String? = day.reference.section("programmes")
})

/** What the Star read needs from the phone (a seam so the read is tested with a fake: no rule means no read, a failed read means a dash line). */
internal interface StarSource {
    suspend fun figures(): List<com.aktcl.aron.feature.programmes.RouteFigures>
    suspend fun skuCategories(): Map<Long, String>
    suspend fun ackedBeforeRequest(): Set<String>?
    suspend fun memosOfMonth(month: String): List<com.aktcl.aron.feature.programmes.LocalMemo>
    /** The phone's Dhaka business date (D-SR-DAYFLOW-14: the Star counts today); null leaves every row at the server's last closed day. */
    suspend fun businessDate(): String? = null
    /** The stored `programmes` section (the slab and status rules of a Star); null keeps the server's pills. */
    suspend fun programmesJson(): String? = null
}

internal suspend fun readStars(src: StarSource): StarLoad = withContext(Dispatchers.IO) {
    val figures = src.figures()
    val withStar = figures.filter { it.star != null }
    val rows = withStar.map { it.star!! }
    val model = com.aktcl.aron.feature.programmes.StarTodayModel
    // an older server names no SKUs: nothing is read for the line (no new failure path), no line
    val today = if (rows.none { model.hasRule(it) }) rows.map { null } else try {
        // the category of EVERY SKU the phone holds (not only the active ones), and this phone's memos of the Star months
        val categories = src.skuCategories()
        val acked = src.ackedBeforeRequest()
        val memosByMonth = rows.map { it.month }.distinct().associateWith { src.memosOfMonth(it) }
        model.forRoutes(withStar, categories, { memosByMonth[it].orEmpty() }, acked)
    } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) {
        rows.map { if (model.hasRule(it)) model.failedOf(it) else null } // a dash line, never a vanished one
    }
    // D-SR-DAYFLOW-14: THROUGH_TODAY. A row whose picture is complete is recomputed with today as an elapsed working day and this phone's memos of today in the STD; its "today" line is then
    // redundant (the quantity is in the STD) and is dropped. Any row that cannot be folded stays as the server sent it, with its separate line.
    val businessDate = try { src.businessDate() } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) { null }
    if (businessDate == null) return@withContext StarLoad(rows, figures.any { it.starTruncated }, today)
    val programmes = try { src.programmesJson() } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) { null }
    val folded = withStar.mapIndexed { i, f ->
        val s = f.star!!
        com.aktcl.aron.feature.programmes.StarThroughToday.apply(s, f.calendar, today[i], businessDate, com.aktcl.aron.feature.programmes.StarThroughToday.rulesOf(programmes, s.programmeId))
    }
    StarLoad(rows.mapIndexed { i, s -> folded[i] ?: s }, figures.any { it.starTruncated }, today.mapIndexed { i, t -> if (folded[i] != null) null else t })
}

/** The Star rows of the bundle, whether the bundle cut a list, and the phone's own "today" line of each row (null: the row names no SKUs). */
internal class StarLoad(val stars: List<com.aktcl.aron.feature.programmes.RouteStar>, val truncated: Boolean, val today: List<com.aktcl.aron.feature.programmes.StarToday?>)

/** Match Box Lifting Star of the SR (manual 62): the downloaded server snapshot, works offline from the stored bundle, counted through today when this phone's picture is complete (D-SR-DAYFLOW-14, EWD includes today and the STD holds this phone's memos of today), else the server's figures with a separate "today on this phone" line. */
@Composable
fun StarHost(day: SrDay, locale: UiLocale, offline: Boolean = false) {
    val load = rememberAsyncLoad(locale) { readStars(day) }
    AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { l ->
        com.aktcl.aron.feature.programmes.StarScreen(l.stars, locale, truncated = l.truncated, offline = offline, today = l.today)
    }
}

private fun gcdOf(a: Long, b: Long): Long = if (b == 0L) a else gcdOf(b, a % b)


/** The campaign targets of one outlet (manual 21): the server figures of the bundle's routes as sent, with this phone's own memos of today added into the achievement (Apsis 21). Works offline. */
internal suspend fun readOutletTarget(day: SrDay, outletId: Long): com.aktcl.aron.feature.programmes.OutletTargetData? = withContext(Dispatchers.IO) {
    val (figures, routeIds) = readRouteFigures(day)
    val skus = day.reference.skus().associate { k ->
        k.skuId to com.aktcl.aron.feature.programmes.SkuInfo(k.skuId, k.shortName ?: k.name, k.nameBn, k.categoryCode, k.baseUnit, k.basePerPack, k.entryUnitDefault)
    }
    val acked = day.programmes.ackedBeforeRequest()
    val mine = routeIds.toSet()
    val memosByMonth = figures.flatMap { it.campaigns }.filter { it.outletId == outletId }.map { it.month }.distinct().associateWith { day.programmes.memosOfMonth(it) }
    com.aktcl.aron.feature.programmes.OutletTargetModel.build(figures, outletId, skus, includeToday = true, frameOf = { c, keep ->
        val memos = memosByMonth[c.month].orEmpty()
        val campaignSkus = c.skus.map { it.skuId }.toSet()
        com.aktcl.aron.feature.programmes.FigureFrame.of(
            memos, c.month, c.throughDate, c.asOf, acked, memoIn = { it.outletId == outletId && (it.routeId == null || it.routeId in mine) }, lineIn = { it.skuId in campaignSkus && keep(it.skuId) },
        )
    })
}

/** Outlet target page (manual 21, right): the campaign SKU table of the outlet chosen on the call screen, from the stored bundle. */
@Composable
fun OutletTargetHost(day: SrDay, locale: UiLocale, outletId: Long, offline: Boolean = false) {
    val load = rememberAsyncLoad(locale, outletId) { readOutletTarget(day, outletId) }
    val outlet = day.dayData.collectAsState().value.outlets.firstOrNull { it.outletId == outletId }
    val label = outlet?.let { com.aktcl.aron.core.ui.identifierDigits(com.aktcl.aron.feature.outlet.OutletPicker.label(it)) }.orEmpty()
    AronLoaded(load, stringResource(com.aktcl.aron.feature.programmes.R.string.pg_ot_failed), stringResource(HomeR.string.fb_retry)) { data ->
        com.aktcl.aron.feature.programmes.OutletTargetScreen(label, day.dayData.collectAsState().value.route?.name, data, locale, offline = offline)
    }
}
