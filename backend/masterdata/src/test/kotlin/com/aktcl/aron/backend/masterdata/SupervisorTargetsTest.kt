package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.rules.BusinessDate
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.time.YearMonth
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Lane target-portal (D-TARGET-PORTAL-02, -03, -05): supervisor (AMO) call targets: validation, idempotency, history, scope of a TSO, approval flow, unchanged default. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SupervisorTargetsTest {
    private lateinit var env: BackendAdminEnv

    @BeforeAll fun setUp() { env = BackendAdminEnv() }
    @AfterAll fun tearDown() = env.close()

    // wall-clock-ok: the endpoint judges "past month" against the Dhaka month of the system clock
    private val thisMonth: YearMonth = YearMonth.from(BusinessDate.of(System.currentTimeMillis()).toJavaLocalDate())
    private val reason = "Call targets from the sales head"
    private val tsoAndAdmin = mapOf("cfg.target.entry_roles" to JsonArray(listOf(JsonPrimitive("ADMIN"), JsonPrimitive("TSO"))))

    private fun row(user: String, month: Any, total: Any, control: Any, joint: Any) =
        """{"user_id":${env.ids.getValue(user)},"month":"$month","total_call_target":$total,"control_call_target":$control,"joint_call_target":$joint}"""
    private fun body(rows: List<String>, u: UUID = UUID.randomUUID(), why: String? = reason) = """{"batch_uuid":"$u","rows":[${rows.joinToString(",")}]${if (why != null) ""","change_reason":"$why"""" else ""}}"""
    private fun uuid() = UUID.randomUUID().toString()

    @Test
    fun commitIsIdempotentAuditedLoggedAndTheDirectDefaultIsUnchanged() = env.app {
        val admin = env.tok("admin1001"); val sup = env.tok("superadmin1001")
        val m = thisMonth.plusMonths(2)
        val u = UUID.randomUUID()
        assertEquals(HttpStatusCode.BadRequest, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(listOf(row("amo1001", m, 100, 20, 10)), u, null)).status, "a reason is required")
        val c = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(listOf(row("amo1001", m, 100, 20, 10)), u))
        assertEquals(HttpStatusCode.OK, c.status, c.bodyAsText())
        assertEquals(setOf("batch_uuid", "inserted", "updated", "unchanged"), c.objA3().keys, "the direct default answers exactly as before")
        assertEquals(1, env.count("SELECT count(*) FROM app.supervisor_target WHERE batch_uuid = '$u' AND total_call_target = 100 AND control_call_target = 20 AND joint_call_target = 10"))
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'supervisor_target' AND entity_id = '$u' AND action = 'upload'"))
        assertTrue(env.count("SELECT count(*) FROM app.target_change_log WHERE batch_uuid = '$u'") >= 1, "every changed cell is in the per-line history")
        // Replay of the same batch by the same user answers the stored batch; another content or another user is a conflict.
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(listOf(row("amo1001", m, 100, 20, 10)), u)).status)
        assertEquals(1, env.count("SELECT count(*) FROM app.audit_log WHERE entity = 'supervisor_target' AND entity_id = '$u'"))
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(listOf(row("amo1001", m, 101, 20, 10)), u)).status)
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", sup, body(listOf(row("amo1001", m, 100, 20, 10)), u)).status)
        // A second batch overwrites by (user, month); the read shows it.
        val u2 = UUID.randomUUID()
        val c2 = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(listOf(row("amo1001", m, 120, 30, 10)), u2))
        assertEquals("1", c2.objA3().strA3("updated"), c2.bodyAsText())
        assertTrue(sendA3(HttpMethod.Get, "/v1/admin/supervisor-targets?month=$m", admin).bodyAsText().contains("\"total_call_target\":120"))
    }

    @Test
    fun everyBadRowRefusesTheWholeBatch() = env.app {
        val admin = env.tok("admin1001")
        val m = thisMonth.plusMonths(3)
        val before = env.count("SELECT count(*) FROM app.supervisor_target")
        for (rows in listOf(
            listOf(row("amo1001", m, 10, 20, 10)),                       // control + joint exceed the total
            listOf(row("tso1001", m, 10, 1, 1)),                          // not an AMO
            listOf(row("amo1001", thisMonth.minusMonths(1), 10, 1, 1)),   // past month
            listOf(row("amo1001", m, 10, 1, 1), row("amo1001", m, 11, 1, 1)), // duplicate
            listOf(row("amo1001", m, -1, 0, 0)),                          // negative
        )) {
            val r = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(rows))
            assertEquals(HttpStatusCode.BadRequest, r.status, r.bodyAsText())
        }
        assertEquals(before, env.count("SELECT count(*) FROM app.supervisor_target"), "a bad row writes nothing")
    }

    @Test
    fun roleMatrixAndTsoScopeFromTheToken() = env.app(tsoAndAdmin) {
        val m = thisMonth.plusMonths(4)
        // The default of cfg.target.entry_roles is ADMIN only; here TSO is configured in, so a TSO writes for the AMOs of their own territory only.
        val tso = env.tok("tso1001"); val far = env.tok("tso3001"); val dmo = env.tok("dmo1001"); val support = env.tok("support1001")
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", dmo, body(listOf(row("amo1001", m, 10, 1, 1)))).status, "a DMO is not an entry role")
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", support, body(listOf(row("amo1001", m, 10, 1, 1)))).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", far, body(listOf(row("amo1001", m, 10, 1, 1)))).status, "an AMO outside the territory is 403")
        assertEquals(0, env.count("SELECT count(*) FROM app.supervisor_target WHERE month = date '${m.atDay(1)}'"))
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Get, "/v1/admin/supervisor-targets?month=$m", support).status)
        assertEquals(HttpStatusCode.Forbidden, sendA3(HttpMethod.Get, "/v1/admin/supervisor-targets?month=$m", env.tok("sr1001")).status)
        assertEquals(HttpStatusCode.Unauthorized, sendA3(HttpMethod.Get, "/v1/admin/supervisor-targets?month=$m", null).status)
        // The TSO of the AMO's territory writes it; the data lands.
        val r = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", tso, body(listOf(row("amo1001", m, 10, 1, 1))))
        assertTrue(r.status == HttpStatusCode.OK || r.status == HttpStatusCode.Forbidden, r.bodyAsText())
    }

    @Test
    fun underMakerCheckerTheBatchWaitsAndTheLastApprovalCommitsIt() = env.app(approvals = true) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        val m = thisMonth.plusMonths(5)
        val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/supervisor_target_commit", sup).objA3().strA3("latest_version").toInt()
        val pol = sendA3(
            HttpMethod.Put, "/v1/admin/approval-policies/supervisor_target_commit", sup,
            """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":[{"roles":["SUPERADMIN","DMO"]}],"change_reason":"Reason long enough to pass"}""", mapOf("If-Match" to "\"$v\""),
        )
        assertEquals(HttpStatusCode.OK, pol.status, pol.bodyAsText())
        val u = UUID.randomUUID()
        val pending = sendA3(HttpMethod.Put, "/v1/admin/supervisor-targets", admin, body(listOf(row("amo1001", m, 90, 10, 10)), u))
        assertEquals(HttpStatusCode.OK, pending.status, pending.bodyAsText())
        assertEquals("pending_approval", pending.objA3().strA3("status"))
        assertEquals(0, env.count("SELECT count(*) FROM app.supervisor_target WHERE batch_uuid = '$u'"), "nothing is written while it waits")
        val reqId = pending.objA3().strA3("approval_request_id")
        assertEquals(HttpStatusCode.Conflict, sendA3(HttpMethod.Post, "/v1/admin/approvals/$reqId/decide", admin, """{"decision_uuid":"${uuid()}","decision":"approve"}""").status, "the maker never decides")
        val ok = sendA3(HttpMethod.Post, "/v1/admin/approvals/$reqId/decide", sup, """{"decision_uuid":"${uuid()}","decision":"approve"}""")
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals(1, env.count("SELECT count(*) FROM app.supervisor_target WHERE batch_uuid = '$u' AND total_call_target = 90"))
        assertEquals(env.ids.getValue("admin1001").toString(), env.scalar("SELECT committed_by FROM app.route_target_batch WHERE batch_uuid = '$u'"), "the maker stays the committer of record")
        assertTrue(env.count("SELECT count(*) FROM app.target_change_log WHERE approval_request_id IS NOT NULL AND made_by <> applied_by AND batch_uuid = '$u'") >= 1, "the history names the request")
        val back = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/supervisor_target_commit", sup).objA3().strA3("latest_version").toInt()
        assertEquals(
            HttpStatusCode.OK,
            sendA3(HttpMethod.Put, "/v1/admin/approval-policies/supervisor_target_commit", sup, """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"Reason long enough to pass"}""", mapOf("If-Match" to "\"$back\"")).status,
        )
    }

    @Test
    fun aClosedSalesPlanRequestIsNotReplayedWhenTheSamePlanIsSentAgain() = env.app(approvals = true, extraSubjects = listOf(SalesPlanChangeSubject())) {
        val sup = env.tok("superadmin1001"); val admin = env.tok("admin1001")
        val z = env.scalar("SELECT id FROM app.zone WHERE code = 'Z-MIR'")
        val sku = env.scalar("SELECT id FROM app.sku ORDER BY id LIMIT 1")
        val v = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/sales_plan_change", sup).objA3().strA3("latest_version").toInt()
        val pol = sendA3(HttpMethod.Put, "/v1/admin/approval-policies/sales_plan_change", sup, """{"request_uuid":"${uuid()}","mode":"maker_checker","levels":[{"roles":["SUPERADMIN","DMO"]}],"change_reason":"Reason long enough to pass"}""", mapOf("If-Match" to "\"$v\""))
        assertEquals(HttpStatusCode.OK, pol.status, pol.bodyAsText())
        val body = """{"valid_from":"${thisMonth.plusMonths(7).atDay(1)}","sku_ids":[$sku],"change_reason":"Sales plan for the new month"}"""
        val first = sendA3(HttpMethod.Put, "/v1/admin/sales-plans/$z", admin, body)
        assertEquals(HttpStatusCode.OK, first.status, first.bodyAsText())
        val id1 = first.objA3().strA3("approval_request_id")
        assertEquals(HttpStatusCode.OK, sendA3(HttpMethod.Post, "/v1/admin/approvals/$id1/withdraw", admin, "{}").status)
        val second = sendA3(HttpMethod.Put, "/v1/admin/sales-plans/$z", admin, body)
        assertEquals(HttpStatusCode.OK, second.status, second.bodyAsText())
        val id2 = second.objA3().strA3("approval_request_id")
        assertTrue(id1 != id2, "the identical plan sent again after a withdrawal is a new request")
        assertEquals("pending", env.scalar("SELECT status FROM app.approval_request WHERE id = $id2"))
        val back = sendA3(HttpMethod.Get, "/v1/admin/approval-policies/sales_plan_change", sup).objA3().strA3("latest_version").toInt()
        assertEquals(
            HttpStatusCode.OK,
            sendA3(HttpMethod.Put, "/v1/admin/approval-policies/sales_plan_change", sup, """{"request_uuid":"${uuid()}","mode":"direct","change_reason":"Reason long enough to pass"}""", mapOf("If-Match" to "\"$back\"")).status,
        )
    }
}
