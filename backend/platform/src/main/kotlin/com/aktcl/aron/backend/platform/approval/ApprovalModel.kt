package com.aktcl.aron.backend.platform.approval

import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The maker-checker approval engine (D-APPROVAL-CORE-01..). A module that wants its changes approved implements
 * [ApprovalSubject], registers it in the [ApprovalRegistry] at wiring time, and calls [ApprovalEngine.submit] where it would
 * otherwise commit. The engine owns the policy, the request, the levels, the decisions, the scope and the audit; the module owns
 * what the change is ([summarize], [scopeZones]), whether it is still valid ([validateAtDecide]) and what the final approval does
 * ([apply]). Nothing here touches a domain table.
 */
interface ApprovalSubject {
    /** Subject type key, `^[a-z][a-z0-9_]{1,40}$`; the key of the policy and of every request of this subject. */
    val type: String

    /** The small JSON object the inbox and the detail page show (counts, labels, totals); never personal text. Called at submit. */
    fun summarize(h: Handle, subjectId: String, payload: JsonElement?): JsonObject = JsonObject(emptyMap())

    /**
     * The zones (app.zone ids) the subject concerns, read from the database, never from the client. Empty = national or no
     * geography. The scope rule of a policy needs the approver's reach to cover all of them.
     */
    fun scopeZones(h: Handle, subjectId: String, payload: JsonElement?): Set<Long> = emptySet()

    /**
     * Builds the submission for the generic `POST /v1/admin/approvals` from the subject's own data (its draft); null (the default)
     * = this subject is submitted only through its own route. Must judge the maker's right to submit (throw an ApiProblem 403).
     */
    fun prepareSubmit(h: Handle, actor: AronPrincipal, subjectId: String, subjectVersion: Int?, body: JsonObject?): PreparedSubmission? = null

    /**
     * Runs inside the decide transaction before the last approval is recorded; throw an ApiProblem (409 ERR_CONFLICT) when the
     * subject changed or is no longer valid. A refused approval changes nothing.
     */
    fun validateAtDecide(h: Handle, request: ApprovalRequestView) {}

    /**
     * The effect of the final approval, run in the SAME transaction as the last decision: an exception rolls the approval back.
     * It runs once per request (the request row is locked and the status moves in the same transaction) and must itself be
     * idempotent on its own tables. [actor] is the last approver; the maker is [ApprovalRequestView.makerUserId].
     */
    fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal)

    /** Runs in the decide transaction of a rejection. */
    fun onReject(h: Handle, request: ApprovalRequestView, actor: AronPrincipal, comment: String?) {}

    /** Runs before the maker takes a pending request back; throw an ApiProblem (409) when the subject no longer allows it. */
    fun validateWithdraw(h: Handle, request: ApprovalRequestView) {}

    /** Runs in the transaction that closes a request without a decision: status withdrawn, superseded or expired. */
    fun onClosed(h: Handle, request: ApprovalRequestView, status: String) {}

    /**
     * The policy in force while the portal has stored no version for this subject type (lane targets-parity, D-TARGET-SET-03); null (the default) = direct.
     * Its version is 0. A stored version, a direct one included, replaces it.
     */
    fun defaultPolicy(): ApprovalPolicy? = null
}

/** What [ApprovalSubject.prepareSubmit] returns. */
class PreparedSubmission(val payload: JsonElement?, val valueMtk: Long? = null, val subjectVersion: Int? = null)

/** The subjects of one application, by type. Registered once at wiring; a later lane adds its subject here. */
class ApprovalRegistry {
    private val subjects = LinkedHashMap<String, ApprovalSubject>()

    fun register(subject: ApprovalSubject): ApprovalRegistry {
        require(TYPE_RE.matches(subject.type)) { "approval subject type ${subject.type}" }
        require(subjects.put(subject.type, subject) == null) { "approval subject ${subject.type} registered twice" }
        return this
    }

    operator fun get(type: String): ApprovalSubject? = subjects[type]
    val types: List<String> get() = subjects.keys.toList()

    companion object { val TYPE_RE = Regex("^[a-z][a-z0-9_]{1,40}$") }
}

/** Portal levels that may be named as approvers: the ones that can write (NATIONAL reads only, BRAND has no inbox). */
object ApprovalRoles {
    val APPROVERS: List<Role> = listOf(Role.TSO, Role.DMO, Role.WM, Role.NATIONAL, Role.ADMIN, Role.SUPERADMIN)

    /** Who may open the approval routes at all (the module gate and the handler judge the rest). */
    val ROUTE_ROLES: Set<Role> = setOf(Role.TSO, Role.DMO, Role.WM, Role.NATIONAL, Role.ADMIN, Role.SUPERADMIN)

    /** Roles that see every request they have reach over, besides the roles a policy lists. */
    val OVERSIGHT: Set<Role> = setOf(Role.ADMIN, Role.SUPERADMIN, Role.NATIONAL)
}

class ApprovalLevel(val roles: List<String>)

/** One value limit band: a request worth up to [upToMtk] needs only the first [levels] levels. */
class ApprovalValueBand(val upToMtk: Long, val levels: Int)

/** A policy version; [version] 0 is the built-in default (direct, never stored). */
class ApprovalPolicy(
    val subjectType: String,
    val version: Int,
    val mode: String,
    val levels: List<ApprovalLevel>,
    val valueBands: List<ApprovalValueBand>,
    val scopeRule: Boolean,
    val distinctApprovers: Boolean,
    val fallbackUserId: Long?,
    val expireAfterDays: Int?,
    val effectiveFrom: LocalDate?,
) {
    val direct: Boolean get() = mode == "direct"

    /** Levels a request of [valueMtk] needs: all of them, or fewer by the first band that holds the value. */
    fun requiredLevels(valueMtk: Long?): Int {
        if (direct) return 0
        if (valueMtk == null) return levels.size
        val band = valueBands.firstOrNull { valueMtk <= it.upToMtk } ?: return levels.size
        return band.levels.coerceIn(1, levels.size)
    }

    /** True when [role] (or the fallback user) may decide [level] (1-based). */
    fun levelAllows(level: Int, role: Role, userId: Long): Boolean =
        (fallbackUserId != null && fallbackUserId == userId) || levels.getOrNull(level - 1)?.roles?.contains(role.wire) == true

    /** True when [role] is named at any level, or [userId] is the fallback. */
    fun lists(role: Role, userId: Long): Boolean =
        (fallbackUserId != null && fallbackUserId == userId) || levels.any { role.wire in it.roles }

    /**
     * Server-side reach: a caller whose reach is not national must cover every zone of the subject, whatever the policy's scope_rule says
     * (a TSO, DMO or WM never sees or decides outside their assignment). A subject with no geography is open to its listed roles only when
     * scope_rule is off; with scope_rule on it is for national reach only.
     */
    fun reachOk(zones: Collection<Long>, reach: Reach): Boolean =
        reach.national || (if (zones.isEmpty()) !scopeRule else reach.zoneIds.containsAll(zones))

    fun toJson(): JsonObject = buildJsonObject {
        put("subject_type", subjectType); put("version", version); put("mode", mode)
        put("levels", buildJsonArray { levels.forEach { l -> add(buildJsonObject { put("roles", buildJsonArray { l.roles.forEach { add(JsonPrimitive(it)) } }) }) } })
        put("value_bands", buildJsonArray { valueBands.forEach { b -> add(buildJsonObject { put("up_to_mtk", b.upToMtk); put("levels", b.levels) }) } })
        put("scope_rule", scopeRule); put("distinct_approvers", distinctApprovers)
        put("fallback_user_id", fallbackUserId?.let { JsonPrimitive(it) } ?: JsonNull)
        put("expire_after_days", expireAfterDays?.let { JsonPrimitive(it) } ?: JsonNull)
        put("effective_from", effectiveFrom?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
    }

    companion object {
        /** The default of every subject type: no approval, the subject commits as it always did. */
        fun direct(subjectType: String) = ApprovalPolicy(subjectType, 0, "direct", emptyList(), emptyList(), false, true, null, null, null)

        fun fromJson(o: JsonObject): ApprovalPolicy = ApprovalPolicy(
            subjectType = (o["subject_type"] as JsonPrimitive).content,
            version = (o["version"] as JsonPrimitive).content.toInt(),
            mode = (o["mode"] as JsonPrimitive).content,
            levels = (o["levels"] as? JsonArray).orEmpty().map { l -> ApprovalLevel(((l as JsonObject)["roles"] as JsonArray).map { (it as JsonPrimitive).content }) },
            valueBands = (o["value_bands"] as? JsonArray).orEmpty().map { b -> b as JsonObject; ApprovalValueBand((b["up_to_mtk"] as JsonPrimitive).content.toLong(), (b["levels"] as JsonPrimitive).content.toInt()) },
            scopeRule = (o["scope_rule"] as? JsonPrimitive)?.content == "true",
            distinctApprovers = (o["distinct_approvers"] as? JsonPrimitive)?.content != "false",
            fallbackUserId = (o["fallback_user_id"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toLongOrNull(),
            expireAfterDays = (o["expire_after_days"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toIntOrNull(),
            effectiveFrom = (o["effective_from"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.let(LocalDate::parse),
        )
    }
}

/** One request as the engine holds it. */
class ApprovalRequestView(
    val id: Long,
    val requestUuid: UUID,
    val subjectType: String,
    val subjectId: String,
    val subjectVersion: Int?,
    val payload: JsonElement?,
    val payloadHash: String,
    val summary: JsonObject,
    val valueMtk: Long?,
    val scopeZoneIds: List<Long>,
    val makerUserId: Long,
    val makerUsername: String?,
    val makerRole: String,
    val reason: String,
    val status: String,
    val policy: ApprovalPolicy,
    val levelsRequired: Int,
    val currentLevel: Int,
    val rowVersion: Int,
    val expiresAt: Instant?,
    val businessDate: LocalDate,
    val createdAt: Instant,
    val closedAt: Instant?,
    val closedBy: Long?,
    val closeComment: String?,
    val supersededBy: Long?,
    val appliedAt: Instant?,
)

/** What [ApprovalEngine.submit] returns to a module. */
sealed class SubmitOutcome {
    /** The policy is direct: nothing was recorded; the module commits as it always did. */
    class Direct(val policy: ApprovalPolicy) : SubmitOutcome()

    /** A request was recorded (or an earlier identical submission was found: [replayed]). */
    class Submitted(val request: ApprovalRequestView, val replayed: Boolean) : SubmitOutcome()
}

/** What a module hands [ApprovalEngine.submit]. */
class SubmitInput(
    val requestUuid: UUID,
    val subjectType: String,
    val subjectId: String,
    val subjectVersion: Int? = null,
    val payload: JsonElement? = null,
    val reason: String,
    val valueMtk: Long? = null,
)

/** Rules with no database: canonical JSON and its hash, shared by the engine and its tests. */
object ApprovalRules {
    /** Members sorted at every depth, so the same content always has the same text and the same hash. */
    fun canonical(e: JsonElement?): String = when (e) {
        null, is JsonNull -> "null"
        is JsonObject -> e.entries.sortedBy { it.key }.joinToString(",", "{", "}") { (k, v) -> JsonPrimitive(k).toString() + ":" + canonical(v) }
        is JsonArray -> e.joinToString(",", "[", "]") { canonical(it) }
        is JsonPrimitive -> e.toString()
    }

    fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    fun hashOf(payload: JsonElement?): String = sha256Hex(canonical(payload))
}
