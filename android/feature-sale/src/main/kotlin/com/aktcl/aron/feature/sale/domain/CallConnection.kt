package com.aktcl.aron.feature.sale.domain

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.aktcl.aron.core.database.dao.CaptureDao
import com.aktcl.aron.core.database.dao.PrintDao
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * D-GEOCALL-03 (contract 1.37.0 `CallConnection`): the cheap connection facts a call carries to the server when it closes. Android gives them for free:
 * the active network's transport and validated flag and its signal strength, the printer link the app already tracks, and the position of the fix the call
 * already held (kept only when a memo of the call was printed). NO speed test, NO new permission, NO sensor started: this reads state, it never samples.
 * The JSON text is stored on `visit_close.connection_json` and sent as `visit_close.connection`.
 */
fun interface CallConnectionProbe {
    /** The facts for the call [visitUuid] as a `CallConnection` JSON object, or null when nothing could be read (never throws into the close). */
    suspend fun connectionJson(visitUuid: String): String?

    companion object { val None = CallConnectionProbe { null } }
}

/** The pure part: assembles the contract object, dropping what is unknown. */
object CallConnectionJson {
    /** `wifi`, `cellular`, `ethernet`, `other` or `none` from the transports of the active network (null network = none). */
    fun netType(hasNetwork: Boolean, wifi: Boolean, cellular: Boolean, ethernet: Boolean): String = when {
        !hasNetwork -> "none"
        wifi -> "wifi"
        cellular -> "cellular"
        ethernet -> "ethernet"
        else -> "other"
    }

    /** A usable dBm value (the contract's -200..0), or null: the platform's "unspecified" and out-of-range values are no fact. */
    fun signalDbm(raw: Int?): Int? = raw?.takeIf { it in -200..0 }

    fun build(
        netType: String, online: Boolean, signalDbm: Int?, printerConnected: Boolean?, printLat: Double?, printLng: Double?, printAccuracyM: Double?,
    ): String {
        val hasPos = printLat != null && printLng != null && printLat.isFinite() && printLng.isFinite()
        val m = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("net_type" to JsonPrimitive(netType), "online" to JsonPrimitive(online))
        signalDbm?.let { m["signal_dbm"] = JsonPrimitive(it) }
        printerConnected?.let { m["printer_connected"] = JsonPrimitive(it) }
        if (hasPos) {
            m["print_lat"] = JsonPrimitive(printLat)
            m["print_lng"] = JsonPrimitive(printLng)
            printAccuracyM?.takeIf { it.isFinite() && it >= 0 }?.let { m["print_accuracy_m"] = JsonPrimitive(it) }
        }
        return JsonObject(m).toString()
    }
}

/**
 * Reads the facts when the call closes. [printerLinked] is the shell's answer to "is a printer linked now" (null when it does not know). The print position is
 * the call's own stored fix, used only when one of the call's memos has a `printed` event, so nothing is sampled for it.
 */
class AndroidCallConnectionProbe(
    private val context: Context,
    private val capture: CaptureDao,
    private val print: PrintDao,
    private val printerLinked: () -> Boolean?,
) : CallConnectionProbe {
    // ACCESS_NETWORK_STATE is a normal permission the SR, AMO and TSO manifests already hold (nothing new is asked); a SecurityException would be caught below
    @SuppressLint("MissingPermission")
    override suspend fun connectionJson(visitUuid: String): String? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val type = CallConnectionJson.netType(
            caps != null, caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true, caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true,
        )
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        // API 29+: NetworkCapabilities.getSignalStrength needs no permission; the platform's "unspecified" value is no fact
        val signal = if (caps != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) CallConnectionJson.signalDbm(caps.signalStrength) else null
        var lat: Double? = null; var lng: Double? = null; var acc: Double? = null
        val visit = capture.visit(visitUuid)
        if (visit != null) {
            val printed = capture.memosOn(visit.meta.businessDate).filter { it.visitClientUuid == visitUuid }.any { m -> print.eventsOf(m.clientUuid).any { it.outcome == "printed" } }
            if (printed) capture.fix(visit.fixClientUuid)?.takeIf { it.lat != null && it.lng != null }?.let { lat = it.lat; lng = it.lng; acc = it.accuracyM }
        }
        CallConnectionJson.build(type, online, signal, printerLinked(), lat, lng, acc)
    }.getOrNull()
}
