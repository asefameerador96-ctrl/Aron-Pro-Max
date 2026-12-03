package com.aktcl.aron.core.sync

import com.aktcl.aron.core.network.ApiResult
import com.aktcl.aron.core.network.AronApiClient
import com.aktcl.aron.core.network.CallAuth

/** `GET /v1/memos?outlet_id=&from=&to=` (contract `listMemos`): the raw JSON page of one outlet's memos. The server scopes the read by the token (rule 4); the phone sends no scope list. */
fun interface MemoHistoryApi {
    suspend fun fetch(token: String, outletId: Long, from: String, to: String): ApiResult<String>
}

class ListMemosApi(private val client: AronApiClient) : MemoHistoryApi {
    override suspend fun fetch(token: String, outletId: Long, from: String, to: String): ApiResult<String> = client.call(
        path = PATH,
        auth = CallAuth.Bearer(token),
        build = {
            url(client.origin.path(PATH).newBuilder().addQueryParameter("outlet_id", outletId.toString())
                .addQueryParameter("from", from).addQueryParameter("to", to).addQueryParameter("limit", "500").build()); get()
        },
        decode = { body, _ -> body },
    )

    companion object { const val PATH = "/v1/memos" }
}

/**
 * Sale History for a date OLDER than the phone's local window (D-SR-DAYFLOW-17, vendor reconcile row 18): read online when the rep picks such a date, never on a timer. A read is capped at [timeoutMs];
 * offline, refused or slow answers null and the screen says the date cannot be read now. Never throws except cancellation.
 */
class MemoHistorySource(
    private val userId: Long,
    private val auth: UploadAuth,
    private val api: MemoHistoryApi,
    private val timeoutMs: Long = 8_000,
) {
    suspend fun fetch(outletId: Long, from: String, to: String): String? = try {
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            auth.token(userId)?.let { token -> (api.fetch(token, outletId, from, to) as? ApiResult.Success)?.value }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
