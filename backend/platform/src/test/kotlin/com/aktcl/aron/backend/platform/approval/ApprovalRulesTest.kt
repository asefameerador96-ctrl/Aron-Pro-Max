package com.aktcl.aron.backend.platform.approval

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.jdbi.v3.core.Handle
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** D-APPROVAL-CORE-01: the approval rules that need no database (policy shape, levels and value bands, scope rule, canonical hash). */
class ApprovalRulesTest {
    private val today = LocalDate.of(2026, 12, 2)
    private val uuid = "5f0d3f0e-6f43-4c0c-9a5e-2f8e8e9e0a11"
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun parse(s: String, min: LocalDate? = null) = ApprovalPolicyRules.parse(obj(s), today, min)
    private fun problemOf(s: String, min: LocalDate? = null): ApiProblem = assertFailsWith<ApiProblem> { parse(s, min) }.also { assertEquals(ProblemCode.ERR_VALIDATION, it.code) }
    private fun pointerOf(s: String): String? = problemOf(s).errors.firstOrNull()?.pointer
    private val okBody = """{"request_uuid":"$uuid","mode":"maker_checker","levels":[{"roles":["TSO","DMO"]},{"roles":["SUPERADMIN","ADMIN"]}],"change_reason":"Two eyes on route targets"}"""

    @Test fun aValidPolicyParsesWithDefaults() {
        val p = parse(okBody)
        assertEquals("maker_checker", p.mode); assertEquals(2, p.levels.size)
        assertTrue(p.distinctApprovers, "distinct approvers default to true"); assertFalse(p.scopeRule); assertEquals(today, p.effectiveFrom)
    }

    @Test fun theDirectPolicyHasNoLevelsOrBands() {
        assertEquals("direct", parse("""{"request_uuid":"$uuid","mode":"direct","change_reason":"Back to direct commits"}""").mode)
        assertEquals("body.levels", pointerOf("""{"request_uuid":"$uuid","mode":"direct","levels":[{"roles":["TSO"]}],"change_reason":"Back to direct commits"}"""))
    }

    @Test fun shapeErrorsNameTheirPointer() {
        assertEquals("body.extra", pointerOf(okBody.dropLast(1) + ""","extra":1}"""))
        assertEquals("body.change_reason", pointerOf(okBody.replace("Two eyes on route targets", "short")))
        assertEquals("body.levels", pointerOf("""{"request_uuid":"$uuid","mode":"maker_checker","levels":[],"change_reason":"Two eyes on route targets"}"""))
        assertEquals("body.levels/0/roles/0", pointerOf(okBody.replace("\"TSO\"", "\"SR\"")), "an SR is no approver role")
        assertEquals("body.levels/0/roles", pointerOf(okBody.replace("\"TSO\",\"DMO\"", "\"TSO\",\"TSO\"")))
        assertEquals("body.levels", pointerOf(okBody.replace("""[{"roles":["TSO","DMO"]},{"roles":["SUPERADMIN","ADMIN"]}]""", (1..6).joinToString(",", "[", "]") { """{"roles":["TSO"]}""" })))
        assertEquals("body.request_uuid", pointerOf(okBody.replace(uuid, "not-a-uuid")))
        assertEquals("body.mode", pointerOf(okBody.replace("maker_checker", "auto")))
    }

    @Test fun valueBandsAreAscendingAndWithinTheLevelCount() {
        val bands = { b: String -> okBody.replace("\"change_reason\"", "\"value_bands\":$b,\"change_reason\"") }
        assertEquals(2, parse(bands("""[{"up_to_mtk":1000,"levels":1},{"up_to_mtk":5000,"levels":2}]""")).valueBands.size)
        assertEquals("body.value_bands/1/up_to_mtk", pointerOf(bands("""[{"up_to_mtk":5000,"levels":1},{"up_to_mtk":5000,"levels":2}]""")))
        assertEquals("body.value_bands/0/levels", pointerOf(bands("""[{"up_to_mtk":5000,"levels":3}]""")))
        assertEquals("body.value_bands/1/levels", pointerOf(bands("""[{"up_to_mtk":5000,"levels":2},{"up_to_mtk":9000,"levels":1}]""")))
        assertEquals("body.value_bands/0/up_to_mtk", pointerOf(bands("""[{"up_to_mtk":0,"levels":1}]""")))
    }

    @Test fun effectiveDateRules() {
        val withDate = { d: String -> okBody.replace("\"change_reason\"", "\"effective_from\":\"$d\",\"change_reason\"") }
        assertEquals("body.effective_from", pointerOf(withDate("2026-12-01")), "not in the past")
        assertEquals("body.effective_from", pointerOf(withDate("2028-01-01")), "at most a year ahead")
        assertEquals(LocalDate.of(2026, 12, 20), parse(withDate("2026-12-20")).effectiveFrom)
        assertEquals("before_current_version", problemOf(withDate("2026-12-05"), LocalDate.of(2026, 12, 10)).errors.first().code)
    }

    @Test fun theFingerprintIgnoresTheUuidAndKeyOrderButNotTheContent() {
        val a = parse(okBody).fingerprint
        assertEquals(a, parse(okBody.replace(uuid, "6a0d3f0e-6f43-4c0c-9a5e-2f8e8e9e0a22")).fingerprint)
        assertEquals(a, parse(okBody.replace("\"mode\":\"maker_checker\",", "\"distinct_approvers\":true,\"mode\":\"maker_checker\",")).fingerprint)
        assertNotEquals(a, parse(okBody.replace("\"DMO\"", "\"WM\"")).fingerprint)
    }

    private val policy = ApprovalPolicy(
        "t", 3, "maker_checker", listOf(ApprovalLevel(listOf("TSO")), ApprovalLevel(listOf("DMO", "SUPERADMIN")), ApprovalLevel(listOf("ADMIN"))),
        listOf(ApprovalValueBand(1_000, 1), ApprovalValueBand(10_000, 2)), true, true, 77L, null, today,
    )

    @Test fun valueBandsDecideHowManyLevelsAreNeeded() {
        assertEquals(1, policy.requiredLevels(1_000)); assertEquals(2, policy.requiredLevels(1_001)); assertEquals(2, policy.requiredLevels(10_000))
        assertEquals(3, policy.requiredLevels(10_001), "above every band: all levels"); assertEquals(3, policy.requiredLevels(null), "no value: all levels")
        assertEquals(0, ApprovalPolicy.direct("t").requiredLevels(5), "direct needs none"); assertTrue(ApprovalPolicy.direct("t").direct)
    }

    @Test fun levelsNameTheirRolesAndTheFallbackDecidesAny() {
        assertTrue(policy.levelAllows(1, Role.TSO, 1)); assertFalse(policy.levelAllows(2, Role.TSO, 1)); assertTrue(policy.levelAllows(2, Role.SUPERADMIN, 1))
        assertFalse(policy.levelAllows(3, Role.SUPERADMIN, 1)); assertTrue(policy.levelAllows(3, Role.TSO, 77), "the fallback user decides every level")
        assertTrue(policy.lists(Role.ADMIN, 1)); assertFalse(policy.lists(Role.WM, 1)); assertTrue(policy.lists(Role.WM, 77))
    }

    private fun reach(national: Boolean, vararg zones: Long) = Reach(1, Role.TSO, today, national, zones.toSet(), emptySet(), false, emptyList())

    @Test fun theScopeRuleNeedsReachOverEveryZoneOfTheSubject() {
        assertTrue(policy.reachOk(listOf(1, 2), reach(false, 1, 2, 3))); assertFalse(policy.reachOk(listOf(1, 4), reach(false, 1, 2, 3)))
        assertFalse(policy.reachOk(emptyList(), reach(false, 1)), "a subject with no geography is for national reach only")
        assertTrue(policy.reachOk(listOf(9), reach(true))); assertTrue(policy.reachOk(emptyList(), reach(true)))
        val noRule = ApprovalPolicy("t", 1, "maker_checker", policy.levels, emptyList(), false, true, null, null, today)
        assertFalse(noRule.reachOk(listOf(9), reach(false, 1)), "reach is enforced for a non-national caller even without scope_rule")
        assertTrue(noRule.reachOk(listOf(1), reach(false, 1))); assertTrue(noRule.reachOk(listOf(9), reach(true)))
        assertTrue(noRule.reachOk(emptyList(), reach(false)), "a subject with no geography is open to its listed roles without the rule")
    }

    @Test fun thePolicyJsonRoundTrips() {
        val back = ApprovalPolicy.fromJson(policy.toJson())
        assertEquals(policy.toJson(), back.toJson()); assertEquals(77L, back.fallbackUserId); assertEquals(3, back.levels.size)
    }

    @Test fun canonicalJsonAndTheHashIgnoreMemberOrder() {
        assertEquals(ApprovalRules.hashOf(obj("""{"b":1,"a":{"y":[1,2],"x":"s"}}""")), ApprovalRules.hashOf(obj("""{"a":{"x":"s","y":[1,2]},"b":1}""")))
        assertNotEquals(ApprovalRules.hashOf(obj("""{"a":[1,2]}""")), ApprovalRules.hashOf(obj("""{"a":[2,1]}""")), "array order is content")
        assertEquals(64, ApprovalRules.hashOf(null).length)
    }

    private fun subject(t: String) = object : ApprovalSubject {
        override val type = t
        override fun apply(h: Handle, request: ApprovalRequestView, actor: AronPrincipal) {}
    }

    @Test fun theRegistryAcceptsOnlyWellFormedUniqueTypes() {
        val r = ApprovalRegistry().register(subject("alpha_one"))
        assertEquals(listOf("alpha_one"), r.types)
        assertFailsWith<IllegalArgumentException> { r.register(subject("alpha_one")) }
        assertFailsWith<IllegalArgumentException> { r.register(subject("Bad-Type")) }
    }
}
