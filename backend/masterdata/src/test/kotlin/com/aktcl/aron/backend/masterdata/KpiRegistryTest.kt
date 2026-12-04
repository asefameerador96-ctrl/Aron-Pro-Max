package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.kpi.KpiMeasures
import com.aktcl.aron.backend.platform.kpi.KpiRegistry
import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * D-KPI-REG-01..04 (T1): the KPI registry admin over HTTP with a real database. Routes asserted here: GET /v1/admin/kpi-measures, GET /v1/admin/kpi-defs, GET /v1/admin/kpi-defs/{key}
 * and PUT /v1/admin/kpi-defs/{key}: the seeded definitions, the role matrix, every validation rule (measure and filter whitelist, unit, month window, brands and SKUs, the one-slot rule),
 * If-Match, idempotency by request_uuid, the effective-dated reader, and the approval flow (pending, maker cannot decide, final approval writes, stale base is refused).
 */
class KpiRegistryTest {
    private lateinit var env: BackendAdminEnv

    // One database per test: the tests retire seeded definitions and set approval policies.
    @BeforeEach fun setUp() { env = BackendAdminEnv() }
    @AfterEach fun tearDown() = env.close()

    private fun uuid() = UUID.randomUUID().toString()
    private val reasonText = "Reason long enough to pass"
    private fun month(ahead: Long = 2) = YearMonth.now().plusMonths(ahead).toString()

    private fun body(
        key: String = "x", labelEn: String = "Label", labelBn: String = "লেবেল", measure: String = "category_volume", unit: String = "base_qty", filters: String = """{"category_codes":["match"]}""",
        roles: String = """["SR","TSO"]""", order: Int = 5, active: Boolean = true, effective: String = month(), u: String = uuid(), period: String = "month", reason: String = reasonText,
    ) = """{"request_uuid":"$u","label_en":"$labelEn","label_bn":"$labelBn","measure":"$measure","unit":"$unit","filters":$filters,"period":"$period","roles":$roles,"display_order":$order,"active":$active,"effective_month":"$effective","change_reason":"$reason"}"""

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.put(key: String, json: String, who: String = "admin1001", ifMatch: Int = 0) =
        sendA3(HttpMethod.Put, "/v1/admin/kpi-defs/$key", env.tok(who), json, mapOf("If-Match" to "\"$ifMatch\""))

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.latest(key: String): Int =
        sendA3(HttpMethod.Get, "/v1/admin/kpi-defs/$key", env.tok("admin1001")).objA3().strA3("latest_version").toInt()

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.expect(status: HttpStatusCode, key: String, json: String, who: String = "admin1001", ifMatch: Int = 0, field: String? = null, code: String? = null) {
        val r = put(key, json, who, ifMatch)
        val text = r.bodyAsText()
        assertEquals(status, r.status, text)
        if (field != null) {
            val errors = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject["errors"]?.jsonArray.orEmpty().map { it.jsonObject }
            assertTrue(errors.any { it.strA3("pointer") == field && (code == null || it.strA3("code") == code) }, "expected $field/$code in $text")
        }
    }

    @Test
    fun theSeededDefinitionsAreTheBehaviourThatWasCodeAndTheReadsHoldTheRoleMatrix() = env.app {
        val admin = env.tok("admin1001")
        val list = sendA3(HttpMethod.Get, "/v1/admin/kpi-defs", admin).objA3()
        val items = list.itemsA3()
        assertEquals(setOf("blm_bidi", "blm_lighter", "blm_match", "brand_rows", "cpr", "memo_total", "month_allocation", "volume_total"), items.map { it.strA3("key") }.toSet())
        items.forEach { assertEquals("1", it.strA3("latest_version")); assertTrue(it["scheduled"] is kotlinx.serialization.json.JsonNull); assertTrue(it["pending_approval_request_id"] is kotlinx.serialization.json.JsonNull) }
        val vol = items.single { it.strA3("key") == "volume_total" }.getValue("current").jsonObject
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement("""{"category_codes":["cigarette"]}"""), vol.getValue("filters"), "the volume total counts the cigarette SKUs only, as the code did")
        assertEquals("volume_total", vol.strA3("measure")); assertEquals("base_qty", vol.strA3("unit")); assertEquals("2000-01-01", vol.strA3("effective_from"))
        assertEquals(12, vol.getValue("roles").jsonArray.size, "every role sees it, so no figure changes")
        // The category rows keep their alphabetical order through display_order.
        assertEquals(listOf("blm_bidi", "blm_lighter", "blm_match"), items.filter { it.strA3("key").startsWith("blm_") }.sortedBy { it.getValue("current").jsonObject.strA3("display_order").toInt() }.map { it.strA3("key") })
        // As of the seed date every seeded definition is in force; a date outside 2000 to 2100 is refused.
        val early = sendA3(HttpMethod.Get, "/v1/admin/kpi-defs?as_of=2000-01-01", admin).objA3().itemsA3()
        assertTrue(early.all { it["current"] !is kotlinx.serialization.json.JsonNull && it["scheduled"] is kotlinx.serialization.json.JsonNull })
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs?as_of=1999-12-31", admin).status)
        // Reads: ADMIN, SUPERADMIN, SUPPORT; refused for the field and territory roles; unknown key 404; bad key 400; bad date 400.
        for (who in listOf("superadmin1001", "support1001")) assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs", env.tok(who)).status, who)
        for (who in listOf("tso1001", "dmo1001", "sr1001", "amo1001")) {
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs", env.tok(who)).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/kpi-measures", env.tok(who)).status, who)
            assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs/volume_total", env.tok(who)).status, who)
        }
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs", null).status)
        assertEquals(HttpStatusCode.NotFound, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs/no_such_kpi", admin).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs/Bad-Key", admin).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs?as_of=2026-13-40", admin).status)
        val one = sendA3(HttpMethod.Get, "/v1/admin/kpi-defs/volume_total", admin)
        assertEquals("\"1\"", one.headers["ETag"]); assertEquals(1, one.objA3().getValue("versions").jsonArray.size)
        // The catalogue is the fixed whitelist the form offers.
        val cat = sendA3(HttpMethod.Get, "/v1/admin/kpi-measures", env.tok("support1001")).objA3()
        assertEquals(KpiMeasures.CATALOGUE.map { it.code }, cat.getValue("measures").jsonArray.map { it.jsonObject.strA3("code") })
        assertEquals(listOf("month"), cat.getValue("periods").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(Role.entries.size, cat.getValue("roles").jsonArray.size)
        // The seed rows are what the reader returns: volume total cigarette, three category rows, everything shown to SR.
        val view = env.db.jdbi.withHandle<com.aktcl.aron.backend.platform.kpi.KpiView, Exception> { h -> KpiRegistry.view(h, LocalDate.now(), Role.SR) }
        assertEquals(setOf("cigarette"), view.single(KpiMeasures.VOLUME_TOTAL)!!.filters.categoryCodes)
        assertEquals(listOf("bidi", "lighter", "match"), view.categoryRows().map { it.first })
        assertTrue(view.single(KpiMeasures.BRAND_ROWS) != null && view.single(KpiMeasures.MEMO_TOTAL) != null && view.single(KpiMeasures.MONTH_ALLOCATION) != null && view.single(KpiMeasures.CPR_BLOCK) != null)
    }

    @Test
    fun onlyAdminAndSuperadminWriteAndEveryRuleOfTheWhitelistHolds() = env.app {
        val ok = body()
        // Role matrix of the write.
        for (who in listOf("support1001", "tso1001", "dmo1001", "sr1001", "amo1001")) expect(HttpStatusCode.Forbidden, "vk_roles", ok, who)
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Put, "/v1/admin/kpi-defs/vk_roles", null, ok, mapOf("If-Match" to "\"0\"")).status)
        // If-Match: required (400), malformed (400), stale (412).
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/kpi-defs/vk_im", env.tok("admin1001"), ok).status)
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/kpi-defs/vk_im", env.tok("admin1001"), ok, mapOf("If-Match" to "3")).status)
        expect(HttpStatusCode.PreconditionFailed, "vk_im", ok, ifMatch = 4)
        // Shape: key, unknown member, missing members, wrong types.
        expect(HttpStatusCode.BadRequest, "Bad-Key", ok)
        expect(HttpStatusCode.BadRequest, "vk_a", ok.replace("\"period\"", "\"extra\":1,\"period\""), field = "body.extra", code = "unknown_member")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "sql_expression"), field = "body.measure", code = "unknown_measure")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "volume_total", unit = "mtk", filters = "{}"), field = "body.unit", code = "unit_not_of_measure")
        expect(HttpStatusCode.BadRequest, "vk_a", body(period = "week"), field = "body.period", code = "unsupported_period")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "month_allocation", unit = "mtk", filters = """{"brand_ids":[1]}"""), field = "body.filters.brand_ids", code = "filter_not_of_measure")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "memo_total", unit = "memos", filters = """{"category_codes":["match"]}"""), field = "body.filters.category_codes", code = "filter_not_of_measure")
        expect(HttpStatusCode.BadRequest, "vk_a", body(filters = """{"category_codes":["match","bidi"]}"""), field = "body.filters.category_codes", code = "one_category_required")
        expect(HttpStatusCode.BadRequest, "vk_a", body(filters = """{"category_codes":["cigarette"]}"""), field = "body.filters.category_codes", code = "one_category_required")
        expect(HttpStatusCode.BadRequest, "vk_a", body(filters = "{}"), field = "body.filters.category_codes", code = "one_category_required")
        expect(HttpStatusCode.BadRequest, "vk_a", body(filters = """{"category_codes":["wine"]}"""), field = "body.filters.category_codes", code = "invalid_value")
        expect(HttpStatusCode.BadRequest, "vk_a", body(filters = """{"expr":"1=1"}"""), field = "body.filters.expr", code = "unknown_member")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "brand_rows", unit = "mixed", filters = """{"brand_ids":[]}"""), field = "body.filters.brand_ids", code = "length")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "brand_rows", unit = "mixed", filters = """{"brand_ids":[1,1]}"""), field = "body.filters.brand_ids", code = "duplicate")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "brand_rows", unit = "mixed", filters = """{"brand_ids":["1"]}"""), field = "body.filters.brand_ids", code = "invalid_value")
        expect(HttpStatusCode.BadRequest, "vk_a", body(roles = "[]"), field = "body.roles", code = "length")
        expect(HttpStatusCode.BadRequest, "vk_a", body(roles = """["SR","SR"]"""), field = "body.roles", code = "duplicate")
        expect(HttpStatusCode.BadRequest, "vk_a", body(roles = """["GOD"]"""), field = "body.roles", code = "invalid_value")
        expect(HttpStatusCode.BadRequest, "vk_a", body(labelEn = "  "), field = "body.label_en", code = "length")
        expect(HttpStatusCode.BadRequest, "vk_a", body(labelBn = "x".repeat(161)), field = "body.label_bn", code = "length")
        expect(HttpStatusCode.BadRequest, "vk_a", body(reason = "short"), field = "body.change_reason", code = "length")
        expect(HttpStatusCode.BadRequest, "vk_a", body(effective = "2027-13"), field = "body.effective_month", code = "invalid_month")
        expect(HttpStatusCode.BadRequest, "vk_a", ok.replace("\"display_order\":5", "\"display_order\":10000"), field = "body.display_order", code = "invalid_value")
        expect(HttpStatusCode.BadRequest, "vk_a", ok.replace("\"active\":true", "\"active\":\"yes\""), field = "body.active", code = "required")
        expect(HttpStatusCode.BadRequest, "vk_a", ok.replace("\"request_uuid\":\"", "\"request_uuid\":\"x"), field = "body.request_uuid")
        // Month window: the current and past months are refused (a month is never computed under two definitions); the next month is the earliest.
        expect(HttpStatusCode.BadRequest, "vk_a", body(effective = YearMonth.now().toString()), field = "body.effective_month", code = "must_be_a_later_month")
        expect(HttpStatusCode.BadRequest, "vk_a", body(effective = YearMonth.now().minusMonths(3).toString()), field = "body.effective_month", code = "must_be_a_later_month")
        // Brands and SKUs must exist.
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "brand_rows", unit = "mixed", filters = """{"brand_ids":[999999]}"""), field = "body.filters.brand_ids", code = "filter_not_of_measure")
        // The brand rows take no brand cut (it would break the phone's packet total), and the volume and memo totals stay active for every field role (the phone cannot tell a hidden figure from a zero).
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "brand_rows", unit = "mixed", filters = """{"brand_ids":[1]}"""), field = "body.filters.brand_ids", code = "filter_not_of_measure")
        val allRoles = """["SR","AMO","TSO","DMO","WM","TOP","NATIONAL","BRAND","ANALYST","SUPPORT","ADMIN","SUPERADMIN"]"""
        expect(HttpStatusCode.BadRequest, "volume_total", body(measure = "volume_total", unit = "base_qty", filters = """{"category_codes":["cigarette"]}""", roles = allRoles, active = false), ifMatch = 1, field = "body.active", code = "measure_required_on_phone")
        expect(HttpStatusCode.BadRequest, "volume_total", body(measure = "volume_total", unit = "base_qty", filters = """{"category_codes":["cigarette"]}""", roles = """["SR","AMO"]"""), ifMatch = 1, field = "body.roles", code = "measure_required_on_phone")
        expect(HttpStatusCode.BadRequest, "memo_total", body(measure = "memo_total", unit = "memos", filters = "{}", roles = allRoles, active = false), ifMatch = 1, field = "body.active", code = "measure_required_on_phone")
        expect(HttpStatusCode.BadRequest, "memo_total", body(measure = "memo_total", unit = "memos", filters = "{}", roles = """["TSO","SR"]"""), ifMatch = 1, field = "body.roles", code = "measure_required_on_phone")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "volume_total", unit = "base_qty", filters = """{"sku_ids":[999999]}""", roles = """["SUPPORT"]"""), field = "body.filters.sku_ids", code = "filter_not_of_measure")
        // The volume total is the cigarette total (the phone shows it in packets): no other category, no category mix, no brand or SKU cut, and the memo total takes no brand cut.
        for (f in listOf("{}", """{"category_codes":["match"]}""", """{"category_codes":["bidi"]}""", """{"category_codes":["cigarette","match"]}""")) expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "volume_total", unit = "base_qty", filters = f, roles = """["SUPPORT"]"""), field = "body.filters.category_codes", code = "cigarette_only_required")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "volume_total", unit = "base_qty", filters = """{"category_codes":["cigarette"],"brand_ids":[1]}""", roles = """["SUPPORT"]"""), field = "body.filters.brand_ids", code = "filter_not_of_measure")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "volume_total", unit = "base_qty", filters = """{"category_codes":["cigarette"],"sku_ids":[1]}""", roles = """["SUPPORT"]"""), field = "body.filters.sku_ids", code = "filter_not_of_measure")
        expect(HttpStatusCode.BadRequest, "vk_a", body(measure = "memo_total", unit = "memos", filters = """{"brand_ids":[1]}""", roles = """["SUPPORT"]"""), field = "body.filters.brand_ids", code = "filter_not_of_measure")
        assertEquals(0, env.count("SELECT count(*) FROM app.kpi_def WHERE def_key IN ('vk_a','vk_im','vk_roles')"), "a refused write leaves no key behind")
    }

    @Test
    fun aNewKeyAndARevisionAreWrittenIdempotentlyWithTheOneSlotRule() = env.app {
        val admin = "admin1001"
        val brandId = env.scalar("SELECT min(id) FROM app.product_node WHERE level = 'brand'")!!.toLong()
        val allRolesJson = """["SR","AMO","TSO","DMO","WM","TOP","NATIONAL","BRAND","ANALYST","SUPPORT","ADMIN","SUPERADMIN"]"""
        val m = month(2)
        // The one-slot rule: a second ACTIVE definition of the same category row for an overlapping role is refused; for a disjoint role it is allowed.
        expect(HttpStatusCode.Conflict, "vk_dup_match", body(filters = """{"category_codes":["match"]}""", roles = """["SR"]"""), field = "body.measure", code = "measure_in_use")
        expect(HttpStatusCode.Conflict, "vk_dup_alloc", body(measure = "month_allocation", unit = "mtk", filters = "{}", roles = """["TSO"]"""), field = "body.measure", code = "measure_in_use")
        // An inactive duplicate is fine (it shows nothing); a disjoint audience is fine.
        val u1 = uuid()
        val inactive = put("vk_inactive", body(filters = """{"category_codes":["match"]}""", roles = """["SR"]""", active = false, u = u1))
        assertEquals(HttpStatusCode.OK, inactive.status, inactive.bodyAsText()); assertEquals("committed", inactive.objA3().strA3("status"))
        // Retire the seeded volume total from next month, which frees the slot for the SUPPORT audience below.
        val retireVol = put("month_allocation", body(labelEn = "Volume", measure = "month_allocation", unit = "mtk", filters = "{}", roles = """["SR","AMO","TSO","DMO","WM","TOP","NATIONAL","BRAND","ANALYST","SUPPORT","ADMIN","SUPERADMIN"]""", order = 20, active = false, effective = month(1)), ifMatch = 1)
        assertEquals(HttpStatusCode.OK, retireVol.status, retireVol.bodyAsText())
        // Create (If-Match "0"): version 1, effective from the month, audited, readable; the old behaviour still holds for the other dates.
        val u2 = uuid()
        val create = body(measure = "month_allocation", unit = "mtk", filters = "{}", roles = """["SUPPORT"]""", effective = m, u = u2)
        val r1 = put("vk_vol_support", create)
        assertEquals(HttpStatusCode.OK, r1.status, r1.bodyAsText())
        val v1 = r1.objA3().getValue("version").jsonObject
        assertEquals("1", v1.strA3("version")); assertEquals("$m-01", v1.strA3("effective_from")); assertEquals(kotlinx.serialization.json.Json.parseToJsonElement("{}"), v1.getValue("filters"))
        assertEquals(env.ids.getValue(admin).toString(), v1.strA3("created_by")); assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'kpi_def' AND entity_id = 'vk_vol_support' AND action = 'create'"))
        // Replay: same uuid, same content and maker answers the stored version even with a stale If-Match; other content, other key and another maker are 409.
        val again = put("vk_vol_support", create, ifMatch = 7)
        assertEquals(HttpStatusCode.OK, again.status, again.bodyAsText()); assertEquals("true", again.objA3().strA3("replayed")); assertEquals(1, env.count("SELECT count(*) FROM app.kpi_def_version v JOIN app.kpi_def d ON d.id = v.kpi_def_id WHERE d.def_key = 'vk_vol_support'"))
        expect(HttpStatusCode.Conflict, "vk_vol_support", create.replace("\"display_order\":5", "\"display_order\":6"))
        expect(HttpStatusCode.Conflict, "vk_vol_other", create)
        expect(HttpStatusCode.Conflict, "vk_vol_support", create, who = "superadmin1001")
        // Revision: If-Match is the latest version; the effective month may not move back; the later write for the same month wins in the reader.
        expect(HttpStatusCode.PreconditionFailed, "vk_vol_support", body(measure = "month_allocation", unit = "mtk", filters = "{}", roles = """["SUPPORT"]""", effective = m), ifMatch = 0)
        expect(HttpStatusCode.BadRequest, "vk_vol_support", body(measure = "month_allocation", unit = "mtk", filters = "{}", roles = """["SUPPORT"]""", effective = month(1)), ifMatch = 1, field = "body.effective_month", code = "before_latest_version")
        val r2 = put("vk_vol_support", body(measure = "month_allocation", unit = "mtk", filters = "{}", roles = """["SUPPORT"]""", effective = m, order = 9), who = "superadmin1001", ifMatch = 1)
        assertEquals(HttpStatusCode.OK, r2.status, r2.bodyAsText()); assertEquals("2", r2.objA3().getValue("version").strA3("version"))
        val atM = LocalDate.parse("$m-15")
        val view = env.db.jdbi.withHandle<com.aktcl.aron.backend.platform.kpi.KpiView, Exception> { h -> KpiRegistry.view(h, atM, Role.SUPPORT) }
        assertEquals(9, view.single(KpiMeasures.MONTH_ALLOCATION)!!.displayOrder, "the later write of the same month wins")
        assertEquals(2, view.single(KpiMeasures.MONTH_ALLOCATION)!!.version)
        // Before the retirement month the seeded definition (the allocation) is still the one in force; the list shows the scheduled version.
        val before = env.db.jdbi.withHandle<com.aktcl.aron.backend.platform.kpi.KpiView, Exception> { h -> KpiRegistry.view(h, LocalDate.parse("${month(1)}-01").minusDays(1), Role.SUPPORT) }
        assertNull(before.defs.firstOrNull { it.key == "vk_vol_support" }, "not in force before its month")
        assertEquals("month_allocation", before.single(KpiMeasures.MONTH_ALLOCATION)!!.key)
        val item = sendA3(HttpMethod.Get, "/v1/admin/kpi-defs", env.tok(admin)).objA3().itemsA3().single { it.strA3("key") == "vk_vol_support" }
        assertEquals("2", item.strA3("latest_version")); assertTrue(item["current"] is kotlinx.serialization.json.JsonNull); assertEquals("2", item.getValue("scheduled").jsonObject.strA3("version"))
        assertEquals(2, sendA3(HttpMethod.Get, "/v1/admin/kpi-defs/vk_vol_support", env.tok(admin)).objA3().getValue("versions").jsonArray.size)
        // Retiring is a version with active = false (nothing is deleted); the retired key frees the slot.
        val retire = put("blm_match", body(labelEn = "Match", filters = """{"category_codes":["match"]}""", roles = """["SR","AMO","TSO","DMO","WM","TOP","NATIONAL","BRAND","ANALYST","SUPPORT","ADMIN","SUPERADMIN"]""", order = 3, active = false, effective = month(3)), ifMatch = 1)
        assertEquals(HttpStatusCode.OK, retire.status, retire.bodyAsText())
        assertEquals(2, env.count("SELECT count(*) FROM app.kpi_def_version v JOIN app.kpi_def d ON d.id = v.kpi_def_id WHERE d.def_key = 'blm_match'"))
        val past = env.db.jdbi.withHandle<com.aktcl.aron.backend.platform.kpi.KpiView, Exception> { h -> KpiRegistry.view(h, LocalDate.parse("${month(3)}-10"), Role.SR) }
        assertFalse(past.categoryRows().any { it.first == "match" }, "retired from its month")
        assertTrue(env.db.jdbi.withHandle<com.aktcl.aron.backend.platform.kpi.KpiView, Exception> { h -> KpiRegistry.view(h, LocalDate.parse("${month(3)}-10").minusMonths(1), Role.SR) }.categoryRows().any { it.first == "match" }, "still shown before")
        // Brand rows take no brand cut; the one-slot rule also covers them for the same roles.
        expect(HttpStatusCode.BadRequest, "vk_brands2", body(measure = "brand_rows", unit = "mixed", filters = """{"brand_ids":[$brandId]}""", roles = """["SR"]"""), field = "body.filters.brand_ids", code = "filter_not_of_measure")
        expect(HttpStatusCode.Conflict, "vk_brands2", body(measure = "brand_rows", unit = "mixed", filters = "{}", roles = allRolesJson), field = "body.measure", code = "measure_in_use")
        // Brand rows stay shown to every field and dashboard role; a key keeps its measure (the two-step bypass: retire cpr, then turn volume_total into a cpr row).
        expect(HttpStatusCode.BadRequest, "brand_rows", body(measure = "brand_rows", unit = "mixed", filters = "{}", roles = allRolesJson, active = false), ifMatch = 1, field = "body.active", code = "measure_required_on_phone")
        expect(HttpStatusCode.BadRequest, "brand_rows", body(measure = "brand_rows", unit = "mixed", filters = "{}", roles = """["SR","AMO","TSO"]"""), ifMatch = 1, field = "body.roles", code = "measure_required_on_phone")
        expect(HttpStatusCode.BadRequest, "memo_total", body(measure = "memo_total", unit = "memos", filters = "{}", roles = """["SR","AMO","TSO","DMO"]"""), ifMatch = 1, field = "body.roles", code = "measure_required_on_phone")
        val retireCpr = put("cpr", body(labelEn = "CPR", measure = "cpr_block", unit = "bp", filters = "{}", roles = allRolesJson, active = false, effective = month(4)), ifMatch = 1)
        assertEquals(HttpStatusCode.OK, retireCpr.status, retireCpr.bodyAsText())
        expect(HttpStatusCode.BadRequest, "volume_total", body(measure = "cpr_block", unit = "bp", filters = "{}", roles = allRolesJson, effective = month(4)), ifMatch = 1, field = "body.measure", code = "measure_immutable")
        expect(HttpStatusCode.BadRequest, "memo_total", body(measure = "category_volume", unit = "base_qty", filters = """{"category_codes":["lighter"]}""", roles = allRolesJson, effective = month(4)), ifMatch = 1, field = "body.measure", code = "measure_immutable")
    }

    @Test
    fun underAMakerCheckerPolicyTheVersionWaitsForTheCheckerAndIsWrittenByTheFinalApproval() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        fun policyJson(levels: String) = """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":$levels,"change_reason":"$reasonText"}"""
        val v0 = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$KPI_DEF_SUBJECT", sup).objA3().strA3("latest_version").toInt()
        val pol = sendA3(HttpMethod.Put, "/v1/admin/approval-policies/$KPI_DEF_SUBJECT", sup, policyJson("""[{"roles":["SUPERADMIN","DMO"]}]"""), mapOf("If-Match" to "\"$v0\""))
        assertEquals(HttpStatusCode.OK, pol.status, pol.bodyAsText())
        try {
            val u = uuid()
            val json = body(labelEn = "Pending bidi", filters = """{"category_codes":["bidi"]}""", roles = """["SUPPORT"]""", active = false, u = u, effective = month(4))
            val r = put("vk_appr", json)
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            val o = r.objA3()
            assertEquals("pending_approval", o.strA3("status")); assertTrue(o["version"] is kotlinx.serialization.json.JsonNull); assertEquals(u, o.strA3("approval_request_uuid"))
            val reqId = o.strA3("approval_request_id")
            assertEquals(0, env.count("SELECT count(*) FROM app.kpi_def WHERE def_key = 'vk_appr'"), "nothing is written before the final approval")
            // A retry is the same request; the list shows the pending request; the detail carries a summary.
            assertEquals(reqId, put("vk_appr", json).objA3().strA3("approval_request_id")); assertEquals(1, env.count("SELECT count(*) FROM app.approval_request WHERE request_uuid = '$u'"))
            val detail = sendA3(HttpMethod.Get, "/v1/admin/approvals/$reqId", sup).objA3()
            assertEquals("vk_appr", detail.getValue("summary").strA3("key")); assertEquals("true", detail.getValue("summary").strA3("new"))
            // Another content under the same uuid is refused; the maker cannot decide their own request.
            expect(HttpStatusCode.Conflict, "vk_appr", json.replace("\"display_order\":5", "\"display_order\":7"))
            assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/approvals/$reqId/decide", admin, """{"decision_uuid":"${uuid()}","decision":"approve"}""").status)
            // A rejection writes nothing.
            val rejectUuid = uuid()
            val rej = put("vk_rej", body(filters = """{"category_codes":["match"]}""", roles = """["SUPPORT"]""", active = false, u = rejectUuid, effective = month(4)))
            val rejId = rej.objA3().strA3("approval_request_id")
            assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Post, "/v1/admin/approvals/$rejId/decide", sup, """{"decision_uuid":"${uuid()}","decision":"reject","comment":"Not wanted at all"}""").status)
            assertEquals(0, env.count("SELECT count(*) FROM app.kpi_def WHERE def_key = 'vk_rej'"))
            // The checker approves: the version is written in the same transaction, attributed to the maker, linked to the request, audited.
            val ok = sendA3(HttpMethod.Post, "/v1/admin/approvals/$reqId/decide", sup, """{"decision_uuid":"${uuid()}","decision":"approve"}""")
            assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText()); assertEquals("approved", ok.objA3().strA3("status"))
            assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT v.created_by FROM app.kpi_def_version v JOIN app.kpi_def d ON d.id = v.kpi_def_id WHERE d.def_key = 'vk_appr'"))
            assertEquals(reqId, env.scalar("SELECT v.approval_request_id FROM app.kpi_def_version v JOIN app.kpi_def d ON d.id = v.kpi_def_id WHERE d.def_key = 'vk_appr'"))
            assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'kpi_def' AND entity_id = 'vk_appr' AND action = 'create'"))
            // After the commit a replay of the same PUT answers the stored version (not a second one).
            val replay = put("vk_appr", json, ifMatch = 0).objA3()
            assertEquals("committed", replay.strA3("status")); assertEquals("true", replay.strA3("replayed"))
            assertEquals(1, env.count("SELECT count(*) FROM app.kpi_def_version v JOIN app.kpi_def d ON d.id = v.kpi_def_id WHERE d.def_key = 'vk_appr'"))
            // A stale base is refused at the decision: request a revision, then let another version land first through a second request that is approved first.
            val a = put("vk_appr", body(labelEn = "Rev A", filters = """{"category_codes":["bidi"]}""", roles = """["SUPPORT"]""", active = false, effective = month(4), order = 1), ifMatch = 1).objA3().strA3("approval_request_id")
            val stale = sendA3(HttpMethod.Get, "/v1/admin/approvals/$a", sup).objA3()
            assertEquals("pending", stale.strA3("status"))
            env.exec("INSERT INTO app.kpi_def_version (kpi_def_id, version, effective_from, label_en, label_bn, measure_code, unit, filters, period, roles, display_order, active, change_reason, request_uuid, content_sha256) " +
                "SELECT id, 2, date '${month(4)}-01', 'Moved', 'x', 'category_volume', 'base_qty', '{\"category_codes\":[\"bidi\"]}', 'month', ARRAY['SUPPORT'], 1, false, 'A concurrent change for the test', '${uuid()}', '\\x00' FROM app.kpi_def WHERE def_key = 'vk_appr'")
            val refused = sendA3(HttpMethod.Post, "/v1/admin/approvals/$a/decide", sup, """{"decision_uuid":"${uuid()}","decision":"approve"}""")
            assertEquals(HttpStatusCode.Conflict, refused.status, refused.bodyAsText())
            assertEquals(2, env.count("SELECT count(*) FROM app.kpi_def_version v JOIN app.kpi_def d ON d.id = v.kpi_def_id WHERE d.def_key = 'vk_appr'"), "a refused approval changes nothing")
        } finally {
            val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/$KPI_DEF_SUBJECT", sup).objA3().strA3("latest_version").toInt()
            assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/approval-policies/$KPI_DEF_SUBJECT", sup, """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"$reasonText"}""", mapOf("If-Match" to "\"$v\"")).status)
        }
    }

    private companion object { const val KPI_DEF_SUBJECT = "kpi_def_commit" }
}
