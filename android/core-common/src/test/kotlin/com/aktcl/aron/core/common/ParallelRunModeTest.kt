package com.aktcl.aron.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelRunModeTest {
    @Test fun theThreeRegistryValuesAreRead_asStoredJsonText() {
        assertEquals(ParallelRunMode.OFF, ParallelRunMode.parse("\"off\""))
        assertEquals(ParallelRunMode.CAPTURE_ONLY, ParallelRunMode.parse("\"capture_only\""))
        assertEquals(ParallelRunMode.PRINT_TEST_WATERMARK, ParallelRunMode.parse("\"print_test_watermark\""))
    }

    @Test fun quotesSpacesAndCaseAreTolerated() {
        assertEquals(ParallelRunMode.CAPTURE_ONLY, ParallelRunMode.parse("  capture_only "))
        assertEquals(ParallelRunMode.PRINT_TEST_WATERMARK, ParallelRunMode.parse(" \"Print_Test_Watermark\" "))
    }

    @Test fun anAbsentKeyIsTheRegistryDefault_whateverWasBefore() {
        assertEquals(ParallelRunMode.OFF, ParallelRunMode.parse(null))
        assertEquals(ParallelRunMode.OFF, ParallelRunMode.parse(null, previous = ParallelRunMode.CAPTURE_ONLY))
    }

    @Test fun aTextThatIsNotAValueKeepsTheLastGoodValue() {
        assertEquals(ParallelRunMode.OFF, ParallelRunMode.parse("on"))
        assertEquals(ParallelRunMode.PRINT_TEST_WATERMARK, ParallelRunMode.parse("true", previous = ParallelRunMode.PRINT_TEST_WATERMARK))
        assertEquals(ParallelRunMode.CAPTURE_ONLY, ParallelRunMode.parse("", previous = ParallelRunMode.CAPTURE_ONLY))
    }

    @Test fun onlyOffIsNotParallel() {
        assertFalse(ParallelRunMode.OFF.isParallel)
        assertTrue(ParallelRunMode.CAPTURE_ONLY.isParallel && ParallelRunMode.PRINT_TEST_WATERMARK.isParallel)
        assertEquals("cfg.flag.parallel_run_mode", ParallelRunMode.KEY)
    }
}
