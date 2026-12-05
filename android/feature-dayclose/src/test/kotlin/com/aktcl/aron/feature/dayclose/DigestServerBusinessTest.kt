package com.aktcl.aron.feature.dayclose

import com.aktcl.aron.core.sync.ServerBusinessTotals
import com.aktcl.aron.core.sync.SubmitDigest
import com.aktcl.aron.core.sync.SubmitDigestSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M-13: the Server column of the Sales Submit table is the digest's `business_totals`, grouped by the device column's own row builder.
 * The example is the current app's screen (SR shot 40): outlets 39 / 39, sales 1,527 / 1,527, stock 12,148 / 12,148, promotion 1,234.5 / 1,234.5.
 */
class DigestServerBusinessTest {
    // SKU 11 and 12: cigarettes of 20 sticks a packet; SKU 21: matches in dozens; SKU 31: lighters in pieces (lane C's piece unit)
    private val category = mapOf(11L to "cigarette", 12L to "cigarette", 21L to "match", 31L to "lighter")
    private val perUnit = mapOf("cigarette" to 20L, "match" to 1L, "lighter" to 1L)
    private val unit = mapOf("cigarette" to "packet", "match" to "dozen", "lighter" to "piece")

    /** A stand-in for the kit's builder: one row per category, whole field units and the base units left over; an unknown SKU is its own row. */
    private val rows: suspend (Map<Long, Long>) -> List<CategoryQty> = { perSku ->
        perSku.entries.groupBy { category[it.key] }.flatMap { (cat, es) ->
            if (cat == null) es.map { CategoryQty(OTHER_CATEGORY, it.value, it.value, "", 0L, it.key) }
            else { val base = es.sumOf { it.value }; listOf(CategoryQty(cat, base, base / perUnit.getValue(cat), unit.getValue(cat), base % perUnit.getValue(cat))) }
        }
    }

    private fun digest(b: ServerBusinessTotals?) = SubmitDigestSource.answering(SubmitDigest(null, emptyList(), false, b))

    // 1,527 packets sold = 30,540 sticks over two SKUs; 12,148 packets issued = 242,960 sticks; promotion 1,234.5 taka = 1,234,500 milli-taka
    private val server = ServerBusinessTotals(39, mapOf(11L to 20_000L, 12L to 10_540L), mapOf(11L to 242_960L), emptyMap(), 1_234_500L)
    private val device = BusinessTotals(39, listOf(CategoryQty("cigarette", 30_540, 1_527, "packet")), listOf(CategoryQty("cigarette", 242_960, 12_148, "packet")), emptyList(), 1_234_500)

    @Test fun theWorkedExampleOfTheCurrentScreenAgreesOnEveryRow() = runTest {
        val s = DigestServerBusiness(digest(server), rows).totals("2026-12-05")!!
        assertEquals(device, s)
        BusinessKey.entries.forEach { assertEquals(it.name, true, BusinessCompare.matches(it, device, s)) }
    }

    @Test fun oneUnitShortOnTheServerMismatchesThatRowOnly() = runTest {
        val s = DigestServerBusiness(digest(server.copy(sold = mapOf(11L to 20_000L, 12L to 10_539L))), rows).totals("2026-12-05")!!
        assertEquals(false, BusinessCompare.matches(BusinessKey.SALE, device, s))
        assertEquals(1_526L, s.sold.single().entered); assertEquals(19L, s.sold.single().remBase)
        assertEquals(true, BusinessCompare.matches(BusinessKey.STOCK, device, s)); assertEquals(true, BusinessCompare.matches(BusinessKey.PROMOTION, device, s))
    }

    @Test fun aLadderGiftAndFreeGoodsChangeNeitherSideAndPieceUnitsStayTheirOwnRow() = runTest {
        // lane D: a ladder's gift row is a free-goods discount row with no SKU and value 0, and free packets are `promo_free` lines: neither is in
        // "sold" on the phone (sale lines only) or on the server, and a gift adds 0 to the promotion value. A ladder discount of 40 taka is in both.
        val dev = device.copy(sold = device.sold + CategoryQty("lighter", 25, 25, "piece"), promotionMtk = 1_234_500 + 40_000)
        val srv = server.copy(sold = server.sold + (31L to 25L), promotionMtk = 1_234_500L + 40_000L)
        val s = DigestServerBusiness(digest(srv), rows).totals("2026-12-05")!!
        assertEquals(dev, s)
        assertEquals(listOf("cigarette" to 30_540L, "lighter" to 25L), s.sold.map { it.categoryCode to it.qtyBase }) // lighter pieces are never added to cigarette sticks
        BusinessKey.entries.forEach { assertEquals(it.name, true, BusinessCompare.matches(it, dev, s)) }
    }

    @Test fun aSkuWithoutAMasterRowIsItsOwnRowAndZeroQuantitiesAreLeftOut() = runTest {
        val s = DigestServerBusiness(digest(server.copy(sold = mapOf(11L to 0L, 99L to 7L))), rows).totals("2026-12-05")!!
        assertEquals(listOf(CategoryQty(OTHER_CATEGORY, 7, 7, "", 0L, 99L)), s.sold)
    }

    @Test fun noDigestOrAnOlderServerGivesNoServerColumn() = runTest {
        assertNull(DigestServerBusiness(digest(null), rows).totals("2026-12-05"))
        assertNull(DigestServerBusiness(SubmitDigestSource.answering(null), rows).totals("2026-12-05"))
    }
}
