package com.remoteview.lite

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.remoteview.lite.service.ActionReceiver
import com.remoteview.lite.service.ShareService
import com.remoteview.lite.ui.IncomingActivity
import com.remoteview.lite.ui.MainActivity

object Notifications {
    const val CH_STANDBY = "standby"
    const val CH_INCOMING = "incoming"
    const val CH_SESSION = "session"

    const val ID_STANDBY = 1
    const val ID_SESSION = 2

    fun incomingId(sid: String) = 1000 + (sid.hashCode() and 0xFFFFF)

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_STANDBY, "Ready for connections", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Shown while the app is listening for connection requests."
                    setShowBadge(false)
                },
                NotificationChannel(CH_INCOMING, "Connection requests", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Someone asks to view this device."
                },
                NotificationChannel(CH_SESSION, "Active session", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown for as long as this device's screen is being viewed."
                    setShowBadge(false)
                },
            )
        )
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS
    )

    fun standby(ctx: Context, address: String?): Notification =
        NotificationCompat.Builder(ctx, CH_STANDBY)
            .setSmallIcon(R.drawable.ic_standby)
            .setContentTitle("Ready for connection requests")
            .setContentText(address?.let { "Your address: ${formatAddress(it)}" } ?: "Connecting to server…")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openApp(ctx))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    /** The "red dot" notification: always visible while a session is running. */
    fun session(ctx: Context, viewer: String, mic: Boolean, connected: Boolean): Notification {
        val stop = PendingIntent.getService(
            ctx, 1, Intent(ctx, ShareService::class.java).setAction(ShareService.ACTION_STOP), FLAGS
        )
        val what = if (mic) "Screen and microphone" else "Screen"
        return NotificationCompat.Builder(ctx, CH_SESSION)
            .setSmallIcon(R.drawable.ic_live_dot)
            .setColor(ContextCompat.getColor(ctx, R.color.live_red))
            .setColorized(true)
            .setContentTitle(if (connected) "Your screen is being viewed" else "Starting screen sharing…")
            .setContentText("$what shared with ${formatAddress(viewer)}. Tap Stop to end.")
            .setOngoing(true)
            .setUsesChronometer(connected)
            .setWhen(System.currentTimeMillis())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp(ctx))
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun showIncoming(ctx: Context, sid: String, from: String, fromName: String, trusted: Boolean) {
        val id = incomingId(sid)
        val open = PendingIntent.getActivity(
            ctx, id, IncomingActivity.intent(ctx, sid, from, fromName, auto = trusted), FLAGS
        )
        val reject = PendingIntent.getBroadcast(
            ctx, id, Intent(ctx, ActionReceiver::class.java)
                .setAction(ActionReceiver.ACTION_REJECT)
                .putExtra(ActionReceiver.EXTRA_SID, sid), FLAGS
        )
        val who = "${formatAddress(from)}${if (fromName.isNotBlank()) " ($fromName)" else ""}"
        val b = NotificationCompat.Builder(ctx, CH_INCOMING)
            .setSmallIcon(R.drawable.ic_live_dot)
            .setContentTitle(if (trusted) "Trusted device is connecting" else "Connection request")
            .setContentText(
                if (trusted) "$who wants to view this screen. Tap to start."
                else "$who wants to view this screen and hear the microphone."
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(90_000)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(0, "Reject", reject)
            .addAction(0, if (trusted) "Start" else "Review", open)
        if (NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            try {
                NotificationManagerCompat.from(ctx).notify(id, b.build())
            } catch (_: SecurityException) {
            }
        }
    }
}
