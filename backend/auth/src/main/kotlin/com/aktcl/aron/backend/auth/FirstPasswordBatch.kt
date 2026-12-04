package com.aktcl.aron.backend.auth

import com.aktcl.aron.backend.platform.AronClock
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The bulk first-password batch of the cutover (D-OWNER-CREDENTIALS-01/-02, D-REAL-ACCOUNTS-08, docs/reference/credentials-plan.md,
 * docs/reference/real-accounts.md, docs/runbooks/cutover.md).
 *
 * For the active accounts of the named roles that have NO password yet (`password_hash IS NULL`) it draws one random password per
 * account from the operating system's secure random source, stores ONLY its Argon2id hash with `must_change_password = true`
 * (the bearer guard then answers 403 ERR_AUTH_PASSWORD_CHANGE_REQUIRED on everything except change-password, so the one-time
 * password is dead after the first login) and a `temp_password_expires_at` (V0353: the login refuses it after that time), and writes
 * the plaintext to local files the operator names.
 *
 * Roles (D-REAL-ACCOUNTS-08): every role except SUPERADMIN and TOP. SR, AMO and TSO get 10 characters (typed on a phone), every other
 * role 14 (the web policy asks for 12). The first SUPERADMIN is made by [BootstrapAdmin]; later ones by the audited admin action.
 *
 * What it guarantees (each one is a test in FirstPasswordBatchTest):
 * - the plaintext is nowhere else: not in the database, the audit row (counts only), any log line, the result object or standard
 *   output; the result carries counts only;
 * - every file is created new (never overwritten), owner-only (0600) where the file system has POSIX permissions, outside any git
 *   working tree, and is on disk and flushed BEFORE the transaction commits; the optional `afterFilesWritten` hook (the in-VNet
 *   runner uploads the files there) also runs before the commit. If a file cannot be written or the hook fails nothing is committed
 *   and the files are deleted; if the commit fails the files are deleted (a list of passwords that are not in force must not survive);
 * - it never touches an account that already has a password or a disabled account; a second run therefore finds nothing to do and
 *   regenerates nothing (a deliberate reset is the audited admin action `reset_password`). The one exception is the explicit
 *   reissue mode: it takes ONLY accounts whose temporary password was never changed and has expired, which nobody can use any more;
 * - a dry run reads and counts, writes no file and changes no row, and names the confirm token an apply through [issue] must repeat.
 *
 * Which database it runs against is decided by the caller's target guard, not by this class.
 */
class FirstPasswordBatch(
    private val db: Database,
    private val hasher: PasswordHasher = PasswordHasher(),
    private val random: SecureRandom = SecureRandom(),
    private val clock: AronClock = AronClock.SYSTEM,
) {
    data class RoleCounts(val role: String, val total: Int, val withPassword: Int, val disabled: Int, val eligible: Int)

    /** Counts, paths and a hash only. No username and no password is ever in a result, a message or a log line. */
    data class Report(
        val dryRun: Boolean, val byRole: List<RoleCounts>, val selected: Int, val written: Int, val skippedChangedMeanwhile: Int, val file: Path?,
        val files: List<Path> = emptyList(), val confirmToken: String? = null, val expiresAt: Instant? = null,
    ) {
        val eligible: Int get() = byRole.sumOf { it.eligible }
    }

    class BatchException(message: String) : RuntimeException(message)

    /** How the plaintext is cut into files under the output directory: one file, one per role, or one per role and territory. */
    enum class Split { NONE, ROLE, TERRITORY }

    /**
     * One run through the directory interface. [outDir] must exist, be empty and lie outside every git working tree; it is required unless
     * [dryRun]. [confirm] is the token a dry run with the same request printed: an apply without it, or after the eligible set changed, is
     * refused. [reissueExpired] switches to the reissue mode described on the class. [afterFilesWritten] runs inside the transaction, after
     * the files are on disk and before the commit.
     */
    data class Request(
        val roles: Set<Role>, val dryRun: Boolean, val outDir: Path? = null, val split: Split = Split.ROLE, val ttlDays: Int = DEFAULT_TTL_DAYS,
        val pilotOnly: Boolean = false, val limit: Int? = null, val territoryCodes: Set<String>? = null, val reissueExpired: Boolean = false,
        val confirm: String? = null, val reason: String = "first-password batch", val afterFilesWritten: ((List<Path>) -> Unit)? = null,
    )

    private data class Candidate(val id: Long, val username: String, val role: Role, val zoneCode: String, val territoryCode: String)

    /**
     * The single-file interface (`--out`), kept for the runbooks that use it: one file `username,password`, no confirm token.
     * [roles] is any set without SUPERADMIN and TOP. [pilotOnly] restricts to `pilot = true` accounts. [limit] caps how many accounts one run
     * changes. [outFile] is required unless [dryRun]. [territoryCodes] (a wave) restricts to accounts whose territory (the territory of the home
     * zone, or else the one open territory scope, which is how a TSO is placed) is one of those: an account with no territory is then left
     * out. An account with no password cannot log in, so issuing wave by wave is the interim wave lever.
     */
    fun run(roles: Set<Role>, pilotOnly: Boolean, limit: Int?, dryRun: Boolean, outFile: Path?, reason: String, territoryCodes: Set<String>? = null): Report {
        val req = Request(roles = roles, dryRun = dryRun, split = Split.NONE, pilotOnly = pilotOnly, limit = limit, territoryCodes = territoryCodes, reason = reason)
        validate(req)
        if (!dryRun) {
            requireNotNull(outFile) { "an output file is required unless this is a dry run" }
            OutputFileGuard.check(outFile)
        }
        return execute(req, outFile, requireConfirm = false)
    }

    /** The directory interface: see [Request]. */
    fun issue(req: Request): Report {
        validate(req)
        if (req.ttlDays !in 1..MAX_TTL_DAYS) throw BatchException("ttl-days must be between 1 and $MAX_TTL_DAYS")
        if (!req.dryRun) {
            val dir = req.outDir ?: throw BatchException("an output directory is required unless this is a dry run")
            OutputFileGuard.checkDir(dir)
        }
        return execute(req, null, requireConfirm = true)
    }

    private fun validate(req: Request) {
        if (req.roles.isEmpty() || req.roles.any { it in EXCLUDED_ROLES }) throw BatchException("roles must be a non-empty set without SUPERADMIN and TOP")
        if (req.limit != null && req.limit < 1) throw BatchException("limit must be at least 1")
        if (req.territoryCodes != null && req.territoryCodes.isEmpty()) throw BatchException("territories must not be empty when given")
    }

    private fun execute(req: Request, legacyFile: Path?, requireConfirm: Boolean): Report {
        val now = clock.now()
        val today = LocalDate.ofInstant(now, DHAKA)
        val roles = req.roles
        val (counts, candidates) = db.jdbi.withHandle<Pair<List<RoleCounts>, List<Candidate>>, Exception> { h ->
            val rows = h.createQuery(
                "SELECT * FROM (SELECT u.id, u.username, u.role, u.status, u.password_hash IS NOT NULL AS has_pw, u.must_change_password AS must_change, " +
                    "u.password_changed_at IS NULL AS never_changed, (u.temp_password_expires_at IS NOT NULL AND u.temp_password_expires_at <= :now) AS expired, z.code AS zone_code, " +
                    "COALESCE(t.code, (SELECT min(st.code) FROM app.user_scope s JOIN app.territory st ON st.id = s.node_id WHERE s.user_id = u.id AND s.node_type = 'territory' " +
                    "AND s.valid_from <= :today AND (s.valid_to IS NULL OR s.valid_to > :today) HAVING count(*) = 1)) AS territory_code " +
                    "FROM app.app_user u LEFT JOIN app.zone z ON z.id = u.home_zone_id LEFT JOIN app.territory t ON t.id = z.territory_id " +
                    "WHERE u.role = ANY(:roles) AND (NOT :pilot OR u.pilot)) x WHERE (NOT :byTerritory OR x.territory_code = ANY(:territories)) ORDER BY x.id",
            ).bindArray("roles", String::class.java, roles.map { it.wire }).bind("pilot", req.pilotOnly).bind("now", now.odt()).bind("today", today)
                .bind("byTerritory", req.territoryCodes != null).bindArray("territories", String::class.java, req.territoryCodes?.toList() ?: listOf(""))
                .map { rs, _ ->
                    val active = rs.getString("status") == "active"
                    val hasPw = rs.getBoolean("has_pw")
                    val eligible = if (req.reissueExpired) active && hasPw && rs.getBoolean("must_change") && rs.getBoolean("never_changed") && rs.getBoolean("expired") else active && !hasPw
                    Row(
                        rs.getLong("id"), rs.getString("username"), Role.entries.first { it.wire == rs.getString("role") }, active, hasPw, eligible,
                        safeCode(rs.getString("zone_code")), safeCode(rs.getString("territory_code")),
                    )
                }.list()
            val byRole = roles.sortedBy { it.ordinal }.map { r ->
                val rr = rows.filter { it.role == r }
                RoleCounts(r.wire, rr.size, rr.count { it.hasPassword }, rr.count { !it.active }, rr.count { it.eligible })
            }
            byRole to rows.filter { it.eligible }.map { Candidate(it.id, it.username, it.role, it.zoneCode, it.territoryCode) }
        }
        val chosen = if (req.limit != null) candidates.take(req.limit) else candidates
        val token = token(req, counts.sumOf { it.eligible }, chosen.size)
        if (req.dryRun) return Report(true, counts, chosen.size, 0, 0, null, confirmToken = token)
        if (requireConfirm && req.confirm?.trim()?.lowercase() != token) {
            throw BatchException("the confirm token does not match this request and the accounts eligible now: run the dry run again and repeat the token it prints; nothing was changed")
        }
        if (chosen.isEmpty()) return Report(false, counts, 0, 0, 0, null)
        val expires = now.plusSeconds(req.ttlDays.toLong() * 86_400)

        // Hash first (slow, outside the transaction); the plaintext lives in this local list only until the files are written.
        val issued = chosen.map { c -> val pw = generate(c); Issued(c, pw, hasher.hash(pw)) }
        val created = ArrayList<Path>()
        val createdDirs = ArrayList<Path>()
        try {
            val result = db.jdbi.inTransaction<Pair<Int, Int>, Exception> { h ->
                // The server ends a session that idles 30 s inside a transaction. Writing and uploading the files happens inside this one on purpose
                // (they must exist before the commit), so the limit is lifted for this transaction only, as the migrator does for its own session.
                h.execute("SET LOCAL idle_in_transaction_session_timeout = 0")
                val applied = ArrayList<Issued>()
                for (i in issued) {
                    // Guarded again in SQL: an account that changed since the read (got a password, was disabled, changed its password) is left alone.
                    val n = if (req.reissueExpired) {
                        h.createUpdate(
                            "UPDATE app.app_user SET password_hash = :h, must_change_password = true, password_changed_at = NULL, temp_password_expires_at = :exp, scope_version = scope_version + 1 " +
                                "WHERE id = :id AND status = 'active' AND password_hash IS NOT NULL AND must_change_password AND password_changed_at IS NULL AND temp_password_expires_at <= :now",
                        ).bind("h", i.hash).bind("exp", expires.odt()).bind("now", now.odt()).bind("id", i.candidate.id).execute()
                    } else {
                        h.createUpdate(
                            "UPDATE app.app_user SET password_hash = :h, must_change_password = true, password_changed_at = NULL, temp_password_expires_at = :exp " +
                                "WHERE id = :id AND password_hash IS NULL AND status = 'active'",
                        ).bind("h", i.hash).bind("exp", expires.odt()).bind("id", i.candidate.id).execute()
                    }
                    if (n == 1) applied += i
                }
                AuditLog.write(
                    h, null, "user_batch", "first_passwords", if (req.reissueExpired) "first_passwords.reissue" else "first_passwords.issue", null,
                    JsonObject(
                        mapOf(
                            "issued" to JsonPrimitive(applied.size), "roles" to JsonPrimitive(roles.sortedBy { it.ordinal }.joinToString(",") { it.wire }),
                            "pilot_only" to JsonPrimitive(req.pilotOnly), "split" to JsonPrimitive(req.split.name.lowercase()), "expires_at" to JsonPrimitive(expires.toString()),
                        ),
                    ),
                    req.reason, null, via = "job",
                )
                if (legacyFile != null) {
                    PasswordFile.write(legacyFile, applied.map { it.candidate.username to it.plaintext })
                    created.add(legacyFile)
                } else {
                    val dir = req.outDir!!.toAbsolutePath().normalize()
                    for ((rel, group) in applied.groupBy { relativeFile(req.split, it.candidate) }.toSortedMap()) {
                        val target = dir.resolve(rel).normalize()
                        if (!target.startsWith(dir)) throw IllegalStateException("an output file left the output directory")
                        val parent = target.parent
                        if (parent != dir && !Files.isDirectory(parent)) { Files.createDirectory(parent); createdDirs.add(parent) }
                        created.add(target) // listed before the write so a half-made file is removed too
                        PasswordFile.writeRows(target, COLUMNS, group.map { listOf(it.candidate.username, it.plaintext, it.candidate.role.wire, it.candidate.zoneCode, it.candidate.territoryCode) })
                    }
                    req.afterFilesWritten?.invoke(created.toList())
                }
                applied.size to (issued.size - applied.size)
            }
            return Report(false, counts, chosen.size, result.first, result.second, legacyFile, created.toList(), null, expires)
        } catch (e: Throwable) {
            created.forEach { runCatching { Files.deleteIfExists(it) } }
            createdDirs.forEach { runCatching { Files.deleteIfExists(it) } }
            throw e
        }
    }

    private data class Row(
        val id: Long, val username: String, val role: Role, val active: Boolean, val hasPassword: Boolean, val eligible: Boolean, val zoneCode: String, val territoryCode: String,
    )
    private class Issued(val candidate: Candidate, val plaintext: String, val hash: String) {
        override fun toString() = "Issued(user=${candidate.id})"
    }

    /** No look-alikes (no 0 O 1 l I), at least one upper-case, lower-case and digit, accepted by the policy of the role. */
    private fun generate(c: Candidate): String {
        val field = c.role in PasswordPolicy.FIELD_ROLES
        val length = if (field) LENGTH else PORTAL_LENGTH
        while (true) {
            val chars = CharArray(length) { ALPHABET[random.nextInt(ALPHABET.length)] }
            val s = String(chars)
            if (s.any { it.isUpperCase() } && s.any { it.isLowerCase() } && s.any { it.isDigit() } &&
                PasswordPolicy.violations(s, c.role, c.username, minLen = if (field) 8 else 12).isEmpty()
            ) return s
        }
    }

    private fun relativeFile(split: Split, c: Candidate): String = when (split) {
        Split.NONE -> "all.csv"
        Split.ROLE -> "${c.role.wire}.csv"
        Split.TERRITORY -> "${c.role.wire}/${c.territoryCode.ifEmpty { UNPLACED }}.csv"
    }

    companion object {
        /** Length for SR, AMO and TSO. */
        const val LENGTH = 10
        /** Length for every other role. */
        const val PORTAL_LENGTH = 14
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        const val DEFAULT_TTL_DAYS = 30
        const val MAX_TTL_DAYS = 90
        const val UNPLACED = "_unplaced"
        val EXCLUDED_ROLES = setOf(Role.SUPERADMIN, Role.TOP)
        val COLUMNS = listOf("username", "password", "role", "zone_code", "territory_code")
        private val DHAKA: ZoneId = ZoneId.of("Asia/Dhaka")
        private val SAFE_CODE = Regex("^[A-Za-z0-9_-]{1,60}$")

        /** A geography code as a file name and a CSV cell: letters, digits, `_` and `-` only; anything else counts as no code. */
        fun safeCode(code: String?): String = code?.takeIf { SAFE_CODE.matches(it) }.orEmpty()

        /** Binds an apply to the dry run the operator read: the request and the number of accounts it would take. */
        fun token(req: Request, eligible: Int, selected: Int): String {
            val text = listOf(
                "aron-first-passwords-v1", req.roles.sortedBy { it.ordinal }.joinToString(",") { it.wire }, req.split.name, req.territoryCodes?.sorted()?.joinToString(",") ?: "*",
                req.pilotOnly.toString(), req.reissueExpired.toString(), req.limit?.toString() ?: "*", req.ttlDays.toString(), eligible.toString(), selected.toString(),
            ).joinToString("|")
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}

/** Where the plaintext may be written: a new file in an existing directory outside every git working tree. */
object OutputFileGuard {
    fun check(file: Path) {
        val abs = file.toAbsolutePath().normalize()
        val parent = abs.parent ?: throw FirstPasswordBatch.BatchException("the output file needs a directory")
        if (!Files.isDirectory(parent)) throw FirstPasswordBatch.BatchException("the output directory does not exist")
        if (Files.exists(abs)) throw FirstPasswordBatch.BatchException("the output file already exists; it is never overwritten")
        outsideGit(parent)
    }

    /** The directory interface: an existing, empty directory outside every git working tree. */
    fun checkDir(dir: Path) {
        val abs = dir.toAbsolutePath().normalize()
        if (!Files.isDirectory(abs)) throw FirstPasswordBatch.BatchException("the output directory does not exist")
        val empty = Files.newDirectoryStream(abs).use { !it.iterator().hasNext() }
        if (!empty) throw FirstPasswordBatch.BatchException("the output directory is not empty; nothing is ever overwritten")
        outsideGit(abs)
    }

    private fun outsideGit(dir: Path) {
        var d: Path? = dir.toRealPath()
        while (d != null) {
            if (Files.exists(d.resolve(".git"))) throw FirstPasswordBatch.BatchException("the output file must be outside any git working tree (the repository is public)")
            d = d.parent
        }
    }
}

/** The one place the plaintext is written: a CSV, created new, owner-only, flushed to disk. */
object PasswordFile {
    /** `username,password`. */
    fun write(file: Path, rows: List<Pair<String, String>>) = writeRows(file, listOf("username", "password"), rows.map { listOf(it.first, it.second) })

    /** Any column list. No cell is quoted: usernames, generated passwords, role names and checked geography codes never hold a comma, a quote or a line break. */
    fun writeRows(file: Path, header: List<String>, rows: List<List<String>>) {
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
                val sb = StringBuilder(header.joinToString(",")).append('\n')
                rows.forEach { r ->
                    require(r.none { c -> c.any { it == ',' || it == '"' || it == '\n' || it == '\r' } }) { "a cell of the output file needs quoting" }
                    sb.append(r.joinToString(",")).append('\n')
                }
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
 * - `prod` additionally needs `--allow-prod`;
 * - it never resolves inside CI (`GITHUB_ACTIONS` set).
 *
 * The command line itself now resolves its target through `AccountsTarget` (backend/masterdata, D-REAL-ACCOUNTS-22), which adds the
 * `--synthetic-rehearsal` gate for dev; this object stays as the guard of this module for callers that cannot see masterdata.
 *
 * Credentials for the database come from ARON_DB_USER and ARON_DB_PASSWORD in the environment, never from the command line.
 */
object BatchTarget {
    data class Target(val env: String, val dbUrl: String, val dbHost: String)

    fun resolve(namedEnv: String?, namedHost: String?, allowProd: Boolean, processEnv: Map<String, String>): Target {
        fun fail(msg: String): Nothing = throw FirstPasswordBatch.BatchException(msg)
        if (!processEnv["GITHUB_ACTIONS"].isNullOrBlank()) fail("the first-password batch never runs in CI")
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
