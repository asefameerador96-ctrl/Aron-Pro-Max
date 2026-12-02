package com.aktcl.aron.feature.sale.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SalesPlanFilterTest {
    @Test fun noPlanKnownOffersEveryProduct() = assertNull(SalesPlanFilter.offered(emptySet(), setOf(5L)))
    @Test fun aPlanOffersOnlyItsProducts() = assertEquals(setOf(1L, 2L), SalesPlanFilter.offered(setOf(1L, 2L)))
    @Test fun aProductAlreadyOnTodaysMemoStaysSoAnEditLosesNoLine() = assertEquals(setOf(1L, 9L), SalesPlanFilter.offered(setOf(1L), setOf(9L)))
}
