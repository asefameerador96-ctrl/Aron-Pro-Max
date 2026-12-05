package com.aktcl.aron.backend.analytics

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.Reach
import com.aktcl.aron.backend.platform.ReachNode
import com.aktcl.aron.contract.ProblemCode
import com.aktcl.aron.contract.Role
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * D-SCALE-04 (scale audit finding 5): the national cards are reads for admission control (so a dashboard storm is shed before it reaches the phones'
 * pool), and their short answer cache is keyed by card, caller scope and request body, never crosses scopes and never keeps a refusal.
 */
class NationalCardCacheTest {
    private val day = LocalDate.parse("2026-10-04")   // a Sunday
    private fun reach(userId: Long, zones: Set<Long>, national: Boolean = false, role: Role = Role.TSO) =
        Reach(userId, role, day, national, zones, emptySet(), false, zones.map { ReachNode("zone", it) })
    private fun caller(userId: Long, zones: Set<Long>, brands: Set<Long>? = null, national: Boolean = false, pii: Boolean = false) =
        NationalCaller(reach(userId, zones, national), brands, pii)

    @Test
    fun theNationalCardsAndTheirSiblingsAreReadsForAdmissionControl() {
        val a = AdmissionControl()
        for (p in listOf("sales", "cpr", "channel-calls", "final-submit", "login-submit", "channel-std", "breakdown", "geo-fencing", "ff-geo/pins", "brand-cpr", "segment-share", "login-submit/users")) {
            assertEquals(LoadClass.READ, a.classify("POST", "/v1/dashboards/national/$p"), p)
        }
        assertEquals(LoadClass.READ, a.classify("POST", "/v1//dashboards/national/%73ales"), "the class is decided on the routed form of the path")
        assertEquals(LoadClass.READ, a.classify("GET", "/v1/dashboards/national/freshness"))
        // Unchanged: the upload is ingest, and a write under another dashboard path is not a read.
        assertEquals(LoadClass.INGEST, a.classify("POST", "/v1/sync/batch"))
        assertEquals(LoadClass.OTHER, a.classify("POST", "/v1/dashboards/take-action"))
        assertEquals(LoadClass.OTHER, a.classify("POST", "/v1/auth/login"))
    }

    @Test
    fun oneAnswerServesEveryUserOfTheSameScopeAndBodyUntilItExpires() {
        var t = 0L
        val cache = NationalCardCache(15_000) { t }
        var n = 0
        val f = NationalDashboardFilter(date = "2026-10-04")
        fun read(c: NationalCaller, card: String = "sales", filter: Any = f) = cache.get(card, c, filter) { ++n }
        assertEquals(1, read(caller(11, setOf(1))))
        assertEquals(1, read(caller(11, setOf(1))), "the same user again")
        assertEquals(1, read(caller(12, setOf(1))), "another user of the same scope")
        assertEquals(1, read(caller(11, setOf(1)), filter = NationalDashboardFilter(date = "2026-10-04")), "an equal body")
        t = 14_999L * 1_000_000
        assertEquals(1, read(caller(11, setOf(1))))
        t = 15_000L * 1_000_000
        assertEquals(2, read(caller(11, setOf(1))), "expired: computed again")
        assertEquals(2L, cache.computed.get())
    }

    @Test
    fun anAnswerIsNeverServedAcrossScopeBrandsPiiCardOrBody() {
        val cache = NationalCardCache(15_000) { 0L }
        var n = 0
        val f = NationalDashboardFilter(date = "2026-10-04")
        fun read(c: NationalCaller, card: String = "sales", filter: Any = f) = cache.get(card, c, filter) { ++n }
        assertEquals(1, read(caller(11, setOf(1))))
        assertEquals(2, read(caller(14, setOf(2))), "another zone")
        assertEquals(3, read(caller(10, emptySet(), national = true)), "a national caller")
        assertEquals(4, read(caller(15, setOf(1), brands = setOf(7))), "a brand caller of the same zone")
        assertEquals(5, read(caller(16, setOf(1), brands = setOf(8))), "other brands")
        assertEquals(6, read(caller(11, setOf(1), pii = true)), "with the PII claim")
        assertEquals(7, read(caller(11, setOf(1)), card = "cpr"), "another card")
        assertEquals(8, read(caller(11, setOf(1)), filter = NationalDashboardFilter(date = "2026-10-05")), "another date")
        assertEquals(9, read(caller(11, setOf(1)), filter = NationalDashboardFilter(date = "2026-10-04", zone_ids = listOf(1))), "another filter")
        assertEquals(1, read(caller(11, setOf(1))), "and the first is still its own")
    }

    @Test
    fun aRefusalIsNotKeptAndACacheOfZeroAlwaysComputes() {
        val cache = NationalCardCache(15_000) { 0L }
        val c = caller(11, setOf(1))
        assertFailsWith<ApiProblem> { cache.get<Int>("sales", c, "x") { throw ApiProblem(ProblemCode.ERR_FORBIDDEN, "outside the caller's reach") } }
        assertEquals(5, cache.get("sales", c, "x") { 5 }, "the next read computes")
        val off = NationalCardCache(0)
        var n = 0
        assertEquals(1, off.get("sales", c, "x") { ++n }); assertEquals(2, off.get("sales", c, "x") { ++n })
    }
}
