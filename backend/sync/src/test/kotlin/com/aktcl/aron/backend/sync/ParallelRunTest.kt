package com.aktcl.aron.backend.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** D-CUT-PARALLEL-01 (D-152): the mode words, without a database. The end-to-end behaviour is ParallelRunIngestTest in backend:app. */
class ParallelRunTest {
    @Test
    fun onlyCaptureOnlyAndPrintTestWatermarkAreParallel() {
        assertTrue(ParallelRun.isParallel(ParallelRun.CAPTURE_ONLY))
        assertTrue(ParallelRun.isParallel(ParallelRun.PRINT_TEST_WATERMARK))
        assertFalse(ParallelRun.isParallel(ParallelRun.OFF))
    }

    @Test
    fun anUnknownWordOrNoValueIsNormalSelling() {
        assertFalse(ParallelRun.isParallel(null))
        assertFalse(ParallelRun.isParallel(""))
        assertFalse(ParallelRun.isParallel("Capture_Only"), "the registry bounds the words; a near miss is not a mode")
        assertFalse(ParallelRun.isParallel("true"))
    }

    @Test
    fun theThreeSpecifiedWordsAreTheWholeSet() {
        assertEquals(setOf("off", "capture_only", "print_test_watermark"), ParallelRun.MODES)
        assertEquals(setOf("due_collection"), ParallelRun.MARKED_TYPES)
        assertEquals("cfg.flag.parallel_run_mode", ParallelRun.KEY)
    }
}
