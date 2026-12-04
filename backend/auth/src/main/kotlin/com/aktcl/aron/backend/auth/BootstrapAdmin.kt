package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.transaction.TransactionIsolationLevel
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Instant

/**
 * Creates the FIRST SUPERADMIN of an environment (D-REAL-ACCOUNTS-06, docs/reference/real-accounts.md). Every later account is made by
 * that person in the portal, or by the roster load, so this runs once per environment and then refuses for ever.
 *
 * What it does, in one SERIALIZABLE transaction under a session advisory lock (two operators cannot both win):
 * - refuses when ANY SUPERADMIN row other than the built-in `aron.system` exists, whatever its status (a disabled one too: an old
 *   administrator must be re-enabled or replaced by a living SUPERADMIN, not silently replaced from a command line), when the audit log
 *   already holds a `user.bootstrap_superadmin` row (the first one was deleted or renamed: that is a matter for the owner, not a
 *   retry), or when the username is taken;
 * - inserts the account active, `must_change_password = true`, `mfa_enabled = false` (the web login then forces the password change and
 *   the TOTP enrolment before anything else works) with a 16-character random password whose Argon2id hash only is stored, and a
 *   `temp_password_expires_at` of `ttlHours` hours (`cfg.auth.temp_password_ttl_h`, 24 by default);
 * - writes one audit row `user.bootstrap_superadmin` (no name, no e-mail, no password);
 * - writes the plaintext to ONE new owner-only file (`username,password`) before the commit; the optional `afterFileWritten` hook (the
 *   in-VNet runner uploads the file there) also runs before the commit. If the file or the hook fails nothing is committed and the
 *   file is deleted.
 *
 * The result carries counts and the expiry only. A dry run does every check and changes nothing.
 */
class BootstrapAdmin(
    private val db: Database,
    private val hasher: PasswordHasher = PasswordHasher(),
    private val random: SecureRandom = SecureRandom(),
    private val clock: AronClock = AronClock.SYSTEM,
) {
    data class Args(
        val username: String, val fullName: String, val email: String?, val out: Path?, val dryRun: Boolean = false, val ttlHours: Long = DEFAULT_TTL_HOURS,
        val afterFileWritten: ((List<Path>) -> Unit)? = null,
    ) {
        override fun toString() = "Args(dryRun=$dryRun)"
    }

    /** Counts and the expiry only. */
    data class Result(val dryRun: Boolean, val created: Int, val expiresAt: Instant?, val file: Path?)

    fun run(a: Args): Result {
        val username = a.username.trim()
        if (!USERNAME.matches(username)) refuse("the username must be 3 to 40 characters: a lower-case letter first, then lower-case letters, digits, dot, underscore or hyphen")
        if (username == SYSTEM_USER) refuse("that username is reserved")
        val fullName = a.fullName.trim()
        if (fullName.isEmpty() || fullName.length > 120 || fullName.any { it.isISOControl() }) refuse("the full name must be 1 to 120 characters")
        val email = a.email?.trim()?.takeIf { it.isNotEmpty() }
        if (email != null && (email.length > 120 || !EMAIL.matches(email))) refuse("the e-mail address is not valid")
        if (a.ttlHours !in 1..720) refuse("the lifetime of the temporary password must be between 1 and 720 hours")
        val outFile: Path? = if (a.dryRun) null else (a.out ?: refuse("--out <file> is required unless this is a dry run"))
        if (outFile != null) OutputFileGuard.check(outFile)

        val now = clock.now()
        val expires = now.plusSeconds(a.ttlHours * 3600)
        // Hashed outside the transaction (slow); on a dry run nothing is generated.
        val plaintext: String? = if (a.dryRun) null else generate(username)
        val hash: String? = plaintext?.let { hasher.hash(it) }
        var created = false
        try {
            return db.jdbi.withHandle<Result, Exception> { h ->
                h.createQuery("SELECT 1 FROM (SELECT pg_advisory_lock(:k)) x").bind("k", LOCK_KEY).mapTo(Int::class.java).list()
                try {
                    h.inTransaction<Result, Exception>(TransactionIsolationLevel.SERIALIZABLE) { tx ->
                        tx.execute("SET LOCAL idle_in_transaction_session_timeout = 0") // the file and its upload happen before the commit
                        val admins = tx.createQuery("SELECT count(*) FROM app.app_user WHERE role = 'SUPERADMIN' AND username <> :sys").bind("sys", SYSTEM_USER).mapTo(Int::class.java).one()
                        if (admins > 0) refuse("a SUPERADMIN account already exists (whatever its status): the first administrator is created once; later ones are made in the portal")
                        val earlier = tx.createQuery("SELECT count(*) FROM app.audit_log WHERE action = :a").bind("a", ACTION).mapTo(Int::class.java).one()
                        if (earlier > 0) refuse("the audit log shows that the first SUPERADMIN was already created here once; this is not repeated from the command line")
                        val taken = tx.createQuery("SELECT count(*) FROM app.app_user WHERE lower(username) = :u").bind("u", username).mapTo(Int::class.java).one()
                        if (taken > 0) refuse("that username is taken")
                        if (outFile == null || plaintext == null || hash == null) {
                            Result(true, 1, expires, null)
                        } else {
                            val id = tx.createQuery(
                                "INSERT INTO app.app_user (username, full_name, role, email, status, password_hash, must_change_password, mfa_enabled, temp_password_expires_at) " +
                                    "VALUES (:u, :n, 'SUPERADMIN', :e, 'active', :h, true, false, :exp) RETURNING id",
                            ).bind("u", username).bind("n", fullName).bind("e", email).bind("h", hash).bind("exp", expires.odt()).mapTo(Long::class.java).one()
                            AuditLog.write(
                                tx, null, "app_user", id.toString(), ACTION, null,
                                JsonObject(
                                    mapOf("role" to JsonPrimitive(Role.SUPERADMIN.wire), "must_change_password" to JsonPrimitive(true), "temp_password_expires_at" to JsonPrimitive(expires.toString())),
                                ),
                                "first SUPERADMIN of this environment", null, via = "job",
                            )
                            PasswordFile.write(outFile, listOf(username to plaintext))
                            created = true
                            a.afterFileWritten?.invoke(listOf(outFile))
                            Result(false, 1, expires, outFile)
                        }
                    }
                } finally {
                    runCatching { h.createQuery("SELECT pg_advisory_unlock(:k)").bind("k", LOCK_KEY).mapTo(Boolean::class.java).list() }
                }
            }
        } catch (e: Throwable) {
            if (created && outFile != null) runCatching { Files.deleteIfExists(outFile) }
            throw e
        }
    }

    private fun refuse(msg: String): Nothing = throw FirstPasswordBatch.BatchException(msg)

    private fun generate(username: String): String {
        while (true) {
            val s = String(CharArray(LENGTH) { FirstPasswordBatch.ALPHABET[random.nextInt(FirstPasswordBatch.ALPHABET.length)] })
            if (s.any { it.isUpperCase() } && s.any { it.isLowerCase() } && s.any { it.isDigit() } && PasswordPolicy.violations(s, Role.SUPERADMIN, username, minLen = 12).isEmpty()) return s
        }
    }

    companion object {
        const val LENGTH = 16
        const val ACTION = "user.bootstrap_superadmin"
        const val DEFAULT_TTL_HOURS = 24L
        const val SYSTEM_USER = "aron.system"

        /** The advisory lock `aron-bootstrap-admin` (a fixed key, so every process agrees on it). */
        const val LOCK_KEY = 7204190232L
        private val USERNAME = Regex("^[a-z][a-z0-9._-]{2,39}$")
        private val EMAIL = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,24}$")
    }
}
