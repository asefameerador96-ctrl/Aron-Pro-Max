package com.aktcl.aron.amo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.ui.aron.AronLoaded
import com.aktcl.aron.core.ui.aron.rememberAsyncLoad
import com.aktcl.aron.feature.amo.AmoFrame
import com.aktcl.aron.feature.programmes.AsthaData
import com.aktcl.aron.feature.programmes.AsthaFetched
import com.aktcl.aron.feature.programmes.AsthaModel
import com.aktcl.aron.feature.programmes.AsthaTargetScreen
import com.aktcl.aron.feature.programmes.Geography
import com.aktcl.aron.feature.programmes.QuarterFetch
import com.aktcl.aron.feature.programmes.ShopInfo
import com.aktcl.aron.feature.programmes.ShopModel
import com.aktcl.aron.feature.programmes.ShopOutlet
import com.aktcl.aron.rules.UiLocale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aktcl.aron.feature.home.R as HomeR
import com.aktcl.aron.feature.programmes.R as ProgR

/**
 * What the AMO's Astha page reads in one pass (manual s20, screenshots 67 to 70): the downloaded programme rows ([base]), the same rows with the months kept from online reads ([data]), the year and the
 * shop-wise cards of the zone's outlets. READ-ONLY: the AMO does not sell, so there are no local memos to add and no gift selection or redemption.
 */
internal data class AmoAsthaLoad(
    val data: AsthaData?, val year: Int, val shops: List<ShopInfo>, val month: String?, val geography: Geography?,
    val base: AsthaData?, val outlets: List<ShopOutlet>, val tiers: Map<Long, String>, val routeIds: List<Long>, val startMonth: Int?,
)

/** The year of the Dhaka business date (the first option of the year list); the bundle's business date, else the phone clock in Asia/Dhaka. */
internal fun amoProgrammeYear(businessDate: String?, nowMs: Long): Int =
    businessDate?.take(4)?.toIntOrNull() ?: java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.of("Asia/Dhaka")).year

internal suspend fun readAmoAsthaPage(day: AmoDay): AmoAsthaLoad = withContext(Dispatchers.IO) {
    val date = day.reference.businessDate()
    val base = AsthaModel.parse(day.reference.section("programmes"), day.reference.section("products"))
    val routes = day.routes()
    val outlets = routes.flatMap { r -> r.outlets.map { it to r.route.name } }.distinctBy { it.first.outletId }
        .map { (o, routeName) -> ShopOutlet(o.outletId, com.aktcl.aron.feature.outlet.OutletPicker.label(o), o.code, o.ownerName, o.contactNumber, o.subChannelId, com.aktcl.aron.feature.outlet.OutletPicker.chipOf(o.name), o.routeId, routeName, o.clusterName) }
    val routeIds = routes.map { it.route.routeId }.distinct()
    // the months read online earlier, from the phone's own files: they are there with no network and after a kill and relaunch
    val merged = base?.let { AsthaFetched.merge(it, day.asthaMonths.readAll(routeIds)) }
    val tiers = ShopModel.tiers(day.reference.section("programmes"))
    val start = day.reference.config("cfg.astha.quarter_start_month", com.aktcl.aron.core.sync.SyncEngine.iso(System.currentTimeMillis()))?.trim('"')?.toIntOrNull()?.takeIf { it in 1..12 }
    AmoAsthaLoad(merged, amoProgrammeYear(date, System.currentTimeMillis()), ShopModel.build(outlets, merged, tiers), date?.take(7), Geography.parse(day.reference.section("user")), base, outlets, tiers, routeIds, start)
}

/**
 * The Astha tile of the AMO (D-OWNER-FOLLOW-APSIS-01, item 38): Route info and Shop-wise info by year, quarter and month (STD target table, Memo target, the shop list with Sub-Channel), built from the
 * SR's Astha screens, read-only. The bundle carries the AMO's reach routes; a quarter with months the phone lacks is read online once with the quarter only (never a route id).
 */
@Composable
fun AmoAsthaHost(day: AmoDay, onBack: () -> Unit) {
    val bangla = LocalConfiguration.current.locales[0].language == "bn"
    val locale = if (bangla) UiLocale.BN else UiLocale.EN
    val load = rememberAsyncLoad(locale) { readAmoAsthaPage(day) }
    AmoFrame(stringResource(ProgR.string.pg_astha_title), onBack, icon = com.aktcl.aron.core.ui.R.drawable.aron_art_astha) {
        AronLoaded(load, stringResource(ProgR.string.pg_load_failed), stringResource(HomeR.string.fb_retry)) { page ->
            val scope = rememberCoroutineScope()
            var kept by remember(page) { mutableStateOf(page) }
            var states by remember(page) { mutableStateOf(emptyMap<String, QuarterFetch>()) }
            val onQuarter: (String) -> Unit = { key ->
                val y = key.take(4).toIntOrNull(); val q = key.takeLast(1).toIntOrNull()
                if (y != null && q != null && page.startMonth != null && states[key] != QuarterFetch.LOADING) {
                    states = states + (key to QuarterFetch.LOADING)
                    scope.launch {
                        val outcome = runCatching { day.readAsthaQuarter(key, page.routeIds, AsthaModel.monthsOfQuarter(y, q, page.startMonth)) }.getOrElse { QuarterFetch.FAILED }
                        // whatever was kept is shown; the state says what is still missing
                        val merged = page.base?.let { AsthaFetched.merge(it, withContext(Dispatchers.IO) { day.asthaMonths.readAll(page.routeIds) }) }
                        kept = page.copy(data = merged, shops = ShopModel.build(page.outlets, merged, page.tiers))
                        states = if (outcome == null) states - key else states + (key to outcome)
                    }
                }
            }
            AsthaTargetScreen(kept.data, locale, kept.year, shops = kept.shops, currentMonth = kept.month, geography = kept.geography, quarterState = states, onQuarter = onQuarter, startMonth = kept.startMonth)
        }
    }
}
