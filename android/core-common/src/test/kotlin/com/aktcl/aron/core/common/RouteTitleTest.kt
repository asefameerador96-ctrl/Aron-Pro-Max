package com.aktcl.aron.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteTitleTest {
    @Test fun theDaysNeverStandWithoutTheName() {
        assertEquals("Route A Daily", routeTitle("Route A", "Daily"))
        assertEquals("Route B (Sat, Mon, Wed)", routeTitle(" Route B ", "(Sat, Mon, Wed)"))
    }

    @Test fun aMissingLabelLeavesTheNameAndALabelThatIsANameStandsAlone() {
        assertEquals("Route A", routeTitle("Route A", null)); assertEquals("Route A", routeTitle("Route A", " "))
        assertEquals("Route A (Sun, Wed)", routeTitle("Route A", "Route A (Sun, Wed)"))
        assertEquals("Daily", routeTitle("", "Daily"))
    }
}
