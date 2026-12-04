package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.FreshDb
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The vendor password import (D-ACCOUNTS-VENDOR-01, owner 2026-12-04: "Keep current ones") on a fresh, migrated database with FAKE users and INVENTED
 * passwords only: what is imported, what is left alone, and that no plain value is anywhere but the input file.
 */
class PasswordImportTest {
    private val hasher = PasswordHasher()
    private val shared = "Zq7xw9Lm2"
    private val quoted = "it's,Pw#1"
    private val short = "x1z"
    private val amo = "Am@1x#2y"
    private val values = listOf(shared, quoted, short, amo, "Whatever12", "Dup1value9", "Dup2value9", "Newer8value")

    private class Env(val fresh: FreshDb, val dir: Path) : AutoCloseable {
        val db get() = fresh.db
        fun sql(s: String) = fresh.dataSource.connection.use { c -> c.createStatement().use { it.execute(s) } }
        fun scalar(s: String): String = fresh.dataSource.connection.use { c -> c.createStatement().use { st -> st.executeQuery(s).use { rs -> rs.next(); rs.getObject(1)?.toString() ?: "null" } } }
        fun file(text: String): Path = Files.createTempFile(dir, "passwords", ".csv").also { Files.writeString(it, text) }
        override fun close() { fresh.close(); dir.toFile().deleteRecursively() }
    }

    private fun env(): Env {
        val e = Env(FreshDb.create(), Files.createTempDirectory("aron-pwi-"))
        e.sql(
            """
            INSERT INTO app.app_user (username, full_name, role, status) VALUES
              ('srvend01', 'Fake SR One', 'SR', 'active'), ('srvend02', 'Fake SR Two', 'SR', 'active'), ('srvend03', 'Fake SR Three', 'SR', 'active'),
              ('srvend04', 'Fake SR Four', 'SR', 'active'), ('srvend05', 'Fake SR Five', 'SR', 'active'), ('srvend06', 'Fake SR Six', 'SR', 'active'),
              ('srvend07', 'Fake SR Seven', 'SR', 'active'), ('amovend1', 'Fake AMO', 'AMO', 'active'), ('tsovend1', 'Fake TSO', 'TSO', 'active'),
              ('srdisab1', 'Fake Disabled SR', 'SR', 'disabled');
            INSERT INTO app.app_user (username, full_name, role, status, password_hash, must_change_password, password_changed_at)
              VALUES ('srhaspw1', 'Fake SR With Password', 'SR', 'active', '${hasher.hash("Already-Set-Pass9")}', false, now());
            """.trimIndent(),
        )
        return e
    }

    private val file = listOf(
        "username,password", "srvend01,$shared", "SRVEND02,\"$quoted\"", "srvend03,$shared", "amovend1,$amo", "srvend04,$short", "tsovend1,Whatever12",
        "srdisab1,Whatever12", "srhaspw1,Whatever12", "srnobody,Whatever12", "srvend05,\$2y\$10\$" + "a".repeat(53), "srvend06,", "srvend07,Dup1value9",
        "srvend07,Dup2value9",
    ).joinToString("\n") + "\n"

    private fun hashOf(e: Env, user: String) = e.scalar("SELECT coalesce(password_hash, '<null>') FROM app.app_user WHERE username = '$user'")
    private fun state(e: Env) = e.scalar("SELECT md5(string_agg(coalesce(password_hash, '') || must_change_password::text, ',' ORDER BY id)) FROM app.app_user")

    @Test
    fun aDryRunCountsAndChangesNothingAndApplyNeedsItsToken() = env().use { e ->
        val f = e.file(file)
        val before = state(e)
        val dry = PasswordImport(e.db).run(PasswordImport.Args(f))
        assertTrue(dry.dryRun)
        assertEquals(13, dry.rows)
        assertEquals(5, dry.eligible)
        assertEquals(0, dry.applied)
        assertEquals(
            mapOf(
                "bad_row" to 0, "duplicate_in_file" to 2, "empty" to 1, "hash_shaped" to 1, "unknown_username" to 1, "role_not_sr_amo" to 1, "disabled" to 1,
                "already_has_password" to 1, "replace_unused" to 0, "changed_meanwhile" to 0,
            ),
            dry.counts,
        )
        assertEquals(before, state(e))
        for (confirm in listOf(null, "0".repeat(64), PasswordImport.token(PasswordImport.sha256(Files.readAllBytes(f)), true))) {
            val ex = assertFailsWith<FirstPasswordBatch.BatchException> { PasswordImport(e.db).run(PasswordImport.Args(f, apply = true, confirm = confirm)) }
            for (v in values) assertFalse(ex.message.orEmpty().contains(v))
        }
        assertEquals(before, state(e))
        assertEquals("0", e.scalar("SELECT count(*) FROM app.audit_log WHERE action = 'password_import.apply'"))
    }

    @Test
    fun todaysPasswordsAreHashedAndWorkAtOnceWithoutAForcedChange() = env().use { e ->
        val f = e.file(file)
        val token = PasswordImport(e.db).run(PasswordImport.Args(f)).token
        val r = PasswordImport(e.db).run(PasswordImport.Args(f, apply = true, confirm = token))
        assertFalse(r.dryRun)
        assertEquals(5, r.applied)
        for ((user, value) in listOf("srvend01" to shared, "srvend02" to quoted, "srvend03" to shared, "amovend1" to amo, "srvend04" to short)) {
            val hash = hashOf(e, user)
            assertTrue(hash.startsWith("\$argon2id\$v=19\$m=19456,t=2,p=1\$"), "the repository's Argon2id parameters")
            assertTrue(hasher.verify(hash, value), "today's password works")
            assertFalse(hasher.verify(hash, value.dropLast(1) + "Q"), "another value does not")
            assertEquals("true", e.scalar("SELECT (NOT must_change_password AND temp_password_expires_at IS NULL AND password_changed_at IS NULL)::text FROM app.app_user WHERE username = '$user'"))
        }
        // Two users with the same password do not share a hash (a salt each).
        assertTrue(hashOf(e, "srvend01") != hashOf(e, "srvend03"))
        // Left alone: another role, a disabled account, an account that has a password, a hash-shaped, an empty and a doubled value.
        for (user in listOf("tsovend1", "srdisab1", "srvend05", "srvend06", "srvend07")) assertEquals("<null>", hashOf(e, user))
        assertTrue(hasher.verify(hashOf(e, "srhaspw1"), "Already-Set-Pass9"))
        // No plain value anywhere: the result, the argument object, the audit rows, any column of the user table.
        val audit = e.scalar("SELECT string_agg(coalesce(before::text, '') || coalesce(after::text, '') || coalesce(reason, ''), ' ') FROM app.audit_log WHERE action = 'password_import.apply'")
        val users = e.scalar("SELECT string_agg(to_jsonb(u)::text, ' ') FROM app.app_user u")
        // (The three-character value is left out of this search: three characters can occur inside a hash by chance.)
        for (v in values.filter { it.length >= 8 }) for (text in listOf(r.toString(), PasswordImport.Args(f, true, token).toString(), audit, users)) assertFalse(text.contains(v), "a plain value was stored or printed")
        assertTrue(audit.replace(" ", "").contains("\"applied\":5"), audit)
        // The same file again: nothing left to do.
        val again = PasswordImport(e.db).run(PasswordImport.Args(f, apply = true, confirm = token))
        assertEquals(0, again.applied)
        assertEquals(6, again.counts.getValue("already_has_password"))
    }

    @Test
    fun aFresherFileReplacesOnlyAnImportedPasswordNobodyChanged() = env().use { e ->
        val first = e.file(file)
        PasswordImport(e.db).run(PasswordImport.Args(first, apply = true, confirm = PasswordImport(e.db).run(PasswordImport.Args(first)).token))
        // srvend03 chose an own password since; srvend04 was reset by an administrator (a temporary password is pending).
        e.sql("UPDATE app.app_user SET password_hash = '${hasher.hash("Own-Choice-77")}', password_changed_at = now() WHERE username = 'srvend03'")
        e.sql("UPDATE app.app_user SET must_change_password = true, temp_password_expires_at = now() + interval '1 day' WHERE username = 'srvend04'")
        val f = e.file("username,password\nsrvend01,Newer8value\nsrvend03,Newer8value\nsrvend04,Newer8value\nsrhaspw1,Newer8value\n")
        // Without the switch nothing is replaced.
        val plain = PasswordImport(e.db).run(PasswordImport.Args(f))
        assertEquals(0, plain.eligible)
        assertEquals(4, plain.counts.getValue("already_has_password"))
        val dry = PasswordImport(e.db).run(PasswordImport.Args(f, replaceUnused = true))
        assertEquals(1, dry.eligible)
        assertEquals(1, dry.counts.getValue("replace_unused"))
        assertEquals(3, dry.counts.getValue("already_has_password"))
        assertTrue(dry.token != plain.token, "the token binds the mode")
        val r = PasswordImport(e.db).run(PasswordImport.Args(f, apply = true, confirm = dry.token, replaceUnused = true))
        assertEquals(1, r.applied)
        assertTrue(hasher.verify(hashOf(e, "srvend01"), "Newer8value"))
        assertTrue(hasher.verify(hashOf(e, "srvend03"), "Own-Choice-77"))
        assertTrue(hasher.verify(hashOf(e, "srvend04"), short))
        assertTrue(hasher.verify(hashOf(e, "srhaspw1"), "Already-Set-Pass9"))
    }

    @Test
    fun aFileOfAnotherShapeIsRefusedWithAFixedText() = env().use { e ->
        for (text in listOf("user,pass\nsrvend01,$shared\n", "", "srvend01,$shared\n")) {
            val ex = assertFailsWith<FirstPasswordBatch.BatchException> { PasswordImport(e.db).run(PasswordImport.Args(e.file(text))) }
            assertFalse(ex.message.orEmpty().contains(shared))
        }
        val odd = PasswordImport(e.db).run(PasswordImport.Args(e.file("username,password\nsrvend01\nsrvend02,\"broken\nSR VEND,$shared\nsrvend03,a,b\n")))
        assertEquals(4, odd.counts.getValue("bad_row"))
        assertEquals(0, odd.eligible)
    }
}
