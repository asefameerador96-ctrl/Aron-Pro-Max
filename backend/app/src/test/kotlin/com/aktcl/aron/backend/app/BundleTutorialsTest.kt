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
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * SR parity batch 2 (C, F-SR-048): the bundle's `tutorials` section carries the active tutorials published for the caller's role (it was a hard-coded empty
 * list, so the phone's Tutorial screen never had a row). An inactive tutorial and one published for another role stay out; the links are the issuer's
 * (fixed by the bundle date, so two builds are the same content); a row whose link cannot be made is left out.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BundleTutorialsTest {
    private lateinit var fresh: FreshDb
    private val clock = AronClock { Instant.parse("2027-01-03T02:00:00Z") }
    private val day = LocalDate.parse("2027-01-03")

    @BeforeAll
    fun setUp() {
        fresh = FreshDb.create()
        val seedDir = File(System.getProperty("aron.repoRoot"), "db/seed")
        fresh.dataSource.connection.use { c ->
            seedDir.listFiles { f -> f.name.matches(Regex("0\\d_.*\\.sql")) }!!.sortedBy { it.name }.forEach { f -> c.createStatement().use { it.execute(f.readText()) } }
        }
        fresh.db.jdbi.useHandle<Exception> { h ->
            h.execute("DELETE FROM app.tutorial")
            fun asset(path: String): UUID = UUID.randomUUID().also { id ->
                h.execute("INSERT INTO app.admin_asset (asset_id, purpose, mime, bytes, sha256, blob_path) VALUES (CAST(? AS uuid), 'tutorial_video', 'video/mp4', 1000, decode(repeat('ab', 32), 'hex'), ?)", id.toString(), path)
            }
            fun tutorial(title: String, roles: String, status: String, sort: Int, path: String) =
                h.execute("INSERT INTO app.tutorial (kind, title_en, title_bn, asset_id, roles, sort, status) VALUES ('video', ?, 'বাংলা', CAST(? AS uuid), ARRAY[$roles]::text[], ?, ?)", title, asset(path).toString(), sort, status)
            tutorial("SR second", "'SR','AMO'", "active", 2, "tut/b.mp4")
            tutorial("SR first", "'SR'", "active", 1, "tut/a.mp4")
            tutorial("Inactive", "'SR'", "inactive", 0, "tut/c.mp4")
            tutorial("TSO only", "'TSO'", "active", 0, "tut/d.mp4")
        }
    }

    @AfterAll
    fun tearDown() = fresh.close()

    private fun build(link: (String, LocalDate) -> String?): BundleService.Result {
        val config = DbServerConfig(fresh.db, RegistryDefaults(), clock)
        val geo = GeoRepository(fresh.db, clock)
        val service = BundleService(fresh.db, config, SqlRoutePlanner(fresh.db, geo, config), clock, reach = SqlReachResolver(fresh.db, geo, clock), tutorialLink = link)
        val sr = fresh.db.jdbi.withHandle<Long, Exception> { h -> h.createQuery("SELECT id FROM app.app_user WHERE username = 'sr1001'").mapTo(Long::class.java).one() }
        val p = AronPrincipal(sr, "sr1001", Role.SR, 0, "api", null, null, "sr", emptyList(), false, emptyList(), "j", clock.now().plusSeconds(600))
        return service.bundle(p, day, "1.0.0+1")
    }

    @Test
    fun theSrBundleCarriesItsActiveTutorialsInSortOrderWithTheIssuersLink() {
        val r = build { path, date -> "https://blob.test/$path?d=$date" }
        val items = r.full.tutorials
        assertEquals(listOf("SR first", "SR second"), items.map { it["title_en"]!!.jsonPrimitive.content })
        assertEquals("https://blob.test/tut/a.mp4?d=2027-01-03", items[0]["url"]!!.jsonPrimitive.content)
        assertEquals("video", items[0]["kind"]!!.jsonPrimitive.content)
        assertEquals(1000L, items[0]["bytes"]!!.jsonPrimitive.content.toLong())
        assertEquals(listOf(1, 2), items.map { it["sort"]!!.jsonPrimitive.content.toInt() })
    }

    @Test
    fun twoBuildsAreTheSameContentAndARowWithoutALinkIsLeftOut() {
        val link = { path: String, date: LocalDate -> "https://blob.test/$path?d=$date" }
        assertContentEquals(BundleService.contentDigest(build(link).full), BundleService.contentDigest(build(link).full), "a link fixed by the date does not move the bundle version")
        val partial = build { path, _ -> if (path == "tut/a.mp4") null else "https://blob.test/$path" }
        assertEquals(listOf("SR second"), partial.full.tutorials.map { it["title_en"]!!.jsonPrimitive.content })
        assertEquals(emptyList(), build { _, _ -> null }.full.tutorials, "storage not configured: the section is empty, never a broken link")
    }
}
