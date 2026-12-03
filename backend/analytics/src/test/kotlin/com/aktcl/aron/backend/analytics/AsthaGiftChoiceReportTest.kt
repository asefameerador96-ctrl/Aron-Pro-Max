package com.aktcl.aron.backend.analytics

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The Astha Gift Choice Report (WEB-S-46, D-MONEY-06) on astha_gift_extra.sql: one row per enrolled outlet and quarter, the Gift Status yes/no filter, scope from the token, no phone numbers. */
class AsthaGiftChoiceReportTest : ReportFixture() {
    override val extraSql: String get() = javaClass.classLoader.getResourceAsStream("astha_gift_extra.sql")!!.bufferedReader().readText()

    private fun october(extra: String = "") = """{"period":{"from":"2026-10-01","to":"2026-10-31"},"output":{"format":"json","page_size":500}$extra}"""
    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.ok(userId: Long, role: Role, body: String, pii: Boolean = false): JsonObject {
        val r = run(userId, role, "astha-gift-choice", body, pii = pii)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return r.result()
    }
    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.codes(userId: Long, role: Role, extra: String = "") = ok(userId, role, october(extra)).rows().map { it.str("outlet_code")!! }

    @Test
    fun oneRowPerEnrolledOutletAndQuarterWithItsGiftAndLock() = app {
        val res = ok(10, Role.ANALYST, october())
        val rows = res.rows().associateBy { it.str("outlet_code") }
        assertEquals(listOf("O1", "O4", "O5"), res.rows().map { it.str("outlet_code")!! }, "the enrolled outlets only (O3 is not enrolled), ordered by territory, route and outlet")
        assertEquals(setOf("2026-Q4"), res.rows().map { it.str("quarter")!! }.toSet(), "an October period is the fourth quarter only")
        val o1 = rows.getValue("O1")
        assertEquals("Hotpot", o1.str("gift")); assertEquals("gold", o1.str("tier")); assertEquals("Yes", o1.str("locked")); assertEquals("R1", o1.str("route_code")); assertEquals("T1", o1.str("territory_code"))
        assertEquals("Feature Phone", rows.getValue("O5").str("gift")); assertEquals("No", rows.getValue("O5").str("locked"))
        val o4 = rows.getValue("O4")
        assertEquals(null, o4.str("gift"), "no choice yet: an empty gift"); assertEquals(null, o4.str("chosen_at")); assertEquals("silver", o4.str("tier")); assertEquals("No", o4.str("locked"))
    }

    @Test
    fun theGiftStatusFilterSplitsChosenFromNotYet() = app {
        assertEquals(listOf("O1", "O5"), codes(10, Role.ANALYST, ""","gift_status":"yes""""))
        assertEquals(listOf("O4"), codes(10, Role.ANALYST, ""","gift_status":"no""""))
        assertEquals(listOf("O1", "O4", "O5"), codes(10, Role.ANALYST, ""","gift_status":"all""""))
        assertEquals(HttpStatusCode.BadRequest, run(10, Role.ANALYST, "astha-gift-choice", october(""","gift_status":"maybe"""")).status)
    }

    @Test
    fun aPeriodAcrossTwoQuartersGivesAnOutletARowPerQuarter() = app {
        val res = ok(10, Role.ANALYST, """{"period":{"from":"2026-08-01","to":"2026-10-31"},"output":{"format":"json","page_size":500}}""")
        val o5 = res.rows().filter { it.str("outlet_code") == "O5" }
        assertEquals(listOf("2026-Q3", "2026-Q4"), o5.map { it.str("quarter")!! }.sorted()); assertEquals(setOf("Hotpot", "Feature Phone"), o5.map { it.str("gift")!! }.toSet())
        assertEquals(1, res.rows().count { it.str("outlet_code") == "O1" && it.str("quarter") == "2026-Q3" && it.str("gift") == null }, "O1 had no choice for the third quarter")
    }

    @Test
    fun scopeComesFromTheTokenAndNoPhoneNumberIsCarried() = app {
        assertEquals(listOf("O1", "O4"), codes(11, Role.TSO), "the TSO of zone 1 reads its own outlets")
        assertEquals(listOf("O5"), codes(14, Role.TSO), "the TSO of zone 2 reads its own")
        assertEquals(HttpStatusCode.Forbidden, run(10, Role.BRAND, "astha-gift-choice", october()).status)
        val res = ok(10, Role.ANALYST, october(), pii = true)
        fun keys(r: JsonObject) = (r["columns"] as JsonArray).map { it.jsonObject.str("key")!! }
        assertFalse(keys(res).any { it.contains("mobile") || it.contains("phone") || it.contains("contact") }, "no phone number even with the reveal window")
        assertFalse(res.rows().any { r -> r.keys.any { it.contains("mobile") || it.contains("contact") } })
    }

    @Test
    fun theQuarterLabelsOfAPeriodFollowTheConfiguredStartMonth() {
        assertEquals(listOf("2026-Q4"), AsthaGiftChoiceReport.quarters(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31), 1))
        assertEquals(listOf("2026-Q3", "2026-Q4"), AsthaGiftChoiceReport.quarters(LocalDate.of(2026, 9, 30), LocalDate.of(2026, 10, 1), 1))
        assertEquals(1, AsthaGiftChoiceReport.quarters(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31), 4).size)
    }
}
