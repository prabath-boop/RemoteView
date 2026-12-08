package com.remoteview.lite.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.remoteview.lite.Notifications
import com.remoteview.lite.Prefs
import com.remoteview.lite.net.SessionChannel
import com.remoteview.lite.net.Signaling
import com.remoteview.lite.ui.IncomingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Keeps a Firebase listener open on this device's request inbox so that
 * connection requests arrive even when the app is in the background.
 */
class StandbyService : Service() {

    companion object {
        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, StandbyService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, StandbyService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false
    private var inbox: DatabaseReference? = null
    private var listener: ChildEventListener? = null
    private var address: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifications.ID_STANDBY, Notifications.standby(this, Prefs.address(this)), type)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) {
            started = true
            scope.launch { connectLoop() }
        }
        return START_STICKY
    }

    private suspend fun connectLoop() {
        while (true) {
            try {
                val addr = Signaling.ensureAddress(this)
                address = addr
                ServiceCompat.startForeground(
                    this, Notifications.ID_STANDBY, Notifications.standby(this, addr),
                    if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
                )
                Signaling.goOnline(addr)
                listen(addr)
                return
            } catch (e: Exception) {
                delay(15_000) // offline or server unreachable: retry
            }
        }
    }

    private fun listen(addr: String) {
        val ref = Signaling.db.getReference("requests/$addr")
        val l = object : ChildEventListener {
            override fun onChildAdded(s: DataSnapshot, prev: String?) = handle(s)
            override fun onChildChanged(s: DataSnapshot, prev: String?) {}
            override fun onChildRemoved(s: DataSnapshot) {}
            override fun onChildMoved(s: DataSnapshot, prev: String?) {}
            override fun onCancelled(e: DatabaseError) {}
        }
        ref.addChildEventListener(l)
        inbox = ref
        listener = l
    }

    private fun handle(s: DataSnapshot) {
        val sid = s.key ?: return
        val from = s.child("from").getValue(String::class.java) ?: return
        val fromName = s.child("fromName").getValue(String::class.java) ?: ""
        s.ref.removeValue() // each request is handled once
        scope.launch {
            try {
                val status = Signaling.db.getReference("sessions/$sid/status").get().await()
                    .getValue(String::class.java)
                if (status != "pending") return@launch // cancelled or too old
                if (ShareService.running) {
                    SessionChannel(sid, true).setStatus("busy")
                    return@launch
                }
                val trusted = Prefs.unattended(this@StandbyService) && Prefs.isTrusted(this@StandbyService, from)
                val inForeground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (inForeground) {
                    startActivity(IncomingActivity.intent(this@StandbyService, sid, from, fromName, trusted))
                } else {
                    Notifications.showIncoming(this@StandbyService, sid, from, fromName, trusted)
                }
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        listener?.let { inbox?.removeEventListener(it) }
        address?.let { Signaling.goOffline(it) }
        scope.cancel()
        super.onDestroy()
    }
}
