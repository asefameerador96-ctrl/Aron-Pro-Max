package com.aktcl.aron.backend.masterdata.product

import com.aktcl.aron.backend.masterdata.AccountsException
import com.aktcl.aron.backend.masterdata.auditObj
import com.aktcl.aron.backend.masterdata.bumpListVersion
import com.aktcl.aron.backend.masterdata.loader.MasterLoadCommand
import com.aktcl.aron.backend.platform.AronClock
import com.aktcl.aron.backend.platform.AuditLog
import com.aktcl.aron.backend.platform.Database
import org.jdbi.v3.core.Handle
import java.io.BufferedReader
import java.io.Reader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Bulk load of the product tree, the SKUs and their current prices from `products.csv` (the file `tools/data/build_product_inputs.py` writes): the ops command
 * `product-load`. It writes what the admin APIs write (`/v1/admin/product-nodes`, `/v1/admin/skus`, `/v1/admin/prices`), in the same tables, with the same audit rows
 * (`product_node`, `sku`, `sku_price`, `price_batch`, `cfg_version`; via `job`), and the master-history triggers record the periods.
 *
 *  - **dry run by default; apply needs `confirm`** = the token the dry run printed (it binds the file and the business date). A dry run runs the whole load
 *    in one transaction against the real constraints and rolls it back.
 *  - **idempotent**: the tree is matched by name within its parent (case-insensitive, as the unique index), SKUs by code; a second run of the same file
 *    creates and changes nothing, and a price gets a new effective row only when its value differs from the one in force on the business date.
 *  - **rows are rejected one by one** with a code of ours (counted by code, no value is ever printed); the other rows load.
 *  - **prices** are integer milli-taka of ONE base unit (`per_base_qty` 1), exactly as the file says. They go through ONE `app.price_batch` per 1000 rows,
 *    attributed to `aron.system`, stored as `published` without a second approver: the owner's approval of the run in GitHub is the approval, as for
 *    `final-config` (ConfigService.applyByOps). The price-list version is bumped by the same function the admin publish uses.
 *  - a SKU keeps its name once created (an admin may have improved it); category and unit of an existing SKU are never changed (the row is rejected instead).
 */
class ProductLoader(private val db: Database, private val clock: AronClock = AronClock.SYSTEM) {
    class Args(val file: Path, val apply: Boolean = false, val confirm: String? = null, val businessDate: LocalDate? = null)

    class Counts { var created = 0; var updated = 0; var unchanged = 0 }

    class Result(
        val dryRun: Boolean, val fileSha256: String, val businessDate: LocalDate, val token: String, val rows: Int,
        /** Row rejection code to the number of rows that have it. */
        val rejects: Map<String, Int>,
        /** `category`, `segment`, `brand`, `variant`, `sku`, `price`. */
        val entities: Map<String, Counts>,
        val priceBatches: Int,
        /** Counts that do not stop a row: `price_start_conflict`. */
        val notes: Map<String, Int>,
    ) {
        val rowsRejected: Int get() = rejects.values.sum()
    }

    private class Dry(val result: Result) : RuntimeException(null, null, false, false)

    private class Valid(
        val no: Int, val code: String, val shortName: String, val category: String, val segment: String, val brand: String, val variant: String,
        val categoryCode: String, val packSize: Int, val packType: String?, val sort: Int, val status: String, val prices: Map<String, Long>,
    )

    private class ExistingSku(val id: Long, val variantId: Long, val categoryCode: String, val shortName: String, val packSize: Int, val packType: String?, val sort: Int, val status: String)

    fun run(a: Args): Result {
        fun refuse(msg: String): Nothing = throw AccountsException(msg)
        if (!Files.isRegularFile(a.file)) refuse("the products file is not a file")
        val today = clock.now().atZone(ZoneId.of("Asia/Dhaka")).toLocalDate()
        val date = a.businessDate ?: today
        if (date.isBefore(today)) refuse("the business date must be today (Dhaka) or later")
        val sha = MasterLoadCommand.sha256(a.file)
        val token = token(sha, date)
        if (a.apply) {
            val given = a.confirm?.trim()?.lowercase().orEmpty()
            if (given.isEmpty()) refuse("apply needs the confirm token the dry run printed")
            if (!MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) refuse("the confirm token does not match this file and date: run the dry run again; nothing was changed")
        }
        val rows = Files.newBufferedReader(a.file, StandardCharsets.UTF_8).use { parse(it) }
        return try {
            db.jdbi.inTransaction<Result, Exception> { h ->
                h.execute("SELECT pg_advisory_xact_lock($LOCK_KEY)")
                val r = load(h, rows, date, sha, token, a.apply)
                // A dry run did every write against the real constraints; the exception rolls them all back.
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

    // ---- the load ----------------------------------------------------------------------------------------------------------------------------

    private fun load(h: Handle, rows: List<Row>, date: LocalDate, sha: String, token: String, apply: Boolean): Result {
        val rejects = sortedMapOf<String, Int>()
        val notes = sortedMapOf<String, Int>()
        fun reject(code: String) { rejects.merge(code, 1, Int::plus) }
        val sys = h.createQuery("SELECT id FROM app.app_user WHERE username = 'aron.system'").mapTo(Long::class.java).one()

        val valid = ArrayList<Valid>()
        val seen = HashSet<String>()
        for (r in rows) {
            val v = validate(r)
            when {
                v is String -> reject(v)
                !seen.add((v as Valid).code) -> reject("sku_code_duplicate")
                else -> valid += v
            }
        }
        val existing = HashMap<String, ExistingSku>()
        for (part in valid.map { it.code }.chunked(1000)) {
            h.createQuery("SELECT id, code, variant_id, category_code, short_name, base_per_pack, pack_type, sort, status FROM app.sku WHERE code = ANY(:c)")
                .bindArray("c", String::class.java, part).map { rs, _ ->
                    rs.getString("code") to ExistingSku(
                        rs.getLong("id"), rs.getLong("variant_id"), rs.getString("category_code"), rs.getString("short_name"), rs.getInt("base_per_pack"),
                        rs.getString("pack_type"), rs.getInt("sort"), rs.getString("status"),
                    )
                }.list().forEach { (c, e) -> existing[c] = e }
        }
        val usable = valid.filter { v ->
            val e = existing[v.code]
            if (e != null && e.categoryCode != v.categoryCode) { reject("sku_category_differs"); false } else true
        }

        val entities = linkedMapOf("category" to Counts(), "segment" to Counts(), "brand" to Counts(), "variant" to Counts(), "sku" to Counts(), "price" to Counts())

        // The tree, level by level; the sort of a node is the smallest sort beneath it.
        val nodeIds = HashMap<List<String>, Long>()
        fun node(level: String, path: List<String>, parentKey: List<String>?, sort: Int): Long = nodeIds.getOrPut(path.map { it.lowercase() }) {
            val parent = parentKey?.let { nodeIds.getValue(it.map { s -> s.lowercase() }) }
            val name = path.last()
            val c = entities.getValue(level)
            val cur = h.createQuery("SELECT id, sort FROM app.product_node WHERE level = :l AND coalesce(parent_id, 0) = :p AND lower(name) = lower(:n)")
                .bind("l", level).bind("p", parent ?: 0L).bind("n", name).map { rs, _ -> rs.getLong(1) to rs.getInt(2) }.findOne().orElse(null)
            if (cur == null) {
                val id = h.createQuery("INSERT INTO app.product_node (level, parent_id, name, sort, created_by, updated_by) VALUES (:l, :p, :n, :s, :by, :by) RETURNING id")
                    .bind("l", level).bind("p", parent).bind("n", name).bind("s", sort).bind("by", sys).mapTo(Long::class.java).one()
                AuditLog.write(h, null, "product_node", id.toString(), "create", null, auditObj("level" to level, "parent_id" to parent, "name" to name, "sort" to sort), "product load", null, via = "job")
                c.created++
                id
            } else {
                if (cur.second != sort) {
                    h.createUpdate("UPDATE app.product_node SET sort = :s, updated_by = :by WHERE id = :i").bind("s", sort).bind("by", sys).bind("i", cur.first).execute()
                    AuditLog.write(h, null, "product_node", cur.first.toString(), "update", auditObj("sort" to cur.second), auditObj("sort" to sort), "product load", null, via = "job")
                    c.updated++
                } else c.unchanged++
                cur.first
            }
        }
        fun minSort(pred: (Valid) -> Boolean) = usable.filter(pred).minOf { it.sort }
        for (v in usable.sortedBy { it.sort }) {
            val cat = listOf(v.category)
            val seg = cat + v.segment
            val brand = seg + v.brand
            val variant = brand + v.variant
            node("category", cat, null, minSort { it.category.equals(v.category, true) })
            node("segment", seg, cat, minSort { it.category.equals(v.category, true) && it.segment.equals(v.segment, true) })
            node("brand", brand, seg, minSort { it.category.equals(v.category, true) && it.segment.equals(v.segment, true) && it.brand.equals(v.brand, true) })
            node("variant", variant, brand, minSort { it.category.equals(v.category, true) && it.segment.equals(v.segment, true) && it.brand.equals(v.brand, true) && it.variant.equals(v.variant, true) })
        }

        // The SKUs.
        class PriceRow(val skuId: Long, val type: String, val amount: Long)
        val priceRows = ArrayList<PriceRow>()
        for (v in usable) {
            val variantId = nodeIds.getValue(listOf(v.category, v.segment, v.brand, v.variant).map { it.lowercase() })
            val cur = existing[v.code]
            val c = entities.getValue("sku")
            val skuId: Long
            if (cur == null) {
                skuId = h.createQuery(
                    "INSERT INTO app.sku (code, variant_id, category_code, name, short_name, base_unit, base_per_pack, entry_unit_default, pack_type, sort, status, created_by, updated_by) " +
                        "VALUES (:code, :v, :cat, :n, :n, :bu, :pp, 'pack', :pt, :s, :st, :by, :by) RETURNING id",
                ).bind("code", v.code).bind("v", variantId).bind("cat", v.categoryCode).bind("n", v.shortName).bind("bu", BASE_UNIT.getValue(v.categoryCode)).bind("pp", v.packSize)
                    .bind("pt", v.packType).bind("s", v.sort).bind("st", v.status).bind("by", sys).mapTo(Long::class.java).one()
                AuditLog.write(
                    h, null, "sku", skuId.toString(), "create", null,
                    auditObj("code" to v.code, "variant_id" to variantId, "category_code" to v.categoryCode, "short_name" to v.shortName, "base_per_pack" to v.packSize, "pack_type" to v.packType, "sort" to v.sort, "status" to v.status),
                    "product load", null, via = "job",
                )
                c.created++
            } else {
                skuId = cur.id
                val set = mutableListOf<String>(); val before = ArrayList<Pair<String, Any?>>(); val after = ArrayList<Pair<String, Any?>>()
                fun diff(col: String, old: Any?, new: Any?) { if (old != new) { set += "$col = :$col"; before += col to old; after += col to new } }
                diff("variant_id", cur.variantId, variantId); diff("short_name", cur.shortName, v.shortName); diff("base_per_pack", cur.packSize, v.packSize)
                diff("pack_type", cur.packType, v.packType); diff("sort", cur.sort, v.sort); diff("status", cur.status, v.status)
                if (set.isEmpty()) c.unchanged++ else {
                    val q = h.createUpdate("UPDATE app.sku SET ${set.joinToString(", ")}, updated_by = :by WHERE id = :id").bind("by", sys).bind("id", skuId)
                    after.forEach { (k, x) -> q.bindByType(k, x, if (x is Int) Int::class.javaObjectType else if (x is Long) Long::class.javaObjectType else String::class.java) }
                    q.execute()
                    AuditLog.write(h, null, "sku", skuId.toString(), "update", auditObj(*before.toTypedArray()), auditObj(*after.toTypedArray()), "product load", null, via = "job")
                    c.updated++
                }
            }
            for ((type, amount) in v.prices) priceRows += PriceRow(skuId, type, amount)
        }

        // The prices: only what differs from the price in force on the business date; one batch per 1000 rows.
        val pc = entities.getValue("price")
        val changed = ArrayList<PriceRow>()
        for (p in priceRows) {
            val open = h.createQuery(
                "SELECT amount_mtk, per_base_qty, valid_from, valid_to FROM app.sku_price WHERE sku_id = :s AND price_type = :t AND (valid_to IS NULL OR valid_to > :d) ORDER BY valid_from",
            ).bind("s", p.skuId).bind("t", p.type).bind("d", date).map { rs, _ ->
                arrayOf<Any>(rs.getLong(1), rs.getInt(2), rs.getObject(3, LocalDate::class.java))
            }.list()
            val inForce = open.firstOrNull { !(it[2] as LocalDate).isAfter(date) }
            when {
                open.any { (it[2] as LocalDate).isAfter(date) } -> notes.merge("price_start_conflict", 1, Int::plus)
                // A price whose start is the business date itself is not closed and re-opened: a different value on the same day is a conflict, an equal one unchanged.
                inForce != null && inForce[0] == p.amount && inForce[1] == 1 -> pc.unchanged++
                inForce != null && inForce[2] == date -> notes.merge("price_start_conflict", 1, Int::plus)
                else -> changed += p
            }
        }
        var batches = 0
        for (chunk in changed.chunked(1000)) {
            val uuid = UUID.randomUUID()
            val canonical = date.toString() + "\n" + chunk.sortedWith(compareBy({ it.skuId }, { it.type })).joinToString("\n") { "${it.skuId}|${it.type}|${it.amount}|1" }
            val fp = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
            val json = chunk.joinToString(",", "[", "]") { """{"sku_id":${it.skuId},"price_type":"${it.type}","amount_mtk":${it.amount},"per_base_qty":1}""" }
            h.createUpdate(
                "INSERT INTO app.price_batch (batch_uuid, status, valid_from, fingerprint, price_rows, row_count, change_reason, backdate, submitted_by, submitted_at, decision_note) " +
                    "VALUES (:b, 'published', :f, :fp, CAST(:r AS jsonb), :n, :why, false, :by, now(), :note)",
            ).bind("b", uuid).bind("f", date).bind("fp", fp).bind("r", json).bind("n", chunk.size).bind("why", REASON).bind("by", sys).bind("note", NOTE).execute()
            for (p in chunk.sortedWith(compareBy({ it.skuId }, { it.type }))) {
                val open = h.createQuery("SELECT id, amount_mtk, per_base_qty, valid_from FROM app.sku_price WHERE sku_id = :s AND price_type = :t AND valid_to IS NULL FOR UPDATE")
                    .bind("s", p.skuId).bind("t", p.type).map { rs, _ -> arrayOf<Any>(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getObject(4, LocalDate::class.java)) }.findOne().orElse(null)
                if (open != null) h.createUpdate("UPDATE app.sku_price SET valid_to = :d WHERE id = :i").bind("d", date).bind("i", open[0] as Long).execute()
                val id = h.createQuery(
                    "INSERT INTO app.sku_price (sku_id, price_type, amount_mtk, per_base_qty, valid_from, publish_batch_uuid, created_by) VALUES (:s, :t, :a, 1, :d, :b, :by) RETURNING id",
                ).bind("s", p.skuId).bind("t", p.type).bind("a", p.amount).bind("d", date).bind("b", uuid).bind("by", sys).mapTo(Long::class.java).one()
                AuditLog.write(
                    h, null, "sku_price", id.toString(), "publish",
                    open?.let { auditObj("id" to it[0], "amount_mtk" to it[1], "per_base_qty" to it[2], "valid_from" to it[3].toString(), "valid_to" to null) },
                    auditObj("amount_mtk" to p.amount, "per_base_qty" to 1, "valid_from" to date.toString(), "sku_id" to p.skuId, "price_type" to p.type, "batch_uuid" to uuid.toString()),
                    REASON, null, via = "job",
                )
                if (open != null) pc.updated++ else pc.created++
            }
            val version = bumpListVersion(h, null, sys, clock, uuid, REASON, via = "job")
            h.createUpdate("UPDATE app.price_batch SET price_list_version = :v, updated_at = now() WHERE batch_uuid = :b").bind("v", version).bind("b", uuid).execute()
            AuditLog.write(h, null, "price_batch", uuid.toString(), "publish", null, auditObj("status" to "published", "valid_from" to date.toString(), "rows" to chunk.size, "price_list_version" to version), REASON, null, via = "job")
            batches++
        }

        if (apply) {
            AuditLog.write(
                h, null, "product_load", sha, "product.load", null,
                auditObj("file_sha256" to sha, "business_date" to date.toString(), "rows" to rows.size, "rejected" to rejects.values.sum(), "skus_created" to entities.getValue("sku").created, "price_batches" to batches),
                "product load", null, via = "job",
            )
        }
        return Result(!apply, sha, date, token, rows.size, rejects, entities, batches, notes)
    }

    // ---- validation --------------------------------------------------------------------------------------------------------------------------

    /** A [Valid] row, or the rejection code (a String) of ours. */
    private fun validate(r: Row): Any {
        if (!r.wellFormed) return "cells"
        val code = r["sku_code"]
        if (!SKU_CODE.matches(code)) return "sku_code_pattern"
        val category = r["category"]; val segment = r["segment"]; val brand = r["brand"]; val variant = r["variant"]
        val categoryCode = category.lowercase().takeIf { it in BASE_UNIT }
            ?: return "category_unknown"
        if (listOf(category, segment, brand, variant).any { it.length !in 1..120 }) return "tree_name_length"
        val shortName = r["short_name"]
        if (shortName.length !in 1..20) return "short_name_length"
        val packSize = r["pack_size"].takeIf { INT.matches(it) }?.toIntOrNull()?.takeIf { it in 1..1000 } ?: return "pack_size_range"
        if (categoryCode == "match" && packSize != 1) return "pack_size_match"
        val packType = r["pack_type"].ifEmpty { null }
        if (packType != null && packType.length > 40) return "pack_type_length"
        val sort = r["sort"].takeIf { SIGNED.matches(it) }?.toIntOrNull()?.takeIf { it in -1_000_000..1_000_000 } ?: return "sort_range"
        val status = r["status"].lowercase().takeIf { it == "active" || it == "inactive" } ?: return "status_invalid"
        val prices = LinkedHashMap<String, Long>()
        for ((col, type) in PRICE_COLUMNS) {
            val cell = r[col]
            if (cell.isEmpty()) continue
            // 15 digits of milli-taka is far above any price and far below the range of a bigint.
            val amount = cell.takeIf { AMOUNT.matches(it) }?.toLongOrNull() ?: return "price_invalid"
            prices[type] = amount
        }
        if (status == "inactive" && prices.isNotEmpty()) return "inactive_with_price"
        if (status == "active" && "outlet" !in prices) return "active_without_outlet_price"
        return Valid(r.no, code, shortName, category, segment, brand, variant, categoryCode, packSize, packType, sort, status, prices)
    }

    // ---- the file ----------------------------------------------------------------------------------------------------------------------------

    class Row(val no: Int, private val cells: List<String>, private val index: Map<String, Int>, expectedCells: Int) {
        val wellFormed: Boolean = cells.size == expectedCells
        operator fun get(column: String): String = index[column]?.let { cells.getOrNull(it) }?.trim().orEmpty()
        override fun toString(): String = "Row($no)"
    }

    private fun parse(reader: Reader): List<Row> {
        val r = BufferedReader(reader, 1 shl 16)
        val header = readRecord(r)?.map { it.trim().removePrefix(BOM).trim().lowercase() } ?: throw AccountsException("the products file is empty")
        if (header != COLUMNS) throw AccountsException("the products file does not have the expected header: ${COLUMNS.joinToString(",")}")
        val index = header.mapIndexed { i, h -> h to i }.toMap()
        val rows = ArrayList<Row>()
        while (true) {
            val cells = readRecord(r) ?: break
            if (cells.all { it.isBlank() }) continue
            if (rows.size >= MAX_ROWS) throw AccountsException("the products file has more than $MAX_ROWS rows")
            rows += Row(rows.size + 1, cells, index, header.size)
        }
        return rows
    }

    /** One CSV record (quoted fields, doubled quotes, embedded commas, CRLF); null at the end of the file. */
    private fun readRecord(r: BufferedReader): List<String>? {
        val out = ArrayList<String>(16)
        val cell = StringBuilder()
        var quoted = false
        var any = false
        while (true) {
            val c = r.read()
            if (c < 0) return if (any || out.isNotEmpty() || cell.isNotEmpty()) out.also { it.add(cell.toString()) } else null
            any = true
            val ch = c.toChar()
            when {
                quoted && ch == '"' -> {
                    r.mark(1)
                    val n = r.read()
                    if (n >= 0 && n.toChar() == '"') cell.append('"') else { quoted = false; if (n >= 0) r.reset() }
                }
                quoted -> cell.append(ch)
                ch == '"' && cell.isEmpty() -> quoted = true
                ch == ',' -> { out.add(cell.toString()); cell.setLength(0) }
                ch == '\r' -> Unit
                ch == '\n' -> { out.add(cell.toString()); return out }
                else -> cell.append(ch)
            }
        }
    }

    /** The only things taken from a database failure: its SQLSTATE and constraint NAME. Never its message or cause (they echo the row). */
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
        return AccountsException("the product load failed (${e.javaClass.simpleName}, SQLSTATE ${state ?: "none"}, constraint ${constraint ?: "none"}); nothing was applied")
    }

    companion object {
        val COLUMNS = listOf(
            "sku_code", "short_name", "category", "segment", "brand", "variant", "pack_size", "pack_type", "sort", "status",
            "outlet_price_mtk", "cc_price_mtk", "distributor_price_mtk", "reporting_price_mtk",
        )
        /** The price columns of the file and the `app.sku_price.price_type` each one is. The NTO price is not loaded. */
        internal val PRICE_COLUMNS = listOf("outlet_price_mtk" to "outlet", "cc_price_mtk" to "cc", "distributor_price_mtk" to "distributor", "reporting_price_mtk" to "reporting")
        internal val BASE_UNIT = mapOf("cigarette" to "stick", "bidi" to "stick", "lighter" to "piece", "match" to "dozen")
        private val BOM = 0xFEFF.toChar().toString()
        const val MAX_ROWS = 5_000
        /** One product load at a time (transaction-level advisory lock). */
        const val LOCK_KEY = 7204190232L
        private const val REASON = "product load from the owner's product master (ops run)"
        private const val NOTE = "owner-approved ops run (product-load); published without a second approver"
        private val SKU_CODE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")
        private val INT = Regex("^[0-9]{1,5}$")
        private val SIGNED = Regex("^-?[0-9]{1,7}$")
        private val AMOUNT = Regex("^[0-9]{1,15}$")

        /** The confirm token: the file and the business date, hashed once more, so an apply is for the file and day the dry run judged. */
        fun token(fileSha256: String, date: LocalDate): String =
            MessageDigest.getInstance("SHA-256").digest("aron-product-load-v1|$fileSha256|$date".toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
