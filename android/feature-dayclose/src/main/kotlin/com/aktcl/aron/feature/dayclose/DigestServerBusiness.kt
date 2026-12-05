package com.aktcl.aron.feature.dayclose

import com.aktcl.aron.core.sync.SubmitDigestSource

/**
 * M-13 (current app, SR shot 40): the Server column of the Sales Submit table, from `digest.business_totals` of `GET /v1/sync/totals`
 * (the same read the count table already makes, kept 30 s by [SubmitDigestSource]: no second round trip). The server sends base units per
 * SKU; [rows] is the device column's own row builder, so both columns are grouped and worded by one rule and quantities of different
 * categories are never added. Display only: offline, an older server or an unreadable member gives null and the column is hidden; the
 * submit gate never reads it, so nothing here can block a submit.
 */
class DigestServerBusiness(
    private val digests: SubmitDigestSource,
    private val rows: suspend (Map<Long, Long>) -> List<CategoryQty>,
) : ServerBusiness {
    override suspend fun totals(businessDate: String): BusinessTotals? {
        val b = digests.digest(businessDate)?.businessTotals ?: return null
        return BusinessTotals(
            outletsVisited = b.outletsVisited,
            sold = rows(b.sold.filterValues { it != 0L }),
            stockIssued = rows(b.stockIssued.filterValues { it != 0L }),
            qc = rows(b.qc.filterValues { it != 0L }),
            promotionMtk = b.promotionMtk,
        )
    }
}
