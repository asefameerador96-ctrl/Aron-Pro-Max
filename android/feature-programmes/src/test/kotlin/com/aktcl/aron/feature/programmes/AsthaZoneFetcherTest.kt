package com.aktcl.aron.feature.programmes

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Item 38 (D-OWNER-FOLLOW-APSIS-01): the AMO reads a quarter online in ONE request series with no route id; the server's rows are split per route and month into the shared month files. */
class AsthaZoneFetcherTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun item(route: Long, month: String, brand: Long? = 11, target: String = "100") =
        """{"route_id":$route,"outlet_id":null,"brand_id":${brand ?: "null"},"month":"$month","std_target":"$target","std_achieved":"10","memo_target":0,"memo_achieved":0,"value_target_mtk":"1000","value_achieved_mtk":"100","by_pack":[]}"""

    private fun page(asOf: String, items: List<String>, next: String? = null) =
        """{"quarter":"2026-Q4","as_of":"$asOf","items":[${items.joinToString(",")}],"next_cursor":${next?.let { "\"$it\"" } ?: "null"}}"""

    private val q4 = listOf("2026-10", "2026-11", "2026-12")
    private fun cache() = AsthaMonthCache(File(tmp.root, "c"))

    @Test fun oneSeriesOfPagesWithNoRouteIdIsSplitPerRouteAndMonthAndEmptyMonthsAreKept() = runBlocking {
        val asked = ArrayList<Pair<String, String?>>()
        val f = AsthaZoneFetcher(cache()) { q, cursor ->
            asked += q to cursor
            if (cursor == null) PageOutcome.Page(page("2026-11-18T06:00:00Z", listOf(item(7, "2026-10"), item(8, "2026-10")), next = "c2"))
            else PageOutcome.Page(page("2026-11-18T06:00:01Z", listOf(item(7, "2026-11"))))
        }
        assertNull(f.fetch("2026-Q4", listOf(7, 8, 9), q4))
        assertEquals(listOf("2026-Q4" to null, "2026-Q4" to "c2"), asked) // the quarter and the cursor only: no route, no zone
        val c = cache()
        assertEquals(1, c.read(7, "2026-10")!!.items.size)
        assertEquals(1, c.read(8, "2026-10")!!.items.size)
        assertEquals(1, c.read(7, "2026-11")!!.items.size)
        assertTrue("a bundle route the server sent nothing for is an empty month, not a missing one", c.read(9, "2026-12")!!.items.isEmpty())
        assertEquals("2026-11-18T06:00:00Z", c.read(7, "2026-10")!!.asOf)
    }

    @Test fun anAnswerOfNoRowsClearsWhatAnOlderAnswerKept() = runBlocking {
        cache().put(7, "2026-10", "2026-11-01T00:00:00Z", kotlinx.serialization.json.Json.parseToJsonElement("[" + item(7, "2026-10") + "]") as kotlinx.serialization.json.JsonArray)
        val f = AsthaZoneFetcher(cache()) { _, _ -> PageOutcome.Page(page("2026-11-18T06:00:00Z", emptyList())) }
        assertNull(f.fetch("2026-Q4", listOf(7), q4))
        assertTrue(cache().read(7, "2026-10")!!.items.isEmpty())
    }

    @Test fun aFailureOrOfflineMidWayWritesNothing() = runBlocking {
        var n = 0
        val offline = AsthaZoneFetcher(cache()) { _, cursor -> if (n++ == 0) PageOutcome.Page(page("x", listOf(item(7, "2026-10")), next = "c2")) else PageOutcome.Offline }
        assertEquals(QuarterFetch.OFFLINE, offline.fetch("2026-Q4", listOf(7), q4))
        assertTrue(cache().readAll(listOf(7)).isEmpty())
        assertEquals(QuarterFetch.FAILED, AsthaZoneFetcher(cache()) { _, _ -> PageOutcome.Failed }.fetch("2026-Q4", listOf(7), q4))
        assertEquals(QuarterFetch.FAILED, AsthaZoneFetcher(cache()) { _, _ -> PageOutcome.Page("not json") }.fetch("2026-Q4", listOf(7), q4))
        assertTrue(cache().readAll(listOf(7)).isEmpty())
    }

    @Test fun aRepeatingCursorEndsAsFailedNotAnEndlessLoop() = runBlocking {
        val f = AsthaZoneFetcher(cache()) { _, _ -> PageOutcome.Page(page("x", emptyList(), next = "same")) }
        assertEquals(QuarterFetch.FAILED, f.fetch("2026-Q4", listOf(7), q4))
    }

    @Test fun aMalformedRowIsSkippedAndTheRestKept() = runBlocking {
        val f = AsthaZoneFetcher(cache()) { _, _ -> PageOutcome.Page(page("x", listOf("""{"month":"2026-10"}""", item(7, "2026-10")))) }
        assertNull(f.fetch("2026-Q4", listOf(7), q4))
        assertEquals(1, cache().read(7, "2026-10")!!.items.size)
    }
}
