package com.aktcl.aron.core.sync

import com.aktcl.aron.core.network.ApiResult
import com.aktcl.aron.core.network.Problem
import com.aktcl.aron.core.network.ResponseMeta
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Field finding 2026-12-06: the Sales Submit Server column stayed empty once the access token had run out, because the on-demand
 * reads never renewed it. A 401 (or no token) renews once and reads again; nothing else is retried.
 */
class FreshTokenReadTest {
    private val meta = ResponseMeta(200, null, null, null, null, null, null, null)
    private fun unauth() = ApiResult.Failure(401, Problem(status = 401, code = "ERR_UNAUTHENTICATED"), meta)

    private class Auth(var token: String?, val renewTo: String?) : UploadAuth {
        var refreshes = 0
        override suspend fun token(userId: Long) = token
        override suspend fun refresh(userId: Long, rejected: String?): Boolean { refreshes++; if (renewTo == null) return false; token = renewTo; return true }
    }

    @Test fun anExpiredTokenIsRenewedOnceAndTheReadAnswers() = runTest {
        val auth = Auth("old", "new")
        val seen = ArrayList<String>()
        val digest = SubmitDigest(null, emptyList(), false, null)
        val src = SubmitDigestSource(1, auth, { t, _ -> seen += t; if (t == "old") unauth() else ApiResult.Success(digest, meta) }, { 0L })
        assertEquals(digest, src.digest("2026-12-06"))
        assertEquals(listOf("old", "new"), seen)
        assertEquals(1, auth.refreshes)
    }

    @Test fun aMissingTokenIsRenewedBeforeTheRead() = runTest {
        val auth = Auth(null, "new")
        val src = MemoHistorySource(1, auth, { t, _, _, _ -> ApiResult.Success("body-$t", meta) })
        assertEquals("body-new", src.fetch(7, "2026-10-01", "2026-10-01"))
    }

    @Test fun aSecondRefusalOrAFailedRenewalIsNullAndNeverLoops() = runTest {
        val twice = Auth("old", "new")
        var calls = 0
        assertNull(MemoHistorySource(1, twice, { _, _, _, _ -> calls++; unauth() }).fetch(7, "a", "a"))
        assertEquals(2, calls)
        val cannot = Auth("old", null)
        calls = 0
        assertNull(MemoHistorySource(1, cannot, { _, _, _, _ -> calls++; unauth() }).fetch(7, "a", "a"))
        assertEquals(1, calls)
    }

    @Test fun anotherFailureIsNotRetried() = runTest {
        val auth = Auth("old", "new")
        var calls = 0
        assertNull(MemoHistorySource(1, auth, { _, _, _, _ -> calls++; ApiResult.Failure(500, Problem(status = 500, code = "ERR_X"), meta) }).fetch(7, "a", "a"))
        assertEquals(1, calls); assertEquals(0, auth.refreshes)
    }
}
