package com.aktcl.aron.backend.masterdata

/** A refusal of an accounts tool: the message carries option names, codes and counts only, never a value of an input file. */
class AccountsException(message: String) : RuntimeException(message, null, false, true)

/**
 * Which database the real-account tools may touch (`masterLoad`, `rosterLoad`, `bootstrapAdmin`, and the in-VNet `OpsRunner`; D-REAL-ACCOUNTS-02). The same
 * pattern as [com.aktcl.aron.backend.masterdata.apsis.ApsisTarget]:
 *  - `--env` and `--db-host` are required and must match the process variables `ARON_ENV` and `ARON_DB_URL`; nothing is assumed;
 *  - the real accounts are created in the FINAL account only (docs/28), so `prod` is the only real target and needs `--allow-prod`;
 *  - `dev` (the test account) is refused unless the operator states `--synthetic-rehearsal`: hand-made files, never the owner's workbook or roster;
 *  - it never runs inside CI (`GITHUB_ACTIONS` set). The Container Apps job that runs these tools in the final account has no such variable.
 * Credentials for the database come from the process environment (ARON_DB_USER and ARON_DB_PASSWORD, or inside ARON_DB_URL), never from the command line.
 */
object AccountsTarget {
    data class Target(val env: String, val dbUrl: String, val dbHost: String, val synthetic: Boolean) {
        /** The URL carries credentials when the job gets it from Key Vault: it is never printed. */
        override fun toString(): String = "Target(env=$env, dbHost=$dbHost, synthetic=$synthetic)"
    }

    fun resolve(namedEnv: String?, namedHost: String?, allowProd: Boolean, syntheticRehearsal: Boolean, processEnv: Map<String, String>): Target {
        fun fail(msg: String): Nothing = throw AccountsException(msg)
        if (!processEnv["GITHUB_ACTIONS"].isNullOrBlank()) fail("the account tools never run in CI")
        val env = namedEnv?.trim()?.lowercase().orEmpty()
        if (env.isEmpty()) fail("--env <dev|prod> is required: this tool runs only against an environment named on the command line")
        if (env !in setOf("dev", "prod")) fail("--env must be dev or prod")
        val host = namedHost?.trim()?.lowercase().orEmpty()
        if (host.isEmpty()) fail("--db-host <host> is required: name the database server this run is allowed to change")
        val processEnvName = processEnv["ARON_ENV"]?.trim()?.lowercase().orEmpty()
        if (processEnvName.isEmpty()) fail("ARON_ENV is not set in the process environment (no default is assumed)")
        if (processEnvName != env) fail("--env does not match the process environment ARON_ENV; nothing was changed")
        val url = processEnv["ARON_DB_URL"]?.trim().orEmpty()
        if (url.isEmpty()) fail("ARON_DB_URL is not set in the process environment (no default is assumed)")
        val urlHost = hostOf(url) ?: fail("ARON_DB_URL is not a jdbc:postgresql URL")
        if (urlHost != host) fail("--db-host does not match the host of ARON_DB_URL; nothing was changed")
        if (env == "prod" && !allowProd) fail("prod needs --allow-prod")
        if (env == "dev" && !syntheticRehearsal) fail("real accounts are created in the final account only (prod); dev accepts --synthetic-rehearsal for hand-made files")
        if (env == "prod" && syntheticRehearsal) fail("--synthetic-rehearsal is for dev only")
        return Target(env, url, urlHost, syntheticRehearsal)
    }

    private val shape = Regex("^jdbc:postgresql://(?:[^/@]*@)?(\\[[^]]+]|[^/:?]+)(?::\\d+)?(?:/|\\?|$)", RegexOption.IGNORE_CASE)
    fun hostOf(url: String): String? = shape.find(url.trim())?.groupValues?.get(1)?.lowercase()

    /** True when [file] (or, if it does not exist yet, its nearest existing directory) lies inside a git working tree: the repository is public, so no input or output lives there. */
    fun insideGitTree(file: java.nio.file.Path): Boolean {
        val abs = file.toAbsolutePath().normalize()
        val start = generateSequence(abs) { it.parent }.firstOrNull { java.nio.file.Files.exists(it) } ?: return false
        val real = runCatching { start.toRealPath() }.getOrDefault(start)
        return generateSequence(real) { it.parent }.any { java.nio.file.Files.exists(it.resolve(".git")) }
    }
}
