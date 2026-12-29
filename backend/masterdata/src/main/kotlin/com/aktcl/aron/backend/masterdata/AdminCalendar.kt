package com.aktcl.aron.backend.masterdata

import com.aktcl.aron.backend.platform.ApiProblem
import com.aktcl.aron.backend.platform.authenticated
import com.aktcl.aron.contract.ProblemCode
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import org.jdbi.v3.core.Handle
import com.aktcl.aron.rules.BusinessDate
import kotlinx.datetime.toJavaLocalDate
import java.time.LocalDate

private val HOLIDAY_KINDS = setOf("holiday", "makeup_day", "emergency_off")
private val HOLIDAY_SCOPES = setOf("global", "wing", "division", "territory", "zone")

private val SCOPE_TABLE = mapOf("wing" to "app.wing", "division" to "app.division", "territory" to "app.territory", "zone" to "app.zone")

/** Node ids per scope type that contain a zone in the caller's reach (null = national). */
private fun scopeIds(ctx: AdminCtx): Map<String, Set<Long>>? {
    if (ctx.reach.national) return null
    val geo = ctx.d.geo.geo()
    val zones = ctx.reach.zoneIds.filter { it in geo.zoneTerritory }.toSet()
    val terr = zones.mapNotNull { geo.zoneTerritory[it] }.toSet()
    val div = terr.mapNotNull { geo.territoryDivision[it] }.toSet()
    val wing = div.mapNotNull { geo.divisionWing[it] }.toSet()
    return mapOf("zone" to zones, "territory" to terr, "division" to div, "wing" to wing)
}

private fun holidayJson(r: Map<String, Any?>) = JsonObject(mapOf(
    "id" to jv(r["id"]), "date" to jv(r["date"]), "scope_type" to jv(r["scope_type"]), "scope_id" to jv(r["scope_id"]), "kind" to jv(r["kind"]),
    "selling_day" to jv(r["selling_day"]), "name_en" to jv(r["name_en"]), "name_bn" to jv(r["name_bn"]),
))

private fun listHolidays(call: ApplicationCall, d: AdminMasterDeps): JsonObject {
    val p = call.admPrincipal(MASTER_READERS, "the calendar")
    val ctx = d.ctx(call, p)
    val from = call.admDate("from") ?: LocalDate.of(ctx.today.year, 1, 1)
    val to = call.admDate("to") ?: from.plusYears(2).minusDays(1)
    if (to.isBefore(from)) admBad("query.to", "before_from")
    if (to.isAfter(from.plusYears(3))) admBad("query.to", "range_too_long", "at most three years per request")
    val vis = scopeIds(ctx)
    val rows = d.db.jdbi.withHandle<List<Map<String, Any?>>, Exception> { h ->
        val where = StringBuilder("date BETWEEN :f AND :t AND revoked_at IS NULL")
        val lists = HashMap<String, List<Long>>()
        if (vis != null) {
            where.append(" AND (scope_type = 'global'")
            vis.forEach { (type, ids) -> if (ids.isNotEmpty()) { where.append(" OR (scope_type = '$type' AND scope_id IN (<ids_$type>))"); lists["ids_$type"] = ids.toList() } }
            where.append(")")
        }
        val q = h.createQuery("SELECT * FROM app.calendar_holiday WHERE $where ORDER BY date, id LIMIT 2000").bind("f", from).bind("t", to)
        lists.forEach { (k, v) -> q.bindList(k, v) }
        q.mapToMap().list()
    }
    return JsonObject(mapOf("items" to JsonArray(rows.map(::holidayJson))))
}

private suspend fun createHoliday(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "calendar changes")
    val f = call.admBody(setOf("date", "scope_type", "scope_id", "kind", "name_en", "name_bn", "reason"))
    fun need(k: String) = if (f.has(k)) k else admBad("body.$k", "required", "$k is required")
    val date = parseDate("body.date", f.obj[need("date")]) ?: admBad("body.date")
    val scopeType = Col("scope_type", Kind.ENUM, values = HOLIDAY_SCOPES).let { need("scope_type"); f.value(it) as String }
    val scopeId = Col("scope_id", Kind.LONG, min = 0).let { need("scope_id"); f.value(it) as Long }
    val kind = Col("kind", Kind.ENUM, values = HOLIDAY_KINDS).let { need("kind"); f.value(it) as String }
    val nameEn = Col("name_en", Kind.TEXT, min = 2, max = 120).let { need("name_en"); f.value(it) as String }
    val nameBn = if (f.has("name_bn")) f.value(Col("name_bn", Kind.TEXT, nullable = true, max = 120)) as String? else null
    val reason = f.reason(true, "reason")
    if ((scopeType == "global") != (scopeId == 0L)) admBad("body.scope_id", "scope_mismatch", "a global entry has scope_id 0 and any other scope a node id")
    val ctx = d.ctx(call, p)
    val earliest = if (kind == "emergency_off") ctx.today else ctx.today.plusDays(1)
    if (date.isBefore(earliest)) throw ApiProblem(ProblemCode.ERR_MASTER_EFFECTIVE_DATE_PAST, "the date is not in the future", errors = listOf(com.aktcl.aron.backend.platform.FieldError("body.date", "past")))
    val row = admWrite {
        d.db.jdbi.inTransaction<Map<String, Any?>, Exception> { h ->
            if (scopeType != "global") {
                val vis = scopeIds(ctx)
                if (h.count("SELECT count(*) FROM ${SCOPE_TABLE.getValue(scopeType)} WHERE id = :i", "i" to scopeId) == 0L || (vis != null && scopeId !in vis.getValue(scopeType)))
                    admBad("body.scope_id", "unknown_node", "the node does not exist or is outside your reach")
            } else if (!ctx.reach.national) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "a global entry needs national reach")
            if (h.count("SELECT count(*) FROM app.calendar_holiday WHERE date = :d AND scope_type = :s AND scope_id = :i AND revoked_at IS NULL", "d" to date, "s" to scopeType, "i" to scopeId) > 0)
                throw ApiProblem(ProblemCode.ERR_MASTER_OVERLAP, "an entry for this date and scope already exists")
            val r = h.createQuery(
                "INSERT INTO app.calendar_holiday (date, scope_type, scope_id, kind, selling_day, name_en, name_bn, reason, created_by) " +
                    "VALUES (:d, :st, :si, :k, :sd, :ne, :nb, :r, :by) RETURNING *",
            ).bind("d", date).bind("st", scopeType).bind("si", scopeId).bind("k", kind).bind("sd", kind == "makeup_day").bind("ne", nameEn)
                .bindAny("nb", nameBn).bind("r", reason).bind("by", p.userId).mapToMap().one()
            ctx.audit(h, "calendar_holiday", r["id"].toString(), "create", null, holidayJson(r), reason)
            r
        }
    }
    call.admRespond(HttpStatusCode.Created, holidayJson(row))
}

// ---- working days -------------------------------------------------------------------------------------------------

private val MONTH_Q = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")

/** Weekend weekdays, ISO 1 (Monday) to 7 (Sunday): `cfg.calendar.weekend_days`, default Friday (docs/34 s2, D-28). */
private fun weekendDays(d: AdminMasterDeps): Set<Int> = runCatching {
    (d.config!!.value("cfg.calendar.weekend_days") as JsonArray).map { (it as JsonPrimitive).content.toInt() }.filter { it in 1..7 }.toSet()
}.getOrDefault(setOf(5))

/**
 * `GET /admin/calendar/working-days?month=YYYY-MM`: every date of the month with its Friday/weekend flag and the national (global-scope)
 * holiday on it, and the count of working days. A working day is a date that is not a weekend day and not a global holiday or emergency off-day,
 * or a global make-up day. Wing, division, territory and zone declarations do not change the national count.
 */
private fun workingDays(call: ApplicationCall, d: AdminMasterDeps): JsonObject {
    call.admPrincipal(MASTER_READERS, "the calendar")
    val ym = call.request.queryParameters["month"]
    val first = if (ym == null) BusinessDate.of(d.clock.now().toEpochMilli()).toJavaLocalDate().withDayOfMonth(1)
    else (ym.takeIf { MONTH_Q.matches(it) } ?: admBad("query.month")).let { java.time.YearMonth.parse(it).atDay(1) }
    val last = first.plusMonths(1).minusDays(1)
    val weekend = weekendDays(d)
    // tso-manual B2: the global node's calendar through the one count (D-TSO-MAN-08, WorkingDays); scoped declarations do not reach it.
    val (entries, cal) = d.db.jdbi.withHandle<Pair<Map<LocalDate, Map<String, Any?>>, com.aktcl.aron.rules.NodeCalendar>, Exception> { h ->
        h.createQuery("SELECT * FROM app.calendar_holiday WHERE scope_type = 'global' AND revoked_at IS NULL AND date BETWEEN :f AND :t").bind("f", first).bind("t", last)
            .mapToMap().list().associateBy { (it["date"] as java.sql.Date).toLocalDate() } to
            com.aktcl.aron.rules.WorkingDays.resolve(com.aktcl.aron.rules.NodePath.GLOBAL, com.aktcl.aron.rules.WorkingDays.weekendOf(weekend), com.aktcl.aron.backend.platform.WorkingCalendarRepo.marks(h, first, last))
    }
    val working = com.aktcl.aron.rules.WorkingDays.month(kotlinx.datetime.YearMonth(first.year, first.monthValue), cal)
    val days = (0 until last.dayOfMonth).map { i ->
        val date = first.plusDays(i.toLong())
        val dow = date.dayOfWeek.value
        val e = entries[date]
        val isWeekend = dow in weekend
        val isHoliday = e != null && e["kind"] != "makeup_day"
        val isWorking = cal.isWorking(kotlinx.datetime.LocalDate(date.year, date.monthValue, date.dayOfMonth))
        JsonObject(mapOf(
            "date" to JsonPrimitive(date.toString()), "weekday" to JsonPrimitive(dow), "is_friday" to JsonPrimitive(dow == 5), "is_weekend" to JsonPrimitive(isWeekend),
            "is_holiday" to JsonPrimitive(isHoliday), "name_en" to jv(e?.get("name_en")), "name_bn" to jv(e?.get("name_bn")), "is_working_day" to JsonPrimitive(isWorking),
        ))
    }
    return JsonObject(mapOf("month" to JsonPrimitive(first.toString().take(7)), "working_days" to JsonPrimitive(working), "weekend_days" to JsonArray(weekend.sorted().map { JsonPrimitive(it) }), "days" to JsonArray(days)))
}

/** `POST /admin/calendar/holidays/{id}/revoke`: withdraws a declaration that has not started (the date is after today); reach as for create. Rows have no version, so no If-Match. */
private suspend fun revokeHoliday(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "calendar changes")
    val id = call.admId()
    val f = call.admBody(setOf("change_reason"))
    val reason = f.reason(true)
    val ctx = d.ctx(call, p)
    val row = admWrite {
        d.db.jdbi.inTransaction<Map<String, Any?>, Exception> { h ->
            val cur = h.row("SELECT * FROM app.calendar_holiday WHERE id = :i FOR UPDATE", "i" to id) ?: admNotFound()
            val scopeType = cur["scope_type"] as String
            val scopeId = (cur["scope_id"] as Number).toLong()
            val vis = scopeIds(ctx)
            if (scopeType == "global") { if (!ctx.reach.national) throw ApiProblem(ProblemCode.ERR_OUT_OF_SCOPE, "a global entry needs national reach") }
            else if (vis != null && scopeId !in vis.getValue(scopeType)) admNotFound()
            if (cur["revoked_at"] != null) throw ApiProblem(ProblemCode.ERR_CONFLICT, "the entry is already revoked")
            val date = (cur["date"] as java.sql.Date).toLocalDate()
            if (!date.isAfter(ctx.today)) throw ApiProblem(ProblemCode.ERR_MASTER_EFFECTIVE_DATE_PAST, "an entry that has started cannot be revoked", errors = listOf(com.aktcl.aron.backend.platform.FieldError("path.id", "past")))
            h.createUpdate("UPDATE app.calendar_holiday SET revoked_at = :at, revoked_by = :by WHERE id = :i").bind("at", odt(ctx.now)).bind("by", p.userId).bind("i", id).execute()
            ctx.audit(h, "calendar_holiday", id.toString(), "revoke", holidayJson(cur), null, reason)
            cur
        }
    }
    call.admRespond(HttpStatusCode.OK, holidayJson(row))
}

// ---- code lists ---------------------------------------------------------------------------------------------------

private val TABLE_LISTS = listOf(
    "force_reason", "edit_reason", "void_reason", "visit_outcome", "skip_reason", "day_exception_reason", "stock_variance_reason", "task_type",
    "leave_type", "feedback_category", "qc_fault_type", "payment_mode", "outlet_close_reason", "submit_void_reason",
    "ticket_issue_type", "ticket_resolution_code", "zero_sale_reason", "call_photo_skip", "cluster_type", // tso-manual B1 (TK-21, F2 ask): the 31 issue types and the resolution codes
)
/**
 * The classification lists of the outlets. `channel` and `geo_class` are fixed sets of the schema: their labels and order can change, no code is added or retired.
 * `sub_channel` (the Astha tiers among them) has its own table, `app.sub_channel`, which every outlet points to: a change here is written to both, in one transaction.
 */
private val FIXED_LISTS = setOf("channel", "geo_class")
private const val SUB_CHANNEL = "sub_channel"
private val ALL_LISTS = TABLE_LISTS + FIXED_LISTS + SUB_CHANNEL
private val CHANNEL_VALUES = listOf("GT", "DCC", "Astha", "RCC", "MT", "HoReCa")
private val CODE_ITEM_RE = Regex("^[a-z][a-z0-9_]{1,40}$")

private fun attrsOf(x: Any?): JsonObject = x?.toString()?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject } ?: JsonObject(emptyMap())

private fun itemJson(r: Map<String, Any?>): JsonObject {
    val attrs = attrsOf(r["attrs"])
    return JsonObject(mapOf(
        "id" to jv(r["id"]), "code" to jv(r["code"]), "label_bn" to jv(r["label_bn"]), "label_en" to jv(r["label_en"]), "sort" to jv(r["sort"]), "attrs" to attrs,
        "valid_from" to jv(r["valid_from"]), "valid_to" to jv(r["valid_to"]),
    ))
}

private fun loadList(h: Handle, key: String): JsonObject =
    JsonObject(mapOf("list_key" to JsonPrimitive(key), "items" to JsonArray(
        h.createQuery(
            // The id of a sub-channel is the one an outlet refers to (contract CodeItem.id), not the id of the list item.
            "SELECT coalesce(sc.id, i.id) AS id, i.code, i.label_bn, i.label_en, i.sort, i.attrs, i.valid_from, i.valid_to FROM app.code_list_item i " +
                "LEFT JOIN app.sub_channel sc ON i.list_key = '$SUB_CHANNEL' AND sc.code = i.attrs ->> 'value' " +
                "WHERE i.list_key = :k AND (i.list_key <> '$SUB_CHANNEL' OR sc.id IS NOT NULL) ORDER BY i.sort, i.code",
        ).bind("k", key).mapToMap().list().map(::itemJson),
    )))

private fun listCodeLists(call: ApplicationCall, d: AdminMasterDeps): JsonObject {
    call.admPrincipal(MASTER_READERS, "code lists")
    return d.db.jdbi.withHandle<JsonObject, Exception> { h -> JsonObject(mapOf("lists" to JsonArray(ALL_LISTS.map { loadList(h, it) }))) }
}

private class ItemIn(val code: String, val labelEn: String, val labelBn: String?, val hasBn: Boolean, val sort: Int, val attrs: JsonObject?, val from: LocalDate?, val hasTo: Boolean, val to: LocalDate?)

private fun parseItem(el: JsonElement, i: Int): ItemIn {
    val o = el as? JsonObject ?: admBad("body.items/$i", "invalid_type")
    val allowed = setOf("id", "code", "label_bn", "label_en", "sort", "attrs", "valid_from", "valid_to") // id is read-only: accepted and ignored (items are matched by code)
    o.keys.firstOrNull { it !in allowed }?.let { admBad("body.items/$i/$it", "unknown_member") }
    val f = Fields(o, allowed)
    fun req(k: String) { if (!f.has(k)) admBad("body.items/$i/$k", "required") }
    req("code"); req("label_en"); req("sort")
    val code = f.value(Col("code", Kind.TEXT, min = 2, max = 41, pattern = CODE_ITEM_RE)) as String
    val en = f.value(Col("label_en", Kind.TEXT, min = 1, max = 120)) as String
    val bn = if (f.has("label_bn")) f.value(Col("label_bn", Kind.TEXT, nullable = true, max = 120)) as String? else null
    val sort = f.value(Col("sort", Kind.INT, min = -1_000_000, max = 1_000_000)) as Int
    val attrs = o["attrs"]?.let { a ->
        val ao = a as? JsonObject ?: admBad("body.items/$i/attrs", "invalid_type")
        if (ao.size > 20) admBad("body.items/$i/attrs", "too_many")
        ao.forEach { (k, v) ->
            fun scalar(x: JsonElement) = x is JsonPrimitive && (x is JsonNull || (x.isString && x.content.length <= 200) || x.booleanOrNull != null || x.doubleOrNull != null)
            val ok = k.length in 1..40 && (scalar(v) || (v is JsonArray && v.size <= 50 && v.all(::scalar)))
            if (!ok) admBad("body.items/$i/attrs/$k", "invalid_value")
        }
        ao
    }
    val from = o["valid_from"]?.let { parseDate("body.items/$i/valid_from", it) }
    val to = o["valid_to"]?.takeIf { it !is JsonNull }?.let { parseDate("body.items/$i/valid_to", it) }
    return ItemIn(code, en, bn, f.has("label_bn"), sort, attrs, from, f.has("valid_to"), to)
}

/** Bumps the config version of kind `content` so phones pull the changed lists (same lock and notify as the config service). */
internal fun bumpContentVersion(h: Handle, ctx: AdminCtx, summary: String) {
    h.execute("SELECT pg_advisory_xact_lock(7242001)")
    val v = h.scalarLong("SELECT COALESCE(max(config_version), 0) + 1 FROM app.cfg_version")
    h.createUpdate("INSERT INTO app.cfg_version (config_version, kind, committed_at, committed_by, summary) VALUES (:v, 'content', :at, :by, :s)")
        .bind("v", v).bind("at", odt(ctx.now)).bind("by", ctx.p.userId).bind("s", summary.take(500)).execute()
    h.createUpdate("SELECT pg_notify('cfg_changed', :v)").bind("v", v.toString()).execute()
}

/** A new sub-channel names its channel and the value outlets carry; neither changes afterwards, because outlets, targets and programmes refer to them. */
private fun checkSubChannel(h: Handle, it: ItemIn, cur: Map<String, Any?>?, i: Int) {
    fun text(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content
    if (it.to != null) admBad("body.items/$i/valid_to", "use_retired", "a sub-channel is retired with attrs.retired, so the outlets that have it keep their label")
    if (cur != null) {
        val was = attrsOf(cur["attrs"])
        if (it.attrs != null) for (k in listOf("channel", "value")) if (text(it.attrs, k) != text(was, k)) admBad("body.items/$i/attrs/$k", "immutable", "the $k of a sub-channel never changes")
        return
    }
    if (text(it.attrs, "channel") !in CHANNEL_VALUES) admBad("body.items/$i/attrs/channel", "invalid_value", "one of $CHANNEL_VALUES")
    val value = text(it.attrs, "value") ?: admBad("body.items/$i/attrs/value", "required")
    if (!Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,39}$").matches(value)) admBad("body.items/$i/attrs/value", "invalid_value")
    if (h.createQuery("SELECT count(*) FROM app.sub_channel WHERE lower(code) = lower(:v)").bind("v", value).mapTo(Int::class.java).one() > 0) admBad("body.items/$i/attrs/value", "duplicate_code")
}

/** Brings `app.sub_channel` to the list: new rows, names, and the status that a retired mark stands for. */
private fun syncSubChannels(h: Handle) {
    h.execute(
        """
        INSERT INTO app.sub_channel (channel, code, name, name_bn, status)
        SELECT i.attrs ->> 'channel', i.attrs ->> 'value', i.label_en, i.label_bn, CASE WHEN i.attrs ->> 'retired' = 'true' THEN 'inactive' ELSE 'active' END
          FROM app.code_list_item i WHERE i.list_key = '$SUB_CHANNEL' AND i.attrs ->> 'value' IS NOT NULL
        ON CONFLICT (code) DO UPDATE SET name = excluded.name, name_bn = excluded.name_bn, status = excluded.status, updated_at = now(), version = app.sub_channel.version + 1
         WHERE (app.sub_channel.name, app.sub_channel.name_bn, app.sub_channel.status) IS DISTINCT FROM (excluded.name, excluded.name_bn, excluded.status)
        """,
    )
}

private suspend fun putCodeList(call: ApplicationCall, d: AdminMasterDeps) {
    val p = call.admPrincipal(MASTER_WRITERS, "code list changes")
    val key = call.parameters["list_key"].orEmpty()
    if (key !in ALL_LISTS) admBad("path.list_key")
    val f = call.admBody(setOf("items", "change_reason"))
    val arr = f.obj["items"] as? JsonArray ?: admBad("body.items", "required")
    if (arr.size !in 1..100) admBad("body.items", "length")
    val items = arr.mapIndexed { i, el -> parseItem(el, i) }
    if (items.map { it.code }.toSet().size != items.size) admBad("body.items", "duplicate_code")
    val reason = f.reason(true)
    val ctx = d.ctx(call, p)
    val out = admWrite {
        d.db.jdbi.inTransaction<JsonObject, Exception> { h ->
            h.execute("SELECT 1 FROM app.code_list WHERE list_key = ? FOR UPDATE", key)
            val existing = h.createQuery("SELECT * FROM app.code_list_item WHERE list_key = :k").bind("k", key).mapToMap().list().associateBy { it["code"] as String }
            val newCount = items.count { it.code !in existing }
            if (existing.size + newCount > 100) admBad("body.items", "too_many_items", "a list holds at most 100 items")
            val before = ArrayList<JsonElement>(); val after = ArrayList<JsonElement>()
            for ((i, it) in items.withIndex()) {
                val cur = existing[it.code]
                if (key in FIXED_LISTS && (cur == null || it.to != null)) admBad("body.items/$i/code", "fixed_list", "$key is a fixed set: labels and order can change, no code is added or retired")
                if (key == SUB_CHANNEL) checkSubChannel(h, it, cur, i)
                if (cur == null) {
                    val from = it.from ?: ctx.today
                    if (it.to != null && !it.to.isAfter(from)) admBad("body.items/$i/valid_to", "before_valid_from")
                    val r = h.createQuery(
                        "INSERT INTO app.code_list_item (list_key, code, label_en, label_bn, sort, attrs, valid_from, valid_to) VALUES (:k, :c, :en, :bn, :s, CAST(:a AS jsonb), :f, :t) RETURNING *",
                    ).bind("k", key).bind("c", it.code).bind("en", it.labelEn).bindAny("bn", it.labelBn).bind("s", it.sort).bind("a", (it.attrs ?: JsonObject(emptyMap())).toString())
                        .bind("f", from).bindAny("t", it.to).mapToMap().one()
                    after += itemJson(r)
                } else {
                    val curFrom = (cur["valid_from"] as java.sql.Date).toLocalDate()
                    val curTo = (cur["valid_to"] as java.sql.Date?)?.toLocalDate()
                    if (it.from != null && it.from != curFrom) admBad("body.items/$i/valid_from", "immutable", "a code's valid_from never changes; retire it with valid_to")
                    val newTo = if (it.hasTo) it.to else curTo
                    if (newTo != null && !newTo.isAfter(curFrom)) admBad("body.items/$i/valid_to", "before_valid_from")
                    if (it.hasTo && newTo != curTo && newTo != null && newTo.isBefore(ctx.today))
                        throw ApiProblem(ProblemCode.ERR_MASTER_EFFECTIVE_DATE_PAST, "a code is retired from today or later", errors = listOf(com.aktcl.aron.backend.platform.FieldError("body.items/$i/valid_to", "past")))
                    val newBn = if (it.hasBn) it.labelBn else cur["label_bn"] as String?
                    val curAttrs = attrsOf(cur["attrs"])
                    val newAttrs = it.attrs ?: curAttrs
                    val unchanged = cur["label_en"] == it.labelEn && cur["label_bn"] == newBn && (cur["sort"] as Number).toInt() == it.sort && curTo == newTo && curAttrs == newAttrs
                    if (unchanged) continue
                    before += itemJson(cur)
                    val r = h.createQuery("UPDATE app.code_list_item SET label_en = :en, label_bn = :bn, sort = :s, attrs = CAST(:a AS jsonb), valid_to = :t WHERE id = :id RETURNING *")
                        .bind("en", it.labelEn).bindAny("bn", newBn).bind("s", it.sort).bind("a", newAttrs.toString()).bindAny("t", newTo).bind("id", cur["id"]).mapToMap().one()
                    after += itemJson(r)
                }
            }
            if (key == SUB_CHANNEL && after.isNotEmpty()) syncSubChannels(h)
            if (after.isNotEmpty()) {
                h.createUpdate("UPDATE app.code_list SET updated_at = :at WHERE list_key = :k").bind("at", odt(ctx.now)).bind("k", key).execute()
                ctx.audit(h, "code_list", key, "put", JsonArray(before), JsonArray(after), reason)
                bumpContentVersion(h, ctx, "code list $key: ${after.size} item(s)")
            }
            loadList(h, key)
        }
    }
    call.admRespond(HttpStatusCode.OK, out)
}

/** `GET/POST /v1/admin/calendar/holidays`, `GET /v1/admin/code-lists`, `PUT /v1/admin/code-lists/{list_key}` (tag admin-calendar). */
fun Route.adminCalendarRoutes(d: AdminMasterDeps) {
    authenticated(d.guard) {
        get("/admin/calendar/holidays") { call.admRespond(HttpStatusCode.OK, listHolidays(call, d)) }
        post("/admin/calendar/holidays") { createHoliday(call, d) }
        post("/admin/calendar/holidays/{id}/revoke") { revokeHoliday(call, d) }
        get("/admin/calendar/working-days") { call.admRespond(HttpStatusCode.OK, workingDays(call, d)) }
        get("/admin/code-lists") { call.admRespond(HttpStatusCode.OK, listCodeLists(call, d)) }
        put("/admin/code-lists/{list_key}") { putCodeList(call, d) }
    }
}
