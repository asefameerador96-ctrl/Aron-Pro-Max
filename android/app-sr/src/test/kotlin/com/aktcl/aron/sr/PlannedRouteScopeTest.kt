package com.aktcl.aron.sr

import org.junit.Assert.assertEquals
import org.junit.Test

/** Home "Outlets visited x/y" counts the outlets of today's planned route (vendor "route outlets"), not every route the SR holds. */
class PlannedRouteScopeTest {
    private val outlets = listOf(1L to 10L, 2L to 10L, 3L to 20L) // outlet id to route id

    @Test fun onlyPlannedRoutesCount() =
        assertEquals(listOf(1L, 2L), plannedRouteScope(listOf(10L to true, 20L to false), outlets) { it.second }.map { it.first })

    @Test fun noPlannedRouteFallsBackToEveryOutlet() =
        assertEquals(3, plannedRouteScope(listOf(10L to false, 20L to false), outlets) { it.second }.size)

    @Test fun noRoutesKnownKeepsEveryOutlet() = assertEquals(3, plannedRouteScope(emptyList(), outlets) { it.second }.size)
}
