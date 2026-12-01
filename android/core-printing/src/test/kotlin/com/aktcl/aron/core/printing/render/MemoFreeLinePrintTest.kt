package com.aktcl.aron.core.printing.render

import com.aktcl.aron.core.printing.doc.DocumentBuilder
import com.aktcl.aron.core.printing.doc.MemoPrint
import com.aktcl.aron.core.printing.doc.MemoPrintDiscount
import com.aktcl.aron.core.printing.doc.MemoPrintLine
import com.aktcl.aron.core.printing.template.DigitStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** D-OWNER-PROMO-01: the printed memo marks a free-goods line with the word `free` (Bangla and English), prints its value (the offer row offsets it) and changes no total. */
class MemoFreeLinePrintTest {
    private val memo = MemoPrint(
        kind = "offer_memo", memoNo = "sr001-261007-0042", committedAtEpochMs = 1_790_000_000_000L, outlet = "Rahim Stores", sr = "Karim", route = "R-17",
        lines = listOf(
            MemoPrintLine("Sheikh 20s", 45, 360_000, "cigarette", qtyEntered = 45, unit = "stick", baseUnit = "stick"),
            MemoPrintLine("Sheikh 20s", 4, 32_000, "cigarette", qtyEntered = 4, unit = "stick", baseUnit = "stick", free = true),
        ),
        discounts = listOf(MemoPrintDiscount("Sheikh 20s", 4, 32_000, 4, "stick")),
        grossMtk = 392_000, offerDiscountMtk = 32_000, drpDiscountMtk = 0, qcDeductionMtk = 0, roundAdjMtk = 0, netMtk = 360_000, paidMtk = 360_000, dueMtk = 0, isCredit = false,
    )

    private fun words(key: String) = if (key == "free") "(free)" else ""
    private fun wordsBn(key: String) = if (key == "free") "(বিনামূল্যে)" else ""

    @Test fun theFreeLineIsMarkedInEnglishAndBangla() {
        val en = DocumentBuilder(DigitStyle.LATIN) { words(it) }.memo(memo).tables.getValue("lines")
        assertEquals(listOf("Sheikh 20s", "Sheikh 20s (free)"), en.map { it.getValue("sku") })
        val bn = DocumentBuilder(DigitStyle.BENGALI) { wordsBn(it) }.memo(memo).tables.getValue("lines")
        assertEquals(listOf("Sheikh 20s", "Sheikh 20s (বিনামূল্যে)"), bn.map { it.getValue("sku") })
    }

    @Test fun theMarkNeverChangesATotalOrTheDiscountTable() {
        val plain = DocumentBuilder(DigitStyle.LATIN).memo(memo.copy(lines = memo.lines.map { it.copy(free = false) }))
        val marked = DocumentBuilder(DigitStyle.LATIN) { words(it) }.memo(memo)
        assertEquals(plain.fields, marked.fields)
        assertEquals(plain.tables.getValue("discounts"), marked.tables.getValue("discounts"))
        assertEquals(plain.tables.getValue("line_total"), marked.tables.getValue("line_total"))
        assertEquals(plain.tables.getValue("lines").map { it.getValue("value") }, marked.tables.getValue("lines").map { it.getValue("value") })
        assertEquals("360.00", marked.fields.getValue("grand_total"))
    }

    @Test fun anOlderTemplateWithoutTheWordPrintsThePlainSku() {
        val lines = DocumentBuilder(DigitStyle.LATIN).memo(memo).tables.getValue("lines")
        assertEquals(listOf("Sheikh 20s", "Sheikh 20s"), lines.map { it.getValue("sku") }, "no word known: the SKU as before, trimmed")
    }
}
