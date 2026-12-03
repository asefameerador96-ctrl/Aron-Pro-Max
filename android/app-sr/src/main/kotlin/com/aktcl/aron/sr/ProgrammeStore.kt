package com.aktcl.aron.sr

import com.aktcl.aron.core.common.ClientIds
import com.aktcl.aron.core.database.AronDatabase
import com.aktcl.aron.core.database.entity.AmoRecordEntity
import com.aktcl.aron.core.database.entity.CaptureMeta
import com.aktcl.aron.core.database.repo.CaptureRepository
import com.aktcl.aron.core.database.repo.ReferenceRepository
import com.aktcl.aron.feature.outlet.CaptureMetaProvider
import com.aktcl.aron.feature.programmes.LocalCampaignGift
import com.aktcl.aron.feature.programmes.LocalGiftChoice
import com.aktcl.aron.feature.programmes.LocalGiftPhoto
import com.aktcl.aron.feature.programmes.LocalMemo
import com.aktcl.aron.feature.programmes.LocalMemoLine
import com.aktcl.aron.feature.programmes.LocalRedemption
import com.aktcl.aron.feature.programmes.PlannedRecord
import com.aktcl.aron.feature.programmes.ReadSide
import com.aktcl.aron.feature.programmes.SaveOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The SR programme records (lane android-sr-programmes): reads of what this phone already holds and the one write path of the programme screens.
 * Every write is `CaptureRepository.recordProgramme`: one transaction, idempotent by client UUID, with the same open-route-day guard as every
 * operational write. Kept free of Compose so a test drives it over an in-memory database.
 */
class ProgrammeStore(
    private val db: AronDatabase,
    private val capture: CaptureRepository,
    private val meta: CaptureMetaProvider,
    /** Claims the compressed photo for its record before the record commits (F-SYS-030), with the shutter fix; a no-op where there is no camera queue (tests). */
    private val claimPhoto: suspend (photoUuid: String, recordUuid: String, fix: com.aktcl.aron.core.database.entity.GeoFixEntity?) -> Unit = { _, _, _ -> },
    /** Gives the claim back when the record's save was refused after the claim, so a new record uuid can claim the photo (a no-op where there is no camera queue). */
    private val releasePhoto: suspend (photoUuid: String, recordUuid: String) -> Unit = { _, _ -> },
    private val requestSync: () -> Unit,
) {
    /** The redemptions on this phone with their outbox state (a row with no outbox state yet counts as pending). */
    suspend fun redemptions(): List<LocalRedemption> = withContext(Dispatchers.IO) {
        val unsure = uncertain()
        db.captureDao().amoRecordsOfType("redemption").mapNotNull { r ->
            val o = runCatching { Json.parseToJsonElement(r.payloadJson) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            fun n(k: String) = (o[k] as? JsonPrimitive)?.content?.toLongOrNull()
            val ob = db.outboxDao().byClientUuid(r.clientUuid)
            // rejected only by a DEFINITE server refusal means refused (points come back); a row the phone itself gave up on (retry_exhausted, transport_*, ack_mismatch) may be stored on the server: uncertain
            val state = if (ob?.state == "rejected" && !isDefiniteRefusal(ob)) "uncertain" else readState(r.clientUuid in unsure, ob?.state, ob?.ackedAt, restoredIsAcked = false)
            LocalRedemption(n("outlet_id") ?: return@mapNotNull null, n("programme_id") ?: return@mapNotNull null, n("points_total") ?: return@mapNotNull null,
                (o["confirmed_at"] as? JsonPrimitive)?.content ?: return@mapNotNull null, state, ob?.ackedAt, r.clientUuid, gaveUp = ob?.state == "rejected" && !isDefiniteRefusal(ob))
        }
    }

    /** The gift choices on this phone with their outbox state, oldest first (the last one of an outlet and quarter is its current one). */
    suspend fun giftChoices(): List<LocalGiftChoice> = withContext(Dispatchers.IO) {
        val reasons = runCatching { Json.parseToJsonElement(ReferenceRepository(db).section("reason_texts") ?: "{}") as? JsonObject }.getOrNull()
        fun text(code: String?, lang: String): String? = code?.let { ((reasons?.get(it) as? JsonObject)?.get(lang) as? JsonPrimitive)?.content }
        db.captureDao().amoRecordsOfType("gift_choice").mapNotNull { r ->
            val o = runCatching { Json.parseToJsonElement(r.payloadJson) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            val ob = db.outboxDao().byClientUuid(r.clientUuid)
            val code = listOf(ob?.lastMessageKey, ob?.lastCode).firstOrNull { it != null && (text(it, "en") != null || text(it, "bn") != null) }
            LocalGiftChoice(
                (o["outlet_id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return@mapNotNull null, (o["quarter"] as? JsonPrimitive)?.content ?: return@mapNotNull null,
                (o["gift_id"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return@mapNotNull null, if (ob?.state == "rejected" && !isDefiniteRefusal(ob)) "uncertain" else ob?.state ?: "pending", ob?.ackedAt,
                if (ob?.state == "rejected") text(code, "bn") else null, if (ob?.state == "rejected") text(code, "en") else null, r.clientUuid,
            )
        }
    }

    /** The gift photos on this phone with their outbox state (the Astha "already captured" read and, for a campaign, the unit slots already photographed). */
    suspend fun giftPhotos(): List<LocalGiftPhoto> = withContext(Dispatchers.IO) {
        db.captureDao().amoRecordsOfType("gift_photo").mapNotNull { r ->
            val o = runCatching { Json.parseToJsonElement(r.payloadJson) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            fun t(k: String) = (o[k] as? JsonPrimitive)?.content
            LocalGiftPhoto(
                t("programme_kind") ?: return@mapNotNull null, t("outlet_id")?.toLongOrNull() ?: return@mapNotNull null, t("gift_assignment_id")?.toLongOrNull(),
                t("redemption_client_uuid"), t("unit_no")?.toIntOrNull(), photoState(db.outboxDao().byClientUuid(r.clientUuid)), t("gift_id")?.toLongOrNull() ?: 0L,
            )
        }
    }

    /**
     * This phone's own redemptions of the campaign programmes ([campaignProgrammeIds]) that are not refused, one entry per redeemed gift line, for the Gift Verify list: a
     * redemption the bundle cannot list yet still needs its unit photos.
     */
    suspend fun campaignRedemptions(campaignProgrammeIds: Set<Long>): List<LocalCampaignGift> = withContext(Dispatchers.IO) {
        val lines = db.captureDao().amoRecordsOfType("redemption_line").mapNotNull { r ->
            val o = runCatching { Json.parseToJsonElement(r.payloadJson) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            fun t(k: String) = (o[k] as? JsonPrimitive)?.content
            Triple(t("redemption_client_uuid") ?: return@mapNotNull null, t("gift_id")?.toLongOrNull() ?: return@mapNotNull null, t("qty")?.toIntOrNull() ?: return@mapNotNull null)
        }.groupBy { it.first }
        db.captureDao().amoRecordsOfType("redemption").flatMap { r ->
            val o = runCatching { Json.parseToJsonElement(r.payloadJson) as? JsonObject }.getOrNull() ?: return@flatMap emptyList()
            val programme = (o["programme_id"] as? JsonPrimitive)?.content?.toLongOrNull()
            val outlet = (o["outlet_id"] as? JsonPrimitive)?.content?.toLongOrNull()
            if (programme == null || outlet == null || programme !in campaignProgrammeIds) return@flatMap emptyList()
            val state = db.outboxDao().byClientUuid(r.clientUuid)?.state ?: "pending"
            lines[r.clientUuid].orEmpty().groupBy { it.second }.map { (gift, ls) -> LocalCampaignGift(r.clientUuid, outlet, gift, ls.sumOf { it.third }.coerceAtMost(50), state) }
        }
    }

    /** The contract GeoFix object of a stored fix row, as the gift photo record carries it. */
    fun fixJson(fix: com.aktcl.aron.core.database.entity.GeoFixEntity): JsonObject = com.aktcl.aron.core.database.record.RecordMapping.json.encodeToJsonElement(
        com.aktcl.aron.contract.GeoFix.serializer(), com.aktcl.aron.core.database.record.RecordMapping.fix(fix),
    ) as JsonObject

    /**
     * Saves one gift photo record in this order: (1) the write gates (check-in, open route-day) are checked with nothing written; (2) the photo must still be in the media
     * queue; (3) a record uuid this phone already holds is the subject's first photo (ALREADY_SAVED, whatever the new photo is) and the photo is not touched; (4) only then is the photo
     * claimed for the record, with the shutter fix, BEFORE the record commits (so the media worker uploads it after the record's ack); (5) the record is saved through the one
     * programme write path. A photo that is gone, a refused gate or a failed claim leaves nothing saved; the result says why.
     */
    suspend fun saveGiftPhoto(meta: CaptureMeta, plan: PlannedRecord, photoUuid: String, fix: com.aktcl.aron.core.database.entity.GeoFixEntity): SaveOutcome = withContext(Dispatchers.IO) {
        com.aktcl.aron.core.common.ActionGate.requireOpen() // Developer options gate FIRST (D-OWNER-MDM-02): before the gates, the claim and the commit
        try {
            capture.requireProgrammeWriteOpen(meta, plan.type)
        } catch (e: com.aktcl.aron.core.database.repo.RouteDayFinalSubmittedException) { return@withContext SaveOutcome.DAY_SUBMITTED }
        catch (e: com.aktcl.aron.core.database.repo.RouteDaySubmittedException) { return@withContext SaveOutcome.DAY_SUBMITTED }
        catch (e: com.aktcl.aron.core.database.repo.AttendanceRefusedException) { return@withContext SaveOutcome.CHECK_IN_FIRST }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { return@withContext SaveOutcome.REFUSED }
        // The record uuid is fixed by its subject (assignment or unit), so a record already held under it is THE photo of that subject (the first one wins, as on the server): a retry after
        // a kill or a second tap ends here as already saved and the new photo is not claimed; the host drops it.
        if (db.captureDao().amoRecordsOfFamily(plan.clientUuid).isNotEmpty()) return@withContext SaveOutcome.ALREADY_SAVED
        try { claimPhoto(photoUuid, plan.clientUuid, fix) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return@withContext SaveOutcome.REFUSED }
        val out = try {
            saveProgramme(meta, listOf(plan))
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Back pressed (or the scope ended) between the claim and the commit: give the claim back unless the record did commit before the cancel took effect. A kill cannot run this; the
            // next claim of the same record uuid gives every leftover claim back first (PhotoCapturer.attachExclusive).
            withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { if (db.captureDao().amoRecordsOfFamily(plan.clientUuid).isEmpty()) releasePhoto(photoUuid, plan.clientUuid) }
            }
            throw e
        }
        // a refusal after the claim (a gate that closed in between, a conflict race) gives the claim back, so the next record uuid can claim this photo
        if (out != SaveOutcome.SAVED && out != SaveOutcome.ALREADY_SAVED) runCatching { releasePhoto(photoUuid, plan.clientUuid) }
        out
    }

    /** Which record uuid the next photo of a subject is saved under: [uuid] and whether a photo of the subject already stands on this phone. */
    data class PhotoAttempt(val uuid: String, val attempt: Int, val alreadySaved: Boolean)

    /**
     * The live attempt of a gift photo subject. Attempt 0 is the subject's fixed uuid (a retry after a kill or a second tap is the same record). When the server REFUSED the record held under
     * attempt n (outbox state `rejected`), the next photo is attempt n+1, a new fixed uuid of the same subject, so the retake is a record the server can accept and a refused photo is never stuck;
     * a record that is not refused (waiting, sent or acknowledged) is THE photo of the subject and nothing else is saved. At most one attempt is ever live, so one phone never sends two photos
     * for a subject (and the server keeps the first by `captured_at` if two phones do).
     */
    suspend fun giftPhotoAttempt(uuidOf: (Int) -> String): PhotoAttempt = withContext(Dispatchers.IO) {
        var n = 0
        while (true) {
            val uuid = uuidOf(n)
            if (db.captureDao().amoRecordsOfFamily(uuid).isEmpty()) return@withContext PhotoAttempt(uuid, n, false)
            if (!isDefiniteRefusal(db.outboxDao().byClientUuid(uuid))) return@withContext PhotoAttempt(uuid, n, true) // waiting, sent, acknowledged, or rejected only by this phone's own retry limit: THE photo, replayed under the same key
            if (++n >= MAX_PHOTO_ATTEMPTS) return@withContext PhotoAttempt(uuid, n - 1, true) // a subject refused this often is left alone: the screen says it is refused
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    /** The memos of a Dhaka month (`YYYY-MM`) on this phone with their lines and outbox state, for the Astha achievement (the phone's own memos on top of the server figure). */
    suspend fun memosOfMonth(month: String): List<LocalMemo> = withContext(Dispatchers.IO) {
        val orderKnown = ackedBeforeRequest() != null
        // with the recorded order, "sent and unanswered when the request left" is the list taken then; without it a row that was sent at any time and has no answer yet may be in the figure
        val unsure = if (orderKnown) uncertain() else db.outboxDao().sentUnanswered().toSet()
        db.captureDao().memosBetween("$month-01", "$month-31").map { m ->
            val ob = db.outboxDao().byClientUuid(m.clientUuid)
            // A row put back to pending by a restore or digest resync keeps its first acknowledgement time: the server already held it once, so it counts as acknowledged
            // then (inside the figure when that was before the request), never as a memo the phone alone holds.
            val state = readState(m.clientUuid in unsure, ob?.state, ob?.ackedAt, restoredIsAcked = true)
            LocalMemo(
                m.clientUuid, m.outletId, m.meta.businessDate, m.supersedesClientUuid, state, ob?.ackedAt,
                db.captureDao().let { dao ->
                    // the offer priced on each line (D-MONEY-05, read only when the bundle's value-net switch is on); a memo-level offer has no line_no and is in no line
                    val offers = dao.discountsOf(m.clientUuid).filter { it.kind == "offer" && it.lineNo != null }.groupBy { it.lineNo }.mapValues { (_, d) -> d.sumOf { it.valueMtk } }
                    dao.linesOf(m.clientUuid).map { LocalMemoLine(it.skuId, it.lineKind, it.qtyBase, it.packFactor, it.grossMtk, offers[it.lineNo] ?: 0L) }
                },
                m.meta.routeId, m.memoKind, null, ob?.state == "acked" && ob.lastCode?.startsWith("resolved_") == true,
            )
        }
    }

    /**
     * The trusted-clock instant the held full snapshot was REQUESTED at: the cut-off of the Astha figure's memos (a memo acknowledged after it is not in the
     * server figure). After a promoted prefetch it is the snapshot's server time (the same source as the balances); null when neither is held.
     */
    suspend fun bundleRequestedAt(): String? = withContext(Dispatchers.IO) {
        db.referenceDao().meta(ReferenceRepository.KEY_BUNDLE_REQUESTED_AT) ?: db.referenceDao().meta(ReferenceRepository.KEY_BUNDLE_FULL_TIME)
    }

    /**
     * What this phone holds of each of [months] for [routeId] at the moment an online read of the quarter is SENT (call it under the user's sync lock, like the bundle's set): [ReadSide.clean] is
     * false when it holds a memo of the month that is still pending, sent and unanswered, or quarantined, or a pending, unanswered or held EDIT of a memo of the month, whatever date the edit
     * carries (a void record is read the same way once the phone has a void writer; it has none yet, and the order-types guard test already lists the void type); a memo ACKNOWLEDGED before the read was sent is committed on the server and so inside the read, it is not outstanding (never overstated). [ReadSide.awaiting] counts those sale memos,
     * which are NOT in the read's figure.
     */
    suspend fun readSideOf(months: List<String>, routeId: Long, countRoutelessMemos: Boolean = true): Map<String, ReadSide> = withContext(Dispatchers.IO) {
        val outstandingStates = setOf("pending", "in_flight", "quarantined", "uncertain")
        months.associateWith { m ->
            val ownRoute = { r: Long? -> r == routeId || (r == null && countRoutelessMemos) } // a memo with no route belongs to no route in particular: counted once, by the caller's first route
            val inMonth = memosOfMonth(m).filter { it.voidOf == null && ownRoute(it.routeId) }
            val uuids = inMonth.map { it.uuid }.toSet()
            // an edit of a memo of this month may be dated in a LATER month (a cross-month edit): look at every memo from this month on that supersedes one of them
            val edits = memosFrom(m).filter { it.supersedes in uuids && ownRoute(it.routeId) && it.uuid !in uuids }
            val outstanding = (inMonth + edits).filter { it.state in outstandingStates }.distinctBy { it.uuid }
            ReadSide(clean = outstanding.isEmpty(), awaiting = outstanding.count { it.memoKind == "sale" })
        }
    }

    /** Every memo of this phone dated in [month] or later, with its outbox state (used to find edits that carry a later date than the memo they replace). */
    private suspend fun memosFrom(month: String): List<LocalMemo> = withContext(Dispatchers.IO) {
        val orderKnown = ackedBeforeRequest() != null
        val unsure = if (orderKnown) uncertain() else db.outboxDao().sentUnanswered().toSet()
        db.captureDao().memosBetween("$month-01", "9999-12-31").map { m ->
            val ob = db.outboxDao().byClientUuid(m.clientUuid)
            LocalMemo(m.clientUuid, m.outletId, m.meta.businessDate, m.supersedesClientUuid, readState(m.clientUuid in unsure, ob?.state, ob?.ackedAt, restoredIsAcked = true), ob?.ackedAt, emptyList(), m.meta.routeId, m.memoKind)
        }
    }

    /**
     * The memo uuids this phone had an acknowledgement for when it SENT the request of the held full snapshot (rule B of the programme figures, no clock), or null when the order
     * is unknown (a promoted prefetch, a bundle stored before this was recorded): then the figures are the server's, with no local arithmetic.
     */
    suspend fun ackedBeforeRequest(): Set<String>? = withContext(Dispatchers.IO) { ReferenceRepository.decodeAcked(db.referenceDao().meta(ReferenceRepository.KEY_BUNDLE_ACKED_BEFORE)) }

    /** The memos and redemptions that were sent but unanswered when the held snapshot was requested: the figure may already hold them (a lost answer). */
    private suspend fun uncertain(): Set<String> =
        db.referenceDao().meta(ReferenceRepository.KEY_BUNDLE_UNCERTAIN)?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()


    /**
     * Saves planned records (a redemption and its lines, or one gift choice) for one outlet's route, all with the ONE [meta] of the basket (one instant,
     * one business date). A replay of the same record uuid with the SAME content is [SaveOutcome.ALREADY_SAVED]; the same uuid with DIFFERENT content
     * (another basket under an old uuid) is [SaveOutcome.CONFLICT] and writes nothing: the host then mints a new uuid, so a changed basket is never reported
     * as saved because an earlier one held the uuid. A route-day already submitted is [SaveOutcome.DAY_SUBMITTED]; any other refusal is [SaveOutcome.REFUSED]. Nothing is written
     * unless the result is SAVED. No exception leaves this function.
     */
    suspend fun saveProgramme(meta: CaptureMeta, planned: List<PlannedRecord>): SaveOutcome = withContext(Dispatchers.IO) {
        com.aktcl.aron.core.common.ActionGate.requireOpen() // Developer options gate FIRST (D-OWNER-MDM-02): closed means no write; the gate's own exception ends the coroutine quietly
        val records = planned.map { AmoRecordEntity(it.clientUuid, meta, it.type, it.familyUuid, it.rank, it.payload.toString()) }
        try {
            if (capture.recordProgramme(records)) { runCatching { requestSync() }; SaveOutcome.SAVED }
            else if (sameContent(records)) SaveOutcome.ALREADY_SAVED else SaveOutcome.CONFLICT
        } catch (e: com.aktcl.aron.core.database.repo.RouteDayFinalSubmittedException) { SaveOutcome.DAY_SUBMITTED }
        catch (e: com.aktcl.aron.core.database.repo.RouteDaySubmittedException) { SaveOutcome.DAY_SUBMITTED }
        catch (e: com.aktcl.aron.core.database.repo.AttendanceRefusedException) { SaveOutcome.CHECK_IN_FIRST }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { SaveOutcome.REFUSED }
    }

    /**
     * True when the phone already holds this same basket under the same uuid: the parent's members (the time it was confirmed at excluded: a replay is
     * a later tap) and the lines' contents (their own uuids excluded: a replay mints new ones) are equal. A different basket is not a replay.
     */
    private suspend fun sameContent(records: List<AmoRecordEntity>): Boolean {
        val held = db.captureDao().amoRecordsOfFamily(records.first().clientUuid)
        return signature(held) != null && signature(held) == signature(records)
    }

    private fun signature(rs: List<AmoRecordEntity>): Pair<JsonObject, List<String>>? {
        val parent = rs.firstOrNull { it.rank == 0 }?.let { runCatching { Json.parseToJsonElement(it.payloadJson) as? JsonObject }.getOrNull() } ?: return null
        val lines = rs.filter { it.rank != 0 }.map { it.payloadJson.let { j -> runCatching { (Json.parseToJsonElement(j) as JsonObject).toString() }.getOrDefault(j) } }.sorted()
        // derived figures are not part of the basket: the time it was confirmed, the balance the phone showed and the cash rate of the config at that moment (a config delta between a save and its replay must not read as another basket) (after a kill and return the reloaded balance already holds the first redemption)
        return JsonObject(parent - "confirmed_at" - "balance_before_points" - "cash_rate_mtk_per_point" - "cash_mtk") to lines
    }

    /** The trusted capture meta of one outlet's route; take it ONCE per basket and use it for the plan's time and the save. */
    fun metaFor(routeId: Long): CaptureMeta = meta.meta(routeId)

    fun newUuid(): String = ClientIds.newUuid()

    companion object {
        /**
         * The state a memo or redemption is read in: `uncertain` when it was sent but unanswered when the held snapshot was requested (unless the server refused it since); a row put
         * back to `pending` by a restore or digest resync that keeps its first acknowledgement time ([restoredIsAcked], memos) reads as acknowledged then; else the outbox state, `pending` for no row.
         */
        const val MAX_PHOTO_ATTEMPTS = 8

        /**
         * A gift photo record is REFUSED only by a definite server answer: outbox state `rejected` with the server's own code. A row the phone itself gave up on (`retry_exhausted` after repeated failures,
         * transport errors, a mismatched answer) may well be committed on the server, so it is NOT a refusal: it stays the photo of its subject and a retake is a replay of the same key, never a new attempt.
         */
        internal fun isDefiniteRefusal(row: com.aktcl.aron.core.database.entity.OutboxEntity?): Boolean =
            row?.state == "rejected" && row.lastCode.let { it != null && it != "retry_exhausted" && it != "ack_mismatch" && !it.startsWith("transport_") }

        /** The state of a gift photo record for the screens: `rejected` only for a definite refusal (the subject is open again); a locally exhausted row reads `uncertain` (still the subject's photo, awaiting). */
        internal fun photoState(row: com.aktcl.aron.core.database.entity.OutboxEntity?): String = when {
            row == null -> "pending"
            row.state == "rejected" && !isDefiniteRefusal(row) -> "uncertain"
            else -> row.state
        }

        internal fun readState(sentUnanswered: Boolean, outboxState: String?, ackedAt: String?, restoredIsAcked: Boolean): String = when {
            outboxState == "quarantined" -> "quarantined" // held for review: shown in its own line and never added; once resolved it stays uncertain if it was held when the bundle was requested
            sentUnanswered && outboxState != "rejected" -> "uncertain"
            restoredIsAcked && outboxState == "pending" && ackedAt != null -> "acked"
            else -> outboxState ?: "pending"
        }
    }
}
