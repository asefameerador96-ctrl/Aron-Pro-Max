package com.aktcl.aron.backend.platform.approval

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.FieldError
import com.aktcl.aron.contract.ProblemCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.util.UUID

/** A policy body that passed the shape rules (the rules that need the database follow in the engine). */
class ParsedPolicy(
    val requestUuid: UUID,
    val mode: String,
    val levels: List<ApprovalLevel>,
    val valueBands: List<ApprovalValueBand>,
    val scopeRule: Boolean,
    val distinctApprovers: Boolean,
    val fallbackUserId: Long?,
    val expireAfterDays: Int?,
    val effectiveFrom: LocalDate,
    val reason: String,
    /** SHA-256 of the canonical body without the request uuid: the same save made twice has the same fingerprint. */
    val fingerprint: String,
)

/** The shape rules of a saved policy (`PUT /v1/admin/approval-policies/{subject_type}`), with no database. */
object ApprovalPolicyRules {
    const val MAX_LEVELS = 5
    const val MAX_BANDS = 5
    const val MAX_VALUE_MTK = 10_000_000_000_000L
    private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    private val MEMBERS = setOf(
        "request_uuid", "mode", "levels", "value_bands", "scope_rule", "distinct_approvers", "fallback_user_id", "expire_after_days", "effective_from", "change_reason",
    )

    fun bad(pointer: String, code: String = "invalid_value"): Nothing =
        throw ApiProblem(ProblemCode.ERR_VALIDATION, "invalid $pointer", errors = listOf(FieldError(pointer, code)))

    private fun int(e: Any?, pointer: String, range: IntRange): Int {
        val p = e as? JsonPrimitive ?: bad(pointer, "invalid_type")
        if (p.isString || p is JsonNull) bad(pointer, "invalid_type")
        val v = p.content.takeIf { Regex("^-?[0-9]{1,10}$").matches(it) }?.toLongOrNull() ?: bad(pointer, "invalid_type")
        if (v !in range.first.toLong()..range.last.toLong()) bad(pointer, "out_of_range")
        return v.toInt()
    }

    private fun bool(e: Any?, pointer: String, default: Boolean): Boolean = when (val c = (e as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content) {
        null -> if (e == null) default else bad(pointer, "invalid_type")
        "true" -> true
        "false" -> false
        else -> bad(pointer, "invalid_type")
    }

    /**
     * [today] is the Dhaka business date, [minEffective] the latest stored version's `effective_from` (a new version never takes
     * effect before the one it follows). Throws 400 ERR_VALIDATION with a JSON pointer per problem.
     */
    fun parse(body: JsonObject, today: LocalDate, minEffective: LocalDate?): ParsedPolicy {
        body.keys.firstOrNull { it !in MEMBERS }?.let { bad("body.$it", "unknown_member") }
        val uuidText = (body["request_uuid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.request_uuid", "required")
        if (!UUID_V4.matches(uuidText)) bad("body.request_uuid")
        val reason = ((body["change_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.change_reason", "required")).trim()
        if (reason.length !in 10..500) throw ApiProblem(ProblemCode.ERR_VALIDATION, "a reason of 10 to 500 characters is required", errors = listOf(FieldError("body.change_reason", "length")))
        val mode = (body["mode"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.mode", "required")
        if (mode != "direct" && mode != "maker_checker") bad("body.mode")
        val levelsRaw = body["levels"] as? JsonArray ?: if (body["levels"] == null) JsonArray(emptyList()) else bad("body.levels", "invalid_type")
        val levels = levelsRaw.mapIndexed { i, el ->
            val o = el as? JsonObject ?: bad("body.levels/$i", "invalid_type")
            o.keys.firstOrNull { it != "roles" }?.let { bad("body.levels/$i/$it", "unknown_member") }
            val roles = (o["roles"] as? JsonArray ?: bad("body.levels/$i/roles", "required")).mapIndexed { j, r ->
                val name = (r as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad("body.levels/$i/roles/$j", "invalid_type")
                if (ApprovalRoles.APPROVERS.none { it.wire == name }) bad("body.levels/$i/roles/$j", "not_an_approver_role")
                name
            }
            if (roles.isEmpty()) bad("body.levels/$i/roles", "required")
            if (roles.toSet().size != roles.size) bad("body.levels/$i/roles", "duplicate")
            ApprovalLevel(roles)
        }
        if (mode == "direct" && levels.isNotEmpty()) bad("body.levels", "direct_has_no_levels")
        if (mode == "maker_checker" && levels.size !in 1..MAX_LEVELS) bad("body.levels", "length")
        val bandsRaw = body["value_bands"] as? JsonArray ?: if (body["value_bands"] == null) JsonArray(emptyList()) else bad("body.value_bands", "invalid_type")
        if (mode == "direct" && bandsRaw.isNotEmpty()) bad("body.value_bands", "direct_has_no_bands")
        if (bandsRaw.size > MAX_BANDS) bad("body.value_bands", "length")
        var prevUpTo = 0L
        var prevLevels = 0
        val bands = bandsRaw.mapIndexed { i, el ->
            val o = el as? JsonObject ?: bad("body.value_bands/$i", "invalid_type")
            o.keys.firstOrNull { it != "up_to_mtk" && it != "levels" }?.let { bad("body.value_bands/$i/$it", "unknown_member") }
            val upTo = (o["up_to_mtk"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.takeIf { Regex("^[0-9]{1,15}$").matches(it) }?.toLongOrNull()
                ?: bad("body.value_bands/$i/up_to_mtk", "invalid_type")
            if (upTo < 1 || upTo > MAX_VALUE_MTK) bad("body.value_bands/$i/up_to_mtk", "out_of_range")
            if (upTo <= prevUpTo) bad("body.value_bands/$i/up_to_mtk", "not_ascending")
            val lv = int(o["levels"], "body.value_bands/$i/levels", 1..MAX_LEVELS)
            if (lv > levels.size) bad("body.value_bands/$i/levels", "above_level_count")
            if (lv < prevLevels) bad("body.value_bands/$i/levels", "not_ascending")
            prevUpTo = upTo; prevLevels = lv
            ApprovalValueBand(upTo, lv)
        }
        val scope = bool(body["scope_rule"], "body.scope_rule", false)
        val distinct = bool(body["distinct_approvers"], "body.distinct_approvers", true)
        val fallback = body["fallback_user_id"]?.let { e ->
            if (e is JsonNull) null else (e as? JsonPrimitive)?.takeIf { !it.isString }?.content?.takeIf { Regex("^[1-9][0-9]{0,17}$").matches(it) }?.toLongOrNull() ?: bad("body.fallback_user_id")
        }
        val expire = body["expire_after_days"]?.let { e -> if (e is JsonNull) null else int(e, "body.expire_after_days", 1..365) }
        val effective = (body["effective_from"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: bad("body.effective_from") }
            ?: if (body["effective_from"] == null) today else bad("body.effective_from", "invalid_type")
        if (effective.isBefore(today)) bad("body.effective_from", "in_the_past")
        if (effective.isAfter(today.plusDays(365))) bad("body.effective_from", "out_of_range")
        if (minEffective != null && effective.isBefore(minEffective)) bad("body.effective_from", "before_current_version")
        // The fingerprint covers what the caller meant, not the transport: the uuid is left out, defaults are written out.
        val canonical = ApprovalRules.canonical(
            JsonObject(
                mapOf(
                    "mode" to JsonPrimitive(mode),
                    "levels" to JsonArray(levels.map { l -> JsonObject(mapOf("roles" to JsonArray(l.roles.map { JsonPrimitive(it) }))) }),
                    "value_bands" to JsonArray(bands.map { b -> JsonObject(mapOf("up_to_mtk" to JsonPrimitive(b.upToMtk), "levels" to JsonPrimitive(b.levels))) }),
                    "scope_rule" to JsonPrimitive(scope), "distinct_approvers" to JsonPrimitive(distinct),
                    "fallback_user_id" to (fallback?.let { JsonPrimitive(it) } ?: JsonNull), "expire_after_days" to (expire?.let { JsonPrimitive(it) } ?: JsonNull),
                    "effective_from" to JsonPrimitive(effective.toString()), "change_reason" to JsonPrimitive(reason),
                ),
            ),
        )
        return ParsedPolicy(UUID.fromString(uuidText), mode, levels, bands, scope, distinct, fallback, expire, effective, reason, ApprovalRules.sha256Hex(canonical))
    }
}
