package com.aktcl.aron.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.aktcl.aron.core.common.ParallelRunMode

/**
 * The briefing card of parallel-run mode (D-152, G-field-12): while `cfg.flag.parallel_run_mode` is not `off` the Home screen tells the rep
 * that this phone is in the parallel run and which memo the retailer keeps (the one of the other app). Null for `off`: nothing is shown.
 * One text for the SR and AMO Home so the two apps never word it differently.
 */
@Composable
fun parallelRunNoticeText(mode: ParallelRunMode): String? = when (mode) {
    ParallelRunMode.OFF -> null
    ParallelRunMode.CAPTURE_ONLY -> stringResource(R.string.hm_parallel_capture_only)
    ParallelRunMode.PRINT_TEST_WATERMARK -> stringResource(R.string.hm_parallel_test_print)
}
