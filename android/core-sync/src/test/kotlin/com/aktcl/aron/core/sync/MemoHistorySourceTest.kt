package com.aktcl.aron.core.sync

import com.aktcl.aron.core.network.ApiResult
import com.aktcl.aron.core.network.ResponseMeta
import com.aktcl.aron.core.network.TransportFailure
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D-SR-DAYFLOW-17: the online read of an older sale date: answers the body, or null when it cannot be read; never throws. */
class MemoHistorySourceTest {
    private fun auth(token: String?) = object : UploadAuth {
        override suspend fun token(userId: Long) = token
        override suspend fun refresh(userId: Long, rejected: String?) = false
    }
    private val meta = ResponseMeta(200, null, null, null, null, null, null, null)

    @Test fun aSuccessfulReadAnswersTheBodyAndAsksForOneOutletAndDate() = runTest {
        var asked: List<Any>? = null
        val s = MemoHistorySource(1, auth("tok"), { t, o, f, to -> asked = listOf(t, o, f, to); ApiResult.Success("""{"items":[]}""", meta) })
        assertEquals("""{"items":[]}""", s.fetch(7, "2026-10-01", "2026-10-01"))
        assertEquals(listOf<Any>("tok", 7L, "2026-10-01", "2026-10-01"), asked)
    }

    @Test fun noTokenAnOfflineOrARefusedReadIsNullNotAnEmptyDay() = runTest {
        assertNull(MemoHistorySource(1, auth(null), { _, _, _, _ -> ApiResult.Success("x", meta) }).fetch(7, "a", "a"))
        assertNull(MemoHistorySource(1, auth("t"), { _, _, _, _ -> ApiResult.Transport(TransportFailure.OFFLINE) }).fetch(7, "a", "a"))
        assertNull(MemoHistorySource(1, auth("t"), { _, _, _, _ -> throw IllegalStateException("boom") }).fetch(7, "a", "a"))
    }
}
