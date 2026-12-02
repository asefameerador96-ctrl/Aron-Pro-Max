package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import com.aktcl.aron.contract.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom

/**
 * The bulk first-password batch of the cutover (D-OWNER-CREDENTIALS-01/-02, docs/reference/credentials-plan.md, docs/runbooks/cutover.md).
 *
 * For the active SR, AMO and TSO accounts that have NO password yet (`password_hash IS NULL`) it draws one random password per
 * account from the operating system's secure random source, stores ONLY its Argon2id hash with `must_change_password = true`
 * (the bearer guard then answers 403 ERR_AUTH_PASSWORD_CHANGE_REQUIRED on everything except change-password, so the one-time
 * password is dead after the first login), and writes the plaintext list to ONE local file the operator names.
 *
 * What it guarantees (each one is a test in FirstPasswordBatchTest):
 * - the plaintext is nowhere else: not in the database, the audit row (counts only), any log line, the result object or standard
 *   output; the result carries counts only;
 * - the file is created new (never overwritten), owner-only (0600) where the file system has POSIX permissions, outside any git
 *   working tree, and is on disk and flushed BEFORE the transaction commits; if the file cannot be written nothing is committed,
 *   if the commit fails the file is deleted (a list of passwords that are not in force must not survive);
 * - it never touches an account that already has a password, a disabled account, or a role other than SR, AMO and TSO (portal
 *   roles need TOTP enrolment and the 12-character web policy: they have their own admin flow); a second run therefore finds
 *   nothing to do and regenerates nothing (a deliberate reset is the audited admin action `reset_password`);
 * - a dry run reads and counts, writes no file and changes no row.
 *
 * Which database it runs against is decided by [BatchTarget], not by this class.
 */
class FirstPasswordBatch(
    private val db: Database,
    private val hasher: PasswordHasher = PasswordHasher(),
    private val random: SecureRandom = SecureRandom(),
) {
    data class RoleCounts(val role: String, val total: Int, val withPassword: Int, val disabled: Int, val eligible: Int)

    /** Counts only. No username and no password is ever in a result, a message or a log line. */
    data class Report(val dryRun: Boolean, val byRole: List<RoleCounts>, val selected: Int, val written: Int, val skippedChangedMeanwhile: Int, val file: Path?) {
        val eligible: Int get() = byRole.sumOf { it.eligible }
    }

    class BatchException(message: String) : RuntimeException(message)

    private data class Candidate(val id: Long, val username: String, val role: Role)

    /**
     * [roles] must be a subset of SR, AMO, TSO. [pilotOnly] restricts to `pilot = true` accounts (the 5 to 10 users of the pilot).
     * [limit] caps how many accounts one run changes. [outFile] is required unless [dryRun]. [territoryCodes] (a wave) restricts to
     * accounts whose home zone is in one of those territories: an account with no home zone is then left out. An account with no password cannot
     * log in, so issuing wave by wave is the interim wave lever.
     */
    fun run(roles: Set<Role>, pilotOnly: Boolean, limit: Int?, dryRun: Boolean, outFile: Path?, reason: String, territoryCodes: Set<String>? = null): Report {
        if (roles.isEmpty() || !PasswordPolicy.FIELD_ROLES.containsAll(roles)) throw BatchException("roles must be a non-empty subset of SR, AMO, TSO")
        if (limit != null && limit < 1) throw BatchException("limit must be at least 1")
        if (territoryCodes != null && territoryCodes.isEmpty()) throw BatchException("territories must not be empty when given")
        if (!dryRun) {
            requireNotNull(outFile) { "an output file is required unless this is a dry run" }
            OutputFileGuard.check(outFile)
        }
        val (counts, candidates) = db.jdbi.withHandle<Pair<List<RoleCounts>, List<Candidate>>, Exception> { h ->
            val rows = h.createQuery(
                "SELECT u.id, u.username, u.role, u.status, u.password_hash IS NOT NULL AS has_pw FROM app.app_user u " +
                    "LEFT JOIN app.zone z ON z.id = u.home_zone_id LEFT JOIN app.territory t ON t.id = z.territory_id " +
                    "WHERE u.role = ANY(:roles) AND (NOT :pilot OR u.pilot) AND (NOT :byTerritory OR t.code = ANY(:territories)) ORDER BY u.id",
            ).bindArray("roles", String::class.java, roles.map { it.wire }).bind("pilot", pilotOnly)
                .bind("byTerritory", territoryCodes != null).bindArray("territories", String::class.java, territoryCodes?.toList() ?: listOf(""))
                .map { rs, _ -> Row(rs.getLong("id"), rs.getString("username"), Role.entries.first { it.wire == rs.getString("role") }, rs.getString("status"), rs.getBoolean("has_pw")) }.list()
            val byRole = roles.sortedBy { it.ordinal }.map { r ->
                val rr = rows.filter { it.role == r }
                RoleCounts(r.wire, rr.size, rr.count { it.hasPassword }, rr.count { it.status != "active" }, rr.count { it.status == "active" && !it.hasPassword })
            }
            byRole to rows.filter { it.status == "active" && !it.hasPassword }.map { Candidate(it.id, it.username, it.role) }
        }
        val chosen = if (limit != null) candidates.take(limit) else candidates
        if (dryRun) return Report(true, counts, chosen.size, 0, 0, null)
        if (chosen.isEmpty()) return Report(false, counts, 0, 0, 0, null)
        val file = outFile!!

        // Hash first (slow, outside the transaction); the plaintext lives in this local list only until the file is written.
        val issued = chosen.map { c -> val pw = generate(c); Issued(c, pw, hasher.hash(pw)) }
        var created = false
        try {
            val result = db.jdbi.inTransaction<Pair<Int, Int>, Exception> { h ->
                val applied = ArrayList<Issued>()
                for (i in issued) {
                    // Guarded again in SQL: an account that got a password (or was disabled) since the read is left alone.
                    val n = h.createUpdate(
                        "UPDATE app.app_user SET password_hash = :h, must_change_password = true, password_changed_at = NULL WHERE id = :id AND password_hash IS NULL AND status = 'active'",
                    ).bind("h", i.hash).bind("id", i.candidate.id).execute()
                    if (n == 1) applied += i
                }
                AuditLog.write(
                    h, null, "user_batch", "first_passwords", "first_passwords.issue", null,
                    JsonObject(mapOf("issued" to JsonPrimitive(applied.size), "roles" to JsonPrimitive(roles.joinToString(",") { it.wire }), "pilot_only" to JsonPrimitive(pilotOnly))),
                    reason, null, via = "job",
                )
                PasswordFile.write(file, applied.map { it.candidate.username to it.plaintext })
                created = true
                applied.size to (issued.size - applied.size)
            }
            return Report(false, counts, chosen.size, result.first, result.second, file)
        } catch (e: Throwable) {
            if (created) runCatching { Files.deleteIfExists(file) }
            throw e
        }
    }

    private data class Row(val id: Long, val username: String, val role: Role, val status: String, val hasPassword: Boolean)
    private class Issued(val candidate: Candidate, val plaintext: String, val hash: String) {
        override fun toString() = "Issued(user=${candidate.id})"
    }

    /** 10 characters without look-alikes (no 0 O 1 l I), at least one upper-case, lower-case and digit, accepted by the field-role policy. */
    private fun generate(c: Candidate): String {
        while (true) {
            val chars = CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] }
            val s = String(chars)
            if (s.any { it.isUpperCase() } && s.any { it.isLowerCase() } && s.any { it.isDigit() } &&
                PasswordPolicy.violations(s, c.role, c.username, minLen = 8).isEmpty()
            ) return s
        }
    }

    companion object {
        const val LENGTH = 10
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
    }
}

/** Where the plaintext may be written: a new file in an existing directory outside every git working tree. */
object OutputFileGuard {
    fun check(file: Path) {
        val abs = file.toAbsolutePath().normalize()
        val parent = abs.parent ?: throw FirstPasswordBatch.BatchException("the output file needs a directory")
        if (!Files.isDirectory(parent)) throw FirstPasswordBatch.BatchException("the output directory does not exist")
        if (Files.exists(abs)) throw FirstPasswordBatch.BatchException("the output file already exists; it is never overwritten")
        var d: Path? = parent.toRealPath()
        while (d != null) {
            if (Files.exists(d.resolve(".git"))) throw FirstPasswordBatch.BatchException("the output file must be outside any git working tree (the repository is public)")
            d = d.parent
        }
    }
}

/** The one place the plaintext is written: CSV `username,password`, created new, owner-only, flushed to disk. */
object PasswordFile {
    fun write(file: Path, rows: List<Pair<String, String>>) {
        val abs = file.toAbsolutePath().normalize()
        try {
            try {
                Files.createFile(abs, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } catch (e: UnsupportedOperationException) {
                Files.createFile(abs) // no POSIX permissions on this file system
            }
        } catch (e: FileAlreadyExistsException) {
            throw FirstPasswordBatch.BatchException("the output file already exists; it is never overwritten")
        }
        try {
            FileChannel.open(abs, StandardOpenOption.WRITE).use { ch ->
                val sb = StringBuilder("username,password\n")
                rows.forEach { (u, p) -> sb.append(u).append(',').append(p).append('\n') }
                val bytes = sb.toString().toByteArray(StandardCharsets.UTF_8)
                val buf = ByteBuffer.wrap(bytes)
                while (buf.hasRemaining()) ch.write(buf)
                ch.force(true)
                java.util.Arrays.fill(bytes, 0)
            }
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(abs) } // a half-written list is never left behind
            throw e
        }
    }
}

/**
 * The target guard of the batch: it can run against ONE environment, named twice on the command line and checked against the
 * process environment, and nothing else. There is no default and no fallback.
 *
 * - `--env <dev|prod>` must equal `ARON_ENV`, and `ARON_ENV` must be set (the server's own default of "dev" is not accepted);
 * - `--db-host <host>` must equal the host of `ARON_DB_URL`, and `ARON_DB_URL` must be set (no localhost fallback);
 * - `prod` additionally needs `--allow-prod`.
 *
 * Credentials for the database come from ARON_DB_USER and ARON_DB_PASSWORD in the environment, never from the command line.
 */
object BatchTarget {
    data class Target(val env: String, val dbUrl: String, val dbHost: String)

    fun resolve(namedEnv: String?, namedHost: String?, allowProd: Boolean, processEnv: Map<String, String>): Target {
        fun fail(msg: String): Nothing = throw FirstPasswordBatch.BatchException(msg)
        val env = namedEnv?.trim()?.lowercase().orEmpty()
        if (env.isEmpty()) fail("--env <dev|prod> is required: this tool runs only against an environment named on the command line")
        if (env !in setOf("dev", "prod")) fail("--env must be dev or prod")
        val host = namedHost?.trim()?.lowercase().orEmpty()
        if (host.isEmpty()) fail("--db-host <host> is required: name the database server this run is allowed to change")
        val processEnvName = processEnv["ARON_ENV"]?.trim()?.lowercase().orEmpty()
        if (processEnvName.isEmpty()) fail("ARON_ENV is not set in the process environment (no default is assumed)")
        if (processEnvName != env) fail("--env $env does not match the process environment ARON_ENV=$processEnvName; nothing was changed")
        val url = processEnv["ARON_DB_URL"]?.trim().orEmpty()
        if (url.isEmpty()) fail("ARON_DB_URL is not set in the process environment (no default is assumed)")
        val urlHost = hostOf(url) ?: fail("ARON_DB_URL is not a jdbc:postgresql URL")
        if (urlHost != host) fail("--db-host $host does not match the host of ARON_DB_URL; nothing was changed")
        if (env == "prod" && !allowProd) fail("prod needs --allow-prod")
        return Target(env, url, urlHost)
    }

    private val shape = Regex("^jdbc:postgresql://(?:[^/@]*@)?(\\[[^]]+]|[^/:?]+)(?::\\d+)?(?:/|\\?|$)", RegexOption.IGNORE_CASE)
    fun hostOf(url: String): String? = shape.find(url.trim())?.groupValues?.get(1)?.lowercase()
}
