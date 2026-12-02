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
 * Version 12 to 13 (D-OWNER-FOLLOW-APSIS-01): `visit_close.call_photo_uuid`, `call_photo_skip_reason_code` and `zero_sale_reason_code` (all nullable: a call closed before the
 * upgrade carries none, and its outbox row is unchanged) and the local `call_pending` table. Nothing existing moves; the direct 11 to 13 path works too.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Migration1213Test {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AronDatabase::class.java)

    private fun check(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        val wanted = setOf("call_photo_uuid", "call_photo_skip_reason_code", "zero_sale_reason_code")
        val found = HashMap<String, Int>()
        db.query("PRAGMA table_info(visit_close)").use { c -> while (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")).takeIf { it in wanted }?.let { found[it] = c.getInt(c.getColumnIndexOrThrow("notnull")) } }
        assertEquals(wanted, found.keys)
        assertTrue("nullable: a call closed before the upgrade has none", found.values.all { it == 0 })
        db.execSQL("INSERT INTO call_pending (visit_client_uuid, call_photo_uuid, call_photo_skip_reason_code, zero_sale_reason_code) VALUES ('v1', NULL, 'camera_unavailable', NULL)")
        db.query("SELECT call_photo_skip_reason_code FROM call_pending WHERE visit_client_uuid = 'v1'").use { c -> assertTrue(c.moveToFirst()); assertEquals("camera_unavailable", c.getString(0)) }
    }

    @Test fun version12To13AddsTheNullableColumnsAndTheCallPendingTable() {
        helper.createDatabase("migration-1213", 12).close()
        helper.runMigrationsAndValidate("migration-1213", 13, true).use { check(it) }
    }

    @Test fun version11To13InOneStepToo() {
        helper.createDatabase("migration-1113", 11).close()
        helper.runMigrationsAndValidate("migration-1113", 13, true).use { check(it) }
    }
}
