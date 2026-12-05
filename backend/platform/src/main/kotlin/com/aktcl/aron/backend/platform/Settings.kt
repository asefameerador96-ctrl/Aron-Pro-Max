package com.aktcl.aron.backend.platform

import java.io.File

/** A secret value: never printed, never logged (docs/24 s13.6). */
class Secret(private val value: String) {
    fun reveal(): String = value
    override fun toString(): String = "Secret(***)"
}

enum class ServerRole { API, WORKER, MIGRATE }
enum class ServerEnv { DEV, PROD }

class SettingsException(message: String) : RuntimeException(message)

/**
 * Server settings from the environment (docs/24 s6.4). In Azure, secrets arrive as Container Apps secrets that are
 * Key Vault references (managed identity), exposed to the process as environment variables; a mounted secret file
 * named by `<NAME>_FILE` is accepted as well. Locally the same variables are set by hand; non-secret values have
 * local fallbacks. Secrets have no fallback: a missing secret fails at startup with the variable name, never a value.
 */
data class Settings(
    val role: ServerRole,
    val env: ServerEnv,
    val port: Int,
    val build: String,
    val dbUrl: String,
    val dbUser: String?,
    val dbPassword: Secret?,
    val dbReadUrl: String?,
    val dbPoolMax: Int,
    val dbReadPoolMax: Int,
    /** ES256 private key, PKCS#8 PEM (Key Vault secret aron-jwt-signing-key). Null only where the role needs none. */
    val jwtSigningKeyPem: Secret?,
    val jwtKid: String,
    /** Optional public key (SPKI PEM) of the next signing key, published in JWKS 24 h before it signs (s8.2). */
    val jwtNextPublicKeyPem: String?,
    val jwtNextKid: String?,
    /** Concurrent Argon2id verifications per replica (memory guard for the login storm). */
    val hashConcurrency: Int,
    val hashQueueMax: Int,
    /** Azure Front Door profile id (X-Azure-FDID); only requests carrying it have a trusted X-Azure-ClientIP. */
    val frontDoorId: String? = null,
    /** Firebase service account JSON for FCM (Key Vault `aron-fcm-service-account`); push is off without it. */
    val fcmServiceAccountJson: Secret? = null,
    /**
     * Key of the sealed TOTP secrets (Key Vault `aron-mfa-key`, 32+ random bytes, base64), independent of the JWT signing
     * key so a token-key rotation never locks MFA users out; the previous key stays readable during a rotation. Without
     * it (local runs) a key derived from the signing key is used, and stays readable after one is configured.
     */
    val mfaKey: Secret? = null,
    val mfaKeyPrevious: Secret? = null,
    /** Google service account allowed to call Play Integrity `decodeIntegrityToken` (N-027); falls back to the FCM one; verdicts stay unevaluated without either. */
    val playIntegrityServiceAccountJson: Secret? = null,
    /**
     * ARON_WORKER_PAUSED=true: the worker role starts, logs and idles without opening the database or running a job. The
     * deploy sets it on a revision for the migration window and removes it afterwards (D-OPS-MIGRATE-PAUSE-02); the api and
     * migrate roles ignore it.
     */
    val workerPaused: Boolean = false,
    /**
     * Private key (PKCS#8, base64) that signs the lab grants of D-OWNER-MDM-02 iii (GitHub secret and Key Vault secret `ARON_LAB_GRANT_KEY`; written once by
     * `tools/make-lab-grant-key.sh`). Never stored in the repository, never logged; without it no lab exemption can be granted (the portal action answers 409).
     */
    val labGrantKey: Secret? = null,
    /**
     * THE switch of enrolment and device management ([DeviceManagement], `ARON_DEVICE_MGMT_ENABLED=1` = on). Off (parked) is the default in
     * every environment: field apps sign in with username and password alone and the enrolment, device, device-OTP and MDM routes answer 404.
     */
    val deviceManagement: Boolean = false,
) {
    /** Like the data-class form, with credentials in the database URLs redacted (secrets are never printed). */
    override fun toString(): String =
        "Settings(role=$role, env=$env, port=$port, build=$build, dbUrl=${redactUrl(dbUrl)}, dbUser=$dbUser, dbPassword=$dbPassword, " +
            "dbReadUrl=${dbReadUrl?.let(::redactUrl)}, dbPoolMax=$dbPoolMax, dbReadPoolMax=$dbReadPoolMax, jwtSigningKeyPem=$jwtSigningKeyPem, " +
            "jwtKid=$jwtKid, jwtNextKid=$jwtNextKid, hashConcurrency=$hashConcurrency, hashQueueMax=$hashQueueMax, frontDoorId=$frontDoorId, fcmServiceAccountJson=$fcmServiceAccountJson, " +
            "playIntegrityServiceAccountJson=$playIntegrityServiceAccountJson, labGrantKey=$labGrantKey)"

    companion object {
        /** Removes `password=...` parameters and `user:password@` credentials from a JDBC URL. */
        fun redactUrl(url: String): String = url
            .replace(Regex("(?i)(password=)[^&;]*"), "$1***")
            .replace(Regex("//([^/@:]+):[^/@]*@"), "//$1:***@")

        fun load(env: Map<String, String> = System.getenv()): Settings {
            val src = SettingSource(env)
            val role = when (val r = src.get("ARON_ROLE") ?: "api") {
                "api" -> ServerRole.API
                "worker" -> ServerRole.WORKER
                "migrate" -> ServerRole.MIGRATE
                else -> throw SettingsException("ARON_ROLE must be api, worker or migrate (was '$r')")
            }
            val serverEnv = when (val e = src.get("ARON_ENV") ?: "dev") {
                "dev" -> ServerEnv.DEV
                "prod" -> ServerEnv.PROD
                else -> throw SettingsException("ARON_ENV must be dev or prod (was '$e')")
            }
            val prod = serverEnv == ServerEnv.PROD
            val dbUrl = src.get("ARON_DB_URL")
                ?: if (prod) throw SettingsException("ARON_DB_URL is required in prod") else "jdbc:postgresql://localhost:5432/aron"
            val jwtKey = src.secret("ARON_JWT_SIGNING_KEY")
            // Only the API signs and verifies tokens; the worker and migrate roles run without the key, so it lives in
            // as few replicas as possible (AUD-SEC-07).
            if (jwtKey == null && role == ServerRole.API) {
                throw SettingsException(
                    "ARON_JWT_SIGNING_KEY (or ARON_JWT_SIGNING_KEY_FILE) is required for role ${role.name.lowercase()}: " +
                        "an ES256 PKCS#8 PEM from Key Vault secret aron-jwt-signing-key. Locally: " +
                        "openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out jwt.pem; " +
                        "export ARON_JWT_SIGNING_KEY_FILE=jwt.pem (never commit it)",
                )
            }
            return Settings(
                role = role,
                env = serverEnv,
                port = src.int("PORT", 8080),
                build = src.get("ARON_BUILD") ?: "dev",
                dbUrl = dbUrl,
                dbUser = src.get("ARON_DB_USER"),
                dbPassword = src.secret("ARON_DB_PASSWORD"),
                dbReadUrl = src.get("ARON_DB_READ_URL"),
                dbPoolMax = src.int("ARON_DB_POOL_MAX", 10),
                dbReadPoolMax = src.int("ARON_DB_READ_POOL_MAX", 10),
                jwtSigningKeyPem = jwtKey,
                jwtKid = src.get("ARON_JWT_KID") ?: "sig-1",
                jwtNextPublicKeyPem = src.get("ARON_JWT_NEXT_PUBLIC_KEY"),
                jwtNextKid = src.get("ARON_JWT_NEXT_KID"),
                hashConcurrency = src.int("ARON_HASH_CONCURRENCY", 4),
                hashQueueMax = src.int("ARON_HASH_QUEUE_MAX", 32),
                frontDoorId = src.get("ARON_FRONT_DOOR_ID"),
                fcmServiceAccountJson = src.secret("ARON_FCM_SERVICE_ACCOUNT_JSON"),
                mfaKey = src.secret("ARON_MFA_KEY"),
                mfaKeyPrevious = src.secret("ARON_MFA_KEY_PREVIOUS"),
                playIntegrityServiceAccountJson = src.secret("ARON_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON"),
                workerPaused = src.get("ARON_WORKER_PAUSED")?.trim()?.lowercase() == "true",
                // A caller that passes its own map (tests, tools) and does not name the switch gets the process environment's, like every other
                // process-wide switch read at wiring time; "1" is the only value that turns it on.
                deviceManagement = (src.get(DeviceManagement.ENV) ?: System.getenv(DeviceManagement.ENV))?.trim() == "1",
                labGrantKey = src.secret("ARON_LAB_GRANT_KEY"),
            )
        }
    }
}

private class SettingSource(private val env: Map<String, String>) {
    fun get(name: String): String? = env[name]?.takeIf { it.isNotBlank() }

    fun secret(name: String): Secret? {
        get(name)?.let { return Secret(it) }
        val path = get("${name}_FILE") ?: return null
        val f = File(path)
        if (!f.isFile) throw SettingsException("${name}_FILE points to a missing file")
        return Secret(f.readText().trim())
    }

    fun int(name: String, default: Int): Int {
        val raw = get(name) ?: return default
        return raw.toIntOrNull()?.takeIf { it > 0 } ?: throw SettingsException("$name must be a positive integer")
    }
}
