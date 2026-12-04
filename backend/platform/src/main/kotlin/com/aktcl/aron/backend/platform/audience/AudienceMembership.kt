package com.aktcl.aron.backend.platform.audience

import org.jdbi.v3.core.Handle

/**
 * Reads of the frozen audience membership (lane audience-rules, V0338). There is exactly one run per audience version and it is written once, so membership has no date
 * dimension: a past memo is always judged against the same list the phone held. Only a `complete` run counts; no row, or an unknown outlet, means not a member.
 */
object AudienceMembership {
    /** The audience versions (`app.audience_def_version.id`) the outlet is a member of. */
    fun versionIdsOf(h: Handle, outletId: Long): Set<Long> =
        h.createQuery(
            "SELECT r.audience_version_id FROM app.audience_member m JOIN app.audience_run r ON r.id = m.run_id WHERE m.outlet_id = :o AND r.status = 'complete'",
        ).bind("o", outletId).mapTo(Long::class.java).set()

    /** For each of [versionIds], its members among [outletIds] in ascending order; a version with none is missing from the map. */
    fun membersAmong(h: Handle, versionIds: Collection<Long>, outletIds: Collection<Long>): Map<Long, List<Long>> =
        if (versionIds.isEmpty() || outletIds.isEmpty()) emptyMap()
        else h.createQuery(
            "SELECT r.audience_version_id, m.outlet_id FROM app.audience_member m JOIN app.audience_run r ON r.id = m.run_id " +
                "WHERE r.audience_version_id = ANY(:v) AND r.status = 'complete' AND m.outlet_id = ANY(:o) ORDER BY 1, 2",
        ).bindArray("v", Long::class.javaObjectType, versionIds.toList()).bindArray("o", Long::class.javaObjectType, outletIds.toList())
            .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().groupBy({ it.first }, { it.second })
}
