package com.aktcl.aron.backend.app

import com.aktcl.aron.backend.masterdata.AccountsException

/**
 * The option parser of the real-account command lines (`masterLoad`, `rosterLoad`, `bootstrapAdmin`): `--flag` and `--key value`, nothing positional, an unknown
 * option is refused. The same shape as the private parsers of ApsisLoadCli and FirstPasswordBatchCli. A refusal names the OPTION only, never the value given.
 */
internal object CliOptions {
    /** Common to every account tool: the target named twice ([com.aktcl.aron.backend.masterdata.AccountsTarget]). */
    val TARGET_FLAGS = setOf("allow-prod", "synthetic-rehearsal")
    val TARGET_VALUES = setOf("env", "db-host")

    fun parse(args: Array<String>, flags: Set<String>, values: Set<String>): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (!a.startsWith("--")) throw AccountsException("unexpected argument at position ${i + 1}: options start with --")
            val k = a.removePrefix("--")
            when (k) {
                in flags -> m[k] = "true"
                in values -> {
                    m[k] = args.getOrNull(i + 1)?.takeIf { !it.startsWith("--") } ?: throw AccountsException("--$k needs a value")
                    i++
                }
                else -> throw AccountsException("unknown option at position ${i + 1}")
            }
            i++
        }
        return m
    }
}
