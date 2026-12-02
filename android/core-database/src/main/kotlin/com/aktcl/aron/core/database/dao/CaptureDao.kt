package com.aktcl.aron.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.aktcl.aron.core.database.entity.DaySubmitEntity
import com.aktcl.aron.core.database.entity.DueCollectionEntity
import com.aktcl.aron.core.database.entity.OutletChangeRequestEntity
import com.aktcl.aron.core.database.entity.TaskEventEntity
import com.aktcl.aron.core.database.entity.VisitSkipEntity
import com.aktcl.aron.core.database.entity.AttendanceEventEntity
import com.aktcl.aron.core.database.entity.GeoFixEntity
import com.aktcl.aron.core.database.entity.MemoDiscountEntity
import com.aktcl.aron.core.database.entity.MemoEntity
import com.aktcl.aron.core.database.entity.MemoLineEntity
import com.aktcl.aron.core.database.entity.QcLineEntity
import com.aktcl.aron.core.database.entity.StockMovementEntity
import com.aktcl.aron.core.database.entity.VisitCloseEntity
import com.aktcl.aron.core.database.entity.VisitEntity

/**
 * Inserts of device-originated rows. Every insert ABORTs on a duplicate client UUID (or memo number): a capture is
 * committed once; a retry of the same capture is a caller bug and must fail loudly instead of doubling a number.
 */
@Dao
interface CaptureDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertFix(row: GeoFixEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertAttendance(row: AttendanceEventEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertStock(rows: List<StockMovementEntity>)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertVisit(row: VisitEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertVisitClose(row: VisitCloseEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertMemo(row: MemoEntity)
    // v13 (D-OWNER-FOLLOW-APSIS-01): the open call's pending close facts (call photo or its skip, zero-sale reason)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun ensureCallPending(row: com.aktcl.aron.core.database.entity.CallPendingEntity): Long
    @Query("UPDATE call_pending SET call_photo_uuid = :photoUuid, call_photo_skip_reason_code = :skipCode WHERE visit_client_uuid = :visit")
    suspend fun setCallPhoto(visit: String, photoUuid: String?, skipCode: String?)
    @Query("UPDATE call_pending SET zero_sale_reason_code = :code WHERE visit_client_uuid = :visit") suspend fun setCallZeroReason(visit: String, code: String?)
    @Query("SELECT * FROM call_pending WHERE visit_client_uuid = :visit") suspend fun callPending(visit: String): com.aktcl.aron.core.database.entity.CallPendingEntity?
    @Query("DELETE FROM call_pending WHERE visit_client_uuid = :visit") suspend fun deleteCallPending(visit: String)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertClusterCreate(row: com.aktcl.aron.core.database.entity.ClusterCreateEntity): Long
    @Query("SELECT * FROM cluster_create ORDER BY created_at, client_uuid") suspend fun clusterCreates(): List<com.aktcl.aron.core.database.entity.ClusterCreateEntity>
    @Query("SELECT COUNT(*) FROM cluster_create") suspend fun clusterCreateCount(): Int
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertMemoLines(rows: List<MemoLineEntity>)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertMemoDiscounts(rows: List<MemoDiscountEntity>)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertQcLines(rows: List<QcLineEntity>)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertDueCollection(row: DueCollectionEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertVisitSkip(row: VisitSkipEntity)
    @Insert suspend fun insertPhoneMark(row: com.aktcl.aron.core.database.entity.PhoneMarkEntity)
    @Query("SELECT * FROM phone_mark ORDER BY id") suspend fun phoneMarks(): List<com.aktcl.aron.core.database.entity.PhoneMarkEntity>
    @Query("DELETE FROM phone_mark WHERE id <= :upToId") suspend fun clearPhoneMarks(upToId: Long)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertAmoRecord(row: com.aktcl.aron.core.database.entity.AmoRecordEntity)
    @Query("SELECT * FROM amo_record WHERE record_type = :type ORDER BY captured_at, rowid") suspend fun amoRecordsOfType(type: String): List<com.aktcl.aron.core.database.entity.AmoRecordEntity>
    @Query("SELECT COUNT(*) FROM amo_record WHERE client_uuid = :clientUuid") suspend fun amoRecordCount(clientUuid: String): Int
    @Query("SELECT * FROM amo_record WHERE record_type = :type AND business_date = :businessDate ORDER BY captured_at")
    suspend fun amoRecordsOn(type: String, businessDate: String): List<com.aktcl.aron.core.database.entity.AmoRecordEntity>
    @Query("SELECT * FROM amo_record WHERE family_uuid = :familyUuid ORDER BY rank, captured_at")
    suspend fun amoRecordsOfFamily(familyUuid: String): List<com.aktcl.aron.core.database.entity.AmoRecordEntity>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertDaySubmit(row: DaySubmitEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertOutletRequest(row: OutletChangeRequestEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertTaskEvent(row: TaskEventEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertContentView(row: com.aktcl.aron.core.database.entity.ContentViewEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertSurveyResponse(row: com.aktcl.aron.core.database.entity.SurveyResponseEntity)

    @Query("SELECT * FROM content_view WHERE visit_client_uuid = :visitClientUuid ORDER BY sequence_no, content_id")
    suspend fun contentViewsOf(visitClientUuid: String): List<com.aktcl.aron.core.database.entity.ContentViewEntity>

    @Query("SELECT * FROM survey_response WHERE visit_client_uuid = :visitClientUuid ORDER BY survey_id, question_id")
    suspend fun surveyResponsesOf(visitClientUuid: String): List<com.aktcl.aron.core.database.entity.SurveyResponseEntity>

    @Query("SELECT * FROM memo_discount WHERE memo_client_uuid = :memoClientUuid ORDER BY client_uuid")
    suspend fun discountsOf(memoClientUuid: String): List<MemoDiscountEntity>

    @Query("SELECT * FROM qc_line WHERE memo_client_uuid = :memoClientUuid ORDER BY client_uuid")
    suspend fun qcLinesOf(memoClientUuid: String): List<QcLineEntity>

    @Query("SELECT * FROM qc_line WHERE business_date = :businessDate ORDER BY captured_at")
    suspend fun qcLinesOn(businessDate: String): List<QcLineEntity>

    /** Memos of a date range (Sale History, 7 days), newest first; superseded ones included, see [supersededIn]. */
    @Query("SELECT * FROM memo WHERE business_date BETWEEN :fromDate AND :toDate ORDER BY business_date DESC, committed_at DESC")
    suspend fun memosBetween(fromDate: String, toDate: String): List<MemoEntity>

    /** Client uuids of memos in the range that a later edit superseded. */
    @Query(
        """SELECT DISTINCT supersedes_client_uuid FROM memo WHERE supersedes_client_uuid IS NOT NULL
           AND business_date BETWEEN :fromDate AND :toDate""",
    )
    suspend fun supersededIn(fromDate: String, toDate: String): List<String>

    /** D-AGATE-25: how many `visit_close` rows a visit has (0 or 1: the call is still open or already closed). */
    @Query("SELECT COUNT(*) FROM visit_close WHERE visit_client_uuid = :visitClientUuid")
    suspend fun visitCloseCount(visitClientUuid: String): Int

    @Query("SELECT * FROM visit_close WHERE business_date = :businessDate ORDER BY captured_at")
    suspend fun visitClosesOn(businessDate: String): List<VisitCloseEntity>

    @Query("SELECT * FROM due_collection WHERE against_memo_client_uuid = :memoClientUuid ORDER BY captured_at")
    suspend fun dueCollectionsOf(memoClientUuid: String): List<DueCollectionEntity>

    @Query("SELECT * FROM due_collection WHERE business_date = :businessDate ORDER BY captured_at")
    suspend fun dueCollectionsOn(businessDate: String): List<DueCollectionEntity>

    @Query("SELECT * FROM visit_skip WHERE business_date = :businessDate ORDER BY captured_at")
    suspend fun visitSkipsOn(businessDate: String): List<VisitSkipEntity>

    @Query("SELECT * FROM day_submit WHERE business_date = :businessDate ORDER BY submit_cycle")
    suspend fun daySubmitsOn(businessDate: String): List<DaySubmitEntity>

    @Query("SELECT * FROM day_submit WHERE business_date = :businessDate AND route_id IS :routeId ORDER BY submit_cycle")
    suspend fun daySubmitsFor(businessDate: String, routeId: Long?): List<DaySubmitEntity>

    @Query("SELECT * FROM outlet_change_request ORDER BY captured_at DESC")
    suspend fun outletRequests(): List<OutletChangeRequestEntity>

    @Query("SELECT COUNT(*) FROM outlet_change_request WHERE client_uuid = :clientUuid") suspend fun outletRequestCount(clientUuid: String): Int

    @Query("SELECT * FROM task_event WHERE task_uuid = :taskUuid ORDER BY captured_at")
    suspend fun taskEventsOf(taskUuid: String): List<TaskEventEntity>

    @Query("SELECT * FROM geo_fix WHERE client_uuid = :clientUuid")
    suspend fun fix(clientUuid: String): GeoFixEntity?

    @Query("SELECT * FROM visit WHERE client_uuid = :clientUuid")
    suspend fun visit(clientUuid: String): VisitEntity?

    /**
     * True when a record that can own a photo (visit, outlet_change_request, memo) exists: the media worker's probe reads
     * an acked-then-purged owner as acked, never as "never saved" (android-sys F-SYS-010).
     */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM visit WHERE client_uuid = :clientUuid) OR " +
            "EXISTS(SELECT 1 FROM outlet_change_request WHERE client_uuid = :clientUuid) OR " +
            "EXISTS(SELECT 1 FROM memo WHERE client_uuid = :clientUuid)",
    )
    suspend fun photoOwnerExists(clientUuid: String): Boolean

    @Query("SELECT * FROM visit WHERE business_date = :businessDate ORDER BY sequence_no")
    suspend fun visitsOn(businessDate: String): List<VisitEntity>

    @Query("SELECT * FROM memo WHERE client_uuid = :clientUuid")
    suspend fun memo(clientUuid: String): MemoEntity?

    @Query("SELECT * FROM memo WHERE business_date = :businessDate ORDER BY committed_at")
    suspend fun memosOn(businessDate: String): List<MemoEntity>

    /** Every memo line of a business date in one query (reconciliation money, F-SYS-009). */
    @Query("SELECT * FROM memo_line WHERE business_date = :businessDate")
    suspend fun linesOn(businessDate: String): List<MemoLineEntity>

    @Query("SELECT * FROM memo_line WHERE memo_client_uuid = :memoClientUuid ORDER BY line_no")
    suspend fun linesOf(memoClientUuid: String): List<MemoLineEntity>

    /** Every discount line of a business date (reward packs leave the bag, so the stock figure reads them). */
    @Query("SELECT * FROM memo_discount WHERE business_date = :businessDate")
    suspend fun discountsOn(businessDate: String): List<MemoDiscountEntity>

    /**
     * D-AGATE-06: the business dates that have a check-in and no check-out, oldest first: the open day(s) of the phone. The newest is the
     * day the rep is working; any older one is a forgotten day the phone closes at the next start.
     */
    @Query(
        """SELECT DISTINCT business_date FROM attendance_event WHERE kind = 'check_in'
           AND business_date NOT IN (SELECT business_date FROM attendance_event WHERE kind = 'check_out') ORDER BY business_date""",
    )
    suspend fun openAttendanceDates(): List<String>

    /** D-AGATE-06: the routes the rep captured on [businessDate] (visits, memos, stock, dues, skips, AMO records): one route-day each. */
    @Query(
        """SELECT route_id FROM visit WHERE business_date = :businessDate AND route_id IS NOT NULL
           UNION SELECT route_id FROM memo WHERE business_date = :businessDate AND route_id IS NOT NULL
           UNION SELECT route_id FROM stock_movement WHERE business_date = :businessDate AND route_id IS NOT NULL
           UNION SELECT route_id FROM due_collection WHERE business_date = :businessDate AND route_id IS NOT NULL
           UNION SELECT route_id FROM visit_skip WHERE business_date = :businessDate AND route_id IS NOT NULL
           UNION SELECT route_id FROM amo_record WHERE business_date = :businessDate AND route_id IS NOT NULL""",
    )
    suspend fun captureRoutesOn(businessDate: String): List<Long>

    /** D-AGATE-06: how many operational rows were captured on [businessDate], routed or not: zero means a day with nothing to submit. */
    @Query(
        """SELECT (SELECT COUNT(*) FROM visit WHERE business_date = :businessDate) + (SELECT COUNT(*) FROM memo WHERE business_date = :businessDate)
           + (SELECT COUNT(*) FROM stock_movement WHERE business_date = :businessDate) + (SELECT COUNT(*) FROM due_collection WHERE business_date = :businessDate)
           + (SELECT COUNT(*) FROM visit_skip WHERE business_date = :businessDate) + (SELECT COUNT(*) FROM amo_record WHERE business_date = :businessDate)""",
    )
    suspend fun captureCountOn(businessDate: String): Int

    @Query("SELECT * FROM attendance_event WHERE business_date = :businessDate ORDER BY captured_at")
    suspend fun attendanceOn(businessDate: String): List<AttendanceEventEntity>

    @Query("SELECT * FROM stock_movement WHERE client_uuid = :clientUuid")
    suspend fun stockMovement(clientUuid: String): StockMovementEntity?

    @Query("SELECT * FROM stock_movement WHERE business_date = :businessDate ORDER BY captured_at")
    suspend fun stockOn(businessDate: String): List<StockMovementEntity>

    /**
     * The stock movements of a day in base units per SKU, by the ONE definition of "held" (D-AGATE-02, [com.aktcl.aron.core.database.repo.StockHeld.held]):
     * `issue` and `adjustment` add, `qc_return` subtracts, every other kind counts zero. A test holds this SQL equal to the Kotlin formula for every kind.
     */
    @Query(
        """SELECT sku_id AS skuId, SUM(CASE WHEN kind IN ('issue','adjustment') THEN qty_base WHEN kind = 'qc_return' THEN -qty_base ELSE 0 END) AS qtyBase
           FROM stock_movement WHERE business_date = :businessDate GROUP BY sku_id ORDER BY sku_id""",
    )
    suspend fun stockBalanceOn(businessDate: String): List<SkuQty>
}

data class SkuQty(val skuId: Long, val qtyBase: Long)
