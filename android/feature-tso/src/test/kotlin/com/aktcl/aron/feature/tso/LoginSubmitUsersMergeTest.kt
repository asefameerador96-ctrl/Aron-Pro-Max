package com.aktcl.aron.feature.tso

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M-19 (current app, TSO screenshot 8): Not Uploaded = every target route with no sales submit, so a route that never logged in is in
 * both tabs. The worked example of the spec: target 5, login 2, submitted 1 gives Not Logged In 3 routes and Not Uploaded 4 routes.
 */
class LoginSubmitUsersMergeTest {
    private fun u(route: Long, name: String, user: String?, role: String = "SR") = LoginSubmitUser(route, name, "House", user, user?.let { "Name $it" }, role, user?.let { route * 100 + it.length })

    // routes 3, 4, 5 never logged in (route 5 is vacant; route 3 also has its AMO); route 2 logged in and did not submit; route 1 submitted
    private val notLoggedIn = LoginSubmitUsers("2026-12-05T08:30:00Z", "not_logged_in", 3, false, listOf(u(3, "Route C", "sr3"), u(3, "Route C", "amo9", "AMO"), u(4, "Route D", "sr4"), u(5, "Route E", null)))
    private val notUploaded = LoginSubmitUsers("2026-12-05T08:31:00Z", "not_uploaded", 1, false, listOf(u(2, "Route B", "sr2"), u(2, "Route B", "amo9", "AMO"), u(2, "Route B", "amo1", "AMO")))

    @Test fun notUploadedBecomesEveryTargetRouteWithNoSubmit() {
        val m = notUploaded.mergedWith(notLoggedIn)
        assertEquals(4L, m.routeCount); assertEquals(3L, notLoggedIn.routeCount) // 5 target routes less the 1 that submitted; Not Logged In is unchanged
        assertEquals(listOf(2L, 3L, 4L, 5L), m.items.map { it.routeId }.distinct())
        assertEquals("not_uploaded", m.tab); assertEquals(notUploaded.asOf, m.asOf); assertFalse(m.truncated)
        // each route lists its SR first, then its AMO users by username
        assertEquals(listOf("sr2", "amo1", "amo9", "sr3", "amo9", "sr4", null), m.items.map { it.username })
        assertTrue(m.items.last().vacant)
    }

    @Test fun aRowInBothAnswersIsKeptOnceAndItsRouteIsCountedOnce() {
        // the two reads are a moment apart: route 2 can be in both
        val late = notLoggedIn.copy(routeCount = 4, items = notLoggedIn.items + u(2, "Route B", "sr2"))
        val m = notUploaded.mergedWith(late)
        assertEquals(4L, m.routeCount)
        assertEquals(1, m.items.count { it.routeId == 2L && it.username == "sr2" })
        assertEquals(m.items.map { it.key }.distinct(), m.items.map { it.key })
    }

    @Test fun aCutListStaysMarkedCut() {
        assertTrue(notUploaded.mergedWith(notLoggedIn.copy(truncated = true)).truncated)
        assertTrue(notUploaded.copy(truncated = true).mergedWith(notLoggedIn).truncated)
    }

    @Test fun routesWithTheSameNameStayApartByRouteId() {
        val m = LoginSubmitUsers("x", "not_uploaded", 1, false, listOf(u(9, "Route A", "sr9"))).mergedWith(LoginSubmitUsers("x", "not_logged_in", 1, false, listOf(u(7, "Route A", "sr7"))))
        assertEquals(listOf(7L, 9L), m.items.map { it.routeId }); assertEquals(2L, m.routeCount)
    }

    @Test fun theJoinNeverHidesTheTabsOwnRows() {
        val own = CardLoad(notUploaded)
        // the tab's own read has nothing: its own note is shown, the second answer is not used
        val offline = CardLoad<LoginSubmitUsers>(null, failure = TsoFailure.OFFLINE)
        assertSame(offline, mergedNotUploaded(offline, CardLoad(notLoggedIn)))
        // the second read failed: the tab's own rows, marked as cut short (a partial list never reads as complete)
        val partial = mergedNotUploaded(own, CardLoad(null, failure = TsoFailure.OFFLINE))
        assertEquals(notUploaded.items, partial.value!!.items); assertTrue(partial.value!!.truncated); assertEquals(TsoFailure.NONE, partial.failure)
        // both read: joined; a kept copy on either side says so
        val both = mergedNotUploaded(own, CardLoad(notLoggedIn, kept = true, failure = TsoFailure.OFFLINE))
        assertEquals(4L, both.value!!.routeCount); assertTrue(both.kept); assertEquals(TsoFailure.OFFLINE, both.failure)
        assertNull(mergedNotUploaded(CardLoad<LoginSubmitUsers>(null, failure = TsoFailure.REFUSED), CardLoad(notLoggedIn)).value)
    }
}
