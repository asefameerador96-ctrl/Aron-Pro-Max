package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.AsthaQuarter
import com.aktcl.aron.backend.platform.IngestRecord
import com.aktcl.aron.backend.platform.RecordHandler
import com.aktcl.aron.backend.platform.RecordRefusal
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.ServerConfig
import com.aktcl.aron.contract.RecordOutcomeCode
import com.aktcl.aron.rules.AsthaEligibility
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.jdbi.v3.core.Handle
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * The ingest side of the `gift_choice` record (contract 1.15.0, SRM-B-66; lane portal-loyalty-api, push C, D-LOY-API-19). The generic writer stores the choice in `app.gift_choice`
 * (idempotent by client_uuid); this handler judges it first and keeps `app.gift_assignment` (one row per programme, quarter and outlet) in step:
 *  - who: the roles of `cfg.astha.gift_choice_roles` (default SR and TSO), for an outlet in the uploader's reach (the rule ingest applies to an outlet) - else `scope_out_of_reach`;
 *  - what: an active gift of an active Astha programme (else `unknown_gift` / `programme_inactive`), for an outlet with an active enrolment on the business date, and a gift that is
 *    for the outlet's tier (`gift.tier_codes`, empty = every tier) - else `gift_not_for_tier`;
 *  - eligibility (D-MONEY-04, the vendor's rule): an outlet below 100 percent volume (each brand from 2026-Q4) or memo achievement for the quarter on the SERVER's figures is HELD
 *    (`programme_inactive`, detail `not_eligible`), a reviewer can accept; no target to judge, no judgement;
 *  - the lock: once the hand-over photo locked the assignment (`locked_at`), a choice is refused `gift_locked` (a reason the phone shows, never a silent drop);
 *  - last writer wins by `captured_at` until then: an older choice that arrives after a newer one changes nothing (out-of-order safe), and a replay is a duplicate before this runs.
 */
class GiftChoiceRecords(private val reach: ReachResolver, private val config: ServerConfig) : RecordHandler {
    override val types = setOf("gift_choice")

    private class Target(val programmeId: Long, val routeId: Long, val tier: String?)

    private fun roles(): Set<String> = runCatching {
        (config.value("cfg.astha.gift_choice_roles") as JsonArray).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
    }.getOrDefault(setOf("TSO"))   // a malformed list fails closed to the narrowest default

    /**
     * The verdict on one choice. A reviewer's accept ([IngestRecord.released]) waives exactly the check that held the record, by the one table [GiftHolds]: the open quarter,
     * the gift, the tier and the lock are still judged, in check() and again in afterStored(), so an accepted choice takes effect and can never get around a refusal that is final.
     */
    private fun judge(h: Handle, rec: IngestRecord): Pair<RecordRefusal?, Target?> {
        val waived = rec.released
        val outletId = rec.payload["outlet_id"]?.let { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() } ?: return RecordRefusal(RecordOutcomeCode.UNKNOWN_OUTLET, "outlet_id") to null
        val giftId = rec.payload["gift_id"]?.let { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() } ?: return RecordRefusal(RecordOutcomeCode.UNKNOWN_GIFT, "gift_id") to null
        val quarter = (rec.payload["quarter"] as? JsonPrimitive)?.contentOrNull ?: return RecordRefusal(RecordOutcomeCode.SCHEMA_INVALID, "quarter") to null
        // C-R3: a role outside cfg.astha.gift_choice_roles is a FINAL refusal; no hold code waives it (a reach accept must not release it)
        if (rec.role.name !in roles()) return RecordRefusal(RecordOutcomeCode.SCHEMA_INVALID, "role_not_allowed: this role does not choose Astha gifts (cfg.astha.gift_choice_roles)") to null
        val startMonth = runCatching { (config.value("cfg.astha.quarter_start_month") as JsonPrimitive).intOrNull }.getOrNull() ?: 1
        if (AsthaQuarter.parse(quarter, startMonth) == null) return RecordRefusal(RecordOutcomeCode.SCHEMA_INVALID, "quarter $quarter") to null
        // Only the open quarter on the record's Dhaka business date can be chosen for (final and kept in sync_rejected): a stale or future label would otherwise make a lock-free assignment nobody reads.
        val open = AsthaQuarter.of(rec.businessDate, startMonth).label
        if (quarter != open) return RecordRefusal(RecordOutcomeCode.SCHEMA_INVALID, "quarter $quarter is not the open quarter $open on ${rec.businessDate}") to null
        val outlet = h.createQuery("SELECT route_id, zone_id FROM app.outlet WHERE id = :o AND status = 'active'").bind("o", outletId)
            .map { rs, _ -> (rs.getObject("route_id") as Number?)?.toLong() to rs.getLong("zone_id") }.findOne().orElse(null) ?: return RecordRefusal(RecordOutcomeCode.UNKNOWN_OUTLET, "outlet $outletId") to null
        val routeId = outlet.first ?: return RecordRefusal(RecordOutcomeCode.UNKNOWN_OUTLET, "outlet $outletId has no route") to null
        val r = reach.reach(rec.userId, rec.role, 0, rec.businessDate)
        val inReach = if (r.ownRecordsOnly) routeId in r.routeIds else r.coversZone(outlet.second) || routeId in r.routeIds
        if (!inReach && !GiftHolds.waives(waived, GiftHolds.Check.REACH)) return RecordRefusal(RecordOutcomeCode.SCOPE_OUT_OF_REACH, "outlet $outletId outside the uploader's reach") to null
        val gift = h.createQuery(
            "SELECT g.programme_id, g.tier_codes, p.status AS pstatus, p.kind FROM app.gift g JOIN app.programme p ON p.id = g.programme_id WHERE g.id = :g AND g.status = 'active'",
        ).bind("g", giftId).map { rs, _ -> arrayOf<Any?>(rs.getLong("programme_id"), (rs.getArray("tier_codes").array as Array<*>).map { it.toString() }, rs.getString("pstatus"), rs.getString("kind")) }.findOne().orElse(null)
            ?: return RecordRefusal(RecordOutcomeCode.UNKNOWN_GIFT, "gift $giftId") to null
        val programmeId = gift[0] as Long
        @Suppress("UNCHECKED_CAST") val tiers = gift[1] as List<String>
        // A PROGRAMME_INACTIVE accept waives ONE check (GiftHolds.firstProgrammeCheck): the status/kind check when it fails, else the enrolment check - never both.
        val programmeFails = gift[2] != "active" || gift[3] != "astha"
        val tier = h.createQuery(
            "SELECT tier_code FROM app.programme_enrolment WHERE programme_id = :p AND outlet_id = :o AND valid_from <= :d AND (valid_to IS NULL OR valid_to > :d) ORDER BY valid_from DESC LIMIT 1",
        ).bind("p", programmeId).bind("o", outletId).bind("d", rec.businessDate).map { rs, _ -> rs.getString(1) ?: "" }.findOne().orElse(null)
        // D-MONEY-04 (vendor rule): the outlet's quarter figures decide "eligible so far". NOT_YET is a HOLD for a reviewer (the phone's figures may be stale offline), never a silent drop and never a final
        // refusal; no target to judge (UNKNOWN) lets the choice through as before. Judged last of the hold checks and waived by the same accept as the programme checks (GiftHolds).
        val notEligible = tier != null && !programmeFails && AsthaEligibilityRead.verdict(h, routeId, outletId, quarter, startMonth) == AsthaEligibility.Verdict.NOT_YET
        val waivedProgramme = GiftHolds.firstProgrammeCheck(waived, programmeFails, tier == null, notEligible)
        if (programmeFails && waivedProgramme != GiftHolds.Check.PROGRAMME) return RecordRefusal(RecordOutcomeCode.PROGRAMME_INACTIVE, "gift $giftId is not of an active Astha programme") to null
        if (tier == null && waivedProgramme != GiftHolds.Check.ENROLMENT) return RecordRefusal(RecordOutcomeCode.PROGRAMME_INACTIVE, "outlet $outletId is not enrolled in the programme") to null
        // A reviewer who accepted an outlet without an enrolment has no tier to judge the gift against (tier null).
        if (tier != null && tiers.isNotEmpty() && tier !in tiers) return RecordRefusal(RecordOutcomeCode.GIFT_NOT_FOR_TIER, "gift $giftId is not for tier '$tier'") to null
        if (notEligible && waivedProgramme != GiftHolds.Check.ELIGIBILITY) return RecordRefusal(RecordOutcomeCode.PROGRAMME_INACTIVE, "not_eligible: outlet $outletId has not reached 100 percent volume and memo for $quarter (held for review)") to null
        // FOR UPDATE: the hand-over photo's lock UPDATE of this row waits for this transaction, so the lock cannot close between check() and afterStored() (both run in the record's transaction).
        val locked = h.createQuery("SELECT locked_at IS NOT NULL FROM app.gift_assignment WHERE programme_id = :p AND quarter = :q AND outlet_id = :o FOR UPDATE")
            .bind("p", programmeId).bind("q", quarter).bind("o", outletId).mapTo(Boolean::class.java).findOne().orElse(false)
        if (locked) return RecordRefusal(RecordOutcomeCode.GIFT_LOCKED, "the outlet's gift for $quarter is locked by its hand-over photo") to null
        return null to Target(programmeId, routeId, tier?.ifEmpty { null })
    }

    override val judgesWaiver = true

    override fun check(h: Handle, rec: IngestRecord): RecordRefusal? = judge(h, rec).first

    override fun afterStored(h: Handle, rec: IngestRecord, serverId: Long?) {
        val (refusal, target) = judge(h, rec)
        // check() already passed in this transaction (with the reviewer's waiver), so a refusal here means the world moved between the two (a programme or gift edit committed in between):
        // storing the choice and acking it accepted without applying it would be silent, so the record rolls back (acked server_error, retryable) and its resend is judged afresh by check() and
        // gets the final answer (gift_locked included) - deterministic, and the phone always learns. The photo lock itself cannot close here: judge() holds the assignment row FOR UPDATE.
        if (refusal != null || target == null) throw IllegalStateException("gift_choice ${rec.clientUuid} no longer passes its checks (${refusal?.code?.wire}); rolled back for a re-judged resend")
        val at = OffsetDateTime.ofInstant(java.time.Instant.parse((rec.envelope["captured_at"] as JsonPrimitive).content), ZoneOffset.UTC)
        h.createUpdate(
            """
            INSERT INTO app.gift_assignment (programme_id, quarter, outlet_id, route_id, gift_id, tier_code, chosen_by_user_id, chosen_at)
            VALUES (:p, :q, :o, :r, :g, :t, :u, :at)
            ON CONFLICT (programme_id, quarter, outlet_id) DO UPDATE
               SET gift_id = EXCLUDED.gift_id, tier_code = EXCLUDED.tier_code, route_id = EXCLUDED.route_id, chosen_by_user_id = EXCLUDED.chosen_by_user_id, chosen_at = EXCLUDED.chosen_at
             WHERE app.gift_assignment.locked_at IS NULL AND (app.gift_assignment.chosen_at IS NULL OR app.gift_assignment.chosen_at <= EXCLUDED.chosen_at)
            """.trimIndent(),
        ).bind("p", target.programmeId).bind("q", (rec.payload["quarter"] as JsonPrimitive).content).bind("o", (rec.payload["outlet_id"] as JsonPrimitive).content.toLong())
            .bind("r", target.routeId).bind("g", (rec.payload["gift_id"] as JsonPrimitive).content.toLong()).bind("t", target.tier).bind("u", rec.userId).bind("at", at).execute()
    }
}
