package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.contract.Role
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Role presets and admin profiles (lane web-admin-2, V0393, contract 1.63.0, D-WEBADMIN-01..06; owner ruling 3 of 2026-12-04): the Super Admin manages
 * the presets, an ADMIN is held to the limits of its profile on the server (creatable roles, assignable presets, scope ceiling, accounts per day), an
 * ADMIN without a profile keeps what it could do before, a preset change reaches its holders except the customised ones, and every change is audited.
 * The module gate itself (a Promotion Portal Owner cannot reach targets, KPI or users) is proved in AdminModulesTest and, over the production wiring,
 * in ModuleGrantsTest.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RolePresetsTest {
    private lateinit var env: AdminEnv

    @BeforeAll fun setUp() {
        env = AdminEnv()
        val names = listOf("rpum1", "rppa1", "rppa2", "rppa3", "rpda1", "rpnat1")
        env.exec("INSERT INTO app.app_user (username, full_name, role, locale, pilot, must_change_password) VALUES " +
            names.joinToString(", ") { "('$it', 'Preset $it', '${if (it == "rpnat1") "NATIONAL" else "ADMIN"}', 'en', true, false)" })
    }
    @AfterAll fun tearDown() = env.close()

    private val superadmin get() = env.token("superadmin1001", Role.SUPERADMIN)
    private val legacyAdmin get() = env.token("admin1001", Role.ADMIN)
    private fun uid(name: String) = env.sql("SELECT id FROM app.app_user WHERE username = '$name'")!!.toLong()
    private fun tokenOf(name: String) = TestTokens.web(uid(name), Role.ADMIN)
    private fun sv(name: String) = env.sql("SELECT scope_version FROM app.app_user WHERE username = '$name'")!!.toInt()
    private fun zone(code: String) = env.sql("SELECT id FROM app.zone WHERE code = '$code'")!!.toLong()
    private fun modulesOf(name: String) = env.sql("SELECT coalesce(string_agg(module || ':' || access, ',' ORDER BY module), '') FROM app.user_module_grant WHERE user_id = ${uid(name)}")
    private val reason = "Portal owner set up for the test"

    private fun userBody(name: String, role: String) = """{"username":"$name","full_name":"Created $name","role":"$role","locale":"bn","home_zone_id":${zone("Z-MIR")}}"""
    private suspend fun ApplicationTestBuilder.access(user: String, body: String, token: String = superadmin) =
        sendA1(HttpMethod.Put, "/admin/users/${uid(user)}/access", token, body, ifMatch = sv(user))
    private suspend fun ApplicationTestBuilder.give(user: String, preset: String, token: String = superadmin) =
        access(user, """{"preset_code":"$preset","change_reason":"$reason"}""", token)
    private fun presetVersion(code: String) = env.sql("SELECT version FROM app.role_preset WHERE code = '$code'")!!.toInt()

    @Test
    fun theSeededPresetsAreListedUnderTheOwnersNames() = env.app {
        val r = sendA1(HttpMethod.Get, "/admin/role-presets", superadmin)
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val text = r.bodyAsText()
        assertFalse(text.contains("configurator", ignoreCase = true), "lead merge rule 1: never configurator")
        val items = r.objA1().itemsA1().associateBy { it.strA1("code")!! }
        for ((code, name) in listOf(
            "target_portal_owner" to "Target Portal Owner", "kpi_portal_owner" to "KPI Portal Owner", "promotion_portal_owner" to "Promotion Portal Owner",
            "loyalty_portal_owner" to "Loyalty Portal Owner", "master_data_owner" to "Master Data Owner", "user_manager" to "User Manager", "report_viewer" to "Report Viewer",
        )) assertEquals(name, items.getValue(code).strA1("name_en"))
        val promo = items.getValue("promotion_portal_owner")
        assertEquals(mapOf("products" to "r", "reports" to "r", "masterdata" to "r", "discounts" to "w", "approvals" to "r"), (promo.getValue("modules") as JsonObject).mapValues { it.value.jsonPrimitive.content })
        assertEquals("true", promo.strA1("is_system"))
        val um = items.getValue("user_manager").getValue("limits") as JsonObject
        assertEquals(listOf("SR", "AMO", "TSO", "DMO", "WM"), um.arr("creatable_roles").map { it.jsonPrimitive.content })
        assertEquals("wing", um.strA1("scope_ceiling"))
        // An ADMIN reads (the users module gate is the production wiring's); field and read-only levels do not.
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Get, "/admin/role-presets?status=active", legacyAdmin).status)
        for ((user, role) in listOf("tso1001" to Role.TSO, "dmo1001" to Role.DMO, "support1001" to Role.SUPPORT))
            assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Get, "/admin/role-presets", env.token(user, role)).status, user)
        val one = sendA1(HttpMethod.Get, "/admin/role-presets/user_manager", superadmin)
        assertEquals(HttpStatusCode.OK, one.status); assertEquals("\"${presetVersion("user_manager")}\"", one.headers["ETag"])
        assertEquals(HttpStatusCode.NotFound, sendA1(HttpMethod.Get, "/admin/role-presets/no_such_preset", superadmin).status)
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Get, "/admin/role-presets?status=deleted", superadmin).status)
    }

    @Test
    fun onlyTheSuperAdminWritesPresetsValidatedVersionedAndAudited() = env.app {
        val body = """{"code":"t_price_reader","name_en":"Price Reader","name_bn":null,"description":"Reads prices","modules":{"prices":"r"},"change_reason":"$reason"}"""
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Post, "/admin/role-presets", legacyAdmin, body).status)
        val made = sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, body)
        assertEquals(HttpStatusCode.Created, made.status, made.bodyAsText())
        assertEquals("false", made.objA1().strA1("is_system")); assertEquals("1", made.objA1().strA1("version"))
        assertEquals(1, env.audit("role_preset", "t_price_reader", "create"))
        assertEquals(HttpStatusCode.Conflict, sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, body).status)
        fun bad(code: String, extra: String) = """{"code":"$code","name_en":"Bad",$extra,"change_reason":"$reason"}"""
        for (b in listOf(
            bad("t_bad1", """"modules":{"not_a_module":"r"}"""), bad("t_bad2", """"modules":{"prices":"x"}"""), bad("Bad-Code", """"modules":{}"""),
            bad("t_bad3", """"modules":{},"limits":{"creatable_roles":["SUPERADMIN"]}"""),
            bad("t_bad4", """"modules":{},"limits":{"creatable_roles":["ADMIN"]}"""),
            bad("t_bad5", """"modules":{},"limits":{"creatable_roles":["TSO"],"assignable_preset_codes":["report_viewer"]}"""),
            bad("t_bad6", """"modules":{},"limits":{"creatable_roles":["ADMIN"],"assignable_preset_codes":["no_such_preset"]}"""),
            bad("t_bad7", """"modules":{},"limits":{"scope_ceiling":"national"}"""), bad("t_bad8", """"modules":{},"limits":{"daily_create_limit":0}"""),
        )) {
            val r = sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, b)
            assertEquals(HttpStatusCode.BadRequest, r.status, "$b ${r.bodyAsText()}")
        }
        // A delegating preset may be given out by nobody: one that creates ADMIN users cannot be an assignable preset (no delegator mints a delegator).
        val delegator = """{"code":"t_delegator_a","name_en":"Delegator A","modules":{"users":"w","credentials":"w"},"limits":{"creatable_roles":["ADMIN"],"assignable_preset_codes":["report_viewer"]},"change_reason":"$reason"}"""
        assertEquals(HttpStatusCode.Created, sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, delegator).status)
        val chained = sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, bad("t_bad9", """"modules":{},"limits":{"creatable_roles":["ADMIN"],"assignable_preset_codes":["t_delegator_a"]}"""))
        assertEquals(HttpStatusCode.BadRequest, chained.status, chained.bodyAsText())

        val put = """{"description":"Reads prices and products","modules":{"prices":"r","products":"r"},"change_reason":"$reason"}"""
        assertEquals(HttpStatusCode.BadRequest, sendA1(HttpMethod.Put, "/admin/role-presets/t_price_reader", superadmin, put).status, "If-Match is required")
        assertEquals(HttpStatusCode.PreconditionFailed, sendA1(HttpMethod.Put, "/admin/role-presets/t_price_reader", superadmin, put, ifMatch = 99).status)
        assertEquals(HttpStatusCode.Forbidden, sendA1(HttpMethod.Put, "/admin/role-presets/t_price_reader", legacyAdmin, put, ifMatch = 1).status)
        val saved = sendA1(HttpMethod.Put, "/admin/role-presets/t_price_reader", superadmin, put, ifMatch = 1)
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val preset = saved.objA1().getValue("preset") as JsonObject
        assertEquals("2", preset.strA1("version")); assertEquals("\"2\"", saved.headers["ETag"])
        assertEquals(setOf("prices", "products"), (preset.getValue("modules") as JsonObject).keys)
        assertEquals(1, env.audit("role_preset", "t_price_reader", "update"))
        // A preset is never deleted; inactive stops new use.
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Put, "/admin/role-presets/t_price_reader", superadmin, """{"status":"inactive","change_reason":"$reason"}""", ifMatch = 2).status)
        val gone = give("rppa3", "t_price_reader")
        assertEquals(HttpStatusCode.BadRequest, gone.status, gone.bodyAsText())
    }

    /** Spec examples E1 to E3 and the limits: a User Manager creates and resets field and supervisor logins only; a legacy ADMIN keeps today's reach. */
    @Test
    fun aUserManagerIsHeldToItsCreatableRolesItsScopeCeilingAndItsDailyLimit() = env.app {
        val given = give("rpum1", "user_manager")
        assertEquals(HttpStatusCode.OK, given.status, given.bodyAsText())
        val profile = given.objA1().getValue("profile") as JsonObject
        assertEquals("user_manager", profile.strA1("preset_code")); assertEquals("false", profile.strA1("customised")); assertEquals("false", profile.strA1("legacy"))
        assertEquals("credentials:w,users:w", modulesOf("rpum1"))
        assertEquals(1, env.audit("user_access", uid("rpum1"), "apply_preset"))
        val um = tokenOf("rpum1")

        val tso = sendA1(HttpMethod.Post, "/admin/users", um, userBody("rptso1", "TSO"))
        assertEquals(HttpStatusCode.Created, tso.status, tso.bodyAsText())   // E1
        val tsoId = (tso.objA1()["user"] as JsonObject).lng("id")
        for (role in listOf("NATIONAL", "BRAND", "ADMIN", "SUPPORT", "SUPERADMIN")) {   // E2
            val r = sendA1(HttpMethod.Post, "/admin/users", um, userBody("rpno${role.lowercase()}", role))
            assertEquals(HttpStatusCode.Forbidden, r.status, "$role ${r.bodyAsText()}")
            assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", r.code(), role)
        }
        assertEquals("0", env.sql("SELECT count(*) FROM app.app_user WHERE username LIKE 'rpno%'"))
        // E3: an ADMIN without a profile row keeps what it could do before V0393.
        val legacy = sendA1(HttpMethod.Post, "/admin/users", legacyAdmin, userBody("rpnat2", "NATIONAL"))
        assertEquals(HttpStatusCode.Created, legacy.status, legacy.bodyAsText())
        val own = sendA1(HttpMethod.Get, "/admin/users/${uid("admin1001")}/access", legacyAdmin).objA1().getValue("profile") as JsonObject
        assertEquals("true", own.strA1("legacy")); assertEquals(null, own.strA1("preset_code"))

        // Credentials and re-roling follow the same limits: the User Manager resets a TSO and not a NATIONAL login, and cannot promote the TSO.
        val reset = """{"action":"reset_password","reason":"Forgot the password"}"""
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Post, "/admin/users/$tsoId/credentials", um, reset).status)
        val natReset = sendA1(HttpMethod.Post, "/admin/users/${uid("rpnat1")}/credentials", um, reset)
        assertEquals(HttpStatusCode.Forbidden, natReset.status); assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", natReset.code())
        val promote = sendA1(HttpMethod.Patch, "/admin/users/$tsoId", um, """{"role":"NATIONAL","change_reason":"$reason"}""", ifMatch = env.sql("SELECT version FROM app.app_user WHERE id = $tsoId")!!.toInt())
        assertEquals(HttpStatusCode.Forbidden, promote.status, promote.bodyAsText()); assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", promote.code())
        val natScope = sendA1(HttpMethod.Put, "/admin/users/${uid("rpnat1")}/scope", um, """{"valid_from":"${env.today}","nodes":[],"change_reason":"$reason"}""")
        assertEquals(HttpStatusCode.Forbidden, natScope.status); assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", natScope.code())

        // The Super Admin narrows this one user by hand: territory ceiling and one account a day. The profile is now customised.
        val narrowed = access("rpum1", """{"limits":{"creatable_roles":["SR","AMO","TSO"],"scope_ceiling":"territory","daily_create_limit":1},"change_reason":"$reason"}""")
        assertEquals(HttpStatusCode.OK, narrowed.status, narrowed.bodyAsText())
        val p2 = narrowed.objA1().getValue("profile") as JsonObject
        assertEquals("true", p2.strA1("customised")); assertEquals("user_manager", p2.strA1("preset_code"))
        assertEquals(1, env.audit("user_access", uid("rpum1"), "set_limits"))
        val division = env.sql("SELECT id FROM app.division ORDER BY id LIMIT 1")
        val territory = env.sql("SELECT id FROM app.territory WHERE code = 'T-DHK-N'")
        fun scope(type: String, id: String?) = """{"valid_from":"${env.today}","nodes":[{"node_type":"$type","node_id":$id}],"change_reason":"$reason"}"""
        val tooHigh = sendA1(HttpMethod.Put, "/admin/users/$tsoId/scope", um, scope("division", division))
        assertEquals(HttpStatusCode.Forbidden, tooHigh.status, tooHigh.bodyAsText()); assertEquals("ERR_OUT_OF_SCOPE", tooHigh.code())
        assertEquals("0", env.sql("SELECT count(*) FROM app.user_scope WHERE user_id = $tsoId AND node_type = 'division'"))
        val within = sendA1(HttpMethod.Put, "/admin/users/$tsoId/scope", um, scope("territory", territory))
        assertEquals(HttpStatusCode.OK, within.status, within.bodyAsText())
        // The legacy ADMIN has the wing ceiling it always had.
        assertEquals(HttpStatusCode.OK, sendA1(HttpMethod.Put, "/admin/users/$tsoId/scope", legacyAdmin, scope("division", division)).status)
        // DMO is no longer among this user's creatable roles, and the daily limit (one, already used by the TSO above) stops the next account.
        assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", sendA1(HttpMethod.Post, "/admin/users", um, userBody("rpdmo1", "DMO")).code())
        val over = sendA1(HttpMethod.Post, "/admin/users", um, userBody("rptso2", "TSO"))
        assertEquals(HttpStatusCode.Forbidden, over.status, over.bodyAsText()); assertEquals("ERR_FORBIDDEN", over.code())
        assertTrue(over.bodyAsText().contains("daily_create_limit"), over.bodyAsText())
        assertEquals("0", env.sql("SELECT count(*) FROM app.app_user WHERE username IN ('rpdmo1', 'rptso2')"))
    }

    /** Spec example E15: a preset change reaches the holders that were not adjusted by hand, each with its own audit row and scope-version bump. */
    @Test
    fun aPresetChangeReachesItsHoldersExceptTheCustomisedOnes() = env.app {
        val create = """{"code":"t_promo_owner","name_en":"Promo Test Owner","modules":{"discounts":"w","reports":"r"},"change_reason":"$reason"}"""
        assertEquals(HttpStatusCode.Created, sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, create).status)
        for (u in listOf("rppa1", "rppa2", "rppa3")) assertEquals(HttpStatusCode.OK, give(u, "t_promo_owner").status, u)
        // rppa3 is adjusted by hand: it becomes customised and is left alone from now on.
        val custom = access("rppa3", """{"modules":{"discounts":"r"},"change_reason":"$reason"}""")
        assertEquals("true", (custom.objA1().getValue("profile") as JsonObject).strA1("customised"))
        // Saving the preset's own modules again is not a customisation.
        val same = access("rppa2", """{"modules":{"discounts":"w","reports":"r"},"change_reason":"$reason"}""")
        assertEquals("false", (same.objA1().getValue("profile") as JsonObject).strA1("customised"))
        val users = sendA1(HttpMethod.Get, "/admin/role-presets/t_promo_owner/users", superadmin).objA1().itemsA1()
        assertEquals(listOf("rppa1" to "false", "rppa2" to "false", "rppa3" to "true"), users.map { it.strA1("username")!! to it.strA1("customised")!! })

        val before = listOf("rppa1", "rppa2", "rppa3").associateWith { sv(it) }
        val saved = sendA1(HttpMethod.Put, "/admin/role-presets/t_promo_owner", superadmin, """{"modules":{"discounts":"w","reports":"r","products":"r"},"change_reason":"$reason"}""", ifMatch = presetVersion("t_promo_owner"))
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val o = saved.objA1()
        assertEquals(listOf(uid("rppa1"), uid("rppa2")).sorted(), o.arr("propagated_user_ids").map { it.jsonPrimitive.content.toLong() })
        assertEquals(listOf(uid("rppa3")), o.arr("skipped_customised_user_ids").map { it.jsonPrimitive.content.toLong() })
        assertEquals("3|1", (o.getValue("preset") as JsonObject).let { it.strA1("user_count") + "|" + it.strA1("customised_count") }, "three holders, one customised")
        assertEquals("discounts:w,products:r,reports:r", modulesOf("rppa1")); assertEquals("discounts:w,products:r,reports:r", modulesOf("rppa2"))
        assertEquals("discounts:r", modulesOf("rppa3"))
        assertEquals(before.getValue("rppa1") + 1, sv("rppa1")); assertEquals(before.getValue("rppa3"), sv("rppa3"))
        assertEquals(2, env.audit("user_access", uid("rppa1"), "apply_preset")); assertEquals(1, env.audit("role_preset", "t_promo_owner", "propagate"))
        // propagate false changes the preset for the next holder only.
        val quiet = sendA1(HttpMethod.Put, "/admin/role-presets/t_promo_owner", superadmin, """{"modules":{"discounts":"w"},"propagate":false,"change_reason":"$reason"}""", ifMatch = presetVersion("t_promo_owner"))
        assertEquals(HttpStatusCode.OK, quiet.status, quiet.bodyAsText())
        assertEquals(0, quiet.objA1().arr("propagated_user_ids").size)
        assertEquals("discounts:w,products:r,reports:r", modulesOf("rppa1"))
    }

    /** An ADMIN gives only what the Super Admin delegated to it: the presets its profile names, to ADMIN users it may manage, never to itself. */
    @Test
    fun aDelegatedAdminGivesOnlyItsAssignablePresetsAndNeverWidensItself() = env.app {
        val create = """{"code":"t_delegate","name_en":"Admin Maker","modules":{"users":"w","credentials":"w"},"limits":{"creatable_roles":["ADMIN","TSO"],"assignable_preset_codes":["report_viewer"]},"change_reason":"$reason"}"""
        assertEquals(HttpStatusCode.Created, sendA1(HttpMethod.Post, "/admin/role-presets", superadmin, create).status)
        assertEquals(HttpStatusCode.OK, give("rpda1", "t_delegate").status)
        val da = tokenOf("rpda1")
        val made = sendA1(HttpMethod.Post, "/admin/users", da, userBody("rpnewadm1", "ADMIN"))
        assertEquals(HttpStatusCode.Created, made.status, made.bodyAsText())
        assertEquals("", modulesOf("rpnewadm1"), "a new ADMIN holds nothing until a preset is given")
        val ok = give("rpnewadm1", "report_viewer", da)
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals("daily_tracking:r,leaderboard:r,reports:r", modulesOf("rpnewadm1"))
        // More than it was delegated: another preset, raw modules, limits, its own account, an ADMIN it does not manage.
        val wider = give("rpnewadm1", "user_manager", da)
        assertEquals(HttpStatusCode.Forbidden, wider.status, wider.bodyAsText()); assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", wider.code())
        assertEquals(HttpStatusCode.Forbidden, access("rpnewadm1", """{"modules":{"users":"w"},"change_reason":"$reason"}""", da).status)
        assertEquals(HttpStatusCode.Forbidden, access("rpnewadm1", """{"limits":{"creatable_roles":["TSO"]},"change_reason":"$reason"}""", da).status)
        assertEquals(HttpStatusCode.Forbidden, give("rpda1", "report_viewer", da).status, "nobody changes the own access")
        val other = give("admin1001", "report_viewer", da)
        assertEquals(HttpStatusCode.Forbidden, other.status); assertEquals("ERR_AUTHZ_ROLE_ABOVE_GRANT", other.code())
        assertEquals("daily_tracking:r,leaderboard:r,reports:r", modulesOf("rpnewadm1"))
        // A legacy ADMIN and a User Manager give no preset at all; the Super Admin cannot change its own access either.
        assertEquals(HttpStatusCode.Forbidden, give("rpnewadm1", "report_viewer", legacyAdmin).status)
        assertEquals(HttpStatusCode.Forbidden, give("superadmin1001", "report_viewer").status)
        // Leaving the ADMIN role drops the profile with the grants, audited.
        val id = uid("rpnewadm1")
        val out = sendA1(HttpMethod.Patch, "/admin/users/$id", superadmin, """{"role":"TSO","change_reason":"$reason"}""", ifMatch = env.sql("SELECT version FROM app.app_user WHERE id = $id")!!.toInt())
        assertEquals(HttpStatusCode.OK, out.status, out.bodyAsText())
        assertEquals("0", env.sql("SELECT count(*) FROM app.user_admin_profile WHERE user_id = $id")); assertEquals("", modulesOf("rpnewadm1"))
        assertEquals(1, env.audit("user_admin_profile", id, "drop_on_role_change"))
    }
}
