package com.aktcl.aron.feature.amo

import com.aktcl.aron.rules.EntrySpec
import com.aktcl.aron.rules.QtyUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screenshots 24 and 26: previous sale data for a date, from the server (F2 shape) or from this phone's own memos when offline. */
class PreviousSalesTest {
    private val server = """{"business_date":"2026-11-05","lines":[
        {"sku":{"sku_id":11,"sku_code":"MAXR-10S","short_name":"MaxR-10S"},"qty_report":"10.000","report_unit":"packet","qty_base":100,"value_mtk":80000000},
        {"sku":{"sku_id":12,"sku_code":"ABS","short_name":"ABS"},"qty_report":"25.500","report_unit":"packet","qty_base":250,"value_mtk":20005000}],
        "totals":{"value_mtk":999}}"""

    @Test fun serverLinesAreReadAndTheTotalIsTheTrueSumNotTheServersTotals() {
        val h = PreviousSales.parseServer(server, "2026-11-05")!!
        assertEquals(listOf("MaxR-10S", "ABS"), h.lines.map { it.name })
        assertEquals(listOf("10.000" to "packet", "25.500" to "packet"), h.lines.map { it.qtyReport.toPlainString() to it.reportUnit })
        assertEquals(100_005_000L, h.totalMtk) // R3: the vendor total did not equal its lines; ours sums integer milli-taka exactly
        assertEquals(SaleHistorySource.SERVER, h.source)
    }

    @Test fun aBodyThatIsNotTheShapeIsNull() {
        assertNull(PreviousSales.parseServer(null, "d")); assertNull(PreviousSales.parseServer("nope", "d")); assertNull(PreviousSales.parseServer("""{"x":1}""", "d"))
        assertEquals(0, PreviousSales.parseServer("""{"lines":[]}""", "d")!!.lines.size)
    }

    @Test fun offlineFallbackSumsThisPhonesLiveMemosAndSkipsAnEditedOriginal() {
        val skus = mapOf(11L to SkuInfo("MaxR-10S", null, "cigarette", EntrySpec(QtyUnit.PACK, 10)))
        val original = LocalMemo("m1", null, listOf(PreviousSales.LocalMemoLine(11, 100, 80_000_000)))
        val edited = LocalMemo("m2", "m1", listOf(PreviousSales.LocalMemoLine(11, 50, 40_000_000)))
        val other = LocalMemo("m3", null, listOf(PreviousSales.LocalMemoLine(11, 30, 24_000_000)))
        val h = PreviousSales.fromLocal("2026-11-06", listOf(original, edited, other), skus)
        assertEquals(1, h.lines.size)
        assertEquals(80, h.lines[0].qtyBase.toInt()) // 50 (edit replaces the original) + 30
        assertEquals(0, java.math.BigDecimal(8).compareTo(h.lines[0].qtyReport)) // 80 sticks = 8 packets of 10
        assertEquals("packet", h.lines[0].reportUnit)
        assertEquals(64_000_000L, h.totalMtk)
        assertEquals(SaleHistorySource.LOCAL, h.source)
    }

    /**
     * The window is 400 Dhaka business dates ending today: today and the 399 days before (item 30, D-OWNER-FOLLOW-APSIS-01: the vendor shows an
     * earlier sale for any date; was 90). Checked at the edges and across the Dhaka midnight.
     */
    @Test fun the400DayWindowEdgesInDhakaBusinessDates() {
        // 19:00 UTC on 6 Nov is 01:00 on 7 Nov in Dhaka: the business date is the 7th, not the 6th
        val today = com.aktcl.aron.rules.BusinessDate.of(java.time.Instant.parse("2026-11-06T19:00:00Z").toEpochMilli()).toString()
        assertEquals("2026-11-07", today)
        assertEquals("2025-10-04", PreviousSales.earliest(today)) // 399 days before the 7th
        assertTrue(PreviousSales.inWindow(today, today))
        assertTrue(PreviousSales.inWindow("2025-10-04", today)) // the first day inside (the earliest date)
        assertTrue(PreviousSales.inWindow("2026-08-09", today)) // the old 90-day edge is now inside
        assertFalse(PreviousSales.inWindow("2025-10-03", today)) // one day too old
        assertFalse(PreviousSales.inWindow("2026-11-08", today)) // tomorrow (Dhaka)
        assertEquals(400, java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(PreviousSales.earliest(today)), java.time.LocalDate.parse(today)) + 1)
        // just before the Dhaka midnight (17:59 UTC = 23:59 Dhaka) the business date is still the 6th
        val before = com.aktcl.aron.rules.BusinessDate.of(java.time.Instant.parse("2026-11-06T17:59:00Z").toEpochMilli()).toString()
        assertEquals("2026-11-06", before)
        assertFalse(PreviousSales.inWindow("2026-11-07", before))
        assertFalse(PreviousSales.inWindow("junk", today))
    }
}
