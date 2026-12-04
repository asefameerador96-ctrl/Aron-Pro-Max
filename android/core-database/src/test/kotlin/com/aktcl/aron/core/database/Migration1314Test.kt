package com.aktcl.aron.core.database

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aktcl.aron.contract.MemoDiscountPayload
import com.aktcl.aron.core.database.record.RecordMapping
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Version 13 to 14 (contract 1.59.0, lane promo-engine-2): `memo_discount.tier_no`, `prize_no`, `gift_id`, `prior_qty_base` and `prior_value_mtk`, all nullable. A promotion row
 * written before the upgrade keeps its values and carries none of the five; nothing else moves; the direct 12 to 14 path works too.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class Migration1314Test {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AronDatabase::class.java)

    private val added = setOf("tier_no", "prize_no", "gift_id", "prior_qty_base", "prior_value_mtk")

    private fun seed(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO memo_discount (client_uuid, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, basis_qty_base, line_no, business_date, captured_at, " +
                "captured_elapsed_ms, boot_count, clock_offset_ms, captured_offline, route_id, acting_for_user_id, bundle_version, bundle_stale, config_version) " +
                "VALUES ('d1', 'm1', 'offer', 100, 20, 7500, 9, 12, NULL, 1, '2026-12-10', '2026-12-10T04:00:00.000Z', 1, 1, NULL, 0, 5, NULL, NULL, 0, 1)",
        )
    }

    private fun check(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        val found = HashMap<String, Int>()
        db.query("PRAGMA table_info(memo_discount)").use { c -> while (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")).takeIf { it in added }?.let { found[it] = c.getInt(c.getColumnIndexOrThrow("notnull")) } }
        assertEquals(added, found.keys)
        assertTrue("nullable: a row of an older offer type has none", found.values.all { it == 0 })
        db.query("SELECT value_mtk, offer_version_id, tier_no, prize_no, gift_id, prior_qty_base, prior_value_mtk FROM memo_discount WHERE client_uuid = 'd1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(7500L, c.getLong(0)); assertEquals(12L, c.getLong(1))
            for (i in 2..6) assertTrue("the old row carries no ladder member", c.isNull(i))
        }
        db.execSQL(
            "INSERT INTO memo_discount (client_uuid, memo_client_uuid, kind, sku_id, qty_base, value_mtk, offer_id, offer_version_id, basis_qty_base, line_no, tier_no, prize_no, gift_id, prior_qty_base, " +
                "prior_value_mtk, business_date, captured_at, captured_elapsed_ms, boot_count, clock_offset_ms, captured_offline, route_id, acting_for_user_id, bundle_version, bundle_stale, config_version) " +
                "VALUES ('d2', 'm1', 'free_goods', NULL, 1, 0, 22, 1022, 60, 1, 1, NULL, 3, 0, 40000, '2026-12-10', '2026-12-10T04:00:00.000Z', 1, 1, NULL, 0, 5, NULL, NULL, 0, 1)",
        )
        db.query("SELECT tier_no, gift_id, prior_value_mtk FROM memo_discount WHERE client_uuid = 'd2'").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)); assertEquals(3L, c.getLong(1)); assertEquals(40_000L, c.getLong(2)) }
    }

    @Test fun version13To14AddsTheFiveNullableLadderColumns() {
        helper.createDatabase("migration-1314", 13).use { seed(it) }
        helper.runMigrationsAndValidate("migration-1314", 14, true).use { check(it) }
    }

    @Test fun version12To14InOneStepToo() {
        helper.createDatabase("migration-1214", 12).use { seed(it) }
        helper.runMigrationsAndValidate("migration-1214", 14, true).use { check(it) }
    }

    /**
     * The committed schema file of the current version is the one this build's database was generated from: its identity hash is the hash a fresh database writes.
     * (Schema 14 was first written by hand on a machine with no JDK; this is the check that the committed file is Room's own.)
     */
    @Test fun theCommittedSchemaOfTheCurrentVersionCarriesTheIdentityHashOfTheBuiltDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AronDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sqlite = db.openHelper.writableDatabase
            val built = sqlite.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { c -> assertTrue(c.moveToFirst()); c.getString(0) }
            val committed = context.assets.open("${AronDatabase::class.java.name}/${sqlite.version}.json").use { it.readBytes().toString(Charsets.UTF_8) }
            val hash = Json.parseToJsonElement(committed).jsonObject.getValue("database").jsonObject.getValue("identityHash").jsonPrimitive.content
            assertEquals("schemas/${sqlite.version}.json identityHash", built, hash)
        } finally { db.close() }
    }

    @Test fun aLadderRowStatesItsMembersAndAnOlderRowStatesNone() {
        val visit = "11111111-1111-4111-8111-111111111111"
        val sale = TestRows.sale(visit)
        val old = sale.discounts[0]
        val at = "2026-12-10T04:00:00.000Z"
        val json = Json { ignoreUnknownKeys = true }
        fun payload(e: com.aktcl.aron.core.database.entity.MemoDiscountEntity) =
            json.decodeFromString(MemoDiscountPayload.serializer(), Json.parseToJsonElement(RecordMapping.memoDiscount(e, visit, at).payloadJson).jsonObject.getValue("payload").toString())
        val before = payload(old)
        assertNull(before.tierNo); assertNull(before.prizeNo); assertNull(before.giftId); assertNull(before.priorQtyBase); assertNull(before.priorValueMtk)
        val gift = payload(old.copy(kind = "free_goods", skuId = null, qtyBase = 1, valueMtk = 0, basisQtyBase = 60, tierNo = 2, prizeNo = 3, giftId = 7, priorQtyBase = 12_000, priorValueMtk = 40_000))
        assertEquals(2, gift.tierNo); assertEquals(3, gift.prizeNo); assertEquals(7L, gift.giftId); assertEquals(12_000L, gift.priorQtyBase); assertEquals(40_000L, gift.priorValueMtk)
        assertEquals(60, gift.basisQtyBase); assertNull(gift.skuId); assertEquals(0L, gift.valueMtk)
    }
}
