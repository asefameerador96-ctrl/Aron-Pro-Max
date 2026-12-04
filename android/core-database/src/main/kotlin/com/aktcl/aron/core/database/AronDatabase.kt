package com.aktcl.aron.core.database

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.aktcl.aron.core.database.dao.CaptureDao
import com.aktcl.aron.core.database.dao.OutboxDao
import com.aktcl.aron.core.database.dao.PrintDao
import com.aktcl.aron.core.database.dao.ReferenceDao
import com.aktcl.aron.core.database.entity.AttendanceEventEntity
import com.aktcl.aron.core.database.entity.DaySubmitEntity
import com.aktcl.aron.core.database.entity.DueCollectionEntity
import com.aktcl.aron.core.database.entity.MemoCounterEntity
import com.aktcl.aron.core.database.entity.OutletChangeRequestEntity
import com.aktcl.aron.core.database.entity.PrintEventEntity
import com.aktcl.aron.core.database.entity.PrintJobEntity
import com.aktcl.aron.core.database.entity.TaskEntity
import com.aktcl.aron.core.database.entity.TaskEventEntity
import com.aktcl.aron.core.database.entity.VisitSkipEntity
import com.aktcl.aron.core.database.entity.BundleSectionEntity
import com.aktcl.aron.core.database.entity.ConfigValueEntity
import com.aktcl.aron.core.database.entity.PriceEntity
import com.aktcl.aron.core.database.entity.GeoFixEntity
import com.aktcl.aron.core.database.entity.MemoDiscountEntity
import com.aktcl.aron.core.database.entity.MemoEntity
import com.aktcl.aron.core.database.entity.MemoLineEntity
import com.aktcl.aron.core.database.entity.OutboxEntity
import com.aktcl.aron.core.database.entity.OutletEntity
import com.aktcl.aron.core.database.entity.QcLineEntity
import com.aktcl.aron.core.database.entity.RouteEntity
import com.aktcl.aron.core.database.entity.SkuEntity
import com.aktcl.aron.core.database.entity.StockMovementEntity
import com.aktcl.aron.core.database.entity.SyncMetaEntity
import com.aktcl.aron.core.database.entity.VisitCloseEntity
import com.aktcl.aron.core.database.entity.VisitEntity

/**
 * One user's database on the phone (`aron-u<user_id>.db`, docs/24 s5.2, D24-32): reference data of the day bundle, the
 * SR day's captures and the outbox. Schema JSON is exported to android/core-database/schemas; every later version ships
 * a Migration with a test, and destructive migration is never enabled.
 */
@Database(
    version = 14,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), // v2 (F-SYS-006): price, config_value, bundle_section
        AutoMigration(from = 2, to = 3), // v3: due_collection, visit_skip, day_submit, outlet_change_request, task_event, task, memo_counter, print_event, print_job, memo.printed_at/print_count
        AutoMigration(from = 3, to = 4), // v4 (F-SYS-072): outbox.sig, the record signature made once per row
        AutoMigration(from = 4, to = 5), // v5 (F-SR-020/021): content_item, outlet_content_assignment, survey, survey_question, content_view, survey_response
        AutoMigration(from = 5, to = 6), // v6 (F-AMO): amo_record, the AMO's own records (assessments, distribution, verifications, tasks, reviews)
        AutoMigration(from = 6, to = 7), // v7: purged_uuid, the tombstones that stop a replay of a purged record from being captured again
        AutoMigration(from = 7, to = 8), // v8 (PARITY-SPEC s2.6): sku.image_asset_id, the pack picture of the bundle
        AutoMigration(from = 8, to = 9), // v9 (SRM-B-44): cluster_create, the clusters an SR created on the phone (local only until the contract record exists)
        AutoMigration(from = 9, to = 10, spec = Migration9To10::class), // v10 (D-AGATE-04, -18): outbox.last_message_key, outbox.seen_at (a refused record names its reason and can be marked seen), outbox.parent_uuid (Send again's real parent, backfilled for AMO lines by the spec) and the local phone_mark table
        AutoMigration(from = 10, to = 11), // v11 (D-OWNER-MDM-02): geo_fix.signals_json, the anti-spoofing signal codes of the fix (contract 1.21.0)
        AutoMigration(from = 11, to = 12), // v12 (D-GEOCALL-01, -03; contract 1.37.0): outlet.force_sale_max_m (default 1000) and visit_close.connection_json (nullable)
        AutoMigration(from = 12, to = 13), // v13 (D-OWNER-FOLLOW-APSIS-01): visit_close.call_photo_uuid / call_photo_skip_reason_code / zero_sale_reason_code (nullable) and the call_pending table
        AutoMigration(from = 13, to = 14), // v14 (contract 1.59.0, lane promo-engine-2): memo_discount.tier_no / prize_no / gift_id / prior_qty_base / prior_value_mtk (all nullable: a row written before the upgrade carries none)
    ],
    entities = [
        RouteEntity::class, OutletEntity::class, SkuEntity::class,
        GeoFixEntity::class, AttendanceEventEntity::class, StockMovementEntity::class,
        VisitEntity::class, VisitCloseEntity::class, MemoEntity::class, MemoLineEntity::class,
        MemoDiscountEntity::class, QcLineEntity::class,
        OutboxEntity::class, SyncMetaEntity::class,
        PriceEntity::class, ConfigValueEntity::class, BundleSectionEntity::class,
        DueCollectionEntity::class, VisitSkipEntity::class, DaySubmitEntity::class, OutletChangeRequestEntity::class,
        TaskEventEntity::class, TaskEntity::class, MemoCounterEntity::class, PrintEventEntity::class, PrintJobEntity::class,
        com.aktcl.aron.core.database.entity.ContentItemEntity::class, com.aktcl.aron.core.database.entity.OutletContentAssignmentEntity::class,
        com.aktcl.aron.core.database.entity.SurveyEntity::class, com.aktcl.aron.core.database.entity.SurveyQuestionEntity::class,
        com.aktcl.aron.core.database.entity.ContentViewEntity::class, com.aktcl.aron.core.database.entity.SurveyResponseEntity::class,
        com.aktcl.aron.core.database.entity.AmoRecordEntity::class, com.aktcl.aron.core.database.entity.PurgedUuidEntity::class, com.aktcl.aron.core.database.entity.ClusterCreateEntity::class,
        com.aktcl.aron.core.database.entity.CallPendingEntity::class, // v13 (D-OWNER-FOLLOW-APSIS-01): the open call's call photo / skip and zero-sale reason until its close
        com.aktcl.aron.core.database.entity.PhoneMarkEntity::class, // v10 (D-AGATE-18): the local "ended by the phone" markers, never uploaded
    ],
)
abstract class AronDatabase : RoomDatabase() {
    abstract fun captureDao(): CaptureDao
    abstract fun outboxDao(): OutboxDao
    abstract fun referenceDao(): ReferenceDao
    abstract fun printDao(): PrintDao

    companion object {
        /** Device-originated tables: each is keyed by a client UUID and must reject a second insert of it. */
        val DEVICE_TABLES: List<String> = listOf(
            "geo_fix", "attendance_event", "stock_movement", "visit", "visit_close", "memo", "memo_line", "memo_discount", "qc_line",
            "due_collection", "visit_skip", "day_submit", "outlet_change_request", "task_event", "print_event",
            "content_view", "survey_response", "cluster_create",
        )

        fun fileName(userId: Long): String {
            require(userId > 0) { "user id must be positive" }
            return "aron-u$userId.db"
        }

        /**
         * Opens the database of [userId]. Production passes the SQLCipher [openHelperFactory] keyed by a Keystore-wrapped
         * passphrase (docs/24 s5.2; [SqlCipher.factory]); tests pass null for plain SQLite. WAL keeps a kill mid-write safe.
         */
        fun open(context: Context, userId: Long, openHelperFactory: SupportSQLiteOpenHelper.Factory?): AronDatabase =
            Room.databaseBuilder(context.applicationContext, AronDatabase::class.java, fileName(userId))
                .openHelperFactory(IncrementalVacuumFactory(openHelperFactory)) // new files reclaim purged pages
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }
}
