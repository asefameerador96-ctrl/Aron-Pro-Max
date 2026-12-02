package com.aktcl.aron.core.printing.flow

import com.aktcl.aron.core.common.ParallelRunMode
import com.aktcl.aron.core.printing.Fixtures
import com.aktcl.aron.core.printing.ParallelTestPaper
import com.aktcl.aron.core.printing.bt.PrinterManager
import com.aktcl.aron.core.printing.bt.SavedPrinter
import com.aktcl.aron.core.printing.bt.SavedPrinterStore
import com.aktcl.aron.core.printing.bt.SimPrinter
import com.aktcl.aron.core.printing.raster.MonoBitmap
import com.aktcl.aron.core.printing.render.PrintLogo
import com.aktcl.aron.core.printing.render.TicketRenderer
import com.aktcl.aron.core.printing.template.EmbeddedTemplates
import com.aktcl.aron.core.printing.template.PrintTemplate
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-152 / D-CUT-PARALLEL-01, phone side. While `cfg.flag.parallel_run_mode` is `off` the paper is the paper of today (same dots, same bytes
 * on the wire); `print_test_watermark` prints the Bangla test band above and below a memo, cancel slip or due receipt and drops the
 * previous-due line; `capture_only` prints no memo and asks no print question. The bytes are what the simulated MP-58N received.
 */
class ParallelRunPrintTest {
    private class Store(var p: SavedPrinter?) : SavedPrinterStore {
        override fun load() = p
        override fun save(printer: SavedPrinter?) { p = printer }
        override fun rememberedLogo(address: String): Boolean? = null
    }

    private class Env(val sim: SimPrinter, val printing: MemoPrinting, val ledger: PrintFlowTest.MemLedger, val mode: () -> ParallelRunMode)

    private fun TestScope.env(modeNow: () -> ParallelRunMode): Env {
        val sim = SimPrinter({ testScheduler.currentTime })
        val pm = PrinterManager(sim.factory(), Store(SavedPrinter("00:11:22:33:44:55", "MP-58N")), backgroundScope, nowMs = { testScheduler.currentTime })
        val ledger = PrintFlowTest.MemLedger()
        val printing = MemoPrinting(
            pm, { Fixtures.renderer(parallel = { modeNow() == ParallelRunMode.PRINT_TEST_WATERMARK }) }, ledger, { java.util.UUID.randomUUID().toString() }, { testScheduler.currentTime },
            confirmAfterPrint = { false }, parallelMode = modeNow, renderContext = kotlin.coroutines.EmptyCoroutineContext,
        )
        return Env(sim, printing, ledger, modeNow)
    }

    private fun rows(b: MonoBitmap): List<ByteArray> {
        var h = b.height
        while (h > 0 && (0 until b.bytesPerRow).all { b.data[(h - 1) * b.bytesPerRow + it].toInt() == 0 }) h--
        return (0 until h).map { b.data.copyOfRange(it * b.bytesPerRow, (it + 1) * b.bytesPerRow) }
    }

    private fun assertRows(want: List<ByteArray>, got: List<ByteArray>) {
        assertEquals("row count", want.size, got.size)
        want.indices.forEach { assertArrayEquals("row $it", want[it], got[it]) }
    }

    private val memoUuid = "11111111-1111-4111-8111-111111111111"
    private val plain = Fixtures.renderer()
    private fun watermarked() = Fixtures.renderer(parallel = { true })

    // ---- off: nothing changes

    @Test fun off_everyPaperIsTheSameDotsAsTheRendererOfToday() {
        val off = Fixtures.renderer(parallel = { false })
        for (kind in listOf("cash_memo", "credit_memo", "offer_memo", "drp_memo", "zero_memo", "edited_memo")) {
            val m = Fixtures.seededSale.copy(kind = kind)
            assertArrayEquals(kind, plain.memo(m).bitmap.data, off.memo(m).bitmap.data)
        }
        assertArrayEquals(plain.stockSlip(Fixtures.stockSlip).bitmap.data, off.stockSlip(Fixtures.stockSlip).bitmap.data)
        assertArrayEquals(plain.daySummary(Fixtures.daySummary).bitmap.data, off.daySummary(Fixtures.daySummary).bitmap.data)
        assertArrayEquals(plain.voidSlip(Fixtures.voidSlip).bitmap.data, off.voidSlip(Fixtures.voidSlip).bitmap.data)
        assertArrayEquals(plain.dueReceipt(Fixtures.dueReceipt).bitmap.data, off.dueReceipt(Fixtures.dueReceipt).bitmap.data)
        assertEquals(plain.memo(Fixtures.seededSale).templateVersion, off.memo(Fixtures.seededSale).templateVersion)
    }

    @Test fun off_theBytesOnTheWireAreTheMemoOfToday_andTheQuestionsAreTheSame() = runTest {
        val e = env { ParallelRunMode.OFF }
        assertEquals(PrintAttempt.Done, e.printing.printMemo(memoUuid, Fixtures.seededSale))
        assertRows(rows(PrintLogo.onTop(plain.memo(Fixtures.seededSale).bitmap)), e.sim.sessions.flatten())
        assertFalse(e.printing.memoPrintStopped)
        // the flow asks "save?", then "print?", exactly as before
        val flow = SaveAndPrint({ CommittedMemo("22222222-2222-4222-8222-222222222222", Fixtures.seededSale) }, e.printing)
        flow.onPrintTapped(); flow.onSaveAnswer(true)
        assertEquals(SaveAndPrint.Step.AskPrint, flow.step.value)
    }

    @Test fun off_theEmbeddedTemplatesAreUntouched() {
        // the band is added by the renderer only in test mode: the template files carry no parallel words
        for (kind in EmbeddedTemplates.KINDS) assertFalse(kind, EmbeddedTemplates.forKind(kind).contains("parallel"))
    }

    // ---- print_test_watermark

    @Test fun watermark_theBandIsTheTopAndBottomRowsOfTheMemo_inBangla() {
        val band = PrintTemplate.parse("""{ "schema": 1, "size": 22, "digits": "latin", "blocks": [
            { "type": "text", "value": "{@print_parallel_test}", "align": "center", "bold": true, "size": 26 },
            { "type": "text", "value": "{@print_parallel_test_en}", "align": "center", "bold": true, "size": 20 },
            { "type": "rule", "style": "solid" } ] }""")
        val r = TicketRenderer(Fixtures.fonts)
        val bandRows = rows(r.render(band, com.aktcl.aron.core.printing.render.PrintDocument(emptyMap())) { Fixtures.bn[it].orEmpty() })
        assertEquals("পরীক্ষামূলক - এটি রসিদ নয়", Fixtures.bn["print_parallel_test"])
        val paper = rows(watermarked().memo(Fixtures.seededSale).bitmap)
        assertRows(bandRows, paper.take(bandRows.size))
        // and the same band closes the paper (the tear-off margin is white and trimmed)
        assertRows(bandRows, paper.takeLast(bandRows.size))
        // between the two bands is the memo of today, ink for ink (the blank gaps between strips are the only difference)
        val body = rows(plain.memo(Fixtures.seededSale).bitmap)
        fun inked(l: List<ByteArray>) = l.filter { r -> r.any { it.toInt() != 0 } }
        assertTrue(paper.size >= body.size + 2 * bandRows.size)
        assertRows(inked(body), inked(paper.subList(bandRows.size, paper.size - bandRows.size)))
    }

    @Test fun watermark_everyRetailerPaperCarriesItAndTheSrOwnPapersDoNot() {
        val w = watermarked()
        for (kind in listOf("cash_memo", "credit_memo", "offer_memo", "drp_memo", "zero_memo", "edited_memo")) {
            val m = Fixtures.seededSale.copy(kind = kind)
            assertNotEquals(kind, plain.memo(m).bitmap.height, w.memo(m).bitmap.height)
        }
        assertNotEquals(plain.voidSlip(Fixtures.voidSlip).bitmap.height, w.voidSlip(Fixtures.voidSlip).bitmap.height)
        assertNotEquals(plain.dueReceipt(Fixtures.dueReceipt).bitmap.height, w.dueReceipt(Fixtures.dueReceipt).bitmap.height)
        assertArrayEquals(plain.stockSlip(Fixtures.stockSlip).bitmap.data, w.stockSlip(Fixtures.stockSlip).bitmap.data)
        assertArrayEquals(plain.daySummary(Fixtures.daySummary).bitmap.data, w.daySummary(Fixtures.daySummary).bitmap.data)
    }

    @Test fun watermark_noPreviousDueLine_onTheDueReceipt_evenFromABundleTemplate() {
        // the paper does not depend on the previous due at all in test mode (and does in normal mode)
        val a = Fixtures.dueReceipt
        val b = a.copy(dueBeforeMtk = 99_999_900)
        assertFalse(plain.dueReceipt(a).bitmap.data.contentEquals(plain.dueReceipt(b).bitmap.data))
        assertArrayEquals(watermarked().dueReceipt(a).bitmap.data, watermarked().dueReceipt(b).bitmap.data)
        // a template from the bundle that predates the mode, with its own previous-due line, is filtered the same way
        val json = """{ "schema": 1, "size": 22, "digits": "latin", "blocks": [
            { "type": "text", "value": "{@print_memo_no}: {memo_no}" },
            { "type": "if", "when": "credit", "blocks": [ { "type": "pair", "left": "{@print_due_before}", "right": "{due_before}" } ] } ] }"""
        fun hasPreviousDue(bs: List<PrintTemplate.Block>): Boolean = bs.any {
            when (it) { is PrintTemplate.Block.Pair -> "due_before" in it.left + it.right; is PrintTemplate.Block.If -> hasPreviousDue(it.blocks); else -> false }
        }
        val own = PrintTemplate.parse(json)
        assertTrue(hasPreviousDue(own.blocks))
        assertFalse(hasPreviousDue(ParallelTestPaper.wrap(own).blocks))
    }

    @Test fun watermark_theBytesOnTheWireAreTheWatermarkedPaper_forMemoAndReprint() = runTest {
        val e = env { ParallelRunMode.PRINT_TEST_WATERMARK }
        assertEquals(PrintAttempt.Done, e.printing.printMemo(memoUuid, Fixtures.seededSale))
        val first = e.sim.sessions.flatten()
        assertRows(rows(PrintLogo.onTop(watermarked().memo(Fixtures.seededSale).bitmap)), first)
        // the first print is the original; the reprint carries the duplicate marker AND the test band
        assertEquals(PrintAttempt.Done, e.printing.printMemo(memoUuid, Fixtures.seededSale))
        val second = e.sim.sessions.flatten().drop(first.size)
        assertRows(rows(PrintLogo.onTop(watermarked().memo(Fixtures.seededSale.copy(reprintNo = 1)).bitmap)), second)
        assertTrue(e.printing.memoPrintStopped.not())
    }

    // ---- capture_only

    @Test fun captureOnly_noMemoPrintsAndNothingIsAsked() = runTest {
        val e = env { ParallelRunMode.CAPTURE_ONLY }
        assertTrue(e.printing.memoPrintStopped)
        assertEquals(PrintAttempt.ParallelCaptureOnly, e.printing.printMemo(memoUuid, Fixtures.seededSale))
        assertTrue("nothing reached the printer", e.sim.sessions.isEmpty() || e.sim.sessions.flatten().isEmpty())
        assertTrue("nothing recorded: the memo stays unprinted and reprintable later", e.ledger.pending().isEmpty() && e.ledger.history(memoUuid).isEmpty())
        var commits = 0
        val flow = SaveAndPrint({ commits++; CommittedMemo("22222222-2222-4222-8222-222222222222", Fixtures.seededSale) }, e.printing)
        flow.onPrintTapped(); flow.onSaveAnswer(true)
        assertEquals("the sale is saved", 1, commits)
        assertEquals("no print question", SaveAndPrint.Step.Done(printed = false), flow.step.value)
        assertTrue(e.sim.sessions.flatten().isEmpty())
    }

    @Test fun captureOnly_theSrOwnStockSlipStillPrints() = runTest {
        val e = env { ParallelRunMode.CAPTURE_ONLY }
        assertEquals(PrintAttempt.Done, e.printing.printStockSlip("33333333-3333-4333-8333-333333333333", Fixtures.stockSlip))
        assertRows(rows(PrintLogo.onTop(plain.stockSlip(Fixtures.stockSlip).bitmap)), e.sim.sessions.flatten())
    }

    // ---- the mode follows the delivered value while the phone runs

    @Test fun theModeFollowsTheLastDeliveredValue() = runTest {
        var mode = ParallelRunMode.OFF
        val e = env { mode }
        assertEquals(PrintAttempt.Done, e.printing.printMemo(memoUuid, Fixtures.seededSale))
        mode = ParallelRunMode.CAPTURE_ONLY
        assertEquals(PrintAttempt.ParallelCaptureOnly, e.printing.printMemo(memoUuid, Fixtures.seededSale))
        mode = ParallelRunMode.OFF
        assertEquals(PrintAttempt.Done, e.printing.printMemo(memoUuid, Fixtures.seededSale))
    }
}
