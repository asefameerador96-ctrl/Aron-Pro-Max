package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jdbi.v3.core.Handle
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
 *
 * The reissue mode (D-REAL-ACCOUNTS-20; `reissue = true`, audit action `user.bootstrap_superadmin.reissue`) is the one explicit way out when that first
 * temporary password was never used and has expired (or its file was lost and the 24 hours have passed): without it the only remedy
 * would be hand-written SQL. It runs under the same lock and SERIALIZABLE transaction and gives a NEW temporary password to exactly
 * one row: the account named by the single `user.bootstrap_superadmin` audit row, and only when that account still has the named
 * username, is active, must change its password, never changed it, has no TOTP enrolled, its temporary password has expired, and no
 * other SUPERADMIN (besides `aron.system`) exists. An administrator who has ever logged in is therefore never touched: a lost password
 * of a working SUPERADMIN is the portal's reset by another SUPERADMIN.
 */
class BootstrapAdmin(
    private val db: Database,
    private val hasher: PasswordHasher = PasswordHasher(),
    private val random: SecureRandom = SecureRandom(),
    private val clock: AronClock = AronClock.SYSTEM,
) {
    data class Args(
        val username: String, val fullName: String, val email: String?, val out: Path?, val dryRun: Boolean = false, val ttlHours: Long = DEFAULT_TTL_HOURS,
        val afterFileWritten: ((List<Path>) -> Unit)? = null, val reissue: Boolean = false,
    ) {
        override fun toString() = "Args(dryRun=$dryRun)"
    }

    /** Counts and the expiry only. */
    data class Result(val dryRun: Boolean, val created: Int, val expiresAt: Instant?, val file: Path?, val reissued: Int = 0)

    fun run(a: Args): Result {
        val username = a.username.trim()
        if (!USERNAME.matches(username)) refuse("the username must be 3 to 40 characters: a lower-case letter first, then lower-case letters, digits, dot, underscore or hyphen")
        if (username == SYSTEM_USER) refuse("that username is reserved")
        val fullName = a.fullName.trim()
        // The reissue mode changes neither the name nor the e-mail address, so it does not read them.
        if (!a.reissue && (fullName.isEmpty() || fullName.length > 120 || fullName.any { it.isISOControl() })) refuse("the full name must be 1 to 120 characters")
        val email = a.email?.trim()?.takeIf { it.isNotEmpty() }
        if (!a.reissue && email != null && (email.length > 120 || !EMAIL.matches(email))) refuse("the e-mail address is not valid")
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
                        if (a.reissue) return@inTransaction reissue(tx, a, username, outFile, plaintext, hash, now, expires) { created = true }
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

    /** The reissue mode: see the class comment. Every condition is read inside the caller's SERIALIZABLE transaction, the row is locked. */
    private fun reissue(tx: Handle, a: Args, username: String, outFile: Path?, plaintext: String?, hash: String?, now: Instant, expires: Instant, fileMade: () -> Unit): Result {
        val first = tx.createQuery("SELECT entity_id FROM app.audit_log WHERE action = :a").bind("a", ACTION).mapTo(String::class.java).list()
        if (first.size != 1) refuse("a reissue needs exactly one earlier bootstrap in the audit log; nothing was changed")
        val id = first.single().toLongOrNull() ?: refuse("a reissue needs exactly one earlier bootstrap in the audit log; nothing was changed")
        val others = tx.createQuery("SELECT count(*) FROM app.app_user WHERE role = 'SUPERADMIN' AND username <> :sys AND id <> :id").bind("sys", SYSTEM_USER).bind("id", id).mapTo(Int::class.java).one()
        if (others > 0) refuse("another SUPERADMIN account exists: that administrator resets the password in the portal; nothing was changed")
        val state = tx.createQuery(
            "SELECT concat_ws('|', (lower(username) = :u)::text, (status = 'active')::text, must_change_password::text, (password_changed_at IS NULL)::text, (NOT mfa_enabled)::text, " +
                "(password_hash IS NOT NULL AND temp_password_expires_at IS NOT NULL AND temp_password_expires_at <= :now)::text) " +
                "FROM app.app_user WHERE id = :id AND role = 'SUPERADMIN' AND username <> :sys FOR UPDATE",
        ).bind("u", username).bind("now", now.odt()).bind("id", id).bind("sys", SYSTEM_USER).mapTo(String::class.java).list()
        if (state.size != 1) refuse("the account of the first bootstrap no longer exists as a SUPERADMIN; nothing was changed")
        val flags = state.single().split('|')
        if (flags[0] != "true") refuse("the username is not the one of the first bootstrap; nothing was changed")
        if (flags[1] != "true") refuse("the first SUPERADMIN is not active; nothing was changed")
        if (flags[2] != "true" || flags[3] != "true" || flags[4] != "true") refuse("the first SUPERADMIN has already logged in and changed the password; a reissue is not possible, nothing was changed")
        if (flags[5] != "true") refuse("the temporary password of the first SUPERADMIN has not expired yet; nothing was changed")
        if (outFile == null || plaintext == null || hash == null) return Result(true, 0, expires, null, reissued = 1)
        val n = tx.createUpdate(
            "UPDATE app.app_user SET password_hash = :h, must_change_password = true, password_changed_at = NULL, temp_password_expires_at = :exp, scope_version = scope_version + 1 " +
                "WHERE id = :id AND role = 'SUPERADMIN' AND status = 'active' AND must_change_password AND password_changed_at IS NULL AND NOT mfa_enabled AND temp_password_expires_at <= :now",
        ).bind("h", hash).bind("exp", expires.odt()).bind("now", now.odt()).bind("id", id).execute()
        if (n != 1) refuse("the first SUPERADMIN changed during the run; nothing was changed")
        AuditLog.write(
            tx, null, "app_user", id.toString(), ACTION_REISSUE, null,
            JsonObject(mapOf("role" to JsonPrimitive(Role.SUPERADMIN.wire), "must_change_password" to JsonPrimitive(true), "temp_password_expires_at" to JsonPrimitive(expires.toString()))),
            "new temporary password for the first SUPERADMIN: the earlier one expired unused", null, via = "job",
        )
        PasswordFile.write(outFile, listOf(username to plaintext))
        fileMade()
        a.afterFileWritten?.invoke(listOf(outFile))
        return Result(false, 0, expires, outFile, reissued = 1)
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
        const val ACTION_REISSUE = "user.bootstrap_superadmin.reissue"
        const val DEFAULT_TTL_HOURS = 24L
        const val SYSTEM_USER = "aron.system"

        /** The advisory lock `aron-bootstrap-admin` (a fixed key, so every process agrees on it). */
        const val LOCK_KEY = 7204190232L
        private val USERNAME = Regex("^[a-z][a-z0-9._-]{2,39}$")
        private val EMAIL = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,24}$")
    }
}
