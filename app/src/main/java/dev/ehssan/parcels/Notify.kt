package dev.ehssan.parcels

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/** Local notification shown when DHL's own tracking says a parcel was delivered, so a worker
 *  who isn't looking at the app right now still finds out it needs confirming. */
object Notify {
    private const val CHANNEL = "dhl_status"

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, L.t("إشعارات DHL"), NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    fun deliveredByDhl(ctx: Context, p: Parcel) {
        ensureChannel(ctx)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(ctx, MainActivity::class.java)
        intent.putExtra("open_parcel", p.id)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        val pi = PendingIntent.getActivity(
            ctx, p.id.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(L.t("جاهزة للتسليم"))
            .setContentText(L.dhlReady(p.name))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(("dhl_" + p.id).hashCode(), n)
    }
}
