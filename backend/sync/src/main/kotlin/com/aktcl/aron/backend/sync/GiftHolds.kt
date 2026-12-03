package com.aktcl.aron.backend.sync

import com.aktcl.aron.contract.RecordOutcomeCode

/**
 * THE ONE TABLE (C-R2, D-LOY-API-24): which check of a `gift_choice` or `gift_photo` handler a reviewer's accept waives, per hold code.
 *
 * A record reaches the review queue under a code ([RecordOutcomeCode] with status quarantined). When a reviewer accepts it, the record is processed again with
 * `IngestRecord.released` = that code, and EXACTLY the check that produced the code is waived; every other check is judged as for any record. The generic stages of the ingest
 * (business-date window, device enrolment and integrity, content duplicate, day lock) hold a record before a handler runs and have no handler check behind them: they waive nothing here.
 *
 * | hold code                                | waives (handler check)                                                                                     |
 * |------------------------------------------|------------------------------------------------------------------------------------------------------------|
 * | scope_out_of_reach                       | [Check.REACH] only: the outlet is in the uploader's reach (C-R3: it never waives the role check)               |
 * | no_assignment_on_date                    | [Check.REACH]: the outlet is in the uploader's reach ON THE RECORD'S DATE (a cover day, a re-assigned route)  |
 * | programme_inactive                       | the EARLIEST failing of [Check.PROGRAMME] (the gift's programme is an active Astha programme) and             |
 * |                                          | [Check.ENROLMENT] (the outlet is enrolled on the date), never both: [firstProgrammeCheck]                      |
 * | business_date_out_of_window, device_not_enrolled, device_integrity_failed, content_duplicate, after_final_submit, anything else | nothing                                             |
 *
 * The role check (cfg.astha.gift_choice_roles) is a FINAL refusal of the handler (schema_invalid), never a hold, so no reviewer's accept reaches it. The kind, status, tier,
 * open quarter and lock checks are never waived by any code. One hold code waives one check: a record failing two checks stays refused after an accept for either of them.
 */
object GiftHolds {
    enum class Check { REACH, PROGRAMME, ENROLMENT, ELIGIBILITY }

    /** The table. A code not in it waives nothing. */
    val WAIVES: Map<RecordOutcomeCode, Set<Check>> = mapOf(
        RecordOutcomeCode.SCOPE_OUT_OF_REACH to setOf(Check.REACH),
        RecordOutcomeCode.NO_ASSIGNMENT_ON_DATE to setOf(Check.REACH),
        RecordOutcomeCode.PROGRAMME_INACTIVE to setOf(Check.PROGRAMME, Check.ENROLMENT, Check.ELIGIBILITY),
    )

    /** True when the accept of [released] waives [check]. PROGRAMME_INACTIVE covers two checks: use [firstProgrammeCheck] to apply it to one. */
    fun waives(released: RecordOutcomeCode?, check: Check): Boolean = released != null && check in (WAIVES[released] ?: emptySet())

    /**
     * For a PROGRAMME_INACTIVE accept: the one check that is waived, the earliest of PROGRAMME, ENROLMENT, ELIGIBILITY that fails now (the status check runs first). Null = none fails or the code is another.
     * ELIGIBILITY (D-MONEY-04, the vendor's "100 percent volume and memo for the quarter" rule) is held under this same code, its detail starts `not_eligible`.
     */
    fun firstProgrammeCheck(released: RecordOutcomeCode?, programmeFails: Boolean, enrolmentFails: Boolean, eligibilityFails: Boolean = false): Check? = when {
        released != RecordOutcomeCode.PROGRAMME_INACTIVE -> null
        programmeFails -> Check.PROGRAMME
        enrolmentFails -> Check.ENROLMENT
        eligibilityFails -> Check.ELIGIBILITY
        else -> null
    }
}
