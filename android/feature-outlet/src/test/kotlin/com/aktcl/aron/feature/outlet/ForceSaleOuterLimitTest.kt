package com.aktcl.aron.feature.outlet

import com.aktcl.aron.core.database.entity.CaptureMeta
import com.aktcl.aron.core.database.entity.GeoFixEntity
import com.aktcl.aron.core.database.entity.VisitEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * D-GEOCALL-01: the outer limit of a force sale (the vendor's `override_allowed_distance`, default 1000 m). A force sale is the way round an out-of-range fix, not
 * round the shop being somewhere else: beyond the limit the phone refuses it, offline, from the value downloaded with the outlet. The mock and accuracy rules of
 * docs/05 are not touched. Every case is offline by construction (no network port exists in the flow).
 */
class ForceSaleOuterLimitTest {
    private class FakeFixes(private val queue: ArrayDeque<FixReading>) : LocationFixSource {
        override suspend fun readFix(purpose: String, refreshCount: Int): FixReading = queue.removeFirst()
    }

    private class Recorder : VisitCommitter {
        val visits = mutableListOf<Pair<VisitEntity, GeoFixEntity>>()
        override suspend fun commit(visit: VisitEntity, fix: GeoFixEntity) { visits += visit to fix }
    }

    private fun outlet(limit: Int = 1000, located: Boolean = true) = VisitOutlet(
        outletId = 50001, routeId = 10231, name = "Rahim Store", code = "DHK-344-003",
        lat = if (located) 23.7938 else null, lng = if (located) 90.4042 else null, locationBasis = if (located) "master" else "none",
        radiusM = 100, maxAccuracyM = 50, forceSaleMaxM = limit,
    )

    private fun fix(metresNorth: Double, acc: Double? = 10.0, mock: Boolean = false) =
        FixReading(status = "ok", lat = 23.7938 + metresNorth / 111_195.0, lng = 90.4042, accuracyM = acc, isMock = mock)

    private fun flow(fixes: List<FixReading>, rec: Recorder = Recorder()): Pair<VisitFlow, Recorder> {
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1000, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        var seq = 0
        return VisitFlow(FakeFixes(ArrayDeque(fixes)), meta, rec, VisitSession(), { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "2026-10-07T04:00:00.000Z" }, { ++seq }) to rec
    }

    /** Opens, spends every refresh, and returns the undecided state the screen shows. */
    private suspend fun exhaust(f: VisitFlow, o: VisitOutlet): VisitUiState.NeedsDecision {
        var st = f.open(o)
        repeat(3) { st = f.refresh() }
        return st as VisitUiState.NeedsDecision
    }

    @Test fun aForceSaleWithinTheDefaultLimitIsStillAvailable() = runTest {
        val (f, rec) = flow(List(4) { fix(600.0) })
        val st = exhaust(f, outlet())
        assertTrue(st.forceSaleAvailable)
        assertFalse(st.tooFarForForceSale)
        assertTrue(f.forceSale("location_change", UUID.randomUUID().toString()) is VisitUiState.Open)
        assertEquals("force_sale", rec.visits.single().first.geoAction)
    }

    @Test fun aForceSaleBeyondTheDefaultLimitIsRefusedOnThePhone() = runTest {
        val (f, rec) = flow(List(4) { fix(1500.0) })
        val st = exhaust(f, outlet())
        assertEquals("out_of_range", st.result.verdict.wire)
        assertTrue(st.tooFarForForceSale)
        assertFalse(st.forceSaleAvailable)
        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { f.forceSale("internet_problem", UUID.randomUUID().toString()) } }
        assertTrue("nothing is committed when the force sale is refused", rec.visits.isEmpty())
    }

    @Test fun theLimitIsPerOutletNotTheRadius() = runTest {
        val (f, _) = flow(List(4) { fix(600.0) })
        val tight = exhaust(f, outlet(limit = 300))
        assertTrue(tight.tooFarForForceSale)
        assertEquals(300, tight.outlet.forceSaleMaxM)
        val (g, _) = flow(List(4) { fix(2500.0) })
        val wide = exhaust(g, outlet(limit = 5000))
        assertTrue(wide.forceSaleAvailable)
    }

    // D-OWNER-FOLLOW-APSIS-01: Force Sale is offered at once, so the outer limit is judged at once too: 1500 m is beyond the 1000 m limit, Refresh stays beside it
    @Test fun outOfRangeJudgesTheOuterLimitAtOnceAndKeepsRefresh() = runTest {
        val (f, _) = flow(listOf(fix(1500.0)))
        val st = f.open(outlet()) as VisitUiState.NeedsDecision
        assertTrue(st.refreshLeft)
        assertFalse(st.forceSaleAvailable)
        assertTrue("beyond the outer limit: Force Sale is hidden", st.tooFarForForceSale)
    }

    @Test fun aVagueFixOnlyCountsThePartOfTheDistanceItsAccuracyCannotExplain() = runTest {
        // 1100 m with 400 m accuracy (limit 50 m for a good fix): at least 700 m away, within the 1000 m limit: the force sale stays
        val (f, _) = flow(List(4) { fix(1100.0, acc = 400.0) })
        val st = exhaust(f, outlet())
        assertEquals("accuracy_too_low", st.result.verdict.wire)
        assertTrue(st.forceSaleAvailable)
        // 2000 m with 400 m accuracy: at least 1600 m away
        val (g, _) = flow(List(4) { fix(2000.0, acc = 400.0) })
        val far = exhaust(g, outlet())
        assertTrue(far.tooFarForForceSale)
    }

    @Test fun aMockedFixKeepsItsOwnRuleAndIsNotJudgedByDistance() = runTest {
        val (f, rec) = flow(listOf(fix(5000.0, mock = true)))
        val st = f.open(outlet())
        assertTrue("a mocked fix is blocked by the mock rule, as before", st is VisitUiState.Blocked)
        assertEquals("blocked", rec.visits.single().first.geoAction)
    }

    @Test fun anOutletWithNoLocationHasNoDistanceSoTheForceSaleIsNotRefused() = runTest {
        val (f, _) = flow(listOf(fix(0.0)))
        val st = f.open(outlet(located = false)) as VisitUiState.NeedsDecision
        assertEquals("no_outlet_location", st.result.verdict.wire)
        assertTrue(st.forceSaleAvailable)
        assertFalse(st.tooFarForForceSale)
    }
}
