package com.aktcl.aron.feature.sale.domain

import com.aktcl.aron.rules.EntryUnits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D-SR-DAYFLOW-16 (vendor reconcile row 17): the quantity pop-up's Previous day, ADS and SDLW from the bundle's `outlet_sku_stats` when the phone's own memos cannot give them. Base units from the server, entry units on the phone (rule 5). */
class ServerSkuStatsTest {
    /** Outlet 7: SKU 105 (cigarette, 20 sticks a packet): prev 60 sticks, ADS 250 (2.50 sticks a day), SDLW 40; SKU 110 (id delta 5): prev 0, ADS 100, SDLW 0. Outlet 8 is another outlet. */
    private val json = """[{"outlet_id":7,"previous_day":"2026-11-10","items":[[105,60,250,40],[5,0,100,0]]},{"outlet_id":8,"previous_day":"2026-11-09","items":[[105,20,100,20]]}]"""
    private val cig = EntryUnits.resolve("stick", 20, "pack")

    @Test fun theItemsAreDeltaCodedPositionalQuadruplesOfTheRequestedOutletOnly() {
        val s = ServerSkuStats.parse(json, 7)
        assertEquals(setOf(105L, 110L), s.keys)
        assertEquals(ServerSkuFigures(60, 250, 40), s[105]); assertEquals(ServerSkuFigures(0, 100, 0), s[110])
        assertEquals(setOf(105L), ServerSkuStats.parse(json, 8).keys)
        assertEquals(emptyMap<Long, ServerSkuFigures>(), ServerSkuStats.parse(json, 99))
    }

    @Test fun aMalformedOrMissingSectionIsNothingNeverANumber() {
        assertEquals(emptyMap<Long, ServerSkuFigures>(), ServerSkuStats.parse(null, 7))
        assertEquals(emptyMap<Long, ServerSkuFigures>(), ServerSkuStats.parse("not json", 7))
        assertEquals("a triple is not a quadruple", emptyMap<Long, ServerSkuFigures>(), ServerSkuStats.parse("""[{"outlet_id":7,"previous_day":"2026-11-10","items":[[105,60,250]]}]""", 7))
        assertEquals(emptyMap<Long, ServerSkuFigures>(), ServerSkuStats.parse("""[{"outlet_id":7,"previous_day":"2026-11-10","items":[[105,60,250,-1]]}]""", 7))
    }

    @Test fun aPhoneWithNoLocalMemosShowsTheServerFiguresInTheEntryUnit() {
        val m = ServerSkuStats.merge(emptyMap(), ServerSkuStats.parse(json, 7)) { if (it == 105L) cig else null }
        // 60 sticks / 20 = 3 packets; 40 / 20 = 2; ADS 2.50 sticks a day = 0.125 packet = 12.5 hundredths, half up 13
        assertEquals(SkuStats("pack", previousDay = 3, adsHundredths = 13, sdlw = 2), m[105])
        assertNull("a SKU the phone cannot resolve keeps no server figure", m[110])
    }

    @Test fun aLocalFigureAlwaysWinsAndTheServerFillsTheRest() {
        val local = mapOf(105L to SkuStats("pack", previousDay = 9, adsHundredths = null, sdlw = null))
        val m = ServerSkuStats.merge(local, ServerSkuStats.parse(json, 7)) { cig }[105]!!
        assertEquals(9L, m.previousDay); assertEquals(13L, m.adsHundredths); assertEquals(2L, m.sdlw)
    }

    @Test fun aUnitMismatchStaysAsItIsSoThePopupShowsNaNotAMixedFigure() {
        val local = mapOf(105L to SkuStats("stick", previousDay = 9))
        assertEquals(local, ServerSkuStats.merge(local, ServerSkuStats.parse(json, 7)) { if (it == 105L) cig else null })
    }

    @Test fun aListedSkuNotBoughtOnThatDayIsAZeroNotNa() {
        val m = ServerSkuStats.merge(emptyMap(), ServerSkuStats.parse(json, 7)) { cig }[110]!!
        assertEquals(0L, m.previousDay); assertEquals(0L, m.sdlw); assertEquals(5L, m.adsHundredths) // 1.00 stick a day = 5 hundredths of a packet
    }

    @Test fun matchesCountInDozensWithTheirOwnFactor() {
        val match = EntryUnits.resolve("dozen", 1, "dozen")
        val m = ServerSkuStats.merge(emptyMap(), mapOf(300L to ServerSkuFigures(prevBase = 5, adsBaseHundredths = 150, sdlwBase = 2))) { match }[300]!!
        assertEquals(SkuStats("dozen", previousDay = 5, adsHundredths = 150, sdlw = 2), m)
    }
}
