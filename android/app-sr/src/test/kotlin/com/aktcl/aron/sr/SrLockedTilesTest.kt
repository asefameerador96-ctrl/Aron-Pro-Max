package com.aktcl.aron.sr

import com.aktcl.aron.core.database.repo.AttendanceRefusal
import com.aktcl.aron.feature.home.HomeTile
import com.aktcl.aron.feature.home.HomeTiles
import org.junit.Assert.assertEquals
import org.junit.Test

/** Vendor: after Bikroy Joma no more sales can be made for the day, so Stock and Sales show locked once the SR's own Sales Submit stands. */
class SrLockedTilesTest {
    @Test fun openDayLocksNothing() = assertEquals(emptySet<HomeTile>(), srLockedTiles(null, false))

    @Test fun noCheckInLocksTheOperationalTiles() = assertEquals(HomeTiles.OPERATIONAL, srLockedTiles(AttendanceRefusal.NOT_CHECKED_IN, false))

    @Test fun anEarlierOpenCallKeepsSalesOpen() = assertEquals(HomeTiles.OPERATIONAL - HomeTile.SALE, srLockedTiles(AttendanceRefusal.EARLIER_CALL_OPEN, false))

    @Test fun afterSalesSubmitStockAndSalesAreLockedEvenWhenCheckedIn() {
        assertEquals(setOf(HomeTile.STOCK, HomeTile.SALE), srLockedTiles(null, true))
        assertEquals(setOf(HomeTile.STOCK, HomeTile.SALE), srLockedTiles(AttendanceRefusal.EARLIER_CALL_OPEN, true))
    }

    @Test fun memoSummaryAndSalesSubmitStayOpenAfterSubmit() {
        val locked = srLockedTiles(null, true)
        listOf(HomeTile.MEMO, HomeTile.SUMMARY, HomeTile.SALES_SUBMIT, HomeTile.ATTENDANCE).forEach { assert(it !in locked) }
    }
}
