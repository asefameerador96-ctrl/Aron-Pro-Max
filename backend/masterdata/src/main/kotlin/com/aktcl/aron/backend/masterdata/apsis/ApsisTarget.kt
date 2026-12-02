package com.aktcl.aron.backend.masterdata.apsis

/**
 * Which database an Apsis load may touch. The same pattern as `backend/auth` `BatchTarget` (the first-password batch), tightened for this tool:
 *  - `--env` and `--db-host` are required and must match the process variables `ARON_ENV` and `ARON_DB_URL`; nothing is assumed;
 *  - the vendor dump is migrated in the FINAL account only (docs/28, D-OWNER-APSIS-DUMP-02), so `prod` is the only real target and needs `--allow-prod`;
 *  - `dev` (the test account) is refused unless the operator states `--synthetic-rehearsal`: a hand-made file, never the vendor's dump;
 *  - it never runs inside CI (`GITHUB_ACTIONS` set): CI uses the synthetic fixtures through the test-only factory.
 * Credentials for the database come from ARON_DB_USER and ARON_DB_PASSWORD in the environment, never from the command line.
 */
object ApsisTarget {
    data class Target(val env: String, val dbUrl: String, val dbHost: String, val synthetic: Boolean)

    fun resolve(namedEnv: String?, namedHost: String?, allowProd: Boolean, syntheticRehearsal: Boolean, processEnv: Map<String, String>): Target {
        fun fail(msg: String): Nothing = throw ApsisException(msg)
        if (!processEnv["GITHUB_ACTIONS"].isNullOrBlank()) fail("the Apsis loader never runs in CI")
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
        if (env == "dev" && !syntheticRehearsal) fail("the vendor dump is loaded in the final account only (prod); dev accepts --synthetic-rehearsal for a hand-made file")
        if (env == "prod" && syntheticRehearsal) fail("--synthetic-rehearsal is for dev only")
        return Target(env, url, urlHost, syntheticRehearsal)
    }

    /** Test-only: a target for a throwaway CI database and a synthetic file. */
    internal fun forSyntheticTests(url: String): Target = Target("dev", url, hostOf(url) ?: "localhost", synthetic = true)

    private val shape = Regex("^jdbc:postgresql://(?:[^/@]*@)?(\\[[^]]+]|[^/:?]+)(?::\\d+)?(?:/|\\?|$)", RegexOption.IGNORE_CASE)
    fun hostOf(url: String): String? = shape.find(url.trim())?.groupValues?.get(1)?.lowercase()
}
