package com.aktcl.aron.feature.amo

import com.aktcl.aron.rules.UiLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M-15 (AMO screenshot 72): the till-now page prints the memo count per category. A complete sales-summary that serves the memo columns
 * and has no row for a route means zero memos, printed as 0; "Memo: pending" is only for a report that cannot say (cut off, failed, older server).
 */
class TeamMemoPendingTest {
    private val memoCols = Reports.MEMO_CATEGORIES.joinToString(",") { """{"key":"memos_$it","label_en":"Memos","type":"integer"}""" }
    private fun report(cols: String, rows: String, total: Int) = Reports.parse("""{"as_of":"2026-12-05T06:00:00Z","columns":[{"key":"route_id","label_en":"Route","type":"integer"}${if (cols.isEmpty()) "" else ",$cols"}],"rows":[$rows],"total_rows":$total}""")
    private val row = """{"route_id":1,"route_code":"R1","route_name":"Route 1","target_outlets":718,"successful_calls":572,"cpr_pct":79.67,"memos":572,"net_mtk":1,"brand_name":"A","brand_memos":3,"memos_cigarette":572,"memos_bidi":0,"memos_match":4,"memos_lighter":7}"""

    @Test fun aCompleteReportWithTheMemoColumnsIsServedEvenWithNoRows() {
        assertTrue(TeamReports.memosServed(report(memoCols, "", 0)))
        assertTrue(TeamReports.memosServed(report(memoCols, row, 1)))
    }

    @Test fun aCutOffReportAFailedReadOrAnOlderServerIsNotServed() {
        assertFalse(TeamReports.memosServed(null)) // the read failed
        assertFalse(TeamReports.memosServed(report(memoCols, row, 2))) // one row here, two on the server: cut off
        assertFalse(TeamReports.memosServed(report("", "", 0))) // an older server: no memo columns
        assertFalse(TeamReports.memosServed(report("""{"key":"memos_cigarette","label_en":"Memos","type":"integer"}""", "", 0))) // not all four
    }

    @Test fun noMemoInAServedReportIsZeroAndNeverPending() {
        // a new month, nothing sold yet: no rows, the zone and every route print 0
        assertFalse(TeamReports.memoPending(true, TeamReports.ZERO_MEMOS, listOf(TeamReports.ZERO_MEMOS, TeamReports.ZERO_MEMOS)))
        assertEquals(mapOf("cigarette" to 0L, "bidi" to 0L, "match" to 0L, "lighter" to 0L), TeamReports.ZERO_MEMOS)
        // served and somehow no figure on any card: still not "pending" (the report is complete)
        assertFalse(TeamReports.memoPending(true, emptyMap(), listOf(emptyMap())))
    }

    @Test fun withoutAServedReportItIsPendingOnlyWhenNoCardHasAFigure() {
        assertTrue(TeamReports.memoPending(false, emptyMap(), listOf(emptyMap(), emptyMap())))
        assertTrue(TeamReports.memoPending(false, emptyMap(), emptyList()))
        assertFalse(TeamReports.memoPending(false, emptyMap(), listOf(mapOf("cigarette" to 3L))))
    }

    @Test fun theRouteDetailOfTheCurrentScreenPrints572MemosAndCpr7967() {
        val card = Reports.routeCards(report(memoCols, row, 1)!!).single()
        assertEquals(572L, card.memos)
        assertEquals("79.67", TeamReports.cprText(card.successfulCalls, card.targetOutlets, UiLocale.EN))
        assertEquals(mapOf("cigarette" to 572L, "bidi" to 0L, "match" to 4L, "lighter" to 7L), card.categoryMemos)
    }
}
