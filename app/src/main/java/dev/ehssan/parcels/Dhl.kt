package dev.ehssan.parcels

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Finds out whether DHL itself already shows a parcel as delivered, so the kiosk can flag it
 * even if the worker who handed it over forgot to press "mark as delivered" in the app.
 *
 * Two ways to ask, tried in this order:
 * 1. DHL's official "Shipment Tracking - Unified" API, if the user has a key for it (free, but
 *    DHL currently reviews new requests manually, so this may not be available right away).
 * 2. Otherwise (or if the official call fails), the same public tracking page the "Track on
 *    DHL" button opens, read with a hidden WebView — unofficial, no key needed, but not
 *    guaranteed to keep working if DHL changes that page. See DhlWeb.
 */
object Dhl {

    private const val BASE = "https://api-eu.dhl.com/track/shipments?trackingNumber="

    /** Don't ask DHL about the same waiting parcel more often than this. */
    private const val MIN_RECHECK_MS = 3L * 60 * 60 * 1000

    /** A small gap between parcels so we're not hammering DHL back-to-back. */
    private const val DELAY_BETWEEN_CALLS_MS = 1200L

    /** The official key's free daily quota is 250 calls; stay under it with a safety margin. */
    private const val DAILY_CALL_CAP = 220

    private fun cfg(ctx: Context) = ctx.getSharedPreferences("pd_cfg", Context.MODE_PRIVATE)

    /** Whether the user turned the auto-check feature on in Settings. No key is required for this. */
    fun enabled(ctx: Context) = cfg(ctx).getBoolean("dhl_on", false)
    fun setEnabled(ctx: Context, on: Boolean) = cfg(ctx).edit().putBoolean("dhl_on", on).apply()

    /** Optional: an official DHL API key, for the more reliable (but currently hard to get) method. */
    fun apiKey(ctx: Context): String = cfg(ctx).getString("dhl_key", "") ?: ""
    fun setApiKey(ctx: Context, key: String) = cfg(ctx).edit().putString("dhl_key", key.trim()).apply()
    fun hasApiKey(ctx: Context) = apiKey(ctx).isNotEmpty()

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** How many official-API calls are still allowed today, for display in Settings. */
    fun remainingToday(ctx: Context): Int {
        val c = cfg(ctx)
        val used = if (c.getString("dhl_count_day", "") == today()) c.getInt("dhl_count", 0) else 0
        return (DAILY_CALL_CAP - used).coerceAtLeast(0)
    }

    /** Reserves one official-API call against today's quota. False if the quota is used up. */
    private fun useOneCall(ctx: Context): Boolean {
        val c = cfg(ctx)
        val t = today()
        val used = if (c.getString("dhl_count_day", "") == t) c.getInt("dhl_count", 0) else 0
        if (used >= DAILY_CALL_CAP) return false
        c.edit().putString("dhl_count_day", t).putInt("dhl_count", used + 1).apply()
        return true
    }

    private fun isDeliveredViaApi(key: String, tracking: String): Boolean? {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(BASE + URLEncoder.encode(tracking.trim(), "UTF-8"))
            conn = url.openConnection() as HttpURLConnection
            conn.setRequestProperty("DHL-API-Key", key)
            conn.setRequestProperty("Accept", "application/json")
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().readText()
            val shipments = JSONObject(body).optJSONArray("shipments") ?: return null
            if (shipments.length() == 0) return null
            val status = shipments.getJSONObject(0).optJSONObject("status") ?: return null
            return status.optString("statusCode").equals("delivered", ignoreCase = true)
        } catch (e: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    /** True/false if we got a clear answer, null if we couldn't tell this time (try again later). */
    private fun isDelivered(ctx: Context, tracking: String): Boolean? {
        if (tracking.isBlank()) return null
        val key = apiKey(ctx)
        if (key.isNotEmpty() && useOneCall(ctx)) {
            val r = isDeliveredViaApi(key, tracking)
            if (r != null) return r
        }
        return DhlWeb.isDelivered(ctx, tracking)
    }

    /**
     * Checks every waiting parcel that has a tracking number and is due for a check.
     * Blocking (makes network calls / loads pages) — always run this off the main thread.
     * Returns the parcels that just turned out to be delivered on DHL's side.
     */
    fun checkPending(ctx: Context, db: Db): List<Parcel> {
        if (!enabled(ctx)) return emptyList()
        val now = System.currentTimeMillis()
        val found = ArrayList<Parcel>()
        val candidates = db.all(false).filter {
            it.tracking.isNotBlank() && it.dhlDelivered == 0L && now - it.dhlChecked > MIN_RECHECK_MS
        }
        var first = true
        for (p in candidates) {
            if (!first) try { Thread.sleep(DELAY_BETWEEN_CALLS_MS) } catch (e: InterruptedException) {}
            first = false
            val delivered = isDelivered(ctx, p.tracking)
            p.dhlChecked = System.currentTimeMillis()
            if (delivered == true) {
                p.dhlDelivered = p.dhlChecked
                found.add(p)
            }
            db.update(p)
        }
        return found
    }
}
