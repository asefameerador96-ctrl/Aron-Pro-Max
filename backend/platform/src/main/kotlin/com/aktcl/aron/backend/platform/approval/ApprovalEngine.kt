package com.aktcl.aron.backend.platform.approval

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachResolver
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.BusinessDate
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** One page of a request list; [nextCursor] is the id to continue below, or null at the end. */
class ApprovalPage(val items: List<JsonObject>, val nextCursor: Long?)

/** What decide answers: the request and whether it was an earlier call of the same decision uuid that answered. */
class DecideOutcome(val request: ApprovalRequestView, val replayed: Boolean)

/**
 * The approval engine (D-APPROVAL-CORE-01..): policies per subject type, requests, per-level decisions, server-side scope,
 * audit. Every method that writes takes the caller's [Handle], so a module composes it into its own transaction (submit) and
 * the routes run it in one (decide runs the subject's apply inside it).
 *
 * Rules, all enforced here and not in the routes:
 * - no policy stored = `direct`: [submit] answers [SubmitOutcome.Direct] and records nothing, so a module behaves as it always did;
 * - the maker never decides (service, and a trigger on app.approval_decision); with `distinct_approvers` nobody signs two levels;
 * - the level in force and the policy are those of the submission (the request keeps its own copy of the policy);
 * - a decision is idempotent by its uuid; the request row is locked for the decision, so two concurrent decisions serialise and
 *   one wins; `If-Match` (the request's row_version) refuses a stale view with 412;
 * - the final approval runs the subject's apply in the same transaction: an exception rolls the approval back;
 * - a policy cannot be saved when a level could have no approver besides one person (the one-Super-Admin deadlock), and a
 *   request cannot be submitted when a required level has no eligible approver other than its maker.
 */
class ApprovalEngine(
    val db: Database,
    val registry: ApprovalRegistry,
    val reach: ReachResolver,
    val clock: AronClock = AronClock.SYSTEM,
) {
    fun today(): LocalDate = BusinessDate.of(clock.now().toEpochMilli()).toJavaLocalDate()

    private fun reachOf(p: AronPrincipal): Reach = reach.reach(p.userId, p.role, p.scopeVersion, today())

    // ---------------------------------------------------------------- policies

    private val POLICY_COLS = "subject_type, version, mode, levels, value_bands, scope_rule, distinct_approvers, fallback_user_id, expire_after_days, effective_from"

    private fun mapPolicy(rs: ResultSet): ApprovalPolicy = ApprovalPolicy(
        rs.getString("subject_type"), rs.getInt("version"), rs.getString("mode"),
        (Json.parseToJsonElement(rs.getString("levels")) as JsonArray).map { l -> ApprovalLevel(((l as JsonObject)["roles"] as JsonArray).map { (it as JsonPrimitive).content }) },
        (Json.parseToJsonElement(rs.getString("value_bands")) as JsonArray).map { b -> b as JsonObject; ApprovalValueBand((b["up_to_mtk"] as JsonPrimitive).content.toLong(), (b["levels"] as JsonPrimitive).content.toInt()) },
        rs.getBoolean("scope_rule"), rs.getBoolean("distinct_approvers"), rs.getObject("fallback_user_id") as Long?, rs.getObject("expire_after_days") as Int?,
        rs.getObject("effective_from", LocalDate::class.java),
    )

    /** The policy in force for [type] on business date [on]: the latest version effective by then, else the default (direct). */
    fun policyFor(h: Handle, type: String, on: LocalDate = today()): ApprovalPolicy =
        h.createQuery("SELECT $POLICY_COLS FROM app.approval_policy_version WHERE subject_type = :t AND effective_from <= :d ORDER BY version DESC LIMIT 1")
            .bind("t", type).bind("d", on).map { rs, _ -> mapPolicy(rs) }.findOne().orElse(null) ?: registry[type]?.defaultPolicy() ?: ApprovalPolicy.direct(type)

    /** True when [type] needs approval today (a non-direct policy is in force). */
    fun requiresApproval(h: Handle, type: String): Boolean = !policyFor(h, type).direct

    fun latestVersion(h: Handle, type: String): Int =
        h.createQuery("SELECT COALESCE(max(version), 0) FROM app.approval_policy_version WHERE subject_type = :t").bind("t", type).mapTo(Int::class.java).one()

    private fun lock(h: Handle, key: String) {
        h.createQuery("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").bind("k", key).mapTo(String::class.java).findOne()
    }

    /** Active users who could decide [level] of [policy] (their role is listed, or the fallback), the maker aside when [excluding] is set. */
    private fun candidates(h: Handle, policy: ApprovalPolicy, level: Int, excluding: Long?, limit: Int): List<Triple<Long, Role, Long>> {
        val roles = policy.levels.getOrNull(level - 1)?.roles.orEmpty()
        return h.createQuery(
            "SELECT u.id, u.role, u.scope_version FROM app.app_user u WHERE u.status = 'active' AND (CAST(:ex AS bigint) IS NULL OR u.id <> :ex) " +
                "AND (u.role = ANY(:roles) OR u.id = CAST(:fb AS bigint)) " +
                "AND (u.role <> 'ADMIN' OR EXISTS (SELECT 1 FROM app.user_module_grant g WHERE g.user_id = u.id AND g.module = 'approvals' AND g.access = 'w')) ORDER BY u.id LIMIT :lim",
        ).bind("ex", excluding).bindArray("roles", String::class.java, roles).bind("fb", policy.fallbackUserId).bind("lim", limit)
            .map { rs, _ -> Triple(rs.getLong(1), Role.valueOf(rs.getString(2)), rs.getLong(3)) }.list()
    }

    /** Saves a new policy version (SUPERADMIN only: the route judges the role). [ifMatch] is the latest version the caller saw (0 = none). */
    fun putPolicy(h: Handle, p: AronPrincipal, type: String, body: JsonObject, ifMatch: Int, requestId: String?): Pair<ApprovalPolicy, Boolean> {
        if (registry[type] == null) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval subject $type")
        lock(h, "approval-policy:$type")
        val latest = latestVersion(h, type)
        val minEffective = h.createQuery("SELECT max(effective_from) FROM app.approval_policy_version WHERE subject_type = :t").bind("t", type).mapTo(LocalDate::class.java).findOne().orElse(null)
        val today = today()
        val parsed = ApprovalPolicyRules.parse(body, today, minEffective)
        // A retry of the same save answers the stored version (before the version precondition: the first call moved it).
        h.createQuery("SELECT $POLICY_COLS, request_fingerprint, created_by FROM app.approval_policy_version WHERE request_uuid = :u").bind("u", parsed.requestUuid)
            .map { rs, _ -> Triple(mapPolicy(rs), rs.getString("request_fingerprint"), rs.getLong("created_by")) }.findOne().orElse(null)?.let { (stored, fp, by) ->
                if (stored.subjectType != type || fp != parsed.fingerprint || by != p.userId) throw ApiProblem(ProblemCode.ERR_CONFLICT, "request_uuid was already used for a different policy")
                return stored to true
            }
        if (ifMatch != latest) throw ApiProblem(ProblemCode.ERR_PRECONDITION_FAILED, "the policy changed since you read it")
        if (parsed.mode == "maker_checker") {
            parsed.fallbackUserId?.let { fb ->
                val ok = h.createQuery(
                    "SELECT EXISTS (SELECT 1 FROM app.app_user u WHERE u.id = :u AND u.status = 'active' AND u.role IN ('SUPERADMIN', 'ADMIN', 'NATIONAL', 'WM', 'DMO', 'TSO') " +
                        "AND (u.role <> 'ADMIN' OR EXISTS (SELECT 1 FROM app.user_module_grant g WHERE g.user_id = u.id AND g.module = 'approvals' AND g.access = 'w')))",
                ).bind("u", fb).mapTo(Boolean::class.java).one()
                if (!ok) throw ApiProblem(ProblemCode.ERR_VALIDATION, "the fallback approver must be an active approver", errors = listOf(FieldError("body.fallback_user_id", "not_an_approver")))
            }
            // The deadlock guard: every level must have at least two distinct people who could decide it, so a request made by one
            // of them is never left with nobody else (one Super Admin alone is not enough: name a fallback approver or a second one).
            val draft = ApprovalPolicy(type, latest + 1, parsed.mode, parsed.levels, parsed.valueBands, parsed.scopeRule, parsed.distinctApprovers, parsed.fallbackUserId, parsed.expireAfterDays, parsed.effectiveFrom)
            for (i in parsed.levels.indices) {
                val who = candidates(h, draft, i + 1, null, 3)
                if (who.map { it.first }.distinct().size < 2) {
                    throw ApiProblem(
                        ProblemCode.ERR_VALIDATION, "level ${i + 1} would have fewer than two possible approvers",
                        errors = listOf(FieldError("body.levels/$i/roles", "approver_deadlock", "name a second person, a second role or a fallback approver")),
                    )
                }
            }
        }
        val next = latest + 1
        h.createUpdate(
            "INSERT INTO app.approval_policy_version (subject_type, version, mode, levels, value_bands, scope_rule, distinct_approvers, fallback_user_id, expire_after_days, effective_from, " +
                "change_reason, request_uuid, request_fingerprint, created_by, business_date) VALUES (:t, :v, :m, CAST(:lv AS jsonb), CAST(:vb AS jsonb), :sr, :da, :fb, :ex, :ef, :r, :u, :fp, :by, :bd)",
        ).bind("t", type).bind("v", next).bind("m", parsed.mode)
            .bind("lv", JsonArray(parsed.levels.map { l -> JsonObject(mapOf("roles" to JsonArray(l.roles.map { JsonPrimitive(it) }))) }).toString())
            .bind("vb", JsonArray(parsed.valueBands.map { b -> JsonObject(mapOf("up_to_mtk" to JsonPrimitive(b.upToMtk), "levels" to JsonPrimitive(b.levels))) }).toString())
            .bind("sr", parsed.scopeRule).bind("da", parsed.distinctApprovers).bind("fb", parsed.fallbackUserId).bind("ex", parsed.expireAfterDays)
            .bind("ef", parsed.effectiveFrom).bind("r", parsed.reason).bind("u", parsed.requestUuid).bind("fp", parsed.fingerprint).bind("by", p.userId).bind("bd", today).execute()
        val saved = ApprovalPolicy(type, next, parsed.mode, parsed.levels, parsed.valueBands, parsed.scopeRule, parsed.distinctApprovers, parsed.fallbackUserId, parsed.expireAfterDays, parsed.effectiveFrom)
        AuditLog.write(h, p, "approval_policy", type, "put", policyFor(h, type, today).toJson(), saved.toJson(), parsed.reason, requestId)
        return saved to false
    }

    /** The versions of one subject type, newest first, with who saved them and why. */
    fun policyHistory(h: Handle, type: String, limit: Int = 20): List<JsonObject> =
        h.createQuery(
            "SELECT $POLICY_COLS, change_reason, created_at, created_by, (SELECT u.username FROM app.app_user u WHERE u.id = v.created_by) AS username " +
                "FROM app.approval_policy_version v WHERE v.subject_type = :t ORDER BY v.version DESC LIMIT :lim",
        ).bind("t", type).bind("lim", limit).map { rs, _ ->
            JsonObject(
                mapPolicy(rs).toJson() + mapOf(
                    "change_reason" to JsonPrimitive(rs.getString("change_reason")),
                    "created_at" to JsonPrimitive(rs.getObject("created_at", OffsetDateTime::class.java).toInstant().wire()),
                    "created_by_user_id" to JsonPrimitive(rs.getLong("created_by")), "created_by_username" to JsonPrimitive(rs.getString("username")),
                ),
            )
        }.list()

    // ---------------------------------------------------------------- requests

    private val REQ_COLS = "r.id, r.request_uuid, r.subject_type, r.subject_id, r.subject_version, r.payload_hash, r.summary, r.value_mtk, r.scope_zone_ids, r.maker_user_id, u.username AS maker_username, " +
        "r.maker_role, r.reason, r.status, r.policy, r.levels_required, r.current_level, r.row_version, r.expires_at, r.business_date, r.created_at, r.closed_at, r.closed_by, r.close_comment, r.superseded_by, r.applied_at"

    private fun mapRequest(rs: ResultSet, payload: JsonElement? = null): ApprovalRequestView {
        val policy = ApprovalPolicy.fromJson(Json.parseToJsonElement(rs.getString("policy")) as JsonObject)
        return ApprovalRequestView(
            id = rs.getLong("id"), requestUuid = rs.getObject("request_uuid", UUID::class.java), subjectType = rs.getString("subject_type"), subjectId = rs.getString("subject_id"),
            subjectVersion = rs.getObject("subject_version") as Int?, payload = payload, payloadHash = rs.getString("payload_hash"),
            summary = Json.parseToJsonElement(rs.getString("summary")) as JsonObject, valueMtk = rs.getObject("value_mtk") as Long?,
            scopeZoneIds = (rs.getArray("scope_zone_ids").array as Array<*>).map { (it as Number).toLong() },
            makerUserId = rs.getLong("maker_user_id"), makerUsername = rs.getString("maker_username"), makerRole = rs.getString("maker_role"), reason = rs.getString("reason"),
            status = rs.getString("status"), policy = policy, levelsRequired = rs.getInt("levels_required"), currentLevel = rs.getInt("current_level"), rowVersion = rs.getInt("row_version"),
            expiresAt = rs.getObject("expires_at", OffsetDateTime::class.java)?.toInstant(), businessDate = rs.getObject("business_date", LocalDate::class.java),
            createdAt = rs.getObject("created_at", OffsetDateTime::class.java).toInstant(), closedAt = rs.getObject("closed_at", OffsetDateTime::class.java)?.toInstant(),
            closedBy = rs.getObject("closed_by") as Long?, closeComment = rs.getString("close_comment"), supersededBy = rs.getObject("superseded_by") as Long?,
            appliedAt = rs.getObject("applied_at", OffsetDateTime::class.java)?.toInstant(),
        )
    }

    /** One request by id; [forUpdate] locks its row; the payload is read only when [withPayload]. */
    fun load(h: Handle, id: Long, forUpdate: Boolean = false, withPayload: Boolean = false): ApprovalRequestView? {
        val payloadCol = if (withPayload) ", r.payload AS payload_json" else ""
        return h.createQuery("SELECT $REQ_COLS$payloadCol FROM app.approval_request r JOIN app.app_user u ON u.id = r.maker_user_id WHERE r.id = :i" + if (forUpdate) " FOR UPDATE OF r" else "")
            .bind("i", id).map { rs, _ -> mapRequest(rs, if (withPayload) rs.getString("payload_json")?.let { Json.parseToJsonElement(it) } else null) }.findOne().orElse(null)
    }

    private fun byUuid(h: Handle, uuid: UUID): ApprovalRequestView? =
        h.createQuery("SELECT $REQ_COLS FROM app.approval_request r JOIN app.app_user u ON u.id = r.maker_user_id WHERE r.request_uuid = :u").bind("u", uuid)
            .map { rs, _ -> mapRequest(rs) }.findOne().orElse(null)

    private class Decision(val level: Int, val decision: String, val by: Long, val username: String?, val role: String, val comment: String?, val at: Instant, val businessDate: LocalDate)

    private fun decisions(h: Handle, requestId: Long): List<Decision> =
        h.createQuery("SELECT d.level, d.decision, d.decided_by, u.username, d.decider_role, d.comment, d.decided_at, d.business_date FROM app.approval_decision d JOIN app.app_user u ON u.id = d.decided_by WHERE d.request_id = :r ORDER BY d.level")
            .bind("r", requestId).map { rs, _ ->
                Decision(rs.getInt(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime::class.java).toInstant(), rs.getObject(8, LocalDate::class.java))
            }.list()

    /** Whether the caller may see the request at all: its maker, or a listed or oversight role whose reach satisfies the policy's scope rule. */
    fun canView(r: ApprovalRequestView, p: AronPrincipal, reach: Reach): Boolean {
        if (r.makerUserId == p.userId) return true
        val rolePart = p.role in ApprovalRoles.OVERSIGHT || r.policy.lists(p.role, p.userId)
        return rolePart && r.policy.reachOk(r.scopeZoneIds, reach)
    }

    /** Whether the caller could decide the request now (status, maker, level, distinct approvers, reach). */
    private fun canDecideNow(r: ApprovalRequestView, p: AronPrincipal, reach: Reach, signed: List<Decision>): Boolean =
        r.status == "pending" && r.makerUserId != p.userId && r.policy.levelAllows(r.currentLevel, p.role, p.userId) && r.policy.reachOk(r.scopeZoneIds, reach) &&
            !(r.policy.distinctApprovers && signed.any { it.by == p.userId }) && (r.expiresAt == null || r.expiresAt.isAfter(clock.now()))

    private fun someoneEligible(h: Handle, policy: ApprovalPolicy, level: Int, makerId: Long, zones: Set<Long>, on: LocalDate): Boolean {
        for ((id, role, sv) in candidates(h, policy, level, makerId, 500)) {
            if (policy.reachOk(zones, reach.reach(id, role, sv, on))) return true
        }
        return false
    }

    private fun reasonOf(text: String?, pointer: String): String {
        val r = text?.trim().orEmpty()
        if (r.length !in 10..500) throw ApiProblem(ProblemCode.ERR_VALIDATION, "a reason of 10 to 500 characters is required", errors = listOf(FieldError(pointer, "length")))
        return r
    }

    /**
     * Records a request for [input] when a non-direct policy is in force; with the direct policy it answers [SubmitOutcome.Direct]
     * and records nothing (the module commits as before). Idempotent by `request_uuid` (same content = the stored request, other
     * content = 409). A newer request of the same maker for the same subject supersedes the pending one; one of another maker is 409.
     * Judging the maker's right to submit this subject is the caller's job (its own route's role and scope checks).
     */
    fun submit(h: Handle, actor: AronPrincipal, input: SubmitInput, requestId: String?): SubmitOutcome {
        val subject = registry[input.subjectType] ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "unknown subject type", errors = listOf(FieldError("body.subject_type", "unknown_subject_type")))
        if (input.subjectId.isEmpty() || input.subjectId.length > 64 || '\u0000' in input.subjectId) throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid subject_id", errors = listOf(FieldError("body.subject_id", "invalid_value")))
        if (input.valueMtk != null && input.valueMtk < 0) throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid value", errors = listOf(FieldError("body.value_mtk", "out_of_range")))
        val reason = reasonOf(input.reason, "body.reason")
        val hash = ApprovalRules.hashOf(input.payload)
        lock(h, "approval-submit:${input.subjectType}:${input.subjectId}")
        byUuid(h, input.requestUuid)?.let { old ->
            if (old.makerUserId == actor.userId && old.subjectType == input.subjectType && old.subjectId == input.subjectId && old.payloadHash == hash && old.reason == reason) return SubmitOutcome.Submitted(old, true)
            throw ApiProblem(ProblemCode.ERR_CONFLICT, "request_uuid was already used for a different request")
        }
        val today = today()
        val policy = policyFor(h, input.subjectType, today)
        if (policy.direct) return SubmitOutcome.Direct(policy)
        val required = policy.requiredLevels(input.valueMtk)
        val zones = subject.scopeZones(h, input.subjectId, input.payload)
        for (level in 1..required) {
            if (!someoneEligible(h, policy, level, actor.userId, zones, today)) {
                throw ApiProblem(ProblemCode.ERR_CONFLICT, "no eligible approver for level $level", errors = listOf(FieldError("body.subject_id", "no_eligible_approver")))
            }
        }
        val summary = subject.summarize(h, input.subjectId, input.payload)
        // One pending request per subject: the maker's own earlier one is superseded, another maker's blocks (nobody overrides a colleague's request).
        val pending = h.createQuery("SELECT id, maker_user_id FROM app.approval_request WHERE subject_type = :t AND subject_id = :s AND status = 'pending' FOR UPDATE")
            .bind("t", input.subjectType).bind("s", input.subjectId).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.findOne().orElse(null)
        var supersededId: Long? = null
        if (pending != null) {
            if (pending.second != actor.userId) throw ApiProblem(ProblemCode.ERR_CONFLICT, "another request is pending for this subject", errors = listOf(FieldError("body.subject_id", "request_pending")))
            h.createUpdate("UPDATE app.approval_request SET status = 'superseded', closed_at = now(), closed_by = :by, row_version = row_version + 1 WHERE id = :i").bind("by", actor.userId).bind("i", pending.first).execute()
            supersededId = pending.first
            subject.onClosed(h, load(h, pending.first)!!, "superseded")
        }
        val id = h.createQuery(
            "INSERT INTO app.approval_request (request_uuid, subject_type, subject_id, subject_version, payload, payload_hash, summary, value_mtk, scope_zone_ids, maker_user_id, maker_role, reason, " +
                "policy_version, policy, levels_required, current_level, expires_at, business_date) VALUES (:u, :t, :s, :sv, CAST(:pl AS jsonb), :ph, CAST(:sm AS jsonb), :v, :z, :mk, :mr, :r, :pv, CAST(:po AS jsonb), :lr, 1, " +
                "CASE WHEN CAST(:ex AS int) IS NULL THEN NULL ELSE now() + make_interval(days => CAST(:ex AS int)) END, :bd) RETURNING id",
        ).bind("u", input.requestUuid).bind("t", input.subjectType).bind("s", input.subjectId).bind("sv", input.subjectVersion).bind("pl", input.payload?.toString()).bind("ph", hash)
            .bind("sm", summary.toString()).bind("v", input.valueMtk).bindArray("z", Long::class.javaObjectType, zones.toList().sorted()).bind("mk", actor.userId).bind("mr", actor.role.wire).bind("r", reason)
            .bind("pv", policy.version).bind("po", policy.toJson().toString()).bind("lr", required).bind("ex", policy.expireAfterDays).bind("bd", today).mapTo(Long::class.java).one()
        if (supersededId != null) h.createUpdate("UPDATE app.approval_request SET superseded_by = :n WHERE id = :i").bind("n", id).bind("i", supersededId).execute()
        val view = load(h, id)!!
        AuditLog.write(h, actor, "approval_request", id.toString(), "submit", null, buildJsonObject {
            put("subject_type", view.subjectType); put("subject_id", view.subjectId); put("policy_version", policy.version); put("levels_required", required)
            put("payload_hash", hash); put("status", "pending"); if (supersededId != null) put("supersedes", supersededId)
        }, reason, requestId)
        return SubmitOutcome.Submitted(view, false)
    }

    /** The generic submit (`POST /v1/admin/approvals`): the subject builds the payload from its own data. */
    fun submitGeneric(h: Handle, actor: AronPrincipal, requestUuid: UUID, type: String, subjectId: String, subjectVersion: Int?, reason: String, body: JsonObject?, requestId: String?): SubmitOutcome {
        val subject = registry[type] ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "unknown subject type", errors = listOf(FieldError("body.subject_type", "unknown_subject_type")))
        val prepared = subject.prepareSubmit(h, actor, subjectId, subjectVersion, body)
            ?: throw ApiProblem(ProblemCode.ERR_VALIDATION, "this subject is submitted through its own route", errors = listOf(FieldError("body.subject_type", "submit_through_own_route")))
        return submit(h, actor, SubmitInput(requestUuid, type, subjectId, prepared.subjectVersion ?: subjectVersion, prepared.payload, reason, prepared.valueMtk), requestId)
    }

    /**
     * Decides the level the request waits at. Replays first (the decision uuid), then: not found or out of the caller's view = 404,
     * a stale `If-Match` = 412, not pending = 409 ERR_REQUEST_STATE, the maker (or a second level by the same person under
     * `distinct_approvers`) = 409 ERR_SEPARATION_OF_DUTIES, not the caller's level = 403. The last approval runs the subject's apply.
     */
    fun decide(h: Handle, p: AronPrincipal, id: Long, decision: String, comment: String?, decisionUuid: UUID, ifMatch: Int?, requestId: String?): DecideOutcome {
        val cleanComment = comment?.trim()?.takeIf { it.isNotEmpty() }
        if (decision == "reject") reasonOf(cleanComment, "body.comment") else if (cleanComment != null && cleanComment.length > 500) throw ApiProblem(ProblemCode.ERR_VALIDATION, "comment too long", errors = listOf(FieldError("body.comment", "length")))
        h.createQuery("SELECT request_id, decided_by, decision, comment FROM app.approval_decision WHERE decision_uuid = :u").bind("u", decisionUuid)
            .map { rs, _ -> arrayOf<Any?>(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)) }.findOne().orElse(null)?.let { s ->
                if (s[0] == id && s[1] == p.userId && s[2] == decision && s[3] == cleanComment) return DecideOutcome(load(h, id)!!, true)
                throw ApiProblem(ProblemCode.ERR_CONFLICT, "decision_uuid was already used for a different decision")
            }
        val r = load(h, id, forUpdate = true, withPayload = true) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval request $id")
        val myReach = reachOf(p)
        if (!canView(r, p, myReach)) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval request $id")
        if (ifMatch != null && ifMatch != r.rowVersion) throw ApiProblem(ProblemCode.ERR_PRECONDITION_FAILED, "the request changed since you read it")
        if (r.status != "pending") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "the request is already ${r.status}")
        if (r.expiresAt != null && !r.expiresAt.isAfter(clock.now())) throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "the request has expired")
        if (r.makerUserId == p.userId) throw ApiProblem(ProblemCode.ERR_SEPARATION_OF_DUTIES, "the checker of a request is not its maker")
        val signed = decisions(h, id)
        if (r.policy.distinctApprovers && signed.any { it.by == p.userId }) throw ApiProblem(ProblemCode.ERR_SEPARATION_OF_DUTIES, "one person cannot decide two levels of the same request")
        if (!r.policy.levelAllows(r.currentLevel, p.role, p.userId)) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "level ${r.currentLevel} is not decided by your role")
        val subject = registry[r.subjectType] ?: throw ApiProblem(ProblemCode.ERR_INTERNAL, "approval subject ${r.subjectType} is not registered")
        val approve = decision == "approve"
        if (approve) subject.validateAtDecide(h, r)
        val today = today()
        h.createUpdate(
            "INSERT INTO app.approval_decision (request_id, level, decision, decision_uuid, decided_by, decider_role, comment, business_date) VALUES (:r, :l, :d, :u, :by, :role, :c, :bd)",
        ).bind("r", id).bind("l", r.currentLevel).bind("d", decision).bind("u", decisionUuid).bind("by", p.userId).bind("role", p.role.wire).bind("c", cleanComment).bind("bd", today).execute()
        val finalLevel = approve && r.currentLevel >= r.levelsRequired
        when {
            !approve -> {
                h.createUpdate("UPDATE app.approval_request SET status = 'rejected', closed_at = now(), closed_by = :by, close_comment = :c, row_version = row_version + 1 WHERE id = :i")
                    .bind("by", p.userId).bind("c", cleanComment).bind("i", id).execute()
                subject.onReject(h, r, p, cleanComment)
            }
            finalLevel -> {
                // Same transaction: if apply throws, the decision row and this status change roll back with it.
                subject.apply(h, r, p)
                h.createUpdate("UPDATE app.approval_request SET status = 'approved', closed_at = now(), closed_by = :by, close_comment = :c, applied_at = now(), row_version = row_version + 1 WHERE id = :i")
                    .bind("by", p.userId).bind("c", cleanComment).bind("i", id).execute()
            }
            else -> h.createUpdate("UPDATE app.approval_request SET current_level = current_level + 1, row_version = row_version + 1 WHERE id = :i").bind("i", id).execute()
        }
        val after = load(h, id)!!
        AuditLog.write(h, p, "approval_request", id.toString(), if (approve) "approve" else "reject", buildJsonObject { put("status", r.status); put("level", r.currentLevel) }, buildJsonObject {
            put("status", after.status); put("level", r.currentLevel); put("business_date", today.toString()); put("subject_type", r.subjectType); put("subject_id", r.subjectId); put("applied", after.appliedAt != null)
        }, cleanComment ?: r.reason, requestId)
        return DecideOutcome(after, false)
    }

    /** The maker withdraws a pending request. A repeat of a done withdrawal answers the stored request. */
    fun withdraw(h: Handle, p: AronPrincipal, id: Long, comment: String?, ifMatch: Int?, requestId: String?): ApprovalRequestView {
        val cleanComment = comment?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanComment != null && cleanComment.length > 500) throw ApiProblem(ProblemCode.ERR_VALIDATION, "comment too long", errors = listOf(FieldError("body.comment", "length")))
        val r = load(h, id, forUpdate = true, withPayload = false) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval request $id")
        val myReach = reachOf(p)
        if (!canView(r, p, myReach)) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval request $id")
        if (r.makerUserId != p.userId) throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "only the maker withdraws a request")
        if (r.status == "withdrawn") return r
        if (ifMatch != null && ifMatch != r.rowVersion) throw ApiProblem(ProblemCode.ERR_PRECONDITION_FAILED, "the request changed since you read it")
        if (r.status != "pending") throw ApiProblem(ProblemCode.ERR_REQUEST_STATE, "the request is already ${r.status}")
        registry[r.subjectType]?.validateWithdraw(h, r)
        h.createUpdate("UPDATE app.approval_request SET status = 'withdrawn', closed_at = now(), closed_by = :by, close_comment = :c, row_version = row_version + 1 WHERE id = :i")
            .bind("by", p.userId).bind("c", cleanComment).bind("i", id).execute()
        registry[r.subjectType]?.onClosed(h, r, "withdrawn")
        AuditLog.write(h, p, "approval_request", id.toString(), "withdraw", buildJsonObject { put("status", "pending") }, buildJsonObject { put("status", "withdrawn") }, cleanComment ?: r.reason, requestId)
        return load(h, id)!!
    }

    /** Closes the pending requests whose time is up (run before a read or a decision, in its own transaction, so a refused call cannot undo it). */
    fun expireDue() {
        db.jdbi.useTransaction<Exception> { h ->
            val ids = h.createQuery("SELECT id FROM app.approval_request WHERE status = 'pending' AND expires_at IS NOT NULL AND expires_at <= now() ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 200").mapTo(Long::class.java).list()
            for (id in ids) {
                val r = load(h, id) ?: continue
                h.createUpdate("UPDATE app.approval_request SET status = 'expired', closed_at = now(), row_version = row_version + 1 WHERE id = :i").bind("i", id).execute()
                registry[r.subjectType]?.onClosed(h, r, "expired")
                AuditLog.write(h, null, "approval_request", id.toString(), "expire", buildJsonObject { put("status", "pending") }, buildJsonObject { put("status", "expired") }, null, null, via = "job")
            }
        }
    }

    // ---------------------------------------------------------------- reads

    private fun Instant.w() = wire()

    /** The request as the list and the detail show it; [signed] (detail only) lets the detail say `can_decide`. */
    private fun toJson(r: ApprovalRequestView, p: AronPrincipal, myReach: Reach, signed: List<Decision>? = null): JsonObject = buildJsonObject {
        put("request_id", r.id); put("request_uuid", r.requestUuid.toString()); put("subject_type", r.subjectType); put("subject_id", r.subjectId)
        put("subject_version", r.subjectVersion?.let { JsonPrimitive(it) } ?: JsonNull)
        put("status", r.status)
        put("maker_user_id", r.makerUserId); put("maker_username", r.makerUsername?.let { JsonPrimitive(it) } ?: JsonNull); put("maker_role", r.makerRole)
        put("reason", r.reason); put("summary", r.summary); put("payload_hash", r.payloadHash)
        put("value_mtk", r.valueMtk?.let { JsonPrimitive(it) } ?: JsonNull)
        put("policy_version", r.policy.version); put("levels_required", r.levelsRequired); put("current_level", r.currentLevel)
        put("current_level_roles", buildJsonArray { r.policy.levels.getOrNull(r.currentLevel - 1)?.roles?.forEach { add(JsonPrimitive(it)) } })
        put("row_version", r.rowVersion)
        put("created_at", r.createdAt.w()); put("business_date", r.businessDate.toString())
        put("expires_at", r.expiresAt?.let { JsonPrimitive(it.w()) } ?: JsonNull)
        put("closed_at", r.closedAt?.let { JsonPrimitive(it.w()) } ?: JsonNull)
        put("applied", r.appliedAt != null)
        if (signed != null) {
            put("can_decide", canDecideNow(r, p, myReach, signed))
            put("can_withdraw", r.status == "pending" && r.makerUserId == p.userId)
        }
    }

    private fun detailJson(h: Handle, r: ApprovalRequestView, p: AronPrincipal, myReach: Reach): JsonObject {
        val signed = decisions(h, r.id)
        val base = toJson(r, p, myReach, signed)
        val timeline = buildJsonArray {
            add(buildJsonObject { put("kind", "submitted"); put("at", r.createdAt.w()); put("user_id", r.makerUserId); put("username", r.makerUsername?.let { JsonPrimitive(it) } ?: JsonNull); put("comment", r.reason) })
            signed.forEach { d ->
                add(buildJsonObject {
                    put("kind", if (d.decision == "approve") "approved_level" else "rejected"); put("level", d.level); put("at", d.at.w()); put("user_id", d.by)
                    put("username", d.username?.let { JsonPrimitive(it) } ?: JsonNull); put("role", d.role); put("comment", d.comment?.let { JsonPrimitive(it) } ?: JsonNull); put("business_date", d.businessDate.toString())
                })
            }
            if (r.closedAt != null && r.status in setOf("withdrawn", "superseded", "expired")) add(buildJsonObject {
                put("kind", r.status); put("at", r.closedAt.w()); put("user_id", r.closedBy?.let { JsonPrimitive(it) } ?: JsonNull); put("comment", r.closeComment?.let { JsonPrimitive(it) } ?: JsonNull)
                if (r.supersededBy != null) put("superseded_by", r.supersededBy)
            })
            if (r.appliedAt != null) add(buildJsonObject { put("kind", "applied"); put("at", r.appliedAt.w()) })
        }
        return JsonObject(base + mapOf("policy" to r.policy.toJson(), "timeline" to timeline, "scope_zone_ids" to buildJsonArray { r.scopeZoneIds.forEach { add(JsonPrimitive(it)) } }))
    }

    /** One request for the caller, with its timeline; 404 when it does not exist or the caller may not see it. */
    fun get(h: Handle, p: AronPrincipal, id: Long): JsonObject {
        val r = load(h, id) ?: throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval request $id")
        val myReach = reachOf(p)
        if (!canView(r, p, myReach)) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval request $id")
        return detailJson(h, r, p, myReach)
    }

    /**
     * Lists requests. [view]: `inbox` = pending requests the caller may decide now (level, not the maker, scope, distinct approvers),
     * `mine` = the caller's own requests, `all` = every request the caller may see. The scope is applied in SQL from the stored
     * zones and the caller's server-side reach, never from the client.
     */
    fun list(h: Handle, p: AronPrincipal, view: String, status: String?, subjectType: String?, limit: Int, cursor: Long?): ApprovalPage {
        val myReach = reachOf(p)
        val where = mutableListOf<String>()
        val reachSql = "(CAST(:national AS boolean) OR (cardinality(r.scope_zone_ids) = 0 AND NOT COALESCE((r.policy->>'scope_rule')::boolean, false)) OR (cardinality(r.scope_zone_ids) > 0 AND r.scope_zone_ids <@ CAST(:zones AS bigint[])))"
        val listedAny = "(EXISTS (SELECT 1 FROM jsonb_array_elements(r.policy->'levels') l WHERE l->'roles' @> to_jsonb(CAST(:role AS text))) OR (r.policy->>'fallback_user_id') = CAST(:uid AS text))"
        when (view) {
            "mine" -> where += "r.maker_user_id = :uid"
            "inbox" -> {
                where += "r.status = 'pending' AND r.maker_user_id <> :uid AND (r.expires_at IS NULL OR r.expires_at > now())"
                where += "((r.policy->'levels'->(r.current_level - 1)->'roles') @> to_jsonb(CAST(:role AS text)) OR (r.policy->>'fallback_user_id') = CAST(:uid AS text))"
                where += "(NOT COALESCE((r.policy->>'distinct_approvers')::boolean, true) OR NOT EXISTS (SELECT 1 FROM app.approval_decision d WHERE d.request_id = r.id AND d.decided_by = :uid))"
                where += reachSql
            }
            "all" -> where += "(r.maker_user_id = :uid OR ((CAST(:oversight AS boolean) OR $listedAny) AND $reachSql))"
            else -> throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid view", errors = listOf(FieldError("query.view", "invalid_value")))
        }
        if (status != null && view != "inbox") where += "r.status = :status"
        if (subjectType != null) where += "r.subject_type = :st"
        if (cursor != null) where += "r.id < :c"
        val q = h.createQuery("SELECT $REQ_COLS FROM app.approval_request r JOIN app.app_user u ON u.id = r.maker_user_id WHERE ${where.joinToString(" AND ")} ORDER BY r.id DESC LIMIT :lim")
            .bind("uid", p.userId).bind("lim", limit + 1)
        if (view != "mine") {
            q.bind("role", p.role.wire).bind("national", myReach.national).bindArray("zones", Long::class.javaObjectType, myReach.zoneIds.toList().ifEmpty { listOf(0L) })
            if (view == "all") q.bind("oversight", p.role in ApprovalRoles.OVERSIGHT)
        }
        if (status != null && view != "inbox") q.bind("status", status)
        if (subjectType != null) q.bind("st", subjectType)
        if (cursor != null) q.bind("c", cursor)
        val rows = q.map { rs, _ -> mapRequest(rs) }.list()
        val page = rows.take(limit)
        return ApprovalPage(page.map { toJson(it, p, myReach) }, if (rows.size > limit) page.last().id else null)
    }

    /** Policies for the portal: every registered subject type with the policy in force now, the latest version and the pending count. */
    fun listPolicies(h: Handle): List<JsonObject> {
        val today = today()
        return registry.types.map { t ->
            val pending = h.createQuery("SELECT count(*) FROM app.approval_request WHERE subject_type = :t AND status = 'pending'").bind("t", t).mapTo(Int::class.java).one()
            JsonObject(mapOf("subject_type" to JsonPrimitive(t), "policy" to policyFor(h, t, today).toJson(), "latest_version" to JsonPrimitive(latestVersion(h, t)), "pending_count" to JsonPrimitive(pending)))
        }
    }

    fun policyDetail(h: Handle, type: String): JsonObject {
        if (registry[type] == null) throw ApiProblem(ProblemCode.ERR_NOT_FOUND, "approval subject $type")
        val today = today()
        return JsonObject(
            mapOf(
                "subject_type" to JsonPrimitive(type), "policy" to policyFor(h, type, today).toJson(), "latest_version" to JsonPrimitive(latestVersion(h, type)),
                "history" to JsonArray(policyHistory(h, type)),
            ),
        )
    }
}
