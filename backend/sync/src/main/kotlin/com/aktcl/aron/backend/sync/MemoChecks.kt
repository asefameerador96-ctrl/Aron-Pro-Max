package com.aktcl.aron.backend.sync

import com.aktcl.aron.rules.DiscountKind
import com.aktcl.aron.rules.DiscountLine
import com.aktcl.aron.rules.MemoLine
import com.aktcl.aron.rules.MemoMath
import com.aktcl.aron.rules.LoyaltyMath
import com.aktcl.aron.rules.Money
import com.aktcl.aron.rules.QcLine
import com.aktcl.aron.rules.StatedMemo
import kotlinx.serialization.json.JsonObject
import org.jdbi.v3.core.Handle

/**
 * Server recompute of memo arithmetic (F-SYS-062, docs/24 s7.3, s7.4) with the shared rules (`MemoMath`), so phone and
 * server compute the same numbers:
 *
 * - [familyMismatches]: a memo and its children in one family segment (the normal case: the phone holds a family until
 *   it is complete) are verified before anything is stored; on any failed equation the memo and every child are
 *   quarantined `arithmetic_mismatch` together, so a half-applied memo never exists.
 * - [recordMismatch]: equations one record shows on its own (memo header net/round/paid/due/credit, line gross) and
 *   the sign of the net (D-18: a negative net only for a zero-gross sale, a QC credit), so a header sent before its
 *   children is held to the same rule as a whole family (QA-MNY-01).
 * - [afterChildStored]: a family split across batches is verified when its last child arrives; the memo already
 *   stored (it was printed) stays and gets `server_flags` `arithmetic_mismatch` for review. A stored header with a
 *   gross and a negative net (stored before the header check existed) is flagged when any child lands.
 * - [kindLinesProblem]: a memo's kind and its line count must agree, `zero_sale` if and only if `line_count` is 0 (the phone writes `zero_sale` only for a memo
 *   without lines). A memo that says otherwise (only a non-phone client can send one) is quarantined `arithmetic_mismatch` with the detail `memo_kind_lines: ...`
 *   (the whole family together, or the header alone when it comes first), never rejected: a printed memo is a fact. Without the rule the
 *   server figures (`ACTIVE_MEMO`: `line_count > 0`, no kind) and the programme reads (`memo_kind = 'sale'`) would disagree about such a row. WHAT A REVIEWER CAN DO with
 *   such an item (it is a money-class record, like any `arithmetic_mismatch`; `QuarantineAcceptTest.aMemoKindLinesItemCanOnlyBeDiscarded...` pins it): a plain accept
 *   re-runs the same check, which still fails, so it answers 409 and the item stays open; an accept with a fixed record is refused 409 for every money type (docs/24 s8.6:
 *   it needs a second person, which the resolve request cannot carry yet); the one way out is DISCARD, after which the memo is keyed again with a consistent kind. The
 *   phone never sends the shape, so an item means a non-phone client or a bug. A detail carries the memo uuid and every problem found, joined with "; ", the same on both paths.
 * - A line priced differently from the price list valid on `price_list_date` flags the memo `price_mismatch` and is
 *   never rejected: the printed memo is the fact.
 */
object MemoChecks {
    private val CHILD_TYPES = setOf("memo_line", "memo_discount", "qc_line")

    /** client_uuid to mismatch detail for every record of a memo whose segment holds all its children and fails. */
    fun familyMismatches(records: List<JsonObject>): Map<String, String> {
        val out = HashMap<String, String>()
        for (memo in records.filter { it.str("type") == "memo" }) {
            val mu = memo.str("client_uuid") ?: continue
            val p = memo["payload"] as? JsonObject ?: continue
            val children = records.filter { it.str("type") in CHILD_TYPES && (it["payload"] as? JsonObject)?.str("memo_client_uuid") == mu }
            val counts = Triple(children.count { it.str("type") == "memo_line" }, children.count { it.str("type") == "memo_discount" }, children.count { it.str("type") == "qc_line" })
            val stated = Triple(p.int("line_count") ?: 0, p.int("discount_line_count") ?: 0, p.int("qc_line_count") ?: 0)
            if (counts.first > stated.first || counts.second > stated.second || counts.third > stated.third) {
                // More children than the header counts (s7.4 counts = the child records): never a split family.
                val detail = "memo $mu: " + listOfNotNull(kindLinesProblem(p), "children $counts exceed the stated counts $stated").joinToString("; ")
                out[mu] = detail
                children.forEach { c -> c.str("client_uuid")?.let { out[it] = detail } }
                continue
            }
            if (counts != stated) continue
            val problems = listOfNotNull(kindLinesProblem(p)) + runCatching { verify(p, children.map { it.str("type")!! to (it["payload"] as JsonObject) }) }.getOrElse { listOf("unreadable: ${it.message}") }
            if (problems.isNotEmpty()) {
                val detail = "memo $mu: " + problems.joinToString("; ")
                out[mu] = detail
                children.forEach { c -> c.str("client_uuid")?.let { out[it] = detail } }
            }
        }
        return out
    }

    /**
     * A memo line naming an SKU the server does not have is rejected `unknown_sku` (s4.5); its memo and the other
     * children are then quarantined with it, so a memo is never stored with a line missing behind its gross.
     */
    fun unknownSkuSiblings(h: Handle, records: List<JsonObject>): Map<String, String> {
        val lines = records.filter { it.str("type") == "memo_line" }
        val skus = lines.mapNotNull { (it["payload"] as? JsonObject)?.long("sku_id") }.distinct()
        if (skus.isEmpty()) return emptyMap()
        val known = h.createQuery("SELECT id FROM app.sku WHERE id = ANY(:s)").bindArray("s", Long::class.javaObjectType, skus).mapTo(Long::class.java).set()
        val out = HashMap<String, String>()
        lines.filter { (it["payload"] as? JsonObject)?.long("sku_id")?.let { s -> s !in known } == true }.forEach { bad ->
            val memo = (bad["payload"] as JsonObject).str("memo_client_uuid") ?: return@forEach
            val detail = "memo $memo: line ${bad.str("client_uuid")} names an unknown SKU"
            out[memo] = detail
            records.filter { it.str("type") in CHILD_TYPES && (it["payload"] as? JsonObject)?.str("memo_client_uuid") == memo && it !== bad }
                .forEach { c -> c.str("client_uuid")?.let { out[it] = detail } }
        }
        return out
    }

    /**
     * docs/34 s4.2 (the server re-checks the pack size, QA-FLOW-06): a line entered in packs whose `pack_factor` is not
     * the SKU's `base_per_pack` would book the wrong number of sticks or pieces and their money. The line is refused
     * `qty_invalid`, parked (retryable: a resend passes once the phone or the SKU master agrees), and its memo and the
     * memo's other children are parked with it, so nothing of the memo is booked. `app.sku` keeps no pack-size history,
     * so the comparison is with the current value (a pack-size change is a master-data event between days).
     * client_uuid to detail; a line whose memo is not in the segment is listed alone (its memo is already stored).
     */
    fun packFactorHolds(h: Handle, records: List<JsonObject>): Map<String, String> {
        val lines = records.filter { it.str("type") == "memo_line" && (it["payload"] as? JsonObject)?.str("unit_entered") == "pack" }
        val skus = lines.mapNotNull { (it["payload"] as? JsonObject)?.long("sku_id") }.distinct()
        if (skus.isEmpty()) return emptyMap()
        val perPack = basePerPack(h, skus)
        val out = HashMap<String, String>()
        for (line in lines) {
            val p = line["payload"] as JsonObject
            val detail = packFactorProblem(p, perPack) ?: continue
            val memo = p.str("memo_client_uuid")
            val why = "memo $memo: line ${line.str("client_uuid")} $detail"
            line.str("client_uuid")?.let { out[it] = why }
            if (memo == null) continue
            records.filter { it.str("client_uuid") == memo || (it.str("type") in CHILD_TYPES && (it["payload"] as? JsonObject)?.str("memo_client_uuid") == memo) }
                .forEach { c -> c.str("client_uuid")?.let { out.putIfAbsent(it, why) } }
        }
        return out
    }

    /** The same rule for a record that stands alone (`stock_movement`): null when it holds or is not entered in packs. */
    fun packFactorProblem(h: Handle, p: JsonObject): String? {
        if (p.str("unit_entered") != "pack") return null
        val sku = p.long("sku_id") ?: return null
        return packFactorProblem(p, basePerPack(h, listOf(sku)))
    }

    /**
     * D-SALE-ZERO-PRICE-01 (lead 2026-10-24): a `sale` line is never priced at zero. Null when the line states a positive
     * `base_price_mtk`; otherwise why not. A line the phone priced above zero is not refused even when the server's price
     * for the SKU is zero or missing: that money was collected and is in the memo's gross, so the line is stored and the
     * memo flagged `price_mismatch` ([afterChildStored]). Free-issue kinds (`promo_free`, `free_sample`, `drp_reward`)
     * belong to the deferred programmes and are not judged here.
     */
    fun zeroPriceProblem(p: JsonObject): String? {
        if (p.str("line_kind") != "sale") return null
        val stated = p.long("base_price_mtk")
        return if (stated == null || stated <= 0) "zero_price_line: SKU ${p.long("sku_id")} is priced at ${stated ?: "no"} mtk" else null
    }

    private fun packFactorProblem(p: JsonObject, perPack: Map<Long, Long>): String? {
        val sku = p.long("sku_id") ?: return null
        // An unknown SKU is refused unknown_sku by its own check.
        val want = perPack[sku] ?: return null
        val got = p.long("pack_factor")
        return if (got != want) "pack_factor $got, SKU $sku base_per_pack $want" else null
    }

    private fun basePerPack(h: Handle, skus: List<Long>): Map<Long, Long> =
        h.createQuery("SELECT id, base_per_pack FROM app.sku WHERE id = ANY(:s)").bindArray("s", Long::class.javaObjectType, skus)
            .map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.list().toMap()

    /**
     * Detail of a line of [memo] parked `qty_invalid` earlier (sent before its memo) whose pack size is still not the
     * SKU's, or null. Re-judged against the current master, so once the master agrees (or the line is in this segment
     * and passes) the memo is not held by the line's stale parked row.
     */
    fun parkedPackLine(h: Handle, memo: String, userId: Long, businessDate: java.time.LocalDate): String? = h.createQuery(
        """
        SELECT s.client_uuid::text, s.payload -> 'payload' FROM app.sync_rejected s JOIN app.ingest_registry g ON g.client_uuid = s.client_uuid
        WHERE s.user_id = :u AND s.business_date = :d AND s.record_type = 'memo_line' AND s.code = 'qty_invalid'
          AND g.status = 'parked' AND g.outcome_code = 'qty_invalid'
          AND s.payload -> 'payload' ->> 'memo_client_uuid' = :m
        """.trimIndent(),
    ).bind("m", memo).bind("u", userId).bind("d", businessDate).map { rs, _ -> rs.getString(1) to rs.getString(2) }.list()
        .firstNotNullOfOrNull { (line, p) ->
            val payload = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(p) as JsonObject }.getOrNull() ?: return@firstNotNullOfOrNull null
            packFactorProblem(h, payload)?.let { "memo $memo: line $line $it" }
        }

    /**
     * `zero_price_line` on [memo] when it is stored and the uploader's own (a line may name any uuid), idempotent. Called
     * when the line is refused and again when the memo is stored ([refusedZeroLine]), so a line that came first, or whose
     * memo was held, still marks it.
     */
    fun flagZeroPrice(h: Handle, memo: String, userId: Long) {
        h.createUpdate(
            "UPDATE app.memo SET server_flags = array_append(COALESCE(server_flags, '{}'), 'zero_price_line') WHERE client_uuid = CAST(:m AS uuid) AND user_id = :u AND NOT ('zero_price_line' = ANY(COALESCE(server_flags, '{}')))",
        ).bind("m", memo).bind("u", userId).execute()
    }

    /**
     * True when a sale line of [memo] by [userId] (on any business date) was refused for its zero price before the memo
     * was stored: `price_invalid` since contract 1.8.0, `schema_invalid` for lines refused before it.
     */
    fun refusedZeroLine(h: Handle, memo: String, userId: Long): Boolean = h.createQuery(
        """
        SELECT EXISTS (SELECT 1 FROM app.sync_rejected WHERE user_id = :u AND record_type = 'memo_line' AND code IN ('price_invalid', 'schema_invalid')
                          AND detail LIKE 'zero_price_line:%' AND payload -> 'payload' ->> 'memo_client_uuid' = :m)
        """.trimIndent(),
    ).bind("m", memo).bind("u", userId).mapTo(Boolean::class.java).one()

    /** Marks a stored memo for review (idempotent): a child held for its own fault leaves the printed memo incomplete. */
    fun flagStored(h: Handle, memo: String, flag: String) = flag(h, memo, flag)

    /**
     * Content fingerprint of a memo (s4.5 `content_duplicate`: same outlet, lines and minute): outlet, the minute of
     * `committed_at` and the sorted (sku, qty) of its lines in the segment. Only for a memo whose lines are all there.
     */
    fun memoFingerprints(records: List<JsonObject>): Map<String, ByteArray> = records.filter { it.str("type") == "memo" }.mapNotNull { memo ->
        val mu = memo.str("client_uuid") ?: return@mapNotNull null
        val p = memo["payload"] as? JsonObject ?: return@mapNotNull null
        val lines = records.filter { it.str("type") == "memo_line" && (it["payload"] as? JsonObject)?.str("memo_client_uuid") == mu }.map { it["payload"] as JsonObject }
        if (lines.size != p.int("line_count") || lines.isEmpty()) return@mapNotNull null
        val minute = p.str("committed_at")?.take(16) ?: return@mapNotNull null
        val body = "mfp1|${p.long("outlet_id")}|$minute|" + lines.map { "${it.long("sku_id")}:${it.long("qty_base")}:${it.str("line_kind")}" }.sorted().joinToString(",")
        mu to java.security.MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
    }.toMap()

    /** `zero_sale` iff `line_count` is 0; null when the memo's kind and its stated line count agree (or the header does not say). */
    fun kindLinesProblem(p: JsonObject): String? {
        val kind = p.str("memo_kind") ?: return null
        val lines = p.long("line_count") ?: return null
        return when {
            kind == "zero_sale" && lines != 0L -> "memo_kind_lines: zero_sale memo states line_count $lines"
            kind == "sale" && lines == 0L -> "memo_kind_lines: sale memo states line_count 0"
            else -> null
        }
    }

    /** Equations a single record shows on its own; null when they hold (or the record is not money). */
    fun recordMismatch(type: String, p: JsonObject, clientUuid: String? = null, cashMaxPoints: Long = LoyaltyMath.DEFAULT_CASH_MAX_POINTS, cashRateMtk: Long? = null, otherRates: Set<Long> = emptySet(), otherCaps: Set<Long> = emptySet()): String? = runCatching {
        when (type) {
            // The cash-back gift (D-MONEY-03, vendor: 2 Tk a point, at most 199 points): the stated cash is the points at the stated rate, within the cap and within the redemption's own points.
            // The rate must be the configured one (cashRateMtk, resolved for the outlet's wing at confirmed_at; null = not judged): the server sets the money, the phone only carries it. A rate or cap that was in force for the wing at any time of the bundle-staleness window before confirmed_at (otherRates, otherCaps) is also accepted: a phone that loaded its bundle before an admin's change paid out correctly by what it showed (D-MONEY-13). The pure arithmetic is never relaxed. A record that fails is held (arithmetic_mismatch), never dropped. The balance is NOT judged here: the phone's figure may be stale offline, the ledger flags an overdraw.
            "redemption" -> runCatching {
                val cp = p.long("cash_points")!!; val rate = p.long("cash_rate_mtk_per_point")!!; val mtk = p.long("cash_mtk")!!; val total = p.long("points_total")!!
                when {
                    cp > 0L && cashRateMtk != null && rate != cashRateMtk && rate !in otherRates -> "cash_rate_mtk_per_point $rate is not the configured rate $cashRateMtk"
                    mtk != LoyaltyMath.cashMtk(cp, rate) -> "cash_mtk $mtk, recomputed ${LoyaltyMath.cashMtk(cp, rate)} (cash_points $cp x rate $rate)"
                    cp > cashMaxPoints && otherCaps.none { cp <= it } ->"cash_points $cp is above the cap $cashMaxPoints"
                    cp > total -> "cash_points $cp is more than points_total $total"
                    else -> null
                }?.let { (clientUuid?.let { u -> "redemption $u: " } ?: "") + it }
            }.getOrElse { "unreadable cash member" }
            "memo" -> {
                val kind = runCatching { kindLinesProblem(p) }.getOrNull()
                // the money members are read in their OWN runCatching: a missing or unreadable one is a problem to JOIN with the kind problem, never a reason to lose it
                val money = runCatching {
                    val gross = p.long("gross_mtk")!!; val offer = p.long("offer_discount_mtk")!!; val drp = p.long("drp_discount_mtk")!!
                    val qc = p.long("qc_deduction_mtk")!!; val round = p.long("round_adj_mtk")!!; val net = p.long("net_mtk")!!
                    val paid = p.long("paid_mtk")!!; val due = p.long("due_mtk")!!
                    val raw = gross - offer - drp - qc
                    when {
                        net != Money.roundToPaisaHalfUp(raw) -> "net_mtk $net, recomputed ${Money.roundToPaisaHalfUp(raw)}"
                        round != net - raw -> "round_adj_mtk $round, recomputed ${net - raw}"
                        paid + due != net -> "paid_mtk + due_mtk ${paid + due} != net_mtk $net"
                        p.bool("is_credit") != (due > 0) -> "is_credit ${p.bool("is_credit")} with due_mtk $due"
                        // D-18, as MemoMath.verify `net_negative`: the header carries both numbers, so no child is needed.
                        net < 0 && gross != 0L -> "net_negative stated $net with gross_mtk $gross, recomputed 0"
                        else -> null
                    }
                }.getOrElse { "unreadable money member" }
                // every problem of the header, joined, and the same "memo <uuid>: " lead as the family path (also for an unreadable money member)
                listOfNotNull(kind, money).takeIf { it.isNotEmpty() }?.joinToString("; ", prefix = clientUuid?.let { "memo $it: " } ?: "")
            }
            "memo_line" -> {
                val want = Money.lineGrossMtk(p.long("qty_base")!!, p.long("base_price_mtk")!!, p.long("price_per_qty")!!)
                if (p.long("gross_mtk") != want) "line gross_mtk ${p.long("gross_mtk")}, recomputed $want" else null
            }
            else -> null
        }
    }.getOrElse { "unreadable money member" }

    private fun verify(memo: JsonObject, children: List<Pair<String, JsonObject>>): List<String> {
        val lines = children.filter { it.first == "memo_line" }.map { (_, c) ->
            MemoLine.priced(c.long("sku_id")!!, c.long("qty_base")!!, c.long("base_price_mtk")!!, c.long("price_per_qty")!!).copy(grossMtk = c.long("gross_mtk")!!)
        }
        val discounts = children.filter { it.first == "memo_discount" }.map { (_, c) ->
            DiscountLine(c.long("sku_id"), c.long("qty_base") ?: 0, c.long("value_mtk")!!, DiscountKind.entries.first { it.wire == c.str("kind") })
        }
        val qc = children.filter { it.first == "qc_line" }.map { (_, c) -> QcLine(c.long("settlement_mtk")!!, c.bool("applied_to_memo")!!) }
        val stated = StatedMemo(
            grossMtk = memo.long("gross_mtk")!!, offerDiscountMtk = memo.long("offer_discount_mtk")!!, drpDiscountMtk = memo.long("drp_discount_mtk")!!,
            qcDeductionMtk = memo.long("qc_deduction_mtk")!!, roundAdjMtk = memo.long("round_adj_mtk")!!, netMtk = memo.long("net_mtk")!!,
            paidMtk = memo.long("paid_mtk")!!, dueMtk = memo.long("due_mtk")!!, lineCount = memo.int("line_count")!!,
            discountLineCount = memo.int("discount_line_count")!!, qcLineCount = memo.int("qc_line_count")!!,
        )
        return MemoMath.verify(stated, lines, discounts, qc).map { "${it.field} stated ${it.stated}, recomputed ${it.computed}" }
    }

    /**
     * After a memo child is stored: price check of a line, and when the memo's children are now complete, the full
     * verification of a family that arrived split across batches (flag only; the memo is already stored).
     */
    fun afterChildStored(h: Handle, type: String, p: JsonObject) {
        val memo = p.str("memo_client_uuid") ?: return
        if (type == "memo_line") {
            val price = h.createQuery(
                """
                SELECT sp.amount_mtk, sp.per_base_qty FROM app.memo m
                JOIN app.sku_price sp ON sp.sku_id = :sku AND sp.price_type = m.price_type AND sp.valid_from <= m.price_list_date
                     AND (sp.valid_to IS NULL OR sp.valid_to > m.price_list_date)
                WHERE m.client_uuid = CAST(:m AS uuid) LIMIT 1
                """.trimIndent(),
            ).bind("sku", p.long("sku_id")).bind("m", memo).map { rs, _ -> rs.getLong(1) to rs.getLong(2) }.findOne().orElse(null)
            val stated = p.long("base_price_mtk") to p.long("price_per_qty")
            if (price == null || price != stated) flag(h, memo, "price_mismatch")
        }
        if (type !in CHILD_TYPES) return
        val split = h.createQuery(
            """
            SELECT m.line_count = (SELECT count(*) FROM app.memo_line l WHERE l.memo_client_uuid = m.client_uuid AND l.voided_at IS NULL)
               AND m.discount_line_count = (SELECT count(*) FROM app.memo_discount d WHERE d.memo_client_uuid = m.client_uuid AND d.voided_at IS NULL)
               AND m.qc_line_count = (SELECT count(*) FROM app.qc_entry_line q WHERE q.memo_client_uuid = m.client_uuid AND q.applied_to_memo) AS complete,
               m.gross_mtk = COALESCE((SELECT sum(l.gross_mtk) FROM app.memo_line l WHERE l.memo_client_uuid = m.client_uuid), 0)
               AND m.offer_discount_mtk = COALESCE((SELECT sum(d.value_mtk) FROM app.memo_discount d WHERE d.memo_client_uuid = m.client_uuid AND d.kind <> 'drp'), 0)
               AND m.drp_discount_mtk = COALESCE((SELECT sum(d.value_mtk) FROM app.memo_discount d WHERE d.memo_client_uuid = m.client_uuid AND d.kind = 'drp'), 0)
               AND m.qc_deduction_mtk = COALESCE((SELECT sum(q.settlement_mtk) FROM app.qc_entry_line q WHERE q.memo_client_uuid = m.client_uuid AND q.applied_to_memo), 0) AS sums_ok
            FROM app.memo m WHERE m.client_uuid = CAST(:m AS uuid) LIMIT 1
            """.trimIndent(),
        ).bind("m", memo).map { rs, _ -> rs.getBoolean(1) to rs.getBoolean(2) }.findOne().orElse(null) ?: return
        if (split.first && !split.second) flag(h, memo, "arithmetic_mismatch")
        if (split.first) {
            // S-R2 B3: a family that arrived in pieces is judged by the SAME promotion check as a whole family, once it is complete (flag only: the memo is stored and printed).
            // Each step runs in its own savepoint (S-R4 L1): a SQL error there can neither abort the transaction nor hide its cause.
            PromoRecheck.guarded(h, "stored") {
                if (PromoRecheck.checkStored(h, memo) != null) { flag(h, memo, "arithmetic_mismatch"); flag(h, memo, "promo_mismatch") }
            }
            PromoRecheck.guarded(h, "priors") { PromoRecheck.flagIfPriorsUnderstated(h, memo) } // a ladder row that states less earlier quantity or cash than the server already holds
            PromoRecheck.guarded(h, "under") { PromoRecheck.flagIfUnderDiscounted(h, memo) } // an offer that applied but was not claimed: accepted, counted as `promo_not_applied`
        }
        // D-18 on a header stored before recordMismatch checked the sign; idempotent, so a replayed child is a no-op.
        val negative = h.createQuery("SELECT net_mtk < 0 AND gross_mtk <> 0 FROM app.memo WHERE client_uuid = CAST(:m AS uuid)")
            .bind("m", memo).mapTo(Boolean::class.java).findOne().orElse(false)
        if (negative) flag(h, memo, "arithmetic_mismatch")
        // More stored children than the header counts: a split family that went wrong.
        val over = h.createQuery(
            """
            SELECT m.line_count < (SELECT count(*) FROM app.memo_line l WHERE l.memo_client_uuid = m.client_uuid AND l.voided_at IS NULL)
                OR m.discount_line_count < (SELECT count(*) FROM app.memo_discount d WHERE d.memo_client_uuid = m.client_uuid AND d.voided_at IS NULL)
                OR m.qc_line_count < (SELECT count(*) FROM app.qc_entry_line q WHERE q.memo_client_uuid = m.client_uuid AND q.applied_to_memo)
            FROM app.memo m WHERE m.client_uuid = CAST(:m AS uuid) LIMIT 1
            """.trimIndent(),
        ).bind("m", memo).mapTo(Boolean::class.java).findOne().orElse(false)
        if (over) flag(h, memo, "arithmetic_mismatch")
    }

    private fun flag(h: Handle, memo: String, flag: String) {
        h.createUpdate(
            "UPDATE app.memo SET server_flags = array_append(COALESCE(server_flags, '{}'), :f) WHERE client_uuid = CAST(:m AS uuid) AND NOT (:f = ANY(COALESCE(server_flags, '{}')))",
        ).bind("f", flag).bind("m", memo).execute()
    }
}
