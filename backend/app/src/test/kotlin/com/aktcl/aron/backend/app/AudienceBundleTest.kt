package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.app.TsoWorld.Companion.json
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Lane audience-rules (contract 1.57.0): the optional bundle section `audiences`. While no served offer names an audience the key is absent and `bundle_version` does not move
 * (a phone of an older build sees the bundle it always saw); once an offer names one, the section carries that version's frozen members cut to the outlets of the bundle's routes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AudienceBundleTest {
    private val repoRoot = File(System.getProperty("aron.repoRoot") ?: "../..")
    private lateinit var world: TsoWorld

    @BeforeAll fun setUp() { world = TsoWorld(repoRoot) }
    @AfterAll fun tearDown() = world.close()

    private fun bundle(): JsonObject = world.run {
        var out: JsonObject? = null
        val p = phone("sr1001", "sr")
        withApi { out = json(getAs(p, "/v1/sync/bundle").also { assertEquals(HttpStatusCode.OK, it.status, it.bodyAsText()) }.bodyAsText()) }
        out!!
    }

    private fun versionOf(b: JsonObject) = b["meta"]!!.jsonObject["bundle_version"]!!.jsonPrimitive.content

    @Test
    fun theSectionIsAbsentUntilAServedOfferNamesAnAudienceAndThenCarriesTheMembersOfTheRoutes() {
        val before = bundle()
        assertFalse(before.containsKey("audiences"))
        val onRoute = before["routes"]!!.jsonArray.flatMap { r -> r.jsonObject["outlets"]!!.jsonArray.map { it.jsonObject["outlet_id"]!!.jsonPrimitive.content.toLong() } }.sorted()
        assertTrue(onRoute.size >= 2, "the seed gives sr1001 a route with outlets today")
        val elsewhere = world.longs("SELECT id FROM app.outlet WHERE id <> ALL (ARRAY[${onRoute.joinToString(",")}]::bigint[]) ORDER BY id LIMIT 1")
        val members = listOf(onRoute.first(), onRoute.last()) + elsewhere
        val today = world.today(); val asOf = today.withDayOfMonth(1)

        // A published audience with its complete run, named by no offer yet: the bundle is byte-for-byte the one before.
        world.exec("INSERT INTO app.audience_def (def_key) VALUES ('bundle_aud')")
        val vid = world.one(
            "INSERT INTO app.audience_def_version (audience_def_id, version, label_en, tree, lookback_months, content_sha256, change_reason, request_uuid) " +
                "SELECT id, 1, 'Bundle audience', CAST('{\"op\":\"all\",\"items\":[{\"measure\":\"sku_qty\",\"ids\":[1],\"mode\":\"total\",\"threshold\":1}]}' AS jsonb), 1, sha256(''::bytea), " +
                "'Seeded by the test', CAST('${UUID.randomUUID()}' AS uuid) FROM app.audience_def WHERE def_key = 'bundle_aud' RETURNING id",
        )
        val run = world.one(
            "INSERT INTO app.audience_run (audience_version_id, as_of_month, window_from, window_to, status, member_count, evaluated_outlets, members_sha256) " +
                "VALUES ($vid, DATE '$asOf', DATE '${asOf.minusMonths(1)}', DATE '$asOf', 'complete', ${members.size}, ${members.size}, sha256(''::bytea)) RETURNING id",
        )
        for (o in members) world.exec("INSERT INTO app.audience_member (run_id, outlet_id, evidence) VALUES ($run, $o, CAST('{\"n\":1,\"leaves\":[]}' AS jsonb))")
        val unnamed = bundle()
        assertFalse(unnamed.containsKey("audiences")); assertEquals(versionOf(before), versionOf(unnamed))

        // A live offer limited to the audience (the rows an activation leaves): the section appears with the members among this bundle's outlets, in ascending order.
        val offerId = world.one("INSERT INTO app.offer (code, group_code, status) VALUES ('AUD-BUNDLE', 'TEST', 'active') RETURNING id")
        val offerVersion = world.one(
            "INSERT INTO app.offer_version (offer_id, version_no, offer_type, level, title_en, valid_from, valid_to, discount_bp, stacking) " +
                "VALUES ($offerId, 1, 'pct_discount', 'line', 'Audience offer', DATE '${today.minusDays(30)}', DATE '${today.plusDays(300)}', 1000, 'exclusive') RETURNING id",
        )
        world.exec("INSERT INTO app.offer_version_product (offer_version_id, product_level, product_id) SELECT $offerVersion, 'sku', min(id) FROM app.sku")
        world.exec("INSERT INTO app.offer_version_scope (offer_version_id, node_type, node_id) VALUES ($offerVersion, 'audience', $vid)")
        world.exec("UPDATE app.offer SET current_version_id = $offerVersion WHERE id = $offerId")
        world.exec(
            "INSERT INTO app.offer_status_change (offer_id, from_status, to_status, request_uuid, reason, actor, at) " +
                "SELECT $offerId, 'draft', 'active', CAST('${UUID.randomUUID()}' AS uuid), 'activated for the test', id, TIMESTAMPTZ '${world.clock.now().minusSeconds(86_400)}' FROM app.app_user WHERE username = 'aron.system'",
        )
        val named = bundle()
        val section = named["audiences"]!!.jsonArray.map { it.jsonObject }.single()
        assertEquals(vid, section["audience_version_id"]!!.jsonPrimitive.content.toLong())
        assertEquals(listOf(onRoute.first(), onRoute.last()), section["outlet_ids"]!!.jsonArray.map { it.jsonPrimitive.content.toLong() }, "members of other routes are not sent")
        assertTrue(named["offers"]!!.jsonArray.any { it.jsonObject["offer_version_id"]?.jsonPrimitive?.content?.toLong() == offerVersion }, "the offer itself is served")
        assertNotEquals(versionOf(before), versionOf(named))
    }
}
