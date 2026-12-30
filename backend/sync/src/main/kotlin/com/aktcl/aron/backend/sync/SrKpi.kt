package com.aktcl.aron.backend.sync

import com.aktcl.aron.backend.platform.kpi.KpiMeasures
import com.aktcl.aron.backend.platform.kpi.KpiRegistry
import com.aktcl.aron.backend.platform.kpi.KpiView
import com.aktcl.aron.backend.platform.wire
import com.aktcl.aron.contract.Role
import com.aktcl.aron.rules.Percent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jdbi.v3.core.Handle
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/**
 * The brand-wise KPI of the SR app (lane T-KPI1, N-5; screens 60 and 61; design docs/status/sr-targets-server.md s3, D-TKPI-05, D-TKPI-06).
 * Per assigned route and the Dhaka month of the bundle date:
 * - brand volume target = the sum of `app.route_monthly_target` over the brand's SKUs (one source with screen 10); brand memo target and
 *   allocated KPI from `app.route_brand_kpi_target`; month allocation and the CPR block from `app.route_kpi_month`;
 * - achievement = the route's accepted memos read straight from `app.memo` / `app.memo_line` ([SrMemoFigures]; sold quantity of sale lines, and memos with a sale line of the
 *   brand, once per memo) of the business dates from the 1st up to and including `through_date` (the last CLOSED day at build time: the bundle date minus one day, or yesterday for a bundle built ahead); today is never in a server figure (same rule
 *   as [SrTargets]). BRAND RULE: one hierarchy, the CURRENT product tree (sku -> variant -> brand) for the target AND the achievement; the dashboards use the as-was brand
 *   (`dw.v_dim_product_history`), so the two differ only for a SKU whose brand changed inside the month. A SKU with no brand has no brand row (its volume is still in `by_pack`
 *   of a BLM category, and in `achievement_mtd`);
 * - totals are SUMS of the brand rows (tested with the screenshot's rows 119 and 146, memo achievement 90 and 68: 75.63% and 46.58%; the screenshot's full
 *   totals 1,102 and 397 are NOT reproduced by a test, the claim of D-TKPI-06 is withdrawn in D-TKPI-10); the volume totals count the cigarette brands only, the
 *   bidi, lighter and match volume is the `categories` list (BLM rows), each brand and category also by pack size (`by_pack`, base units);
 * - percentages are integer basis points, rounded once, null when the target is 0 (the screenshot's dash);
 * - `achieved_mtk`, `achievement_bp` and each brand's `kpi_today_mtk` are null here; [SrKpiStored] fills them in a month the KPI engine calculated.
 * WHAT IS SHOWN IS DATA (lane kpi-registry, D-KPI-REG-01): the definitions in force on the bundle date ([KpiRegistry], `app.kpi_def_version`) say which of the members exist for the
 * [audience] role (brand rows, volume total, memo total, the category rows with their order, the month allocation, the CPR block), which categories, brands and SKUs the volume total
 * counts, which brands the memo total sums and which brand rows are listed. The seeded definitions (V0314) are exactly what this code did before: volume total = cigarette SKUs,
 * memo total = the sum of all brand rows, category rows bidi, lighter and match in that order, everything shown to every role. The measures are the fixed catalogue
 * [KpiMeasures]; nothing here evaluates an expression from the portal.
 * Never accepts a client id; only the routes the bundle was built for are read.
 */
object SrKpi {
    private const val MAX_BRANDS = 200

    fun load(
        h: Handle, routeIds: Collection<Long>, date: LocalDate, through: LocalDate,
        figures: Map<Long, SrMemoFigures.Figures> = SrMemoFigures.forRoutes(h, routeIds, YearMonth.from(date).atDay(1), through),
        dim: SrMemoFigures.Dim = SrMemoFigures.dim(h),
        audience: Role = Role.SR,
        defs: KpiView = KpiRegistry.view(h, date, audience),
    ): Map<Long, JsonObject> = loadFrom(h, routeIds, date, through, figures.mapValues { SrMemoFigures.achieved(it.value, dim) }, dim, defs)

    /** The same members from achievement figures that are already summed ([SrMemoFigures.stored] for the dashboard). */
    fun loadFrom(
        h: Handle, routeIds: Collection<Long>, date: LocalDate, through: LocalDate, figures: Map<Long, SrMemoFigures.Achieved>, dim: SrMemoFigures.Dim, defs: KpiView,
    ): Map<Long, JsonObject> {
        if (routeIds.isEmpty()) return emptyMap()
        val month = YearMonth.from(date)
        val first = month.atDay(1)
        val ids = routeIds.toList()

        class Brand(val id: Long) {
            var volTarget = 0L; var volAchieved = 0L; var memoTarget = 0L; var memoAchieved = 0L; var alloc = 0L
            val catTarget = HashMap<String, Long>(); val catAchieved = HashMap<String, Long>()   // per SKU category: the volume TOTAL counts the categories its definition names (seed: cigarette only), by the SKU's own category
            fun any() = volTarget > 0 || volAchieved > 0 || memoTarget > 0 || memoAchieved > 0 || alloc > 0
        }
        val brands = HashMap<Long, MutableMap<Long, Brand>>()
        fun brand(route: Long, id: Long) = brands.getOrPut(route) { LinkedHashMap() }.getOrPut(id) { Brand(id) }

        h.createQuery(
            """
            SELECT t.route_id, b.id, s.category_code, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id
              JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id
             WHERE t.route_id = ANY(:r) AND t.month = :m GROUP BY t.route_id, b.id, s.category_code
            """,
        ).bindArray("r", Long::class.javaObjectType, ids).bind("m", first).map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4)) }.list().forEach {
            val b = brand(it[0] as Long, it[1] as Long); b.volTarget += it[3] as Long; b.catTarget.merge(it[2] as String, it[3] as Long, Long::plus)
        }
        h.createQuery("SELECT route_id, brand_id, memo_target, kpi_alloc_mtk FROM app.route_brand_kpi_target WHERE route_id = ANY(:r) AND month = :m")
            .bindArray("r", Long::class.javaObjectType, ids).bind("m", first).map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)) }.list().forEach {
                val b = brand(it[0], it[1]); b.memoTarget = it[2]; b.alloc = it[3]
            }
        // Achievement from the route's accepted memos ([SrMemoFigures]) grouped by the CURRENT tree (one hierarchy: the targets above use it too). A SKU without a brand has no brand row.
        for ((route, f) in figures) {
            for ((skuId, qty) in f.skuQty) {
                val sku = dim.skus[skuId] ?: continue
                val brandId = sku.brandId ?: continue
                val b = brand(route, brandId); b.volAchieved += qty
                sku.category?.let { c -> b.catAchieved.merge(c, qty, Long::plus) }
            }
            f.brandMemos.forEach { (brandId, n) -> brand(route, brandId).memoAchieved = n }
        }
        // BLM rows: volume by category for bidi, lighter and match (screen 60; vendor BLM = Bidi, Lighter, Match, D-OWNER-FOLLOW-APSIS-01 row 60); the target is the route's SKU targets of the category.
        // The category rows come from the registry (the visible `category_volume` definitions: one category each, in display order); the seed is bidi, lighter, match.
        val rowCategories = defs.categoryRows()
        val rowCodes = rowCategories.map { it.first }
        val categories = HashMap<Long, MutableMap<String, LongArray>>()
        fun cat(route: Long, code: String) = categories.getOrPut(route) { LinkedHashMap() }.getOrPut(code) { LongArray(2) }
        if (rowCodes.isNotEmpty()) h.createQuery(
            "SELECT t.route_id, s.category_code, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id WHERE t.route_id = ANY(:r) AND t.month = :m AND s.category_code = ANY(:c) GROUP BY 1, 2",
        ).bindArray("r", Long::class.javaObjectType, ids).bind("m", first).bindArray("c", String::class.java, rowCodes).map { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getLong(3)) }.list().forEach { cat(it.first, it.second)[0] = it.third }
        for ((route, f) in figures) for ((skuId, qty) in f.skuQty) {
            val c = dim.skus[skuId]?.category ?: continue
            if (qty == 0L) continue   // a free-only line is not a sale: it must not create a category row (and so a `kpi` member) of its own
            if (c in rowCodes) cat(route, c)[1] += qty
        }

        // Per pack size (owner rule 5: the phone shows packets, and a stick sum of 20s and 10s cannot be turned into packets): target and achieved of every brand and
        // BLM category by `base_per_pack` of the SKUs, base units, from the same two sources as the sums above (review, D-TKPI-10).
        // Each entry is keyed by (category, pack size): a brand whose SKUs mix categories (a 20s cigarette and a match SKU, both `base_per_pack` 1) must not put sticks and dozens in one entry, so every
        // entry says which SKU category it counts (`category_code`, additive: sr-kpi-by-pack-category). A SKU of an inactive or discontinued variant is read from the same unfiltered SKU table, so its target
        // and sales are counted and labelled exactly like any other.
        class PackKey(val category: String, val pack: Int) : Comparable<PackKey> {
            override fun compareTo(other: PackKey) = compareValuesBy(this, other, { it.category }, { it.pack })
            override fun equals(other: Any?) = other is PackKey && other.category == category && other.pack == pack
            override fun hashCode() = category.hashCode() * 31 + pack
        }
        val brandPacks = HashMap<Pair<Long, Long>, MutableMap<PackKey, LongArray>>(); val catPacks = HashMap<Pair<Long, String>, MutableMap<PackKey, LongArray>>()
        fun packOf(m: MutableMap<Pair<Long, Long>, MutableMap<PackKey, LongArray>>, route: Long, brand: Long, key: PackKey) = m.getOrPut(route to brand) { java.util.TreeMap() }.getOrPut(key) { LongArray(2) }
        h.createQuery(
            """
            SELECT t.route_id, b.id, s.category_code, s.base_per_pack, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id
              JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id
             WHERE t.route_id = ANY(:r) AND t.month = :m GROUP BY t.route_id, b.id, s.category_code, s.base_per_pack
            """,
        ).bindArray("r", Long::class.javaObjectType, ids).bind("m", first).map { rs, _ -> listOf(rs.getLong(1), rs.getLong(2), PackKey(checkNotNull(rs.getString(3)) { "app.sku.category_code is NOT NULL: a SKU without a category cannot reach by_pack" }, rs.getInt(4)), rs.getLong(5)) }.list()
            .forEach { packOf(brandPacks, it[0] as Long, it[1] as Long, it[2] as PackKey)[0] = it[3] as Long }
        for ((route, f) in figures) for ((skuId, qty) in f.skuQty) {
            val sku = dim.skus[skuId] ?: continue
            if (sku.brandId != null && qty != 0L) packOf(brandPacks, route, sku.brandId, PackKey(checkNotNull(sku.category) { "SKU $skuId has no category_code (the column is NOT NULL)" }, sku.basePerPack))[1] += qty
        }
        h.createQuery(
            "SELECT t.route_id, s.category_code, s.base_per_pack, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id WHERE t.route_id = ANY(:r) AND t.month = :m AND s.category_code = ANY(:c) GROUP BY 1, 2, 3",
        ).bindArray("r", Long::class.javaObjectType, ids).bind("m", first).bindArray("c", String::class.java, rowCodes).map { rs, _ -> listOf(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getLong(4)) }.list().forEach {
            catPacks.getOrPut((it[0] as Long) to (it[1] as String)) { java.util.TreeMap() }.getOrPut(PackKey(it[1] as String, it[2] as Int)) { LongArray(2) }[0] = it[3] as Long
        }
        for ((route, f) in figures) for ((skuId, qty) in f.skuQty) {
            val sku = dim.skus[skuId] ?: continue
            val c = sku.category
            if (c != null && c in rowCodes && qty != 0L) catPacks.getOrPut(route to c) { java.util.TreeMap() }.getOrPut(PackKey(c, sku.basePerPack)) { LongArray(2) }[1] += qty
        }
        fun packsJson(m: Map<PackKey, LongArray>?) = buildJsonArray {
            m.orEmpty().forEach { (key, v) -> if (v[0] > 0 || v[1] > 0) add(buildJsonObject { put("pack_factor", key.pack); put("category_code", key.category); put("target", v[0]); put("achieved", v[1]) }) }
        }

        val monthRows = h.createQuery("SELECT route_id, kpi_alloc_mtk, cpr_target_bp, cpr_alloc_mtk FROM app.route_kpi_month WHERE route_id = ANY(:r) AND month = :m")
            .bindArray("r", Long::class.javaObjectType, ids).bind("m", first)
            .map { rs, _ -> rs.getLong(1) to Triple(rs.getLong(2), rs.getObject(3) as Int?, rs.getObject(4) as Long?) }.list().toMap()

        fun bp(a: Long, t: Long): Long? = Percent.bp(a, t)
        val volDef = defs.single(KpiMeasures.VOLUME_TOTAL); val memoDef = defs.single(KpiMeasures.MEMO_TOTAL); val brandsDef = defs.single(KpiMeasures.BRAND_ROWS)
        val allocDef = defs.single(KpiMeasures.MONTH_ALLOCATION); val cprDef = defs.single(KpiMeasures.CPR_BLOCK)
        // The volume total of a definition with a SKU list: the SKUs' own targets and sales, further cut by the definition's brand and category filters (a SKU without a brand has no brand row and is not counted).
        val vBrands = volDef?.filters?.brandIds; val vCats = volDef?.filters?.categoryCodes; val vSkus = volDef?.filters?.skuIds
        fun volAccepts(brandId: Long?, category: String?) = brandId != null && (vBrands?.contains(brandId) ?: true) && (vCats?.let { category != null && category in it } ?: true)
        val skuVol = HashMap<Long, LongArray>()
        if (volDef != null && vSkus != null) {
            h.createQuery(
                """
                SELECT t.route_id, s.id, b.id, s.category_code, sum(t.qty_base) FROM app.route_monthly_target t JOIN app.sku s ON s.id = t.sku_id
                  JOIN app.product_node v ON v.id = s.variant_id JOIN app.product_node b ON b.id = v.parent_id
                 WHERE t.route_id = ANY(:r) AND t.month = :m AND s.id = ANY(:s) GROUP BY t.route_id, s.id, b.id, s.category_code
                """,
            ).bindArray("r", Long::class.javaObjectType, ids).bind("m", first).bindArray("s", Long::class.javaObjectType, vSkus.toList())
                .map { rs, _ -> listOf(rs.getLong(1), rs.getLong(3), rs.getString(4), rs.getLong(5)) }.list().forEach {
                    if (volAccepts(it[1] as Long, it[2] as String)) skuVol.getOrPut(it[0] as Long) { LongArray(2) }[0] += it[3] as Long
                }
            for ((route, f) in figures) for ((skuId, qty) in f.skuQty) {
                if (skuId !in vSkus) continue
                val sku = dim.skus[skuId] ?: continue
                if (volAccepts(sku.brandId, sku.category)) skuVol.getOrPut(route) { LongArray(2) }[1] += qty
            }
        }
        // A route with no KPI data at all (no brand rows, no month row, no category target or sale) has no `kpi` member: nothing to show, nothing to resend.
        return ids.filter { r -> brands[r].orEmpty().values.any { it.any() } || monthRows[r] != null || categories[r].orEmpty().isNotEmpty() }.associateWith { route ->
            val rows = brands[route].orEmpty().values.filter { it.any() }.sortedBy { it.id }
            val listed = if (brandsDef == null) emptyList() else rows.filter { brandsDef.filters.brandIds?.contains(it.id) ?: true }
            val shown = listed.take(MAX_BRANDS)
            val volRows = rows.filter { vBrands?.contains(it.id) ?: true }
            val volT: Long; val volA: Long
            when {
                volDef == null -> { volT = 0; volA = 0 }
                vSkus != null -> { volT = skuVol[route]?.get(0) ?: 0; volA = skuVol[route]?.get(1) ?: 0 }
                vCats != null -> { volT = volRows.sumOf { b -> vCats.sumOf { c -> b.catTarget[c] ?: 0L } }; volA = volRows.sumOf { b -> vCats.sumOf { c -> b.catAchieved[c] ?: 0L } } }
                else -> { volT = volRows.sumOf { it.volTarget }; volA = volRows.sumOf { it.volAchieved } }
            }
            val memRows = if (memoDef == null) emptyList() else rows.filter { memoDef.filters.brandIds?.contains(it.id) ?: true }
            val memT = memRows.sumOf { it.memoTarget }; val memA = memRows.sumOf { it.memoAchieved }
            val m = monthRows[route]
            buildJsonObject {
                put("month", month.toString()); put("through_date", through.toString()); put("as_of", (figures[route]?.asOf ?: Instant.EPOCH).wire())
                if (m != null && allocDef != null) put("allocated_mtk", m.first) else put("allocated_mtk", JsonNull)
                put("achieved_mtk", JsonNull); put("achievement_bp", JsonNull)
                put("volume", buildJsonObject { put("target", volT); put("achieved", volA); put("bp", bp(volA, volT)?.let { v -> kotlinx.serialization.json.JsonPrimitive(v) } ?: JsonNull) })
                put("memo", buildJsonObject { put("target", memT); put("achieved", memA); put("bp", bp(memA, memT)?.let { v -> kotlinx.serialization.json.JsonPrimitive(v) } ?: JsonNull) })
                put("brands", buildJsonArray {
                    shown.forEach { b ->
                        add(buildJsonObject {
                            put("brand_id", b.id)
                            put("volume_target", b.volTarget); put("volume_achieved", b.volAchieved)
                            put("volume_bp", bp(b.volAchieved, b.volTarget)?.let { v -> kotlinx.serialization.json.JsonPrimitive(v) } ?: JsonNull)
                            put("memo_target", b.memoTarget); put("memo_achieved", b.memoAchieved)
                            put("memo_bp", bp(b.memoAchieved, b.memoTarget)?.let { v -> kotlinx.serialization.json.JsonPrimitive(v) } ?: JsonNull)
                            put("kpi_alloc_mtk", b.alloc); put("kpi_today_mtk", JsonNull)
                            put("by_pack", packsJson(brandPacks[route to b.id]))
                        })
                    }
                })
                put("brands_truncated", listed.size > shown.size)
                put("categories", buildJsonArray {
                    rowCodes.forEach { code ->
                        val v = categories[route]?.get(code) ?: return@forEach
                        add(buildJsonObject {
                            put("category_code", code); put("volume_target", v[0]); put("volume_achieved", v[1])
                            put("volume_bp", bp(v[1], v[0])?.let { x -> kotlinx.serialization.json.JsonPrimitive(x) } ?: JsonNull)
                            put("by_pack", packsJson(catPacks[route to code]))
                        })
                    }
                })
                if (cprDef != null && m != null && (m.second != null || m.third != null)) put("cpr", buildJsonObject {
                    put("target_bp", m.second?.let { v -> kotlinx.serialization.json.JsonPrimitive(v) } ?: JsonNull)
                    put("alloc_mtk", m.third?.let { v -> kotlinx.serialization.json.JsonPrimitive(v) } ?: JsonNull)
                    put("achieved_bp", JsonNull)
                }) else put("cpr", JsonNull)
            }
        }
    }
}
