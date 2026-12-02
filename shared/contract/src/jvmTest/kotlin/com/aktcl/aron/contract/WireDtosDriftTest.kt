package com.aktcl.aron.contract

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Compares every member of the wire DTOs (WireDtos.kt) with the fields of the contract slices
 * (contract/slices/schemas, generated from contract/openapi.yaml): name, required, nullable and JSON type.
 * A renamed, added, dropped, retyped or re-nullabled field on either side fails `:shared:contract:jvmTest`.
 */
@OptIn(ExperimentalSerializationApi::class)
class WireDtosDriftTest {
    private val slicesDir = File(System.getProperty("aron.slices") ?: error("system property aron.slices is not set"))

    @Suppress("UNCHECKED_CAST")
    private fun slice(name: String): Map<String, Any?> {
        val doc = org.snakeyaml.engine.v2.api.Load(org.snakeyaml.engine.v2.api.LoadSettings.builder().build())
            .loadFromString(File(slicesDir, "$name.yaml").readText()) as Map<String, Any?>
        return doc[name] as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun members(s: Map<String, Any?>): Pair<Map<String, Map<String, Any?>>, Set<String>> {
        val parts = (s["allOf"] as List<Map<String, Any?>>?)?.map { if (it.containsKey("\$ref")) slice(refName(it)) else it } ?: listOf(s)
        val props = LinkedHashMap<String, Map<String, Any?>>()
        val req = HashSet<String>()
        for (p in parts) {
            (p["properties"] as Map<String, Map<String, Any?>>?)?.let(props::putAll)
            (p["required"] as List<String>?)?.let(req::addAll)
        }
        return props to req
    }

    private fun refName(s: Map<String, Any?>) = (s["\$ref"] as String).substringAfterLast('/')

    @Suppress("UNCHECKED_CAST")
    private fun isNullable(s: Map<String, Any?>): Boolean {
        val t = s["type"]
        if (t is List<*> && "null" in t) return true
        return (s["oneOf"] as List<Map<String, Any?>>?)?.any { it["type"] == "null" } == true
    }

    @Suppress("UNCHECKED_CAST")
    private fun nonNull(s: Map<String, Any?>): Map<String, Any?> {
        var r = s
        (s["oneOf"] as List<Map<String, Any?>>?)?.filter { it["type"] != "null" }?.singleOrNull()?.let { r = it }
        val t = r["type"]
        if (t is List<*>) r = r + ("type" to t.filter { it != "null" }.single())
        return r
    }

    /** The JSON kind the Kotlin side must have for a slice property schema, as a tag compared with [kindOf]. */
    @Suppress("UNCHECKED_CAST")
    private fun expectedKind(raw: Map<String, Any?>): String {
        val s = nonNull(raw)
        if (s.containsKey("\$ref")) {
            val n = refName(s)
            return when (n) {
                "Id", "Mtk", "MtkNonNegative" -> "LONG"
                "RadioEnvironment", "SyncRecord" -> "OBJECT"
                else -> {
                    val t = slice(n)
                    when (t["type"]) {
                        "string" -> "STRING"
                        "integer" -> if (t["format"] == "int64") "LONG" else "INT"
                        "number" -> "DOUBLE"
                        "object", null -> if (n in WireDtoNames.all) "CLASS:$n" else "ELEMENT"
                        else -> "ELEMENT" // multi-type alias (JsonScalar): raw JSON on the phone
                    }
                }
            }
        }
        return when (s["type"]) {
            "string" -> "STRING"
            "boolean" -> "BOOLEAN"
            "integer" -> if (s["format"] == "int64") "LONG" else "INT"
            "number" -> "DOUBLE"
            "array" -> "LIST<" + expectedKind(s["items"] as Map<String, Any?>) + ">"
            "object" -> if (s.containsKey("additionalProperties") && !s.containsKey("properties"))
                "MAP<" + expectedKind(s["additionalProperties"] as Map<String, Any?>) + ">" else "NESTED_OR_OBJECT"
            else -> error("unhandled $s")
        }
    }

    private fun kindOf(d: SerialDescriptor): String = when {
        d.serialName.removeSuffix("?") == "kotlinx.serialization.json.JsonObject" -> "OBJECT"
        d.kind == PrimitiveKind.STRING -> "STRING"
        d.kind == PrimitiveKind.BOOLEAN -> "BOOLEAN"
        d.kind == PrimitiveKind.INT -> "INT"
        d.kind == PrimitiveKind.LONG -> "LONG"
        d.kind == PrimitiveKind.DOUBLE -> "DOUBLE"
        d.kind == StructureKind.LIST -> "LIST<" + kindOf(d.getElementDescriptor(0)) + ">"
        d.kind == StructureKind.MAP -> "MAP<" + kindOf(d.getElementDescriptor(1)) + ">"
        d.serialName == "kotlinx.serialization.json.JsonObject" -> "OBJECT"
        d.serialName.startsWith("kotlinx.serialization.json.Json") -> "ELEMENT"
        else -> "CLASS:" + d.serialName.removeSuffix("?").substringAfterLast('.')
    }

    private fun matches(expected: String, actual: String): Boolean = when {
        expected == actual -> true
        expected == "NESTED_OR_OBJECT" -> actual == "OBJECT" || actual.startsWith("CLASS:")
        expected.startsWith("LIST<") && actual.startsWith("LIST<") ->
            matches(expected.removePrefix("LIST<").removeSuffix(">"), actual.removePrefix("LIST<").removeSuffix(">"))
        expected.startsWith("MAP<") && actual.startsWith("MAP<") ->
            matches(expected.removePrefix("MAP<").removeSuffix(">"), actual.removePrefix("MAP<").removeSuffix(">"))
        // an unmirrored schema (TargetRow, Directive, ...) is carried as raw JSON on the phone
        expected == "ELEMENT" -> actual == "ELEMENT" || actual == "OBJECT"
        else -> false
    }

    private fun check(name: String, d: SerialDescriptor, sch: Map<String, Any?>) {
        val (props, req) = members(sch)
        val actualNames = (0 until d.elementsCount).map { d.getElementName(it) }
        assertEquals(props.keys.toSet(), actualNames.toSet(), "$name: member names differ from the contract")
        for (i in 0 until d.elementsCount) {
            val p = d.getElementName(i)
            val ps = props.getValue(p)
            val where = "$name.$p"
            val nul = isNullable(ps)
            val hasDefault = nonNull(ps).containsKey("default") && !nul
            if (p in req) {
                assertFalse(d.isElementOptional(i), "$where: required in the contract, must have no default")
                assertEquals(nul, d.getElementDescriptor(i).isNullable, "$where: nullability differs")
            } else {
                assertTrue(d.isElementOptional(i), "$where: optional in the contract, needs a default")
                // optional without a schema default is nullable (null = absent); with a default it follows the schema
                assertEquals(nul || !hasDefault, d.getElementDescriptor(i).isNullable, "$where: nullability differs")
            }
            val exp = expectedKind(ps)
            val act = kindOf(d.getElementDescriptor(i))
            assertTrue(matches(exp, act), "$where: contract says $exp, Kotlin has $act")
            // inline objects (also as list items) are generated as nested classes: check them member by member too
            val ns = nonNull(ps)
            val inline = if (ns["type"] == "array") nonNull(ns["items"] as Map<String, Any?>) else ns
            if (inline["type"] == "object" && inline.containsKey("properties")) {
                val ed = d.getElementDescriptor(i)
                check(where, if (ns["type"] == "array") ed.getElementDescriptor(0) else ed, inline)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun nestedOf(ownerSchema: Map<String, Any?>, prop: String): Map<String, Any?> {
        val ps = members(ownerSchema).first.getValue(prop)
        return (if (ps["type"] == "array") ps["items"] else ps) as Map<String, Any?>
    }

    @Test
    fun everyWireDtoMatchesItsSlice() {
        for ((name, ser) in WireDtoNames.serializers) {
            check(name, ser.descriptor, slice(name))
        }
    }

    @Test
    fun nestedObjectsMatchTheirSlices() {
        check("BundleMeta.paged_sections", serializer<PagedSection>().descriptor, nestedOf(slice("BundleMeta"), "paged_sections"))
        check("SyncBatchResponse.summary", serializer<SyncBatchSummary>().descriptor, nestedOf(slice("SyncBatchResponse"), "summary"))
    }

    @Test
    fun slicesAreNotStaleAgainstTheContract() {
        for (name in WireDtoNames.all + setOf("MasterAudit")) {
            assertEquals(OpenApi.schema(name), slice(name), "slice $name differs from contract/openapi.yaml: run tools/slice-contract.py and gen_wire_dtos.py")
        }
    }

    @Test
    fun wireNullsFollowR7() {
        val fix = GeoFix(
            purpose = "visit_open", fixStatus = "timeout", lat = null, lng = null, accuracyM = null, provider = "fused", isMock = false, reused = false,
            device = FixDeviceState(deviceOwner = true, devOptionsEnabled = false, adbEnabled = false, autoTimeEnabled = true, mockAppPresent = false),
        )
        val obj = request.encodeToJsonElement(GeoFixWire, fix).jsonObject
        for (k in listOf("lat", "lng", "accuracy_m")) assertTrue(obj[k] is kotlinx.serialization.json.JsonNull, "$k must be explicit null")
        assertFalse(obj.containsKey("altitude_m"), "optional null members stay omitted")
        val dev = request.encodeToJsonElement(LoginDeviceWire, LoginDevice(deviceId = 1, bindOrdinal = null, memoSeqBlockSize = 500)).jsonObject
        assertTrue(dev["bind_ordinal"] is kotlinx.serialization.json.JsonNull)
        // nested: the fix inside an attendance payload keeps its nulls too
        val att = request.encodeToJsonElement(AttendanceEventPayload.serializer(), AttendanceEventPayload(kind = "check_in", fix = fix)).jsonObject
        assertTrue(att.getValue("fix").jsonObject["lat"] is kotlinx.serialization.json.JsonNull)
        assertEquals(
            Json.parseToJsonElement("""{"purpose":"visit_open","fix_status":"timeout","lat":null,"lng":null,"accuracy_m":null,"provider":"fused","is_mock":false,"reused":false,"device":{"device_owner":true,"dev_options_enabled":false,"adb_enabled":false,"auto_time_enabled":true,"mock_app_present":false}}"""),
            Json.parseToJsonElement(request.encodeToString(GeoFixWire, fix)),
        )
    }

    @Suppress("UNCHECKED_CAST")
    /**
     * R7 below the top level: a List<T> member of an R7 class T carries T's Wire serializer on its type argument, and a
     * nested class with required-nullable members gets its own (gen_wire_dtos.py). An encoder that omits nulls keeps
     * every required key in every list element, also two levels down (TargetAchievement.children[].rows[]).
     */
    @Test
    fun wireNullsHoldInListsAndNestedClasses() {
        val nullRow = TargetAchievementRow(
            productLevel = "variant", productId = 7, name = "V", unit = "stick", targetQty = "100.000", achievedQty = "40.000",
            tilldateTargetQty = "0.000", remainingQty = "60.000", categoryCode = "CIG", targetQtyBase = 100, achievedQtyBase = 40,
            tilldateTargetQtyBase = null, remainingQtyBase = 60, remainingTilldateQtyBase = null, achievementPctBp = null, tilldateAchievementPctBp = null,
        )
        val zone = NodeRef(type = "zone", id = 9)
        val answer = TargetAchievement(
            month = "2026-10", asOf = "2026-10-29T06:00:00Z", node = NodeRef(type = "territory", id = 3), tilldateBasis = "working_days",
            rows = listOf(nullRow), day = "2026-10-29", elapsedDays = 22, periodDays = 26, lastUpdatedAt = null,
            children = listOf(TargetAchievementNode(node = zone, elapsedDays = 0, periodDays = 0, rows = listOf(nullRow))),
        )
        val obj = request.encodeToJsonElement(TargetAchievementWire, answer).jsonObject
        val keys = listOf("tilldate_target_qty_base", "remaining_tilldate_qty_base", "achievement_pct_bp", "tilldate_achievement_pct_bp")
        fun rowsOf(o: JsonObject) = o.getValue("rows").jsonArray.map { it.jsonObject }
        val child = obj.getValue("children").jsonArray.single().jsonObject
        for (row in rowsOf(obj) + rowsOf(child)) for (k in keys) assertTrue(row[k] is JsonNull, "$k must be an explicit null in $row")
        assertTrue(obj["last_updated_at"] is JsonNull)
        assertFalse(rowsOf(obj).single().containsKey("achievement_pct"), "optional null members stay omitted")
        // the same through the plain serializer of the owner: the type-argument serializer is part of the class
        val plain = request.encodeToJsonElement(TargetAchievementNode.serializer(), answer.children!!.single()).jsonObject
        assertTrue(rowsOf(plain).single()["tilldate_achievement_pct_bp"] is JsonNull)
        // a nested class (inline object in the contract) with required-nullable members
        val cpr = NationalBrandCpr(
            date = "2026-10-29", tillTime = true, asOf = "2026-10-29T06:00:00Z", lastUpdatedAt = null, targetOutlets = 0, successfulCalls = 0,
            denominator = "target_outlets", brands = listOf(NationalBrandCprBrands(brandCode = "B", brandName = "B", outletsBought = 0, cprBp = null, cprOfSuccessfulBp = null, cprOfTargetBp = null)),
        )
        val brand = request.encodeToJsonElement(NationalBrandCprWire, cpr).jsonObject.getValue("brands").jsonArray.single().jsonObject
        for (k in listOf("cpr_bp", "cpr_of_successful_bp", "cpr_of_target_bp")) assertTrue(brand[k] is JsonNull, "$k must be an explicit null")
        // decoding is unchanged: the explicit nulls read back to the same value
        assertEquals(answer, response.decodeFromJsonElement(TargetAchievementWire, obj))
    }

    private fun enumValues(slice: Map<String, Any?>): List<String> = (slice["enum"] as List<Any?>).map { it.toString() }

    @Test
    fun rulesGeoWireNamesEqualTheContract() {
        // shared:rules keeps its own enums (no dependency on the contract); their wire names must be the contract's
        assertEquals(enumValues(slice("GeoVerdict")).toSet(), com.aktcl.aron.rules.GeoVerdict.entries.map { it.wire }.toSet())
        val action = (members(slice("DeviceGeoVerdict")).first.getValue("action")["enum"] as List<*>).map { it.toString() }.toSet()
        // refresh_offered is a screen state (offer a second fix), never sent: the record carries the final action
        assertEquals(action, com.aktcl.aron.rules.GeoAction.entries.map { it.wire }.toSet() - "refresh_offered")
        assertEquals(enumValues(slice("LocationBasis")).toSet(), setOf("master", "provisional", "placeholder", "none"))
    }

    @Test
    fun everyGeneratedClassRedactsItsSecretMembers() {
        val pattern = Regex("password|token|otp|secret|totp|recovery_codes|attestation|^code$|qr_payload|qr_text")
        val notSecret = setOf("token_id", "token_prefix", "enrolment_token_id", "temporary_password_expires_at")
        // line endings normalised: a Windows checkout (core.autocrlf) has CRLF, the class pattern below expects LF
        val src = File(System.getProperty("aron.slices")).resolve("../../../shared/contract/src/commonMain/kotlin/com/aktcl/aron/contract/WireDtos.kt")
            .canonicalFile.readText().replace("\r\n", "\n")
        val blocks = Regex("""(?s)@Serializable\ndata class (\w+)\((.*?)\n\)(.*?)(?=\n@Serializable|\n/\*\*|\nobject |\z)""").findAll(src).toList()
        assertTrue(blocks.size >= 60, "found only ${blocks.size} generated classes")
        var secretMembers = 0
        for (b in blocks) {
            val secrets = Regex("""@SerialName\("([a-z_0-9]+)"\)""").findAll(b.groupValues[2]).map { it.groupValues[1] }
                .filter { it !in notSecret && pattern.containsMatchIn(it) }.toList()
            if (secrets.isEmpty()) continue
            secretMembers += secrets.size
            val tail = b.groupValues[3]
            assertTrue("override fun toString" in tail, "${b.groupValues[1]} has secret members $secrets but no redacting toString")
            for (m in secrets) {
                val kt = m.split('_').mapIndexed { i, w -> if (i == 0) w else w.replaceFirstChar { it.uppercase() } }.joinToString("")
                assertTrue("$kt=***" in tail, "${b.groupValues[1]}.$kt is printed by toString")
            }
        }
        assertTrue(secretMembers >= 12, "expected the auth/enrolment secrets to be found, saw $secretMembers")
    }

    @Test
    fun secretsAreNeverPrinted() {
        val s = LoginRequest("u", "hunter2", "web").toString() + RefreshRequest(refreshToken = "tok-abc", grant = "full") +
            TokenPair(accessToken = "acc-xyz", accessExpiresAt = "t", refreshToken = "ref-xyz", refreshExpiresAt = "t", scopeVersion = 1, serverTime = "t")
        assertFalse(listOf("hunter2", "tok-abc", "acc-xyz", "ref-xyz").any { it in s }, s)
    }

    @Test
    fun everyRequestedSchemaHasADto() {
        val requested = listOf(
            "LoginRequest", "LoginResponse", "UserSummary", "ScopeSummary", "NodeRef", "LoginDevice", "RefreshRequest", "TokenPair",
            "LogoutRequest", "BundleMeta", "BundleUser", "Route", "RouteSnapshot", "RouteCalendar", "BundleOutlet", "Sku", "SkuPrice", "OpenMemo",
            "RecordEnvelope", "GeoFix", "FixDeviceState", "GnssSummary", "DeviceGeoVerdict", "AttendanceEventPayload",
            "StockMovementPayload", "VisitPayload", "VisitClosePayload", "MemoPayload", "MemoLinePayload", "MemoDiscountPayload",
            "QcLinePayload", "PlayIntegrityUnavailable", "ChangePasswordRequest", "DeviceStatusReport", "EnrolDeviceRequest", "Me", "DeviceOtp",
            "JwkEcPublicDevice", "DeviceInfo", "PermissionGrant", "AppControlPolicy", "BlockingSchedule", "DevicePolicy", "EnrolDeviceResponse",
            "TimeAnchor", "Resolution", "RouteDayState", "ServerTotals", "ResolvedConfigValue", "FieldError", "Problem",
            "SyncBatchRequest", "SyncBatchResponse", "RecordAck",
            // contract 1.10.0 (TSO manual build s3.4 step 2): the two record payloads and the phone's read DTOs
            "SupportTicketPayload", "SupportTicketEventPayload", "SupportTicket", "SupportTicketPage", "SupportTicketEvent",
            "SupportTicketDetail", "SupportTicketSummary", "NotificationItem", "NotificationInbox", "NotificationReadRequest",
            "NotificationReadResult", "NationalBrandCpr", "NationalSegmentShare", "LoginSubmitUserRow", "NationalLoginSubmitUsers",
            "TargetAchievementRow", "TargetAchievementNode", "TargetAchievement",
            // contract 1.37.0 (D-GEOCALL-03): the connection facts of a closing call
            "CallConnection",
        )
        assertEquals(requested.toSet(), WireDtoNames.serializers.keys)
    }

    @Test
    fun wireNamesAreTheSnakeCaseSerialNames() {
        // a member whose SerialName were dropped would serialise camelCase: every element name must be snake_case
        for ((name, ser) in WireDtoNames.serializers) for (i in 0 until ser.descriptor.elementsCount) {
            assertTrue(Regex("[a-z][a-z0-9]*(_[a-z0-9]+)*").matches(ser.descriptor.getElementName(i))) { "$name.${ser.descriptor.getElementName(i)}" }
        }
    }

    private val request = Json { explicitNulls = false; encodeDefaults = false }
    private val response = Json { ignoreUnknownKeys = true }

    @Test
    fun requestsOmitNullsAndResponsesIgnoreUnknownKeys() {
        val text = request.encodeToString(LoginRequest.serializer(), LoginRequest("u", "p", "app_sr", null))
        assertEquals("""{"username":"u","password":"p","client":"app_sr"}""", text)
        val back = response.decodeFromString(
            LogoutRequest.serializer(), """{"scope":"all","refresh_token":null,"brand_new_field":{"a":1}}""",
        )
        assertEquals(LogoutRequest(scope = "all", refreshToken = null), back)
    }

    @Test
    fun serialNameOfEveryElementIsDeclared() {
        // guards against hand edits of the generated file: each DTO property carries an explicit @SerialName
        val src = File(System.getProperty("aron.slices")).resolve("../../../shared/contract/src/commonMain/kotlin/com/aktcl/aron/contract/WireDtos.kt")
            .canonicalFile.readText()
        val props = Regex("""^\s+(?:@SerialName\("[^"]+"\) )?val \S+:""", RegexOption.MULTILINE).findAll(src).toList()
        assertTrue(props.isNotEmpty())
        assertTrue(props.all { it.value.contains("@SerialName") }, "every DTO member needs @SerialName")
        assertTrue(src.contains(SerialName::class.simpleName!!))
    }
}

/** Serializers of every wire DTO, keyed by the contract schema name. */
internal object WireDtoNames {
    val serializers: Map<String, KSerializer<*>> = mapOf(
        "LoginRequest" to serializer<LoginRequest>(), "LoginResponse" to serializer<LoginResponse>(),
        "UserSummary" to serializer<UserSummary>(), "ScopeSummary" to serializer<ScopeSummary>(),
        "NodeRef" to serializer<NodeRef>(), "LoginDevice" to serializer<LoginDevice>(),
        "RefreshRequest" to serializer<RefreshRequest>(), "TokenPair" to serializer<TokenPair>(),
        "LogoutRequest" to serializer<LogoutRequest>(), "BundleMeta" to serializer<BundleMeta>(),
        "BundleUser" to serializer<BundleUser>(), "Route" to serializer<Route>(),
        "RouteSnapshot" to serializer<RouteSnapshot>(), "RouteCalendar" to serializer<RouteCalendar>(), "BundleOutlet" to serializer<BundleOutlet>(),
        "Sku" to serializer<Sku>(), "SkuPrice" to serializer<SkuPrice>(), "OpenMemo" to serializer<OpenMemo>(),
        "RecordEnvelope" to serializer<RecordEnvelope>(), "GeoFix" to serializer<GeoFix>(),
        "FixDeviceState" to serializer<FixDeviceState>(), "GnssSummary" to serializer<GnssSummary>(),
        "DeviceGeoVerdict" to serializer<DeviceGeoVerdict>(), "AttendanceEventPayload" to serializer<AttendanceEventPayload>(),
        "StockMovementPayload" to serializer<StockMovementPayload>(), "VisitPayload" to serializer<VisitPayload>(),
        "VisitClosePayload" to serializer<VisitClosePayload>(), "CallConnection" to serializer<CallConnection>(), "MemoPayload" to serializer<MemoPayload>(),
        "MemoLinePayload" to serializer<MemoLinePayload>(), "MemoDiscountPayload" to serializer<MemoDiscountPayload>(),
        "QcLinePayload" to serializer<QcLinePayload>(),
        "PlayIntegrityUnavailable" to serializer<PlayIntegrityUnavailable>(), "ChangePasswordRequest" to serializer<ChangePasswordRequest>(),
        "DeviceStatusReport" to serializer<DeviceStatusReport>(), "EnrolDeviceRequest" to serializer<EnrolDeviceRequest>(),
        "Me" to serializer<Me>(), "DeviceOtp" to serializer<DeviceOtp>(),
        "JwkEcPublicDevice" to serializer<JwkEcPublicDevice>(), "DeviceInfo" to serializer<DeviceInfo>(),
        "PermissionGrant" to serializer<PermissionGrant>(), "AppControlPolicy" to serializer<AppControlPolicy>(),
        "BlockingSchedule" to serializer<BlockingSchedule>(), "DevicePolicy" to serializer<DevicePolicy>(),
        "EnrolDeviceResponse" to serializer<EnrolDeviceResponse>(), "TimeAnchor" to serializer<TimeAnchor>(),
        "Resolution" to serializer<Resolution>(), "RouteDayState" to serializer<RouteDayState>(),
        "ServerTotals" to serializer<ServerTotals>(), "ResolvedConfigValue" to serializer<ResolvedConfigValue>(),
        "FieldError" to serializer<FieldError>(), "Problem" to serializer<Problem>(), "SyncBatchRequest" to serializer<SyncBatchRequest>(),
        "SyncBatchResponse" to serializer<SyncBatchResponse>(), "RecordAck" to serializer<RecordAck>(),
        // contract 1.10.0 (TSO manual build)
        "SupportTicketPayload" to serializer<SupportTicketPayload>(), "SupportTicketEventPayload" to serializer<SupportTicketEventPayload>(),
        "SupportTicket" to serializer<SupportTicket>(), "SupportTicketPage" to serializer<SupportTicketPage>(),
        "SupportTicketEvent" to serializer<SupportTicketEvent>(), "SupportTicketDetail" to serializer<SupportTicketDetail>(),
        "SupportTicketSummary" to serializer<SupportTicketSummary>(), "NotificationItem" to serializer<NotificationItem>(),
        "NotificationInbox" to serializer<NotificationInbox>(), "NotificationReadRequest" to serializer<NotificationReadRequest>(),
        "NotificationReadResult" to serializer<NotificationReadResult>(), "NationalBrandCpr" to serializer<NationalBrandCpr>(),
        "NationalSegmentShare" to serializer<NationalSegmentShare>(), "LoginSubmitUserRow" to serializer<LoginSubmitUserRow>(),
        "NationalLoginSubmitUsers" to serializer<NationalLoginSubmitUsers>(), "TargetAchievementRow" to serializer<TargetAchievementRow>(),
        "TargetAchievementNode" to serializer<TargetAchievementNode>(), "TargetAchievement" to serializer<TargetAchievement>(),
    )
    val all: Set<String> = serializers.keys
}
