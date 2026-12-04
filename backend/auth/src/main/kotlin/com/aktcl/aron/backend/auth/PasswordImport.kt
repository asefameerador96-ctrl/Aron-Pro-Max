package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * The import of the passwords the SR and AMO users have TODAY (owner, 2026-12-04: "Keep current ones"; D-ACCOUNTS-VENDOR-01). The vendor table stores them
 * in clear text; the laptop tool `tools/data/build_vendor_inputs.py --with-passwords` writes them to `passwords.csv`, the owner uploads that one file to the
 * private input container, and this command, inside the network, is the only reader.
 *
 * What it guarantees (PasswordImportTest):
 * - every value is hashed with the repository's [PasswordHasher] (Argon2id) BEFORE it reaches the database: no statement ever carries a plain value;
 * - a plain value is nowhere else: not in the result (counts only), not in the audit rows (counts only), not in an exception (fixed texts), not in a log line,
 *   not in any file (this command writes none);
 * - only an ACTIVE SR or AMO is touched, and only one with no password yet. With [Args.replaceUnused] also one whose password is still an imported one that
 *   nobody changed (no forced change pending, never changed, no temporary-password expiry): that is how a fresher vendor extract is applied before go-live;
 * - the account can sign in at once with today's password: `must_change_password` false, no temporary-password expiry, `password_changed_at` null (so the
 *   24-hour minimum age does not block the user's first own change). The password policy is NOT applied to an imported value (some are shorter than 8); it
 *   applies as always when the user changes the password;
 * - a value that looks like a hash (bcrypt, Argon2, 32/40/64 hex digits) is never imported as a password: it is counted `hash_shaped`;
 * - dry run by default; apply needs the confirm token of the dry run (the file and the mode, hashed). Accounts are written in chunks of [CHUNK], each chunk
 *   one transaction with its own audit row, and the row is guarded again in SQL, so a re-run after an interruption only does what is left.
 */
class PasswordImport(private val db: Database, private val hasher: PasswordHasher = PasswordHasher()) {
    class Args(val file: Path, val apply: Boolean = false, val confirm: String? = null, val replaceUnused: Boolean = false) {
        override fun toString() = "Args(apply=$apply, replaceUnused=$replaceUnused)"
    }

    /** Counts and the confirm token only. [counts] keys are fixed words of ours. */
    data class Result(val dryRun: Boolean, val token: String, val rows: Int, val eligible: Int, val applied: Int, val counts: Map<String, Int>)

    private class Entry(val username: String, val password: String) {
        override fun toString() = "Entry"
    }

    private class Account(val id: Long, val role: String, val active: Boolean, val hasPassword: Boolean, val importedUnchanged: Boolean)

    fun run(a: Args): Result {
        if (!Files.isRegularFile(a.file)) fail("the passwords file is missing")
        if (Files.size(a.file) > MAX_BYTES) fail("the passwords file is too large")
        val bytes = Files.readAllBytes(a.file)
        val token = token(sha256(bytes), a.replaceUnused)
        val counts = LinkedHashMap<String, Int>()
        fun count(k: String, n: Int = 1) { counts[k] = (counts[k] ?: 0) + n }
        for (k in COUNT_KEYS) counts[k] = 0

        val lines = String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF").split('\n').map { it.removeSuffix("\r") }
        if (lines.isEmpty() || lines[0].trim().lowercase() != "username,password") fail("the passwords file has another header")
        val body = lines.drop(1).filter { it.isNotEmpty() }
        if (body.size > MAX_ROWS) fail("the passwords file has too many rows")
        val entries = LinkedHashMap<String, Entry?>()
        for (line in body) {
            val cells = cells(line)
            if (cells == null || cells.size != 2) { count("bad_row"); continue }
            val username = cells[0].trim().lowercase()
            val value = cells[1]
            when {
                !USERNAME.matches(username) -> count("bad_row")
                // A username that is in the file twice gets neither value: both rows are counted.
                username in entries -> { count("duplicate_in_file", if (entries[username] != null) 2 else 1); entries[username] = null }
                value.isEmpty() -> { count("empty"); entries[username] = null }
                HASH_SHAPED.matches(value) -> { count("hash_shaped"); entries[username] = null }
                value.length > MAX_VALUE || value.any { it.code < 32 || it.code == 127 } -> { count("bad_row"); entries[username] = null }
                else -> entries[username] = Entry(username, value)
            }
        }
        val usable = entries.values.filterNotNull()
        val accounts = HashMap<String, Account>()
        for (part in usable.map { it.username }.chunked(1000)) {
            db.jdbi.useHandle<Exception> { h ->
                h.createQuery(
                    "SELECT id, lower(username) AS u, role, status = 'active' AS active, password_hash IS NOT NULL AS has_pw, " +
                        "(password_hash IS NOT NULL AND NOT must_change_password AND password_changed_at IS NULL AND temp_password_expires_at IS NULL) AS imported " +
                        "FROM app.app_user WHERE lower(username) = ANY(:n)",
                ).bindArray("n", String::class.java, part).map { rs, _ ->
                    rs.getString("u") to Account(rs.getLong("id"), rs.getString("role"), rs.getBoolean("active"), rs.getBoolean("has_pw"), rs.getBoolean("imported"))
                }.list().forEach { (u, acc) -> accounts[u] = acc }
            }
        }
        val eligible = ArrayList<Pair<Account, Entry>>()
        for (e in usable) {
            val acc = accounts[e.username]
            when {
                acc == null -> count("unknown_username")
                acc.role != "SR" && acc.role != "AMO" -> count("role_not_sr_amo")
                !acc.active -> count("disabled")
                !acc.hasPassword -> eligible += acc to e
                a.replaceUnused && acc.importedUnchanged -> { count("replace_unused"); eligible += acc to e }
                else -> count("already_has_password")
            }
        }
        val rows = body.size
        if (!a.apply) return Result(true, token, rows, eligible.size, 0, counts)
        if (a.confirm?.trim()?.lowercase() != token) fail("the confirm token does not match the dry run of this file and mode")

        var applied = 0
        for (chunk in eligible.chunked(CHUNK)) {
            // Hashed before the transaction opens: Argon2 takes its time, and no plain value is ever inside a statement.
            val hashed = chunk.map { (acc, e) -> acc.id to hasher.hash(e.password) }
            applied += db.jdbi.inTransaction<Int, Exception> { h ->
                var n = 0
                for ((id, hash) in hashed) {
                    n += h.createUpdate(
                        "UPDATE app.app_user SET password_hash = :h, must_change_password = false, temp_password_expires_at = NULL, password_changed_at = NULL " +
                            "WHERE id = :id AND status = 'active' AND role IN ('SR', 'AMO') AND (password_hash IS NULL OR " +
                            "(:replace AND NOT must_change_password AND password_changed_at IS NULL AND temp_password_expires_at IS NULL))",
                    ).bind("h", hash).bind("id", id).bind("replace", a.replaceUnused).execute()
                }
                AuditLog.write(
                    h, null, "user_batch", "password_import", "password_import.apply", null,
                    JsonObject(mapOf("applied" to JsonPrimitive(n), "chunk" to JsonPrimitive(hashed.size), "replace_unused" to JsonPrimitive(a.replaceUnused), "file_token" to JsonPrimitive(token))),
                    "vendor password import, owner 2026-12-04: keep current ones (ops run)", null, via = "job",
                )
                n
            }
        }
        count("changed_meanwhile", eligible.size - applied)
        return Result(false, token, rows, eligible.size, applied, counts)
    }

    private fun fail(message: String): Nothing = throw FirstPasswordBatch.BatchException(message)

    companion object {
        const val CHUNK = 200
        const val MAX_ROWS = 20_000
        const val MAX_BYTES = 4L * 1024 * 1024
        private const val MAX_VALUE = 100
        private val USERNAME = Regex("^[a-z][a-z0-9._-]{2,39}$")
        private val HASH_SHAPED = Regex("^(\\\$2[aby]\\\$\\d\\d\\\$.{53}|\\\$argon2.*|[0-9a-fA-F]{32}|[0-9a-fA-F]{40}|[0-9a-fA-F]{64})\$")
        val COUNT_KEYS = listOf(
            "bad_row", "duplicate_in_file", "empty", "hash_shaped", "unknown_username", "role_not_sr_amo", "disabled", "already_has_password", "replace_unused", "changed_meanwhile",
        )

        /** The confirm token: the mode and the hash of the file, hashed once more. */
        fun token(fileSha256: String, replaceUnused: Boolean): String =
            sha256("aron-password-import-v1|${if (replaceUnused) "replace-unused" else "first"}|$fileSha256".toByteArray(StandardCharsets.UTF_8))

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Cells of one CSV line; `"` quotes a cell and `""` is a quote inside it. Null when the quoting is broken. Nothing is trimmed. */
        internal fun cells(line: String): List<String>? {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var quoted = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    c == ',' && !quoted -> { out += sb.toString(); sb.setLength(0) }
                    else -> sb.append(c)
                }
                i++
            }
            if (quoted) return null
            out += sb.toString()
            return out
        }
    }
}
