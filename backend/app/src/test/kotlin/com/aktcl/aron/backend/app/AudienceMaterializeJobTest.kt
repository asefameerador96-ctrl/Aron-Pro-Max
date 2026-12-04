package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.platform.audience.AudienceMeasures
import com.aktcl.aron.backend.platform.audience.AudienceMembership
import com.aktcl.aron.backend.sync.AudienceMaterializeJob
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Lane audience-rules: [AudienceMaterializeJob] against a real database with the injected clock. One run per version, written once: a live rebuild key inside the window makes
 * the version wait (a dead key does not), after six hours the run is refused; mixed units and too many members are refusals; a second pass writes nothing.
 * One ordered scenario, because every pass takes every version that has no run.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AudienceMaterializeJobTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: TsoWorld
    private lateinit var fx: AudienceFixture

    @BeforeAll fun setUp() { world = TsoWorld(repoRoot); fx = AudienceFixture(world) }
    @AfterAll fun tearDown() = world.close()

    private fun tree(vararg leaves: AudienceMeasures.Leaf) = AudienceMeasures.Tree(leaves.toList())
    private fun dirty(day: LocalDate, dead: Boolean) =
        world.exec("INSERT INTO app.dirty_key (kind, subject_id, business_date, dead_at) VALUES ('route_day_agg', ${fx.routeOfA}, DATE '$day', ${if (dead) "TIMESTAMPTZ '${world.clock.now()}'" else "NULL"})")
    private fun clearDirty() = world.exec("DELETE FROM app.dirty_key WHERE kind = 'route_day_agg'")
    private fun run(versionId: Long) = world.rows("SELECT status, refusal_code, member_count, as_of_month::text AS as_of, window_from::text AS wf, window_to::text AS wt FROM app.audience_run WHERE audience_version_id = $versionId")
    private fun membersOf(versionId: Long) = world.longs("SELECT m.outlet_id FROM app.audience_member m JOIN app.audience_run r ON r.id = m.run_id WHERE r.audience_version_id = $versionId ORDER BY 1")

    @Test
    fun aVersionGetsItsOneRunOnceTheAggregatesAreReadyAndARefusalIsFinal() {
        val now = world.clock.now()
        val job = AudienceMaterializeJob(world.fresh.db, world.clock)
        clearDirty()
        val everyMonth = tree(fx.leaf(AudienceMeasures.BRAND_QTY, fx.brand1, AudienceMeasures.EVERY_MONTH, 10))

        // A live rebuild key inside the window: the version waits. A key outside the window, or a dead one, does not hold it.
        val v1 = fx.version("job_wait", everyMonth, 3, now)
        dirty(fx.asOf.minusMonths(1).plusDays(2), dead = false)
        assertEquals(AudienceMaterializeJob.Pass(0, 0, 1), job.runOnce())
        assertEquals(0, run(v1).size)
        clearDirty()
        dirty(fx.asOf.minusMonths(1).plusDays(2), dead = true); dirty(fx.asOf, dead = false); dirty(fx.asOf.minusMonths(4), dead = false)
        assertEquals(AudienceMaterializeJob.Pass(1, 0, 0), job.runOnce())
        val r1 = run(v1).single()
        assertEquals("complete", r1["status"]); assertEquals(null, r1["refusal_code"]); assertEquals(1, r1["member_count"])
        assertEquals(fx.asOf.toString(), r1["as_of"]); assertEquals(fx.asOf.minusMonths(3).toString(), r1["wf"]); assertEquals(fx.asOf.toString(), r1["wt"])
        assertEquals(listOf(fx.a), membersOf(v1))
        assertEquals(1L, world.one("SELECT count(*) FROM app.audience_run WHERE audience_version_id = $v1 AND members_sha256 = sha256(convert_to('${fx.a}', 'UTF8'))"))
        assertEquals("[10, 10, 10]", world.scalar("SELECT (m.evidence -> 'leaves' -> 0 -> 'months')::text FROM app.audience_member m JOIN app.audience_run r ON r.id = m.run_id WHERE r.audience_version_id = $v1"))
        // The frozen list is what the bundle and the re-check read.
        assertEquals(setOf(v1), world.fresh.db.jdbi.withHandle<Set<Long>, Exception> { h -> AudienceMembership.versionIdsOf(h, fx.a) })
        assertEquals(emptySet(), world.fresh.db.jdbi.withHandle<Set<Long>, Exception> { h -> AudienceMembership.versionIdsOf(h, fx.b) })
        // Idempotent: a second pass writes nothing.
        assertEquals(AudienceMaterializeJob.Pass(0, 0, 0), job.runOnce())
        assertEquals(1L, world.one("SELECT count(*) FROM app.audience_run"))

        // Six hours after the version was published the aggregates are still not ready: the run is refused, for good.
        dirty(fx.asOf.minusMonths(2).plusDays(1), dead = false)
        val v2 = fx.version("job_stale", everyMonth, 3, now.minus(AudienceMaterializeJob.WAIT).minusSeconds(60))
        assertEquals(AudienceMaterializeJob.Pass(0, 1, 0), job.runOnce())
        val r2 = run(v2).single()
        assertEquals("refused", r2["status"]); assertEquals(AudienceMeasures.AGGREGATES_NOT_READY, r2["refusal_code"]); assertEquals(0, r2["member_count"])
        clearDirty()
        assertEquals(AudienceMaterializeJob.Pass(0, 0, 0), job.runOnce(), "a refused run is final even after the aggregates caught up")

        // Mixed units and more members than the cap are refusals with no member.
        val v3 = fx.version("job_mixed", tree(fx.leaf(AudienceMeasures.BRAND_QTY, fx.brand2, AudienceMeasures.TOTAL, 1)), 3, now)
        assertEquals(AudienceMaterializeJob.Pass(0, 1, 0), job.runOnce())
        assertEquals(AudienceMeasures.MIXED_UNITS, run(v3).single()["refusal_code"])
        val v4 = fx.version("job_many", tree(fx.leaf(AudienceMeasures.SKU_QTY, fx.sku1, AudienceMeasures.TOTAL, 30)), 3, now)
        assertEquals(AudienceMaterializeJob.Pass(0, 1, 0), AudienceMaterializeJob(world.fresh.db, world.clock, maxMembers = 1).runOnce())
        assertEquals(AudienceMeasures.TOO_MANY_MEMBERS, run(v4).single()["refusal_code"])
        assertEquals(emptyList(), membersOf(v3) + membersOf(v4))
    }
}
