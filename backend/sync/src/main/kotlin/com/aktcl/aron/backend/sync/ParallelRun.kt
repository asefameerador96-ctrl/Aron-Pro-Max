package com.aktcl.aron.backend.sync

import com.aktcl.aron.contract.ConfigScopeType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.jdbi.v3.core.Handle
import java.time.Instant

/**
 * Parallel-run mode of the pilot (D-152, docs/11 s7.2 item 4, docs/19 s3.2.5): `cfg.flag.parallel_run_mode` is `off`,
 * `capture_only` or `print_test_watermark`. While it is not `off` for a collector, the new app runs BESIDE the vendor app on
 * the same retailers, so a due collection it captures is a second record of cash the vendor app also holds:
 *
 * - the SERVER marks the row `parallel = true` at ingest from the value resolved for the collector at the capture instant
 *   (a phone cannot send one: an unknown envelope or payload member is refused `schema_invalid`; [stamp] overwrites it all the same);
 * - [DuesLedger] posts nothing to the outlet balance for a parallel collection, so no balance, ageing or bundle due is
 *   reduced twice (the retailer's due is the vendor app's until the cutover);
 * - the daily route aggregates still count the collection: the parallel comparison (F-SYS-043) compares them with the
 *   vendor's figures, and a comparison that leaves them out could not show a difference.
 *
 * The print behaviour of `print_test_watermark` (the Bangla test line, no previous-due line) is the phone's; it reads the same
 * key from its bundle. Which mode the pilot uses is the business's call (Q49); the registry default is `off`.
 */
object ParallelRun {
    const val KEY = "cfg.flag.parallel_run_mode"
    const val OFF = "off"
    const val CAPTURE_ONLY = "capture_only"
    const val PRINT_TEST_WATERMARK = "print_test_watermark"
    val MODES = setOf(OFF, CAPTURE_ONLY, PRINT_TEST_WATERMARK)

    /** Record types the mode marks. D-152 names collections; memos and the rest are unchanged. */
    val MARKED_TYPES = setOf("due_collection")

    /** True for `capture_only` and `print_test_watermark`; anything else (off, an unknown word, no value) is normal selling. */
    fun isParallel(mode: String?): Boolean = mode == CAPTURE_ONLY || mode == PRINT_TEST_WATERMARK

    /**
     * The mode in force for [userId] (on [deviceId] when known) at [at]: the same scope chain the bundle uses (role, wing, division,
     * territory, zone, user, device), the highest precedence winning, the registry default when no row is valid.
     */
    fun modeAt(h: Handle, userId: Long, deviceId: Long?, at: Instant): String {
        val geo = h.createQuery(
            """
            SELECT (SELECT ordinal FROM app.role_def WHERE role = u.role) AS role_ord, z.id AS zone_id, t.id AS territory_id, d.id AS division_id, d.wing_id
            FROM app.app_user u LEFT JOIN app.zone z ON z.id = u.home_zone_id LEFT JOIN app.territory t ON t.id = z.territory_id
            LEFT JOIN app.division d ON d.id = t.division_id WHERE u.id = :u
            """.trimIndent(),
        ).bind("u", userId).mapToMap().findOne().orElse(null) ?: return OFF
        fun long(k: String) = (geo[k] as Number?)?.toLong()
        val chain = ScopedConfig.Chain.of(
            ConfigScopeType.ROLE to long("role_ord"), ConfigScopeType.WING to long("wing_id"), ConfigScopeType.DIVISION to long("division_id"),
            ConfigScopeType.TERRITORY to long("territory_id"), ConfigScopeType.ZONE to long("zone_id"),
            ConfigScopeType.USER to userId, ConfigScopeType.DEVICE to deviceId,
        )
        val word = ScopedConfig.load(h, at, at, setOf(KEY)).value(KEY, chain)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        return word?.takeIf { it in MODES } ?: OFF
    }

    /**
     * The payload to store: for a [MARKED_TYPES] record `parallel` is set from [modeAt] (replacing any value the phone sent);
     * every other record is returned unchanged. [at] is the record's capture instant, so a mode changed later never re-judges it.
     */
    fun stamp(h: Handle, type: String, userId: Long, deviceId: Long?, at: Instant, payload: JsonObject): JsonObject =
        if (type !in MARKED_TYPES) payload
        else JsonObject(payload + ("parallel" to JsonPrimitive(isParallel(modeAt(h, userId, deviceId, at)))))

    /** True when the stored due collection [clientUuid] was marked parallel. A missing row is not parallel. */
    fun collectionIsParallel(h: Handle, clientUuid: String): Boolean =
        h.createQuery("SELECT parallel FROM app.due_collection WHERE client_uuid = CAST(:c AS uuid)")
            .bind("c", clientUuid).mapTo(Boolean::class.java).findOne().orElse(false)
}
