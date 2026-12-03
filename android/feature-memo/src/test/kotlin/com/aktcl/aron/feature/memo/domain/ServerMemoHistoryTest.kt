package com.aktcl.aron.feature.memo.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-SR-DAYFLOW-17 (vendor row 18): the `/v1/memos` page read into Sale History for a date older than the phone's window. */
class ServerMemoHistoryTest {
    private fun memo(uuid: String, no: String, status: String, date: String = "2026-10-01", lineQty: Int = 3) = """
        {"memo_client_uuid":"$uuid","memo_no":"$no","business_date":"$date","outlet_id":7,"outlet_name":"X","route_id":1,"user_id":2,"status":"$status",
         "totals":{"gross_mtk":60000,"offer_discount_mtk":0,"drp_discount_mtk":0,"qc_deduction_mtk":0,"round_adj_mtk":0,"net_mtk":60000,"paid_mtk":10000,"due_mtk":50000},
         "lines":[{"memo_client_uuid":"$uuid","line_no":1,"sku_id":105,"line_kind":"sale","qty_entered":$lineQty,"unit_entered":"pack","pack_factor":20,"qty_base":${lineQty * 20},
                   "price_type":"retail","price_valid_from":"2026-09-01","base_price_mtk":1000,"price_per_qty":1,"gross_mtk":60000,"offer_id":null}],
         "discounts":[],"print_count":1,"entry_source":"app","future_field":1}"""

    @Test fun onlyActiveMemosAreSalesAndTheEntryUnitSurvives() {
        val body = """{"items":[${memo("a1","SR1-1","active")},${memo("a2","SR1-2","superseded")},${memo("a3","SR1-3","void")}],"next_cursor":null}"""
        val h = SaleHistoryBuilder.build(ServerMemoHistory.parse(body), 7, fromServer = true)
        assertTrue(h.fromServer)
        val d = h.days.single()
        assertEquals("2026-10-01", d.businessDate)
        val row = d.skuRows.single()
        assertEquals(105L, row.skuId); assertEquals(3L, row.qtyEntered); assertEquals("pack", row.unitEntered); assertEquals(60L, row.qtyBase); assertEquals(60000L, row.valueMtk)
        assertEquals(60000L, h.footerMtk)
    }

    @Test fun aBrokenMemoIsDroppedWholeNeverGuessed() {
        val broken = """{"memo_client_uuid":"b","memo_no":"n","business_date":"2026-10-01","outlet_id":7,"status":"active","totals":{"gross_mtk":1},"lines":[]}"""
        assertEquals(1, ServerMemoHistory.parse("""{"items":[$broken,${memo("a1","SR1-1","active")}],"next_cursor":null}""").size)
    }

    @Test fun noBodyOrNoJsonIsNothing() {
        assertEquals(emptyList<StoredMemo>(), ServerMemoHistory.parse(null)); assertEquals(emptyList<StoredMemo>(), ServerMemoHistory.parse("nope")); assertEquals(emptyList<StoredMemo>(), ServerMemoHistory.parse("{}"))
    }
}
