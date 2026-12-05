package com.aktcl.aron.backend.masterdata.product

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.IMAGE_CAP_BYTES
import com.aktcl.aron.backend.masterdata.adminAssetPath
import com.aktcl.aron.backend.masterdata.auditObj
import com.aktcl.aron.backend.masterdata.checkSkuImage
import com.aktcl.aron.backend.masterdata.insertAdminAsset
import com.aktcl.aron.backend.masterdata.loader.MasterLoadCommand
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import org.jdbi.v3.core.Handle
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Where the pack pictures live: the media container of the API's storage account. The ops job holds a write role on it; tests use a map. */
interface PackshotStore {
    /** Writes (or overwrites, the name is content-addressed) one blob with content type `image/jpeg`. */
    fun put(blobPath: String, bytes: ByteArray)

    /** The bytes of one blob, or null when it is missing or larger than [maxBytes]. */
    fun read(blobPath: String, maxBytes: Long): ByteArray?
}

/**
 * Bulk load of the SKU pack pictures (packshots) from ONE zip, `packshots.zip`, of already-processed JPEGs named `<SKU code>.jpg`: the ops command `packshot-load`
 * (D-PACKSHOT-OPS-01). It does for every picture what `tools/data/load_packshots.py` does through the admin API, inside the ops job and without a user account:
 * blob `assets/sku_image/<asset id>.jpg` in the media container, one `app.admin_asset` row (purpose `sku_image`, written by the same [insertAdminAsset] the API's
 * `POST /v1/admin/assets` uses), the bind `app.sku.image_asset_id` (checked by the same [checkSkuImage] the API's `PATCH /v1/admin/skus/{id}` uses) and audit rows with
 * `via = job`. The asset id is derived from the file's SHA-256 exactly as the laptop loader derives it, so a picture the laptop loader bound earlier counts as unchanged.
 *
 *  - **the zip is untrusted**: at most [Limits.maxEntries] entries and [Limits.maxTotalBytes] inflated bytes (counted while reading, never taken from the zip's own
 *    sizes), one entry never read beyond the 300 KB cap, nothing is written to disk, no entry name is used as a path. A directory entry, a name with a path
 *    separator, `..`, a drive colon, a control character or a leading dot, a duplicate name, an unreadable or encrypted entry, or a count/size above the caps
 *    REFUSES the whole file (nothing is changed). A name that is simply not `<code>.jpg`, or content that is not a plain small JPEG, rejects that ONE entry with a code.
 *  - **per-entry rules** (the same as the API's asset store plus the laptop tool's checks): 1 byte to 300 KB, `FFD8FF` signature, EOI marker, a complete marker walk,
 *    a long edge of at most [MAX_EDGE_PX] pixels (D-PACK-03), no metadata segment other than the plain JFIF header.
 *  - **dry run by default; apply needs `confirm`** = the token the dry run printed (it binds the SHA-256 of the file). A dry run only reads.
 *  - **all or nothing, per file**: the valid entries are bound in ONE transaction under an advisory lock (the SKU rows locked); the blobs are written and read back
 *    BEFORE it commits, so any failure rolls every database change back. Blobs are content-addressed and unreferenced until the commit, so an orphan after a failure
 *    is harmless and a rerun reuses it. Entries rejected one by one (not the file) are counted and the others load, as in `product-load`.
 *  - **idempotent**: a SKU already bound to the entry's asset is `unchanged` (nothing is written for it); a SKU with another picture or none is replaced or created
 *    (`--apply` of the laptop tool overwrites in the same way, also a picture an admin chose in the web form).
 *  - nothing of the zip is ever returned except counts: no file name, no byte.
 */
class PackshotLoader(
    private val db: Database,
    private val store: () -> PackshotStore,
    private val limits: Limits = Limits(),
) {
    class Limits(val maxEntries: Int = MAX_ENTRIES, val maxTotalBytes: Long = MAX_TOTAL_BYTES)

    class Args(val file: Path, val apply: Boolean = false, val confirm: String? = null)

    class Result(
        val dryRun: Boolean, val fileSha256: String, val token: String,
        /** Entries of the zip. */
        val entries: Int,
        /** Entries that passed the per-entry rules and name a SKU of the database. */
        val matched: Int, val unknownSku: Int,
        /** Entry rejection code to the number of entries that have it. */
        val rejects: Map<String, Int>,
        /** SKUs without a picture (dry run: would be bound), SKUs with another picture (would be replaced), SKUs already bound to this picture. */
        val created: Int, val replaced: Int, val unchanged: Int,
        /** Distinct pictures not yet in the asset store, and those already there. */
        val assetsNew: Int, val assetsExisting: Int,
    ) {
        val rejected: Int get() = rejects.values.sum()
    }

    private class Picture(val code: String, val bytes: ByteArray, val sha: ByteArray, val assetId: UUID)

    private class Parsed(val entries: Int, val pictures: List<Picture>, val rejects: Map<String, Int>)

    private class SkuRow(val id: Long, val image: String?)

    private class Dry(val result: Result) : RuntimeException(null, null, false, false)

    fun run(a: Args): Result {
        fun refuse(msg: String): Nothing = throw AccountsException(msg)
        if (!Files.isRegularFile(a.file)) refuse("packshots zip: not a file")
        if (Files.size(a.file) > MAX_ZIP_BYTES) refuse("packshots zip: file above the size cap")
        val sha = MasterLoadCommand.sha256(a.file)
        val token = token(sha)
        if (a.apply) {
            val given = a.confirm?.trim()?.lowercase().orEmpty()
            if (given.isEmpty()) refuse("apply needs the confirm token the dry run printed")
            if (!MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) refuse("the confirm token does not match this file: run the dry run again; nothing was changed")
        }
        val parsed = readZip(a.file)
        return try {
            db.jdbi.inTransaction<Result, Exception> { h ->
                h.execute("SELECT pg_advisory_xact_lock($LOCK_KEY)")
                val r = load(h, parsed, sha, token, a.apply)
                if (!a.apply) throw Dry(r)
                r
            }
        } catch (e: Dry) {
            e.result
        } catch (e: AccountsException) {
            throw e
        } catch (e: Throwable) {
            throw sanitize(e)
        }
    }

    // ---- the zip -----------------------------------------------------------------------------------------------------------------------------

    private fun readZip(file: Path): Parsed {
        fun refuse(msg: String): Nothing = throw AccountsException("packshots zip: $msg")
        val rejects = sortedMapOf<String, Int>()
        fun reject(code: String) { rejects.merge(code, 1, Int::plus) }
        val pictures = ArrayList<Picture>()
        var entries = 0
        try {
            ZipFile(file.toFile(), StandardCharsets.UTF_8).use { zip ->
                if (zip.size() == 0) refuse("no entries")
                if (zip.size() > limits.maxEntries) refuse("too many entries")
                val list = zip.entries().toList()
                entries = list.size
                // The names first: nothing is read before every name is known to be a plain, unique file name.
                val seen = HashSet<String>()
                for (e in list) {
                    val n = e.name
                    if (e.isDirectory || n.isEmpty() || n.startsWith(".") || n.any { it == '/' || it == '\\' || it == ':' || it.code < 0x20 || it.code == 0x7f } || ".." in n) refuse("entry name is a path")
                    if (!seen.add(n)) refuse("duplicate entry")
                }
                var total = 0L
                for (e in list) {
                    val name = e.name
                    val read = zip.getInputStream(e).use { readBounded(it, IMAGE_CAP_BYTES + 1) }
                    total += read.size
                    if (total > limits.maxTotalBytes) refuse("uncompressed size above the cap")
                    val code = name.removeSuffix(".jpg")
                    when {
                        !name.endsWith(".jpg") -> reject("not_jpg_name")
                        !SKU_CODE.matches(code) -> reject("bad_sku_code")
                        else -> {
                            val problem = problem(read)
                            if (problem != null) reject(problem) else {
                                val sha = MessageDigest.getInstance("SHA-256").digest(read)
                                pictures += Picture(code, read, sha, assetIdFor(sha))
                            }
                        }
                    }
                }
            }
        } catch (e: AccountsException) {
            throw e
        } catch (e: ZipException) {
            refuse("not a readable zip")
        } catch (e: java.io.IOException) {
            refuse("not a readable zip")
        } catch (e: IllegalArgumentException) {
            refuse("not a readable zip")
        }
        return Parsed(entries, pictures, rejects)
    }

    /** At most [limit] bytes of [input]; a longer stream is cut there (the caller sees `limit` bytes and rejects it as too large). */
    private fun readBounded(input: InputStream, limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var left = limit
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
        return out.toByteArray()
    }

    // ---- the load ----------------------------------------------------------------------------------------------------------------------------

    private fun load(h: Handle, p: Parsed, sha: String, token: String, apply: Boolean): Result {
        val rejects = sortedMapOf<String, Int>().also { it.putAll(p.rejects) }
        val sys = h.createQuery("SELECT id FROM app.app_user WHERE username = 'aron.system'").mapTo(Long::class.java).one()
        // One entry per code: the names are unique and the code is the name without its `.jpg`.
        val skus = HashMap<String, SkuRow>()
        for (part in p.pictures.map { it.code }.chunked(1000)) {
            val lock = if (apply) " FOR UPDATE" else ""
            h.createQuery("SELECT id, code, image_asset_id::text AS image FROM app.sku WHERE code = ANY(:c) ORDER BY id$lock")
                .bindArray("c", String::class.java, part).map { rs, _ -> rs.getString("code") to SkuRow(rs.getLong("id"), rs.getString("image")) }.list().forEach { (c, r) -> skus[c] = r }
        }
        val matched = p.pictures.filter { it.code in skus }
        val unknown = p.pictures.size - matched.size
        var created = 0; var replaced = 0; var unchanged = 0
        val todo = ArrayList<Picture>()
        for (pic in matched) {
            val cur = skus.getValue(pic.code).image
            when {
                cur == pic.assetId.toString() -> unchanged++
                cur == null -> { created++; todo += pic }
                else -> { replaced++; todo += pic }
            }
        }
        val distinct = todo.distinctBy { it.assetId }
        val inStore = HashSet<UUID>()
        for (part in distinct.map { it.assetId }.chunked(1000)) {
            h.createQuery("SELECT asset_id::text FROM app.admin_asset WHERE asset_id::text = ANY(:a)").bindArray("a", String::class.java, part.map { it.toString() })
                .map { rs, _ -> UUID.fromString(rs.getString(1)) }.list().forEach { inStore += it }
        }
        val assetsNew = distinct.count { it.assetId !in inStore }
        val result = { dry: Boolean ->
            Result(dry, sha, token, p.entries, matched.size, unknown, rejects, created, replaced, unchanged, assetsNew, distinct.size - assetsNew)
        }
        if (!apply) return result(true)

        // The blobs first (content-addressed: a name is never reused for other bytes), each read back and compared, so the commit below happens only for pictures
        // that are really in the store.
        val blobs = store()
        for (pic in distinct) {
            val path = adminAssetPath("sku_image", pic.assetId, "image/jpeg")
            val there = if (pic.assetId in inStore) blobs.read(path, IMAGE_CAP_BYTES) else null
            if (there == null || !MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(there), pic.sha)) {
                blobs.put(path, pic.bytes)
                val back = blobs.read(path, IMAGE_CAP_BYTES)
                if (back == null || !MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(back), pic.sha)) throw AccountsException("a picture could not be read back from the store; nothing was applied")
            }
        }
        for (pic in distinct) {
            insertAdminAsset(h, pic.assetId, "sku_image", "image/jpeg", pic.bytes.size.toLong(), pic.sha, sys) {
                AuditLog.write(h, null, "admin_asset", pic.assetId.toString(), "create", null, auditObj("purpose" to "sku_image", "bytes" to pic.bytes.size), REASON, null, via = "job")
            }
        }
        for (pic in todo) {
            val sku = skus.getValue(pic.code)
            checkSkuImage(h, pic.assetId.toString())
            h.createUpdate("UPDATE app.sku SET image_asset_id = CAST(:img AS uuid), updated_by = :by WHERE id = :id").bind("img", pic.assetId.toString()).bind("by", sys).bind("id", sku.id).execute()
            AuditLog.write(h, null, "sku", sku.id.toString(), "update", auditObj("image_asset_id" to sku.image), auditObj("image_asset_id" to pic.assetId.toString()), REASON, null, via = "job")
        }
        return result(false)
    }

    /** The only things taken from a failure: its class, SQLSTATE and constraint NAME. Never its message or cause (they may echo a value). */
    private fun sanitize(e: Throwable): AccountsException {
        var state: String? = null
        var constraint: String? = null
        var t: Throwable? = e
        var hops = 0
        while (t != null && hops++ < 16) {
            if (t is java.sql.SQLException) {
                state = t.sqlState
                val sql: Throwable = t
                constraint = runCatching {
                    val m = sql.javaClass.getMethod("getServerErrorMessage").invoke(sql)
                    m?.javaClass?.getMethod("getConstraint")?.invoke(m) as String?
                }.getOrNull()
                break
            }
            t = t.cause
        }
        return AccountsException("the packshot load failed (${e.javaClass.simpleName}, SQLSTATE ${state ?: "none"}, constraint ${constraint ?: "none"}); nothing was applied")
    }

    companion object {
        const val MAX_ENTRIES = 500
        const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
        const val MAX_ZIP_BYTES = 24L * 1024 * 1024

        /** D-PACK-03: the long edge of a stored pack picture. */
        const val MAX_EDGE_PX = 320

        /** One packshot load at a time (transaction-level advisory lock). */
        const val LOCK_KEY = 7204190241L
        private const val REASON = "pack pictures from packshots.zip (ops run, packshot-load)"

        /** The database pattern of `sku.code`. */
        private val SKU_CODE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")

        /** The confirm token: the file's SHA-256, hashed once more with the command's name, so an apply is for the file the dry run judged. */
        fun token(fileSha256: String): String =
            MessageDigest.getInstance("SHA-256").digest("aron-packshot-load-v1|$fileSha256".toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /**
         * A UUID-v4-shaped asset id from the file's SHA-256: its first 128 bits with the version nibble 4 and the variant bits 10 (the same derivation as
         * `asset_id_for` of `tools/data/load_packshots.py`), so the same bytes give the same id on either path.
         */
        fun assetIdFor(sha256: ByteArray): UUID {
            require(sha256.size == 32) { "sha256 must be 32 bytes" }
            val b = sha256.copyOf(16)
            b[6] = ((b[6].toInt() and 0x0F) or 0x40).toByte()
            b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
            val bb = ByteBuffer.wrap(b)
            return UUID(bb.long, bb.long)
        }

        /**
         * Why these bytes are not an acceptable pack picture, as a code of ours, or null. 1 byte to 300 KB (a read of exactly the cap plus one byte is "too large"),
         * `FFD8FF`, EOI, a complete marker walk with a frame header, a long edge of 1 to [MAX_EDGE_PX] pixels, no metadata segment but the plain JFIF header.
         */
        internal fun problem(data: ByteArray): String? {
            if (data.isEmpty()) return "empty"
            if (data.size > IMAGE_CAP_BYTES) return "too_large"
            if (data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte() || data[2] != 0xFF.toByte()) return "not_jpeg"
            if (data[data.size - 2] != 0xFF.toByte() || data[data.size - 1] != 0xD9.toByte()) return "not_jpeg"
            val info = parseJpeg(data) ?: return "not_jpeg"
            if (!info.complete || info.width <= 0 || info.height <= 0) return "not_jpeg"
            if (maxOf(info.width, info.height) > MAX_EDGE_PX) return "bad_dimensions"
            if (info.segments.any { it != "jfif" }) return "has_metadata"
            return null
        }

        internal class Jpeg(val width: Int, val height: Int, val segments: List<String>, val complete: Boolean)

        private val SOF = setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)

        /** The marker walk of `parse_jpeg` in `tools/data/load_packshots.py` (no pixel decoding); null when a segment is cut off or a marker is wrong. */
        internal fun parseJpeg(d: ByteArray): Jpeg? {
            val n = d.size
            fun u(i: Int) = d[i].toInt() and 0xFF
            var i = 2
            var width = 0
            var height = 0
            val segs = ArrayList<String>()
            var eoi = false
            while (i < n) {
                if (u(i) != 0xFF) return null
                while (i < n && u(i) == 0xFF) i++
                if (i >= n) break
                val m = u(i)
                i++
                if (m == 0xD9) { eoi = true; break }
                if (m == 0x00 || m == 0x01 || m == 0xD8 || m in 0xD0..0xD7) continue
                if (i + 2 > n) return null
                val length = (u(i) shl 8) or u(i + 1)
                if (length < 2 || i + length > n) return null
                val start = i + 2
                val plen = length - 2
                fun starts(prefix: ByteArray): Boolean = plen >= prefix.size && prefix.indices.all { d[start + it] == prefix[it] }
                when {
                    m in SOF && plen >= 5 -> { height = (u(start + 1) shl 8) or u(start + 2); width = (u(start + 3) shl 8) or u(start + 4) }
                    m == 0xE0 -> segs += if (starts(JFIF)) (if (length == 16) "jfif" else "jfif-ext") else "app0"
                    m == 0xE1 -> segs += if (starts(EXIF)) "exif" else if (starts(XMP)) "xmp" else "app1"
                    m == 0xE2 -> segs += if (starts(ICC)) "icc" else "app2"
                    m == 0xED -> segs += "iptc"
                    m == 0xEE -> segs += if (starts(ADOBE)) "adobe" else "app14"
                    m in 0xE0..0xEF -> segs += "app${m - 0xE0}"
                    m == 0xFE -> segs += "comment"
                }
                i += length
                if (m == 0xDA) {
                    // Entropy-coded data runs to the next marker that is neither a stuffed 0xFF00 nor a restart.
                    while (true) {
                        var j = i
                        while (j < n && u(j) != 0xFF) j++
                        if (j >= n || j + 1 >= n) { i = n; break }
                        val nxt = u(j + 1)
                        if (nxt == 0 || nxt in 0xD0..0xD7) { i = j + 2; continue }
                        i = j
                        break
                    }
                }
            }
            return Jpeg(width, height, segs, eoi)
        }

        private val JFIF = byteArrayOf('J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0)
        private val EXIF = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
        private val XMP = "http://ns.adobe.com/xap/".toByteArray(StandardCharsets.US_ASCII)
        private val ICC = "ICC_PROFILE".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0)
        private val ADOBE = "Adobe".toByteArray(StandardCharsets.US_ASCII)
    }
}
