package com.aktcl.aron.feature.outlet

import com.aktcl.aron.core.database.entity.CaptureMeta
import com.aktcl.aron.core.database.entity.GeoFixEntity
import com.aktcl.aron.core.database.entity.VisitEntity
import com.aktcl.aron.rules.MockPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** F-SR-017 / F-SR-019: opens the visit and runs the geo check with no network; every case is offline by construction. */
class VisitFlowTest {
    private class FakeFixes(private val queue: ArrayDeque<FixReading>) : LocationFixSource {
        var reads = 0
        val purposes = mutableListOf<String>()
        val counts = mutableListOf<Int>()
        override suspend fun readFix(purpose: String, refreshCount: Int): FixReading {
            reads++
            purposes += purpose
            counts += refreshCount
            return queue.removeFirst()
        }
    }

    private class Recorder : VisitCommitter {
        val visits = mutableListOf<Pair<VisitEntity, GeoFixEntity>>()
        override suspend fun commit(visit: VisitEntity, fix: GeoFixEntity) { visits += visit to fix }
    }

    private val outlet = VisitOutlet(
        outletId = 50001, routeId = 10231, name = "Rahim Store", code = "DHK-344-003",
        lat = 23.7938, lng = 90.4042, locationBasis = "master", radiusM = 100, maxAccuracyM = 50, forceSaleMaxM = 5000, // the fixtures force-sell about 1.1 km away: ForceSaleOuterLimitTest covers the limit
    )

    private fun fix(lat: Double = 23.7938, lng: Double = 90.4042, acc: Double? = 10.0, mock: Boolean = false, status: String = "ok") =
        FixReading(status = status, lat = if (status == "ok") lat else null, lng = if (status == "ok") lng else null, accuracyM = acc, isMock = mock)

    private fun flow(fixes: List<FixReading>, settings: GeoSettings = GeoSettings.DEFAULT, rec: Recorder = Recorder(), session: VisitSession = VisitSession()): Triple<VisitFlow, Recorder, FakeFixes> {
        val src = FakeFixes(ArrayDeque(fixes))
        val meta = CaptureMetaProvider { r ->
            CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1000, 3, 0, true, r, null, "2026-10-07:1", false, 5)
        }
        var seq = 0
        val f = VisitFlow(src, meta, rec, session, { settings }, { UUID.randomUUID().toString() }, { "2026-10-07T04:00:00.000Z" }, { ++seq })
        return Triple(f, rec, src)
    }

    private fun farLat() = 23.7938 + 0.01 // about 1.1 km

    @Test fun inRangeOpensTheVisitAtOnceWithOneFix() = runTest {
        val (f, rec, src) = flow(listOf(fix()))
        val st = f.open(outlet)
        assertTrue(st is VisitUiState.Open)
        assertEquals(1, src.reads)
        assertEquals(1, rec.visits.size)
        val (v, gf) = rec.visits[0]
        assertEquals("in_range", v.geoVerdict)
        assertEquals("sale_allowed", v.geoAction)
        assertEquals(gf.clientUuid, v.fixClientUuid)
        assertEquals(v.clientUuid, gf.ownerClientUuid)
        assertEquals(0, gf.refreshCount)
        assertTrue((st as VisitUiState.Open).visit.geoValidated)
    }

    @Test fun outOfRangeCommitsNothingAndOffersForceSaleAndRefreshTogether() = runTest {
        // D-OWNER-FOLLOW-APSIS-01 (supersedes force sale only after three refreshes): both at once, zero refreshes done
        val (f, rec, _) = flow(listOf(fix(lat = farLat())))
        val st = f.open(outlet) as VisitUiState.NeedsDecision
        assertEquals("out_of_range", st.result.verdict.wire)
        assertTrue(st.refreshLeft)
        assertTrue(st.forceSaleAvailable)
        assertTrue(rec.visits.isEmpty())
    }

    @Test fun withRefreshMaxZeroOutOfRangeStillOffersBothAndNoFixStaysRefreshFirst() = runTest {
        val zero = GeoSettings.DEFAULT.copy(policyBase = GeoSettings.DEFAULT.policyBase.copy(refreshMax = 0))
        val (f, _, _) = flow(listOf(fix(lat = farLat())), zero)
        val st = f.open(outlet) as VisitUiState.NeedsDecision
        assertTrue(st.refreshLeft); assertTrue(st.forceSaleAvailable)
        val (g, _, _) = flow(listOf(fix(status = "timeout", acc = null)), zero)
        val nf = g.open(outlet) as VisitUiState.NeedsDecision
        assertEquals("no_fix", nf.result.verdict.wire)
        assertTrue(nf.refreshLeft); assertFalse(nf.forceSaleAvailable) // refresh-first, floor of one
    }

    @Test fun unconfiguredPhoneKeepsNoFixAndLowAccuracyRefreshFirstUntilThreeRefreshes() = runTest {
        val cfg = GeoSettings.fromConfig(null, null, null)
        val (f, _, _) = flow(List(4) { fix(status = "timeout", acc = null) }, cfg)
        var st = f.open(outlet) as VisitUiState.NeedsDecision
        assertFalse(st.forceSaleAvailable)
        st = f.refresh() as VisitUiState.NeedsDecision; assertFalse(st.forceSaleAvailable) // 1 refresh
        st = f.refresh() as VisitUiState.NeedsDecision; assertFalse(st.forceSaleAvailable) // 2 refreshes
        st = f.refresh() as VisitUiState.NeedsDecision; assertTrue(st.forceSaleAvailable) // 3 refreshes
        val (g, _, _) = flow(List(4) { fix(acc = 500.0) }, cfg)
        var lo = g.open(outlet) as VisitUiState.NeedsDecision
        assertEquals("accuracy_too_low", lo.result.verdict.wire)
        assertFalse(lo.forceSaleAvailable)
        lo = g.refresh() as VisitUiState.NeedsDecision; assertFalse(lo.forceSaleAvailable)
        lo = g.refresh() as VisitUiState.NeedsDecision; assertFalse(lo.forceSaleAvailable)
    }

    @Test fun theConfigReachesTheGateAndTheDefaultStaysThree() {
        assertEquals(3, GeoSettings.DEFAULT.policyBase.refreshMax)
        assertEquals(3, GeoSettings.fromConfig(null, null, null).policyBase.refreshMax) // absent key: unchanged
        assertEquals(0, GeoSettings.fromConfig("0", null, null).policyBase.refreshMax)
        assertEquals(5, GeoSettings.fromConfig(" 5 ", null, null).policyBase.refreshMax)
        assertEquals(3, GeoSettings.fromConfig("9", "junk", "maybe").policyBase.refreshMax) // out of bounds or junk: ignored
        assertEquals(com.aktcl.aron.rules.NoLocationPolicy.BLOCK, GeoSettings.fromConfig(null, "\"block\"", null).policyBase.noLocationPolicy)
        assertEquals(false, GeoSettings.fromConfig(null, null, "false").forceRequiresPhoto)
    }

    @Test fun refreshReEvaluatesAndCanFlipToInRange() = runTest {
        val (f, rec, src) = flow(listOf(fix(lat = farLat()), fix()))
        f.open(outlet)
        val st = f.refresh()
        assertTrue(st is VisitUiState.Open)
        assertEquals(listOf("visit_open", "visit_open"), src.purposes); assertEquals(listOf(0, 1), src.counts)
        assertEquals(1, rec.visits[0].second.refreshCount)
    }

    @Test fun refreshIsCappedAtRefreshMaxThenForceSaleOpens() = runTest {
        val far = fix(lat = farLat())
        val (f, rec, src) = flow(List(4) { far })
        var st = f.open(outlet)
        repeat(3) { st = f.refresh() }
        st as VisitUiState.NeedsDecision
        assertFalse(st.refreshLeft)
        assertTrue(st.forceSaleAvailable)
        assertEquals(4, src.reads)
        assertEquals(st, f.refresh()) // capped: no further read
        assertEquals(4, src.reads)
        assertTrue(rec.visits.isEmpty())
    }

    @Test fun forceSaleNeedsReasonAndPhotoAndRecordsThem() = runTest {
        val far = fix(lat = farLat())
        val (f, rec, _) = flow(List(4) { far })
        f.open(outlet); repeat(3) { f.refresh() }
        val photo = UUID.randomUUID().toString()
        val st = f.forceSale("location_change", photo) as VisitUiState.Open
        val v = rec.visits.single().first
        assertEquals("force_sale", v.geoAction)
        assertEquals("out_of_range", v.geoVerdict)
        assertEquals("location_change", v.geoForceReasonCode)
        assertEquals(photo, v.geoForcePhotoUuid)
        assertEquals("force_sale", rec.visits.single().second.purpose)
        assertTrue(st.visit.photoValidated)
        assertFalse(st.visit.geoValidated)
    }

    @Test fun forceSaleWithoutPhotoIsRefused() = runTest {
        val far = fix(lat = farLat())
        val (f, rec, _) = flow(List(4) { far })
        f.open(outlet); repeat(3) { f.refresh() }
        val e = runCatching { f.forceSale("internet_problem", null) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertTrue(rec.visits.isEmpty())
    }

    // D-OWNER-FOLLOW-APSIS-01: out of range no longer needs the refreshes first; an unreadable fix still does (this test pinned the old rule with an out-of-range fix)
    @Test fun forceSaleBeforeRefreshesAreUsedUpIsRefusedForAnUnreadableFix() = runTest {
        val (f, _, _) = flow(listOf(fix(status = "timeout", acc = null)))
        f.open(outlet)
        assertTrue(runCatching { f.forceSale("internet_problem", UUID.randomUUID().toString()) }.exceptionOrNull() is IllegalStateException)
    }

    // D-OWNER-MDM-02: this test used to pin "a mocked fix leaves the force-sale path open" (default silent_flag). A fake
    // location is a HARD signal now and refuses the geo-validated action: the visit is recorded as blocked, no force sale.
    @Test fun mockedFixIsNeverValid() = runTest {
        val session = VisitSession()
        val (f, rec, _) = flow(listOf(fix(mock = true)), session = session) // at the outlet's own coordinates
        val st = f.open(outlet)
        assertTrue(st is VisitUiState.Blocked)
        assertEquals("mocked", rec.visits.single().first.geoVerdict)
        assertEquals("blocked", rec.visits.single().first.geoAction)
        assertNull(session.current.value)
    }

    @Test fun theBundleCannotSoftenTheRefusalOfAFakeLocation() = runTest {
        for (mp in MockPolicy.entries) {
            val s = GeoSettings.DEFAULT.copy(policyBase = GeoSettings.DEFAULT.policyBase.copy(mockPolicy = mp))
            val (f, rec, _) = flow(listOf(fix(mock = true)), s)
            assertTrue("$mp", f.open(outlet) is VisitUiState.Blocked)
            assertEquals("blocked", rec.visits.single().first.geoAction)
        }
    }

    @Test fun aHardSpoofSignalOtherThanTheMockFlagRefusesToo() = runTest {
        // toReading() folds a selected mock app or a test provider into isMock; the exact codes ride in `signals`.
        val reading = fix().copy(isMock = true, signals = listOf("mock_app_selected"))
        val (f, rec, _) = flow(listOf(reading))
        assertTrue(f.open(outlet) is VisitUiState.Blocked)
        assertEquals("[\"mock_app_selected\"]", reading.toEntity("00000000-0000-4000-8000-0000000000f1", "00000000-0000-4000-8000-0000000000f2", "visit_open", 0).signalsJson)
    }

    @Test fun softSignalsNeverBlockTheSale() = runTest {
        val reading = fix().copy(signals = listOf("jump", "gnss_no_sats", "root_hint")) // isMock stays false: no hard signal
        val (f, rec, _) = flow(listOf(reading))
        val st = f.open(outlet)
        assertFalse(st is VisitUiState.Blocked)
        assertEquals("in_range", rec.visits.single().first.geoVerdict)
        assertEquals("[\"jump\",\"gnss_no_sats\",\"root_hint\"]", rec.visits.single().second.signalsJson)
    }

    /** Review low: "checked, nothing found" is `[]` (sent as an empty list); a fix whose check did not run stays NULL (unknown, no member). */
    @Test fun aCleanCheckedFixStoresAnEmptyListAndAnUncheckedOneStoresNone() = runTest {
        val e = fun(r: FixReading) = r.toEntity("00000000-0000-4000-8000-0000000000f1", "00000000-0000-4000-8000-0000000000f2", "visit_open", 0)
        assertEquals("[]", e(fix().copy(signals = emptyList())).signalsJson)
        assertEquals(null, e(fix().copy(signals = null)).signalsJson)
        assertEquals("a reading that never carried the member is unknown", null, e(fix()).signalsJson)
    }

    @Test fun mockBlockPolicyRecordsTheVisitAndBlocks() = runTest {
        val s = GeoSettings.DEFAULT.copy(policyBase = GeoSettings.DEFAULT.policyBase.copy(mockPolicy = MockPolicy.BLOCK_SALE))
        val session = VisitSession()
        val (f, rec, _) = flow(listOf(fix(mock = true)), s, session = session)
        assertTrue(f.open(outlet) is VisitUiState.Blocked)
        assertEquals("blocked", rec.visits.single().first.geoAction)
        assertNull(session.current.value)
    }

    @Test fun noFixTimeoutOffersRefreshThenForce() = runTest {
        val (f, _, _) = flow(List(4) { fix(status = "timeout", acc = null) })
        var st = f.open(outlet) as VisitUiState.NeedsDecision
        assertEquals("no_fix", st.result.verdict.wire)
        repeat(3) { st = f.refresh() as VisitUiState.NeedsDecision }
        assertTrue(st.forceSaleAvailable)
    }

    @Test fun noOutletLocationForcesSaleByPolicy() = runTest {
        val (f, _, _) = flow(listOf(fix()))
        val st = f.open(outlet.copy(lat = null, lng = null, locationBasis = "none")) as VisitUiState.NeedsDecision
        assertEquals("no_outlet_location", st.result.verdict.wire)
        assertTrue(st.forceSaleAvailable)
    }

    @Test fun openVisitIsPublishedForTheSaleScreens() = runTest {
        val session = VisitSession()
        val (f, rec, _) = flow(listOf(fix()), session = session)
        f.open(outlet)
        assertEquals(rec.visits.single().first.clientUuid, session.current.value?.visitUuid)
        session.close()
        assertNull(session.current.value)
    }

    @Test fun openVisitCarriesTheFixItAlreadyTookForTheConfirmStep() = runTest {
        val session = VisitSession()
        val (f, _, src) = flow(listOf(fix(lat = 23.7938 + 0.0002)), session = session)
        f.open(outlet)
        val g = session.geo.value!!
        assertEquals(1, src.reads) // no second sample (D-MAP-02)
        assertEquals(com.aktcl.aron.rules.GeoVerdict.IN_RANGE, g.verdict)
        assertEquals(100, g.radiusM)
        assertEquals(22.0, g.distanceM!!, 2.0)
        assertEquals(23.7938 + 0.0002, g.phoneLat!!, 1e-9)
        session.close()
        assertNull(session.geo.value)
    }

    @Test fun aRestoredVisitHasNoGeoInfo() {
        val session = VisitSession()
        session.restore(OpenVisit("00000000-0000-4000-8000-000000000001", 1, 2, "in_range", "sale_allowed", true, false, null, "x"))
        assertNull(session.geo.value)
    }

    @Test fun visitRecordUsesTheOutletsResolvedRadiusAndBasis() = runTest {
        val (f, rec, _) = flow(listOf(fix()))
        f.open(outlet)
        val v = rec.visits.single().first
        assertEquals(100, v.geoRadiusMUsed)
        assertEquals(50, v.geoMaxAccuracyMUsed)
        assertEquals("master", v.geoLocationBasis)
        assertEquals(1, v.sequenceNo)
    }

    @Test fun permissionDeniedAndLocationOffBlockWithNoForceSale() = runTest {
        listOf("permission_denied", "location_off").forEach { st ->
            val (f, rec, _) = flow(List(4) { fix(status = st, acc = null) })
            val r = f.open(outlet)
            assertTrue(r is VisitUiState.LocationBlocked); assertTrue(rec.visits.isEmpty())
            assertTrue(runCatching { f.forceSale("internet_problem", UUID.randomUUID().toString()) }.isFailure)
        }
    }

    @Test fun readingFixIsShownDuringTheRead() = runTest {
        val seen = mutableListOf<VisitUiState>()
        lateinit var fl: VisitFlow
        val src = object : LocationFixSource { override suspend fun readFix(purpose: String, refreshCount: Int): FixReading { seen += fl.state.value; return fix() } }
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        fl = VisitFlow(src, meta, Recorder(), VisitSession(), { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "x" }, { 1 })
        fl.open(outlet)
        assertEquals(VisitUiState.ReadingFix, seen.single())
    }

    @Test fun concurrentForceSaleCommitsOnce() = runTest {
        val far = fix(lat = farLat())
        val (f, rec, _) = flow(List(4) { far })
        f.open(outlet); repeat(3) { f.refresh() }
        val photo = UUID.randomUUID().toString()
        val a = async { runCatching { f.forceSale("location_change", photo) } }
        val b = async { runCatching { f.forceSale("location_change", photo) } }
        a.await(); b.await()
        assertEquals(1, rec.visits.size)
    }

    @Test fun concurrentRefreshRespectsTheCap() = runTest {
        val far = fix(lat = farLat())
        val (f, _, src) = flow(List(10) { far })
        f.open(outlet); repeat(2) { f.refresh() } // one refresh left
        val a = async { runCatching { f.refresh() } }
        val b = async { runCatching { f.refresh() } }
        a.await(); b.await()
        assertEquals(4, src.reads)
    }

    @Test fun photoIdMustBeAUuid() = runTest {
        val far = fix(lat = farLat())
        val (f, rec, _) = flow(List(4) { far })
        f.open(outlet); repeat(3) { f.refresh() }
        assertTrue(runCatching { f.forceSale("location_change", "photo-1") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(rec.visits.isEmpty())
    }

    @Test fun committerFailureIsRecoverableAndRetryReusesTheIds() = runTest {
        var fail = true
        val seen = mutableListOf<Pair<VisitEntity, GeoFixEntity>>()
        val committer = VisitCommitter { v, g -> seen += v to g; if (fail) error("disk") }
        val src = FakeFixes(ArrayDeque(listOf(fix())))
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        val session = VisitSession()
        val f = VisitFlow(src, meta, committer, session, { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "x" }, { 1 })
        assertTrue(f.open(outlet) is VisitUiState.CommitFailed); assertNull(session.current.value)
        fail = false
        assertTrue(f.retryCommit() is VisitUiState.Open)
        assertEquals(seen[0].first.clientUuid, seen[1].first.clientUuid); assertEquals(seen[0].second.clientUuid, seen[1].second.clientUuid)
    }

    private fun failingFlow(
        err: Throwable, held: OpenVisit? = null, seen: MutableList<Throwable> = mutableListOf(), session: VisitSession = VisitSession(),
    ): VisitFlow {
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        return VisitFlow(
            FakeFixes(ArrayDeque(listOf(fix()))), meta, VisitCommitter { _, _ -> throw err }, session, { GeoSettings.DEFAULT },
            { UUID.randomUUID().toString() }, { "x" }, { 1 },
            storedCall = StoredCallLookup { _, _ -> held }, onCommitError = { seen += it },
        )
    }

    // D-SRFIX-01: the generic failed-commit card tells the rep what failed, and the exception names its type
    @Test fun aZoneLockRefusalIsWordedAsTheLock() = runTest {
        val seen = mutableListOf<Throwable>()
        val st = failingFlow(com.aktcl.aron.core.database.repo.RouteDayFinalSubmittedException("2026-10-07", 1L, "visit"), seen = seen).open(outlet)
        assertEquals(CommitFailure.LOCKED, (st as VisitUiState.CommitFailed).failure)
        assertEquals("RouteDayFinalSubmittedException", st.typeTag); assertEquals(1, seen.size)
    }

    @Test fun theRepsOwnSalesSubmitIsWordedAsTheSubmit() = runTest {
        val st = failingFlow(com.aktcl.aron.core.database.repo.RouteDaySubmittedException("2026-10-07", 1L)).open(outlet)
        assertEquals(CommitFailure.DAY_SUBMITTED, (st as VisitUiState.CommitFailed).failure)
    }

    @Test fun aStorageErrorKeepsTheRetryTextAndNamesItsType() = runTest {
        val st = failingFlow(IllegalStateException("UNIQUE constraint failed")).open(outlet)
        assertEquals(CommitFailure.STORAGE, (st as VisitUiState.CommitFailed).failure); assertEquals("IllegalStateException", st.typeTag)
    }

    @Test fun aStorageErrorWithAStoredCallResumesItInsteadOfLosingTheCapture() = runTest {
        val held = OpenVisit("11111111-1111-4111-8111-111111111111", outlet.outletId, outlet.routeId, "in_range", "sale_allowed", true, false, null, "2026-10-07T04:00:00.000Z")
        val session = VisitSession()
        val st = failingFlow(IllegalStateException("UNIQUE constraint failed"), held = held, session = session).open(outlet)
        assertEquals(VisitUiState.Open(held), st); assertEquals(held, session.current.value)
    }

    @Test fun aResumedBlockedVisitStillGetsItsCloseHandOff() = runTest {
        val held = OpenVisit("11111111-1111-4111-8111-111111111111", outlet.outletId, outlet.routeId, "outside", "blocked", false, false, null, "x")
        var closed: OpenVisit? = null
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        val s = GeoSettings.DEFAULT.copy(policyBase = GeoSettings.DEFAULT.policyBase.copy(mockPolicy = MockPolicy.BLOCK_SALE))
        val f = VisitFlow(
            FakeFixes(ArrayDeque(listOf(fix(mock = true)))), meta, VisitCommitter { _, _ -> error("pk") }, VisitSession(), { s },
            { UUID.randomUUID().toString() }, { "x" }, { 1 }, { closed = it }, storedCall = StoredCallLookup { _, _ -> held },
        )
        assertEquals(VisitUiState.Blocked(held), f.open(outlet)); assertEquals(held, closed)
    }

    @Test fun aRefusalNeverResumesAStoredCall() = runTest {
        val held = OpenVisit("11111111-1111-4111-8111-111111111111", outlet.outletId, outlet.routeId, "in_range", "sale_allowed", true, false, null, "x")
        val st = failingFlow(com.aktcl.aron.core.database.repo.RouteDayFinalSubmittedException("2026-10-07", 1L, "visit"), held = held).open(outlet)
        assertTrue(st is VisitUiState.CommitFailed)
    }

    @Test fun blockedVisitIsHandedToTheCloser() = runTest {
        val s = GeoSettings.DEFAULT.copy(policyBase = GeoSettings.DEFAULT.policyBase.copy(mockPolicy = MockPolicy.BLOCK_SALE))
        var closed: OpenVisit? = null
        val src = FakeFixes(ArrayDeque(listOf(fix(mock = true))))
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        val f = VisitFlow(src, meta, Recorder(), VisitSession(), { s }, { UUID.randomUUID().toString() }, { "x" }, { 1 }, { closed = it })
        f.open(outlet)
        assertEquals("blocked", closed?.geoAction)
    }

    @Test fun openingASecondOutletWhileOneIsOpenIsRefused() = runTest {
        val (f, _, _) = flow(listOf(fix(), fix()))
        f.open(outlet)
        assertTrue(runCatching { f.open(outlet.copy(outletId = 2)) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun aSecondTapOnTheSameOutletReturnsTheOpenVisitWithoutAnotherRead() = runTest {
        val (f, rec, src) = flow(listOf(fix(), fix()))
        val a = async { f.open(outlet) }; val b = async { f.open(outlet) }
        a.await(); val second = b.await()
        assertTrue(second is VisitUiState.Open); assertEquals(1, rec.visits.size); assertEquals(1, src.reads)
    }

    @Test fun aRestoredVisitIsTheCallInProgress() = runTest {
        val session = VisitSession()
        val open = OpenVisit("00000000-0000-4000-8000-000000000001", 1, 2, "in_range", "sale_allowed", true, false, null, "x")
        session.restore(open); assertEquals(open, session.current.value)
    }

    private class MemStore : OpenVisitStore {
        val rows = mutableMapOf<String, OpenVisitRow>()
        override suspend fun begin(visitUuid: String, outletId: Long, routeId: Long, startedAtIso: String) { rows[visitUuid] = OpenVisitRow(visitUuid, outletId, routeId, startedAtIso) }
        override suspend fun findOpen(businessDate: String) = rows.values.firstOrNull()
        override suspend fun clear(visitUuid: String) { rows.remove(visitUuid) }
    }

    @Test fun openRowExistsAtOnceWithNoOutboxRecordAndSurvivesARelaunch() = runTest {
        val store = MemStore(); val rec = Recorder()
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        val far = fix(lat = farLat())
        val src = FakeFixes(ArrayDeque(listOf(far, fix())))
        val f1 = VisitFlow(src, meta, rec, VisitSession(), { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "x" }, { 1 }, openStore = store)
        f1.open(outlet) // out of range: not final
        assertEquals(1, store.rows.size); assertTrue(rec.visits.isEmpty())
        // kill and relaunch: a new flow finds the OPEN row and continues with the same visit uuid
        val f2 = VisitFlow(src, meta, rec, VisitSession(), { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "x" }, { 1 }, openStore = store)
        val row = f2.pendingOpenRow("2026-10-07")!!
        assertTrue(f2.resume(row, outlet) is VisitUiState.Open)
        assertEquals(row.visitUuid, rec.visits.single().first.clientUuid)
        assertTrue(store.rows.isEmpty())
    }

    @Test fun configCheckRunsOnRefreshAndNeverBlocksEvenWhenItThrows() = runTest {
        var calls = 0
        val far = fix(lat = farLat())
        val src = FakeFixes(ArrayDeque(listOf(far, far)))
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        val f = VisitFlow(src, meta, Recorder(), VisitSession(), { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "x" }, { 1 }, configCheck = { calls++; error("offline") }, background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        f.open(outlet); assertTrue(f.refresh() is VisitUiState.NeedsDecision)
        assertEquals(1, calls)
    }

    @Test fun theOutOfRangeStateCarriesThePhonePositionForTheMap() = runTest {
        val (f, _, _) = flow(listOf(fix(lat = farLat())))
        val st = f.open(outlet) as VisitUiState.NeedsDecision
        assertEquals(farLat(), st.phoneLat!!, 1e-9); assertEquals(90.4042, st.phoneLng!!, 1e-9)
    }

    @Test fun noFixMeansNoPhonePositionOnTheMap() = runTest {
        val (f, _, _) = flow(listOf(fix(status = "timeout", acc = null)))
        val st = f.open(outlet) as VisitUiState.NeedsDecision
        assertNull(st.phoneLat); assertNull(st.phoneLng)
    }

    @Test fun aSlowConfigCheckNeverDelaysTheRefresh() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val far = fix(lat = farLat())
        val src = FakeFixes(ArrayDeque(listOf(far, far)))
        val meta = CaptureMetaProvider { r -> CaptureMeta("2026-10-07", "2026-10-07T04:00:00.000Z", 1, 3, 0, true, r, null, "2026-10-07:1", false, 5) }
        val f = VisitFlow(src, meta, Recorder(), VisitSession(), { GeoSettings.DEFAULT }, { UUID.randomUUID().toString() }, { "x" }, { 1 }, configCheck = { gate.await() }, background = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined))
        f.open(outlet)
        assertTrue(f.refresh() is VisitUiState.NeedsDecision) // returns although the check is still waiting
        gate.complete(Unit)
    }

    /** D-LEAD-PREREQ-04 ruling 4: a call the check-in gate refused is worded (check in / checked out), never the generic storage failure. */
    @org.junit.Test fun aCallTheCheckInGateRefusedIsNotTheGenericFailure() {
        val gate = com.aktcl.aron.core.database.repo.AttendanceRefusal.values()
        assertEquals(CommitFailure.NOT_CHECKED_IN, VisitFlow.commitFailureOf(com.aktcl.aron.core.database.repo.AttendanceRefusedException(gate[0], "2026-10-05")))
        assertEquals(CommitFailure.CHECKED_OUT, VisitFlow.commitFailureOf(com.aktcl.aron.core.database.repo.AttendanceRefusedException(com.aktcl.aron.core.database.repo.AttendanceRefusal.CHECKED_OUT, "2026-10-05")))
        assertEquals(CommitFailure.STORAGE, VisitFlow.commitFailureOf(IllegalStateException("disk")))
    }
}
