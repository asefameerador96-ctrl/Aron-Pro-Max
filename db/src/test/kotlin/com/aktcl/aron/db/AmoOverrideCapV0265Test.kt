package com.aktcl.aron.db

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import kotlin.test.Test
import kotlin.test.assertEquals

/** V0265 (lane amo-app, D-AMO-OVERRIDE-CAP-01): the AMO daily Manual Override limit is a registered, GUI-editable key with default 10. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AmoOverrideCapV0265Test {
    private lateinit var db: TestDatabase

    @BeforeAll
    fun setUp() { db = TestPostgres.createDatabase().migrated() }

    @AfterAll
    fun tearDown() = db.close()

    @Test
    fun theManualOverrideCapIsRegisteredWithDefaultTenAndTheRangeThePhoneAccepts() = db.connect().use { c ->
        val k = "cfg.amo.manual_override_max_per_day"
        assertEquals("10", c.scalar("SELECT default_value::text FROM app.cfg_key WHERE key = '$k'"))
        assertEquals("int", c.scalar("SELECT value_type FROM app.cfg_key WHERE key = '$k'"))
        assertEquals("0", c.scalar("SELECT bounds->>'min' FROM app.cfg_key WHERE key = '$k'"))
        assertEquals("100", c.scalar("SELECT bounds->>'max' FROM app.cfg_key WHERE key = '$k'"))
        assertEquals("{global,territory,zone}", c.scalar("SELECT scope_levels::text FROM app.cfg_key WHERE key = '$k'"))
        assertEquals("device", c.scalar("SELECT delivery FROM app.cfg_key WHERE key = '$k'"))
        assertEquals("cfg.edit.field", c.scalar("SELECT editor_permission FROM app.cfg_key WHERE key = '$k'"))
    }
}
