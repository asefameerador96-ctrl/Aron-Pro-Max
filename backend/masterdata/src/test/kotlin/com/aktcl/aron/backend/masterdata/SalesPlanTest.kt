package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.contract.Role
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import kotlin.test.Test
import kotlin.test.assertEquals

/** Reconcile row 9 (D-WEBPORTAL-01): `GET/PUT /v1/admin/sales-plans/{zone_id}`: TSO in own zones, effective-dated replace, replay, audit. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SalesPlanTest {
    private lateinit var env: AdminEnv

    @BeforeAll fun setUp() { env = AdminEnv() }
    @AfterAll fun tearDown() = env.close()

    private val tso get() = env.token("tso1001", Role.TSO)
    private val otherTso get() = env.token("tso2001", Role.TSO)
    private val admin get() = env.token("admin1001", Role.ADMIN)
    private fun zone() = env.sql("SELECT id FROM app.zone WHERE code = 'Z-MIR'")!!.toLong()
    private fun skus(n: Int) = env.sql("SELECT string_agg(id::text, ',' ORDER BY id) FROM (SELECT id FROM app.sku ORDER BY id LIMIT $n) s")!!.split(",").map { it.toLong() }
    private fun put(from: Any, ids: List<Long>, reason: String? = "Sales plan for the new month") =
        """{"valid_from":"$from","sku_ids":[${ids.joinToString(",")}]${reason?.let { ""","change_reason":"$it"""" } ?: ""}}"""
    private fun kr(o: kotlinx.serialization.json.JsonObject) = (o.arr("sku_ids")).map { it.jsonPrimitive.content.toLong() }

    @Test
    fun tsoSavesOwnZoneEffectiveDatedAndReplayChangesNothing() = env.app {
        val z = zone(); val s = skus(4)
        env.exec("DELETE FROM app.sales_plan WHERE zone_id = $z")
        val d1 = env.workingDay(1)
        val r1 = sendA1(HttpMethod.Put, "/admin/sales-plans/$z", tso, put(d1, s.take(3)))
        assertEquals(HttpStatusCode.OK, r1.status)
        assertEquals(s.take(3).sorted(), kr(r1.objA1()))
        assertEquals(3, env.count("SELECT count(*) FROM app.sales_plan WHERE zone_id = $z"))
        assertEquals(1, env.audit("sales_plan", z, "replace"))
        // A replay of the same body changes nothing: no new row ids, no second audit row.
        val ids = env.sql("SELECT string_agg(id::text, ',' ORDER BY id) FROM app.sales_plan WHERE zone_id = $z")
        val r2 = sendA1(HttpMethod.Put, "/admin/sales-plans/$z", tso, put(d1, s.take(3)))
        assertEquals(HttpStatusCode.OK, r2.status)
        assertEquals(kr(r1.objA1()), kr(r2.objA1()))
        assertEquals(ids, env.sql("SELECT string_agg(id::text, ',' ORDER BY id) FROM app.sales_plan WHERE zone_id = $z"))
        assertEquals(1, env.audit("sales_plan", z, "replace"))
        // Nothing is in force before the first date; from it the three SKUs are.
        assertEquals(0, kr(sendA1(HttpMethod.Get, "/admin/sales-plans/$z?valid_on=${env.today}", tso).objA1()).size)
        assertEquals(3, kr(sendA1(HttpMethod.Get, "/admin/sales-plans/$z?valid_on=$d1", tso).objA1()).size)
        // A later replacement drops one SKU and adds another from d2; the d1 rows are closed at d2, the kept SKUs stay open.
        val d2 = env.workingDay(3)
        val next = listOf(s[0], s[1], s[3])
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", tso, put(d2, next)).status)
        assertEquals(s.take(3).sorted(), kr(sendA1(HttpMethod.Get, "/admin/sales-plans/$z?valid_on=$d1", tso).objA1()))
        assertEquals(next.sorted(), kr(sendA1(HttpMethod.Get, "/admin/sales-plans/$z?valid_on=$d2", tso).objA1()))
        assertEquals("$d2", env.sql("SELECT valid_to::text FROM app.sales_plan WHERE zone_id = $z AND sku_id = ${s[2]}"))
        assertEquals(1, env.count("SELECT count(*) FROM app.sales_plan WHERE zone_id = $z AND sku_id = ${s[0]}"), "a kept open SKU is not split")
        // The past is not rewritten, the reason is mandatory, an unknown SKU is refused, and a refused write changes nothing.
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", tso, put(env.today.minusDays(1), s)).status)
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", tso, put(d2, s, reason = null)).status)
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", tso, put(d2, s + 99999999L)).status)
        assertEquals(next.sorted(), kr(sendA1(HttpMethod.Get, "/admin/sales-plans/$z?valid_on=$d2", tso).objA1()))
    }

    @Test
    fun scopeIsFromTheTokenAndRolesAreChecked() = env.app {
        val z = zone(); val s = skus(2)
        val before = env.count("SELECT count(*) FROM app.sales_plan WHERE zone_id = $z")
        // A TSO of another territory cannot read or write this zone; support cannot write; an unknown zone is 404.
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", otherTso, put(env.workingDay(5), s)).status)
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Get, "/admin/sales-plans/$z", otherTso).status)
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", env.token("support1001", Role.SUPPORT), put(env.workingDay(5), s)).status)
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Put, "/admin/sales-plans/99999999", admin, put(env.workingDay(5), s)).status)
        assertEquals(before, env.count("SELECT count(*) FROM app.sales_plan WHERE zone_id = $z"))
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Put, "/admin/sales-plans/$z", admin, put(env.workingDay(6), s)).status)
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Get, "/admin/sales-plans/$z", tso).status)
    }
}
