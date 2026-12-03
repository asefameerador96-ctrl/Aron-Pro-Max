package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.AsthaQuarter
import com.aktcl.aron.backend.sync.BundleProgrammes
import com.aktcl.aron.backend.sync.ValueNetOfDiscount
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * D-MONEY-05 (rows 45 and 58): the Astha value achieved net of the offer discount, behind `cfg.kpi.value_net_of_discount` (default false). On astha_report_extra.sql memo a1 at O1 is SKU1 x20 at 800 =
 * 16 000 gross with an offer of 1 600 priced on the line and an entire-memo offer of 500 on no line; memo a4 at O4 is 5 000 gross on its cigarette line with only an entire-memo offer of 1 000.
 * Switch off: byte-identical to before (gross). Switch on: gross 16 000 less the 1 600 on the line = 14 400; the memo-level offers are left out (O4 stays 5 000).
 */
class AsthaValueNetTest : ReportFixture() {
    override val extraSql: String get() = javaClass.classLoader.getResourceAsStream("astha_report_extra.sql")!!.bufferedReader().readText()

    private fun valueOf(outlet: String): Long = fresh.db.jdbi.withHandle<Long, Exception> { h ->
        val route = h.createQuery("SELECT route_id FROM app.outlet WHERE code = :c").bind("c", outlet).mapTo(Long::class.java).one()
        val id = h.createQuery("SELECT id FROM app.outlet WHERE code = :c").bind("c", outlet).mapTo(Long::class.java).one()
        BundleProgrammes.asthaTargets(h, listOf(route), listOf(id), AsthaQuarter.of(day, 1), Instant.now())
            .filter { it["outlet_id"]?.jsonPrimitive?.content == id.toString() && it["brand_id"]?.jsonPrimitive?.content != "null" }
            .sumOf { (it as JsonObject)["value_achieved_mtk"]!!.jsonPrimitive.content.toLong() }
    }

    private fun endSwitch() = fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.cfg_value SET effective_to = TIMESTAMPTZ '2026-02-01T00:00:00Z' WHERE key = 'cfg.kpi.value_net_of_discount'") }

    private fun setSwitch(on: Boolean) = fresh.db.jdbi.useHandle<Exception> { h ->
        h.execute("INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT max(config_version) + 1, 'change', (SELECT id FROM app.app_user WHERE username = 'aron.system'), 'value net test' FROM app.cfg_version")
        h.execute("INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, reason) SELECT 'cfg.kpi.value_net_of_discount', 'global', 0, '$on'::jsonb, TIMESTAMPTZ '2026-01-01T00:00:00Z', max(config_version), 'test' FROM app.cfg_version")
    }

    @Test
    fun switchOffTheValueIsTheGrossAndSwitchOnItIsGrossLessTheOfferOnTheLine() {
        assertFalse(fresh.db.jdbi.withHandle<Boolean, Exception> { ValueNetOfDiscount.on(it) }, "off by default: the registry default is false")
        assertEquals(16_000L, valueOf("O1"), "off: gross, the offers change nothing (D-LOY-API-10)")
        assertEquals(5_000L, valueOf("O4"))
        setSwitch(true)
        assertTrue(fresh.db.jdbi.withHandle<Boolean, Exception> { ValueNetOfDiscount.on(it) })
        assertEquals(14_400L, valueOf("O1"), "on: 16 000 gross less the 1 600 priced on the line; the 500 entire-memo offer is on no line and is left out")
        assertEquals(5_000L, valueOf("O4"), "a memo-level offer only: unchanged")
        endSwitch()
        assertEquals(16_000L, valueOf("O1"), "the setting ended: back to the default, byte-identical to before")
    }

    @Test
    fun aVoidedOfferDoesNotCountAndTheSwitchParsesStrictly() {
        assertEquals(false, ValueNetOfDiscount.valueOf(null)); assertEquals(false, ValueNetOfDiscount.valueOf("\"yes\"")); assertEquals(false, ValueNetOfDiscount.valueOf("1")); assertEquals(true, ValueNetOfDiscount.valueOf("true"))
        fresh.db.jdbi.useHandle<Exception> { it.execute("UPDATE app.memo_discount SET voided_at = now() WHERE line_no = 1 AND kind = 'offer'") }
        setSwitch(true)
        try {
            assertEquals(16_000L, valueOf("O1"), "the only line offer is voided: nothing to take off")
        } finally { endSwitch() }
    }
}
