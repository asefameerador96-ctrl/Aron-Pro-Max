package com.aktcl.aron.backend.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle

/**
 * The bundle's `tutorials` section (contract `TutorialItem`, F-SR-048): the active videos and manuals published for the caller's role, in `sort` order,
 * the same rows `GET /v1/tutorials` lists (`app.tutorial` joined to `app.admin_asset`). The phone reads them offline and plays a link only when the rep
 * taps it. The link text comes from [linkOf] (a read URL for the stored blob); a row whose link cannot be made is left out, never a broken one.
 */
object BundleTutorials {
    fun forRole(h: Handle, role: String, linkOf: (blobPath: String) -> String): List<JsonObject> = h.createQuery(
        "SELECT t.id, t.kind, t.title_en, t.title_bn, t.sort, a.blob_path, a.bytes FROM app.tutorial t JOIN app.admin_asset a ON a.asset_id = t.asset_id " +
            "WHERE t.status = 'active' AND :role = ANY(t.roles) ORDER BY t.sort, t.id LIMIT 100",
    ).bind("role", role).map { rs, _ ->
        val url = runCatching { linkOf(rs.getString("blob_path")) }.getOrNull()?.takeIf { it.isNotBlank() }
        if (url == null) null else buildJsonObject {
            put("tutorial_id", rs.getLong("id")); put("kind", rs.getString("kind")); put("title_en", rs.getString("title_en"))
            put("title_bn", rs.getString("title_bn")?.let { JsonPrimitive(it) } ?: JsonNull); put("url", url)
            put("bytes", JsonPrimitive(rs.getLong("bytes"))); put("duration_s", JsonNull); put("sort", rs.getInt("sort"))
        }
    }.list().filterNotNull()
}
