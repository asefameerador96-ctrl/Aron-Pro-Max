package com.aktcl.aron.db

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * V0014: the least-privilege roles of docs/16 s13.4b. Positive and negative privileges are both asserted (a missing
 * grant fails as much as an extra one), and the roles are exercised for real with SET ROLE.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DbRolesTest {
    private lateinit var db: TestDatabase
    private val roles = listOf("api_rw", "worker_rw", "jobs_rw", "web_ro", "bi_reader")

    @BeforeAll
    fun setUp() {
        db = TestPostgres.createDatabase().migrated()
        db.connect().use { c ->
            // Let the test login act as each role (PostgreSQL 16 membership with SET, without inheriting).
            TestPostgres.RoleDdlLock.hold { roles.forEach { c.exec("GRANT $it TO CURRENT_USER WITH INHERIT FALSE, SET TRUE") } }
            c.exec("INSERT INTO app.app_user (username, full_name, role) VALUES ('sr0001', 'SR', 'SR')")
        }
    }

    @AfterAll
    fun tearDown() {
        db.connect().use { c -> TestPostgres.RoleDdlLock.hold { roles.forEach { runCatching { c.exec("REVOKE $it FROM CURRENT_USER") } } } }
        db.close()
    }

    private fun can(c: Connection, role: String, table: String, privilege: String) =
        c.scalar("SELECT has_table_privilege(?, ?, ?)", role, table, privilege) == "t"

    @Test
    fun theRolesAreNologinGroupsWithoutSpecialPowers() = db.connect().use { c ->
        roles.forEach { r ->
            val inherit = if (r == "jobs_rw") "" else ""
            assertEquals("f|f|f|f|f|f$inherit", c.scalar("SELECT concat_ws('|', rolcanlogin, rolsuper, rolbypassrls, rolcreaterole, rolcreatedb, rolinherit) FROM pg_roles WHERE rolname = ?", r), r)
        }
    }

    @Test
    fun theGrantMatrixIsExactlyTheLeastPrivilegeMap() = db.connect().use { c ->
        val expected = mapOf(
            // role, table, privilege -> allowed
            Triple("api_rw", "app.memo", "SELECT") to true, Triple("api_rw", "app.memo", "INSERT") to true,
            Triple("api_rw", "app.memo", "UPDATE") to true, Triple("api_rw", "app.memo", "DELETE") to false,
            Triple("api_rw", "app.audit_log", "INSERT") to true, Triple("api_rw", "app.audit_log", "UPDATE") to false,
            Triple("api_rw", "app.due_ledger", "UPDATE") to false, Triple("api_rw", "app.domain_event", "UPDATE") to false,
            Triple("api_rw", "app.dirty_key", "UPDATE") to true, Triple("api_rw", "app.db_role_grant", "SELECT") to false,
            Triple("api_rw", "app.auth_lockout", "DELETE") to true, Triple("api_rw", "app.refresh_family", "UPDATE") to true,
            Triple("api_rw", "app.refresh_token", "INSERT") to true,
            Triple("bi_reader", "dw.fact_geo_fix", "SELECT") to false, Triple("bi_reader", "dw.fact_attendance", "SELECT") to false,
            Triple("web_ro", "dw.fact_geo_fix", "SELECT") to false, Triple("bi_reader", "dw.v_attendance", "SELECT") to true,
            Triple("api_rw", "dw.agg_daily_route", "SELECT") to true, Triple("api_rw", "dw.agg_daily_route", "INSERT") to false,
            Triple("worker_rw", "app.memo", "SELECT") to true, Triple("worker_rw", "app.memo", "INSERT") to false,
            Triple("worker_rw", "app.memo", "UPDATE") to false, Triple("worker_rw", "app.route_day", "UPDATE") to true,
            Triple("worker_rw", "app.ingest_registry", "DELETE") to true, Triple("worker_rw", "app.audit_log", "INSERT") to false,
            Triple("worker_rw", "dw.agg_daily_route", "INSERT") to true, Triple("worker_rw", "dw.fact_memo", "DELETE") to true,
            Triple("web_ro", "dw.v_daily_route", "SELECT") to true, Triple("web_ro", "dw.agg_daily_zone", "SELECT") to false,
            Triple("web_ro", "app.code_list_item", "SELECT") to true, Triple("web_ro", "app.memo", "SELECT") to false,
            Triple("web_ro", "app.app_user", "SELECT") to false, Triple("web_ro", "dw.agg_daily_route", "INSERT") to false,
            Triple("bi_reader", "dw.v_daily_sr", "SELECT") to true, Triple("bi_reader", "dw.fact_memo", "SELECT") to false,
            Triple("bi_reader", "app.code_list_item", "SELECT") to false, Triple("bi_reader", "app.outlet", "SELECT") to false,
            Triple("bi_reader", "dw.agg_daily_route", "UPDATE") to false,
            Triple("bi_reader", "dw.v_outlet_masked", "SELECT") to true, Triple("web_ro", "dw.v_outlet_masked", "SELECT") to true,
            // V0020: auth path, PII columns and L1 support.
            Triple("auth_rw", "app.refresh_token", "INSERT") to true, Triple("auth_rw", "app.auth_lockout", "DELETE") to true,
            Triple("auth_rw", "app.app_user", "UPDATE") to true, Triple("auth_rw", "app.app_user", "INSERT") to false,
            Triple("auth_rw", "app.memo", "SELECT") to false, Triple("auth_rw", "app.visit", "INSERT") to false,
            Triple("auth_rw", "app.audit_log", "INSERT") to true, Triple("auth_rw", "app.audit_log", "UPDATE") to false,
            Triple("pii_reader", "app.memo", "SELECT") to false, Triple("support_ro", "app.device", "SELECT") to true,
            Triple("support_ro", "app.device", "UPDATE") to false, Triple("support_ro", "app.outlet", "SELECT") to false,
            // V0029: the admin flows' deletes and the data-void tombstone; nothing wider.
            Triple("api_rw", "app.route_planned", "DELETE") to true, Triple("api_rw", "app.user_scope", "DELETE") to true,
            Triple("api_rw", "app.mfa_secret", "DELETE") to true, Triple("api_rw", "app.geo_fix", "UPDATE") to true,
            Triple("api_rw", "app.geo_fix", "DELETE") to false, Triple("api_rw", "app.route", "DELETE") to false,
            Triple("api_rw", "app.outlet", "DELETE") to false, Triple("worker_rw", "app.mfa_secret", "DELETE") to false,
            // V0049: wrapped PII keys for the API only. V0051: only the archive job writes the manifest that gates drops.
            Triple("api_rw", "app.pii_key", "UPDATE") to true, Triple("api_rw", "app.pii_key", "DELETE") to false,
            Triple("worker_rw", "app.pii_key", "SELECT") to false, Triple("jobs_rw", "app.pii_key", "SELECT") to false,
            Triple("api_rw", "app.archive_manifest", "SELECT") to false, Triple("api_rw", "app.archive_manifest", "UPDATE") to false,
            Triple("jobs_rw", "app.archive_manifest", "UPDATE") to true, Triple("api_rw", "app.retention_policy", "UPDATE") to false,
            Triple("api_rw", "app.retention_policy", "INSERT") to false,
            // V0135 (lead ruling R-F-07): the push sender revokes an unregistered token through a column grant (below), so
            // no table-wide UPDATE; the worker still writes no audit row.
            Triple("worker_rw", "app.push_token", "UPDATE") to false, Triple("worker_rw", "app.push_token", "INSERT") to false,
        )
        val wrong = expected.filter { (k, allowed) -> can(c, k.first, k.second, k.third) != allowed }.keys
        assertEquals(emptySet(), wrong, "privileges that differ from the map")
        // No role touches a single partition directly, and every app and dw table is covered by the map.
        assertEquals("0", c.scalar("SELECT count(*) FROM information_schema.role_table_grants g JOIN pg_class k ON k.relname = g.table_name AND k.relispartition WHERE g.grantee IN ('api_rw','worker_rw','web_ro','bi_reader','jobs_rw','auth_rw','pii_reader','support_ro')"))
        assertEquals(
            emptyList(),
            c.column("SELECT n.nspname || '.' || k.relname FROM pg_class k JOIN pg_namespace n ON n.oid = k.relnamespace WHERE n.nspname IN ('app','dw') AND k.relkind IN ('r','p','v') AND NOT k.relispartition AND k.relname <> 'db_role_grant' AND NOT has_table_privilege('worker_rw', k.oid, 'SELECT') AND NOT (n.nspname = 'app' AND k.relname IN ('partition_policy', 'app_user', 'mfa_secret', 'device_otp', 'refresh_token', 'enrolment_token', 'password_history', 'pii_key'))"),
        )
        // The worker reads users without their password hash and never reads credentials or one-time secrets.
        assertEquals("t", c.scalar("SELECT has_column_privilege('worker_rw', 'app.app_user', 'username', 'SELECT')"))
        assertEquals("f", c.scalar("SELECT has_column_privilege('worker_rw', 'app.app_user', 'password_hash', 'SELECT')"))
        assertEquals(
            listOf("f", "f", "f", "f", "f"),
            c.column("SELECT has_table_privilege('worker_rw', t, 'SELECT') FROM unnest(ARRAY['app.mfa_secret','app.device_otp','app.refresh_token','app.enrolment_token','app.password_history']) t"),
        )
        assertEquals("t", c.scalar("SELECT has_column_privilege('api_rw', 'app.app_user', 'password_hash', 'SELECT')"))
        // V0135 (R-F-07): the worker may set only the revoke columns of a push token, never the token, its hash or owner.
        assertEquals(
            listOf("revoked_at|t", "revoke_reason|t", "token|f", "token_sha256|f", "user_id|f", "device_id|f"),
            c.column("SELECT x.c || '|' || has_column_privilege('worker_rw', 'app.push_token', x.c, 'UPDATE')::text::char FROM unnest(ARRAY['revoked_at','revoke_reason','token','token_sha256','user_id','device_id']) WITH ORDINALITY x(c, n) ORDER BY x.n"),
        )
        // pii_reader: outlet contact columns only, never the national ids; support_ro: the sync log without payloads.
        assertEquals("t", c.scalar("SELECT has_column_privilege('pii_reader', 'app.outlet', 'contact_number', 'SELECT')"))
        assertEquals("f", c.scalar("SELECT has_column_privilege('pii_reader', 'app.outlet', 'nid_enc', 'SELECT')"))   // V0049: nid became nid_enc
        assertEquals("t", c.scalar("SELECT has_column_privilege('support_ro', 'app.sync_batch', 'record_count', 'SELECT')"))
        assertEquals("f", c.scalar("SELECT has_column_privilege('support_ro', 'app.sync_batch', 'response_gz', 'SELECT')"))
        // web_ro and bi_reader read only the stable views: no dw table at all.
        assertEquals(
            emptyList(),
            c.column("SELECT r || ' ' || k.relname FROM pg_class k, unnest(ARRAY['web_ro','bi_reader']) r WHERE k.relnamespace = 'dw'::regnamespace AND k.relkind IN ('r','p') AND has_table_privilege(r, k.oid, 'SELECT')"),
        )
    }

    @Test
    fun loginIdentitiesGetTheSessionLimitsOfTheirRoleAndCannotDropAnything(): Unit = TestPostgres.RoleDdlLock.hold {
        val login = "zz_api_" + java.util.UUID.randomUUID().toString().take(8)
        val password = java.util.UUID.randomUUID().toString()
        db.connect().use { c ->
            c.exec("CREATE ROLE $login LOGIN PASSWORD '$password'")
            c.exec("GRANT api_rw TO $login WITH INHERIT TRUE")
            assertTrue(c.scalar("SELECT app.apply_login_limits()")!!.toInt() >= 1)
        }
        try {
            val url = db.url.replace(Regex("[?&](user|password)=[^&]*"), "").let { u -> if ('?' !in u && '&' in u) u.replaceFirst('&', '?') else u }
            java.sql.DriverManager.getConnection(url, login, password).use { c ->
                assertEquals("15s", c.scalar("SHOW statement_timeout"))
                assertEquals("3s", c.scalar("SHOW lock_timeout"))
                assertEquals("30s", c.scalar("SHOW idle_in_transaction_session_timeout"))
                assertEquals("42501", assertFailsWith<SQLException> { c.exec("DROP TABLE app.memo") }.sqlState)
                assertEquals("42501", assertFailsWith<SQLException> { c.exec("ALTER TABLE app.audit_log DISABLE TRIGGER USER") }.sqlState)
                c.exec("SET statement_timeout = '50ms'")   // the cancel path of a limit, without waiting 15 s
                assertEquals("57014", assertFailsWith<SQLException> { c.exec("SELECT pg_sleep(1)") }.sqlState)
            }
        } finally {
            db.connect().use { it.exec("DROP ROLE $login") }
        }
    }

    /** The role block of V0014 (the DO statement), run as the migration runs it. */
    private val v0014RoleBlock: String = java.io.File(System.getProperty("aron.migrations"))
        .listFiles { f -> f.name.startsWith("V0014__") }!!.single().readText()
        .let { t -> t.substring(t.indexOf("DO $$"), t.indexOf("END $$;") + "END $$;".length) }

    /**
     * The roles are server-wide, so a broken attribute is set and repaired inside one transaction that is rolled back:
     * no other session (another test JVM migrating at the same time) ever sees bi_reader broken and races to fix it.
     */
    @Test
    fun aRoleLeftWithAWrongAttributeIsRepairedByTheNextMigration(): Unit = TestPostgres.RoleDdlLock.hold {
        db.connect().use { c ->
            c.autoCommit = false
            try {
                c.exec("ALTER ROLE bi_reader INHERIT")
                c.exec(v0014RoleBlock)
                assertEquals("f", c.scalar("SELECT rolinherit FROM pg_roles WHERE rolname = 'bi_reader'"))
            } finally {
                c.rollback()
            }
        }
        db.connect().use { c -> assertEquals("f", c.scalar("SELECT rolinherit FROM pg_roles WHERE rolname = 'bi_reader'")) }
    }

    /**
     * CI run 254: "tuple concurrently updated" on ALTER ROLE bi_reader when test processes migrated while a test changed
     * the role. Migrations of the harness and role changes of the tests are serialised by TestPostgres.RoleDdlLock;
     * here two databases migrate at the same time as repeated repairs, and every one succeeds.
     */
    @Test
    fun concurrentRoleMigrationsAndRepairsDoNotRace() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val migrations = (1..2).map { pool.submit<String> { TestPostgres.createDatabase().use { d -> d.migratedByFlyway(); d.name } } }
            val repairs = pool.submit { repeat(5) { aRoleLeftWithAWrongAttributeIsRepairedByTheNextMigration() } }
            migrations.forEach { assertTrue(it.get(10, java.util.concurrent.TimeUnit.MINUTES).startsWith("aron_db_test_")) }
            repairs.get(10, java.util.concurrent.TimeUnit.MINUTES)
        } finally {
            pool.shutdownNow()
        }
        db.connect().use { c -> assertEquals("f", c.scalar("SELECT rolinherit FROM pg_roles WHERE rolname = 'bi_reader'")) }
    }

    @Test
    fun anotherLoginMigratesANewDatabaseWhereTheRolesAlreadyExist(): Unit = TestPostgres.RoleDdlLock.hold {
        // The roles are server-wide: a second database migrated by a different CREATEROLE login (no ADMIN on the roles)
        // reuses them unchanged. The password is generated here and dropped with the login.
        val login = "zz_mig_" + java.util.UUID.randomUUID().toString().take(8)
        val password = java.util.UUID.randomUUID().toString()
        db.connect().use { it.exec("CREATE ROLE $login LOGIN CREATEROLE PASSWORD '$password'") }
        try {
            TestPostgres.createDatabase().use { other ->
                other.connect().use { it.exec("GRANT CREATE ON DATABASE ${other.name} TO $login"); it.exec("GRANT CREATE ON SCHEMA public TO $login") }
                val url = other.url.replace(Regex("[?&](user|password)=[^&]*"), "").let { u -> if ('?' !in u && '&' in u) u.replaceFirst('&', '?') else u }
                org.flywaydb.core.Flyway.configure().dataSource(url, login, password).locations(other.flyway().configuration.locations.first().toString())
                    .cleanDisabled(true).load().migrate()
                other.connect().use { c ->
                    // By oid: the checking login has no USAGE on the other login's schemas.
                    assertEquals("t", c.scalar("SELECT has_table_privilege('api_rw', k.oid, 'INSERT') FROM pg_class k JOIN pg_namespace n ON n.oid = k.relnamespace WHERE n.nspname = 'app' AND k.relname = 'memo'"))
                    assertEquals("f", c.scalar("SELECT has_function_privilege('public', p.oid, 'EXECUTE') FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'app' AND p.proname = 'apply_db_role_grants'"))
                }
            }
        } finally {
            db.connect().use { it.exec("DROP ROLE $login") }
        }
    }

    @Test
    fun objectsOfLaterMigrationsGetTheMapAndNothingForPublic() = db.connect().use { c ->
        c.autoCommit = false
        try {
            c.exec("CREATE FUNCTION app.zz_admin() RETURNS int LANGUAGE sql AS 'SELECT 1'")
            c.exec("CREATE TABLE app.zz_serial (id bigserial PRIMARY KEY, note text)")
            // Before any grant is applied: the global default privileges of the migrating login keep PUBLIC out.
            assertEquals("f", c.scalar("SELECT has_function_privilege('web_ro', 'app.zz_admin()', 'EXECUTE')"))
            c.exec("SELECT app.apply_db_role_grants()")
            assertEquals("f", c.scalar("SELECT has_function_privilege('web_ro', 'app.zz_admin()', 'EXECUTE')"))
            assertEquals("f", c.scalar("SELECT bool_or(has_function_privilege('public', p.oid, 'EXECUTE')) FROM pg_proc p WHERE p.pronamespace = 'app'::regnamespace AND p.proname = 'zz_admin'"))
            c.exec("SET ROLE api_rw")
            c.exec("INSERT INTO app.zz_serial (note) VALUES ('x')")
            c.exec("RESET ROLE")
            // The login flow's own SQL (backend:auth JdbiStores) runs under api_rw.
            c.exec("SET ROLE api_rw")
            c.exec("INSERT INTO app.auth_lockout (lock_key, failures) VALUES ('k', 1) ON CONFLICT (lock_key) DO UPDATE SET failures = app.auth_lockout.failures + 1")
            c.exec("DELETE FROM app.auth_lockout WHERE lock_key = 'k'")
            c.exec("RESET ROLE")
        } finally {
            c.rollback()
        }
    }

    /** V0436: the function runs with the owner's rights, so a login of the API (every app function is granted to api_rw) is refused by the function itself. */
    @Test
    fun onlyTheWorkerAndTheJobsTakeStatistics() = db.connect().use { c ->
        c.autoCommit = false
        try {
            val login = "stat_api_" + System.nanoTime()
            c.exec("CREATE ROLE $login LOGIN IN ROLE api_rw")
            c.exec("SET SESSION AUTHORIZATION $login")
            assertEquals("42501", assertFailsWith<SQLException> { c.exec("SELECT app.analyze_partitioned('app.memo')") }.sqlState)
        } finally {
            c.rollback()
        }
    }

    /**
     * V0029 (docs/requests/db-runtime-roles-gaps.md): the statements the admin flows run, as api_rw. They match no row
     * here; PostgreSQL checks the privileges all the same, so a missing grant fails with 42501 exactly as on dev.
     */
    @Test
    fun theAdminFlowsRunAsApiRw() = db.connect().use { c ->
        c.autoCommit = false
        try {
            c.exec("SET ROLE api_rw")
            c.exec("DELETE FROM app.route_planned WHERE route_id = -1 AND valid_from >= DATE '2026-10-08'")              // AdminRoutes
            c.exec("UPDATE app.route_planned SET valid_to = DATE '2026-10-08' WHERE route_id = -1 AND valid_from < DATE '2026-10-08'")
            c.exec("DELETE FROM app.user_scope WHERE id = -1")                                                            // AdminUsers scope edit
            c.exec("UPDATE app.user_scope SET valid_to = DATE '2026-10-08' WHERE id = -1")
            c.exec("DELETE FROM app.mfa_secret WHERE user_id = -1")                                                       // AdminUsers MFA reset
            c.exec("DELETE FROM app.auth_lockout WHERE lower(lock_key) = 'x'")
            c.exec("UPDATE app.geo_fix SET voided_at = now() WHERE route_id = -1 AND business_date = DATE '2026-10-07' AND voided_at IS NULL") // DataVoidApi
            // DataVoidApi tombstones by table name at run time: its APP_VOID_TABLES (mirrored here; keep in step) plus geo_fix
            // each take the void update as api_rw. Append-only trails no void covers (indent_movement, submit_void_event, ...)
            // stay refused.
            val voidable = listOf(
                "attendance_event", "route_day_event", "day_exception", "stock_movement", "visit", "visit_skip", "memo", "memo_line", "memo_discount",
                "qc_entry_line", "print_event", "memo_void", "due_collection", "survey_response", "distribution_check", "distribution_check_line",
                "call_assessment", "call_assessment_answer", "outlet_change_request", "content_view", "redemption", "redemption_line", "gift_photo",
                "price_compliance_check", "sale_abort", "geo_fix",
            )
            voidable.forEach { t -> c.exec("UPDATE app.$t SET voided_at = now() WHERE false") }
            // Still refused: deletes nobody runs, and updates of append-only trails.
            for (sql in listOf("UPDATE app.indent_movement SET voided_at = now() WHERE false", "DELETE FROM app.memo WHERE false", "DELETE FROM app.route WHERE false", "UPDATE app.audit_log SET via = via WHERE false", "DELETE FROM app.geo_fix WHERE false")) {
                c.exec("SAVEPOINT s")
                assertEquals("42501", assertFailsWith<SQLException>(sql) { c.exec(sql) }.sqlState, sql)
                c.exec("ROLLBACK TO SAVEPOINT s")
            }
        } finally {
            c.rollback()
        }
    }

    /**
     * Every table the server's code deletes from or updates by name must be open to one of its logins. The module tests run as the owner of the schema, so a missing grant shows
     * only on a real environment (campaigns could not be saved at all until V0431).
     */
    @Test
    fun everyTableTheServerWritesIsOpenToOneOfItsLogins() = db.connect().use { c ->
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "backend/masterdata/src/main").isDirectory }
        val verbs = mapOf("DELETE" to Regex("""DELETE FROM (app\.[a-z_0-9]+)"""), "UPDATE" to Regex("""UPDATE (app\.[a-z_0-9]+) (?:[a-z]{1,3} )?SET"""), "INSERT" to Regex("""INSERT INTO (app\.[a-z_0-9]+)"""))
        val used = java.io.File(main, "backend").listFiles()!!.map { java.io.File(it, "src/main") }.filter { it.isDirectory }
            .flatMap { d -> d.walkTopDown().filter { it.extension == "kt" }.toList() }
            .flatMap { f -> f.readText().let { t -> verbs.flatMap { (v, r) -> r.findAll(t).map { v to it.groupValues[1] }.toList() } } }.toSortedSet(compareBy({ it.second }, { it.first }))
        assertTrue(used.size > 100, "the scan found ${used.size} writes")
        val closed = used.filter { (v, t) ->
            c.scalar("SELECT to_regclass('$t') IS NOT NULL AND NOT (${listOf("api_rw", "worker_rw", "auth_rw", "jobs_rw").joinToString(" OR ") { r -> if (v == "DELETE") "has_table_privilege('$r', '$t', 'DELETE')" else "has_any_column_privilege('$r', '$t', '$v')" }})") == "t"
        }
        assertEquals(emptyList(), closed.map { "${it.first} ${it.second}" }, "no server login may do this")
        // Code that answers requests runs as api_rw, whatever the worker may do. (InboxApi holds the worker's retention of notifications too.)
        val api = java.io.File(main, "backend").walkTopDown().filter { f -> f.extension == "kt" && "/src/main/" in f.invariantSeparatorsPath && Regex("(Admin.*|.*Api|IngestService|DeviceService)\\.kt").matches(f.name) }
            .flatMap { f -> f.readText().let { t -> verbs.flatMap { (v, r) -> r.findAll(t).map { Triple(f.name, v, it.groupValues[1]) }.toList() } } }.distinct().toList()
        assertTrue(api.size > 100, "the scan found ${api.size} writes")
        val refused = api.filter { (f, v, t) ->
            !(f == "InboxApi.kt" && v == "DELETE") &&
                c.scalar("SELECT to_regclass('$t') IS NOT NULL AND NOT ${if (v == "DELETE") "has_table_privilege('api_rw', '$t', 'DELETE')" else "has_any_column_privilege('api_rw', '$t', '$v')"}") == "t"
        }
        assertEquals(emptyList(), refused.map { "${it.first}: ${it.second} ${it.third}" }, "the API login may not do this")
        // An upsert needs the UPDATE right too, even when no row conflicts.
        val upsert = Regex("INSERT INTO (app\\.\\w+)(?:(?!INSERT INTO|\"\"\").)*?ON CONFLICT(?:(?!INSERT INTO|\"\"\").)*?DO UPDATE", RegexOption.DOT_MATCHES_ALL)
        val merges = java.io.File(main, "backend").walkTopDown().filter { f -> f.extension == "kt" && "/src/main/" in f.invariantSeparatorsPath && Regex("(Admin.*|.*Api|IngestService|DeviceService)\\.kt").matches(f.name) }
            .flatMap { f -> upsert.findAll(f.readText()).map { f.name to it.groupValues[1] } }.distinct().toList()
        assertTrue(merges.size > 20, "the scan found ${merges.size} upserts")
        assertEquals(emptyList(), merges.filter { (_, t) -> c.scalar("SELECT to_regclass('$t') IS NOT NULL AND NOT has_any_column_privilege('api_rw', '$t', 'UPDATE')") == "t" }, "the API login may not merge into these")
        // Risk signals: the API adds them and may raise only the device one, through its function; it never changes the table.
        assertEquals("f", c.scalar("SELECT has_any_column_privilege('api_rw', 'app.risk_signal', 'UPDATE')"))
        c.exec("SELECT app.apply_db_role_grants()")
        assertEquals("t", c.scalar("SELECT has_function_privilege('api_rw', 'app.raise_device_integrity(date,text,bigint,bigint,jsonb,bigint,text)', 'EXECUTE')"))
        assertEquals("f", c.scalar("SELECT has_function_privilege('web_ro', 'app.raise_device_integrity(date,text,bigint,bigint,jsonb,bigint,text)', 'EXECUTE')"))
    }

    @Test
    fun eachRoleWorksForRealUnderSetRole() = db.connect().use { c ->
        c.autoCommit = false
        try {
            c.exec("SET ROLE api_rw")
            c.exec("INSERT INTO app.audit_log (via, entity, entity_id, action) VALUES ('api', 'route', '1', 'update')")   // chain trigger runs as api_rw
            c.exec("SELECT app.mark_dirty('bundle_user', 1, '2026-10-07')")
            c.exec("SELECT app.mark_dirty('bundle_user', 1, '2026-10-07')")
            c.exec("SAVEPOINT s")
            assertEquals("42501", assertFailsWith<SQLException> { c.exec("SELECT app.ensure_partitions('2028-01-01', '2028-01-01')") }.sqlState)
            c.exec("ROLLBACK TO SAVEPOINT s")
            c.exec("RESET ROLE")

            c.exec("SET ROLE web_ro")
            c.exec("SELECT count(*) FROM dw.v_daily_route")
            c.exec("SELECT count(*) FROM dw.v_geo_integrity")
            c.exec("SAVEPOINT s")
            assertEquals("42501", assertFailsWith<SQLException> { c.exec("SELECT * FROM app.memo") }.sqlState)
            c.exec("ROLLBACK TO SAVEPOINT s")
            c.exec("RESET ROLE")

            c.exec("SET ROLE bi_reader")
            listOf("v_daily_route", "v_daily_sr", "v_daily_outlet", "v_daily_sku", "v_collections", "v_attendance", "v_geo_integrity")
                .forEach { c.exec("SELECT * FROM dw.$it LIMIT 1") }
            c.exec("RESET ROLE")

            c.exec("SET ROLE jobs_rw")
            assertTrue(c.scalar("SELECT app.ensure_partitions('2028-01-01', '2028-01-01')")!!.toInt() > 0, "jobs create partitions with the owner's rights")
            assertEquals("t", c.scalar("SELECT app.analyze_partitioned('app.memo')"), "jobs take statistics with the owner's rights")
            c.exec("SAVEPOINT s")
            assertEquals("42P01", assertFailsWith<SQLException> { c.exec("SELECT app.analyze_partitioned('app.app_user')") }.sqlState, "a partitioned table only")
            c.exec("ROLLBACK TO SAVEPOINT s")
            c.exec("RESET ROLE")
        } finally {
            c.rollback()
        }
    }
}
