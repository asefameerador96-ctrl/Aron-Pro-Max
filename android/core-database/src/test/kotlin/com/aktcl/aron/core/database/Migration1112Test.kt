package com.aktcl.aron.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Version 11 to 12 (D-GEOCALL-01, -03; contract 1.37.0): `outlet.force_sale_max_m` (an outlet already on the phone keeps its row and takes the default 1000, the limit an
 * older server implies) and `visit_close.connection_json` (nullable: a call closed before the upgrade carries no facts). Nothing existing moves; the direct 10 to 12 path
 * works too: a phone that skipped a release must still arrive.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Migration1112Test {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AronDatabase::class.java)

    private fun seed(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            """INSERT INTO outlet (outlet_id, route_id, code, name, name_bn, name_sort_key, owner_name, contact_number, lat, lng, location_confirmed, provisional_lat, provisional_lng,
                                   cluster_id, cluster_name, channel, sub_channel_id, geo_class, status, price_type, outlet_kind, radius_m, max_accuracy_m, visit_sequence,
                                   open_due_mtk, open_due_as_of, programme_flags_json, pending_request)
               VALUES (50001, 10231, 'DHK-344-003', 'Rahim Store', NULL, 'rahim store', 'Rahim', NULL, 23.7938, 90.4042, 1, NULL, NULL,
                       9, 'Gulshan', 'GT', NULL, NULL, 'active', 'outlet', 'retail', 100, 50, 1, 0, NULL, '[]', 0)""",
        )
    }

    private fun check(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.query("SELECT name, radius_m, force_sale_max_m FROM outlet WHERE outlet_id = 50001").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Rahim Store", c.getString(0)); assertEquals(100, c.getInt(1))
            assertEquals("an outlet already on the phone takes the default outer limit", 1000, c.getInt(2))
        }
        db.execSQL("UPDATE outlet SET force_sale_max_m = 300 WHERE outlet_id = 50001")
        db.query("SELECT force_sale_max_m FROM outlet").use { c -> assertTrue(c.moveToFirst()); assertEquals(300, c.getInt(0)) }
        db.query("PRAGMA table_info(visit_close)").use { c ->
            var found = false
            while (c.moveToNext()) if (c.getString(c.getColumnIndexOrThrow("name")) == "connection_json") {
                found = true
                assertEquals("nullable: a call closed before the upgrade has no facts", 0, c.getInt(c.getColumnIndexOrThrow("notnull")))
            }
            assertTrue(found)
        }
    }

    @Test fun version11To12KeepsOutletsAndAddsTheLimitWithItsDefaultAndTheNullableConnectionColumn() {
        helper.createDatabase("migration-1112", 11).use { seed(it) }
        helper.runMigrationsAndValidate("migration-1112", 12, true).use { check(it) }
    }

    @Test fun version10To12InOneStepKeepsThemToo() {
        helper.createDatabase("migration-1012", 10).use { seed(it) }
        helper.runMigrationsAndValidate("migration-1012", 12, true).use { check(it) }
    }
}
