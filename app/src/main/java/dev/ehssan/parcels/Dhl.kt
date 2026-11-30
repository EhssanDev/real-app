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
 * Asks DHL's own "Shipment Tracking - Unified" API (free, self-service key from
 * developer.dhl.com) whether a parcel has already been delivered, so the kiosk can flag it
 * even if the worker who handed it over forgot to press "mark as delivered" in the app.
 */
object Dhl {

    private const val BASE = "https://api-eu.dhl.com/track/shipments?trackingNumber="

    /** Don't ask DHL about the same waiting parcel more often than this. */
    private const val MIN_RECHECK_MS = 3L * 60 * 60 * 1000

    /** DHL's sandbox key allows at most 1 call/second. */
    private const val DELAY_BETWEEN_CALLS_MS = 1100L

    /** The free key's daily quota is 250 calls; stay under it with a safety margin. */
    private const val DAILY_CALL_CAP = 220

    private fun cfg(ctx: Context) = ctx.getSharedPreferences("pd_cfg", Context.MODE_PRIVATE)

    fun apiKey(ctx: Context): String = cfg(ctx).getString("dhl_key", "") ?: ""
    fun setApiKey(ctx: Context, key: String) = cfg(ctx).edit().putString("dhl_key", key.trim()).apply()
    fun enabled(ctx: Context) = apiKey(ctx).isNotEmpty()

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** How many DHL calls are still allowed today, for display in Settings. */
    fun remainingToday(ctx: Context): Int {
        val c = cfg(ctx)
        val used = if (c.getString("dhl_count_day", "") == today()) c.getInt("dhl_count", 0) else 0
        return (DAILY_CALL_CAP - used).coerceAtLeast(0)
    }

    /** Reserves one call against today's quota. Returns false if the quota is already used up. */
    private fun useOneCall(ctx: Context): Boolean {
        val c = cfg(ctx)
        val t = today()
        val used = if (c.getString("dhl_count_day", "") == t) c.getInt("dhl_count", 0) else 0
        if (used >= DAILY_CALL_CAP) return false
        c.edit().putString("dhl_count_day", t).putInt("dhl_count", used + 1).apply()
        return true
    }

    /** True/false if DHL answered clearly, null on any network/parse problem (just try again later). */
    private fun isDelivered(ctx: Context, tracking: String): Boolean? {
        val key = apiKey(ctx)
        if (key.isEmpty() || tracking.isBlank()) return null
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

    /**
     * Checks every waiting parcel that has a tracking number and is due for a check.
     * Blocking (makes network calls) — always run this off the main thread.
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
            if (!useOneCall(ctx)) break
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
