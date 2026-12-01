package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.ProductRef
import com.aktcl.aron.rules.PromoOffer
import com.aktcl.aron.rules.PromoType
import com.aktcl.aron.rules.ScopeRef
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The comparison core of [PromoRecheck] with no database: what the phone states against what the shared calculation recomputes. */
class PromoRecheckProblemTest {
    private val day = LocalDate(2027, 1, 3)
    private val price = 12_500L
    private val pct = PromoOffer(5, 50, PromoType.PCT_DISCOUNT, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), discountBp = 1000, qualifying = setOf(ProductRef("sku", 1)))
    private val free = PromoOffer(6, 60, PromoType.FREE_QTY, LocalDate(2026, 12, 1), LocalDate(2027, 12, 31), 20, null, null, 1, 2)
    private val refs = mapOf(1L to setOf(ProductRef("sku", 1), ProductRef("brand", 7)))

    private fun j(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun line(no: Int, kind: String, q: Long) = j("""{"line_no":$no,"sku_id":1,"line_kind":"$kind","qty_base":$q,"base_price_mtk":$price,"price_per_qty":1,"gross_mtk":${q * price}}""")
    private fun disc(kind: String, q: Long, v: Long, ver: Long) = j("""{"kind":"$kind","sku_id":1,"qty_base":$q,"value_mtk":$v,"offer_version_id":$ver}""")
    private fun memo(ids: String) = j("""{"offer_version_ids":$ids}""")
    private fun run(offers: List<PromoOffer>, ids: String, lines: List<JsonObject>, ds: List<JsonObject>, nodes: Set<ScopeRef> = emptySet(), date: LocalDate = day) =
        PromoRecheck.problem(offers, memo(ids), lines, ds, date, nodes, refs)

    @Test fun matchingPercentRowPasses() {
        val v = Money.divHalfUp(40 * price * 1000, 10_000)
        assertNull(run(listOf(pct), "[50]", listOf(line(1, "sale", 40)), listOf(disc("offer", 40, v, 50))))
    }

    @Test fun wrongValueWrongQtyWrongVersionFail() {
        val v = Money.divHalfUp(40 * price * 1000, 10_000)
        assertNotNull(run(listOf(pct), "[50]", listOf(line(1, "sale", 40)), listOf(disc("offer", 40, v + 1, 50))))
        assertNotNull(run(listOf(pct), "[50]", listOf(line(1, "sale", 40)), listOf(disc("offer", 39, v, 50))))
        assertNotNull(run(listOf(pct), "[51]", listOf(line(1, "sale", 40)), listOf(disc("offer", 40, v, 50))))
    }

    @Test fun claimingNothingWhereAnOfferAppliesIsAMismatchOfTheClaimNotInvented() {
        // the caller only reaches `problem` when something is claimed; an empty claim over a live offer shows the offer was not applied
        assertNotNull(run(listOf(pct), "[50]", listOf(line(1, "sale", 40)), emptyList()))
    }

    @Test fun outsideTheValidityOrScopeTheClaimFails() {
        val v = Money.divHalfUp(40 * price * 1000, 10_000)
        assertNotNull(run(listOf(pct), "[50]", listOf(line(1, "sale", 40)), listOf(disc("offer", 40, v, 50)), date = LocalDate(2028, 1, 1)))
        val scoped = pct.copy(scope = setOf(ScopeRef("route", 9)))
        assertNotNull(run(listOf(scoped), "[50]", listOf(line(1, "sale", 40)), listOf(disc("offer", 40, v, 50)), nodes = setOf(ScopeRef("route", 8))))
        assertNull(run(listOf(scoped), "[50]", listOf(line(1, "sale", 40)), listOf(disc("offer", 40, v, 50)), nodes = setOf(ScopeRef("route", 9))))
    }

    @Test fun freeGoodsNeedTheirFreeLine() {
        val v = 4 * price
        val d = listOf(disc("free_goods", 4, v, 60))
        assertNull(run(listOf(free), "[60]", listOf(line(1, "sale", 45), line(2, "promo_free", 4)), d))
        val missing = run(listOf(free), "[60]", listOf(line(1, "sale", 45)), d)
        assertTrue(missing!!.startsWith("free goods lines"), missing)
        assertNotNull(run(listOf(free), "[60]", listOf(line(1, "sale", 45), line(2, "promo_free", 5)), d))
    }

    @Test fun twoClaimedOffersTheBestWinsPerLine() {
        val pctVal = Money.divHalfUp(45 * price * 1000, 10_000)
        // 45 sticks: percent = 56,250 mtk, free 4 sticks = 50,000 mtk: the percent wins, so a claimed free-goods row is wrong
        assertNull(run(listOf(pct, free), "[50]", listOf(line(1, "sale", 45)), listOf(disc("offer", 45, pctVal, 50))))
        assertNotNull(run(listOf(pct, free), "[60]", listOf(line(1, "sale", 45), line(2, "promo_free", 4)), listOf(disc("free_goods", 4, 4 * price, 60))))
    }
}
