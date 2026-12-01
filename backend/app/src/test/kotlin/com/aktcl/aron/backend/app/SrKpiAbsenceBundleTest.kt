package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.GeoRepository
import com.aktcl.aron.backend.masterdata.SqlReachResolver
import com.aktcl.aron.backend.masterdata.SqlRoutePlanner
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AronPrincipal
import com.aktcl.aron.backend.platform.DbServerConfig
import com.aktcl.aron.backend.platform.FreshDb
import com.aktcl.aron.backend.platform.RegistryDefaults
import com.aktcl.aron.backend.sync.BundleService
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * D-KPI-ABSENCE-01 (contract 1.33.0): `kpi.absent_days` and `kpi.absent_limit_days` of the SR bundle (manual screen 60). Month of January 2027 (Friday weekend, no holiday in the seed):
 * a bundle for Thursday the 14th cuts at the 13th, whose working days are Sat 2, Sun 3, Mon 4, Tue 5, Wed 6, Thu 7, Sat 9, Sun 10, Mon 11, Tue 12, Wed 13 = 11.
 * Check-ins of another user, voided check-ins, check-outs, other months, and today's check-in never change the count; the limit is the admin setting (default 2).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SrKpiAbsenceBundleTest {
    private lateinit var fresh: FreshDb
    private var sr = 0L
    private var route = 0L
    private var otherUser = 0L

    private fun q(sql: String) = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery(sql).mapTo(Long::class.java).one() }
    private fun x(sql: String) = fresh.db.jdbi.useHandle<Exception> { h -> h.execute(sql) }

    private fun kpi(date: String, now: String): JsonObject {
        val clock = AronClock { Instant.parse(now) }
        val config = DbServerConfig(fresh.db, RegistryDefaults(), clock)
        val geo = GeoRepository(fresh.db, clock)
        val service = BundleService(fresh.db, config, SqlRoutePlanner(fresh.db, geo, config), clock, reach = SqlReachResolver(fresh.db, geo, clock))
        val p = AronPrincipal(sr, "sr1001", Role.SR, 0, "api", null, null, "sr", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600))
        return assertNotNull(service.bundle(p, LocalDate.parse(date), "1.0.0+1").full.routes.single { it.route_id == route }.kpi)
    }

    private fun jan14() = kpi("2027-01-14", "2027-01-14T02:00:00Z")
    private fun JsonObject.int(k: String) = this[k]!!.jsonPrimitive.content.toInt()

    private fun checkIn(user: Long, date: String, kind: String = "check_in", voided: Boolean = false) = x(
        """
        INSERT INTO app.attendance_event (client_uuid, family_uuid, business_date, user_id, route_id, captured_at, config_version, kind, voided_at)
        VALUES (gen_random_uuid(), gen_random_uuid(), DATE '$date', $user, $route, TIMESTAMPTZ '$date 09:00:00+06', 0, '$kind', ${if (voided) "now()" else "NULL"})
        """.trimIndent(),
    )

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c -> seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } } }
        sr = q("SELECT id FROM app.app_user WHERE username = 'sr1001'")
        val clock = AronClock { Instant.parse("2027-01-14T02:00:00Z") }
        val config = DbServerConfig(fresh.db, RegistryDefaults(), clock)
        val geo = GeoRepository(fresh.db, clock)
        route = BundleService(fresh.db, config, SqlRoutePlanner(fresh.db, geo, config), clock, reach = SqlReachResolver(fresh.db, geo, clock))
            .bundle(AronPrincipal(sr, "sr1001", Role.SR, 0, "api", null, null, "sr", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600)), LocalDate.parse("2027-01-14"), "1.0.0+1").full.routes.first().route_id
        otherUser = q("SELECT id FROM app.app_user WHERE username <> 'sr1001' AND role = 'SR' ORDER BY id LIMIT 1")
        // A KPI month row makes the route carry a `kpi` object in both months (the absence members ride inside it).
        x("INSERT INTO app.route_target_batch (batch_uuid, content_sha256, row_count, committed_by) VALUES ('00000000-0000-4000-8000-00000000b0a1', decode(repeat('ab', 32), 'hex'), 2, $sr)")
        x("INSERT INTO app.route_kpi_month (route_id, month, kpi_alloc_mtk, batch_uuid) VALUES ($route, DATE '2027-01-01', 1000000, '00000000-0000-4000-8000-00000000b0a1'), ($route, DATE '2027-02-01', 1000000, '00000000-0000-4000-8000-00000000b0a1')")
        // Every working day 4..6 January has a check-in of the SR; the noise below must not change anything.
        listOf("2027-01-04", "2027-01-05", "2027-01-06").forEach { checkIn(sr, it) }
        checkIn(sr, "2027-01-08")                                  // a Friday (weekend): not a working day, no effect
        checkIn(sr, "2027-01-11", voided = true)                   // voided: still absent on the 11th
        checkIn(sr, "2027-01-12", kind = "check_out")              // a check-out alone is not a check-in
        checkIn(otherUser, "2027-01-07")                           // another user's check-in
        checkIn(sr, "2026-12-31")                                  // last month
    }

    @AfterAll fun tearDown() = fresh.close()

    @Test
    fun theBundleCarriesTheCountOfWorkingDaysWithoutAnAcceptedCheckInAndTheDefaultLimit() {
        val k = jan14()
        assertEquals(8, k.int("absent_days"), "11 working days through the 13th minus the 3 days with a check-in (4th, 5th, 6th)")
        assertEquals(2, k.int("absent_limit_days"), "the manual's 2 is the registry default")
        assertEquals("2027-01-13", k["through_date"]!!.jsonPrimitive.content)
    }

    @Test
    fun todaysCheckInIsNotInAServerFigureAndALaterDayIsNotYetAbsent() {
        checkIn(sr, "2027-01-14")                                  // today (the bundle date): not in the window
        try {
            assertEquals(8, jan14().int("absent_days"))
        } finally { x("UPDATE app.attendance_event SET voided_at = now() WHERE business_date = DATE '2027-01-14' AND user_id = $sr") }
    }

    @Test
    fun theLimitIsTheAdminSettingGlobalAndEditable() {
        x("INSERT INTO app.cfg_version (config_version, kind, committed_by, summary) SELECT max(config_version) + 1, 'change', (SELECT id FROM app.app_user WHERE username = 'aron.system'), 'kpi absent limit test' FROM app.cfg_version")
        x("INSERT INTO app.cfg_value (key, scope_type, scope_id, value, effective_from, config_version, reason) SELECT 'cfg.kpi.absent_limit_days', 'global', 0, '5'::jsonb, TIMESTAMPTZ '2027-01-01T00:00:00Z', max(config_version), 'test' FROM app.cfg_version")
        try {
            assertEquals(5, jan14().int("absent_limit_days"))
        } finally { x("UPDATE app.cfg_value SET effective_to = TIMESTAMPTZ '2027-01-02T00:00:00Z' WHERE key = 'cfg.kpi.absent_limit_days'") }
        assertEquals(2, jan14().int("absent_limit_days"), "the setting ended: back to the default")
    }

    @Test
    fun monthBoundaryOnTheFirstOfFebruaryInDhakaTheWindowIsEmptyAndNothingOfJanuaryCounts() {
        // 2027-01-31T19:00Z is 01:00 on Monday 1 February in Dhaka: through_date is 31 January, February has no closed day yet.
        val k = kpi("2027-02-01", "2027-01-31T19:00:00Z")
        assertEquals("2027-02", k["month"]!!.jsonPrimitive.content)
        assertEquals("2027-01-31", k["through_date"]!!.jsonPrimitive.content)
        assertEquals(0, k.int("absent_days"))
        assertEquals(2, k.int("absent_limit_days"))
    }

    @Test
    fun theDayAfterTheBoundaryCountsTheFirstOfFebruaryOnlyAndACheckInThereClearsIt() {
        assertEquals(1, kpi("2027-02-02", "2027-02-02T02:00:00Z").int("absent_days"), "Monday 1 February is a working day without a check-in")
        checkIn(sr, "2027-02-01")
        assertEquals(0, kpi("2027-02-02", "2027-02-02T02:00:00Z").int("absent_days"))
    }

    @Test
    fun anSrWhoJoinedTheRouteMidMonthIsNotAbsentBeforeTheAssignmentStart() {
        val where = "route_id = $route AND user_id = $sr AND ended_at IS NULL AND valid_to IS NULL"
        val original = fresh.db.jdbi.withHandle<String, Exception> { h -> h.createQuery("SELECT valid_from::text FROM app.route_assignment WHERE $where").mapTo(String::class.java).one() }
        x("UPDATE app.route_assignment SET valid_from = DATE '2027-01-07' WHERE $where")
        try {
            // From Thursday the 7th: Thu 7, Sat 9, Sun 10, Mon 11, Tue 12, Wed 13 = 6; the check-in of the 7th is another user's, the 11th's is voided.
            assertEquals(6, jan14().int("absent_days"))
        } finally { x("UPDATE app.route_assignment SET valid_from = DATE '$original' WHERE $where") }
    }

    @Test
    fun aRouteWithoutAKpiObjectStillCarriesNoKpiAtAll() {
        // June has no route_kpi_month row and no targets: no `kpi` member, so no absence members (nothing invented).
        val clock = AronClock { Instant.parse("2027-06-10T02:00:00Z") }
        val config = DbServerConfig(fresh.db, RegistryDefaults(), clock)
        val geo = GeoRepository(fresh.db, clock)
        val service = BundleService(fresh.db, config, SqlRoutePlanner(fresh.db, geo, config), clock, reach = SqlReachResolver(fresh.db, geo, clock))
        val p = AronPrincipal(sr, "sr1001", Role.SR, 0, "api", null, null, "sr", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600))
        val routes = service.bundle(p, LocalDate.parse("2027-06-10"), "1.0.0+1").full.routes
        assertNull(routes.single { it.route_id == route }.kpi)
    }
}
