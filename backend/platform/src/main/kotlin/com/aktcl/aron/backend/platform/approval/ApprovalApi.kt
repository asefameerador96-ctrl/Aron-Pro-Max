package com.aktcl.aron.backend.platform.approval

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AuthGuardDeps
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.backend.platform.principal
import com.aktcl.aron.backend.platform.receiveStrict
import com.aktcl.aron.backend.platform.requestId
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64
import java.util.UUID

class ApprovalDeps(val engine: ApprovalEngine, val guard: AuthGuardDeps)

private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

private fun bad(pointer: String, code: String = "invalid_value"): Nothing =
    throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid $pointer", errors = listOf(FieldError(pointer, code)))

private fun JsonObject.text(key: String, required: Boolean = false): String? {
    val e = this[key]
    if (e == null || e is JsonNull) { if (required) bad("body.$key", "required") else return null }
    val p = e as? JsonPrimitive ?: bad("body.$key", "invalid_type")
    if (!p.isString) bad("body.$key", "invalid_type")
    return p.content
}

private fun JsonObject.uuid(key: String): UUID {
    val v = text(key, required = true)!!
    if (!UUID_V4.matches(v)) bad("body.$key")
    return UUID.fromString(v)
}

private fun JsonObject.noUnknown(vararg allowed: String) {
    keys.firstOrNull { it !in allowed }?.let { bad("body.$it", "unknown_member") }
}

/** `If-Match` as the quoted row version (`"3"`), or null when absent; malformed is 400. */
private fun ifMatchOrNull(call: ApplicationCall): Int? {
    val raw = call.request.headers["If-Match"] ?: return null
    return Regex("^\"([0-9]{1,10})\"$").matchEntire(raw)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it <= Int.MAX_VALUE }?.toInt() ?: bad("header.If-Match")
}

private fun requestIdParam(call: ApplicationCall): Long = call.parameters["request_id"]?.toLongOrNull()?.takeIf { it >= 1 } ?: bad("path.request_id")

private fun subjectParam(call: ApplicationCall): String = call.parameters["subject_type"]?.takeIf { ApprovalRegistry.TYPE_RE.matches(it) } ?: bad("path.subject_type")

private fun etag(version: Int) = "\"$version\""

private fun page(p: ApprovalPage): JsonObject = JsonObject(
    mapOf("items" to JsonArray(p.items), "next_cursor" to (p.nextCursor?.let { JsonPrimitive(Base64.getUrlEncoder().withoutPadding().encodeToString(it.toString().toByteArray())) } ?: JsonNull)),
)

/**
 * The approval routes (contract 1.46.0). Module `approvals` (AdminModules): an ADMIN needs `approvals:r` to read and `approvals:w` to
 * decide, submit or withdraw; SUPERADMIN holds it; TSO, DMO and WM decide the levels a policy names them for; NATIONAL reads. Saving
 * a policy is SUPERADMIN only. Every read and write is scoped on the server from the caller's role and reach (the engine).
 */
fun Route.approvalRoutes(d: ApprovalDeps) {
    val e = d.engine
    authenticated(d.guard) {
        get("/admin/approval-policies") {
            gate(call)
            call.respond(e.db.jdbi.inTransaction<JsonElement, Exception> { h -> JsonObject(mapOf("items" to JsonArray(e.listPolicies(h)))) })
        }
        get("/admin/approval-policies/{subject_type}") {
            gate(call)
            val type = subjectParam(call)
            val out = e.db.jdbi.withHandle<JsonObject, Exception> { h -> e.policyDetail(h, type) }
            call.response.headers.append("ETag", etag((out["latest_version"] as JsonPrimitive).content.toInt()))
            call.respond(out)
        }
        put("/admin/approval-policies/{subject_type}") {
            val p = call.principal
            gate(call)
            if (p.role != Role.SUPERADMIN) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "only a SUPERADMIN changes an approval policy")
            val type = subjectParam(call)
            val ifMatch = ifMatchOrNull(call) ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "If-Match is required", errors = listOf(FieldError("header.If-Match", "required")))
            val body = call.receiveStrict(JsonObject.serializer())
            val saved = e.db.jdbi.inTransaction<Pair<ApprovalPolicy, Boolean>, Exception> { h -> e.putPolicy(h, p, type, body, ifMatch, call.requestId) }
            val out = e.db.jdbi.withHandle<JsonObject, Exception> { h -> e.policyDetail(h, type) }
            call.response.headers.append("ETag", etag(saved.first.version))
            call.respond(JsonObject(out + mapOf("replayed" to JsonPrimitive(saved.second))))
        }
        get("/admin/approvals") {
            val p = call.principal
            gate(call)
            val q = call.request.queryParameters
            val view = q["view"] ?: "inbox"
            val status = q["status"]?.also { if (it !in setOf("pending", "approved", "rejected", "withdrawn", "superseded", "expired")) bad("query.status") }
            val type = q["subject_type"]?.also { if (!ApprovalRegistry.TYPE_RE.matches(it)) bad("query.subject_type") }
            val limit = q["limit"]?.let { it.toIntOrNull()?.takeIf { v -> v in 1..200 } ?: bad("query.limit", "out_of_range") } ?: 50
            val cursor = q["cursor"]?.let { raw ->
                runCatching {
                    if (raw.length > 100 || !raw.matches(Regex("^[A-Za-z0-9_-]+$"))) error("shape")
                    String(Base64.getUrlDecoder().decode(raw)).toLong().also { require(it >= 1) }
                }.getOrElse { bad("query.cursor") }
            }
            e.expireDue()
            call.respond(page(e.db.jdbi.withHandle<ApprovalPage, Exception> { h -> e.list(h, p, view, status, type, limit, cursor) }))
        }
        post("/admin/approvals") {
            val p = call.principal
            gate(call)
            val body = call.receiveStrict(JsonObject.serializer())
            body.noUnknown("request_uuid", "subject_type", "subject_id", "subject_version", "reason", "payload")
            val uuid = body.uuid("request_uuid")
            val type = body.text("subject_type", true)!!
            val subjectId = body.text("subject_id", true)!!
            val version = (body["subject_version"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { v -> v.content.takeIf { !v.isString }?.toIntOrNull()?.takeIf { it >= 0 } ?: bad("body.subject_version") }
            val reason = body.text("reason", true)!!
            val payload = body["payload"]?.let { if (it is JsonNull) null else it as? JsonObject ?: bad("body.payload", "invalid_type") }
            val view = e.db.jdbi.inTransaction<ApprovalRequestView, Exception> { h ->
                when (val o = e.submitGeneric(h, p, uuid, type, subjectId, version, reason, payload, call.requestId)) {
                    is SubmitOutcome.Direct -> throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "no approval is required for this subject type (direct policy)")
                    is SubmitOutcome.Submitted -> o.request
                }
            }
            call.respond(HttpStatusCode.Created, e.db.jdbi.withHandle<JsonObject, Exception> { h -> e.get(h, p, view.id) })
        }
        get("/admin/approvals/{request_id}") {
            val p = call.principal
            gate(call)
            val id = requestIdParam(call)
            e.expireDue()
            val out = e.db.jdbi.withHandle<JsonObject, Exception> { h -> e.get(h, p, id) }
            call.response.headers.append("ETag", etag((out["row_version"] as JsonPrimitive).content.toInt()))
            call.respond(out)
        }
        post("/admin/approvals/{request_id}/decide") {
            val p = call.principal
            gate(call)
            val id = requestIdParam(call)
            val ifMatch = ifMatchOrNull(call)
            val body = call.receiveStrict(JsonObject.serializer())
            body.noUnknown("decision_uuid", "decision", "comment")
            val uuid = body.uuid("decision_uuid")
            val decision = body.text("decision", true)!!
            if (decision != "approve" && decision != "reject") bad("body.decision")
            val comment = body.text("comment")
            e.expireDue()
            val out = e.db.jdbi.inTransaction<JsonObject, Exception> { h ->
                e.decide(h, p, id, decision, comment, uuid, ifMatch, call.requestId)
                e.get(h, p, id)
            }
            call.response.headers.append("ETag", etag((out["row_version"] as JsonPrimitive).content.toInt()))
            call.respond(out)
        }
        post("/admin/approvals/{request_id}/withdraw") {
            val p = call.principal
            gate(call)
            val id = requestIdParam(call)
            val ifMatch = ifMatchOrNull(call)
            val body = call.receiveStrict(JsonObject.serializer())
            body.noUnknown("comment")
            val comment = body.text("comment")
            e.expireDue()
            val out = e.db.jdbi.inTransaction<JsonObject, Exception> { h ->
                e.withdraw(h, p, id, comment, ifMatch, call.requestId)
                e.get(h, p, id)
            }
            call.response.headers.append("ETag", etag((out["row_version"] as JsonPrimitive).content.toInt()))
            call.respond(out)
        }
    }
}

private fun gate(call: ApplicationCall) {
    if (call.principal.role !in ApprovalRoles.ROUTE_ROLES) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "approvals are not available to this role")
}
