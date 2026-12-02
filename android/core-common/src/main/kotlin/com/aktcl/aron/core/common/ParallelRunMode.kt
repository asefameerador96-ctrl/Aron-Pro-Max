package com.aktcl.aron.core.common

/**
 * `cfg.flag.parallel_run_mode` (D-152, D-CUT-PARALLEL-01; docs/19 s3.2.5; the server side is `sync/ParallelRun.kt`), as the phone reads it
 * from the config the bundle delivered. The phone never decides the mode: it follows the last delivered value, so a phone that is offline
 * keeps the mode it had.
 * - [OFF]: nothing changes (the registry default).
 * - [CAPTURE_ONLY]: the app captures as usual, nothing customer-facing prints.
 * - [PRINT_TEST_WATERMARK]: customer-facing papers print as a test paper ("পরীক্ষামূলক - এটি রসিদ নয়"), without the previous-due line.
 * In both parallel modes the Home screen carries the briefing card (G-field-12): the retailer keeps the memo of the other app.
 */
enum class ParallelRunMode {
    OFF, CAPTURE_ONLY, PRINT_TEST_WATERMARK;

    val isParallel: Boolean get() = this != OFF

    companion object {
        const val KEY = "cfg.flag.parallel_run_mode"

        /**
         * The mode of a stored config text (a JSON string, quotes and case are tolerated). A key that is absent ([raw] null) is the registry
         * default [OFF]; a text that is not one of the three values keeps [previous] (the last good value), never a guess.
         */
        fun parse(raw: String?, previous: ParallelRunMode = OFF): ParallelRunMode {
            if (raw == null) return OFF
            return when (raw.trim().trim('"').trim().lowercase()) {
                "off" -> OFF
                "capture_only" -> CAPTURE_ONLY
                "print_test_watermark" -> PRINT_TEST_WATERMARK
                else -> previous
            }
        }
    }
}
