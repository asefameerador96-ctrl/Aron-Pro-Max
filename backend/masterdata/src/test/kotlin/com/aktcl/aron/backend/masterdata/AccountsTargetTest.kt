package com.aktcl.aron.backend.masterdata

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The target guard of the real-account tools (D-REAL-ACCOUNTS-02): pure, no database. Hosts and URLs below are invented. */
class AccountsTargetTest {
    private val prod = mapOf("ARON_ENV" to "prod", "ARON_DB_URL" to "jdbc:postgresql://final-pg.example:5432/aron?sslmode=require")
    private val dev = mapOf("ARON_ENV" to "dev", "ARON_DB_URL" to "jdbc:postgresql://dev-pg.example:5432/aron")

    private fun refused(env: String?, host: String?, allowProd: Boolean, synthetic: Boolean, process: Map<String, String>) =
        assertFailsWith<AccountsException> { AccountsTarget.resolve(env, host, allowProd, synthetic, process) }

    @Test
    fun theTargetIsNamedTwiceAndMatchesTheProcessEnvironment() {
        val ok = AccountsTarget.resolve("PROD", "FINAL-PG.example", true, false, prod)
        assertEquals("prod", ok.env)
        assertEquals("final-pg.example", ok.dbHost)
        assertFalse(ok.synthetic)
        refused(null, "final-pg.example", true, false, prod)                      // no --env
        refused("prod", null, true, false, prod)                                  // no --db-host
        refused("staging", "final-pg.example", true, false, prod)                 // not an environment of this system
        refused("prod", "final-pg.example", false, false, prod)                   // prod without --allow-prod
        refused("prod", "another-host", true, false, prod)                        // another database server
        refused("dev", "final-pg.example", true, true, prod)                      // --env dev against a prod process
        refused("prod", "final-pg.example", true, false, prod - "ARON_ENV")       // the server's default "dev" is not assumed
        refused("prod", "final-pg.example", true, false, prod - "ARON_DB_URL")    // no localhost fallback
        refused("prod", "localhost", true, false, prod + ("ARON_DB_URL" to "jdbc:mysql://localhost/aron"))
    }

    @Test
    fun devNeedsTheSyntheticRehearsalFlagAndProdRefusesIt() {
        refused("dev", "dev-pg.example", false, false, dev)
        assertTrue(AccountsTarget.resolve("dev", "dev-pg.example", false, true, dev).synthetic)
        refused("prod", "final-pg.example", true, true, prod)
    }

    @Test
    fun itNeverRunsInCi() {
        refused("prod", "final-pg.example", true, false, prod + ("GITHUB_ACTIONS" to "true"))
        refused("dev", "dev-pg.example", false, true, dev + ("GITHUB_ACTIONS" to "true"))
    }

    @Test
    fun aRefusalAndTheTargetTextNeverCarryTheUrl() {
        val withSecret = prod + ("ARON_DB_URL" to "jdbc:postgresql://final-pg.example:5432/aron?user=marker_user&password=marker_secret")
        val t = AccountsTarget.resolve("prod", "final-pg.example", true, false, withSecret)
        assertFalse("marker_secret" in t.toString())
        assertFalse("marker_user" in t.toString())
        val e = refused("prod", "other-host", true, false, withSecret)
        assertFalse("marker_secret" in e.message.orEmpty())
        assertNull(e.cause)
    }

    @Test
    fun theHostIsReadFromAJdbcUrl() {
        assertEquals("h.example", AccountsTarget.hostOf("jdbc:postgresql://h.example/aron"))
        assertEquals("h.example", AccountsTarget.hostOf("jdbc:postgresql://user:pw@h.example:6432/aron?sslmode=require"))
        assertNull(AccountsTarget.hostOf("postgres://h.example/aron"))
    }

    @Test
    fun aPathInsideAGitWorkingTreeIsRecognised() {
        val dir = Files.createTempDirectory("aron-acct-")
        try {
            val sub = Files.createDirectories(dir.resolve("clone/sub"))
            Files.createDirectory(dir.resolve("clone/.git"))
            assertTrue(AccountsTarget.insideGitTree(sub.resolve("file.csv")))
            assertTrue(AccountsTarget.insideGitTree(sub.resolve("missing/dir/file.csv")))
            val plain = Files.createDirectories(dir.resolve("plain"))
            assertFalse(AccountsTarget.insideGitTree(plain.resolve("file.csv")))
        } finally { dir.toFile().deleteRecursively() }
    }
}
