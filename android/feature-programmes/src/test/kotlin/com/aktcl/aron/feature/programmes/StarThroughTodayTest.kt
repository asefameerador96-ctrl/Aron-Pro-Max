package com.aktcl.aron.feature.programmes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * D-SR-DAYFLOW-14: the Lifting Star counts today (vendor screenshot of the 11th: EWD 10, WD 26). The server's row is at the last closed day (EWD 9, STD 34 base = 2.833 dozen); this phone's memos of today go into the STD
 * and today is an elapsed working day, through the shared StarProgress rule. Only a complete picture is folded.
 */
class StarThroughTodayTest {
    private val star = RouteStar(
        programmeId = 3, name = "Star", nameBn = null, month = "2026-11", throughDate = "2026-11-10", asOf = null, srName = null, srCode = null, routeName = "R",
        lmwd = 26, wd = 26, ewd = 9, targetMilli = 20_000, stdMilli = 2_833, projectionMilli = 8_187, achievementBp = 4_093, lmsMilli = 12_250, lmadsMilli = 471, padsMilli = 315, growthBp = -3_309,
        statusEn = "Keep Pushing", statusBn = "bn", achievedSlab = null, slabAmountMtk = null, projectedSlab = null, projectedAmountMtk = null, unitDivisor = 12, skuCategory = "match",
    )
    private val cal = SentCalendar("2026-11", 26, 9, 16, true, 26, "2026-11-10", null)
    private fun today(qty: Long, memos: Long = 1, unconfirmed: Int = 0, incomplete: Boolean = false, unknownSku: Boolean = false, failed: Boolean = false) =
        StarToday(qty, 12, memos, unconfirmed, incomplete, failed = failed, unknownSku = unknownSku)
    private val rules = Json.parseToJsonElement(
        """{"slab1_label":"S1","slab1_min_bp":1000,"slab1_amount_mtk":1000000,"slab2_label":"S2","slab2_min_bp":4300,"slab2_amount_mtk":2500000,"status1_min_bp":0,"status1_en":"Keep Pushing","status1_bn":"b1","status2_min_bp":10000,"status2_en":"On Track","status2_bn":"b2"}""",
    ) as JsonObject

    @Test fun todayCountsAsAnElapsedDayAndTheMemosOfTodayGoIntoTheStd() {
        val r = StarThroughToday.apply(star, cal, today(6), "2026-11-11", null)!!
        assertEquals(10, r.ewd)
        assertEquals(3_333L, r.stdMilli) // (34 + 6) base units / 12
        assertEquals(333L, r.padsMilli); assertEquals(8_667L, r.projectionMilli); assertEquals(4_333L, r.achievementBp); assertEquals(-2_925L, r.growthBp); assertEquals(471L, r.lmadsMilli)
        assertEquals(12_250L, r.lmsMilli); assertEquals("no rules in the bundle: the pills stay as sent", "Keep Pushing", r.statusEn)
    }

    @Test fun theSlabAndStatusPillsFollowTheRecomputedFiguresWhenTheBundleCarriesTheRules() {
        val r = StarThroughToday.apply(star, cal, today(6), "2026-11-11", rules)!!
        assertEquals("S2", r.projectedSlab); assertEquals(2_500_000L, r.projectedAmountMtk) // projection 43.33 percent reaches S2 (4300)
        assertEquals("S1", r.achievedSlab); assertEquals(1_000_000L, r.slabAmountMtk) // actual 3333 / 20000 = 16.67 percent reaches S1 (1000) only
        assertEquals("Keep Pushing", r.statusEn); assertEquals("b1", r.statusBn)
    }

    /** D-PROGRAMME-RULES-05: a ladder longer than the old 6 slabs / 4 lines is recomputed in full (the server leaves out whatever is above its own limit, so what the phone finds is the server's ladder). */
    @Test fun aLadderOfEightSlabsAndSixLinesIsReadInFullAndALoweredOneIsReadAsSent() {
        fun ladder(slabs: Int, bands: Int) = Json.parseToJsonElement(
            "{" + (1..slabs).joinToString(",") { "\"slab${it}_label\":\"R$it\",\"slab${it}_min_bp\":${it * 500},\"slab${it}_amount_mtk\":${it * 1000}" } + "," +
                (1..bands).joinToString(",") { "\"status${it}_min_bp\":${it * 1000},\"status${it}_en\":\"B$it\",\"status${it}_bn\":\"b$it\"" } + "}",
        ) as JsonObject
        val wide = StarThroughToday.apply(star, cal, today(6), "2026-11-11", ladder(8, 6))!!   // projection 43.33 percent: slab 8 needs 4000 bp, status 4 needs 4000 bp, status 5 needs 5000 bp
        assertEquals("R8", wide.projectedSlab); assertEquals(8_000L, wide.projectedAmountMtk); assertEquals("B4", wide.statusEn)
        val narrow = StarThroughToday.apply(star, cal, today(6), "2026-11-11", ladder(3, 2))!!   // only what the server sent
        assertEquals("R3", narrow.projectedSlab); assertEquals(3_000L, narrow.projectedAmountMtk); assertEquals("B2", narrow.statusEn)
    }

    @Test fun aDayThatIsNotAWorkingDayDoesNotAddAnElapsedDayButItsMemosStillCount() {
        val r = StarThroughToday.apply(star, cal.copy(todayIsWorking = false), today(6), "2026-11-11", null)!!
        assertEquals(9, r.ewd) // the shared THROUGH_TODAY rule counts today only when it is a working day
        assertEquals(3_333L, r.stdMilli)
    }

    @Test fun anIncompleteOrStalePictureKeepsTheServersRow() {
        assertNull(StarThroughToday.apply(star, cal, today(6, unconfirmed = 1), "2026-11-11", null))
        assertNull(StarThroughToday.apply(star, cal, today(6, incomplete = true), "2026-11-11", null))
        assertNull(StarThroughToday.apply(star, cal, today(6, unknownSku = true), "2026-11-11", null))
        assertNull(StarThroughToday.apply(star, cal, today(6, failed = true), "2026-11-11", null))
        assertNull(StarThroughToday.apply(star, cal, null, "2026-11-11", null))
        assertNull("no business date", StarThroughToday.apply(star, cal, today(6), null, null))
        assertNull("the figures are two days old", StarThroughToday.apply(star, cal, today(6), "2026-11-12", null))
        assertNull("a new month", StarThroughToday.apply(star, cal, today(6), "2026-12-01", null))
        assertNull("a divisor above 1000 cannot be turned back into base units exactly", StarThroughToday.apply(star.copy(unitDivisor = 2_000), cal, today(6), "2026-11-11", null))
    }

    @Test fun rulesAreReadFromTheStoredProgrammesSection() {
        val json = """{"programmes":[{"programme_id":9,"rules":{"slab1_min_bp":1}},{"programme_id":3,"rules":{"slab1_label":"S1","slab1_min_bp":3000}}]}"""
        assertEquals("S1", (StarThroughToday.rulesOf(json, 3)!!["slab1_label"] as JsonPrimitive).content)
        assertNull(StarThroughToday.rulesOf(json, 4)); assertNull(StarThroughToday.rulesOf(null, 3))
    }
}
