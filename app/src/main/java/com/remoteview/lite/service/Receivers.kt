package com.remoteview.lite.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.remoteview.lite.Notifications
import com.remoteview.lite.Prefs
import com.remoteview.lite.net.SessionChannel

/** "Reject" button on the incoming-request notification. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_REJECT = "com.remoteview.lite.REJECT"
        const val EXTRA_SID = "sid"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_REJECT) return
        val sid = intent.getStringExtra(EXTRA_SID) ?: return
        NotificationManagerCompat.from(ctx).cancel(Notifications.incomingId(sid))
        val pending = goAsync()
        SessionChannel(sid, true).setStatus("rejected").addOnCompleteListener { pending.finish() }
    }
}

/** Restart the background listener after reboot or app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Prefs.standby(ctx) && Prefs.address(ctx) != null) {
            runCatching { StandbyService.start(ctx) }
        }
    }
}
