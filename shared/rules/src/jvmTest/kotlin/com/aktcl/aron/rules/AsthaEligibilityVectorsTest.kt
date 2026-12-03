package com.aktcl.aron.rules

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** D-MONEY-04: the shared eligibility rule against the vectors the server and the phone also read (contract/fixtures/astha-eligibility-vectors.json). */
class AsthaEligibilityVectorsTest {
    private val text: String = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "contract/fixtures/astha-eligibility-vectors.json") }.first { it.isFile }.readText(Charsets.UTF_8)

    /** A tiny reader for the fixture (no JSON library in this module): the cases are one per line. */
    private data class Case(val name: String, val quarter: String, val rows: List<AsthaEligibility.Row>, val expect: AsthaEligibility.Verdict)

    private fun cases(): List<Case> = text.lines().filter { it.contains("\"name\"") }.map { line ->
        fun str(k: String) = Regex("\"$k\": \"([^\"]*)\"").find(line)!!.groupValues[1]
        val rowsText = Regex("\"rows\": \\[(.*)\\], \"expect\"").find(line)!!.groupValues[1]
        val rows = Regex("\\[([^\\[\\]]*)\\]").findAll(rowsText).map { m ->
            val p = m.groupValues[1].split(",").map { it.trim() }
            AsthaEligibility.Row(p[0].toLongOrNull(), p[1].toLong(), p[2].toLong(), p[3].toLong(), p[4].toLong())
        }.toList()
        Case(str("name"), str("quarter"), rows, AsthaEligibility.Verdict.valueOf(str("expect").uppercase()))
    }

    @Test fun everyVectorGivesItsVerdict() {
        val all = cases()
        assertTrue(all.size >= 14, "the fixture has its cases")
        all.forEach { assertEquals(it.expect, AsthaEligibility.of(it.quarter, it.rows), it.name) }
    }

    @Test fun theSwitchQuarterIsBrandByBrand() {
        assertTrue(AsthaEligibility.eachBrand("2026-Q4")); assertTrue(AsthaEligibility.eachBrand("2027-Q1"))
        assertTrue(!AsthaEligibility.eachBrand("2026-Q3")); assertTrue(!AsthaEligibility.eachBrand("2025-Q4"))
    }
}
